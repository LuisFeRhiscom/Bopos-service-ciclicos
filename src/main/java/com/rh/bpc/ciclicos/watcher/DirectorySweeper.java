package com.rh.bpc.ciclicos.watcher;

import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.models.IntakeTask;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Barrido de reconciliacion del directorio vigilado.
 *
 * <p>Cumple tres funciones:</p>
 * <ol>
 *   <li>procesar lo que ya estaba en el directorio al arrancar el servicio;</li>
 *   <li>recuperar archivos cuyo evento se perdio (OVERFLOW, montajes de red, macOS);</li>
 *   <li>ser el unico mecanismo de deteccion cuando {@code csv.watch-service-enabled=false}.</li>
 * </ol>
 *
 * <p>Su periodo es {@code csv.polling-ms}. Como {@link FileIntakeQueue} descarta
 * duplicados, un archivo ya encolado nunca se procesa dos veces.</p>
 */
@Component
public class DirectorySweeper {

    private static final Logger log = LoggerFactory.getLogger(DirectorySweeper.class);

    private final CsvProperties properties;
    private final FileIntakeQueue intakeQueue;

    public DirectorySweeper(CsvProperties properties, FileIntakeQueue intakeQueue) {
        this.properties = properties;
        this.intakeQueue = intakeQueue;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void sweepOnStartup() {
        int submitted = sweep(IntakeTask.DetectionOrigin.STARTUP);
        log.info("Barrido inicial completado path={} archivosPendientes={}",
                properties.getWatchPath().toAbsolutePath().normalize(), submitted);
    }

    @Scheduled(fixedDelayString = "${csv.polling-ms:2000}", initialDelayString = "${csv.polling-ms:2000}")
    public void sweepPeriodically() {
        sweep(IntakeTask.DetectionOrigin.SWEEP);
    }

    private int sweep(IntakeTask.DetectionOrigin origin) {
        Path watchPath = properties.getWatchPath().toAbsolutePath().normalize();
        if (!Files.isDirectory(watchPath)) {
            log.error("El directorio monitoreado no existe o no es accesible path={}", watchPath);
            return 0;
        }
        try (Stream<Path> files = Files.list(watchPath)) {
            List<Path> candidates = files.filter(Files::isRegularFile).filter(intakeQueue::accepts).toList();
            int submitted = 0;
            for (Path candidate : candidates) {
                if (intakeQueue.submit(candidate, origin)) {
                    submitted++;
                }
            }
            return submitted;
        } catch (IOException e) {
            // Un fallo de lectura del directorio no detiene el servicio: se reintenta
            // en el siguiente ciclo.
            log.error("Fallo el barrido del directorio path={} error={}", watchPath, e.toString());
            return 0;
        }
    }
}
