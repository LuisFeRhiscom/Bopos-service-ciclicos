package com.rh.bpc.ciclicos.health;

import com.rh.bpc.ciclicos.config.WebSocketProperties;
import com.rh.bpc.ciclicos.websocket.ClientSessionManager;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Estado del servidor WebSocket. Sin APK conectadas el servicio sigue UP: es una
 * situacion operativa normal, no una falla del demonio.
 */
@Component
public class WebSocketHealthIndicator implements HealthIndicator {

    private final ClientSessionManager sessionManager;
    private final WebSocketProperties properties;

    public WebSocketHealthIndicator(ClientSessionManager sessionManager, WebSocketProperties properties) {
        this.sessionManager = sessionManager;
        this.properties = properties;
    }

    @Override
    public Health health() {
        return Health.up()
                .withDetail("endpoint", properties.getEndpoint())
                .withDetail("clientesConectados", sessionManager.activeCount())
                .withDetail("autenticacionHabilitada", properties.getAuth().isEnabled())
                .withDetail("ackHabilitado", properties.getAck().isEnabled())
                .build();
    }
}
