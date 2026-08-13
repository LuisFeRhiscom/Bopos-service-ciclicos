package com.rh.bpc.ciclicos.watcher;

import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.metrics.ProcessingMetrics;
import com.rh.bpc.ciclicos.models.IntakeTask;
import com.rh.bpc.ciclicos.util.TraceIds;
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Cola que desacopla la deteccion del procesamiento.
 *
 * <p>Razon de existir: el hilo del {@code WatchService} debe volver de inmediato a
 * {@code take()}; si procesara el archivo en linea, la cola de eventos del sistema
 * operativo se desbordaria y se perderian notificaciones. Ademas, dos detectores
 * (evento nativo y barrido) pueden ver el mismo archivo, por lo que se lleva un
 * registro de admitidos para no procesarlo dos veces.</p>
 *
 * <p>Tambien corta el reproceso indefinido: un archivo que falla y que tampoco se puede
 * mover a cuarentena se queda en el directorio de entrada, y el barrido lo detectaria una
 * y otra vez. Por eso se cuentan los intentos por archivo y, al agotarlos, se deja de
 * admitir. El contador se reinicia solo si el archivo cambia en disco, de modo que
 * corregirlo basta para reactivarlo sin reiniciar el servicio.</p>
 */
@Component
public class FileIntakeQueue {

    private static final Logger log = LoggerFactory.getLogger(FileIntakeQueue.class);

    /** Firma usada para detectar que un archivo bloqueado fue corregido en disco. */
    private record Attempt(int count, String signature) {
    }

    private final BlockingQueue<IntakeTask> queue;
    private final Set<Path> admitted = ConcurrentHashMap.newKeySet();
    private final Map<Path, Attempt> attempts = new ConcurrentHashMap<>();
    private final List<PathMatcher> matchers;
    private final CsvProperties properties;
    private final ProcessingMetrics metrics;
    private final Clock clock;

    public FileIntakeQueue(CsvProperties properties, ProcessingMetrics metrics, Clock clock) {
        this.properties = properties;
        this.metrics = metrics;
        this.clock = clock;
        this.queue = new LinkedBlockingQueue<>(properties.getIntake().getQueueCapacity());
        this.matchers = properties.getFilePatterns().stream()
                .map(pattern -> FileSystems.getDefault().getPathMatcher("glob:" + pattern))
                .toList();
    }

    /** True si el nombre del archivo coincide con alguno de los patrones configurados. */
    public boolean accepts(Path file) {
        Path name = file.getFileName();
        return name != null && matchers.stream().anyMatch(matcher -> matcher.matches(name));
    }

    /**
     * Encola el archivo si coincide con los patrones y no esta ya admitido.
     *
     * @return true si se encolo
     */
    public boolean submit(Path file, IntakeTask.DetectionOrigin origin) {
        Path normalized = file.toAbsolutePath().normalize();
        if (!accepts(normalized)) {
            log.debug("Archivo ignorado por patron file={}", normalized.getFileName());
            return false;
        }
        if (isExhausted(normalized)) {
            // Ya se agotaron los intentos y el archivo sigue igual: no se reprocesa.
            log.debug("Archivo descartado por intentos agotados file={}", normalized.getFileName());
            return false;
        }
        if (!admitted.add(normalized)) {
            // Ya esta en cola o procesandose: el otro detector llego primero.
            return false;
        }
        IntakeTask task = new IntakeTask(normalized, origin, clock.instant(), TraceIds.next());
        try {
            boolean queued = queue.offer(task, properties.getIntake().getOfferTimeoutMs(), TimeUnit.MILLISECONDS);
            if (!queued) {
                admitted.remove(normalized);
                // Contrapresion: el archivo permanece en el directorio y el barrido de
                // reconciliacion lo reintentara cuando haya capacidad.
                log.warn("Cola de ingesta llena, se reintentara en el proximo barrido file={} capacidad={}",
                        normalized.getFileName(), properties.getIntake().getQueueCapacity());
                return false;
            }
            log.info("CSV detectado file={} origen={} traceId={} enCola={}",
                    normalized.getFileName(), origin, task.traceId(), queue.size());
            metrics.recordDetected(origin);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            admitted.remove(normalized);
            return false;
        }
    }

    /** Bloquea hasta que haya trabajo o se agote la espera. Devuelve null si no hay nada. */
    public IntakeTask poll(long timeoutMs) throws InterruptedException {
        return queue.poll(timeoutMs, TimeUnit.MILLISECONDS);
    }

    /**
     * Libera el archivo del registro de admitidos una vez terminado su procesamiento.
     *
     * <p>Si el archivo ya no esta en el directorio de entrada, el procesamiento cerro
     * bien (se archivo o se puso en cuarentena) y se olvida su historial. Si sigue ahi,
     * el intento no prospero: se cuenta, y al llegar al maximo el archivo deja de
     * admitirse para no reprocesarlo en bucle.</p>
     */
    public void release(Path file) {
        Path normalized = file.toAbsolutePath().normalize();
        admitted.remove(normalized);

        String signature = signatureOf(normalized);
        if (signature == null) {
            // El archivo salio del directorio de entrada: el ciclo termino.
            attempts.remove(normalized);
            return;
        }

        Attempt updated = attempts.compute(normalized, (path, previous) ->
                previous == null || !signature.equals(previous.signature())
                        ? new Attempt(1, signature)
                        : new Attempt(previous.count() + 1, signature));

        int max = properties.getIntake().getMaxAttempts();
        if (updated.count() >= max) {
            log.error("Archivo irrecuperable tras {} intentos, permanece en entrada y se deja de procesar file={}. "
                            + "Revisar permisos del directorio de cuarentena o retirar el archivo manualmente",
                    updated.count(), normalized);
            metrics.recordExhausted();
        } else {
            log.warn("Intento {}/{} fallido, el archivo sigue en entrada file={}",
                    updated.count(), max, normalized.getFileName());
        }
    }

    /** True si el archivo agoto sus intentos y no ha cambiado desde el ultimo fallo. */
    private boolean isExhausted(Path file) {
        Attempt attempt = attempts.get(file);
        if (attempt == null || attempt.count() < properties.getIntake().getMaxAttempts()) {
            return false;
        }
        String signature = signatureOf(file);
        if (signature == null || signature.equals(attempt.signature())) {
            return true;
        }
        // El archivo fue corregido en disco: se le vuelve a dar oportunidad.
        attempts.remove(file);
        log.info("Archivo modificado tras agotar intentos, se readmite file={}", file.getFileName());
        return false;
    }

    /** Tamano y fecha de modificacion. Null si el archivo ya no esta accesible. */
    private String signatureOf(Path file) {
        try {
            return Files.size(file) + ":" + Files.getLastModifiedTime(file).toMillis();
        } catch (IOException e) {
            return null;
        }
    }

    public boolean isAdmitted(Path file) {
        return admitted.contains(file.toAbsolutePath().normalize());
    }

    /** Archivos que agotaron sus intentos y esperan intervencion manual. */
    public int exhausted() {
        int max = properties.getIntake().getMaxAttempts();
        return (int) attempts.values().stream().filter(a -> a.count() >= max).count();
    }

    public int depth() {
        return queue.size();
    }

    public int inFlight() {
        return admitted.size();
    }
}
