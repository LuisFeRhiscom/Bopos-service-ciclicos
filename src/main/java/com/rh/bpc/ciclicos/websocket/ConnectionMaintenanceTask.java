package com.rh.bpc.ciclicos.websocket;

import com.rh.bpc.ciclicos.config.WebSocketProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Mantenimiento periodico del registro de conexiones: ping a los clientes vivos y
 * expulsion de los muertos.
 */
@Component
@ConditionalOnProperty(prefix = "websocket.heartbeat", name = "enabled", havingValue = "true", matchIfMissing = true)
public class ConnectionMaintenanceTask {

    private static final Logger log = LoggerFactory.getLogger(ConnectionMaintenanceTask.class);

    private final ClientSessionManager sessionManager;
    private final WebSocketProperties properties;

    public ConnectionMaintenanceTask(ClientSessionManager sessionManager, WebSocketProperties properties) {
        this.sessionManager = sessionManager;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${websocket.heartbeat.interval-ms:20000}")
    public void maintain() {
        try {
            int evicted = sessionManager.evictDeadConnections();
            sessionManager.pingAll();
            if (evicted > 0) {
                log.info("Conexiones muertas eliminadas={} activas={}", evicted, sessionManager.activeCount());
            }
        } catch (RuntimeException e) {
            // El mantenimiento jamas puede detener el scheduler.
            log.error("Fallo el mantenimiento de conexiones error={}", e.toString(), e);
        }
    }
}
