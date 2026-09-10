package com.rh.bpc.ciclicos.websocket;

import com.rh.bpc.ciclicos.config.WebSocketProperties;
import com.rh.bpc.ciclicos.dto.BroadcastReport;
import com.rh.bpc.ciclicos.dto.DeliveryOutcome;
import com.rh.bpc.ciclicos.dto.OutboundMessage;
import com.rh.bpc.ciclicos.messaging.MessagePublisher;
import com.rh.bpc.ciclicos.models.ClientConnection;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.CloseStatus;

/**
 * Envia un mensaje ya serializado a todas las APK conectadas.
 *
 * <p>Unica responsabilidad: distribuir. No sabe de donde salio el JSON.</p>
 *
 * <p>Un cliente que falla no interrumpe al resto: se registra su resultado, se cierra
 * su sesion y se retira del registro.</p>
 */
@Service
public class BroadcastService implements MessagePublisher {

    private static final Logger log = LoggerFactory.getLogger(BroadcastService.class);
    private static final String CHANNEL = "websocket";

    private final ClientSessionManager sessionManager;
    private final WebSocketProperties properties;

    public BroadcastService(ClientSessionManager sessionManager, WebSocketProperties properties) {
        this.sessionManager = sessionManager;
        this.properties = properties;
    }

    @Override
    public String channel() {
        return CHANNEL;
    }

    @Override
    public BroadcastReport publish(OutboundMessage message) {
        long start = System.nanoTime();
        List<ClientConnection> targets = sessionManager.activeConnections();

        if (targets.isEmpty()) {
            log.warn("Sin APK conectadas, el mensaje no se distribuye messageId={} bytes={}",
                    message.messageId(), message.payloadSize());
            return new BroadcastReport(message.messageId(), CHANNEL, List.of(),
                    Duration.ofNanos(System.nanoTime() - start));
        }

        List<DeliveryOutcome> outcomes = new ArrayList<>(targets.size());
        for (ClientConnection connection : targets) {
            outcomes.add(sendTo(connection, message));
        }
        return new BroadcastReport(message.messageId(), CHANNEL, outcomes,
                Duration.ofNanos(System.nanoTime() - start));
    }

    /**
     * Envia a un unico destinatario. Lo usa el reenvio de pendientes, que se dirige al
     * cliente que le falta el mensaje y no a todos: difundirlo otra vez entregaria un
     * duplicado a quienes ya lo tienen.
     */
    public DeliveryOutcome publishTo(ClientConnection connection, OutboundMessage message) {
        return sendTo(connection, message);
    }

    private DeliveryOutcome sendTo(ClientConnection connection, OutboundMessage message) {
        try {
            connection.sendText(message.payload(), properties.getSendTimeoutMs());
            log.debug("Mensaje entregado messageId={} clientId={} bytes={}",
                    message.messageId(), connection.clientId(), message.payloadSize());
            return DeliveryOutcome.ok(connection.clientId(), connection.sessionId());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return DeliveryOutcome.failed(connection.clientId(), connection.sessionId(), "envio interrumpido");
        } catch (IOException | RuntimeException e) {
            evict(connection);
            return DeliveryOutcome.failed(connection.clientId(), connection.sessionId(), e.toString());
        }
    }

    private void evict(ClientConnection connection) {
        try {
            if (connection.isOpen()) {
                connection.session().close(CloseStatus.SERVER_ERROR);
            }
        } catch (IOException | RuntimeException e) {
            log.debug("No se pudo cerrar la sesion sessionId={} error={}", connection.sessionId(), e.toString());
        }
        sessionManager.unregister(connection.sessionId(), "envio fallido");
    }
}
