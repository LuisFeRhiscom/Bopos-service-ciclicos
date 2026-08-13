package com.rh.bpc.ciclicos.processor;

import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.dto.BroadcastReport;
import com.rh.bpc.ciclicos.dto.DataMessage;
import com.rh.bpc.ciclicos.dto.OutboundMessage;
import com.rh.bpc.ciclicos.exceptions.FileProcessingException;
import com.rh.bpc.ciclicos.filemanager.FileArchiver;
import com.rh.bpc.ciclicos.messaging.MessageDispatcher;
import com.rh.bpc.ciclicos.metrics.ProcessingMetrics;
import com.rh.bpc.ciclicos.models.IntakeTask;
import com.rh.bpc.ciclicos.models.ParsedFile;
import com.rh.bpc.ciclicos.parser.FileParser;
import com.rh.bpc.ciclicos.parser.ParserRegistry;
import com.rh.bpc.ciclicos.parser.PayloadConverter;
import com.rh.bpc.ciclicos.util.LogFields;
import com.rh.bpc.ciclicos.watcher.FileStabilityChecker;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

/**
 * Orquestador del flujo: estabilidad, parseo, conversion, distribucion y archivado.
 *
 * <p>Coordina, no implementa: cada paso vive en su propio componente y aqui solo se
 * define el orden y el tratamiento de errores. Ninguna excepcion escapa de
 * {@link #process(IntakeTask)}; ante un fallo el archivo va a cuarentena y el servicio
 * continua monitoreando.</p>
 *
 * <p>El archivado ocurre <em>antes</em> de la distribucion de forma deliberada. Sacar el
 * archivo del directorio vigilado es lo unico que garantiza que no se vuelva a detectar;
 * si se distribuyera primero, un fallo al mover dejaria el archivo en entrada y cada
 * barrido reenviaria el mismo contenido a las APK. La distribucion, en cambio, no puede
 * abortar el flujo: {@link MessageDispatcher} aisla el fallo de cada canal y reporta el
 * resultado por destinatario.</p>
 */
@Service
public class CsvProcessingService {

    private static final Logger log = LoggerFactory.getLogger(CsvProcessingService.class);

    private final ParserRegistry parserRegistry;
    private final PayloadConverter payloadConverter;
    private final MessageDispatcher dispatcher;
    private final FileArchiver archiver;
    private final FileStabilityChecker stabilityChecker;
    private final ProcessingMetrics metrics;
    private final CsvProperties properties;

    public CsvProcessingService(ParserRegistry parserRegistry, PayloadConverter payloadConverter,
                                MessageDispatcher dispatcher, FileArchiver archiver,
                                FileStabilityChecker stabilityChecker, ProcessingMetrics metrics,
                                CsvProperties properties) {
        this.parserRegistry = parserRegistry;
        this.payloadConverter = payloadConverter;
        this.dispatcher = dispatcher;
        this.archiver = archiver;
        this.stabilityChecker = stabilityChecker;
        this.metrics = metrics;
        this.properties = properties;
    }

    /**
     * Procesa un archivo de principio a fin.
     *
     * @return resultado del procesamiento, nunca lanza excepciones de negocio
     */
    public ProcessingResult process(IntakeTask task) {
        Path file = task.file();
        MDC.put(LogFields.TRACE_ID, task.traceId());
        MDC.put(LogFields.FILE, task.fileName());
        long start = System.nanoTime();

        try {
            if (!Files.exists(file)) {
                log.warn("El archivo ya no existe, se descarta la tarea");
                return ProcessingResult.skipped(file, "archivo inexistente");
            }

            stage("stability");
            stabilityChecker.awaitStable(file);
            rejectIfOversized(file);

            stage("parse");
            ParsedFile parsedFile = parse(file);
            log.info("CSV leido filas={} columnas={}", parsedFile.rowCount(), parsedFile.columns().size());

            stage("convert");
            DataMessage message = payloadConverter.toMessage(parsedFile);
            OutboundMessage outbound = payloadConverter.serialize(message);
            MDC.put(LogFields.MESSAGE_ID, message.messageId());
            log.info("JSON generado messageId={} registros={} bytes={}",
                    message.messageId(), message.recordCount(), outbound.payloadSize());

            // Primero se retira el archivo de la entrada: es lo que impide que un fallo
            // posterior lo devuelva al ciclo y se reenvie duplicado.
            stage("archive");
            Path archived = archiver.archiveProcessed(file);

            stage("broadcast");
            List<BroadcastReport> reports = dispatcher.dispatch(outbound);

            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            metrics.recordProcessed(elapsedMs, parsedFile.rowCount());
            log.info("Procesamiento completado messageId={} destino={} durationMs={}",
                    message.messageId(), archived.getFileName(), elapsedMs);
            return ProcessingResult.success(file, archived, message.messageId(), parsedFile.rowCount(), reports);

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Procesamiento interrumpido, el archivo permanece en el directorio de entrada");
            return ProcessingResult.skipped(file, "interrumpido");
        } catch (FileProcessingException e) {
            return fail(file, e);
        } catch (RuntimeException e) {
            // Red de seguridad: cualquier error inesperado se contiene aqui.
            return fail(file, e);
        } finally {
            MDC.remove(LogFields.STAGE);
            MDC.remove(LogFields.MESSAGE_ID);
            MDC.remove(LogFields.FILE);
            MDC.remove(LogFields.TRACE_ID);
        }
    }

    /**
     * Rechaza antes de leer los archivos que no caben en memoria. El contenido se carga
     * completo y se serializa a un unico JSON, asi que el limite protege al proceso de un
     * archivo desmedido o corrupto.
     */
    private void rejectIfOversized(Path file) {
        long max = properties.getMaxFileBytes();
        if (max <= 0) {
            return;
        }
        long size;
        try {
            size = Files.size(file);
        } catch (IOException e) {
            throw new FileProcessingException("no se pudo medir " + file.getFileName() + ": " + e.getMessage(), e);
        }
        if (size > max) {
            throw new FileProcessingException("el archivo pesa " + size + " bytes y el maximo admitido "
                    + "(csv.max-file-bytes) es " + max + ": " + file.getFileName());
        }
    }

    private ParsedFile parse(Path file) {
        Optional<FileParser> parser = parserRegistry.find(file);
        if (parser.isEmpty()) {
            throw new FileProcessingException("no hay parser para el archivo " + file.getFileName()
                    + ", formatos soportados: " + parserRegistry.supportedFormats());
        }
        return parser.get().parse(file);
    }

    private ProcessingResult fail(Path file, Exception cause) {
        log.error("Procesamiento fallido error={}", cause.toString(), cause);
        metrics.recordFailure();
        try {
            Path quarantined = archiver.archiveFailed(file, cause.getMessage());
            return ProcessingResult.failure(file, quarantined, cause.getMessage());
        } catch (RuntimeException archiveError) {
            // Si tampoco se puede mover, se deja donde esta y se avisa: no se borra nada.
            log.error("No se pudo enviar el archivo a cuarentena, permanece en entrada error={}",
                    archiveError.toString(), archiveError);
            return ProcessingResult.failure(file, null, cause.getMessage());
        }
    }

    private void stage(String stage) {
        MDC.put(LogFields.STAGE, stage);
    }
}
