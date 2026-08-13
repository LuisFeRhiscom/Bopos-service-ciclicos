package com.rh.bpc.ciclicos.health;

import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.watcher.CsvWatcherService;
import com.rh.bpc.ciclicos.watcher.FileIntakeQueue;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Salud del pipeline de ingesta: directorios accesibles y monitor activo.
 *
 * <p>Es lo que debe consultar el orquestador (systemd, Docker, Kubernetes) para
 * decidir si el demonio sigue siendo util.</p>
 */
@Component
public class IntakeHealthIndicator implements HealthIndicator {

    private final CsvProperties properties;
    private final FileIntakeQueue intakeQueue;
    private final Optional<CsvWatcherService> watcher;

    public IntakeHealthIndicator(CsvProperties properties, FileIntakeQueue intakeQueue,
                                 Optional<CsvWatcherService> watcher) {
        this.properties = properties;
        this.intakeQueue = intakeQueue;
        this.watcher = watcher;
    }

    @Override
    public Health health() {
        Path watchPath = properties.getWatchPath().toAbsolutePath().normalize();
        Path uploadPath = properties.getUploadPath().toAbsolutePath().normalize();
        Path processedPath = properties.getProcessedPath().toAbsolutePath().normalize();
        Path failedPath = properties.getFailedPath().toAbsolutePath().normalize();

        boolean watchOk = Files.isDirectory(watchPath) && Files.isReadable(watchPath);
        boolean uploadOk = Files.isDirectory(uploadPath) && Files.isWritable(uploadPath);
        boolean processedOk = Files.isDirectory(processedPath) && Files.isWritable(processedPath);
        boolean failedOk = Files.isDirectory(failedPath) && Files.isWritable(failedPath);
        boolean watcherRunning = watcher.map(CsvWatcherService::isRunning).orElse(false);

        Health.Builder builder = (watchOk && uploadOk && processedOk && failedOk) ? Health.up() : Health.down();
        return builder
                .withDetail("watchPath", watchPath.toString())
                .withDetail("watchPathAccesible", watchOk)
                .withDetail("uploadPath", uploadPath.toString())
                .withDetail("uploadPathEscribible", uploadOk)
                .withDetail("processedPath", processedPath.toString())
                .withDetail("processedPathEscribible", processedOk)
                .withDetail("failedPath", failedPath.toString())
                .withDetail("failedPathEscribible", failedOk)
                .withDetail("watchServiceActivo", watcherRunning)
                .withDetail("pollingMs", properties.getPollingMs())
                .withDetail("colaPendientes", intakeQueue.depth())
                .withDetail("enProceso", intakeQueue.inFlight())
                .withDetail("archivosBloqueados", intakeQueue.exhausted())
                .build();
    }
}
