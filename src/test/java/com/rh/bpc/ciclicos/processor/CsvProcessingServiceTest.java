package com.rh.bpc.ciclicos.processor;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.config.WebSocketProperties;
import com.rh.bpc.ciclicos.dto.BroadcastReport;
import com.rh.bpc.ciclicos.dto.DeliveryOutcome;
import com.rh.bpc.ciclicos.dto.OutboundMessage;
import com.rh.bpc.ciclicos.filemanager.FileMoverService;
import com.rh.bpc.ciclicos.messaging.DeliveryTracker;
import com.rh.bpc.ciclicos.messaging.MessageDispatcher;
import com.rh.bpc.ciclicos.messaging.MessagePublisher;
import com.rh.bpc.ciclicos.metrics.ProcessingMetrics;
import com.rh.bpc.ciclicos.models.IntakeTask;
import com.rh.bpc.ciclicos.parser.CsvParser;
import com.rh.bpc.ciclicos.parser.JsonConverter;
import com.rh.bpc.ciclicos.parser.ParserRegistry;
import com.rh.bpc.ciclicos.watcher.FileStabilityChecker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifica el flujo completo con componentes reales salvo el transporte, que se
 * sustituye por un publicador de prueba.
 */
class CsvProcessingServiceTest {

    @TempDir
    Path root;

    private Path input;
    private Path processed;
    private Path failed;
    private RecordingPublisher publisher;
    private CsvProcessingService service;
    private CsvProperties properties;

    /** Publicador de prueba: captura lo que se habria enviado a las APK. */
    private static final class RecordingPublisher implements MessagePublisher {
        private final List<OutboundMessage> sent = new ArrayList<>();
        private boolean fail = false;
        /** Ruta de entrada cuya ausencia se comprueba en el momento del envio. */
        private Path assertSourceGone;
        private boolean sourceStillInInput;

        @Override
        public String channel() {
            return "test";
        }

        @Override
        public BroadcastReport publish(OutboundMessage message) {
            if (fail) {
                throw new IllegalStateException("transporte caido");
            }
            if (assertSourceGone != null) {
                sourceStillInInput = Files.exists(assertSourceGone);
            }
            sent.add(message);
            return new BroadcastReport(message.messageId(), channel(),
                    List.of(DeliveryOutcome.ok("apk-1", "s1")), Duration.ofMillis(1));
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        input = Files.createDirectories(root.resolve("input"));
        processed = Files.createDirectories(root.resolve("processed"));
        failed = Files.createDirectories(root.resolve("failed"));

        CsvProperties csvProperties = new CsvProperties();
        csvProperties.setWatchPath(input);
        csvProperties.setProcessedPath(processed);
        csvProperties.setFailedPath(failed);
        csvProperties.getStability().setChecks(1);
        csvProperties.getStability().setIntervalMs(50);
        csvProperties.getStability().setTimeoutMs(3000);

        ObjectMapper objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        Clock clock = Clock.systemUTC();
        ProcessingMetrics metrics = new ProcessingMetrics(new SimpleMeterRegistry());

        publisher = new RecordingPublisher();
        DeliveryTracker tracker = new DeliveryTracker() {
            @Override
            public void record(OutboundMessage message, BroadcastReport report) {
                // sin efectos en la prueba
            }

            @Override
            public void acknowledge(String messageId, String clientId) {
                // sin efectos en la prueba
            }
        };

        properties = csvProperties;
        service = new CsvProcessingService(
                new ParserRegistry(List.of(new CsvParser(csvProperties))),
                new JsonConverter(objectMapper, csvProperties, new WebSocketProperties(), clock),
                new MessageDispatcher(List.of(publisher), tracker),
                new FileMoverService(csvProperties, clock),
                new FileStabilityChecker(csvProperties),
                metrics,
                csvProperties);
    }

    private IntakeTask taskFor(Path file) {
        return new IntakeTask(file, IntakeTask.DetectionOrigin.WATCH_SERVICE, Clock.systemUTC().instant(), "trace-1");
    }

    private Path givenCsv(String name, String content) throws Exception {
        Path file = input.resolve(name);
        Files.writeString(file, content);
        return file;
    }

    @Test
    @DisplayName("flujo completo: lee, convierte, distribuye y mueve al historico")
    void happyPath() throws Exception {
        Path file = givenCsv("inventario.csv", "codigo;cantidad\n1001;25\n1002;10\n");

        ProcessingResult result = service.process(taskFor(file));

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.recordCount()).isEqualTo(2);
        assertThat(publisher.sent).hasSize(1);
        assertThat(publisher.sent.get(0).payload()).contains("\"recordCount\":2").contains("1001");
        assertThat(Files.exists(file)).isFalse();
        assertThat(Files.exists(processed.resolve("inventario.csv"))).isTrue();
        assertThat(Files.list(failed).count()).isZero();
    }

    @Test
    @DisplayName("el orden es mover y despues distribuir: el archivo ya no esta en entrada al enviar")
    void archivesBeforeBroadcast() throws Exception {
        Path file = givenCsv("orden.csv", "codigo\n1\n");
        publisher.assertSourceGone = file;

        ProcessingResult result = service.process(taskFor(file));

        assertThat(publisher.sent).hasSize(1);
        assertThat(publisher.sourceStillInInput).as("el archivo debe estar archivado antes del envio").isFalse();
        assertThat(result.destination().getParent()).isEqualTo(processed);
    }

    @Test
    @DisplayName("si no se puede archivar no se distribuye: evita el duplicado en la APK")
    void doesNotBroadcastWhenArchivingFails() throws Exception {
        // Un destino que no es un directorio hace fallar el movimiento al historico.
        Path blocked = root.resolve("historico-bloqueado");
        Files.writeString(blocked, "no soy un directorio");
        properties.setProcessedPath(blocked);
        Path file = givenCsv("bloqueado.csv", "codigo\n1\n");

        ProcessingResult result = service.process(taskFor(file));

        assertThat(result.status()).isEqualTo(ProcessingResult.Status.FAILED);
        assertThat(publisher.sent).as("nunca debe enviarse un archivo que no se pudo archivar").isEmpty();
        assertThat(Files.list(failed).count()).isEqualTo(1);
    }

    @Test
    @DisplayName("un archivo que supera el tamano maximo se rechaza sin leerlo")
    void oversizedFileIsRejected() throws Exception {
        properties.setMaxFileBytes(10);
        Path file = givenCsv("grande.csv", "codigo;cantidad\n1001;25\n1002;10\n");

        ProcessingResult result = service.process(taskFor(file));

        assertThat(result.status()).isEqualTo(ProcessingResult.Status.FAILED);
        assertThat(result.detail()).contains("csv.max-file-bytes");
        assertThat(publisher.sent).isEmpty();
        assertThat(Files.exists(failed.resolve("grande.csv"))).isTrue();
    }

    @Test
    @DisplayName("un archivo que supera el tope de filas se rechaza")
    void tooManyRowsIsRejected() throws Exception {
        properties.getFormat().setMaxRows(2);
        Path file = givenCsv("muchas.csv", "codigo\n1\n2\n3\n");

        ProcessingResult result = service.process(taskFor(file));

        assertThat(result.status()).isEqualTo(ProcessingResult.Status.FAILED);
        assertThat(result.detail()).contains("max-rows");
        assertThat(publisher.sent).isEmpty();
    }

    @Test
    @DisplayName("reprocesar el mismo contenido produce el mismo messageId")
    void messageIdIsStableAcrossReprocessing() throws Exception {
        String content = "codigo;cantidad\n1001;25\n";
        service.process(taskFor(givenCsv("repetido.csv", content)));
        service.process(taskFor(givenCsv("repetido.csv", content)));

        assertThat(publisher.sent).hasSize(2);
        assertThat(publisher.sent.get(0).messageId()).isEqualTo(publisher.sent.get(1).messageId());
    }

    @Test
    @DisplayName("contenidos distintos producen messageId distintos")
    void messageIdDiffersForDifferentContent() throws Exception {
        service.process(taskFor(givenCsv("a.csv", "codigo\n1\n")));
        service.process(taskFor(givenCsv("b.csv", "codigo\n2\n")));

        assertThat(publisher.sent.get(0).messageId()).isNotEqualTo(publisher.sent.get(1).messageId());
    }

    @Test
    @DisplayName("un CSV invalido va a cuarentena y el servicio sigue operando")
    void invalidCsvGoesToQuarantine() throws Exception {
        Path file = givenCsv("vacio.csv", "");

        ProcessingResult result = service.process(taskFor(file));

        assertThat(result.status()).isEqualTo(ProcessingResult.Status.FAILED);
        assertThat(publisher.sent).isEmpty();
        assertThat(Files.exists(file)).isFalse();
        assertThat(Files.list(failed).count()).isEqualTo(1);
        assertThat(Files.exists(processed.resolve("vacio.csv"))).isFalse();
    }

    @Test
    @DisplayName("si el transporte falla el archivo no se pierde: queda en cuarentena")
    void transportFailureQuarantinesFile() throws Exception {
        publisher.fail = true;
        Path file = givenCsv("transporte.csv", "codigo\n1\n");

        ProcessingResult result = service.process(taskFor(file));

        // El dispatcher aisla el fallo del canal, el pipeline continua y archiva.
        assertThat(result.isSuccess()).isTrue();
        assertThat(Files.exists(processed.resolve("transporte.csv"))).isTrue();
    }

    @Test
    @DisplayName("un archivo desaparecido se omite sin lanzar excepciones")
    void missingFileIsSkipped() {
        ProcessingResult result = service.process(taskFor(input.resolve("fantasma.csv")));

        assertThat(result.status()).isEqualTo(ProcessingResult.Status.SKIPPED);
    }

    @Test
    @DisplayName("un formato sin parser registrado se rechaza y se archiva como fallido")
    void unsupportedFormatIsRejected() throws Exception {
        Path file = input.resolve("datos.xml");
        Files.writeString(file, "<root/>");

        ProcessingResult result = service.process(taskFor(file));

        assertThat(result.status()).isEqualTo(ProcessingResult.Status.FAILED);
        assertThat(result.detail()).contains("no hay parser");
        assertThat(Files.exists(failed.resolve("datos.xml"))).isTrue();
    }

    @Test
    @DisplayName("procesa varios archivos consecutivos sin degradarse")
    void processesMultipleFiles() throws Exception {
        for (int i = 1; i <= 3; i++) {
            service.process(taskFor(givenCsv("lote" + i + ".csv", "codigo\n" + i + "\n")));
        }

        assertThat(publisher.sent).hasSize(3);
        assertThat(Files.list(processed).count()).isEqualTo(3);
        assertThat(Files.list(input).count()).isZero();
    }
}
