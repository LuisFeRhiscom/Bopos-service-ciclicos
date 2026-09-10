package com.rh.bpc.ciclicos.health;

import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.dto.ServiceStatus;
import com.rh.bpc.ciclicos.pending.PendingMessageStore;
import com.rh.bpc.ciclicos.upload.CountUploadService;
import com.rh.bpc.ciclicos.watcher.CsvWatcherService;
import com.rh.bpc.ciclicos.watcher.FileIntakeQueue;
import com.rh.bpc.ciclicos.websocket.ClientSessionManager;
import java.util.Optional;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.stereotype.Component;

/**
 * Endpoint de diagnostico {@code /actuator/ciclicos}: estado del monitor, de la cola y
 * de las APK conectadas. Util para verificar en produccion quien esta recibiendo los
 * envios sin abrir los logs.
 */
@Component
@Endpoint(id = "ciclicos")
public class CiclicosStatusEndpoint {

    private final CsvProperties properties;
    private final FileIntakeQueue intakeQueue;
    private final ClientSessionManager sessionManager;
    private final Optional<CsvWatcherService> watcher;
    private final Optional<PendingMessageStore> pendingStore;
    private final Optional<CountUploadService> uploadService;

    public CiclicosStatusEndpoint(CsvProperties properties, FileIntakeQueue intakeQueue,
                                  ClientSessionManager sessionManager, Optional<CsvWatcherService> watcher,
                                  Optional<PendingMessageStore> pendingStore,
                                  Optional<CountUploadService> uploadService) {
        this.properties = properties;
        this.intakeQueue = intakeQueue;
        this.sessionManager = sessionManager;
        this.watcher = watcher;
        this.pendingStore = pendingStore;
        this.uploadService = uploadService;
    }

    @ReadOperation
    public ServiceStatus status() {
        return new ServiceStatus(
                watcher.map(CsvWatcherService::isRunning).orElse(false),
                properties.getWatchPath().toAbsolutePath().normalize().toString(),
                properties.getUploadPath().toAbsolutePath().normalize().toString(),
                properties.getProcessedPath().toAbsolutePath().normalize().toString(),
                properties.getFailedPath().toAbsolutePath().normalize().toString(),
                intakeQueue.depth(),
                intakeQueue.inFlight(),
                intakeQueue.exhausted(),
                sessionManager.activeCount(),
                pendingStore.map(PendingMessageStore::size).orElse(0),
                uploadService.map(CountUploadService::pendingCount).orElse(0),
                sessionManager.describeClients());
    }
}
