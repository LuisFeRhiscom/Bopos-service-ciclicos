package com.rh.bpc.ciclicos.websocket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.bpc.ciclicos.config.WebSocketProperties;
import com.rh.bpc.ciclicos.messaging.DeliveryTracker;
import com.rh.bpc.ciclicos.models.ClientConnection;
import com.rh.bpc.ciclicos.pending.PendingDeliveryService;
import com.rh.bpc.ciclicos.util.LogFields;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.PongMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * Handler del ciclo de vida de cada conexion de APK: handshake aceptado, mensajes
 * entrantes, pong, error y cierre.
 *
 * <p>Delega el registro en {@link ClientSessionManager}, las confirmaciones en
 * {@link DeliveryTracker} y el reenvio de lo retenido en {@link PendingDeliveryService};
 * no contiene logica de negocio.</p>
 */
@Component
public class ApkWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(ApkWebSocketHandler.class);

    private final ClientSessionManager sessionManager;
    private final ClientAuthenticator authenticator;
    private final DeliveryTracker deliveryTracker;
    private final CountResultReceiver countResultReceiver;
    private final CatalogRequestReceiver catalogRequestReceiver;
    private final Optional<PendingDeliveryService> pendingDelivery;
    private final WebSocketProperties properties;
    private final ObjectMapper objectMapper;

    public ApkWebSocketHandler(ClientSessionManager sessionManager, ClientAuthenticator authenticator,
                               DeliveryTracker deliveryTracker, CountResultReceiver countResultReceiver,
                               CatalogRequestReceiver catalogRequestReceiver,
                               Optional<PendingDeliveryService> pendingDelivery,
                               WebSocketProperties properties, ObjectMapper objectMapper) {
        this.sessionManager = sessionManager;
        this.authenticator = authenticator;
        this.deliveryTracker = deliveryTracker;
        this.countResultReceiver = countResultReceiver;
        this.catalogRequestReceiver = catalogRequestReceiver;
        this.pendingDelivery = pendingDelivery;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        session.setTextMessageSizeLimit(properties.getMaxTextMessageSize());
        session.setBinaryMessageSizeLimit(properties.getMaxTextMessageSize());

        Map<String, String> attributes = handshakeAttributes(session);
        String declaredClientId = attributes.get(properties.getAuth().getClientIdParam());
        String token = attributes.get(properties.getAuth().getTokenParam());

        ClientAuthenticator.AuthResult result = authenticator.authenticate(declaredClientId, token, attributes);
        if (!result.authenticated()) {
            log.warn("Handshake rechazado sessionId={} remote={} motivo={}",
                    session.getId(), session.getRemoteAddress(), result.reason());
            session.close(CloseStatus.POLICY_VIOLATION.withReason(result.reason()));
            return;
        }
        ClientConnection connection = sessionManager.register(session, result.clientId(), attributes);
        // Lo que se difundio mientras esta APK estaba fuera se le entrega ahora. Va en otro
        // hilo para no alargar el handshake.
        pendingDelivery.ifPresent(servicio -> servicio.deliverToAsync(connection));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        sessionManager.touch(session.getId());
        String payload = message.getPayload();
        if (payload == null || payload.isBlank()) {
            return;
        }
        // Tres mensajes entrantes contemplados: el ACK opcional de una difusion, el
        // conteo terminado que la APK devuelve al cerrar el ciclico, y la solicitud de
        // catalogo con la que el dispositivo valida lo que escanea.
        try {
            JsonNode node = objectMapper.readTree(payload);
            String type = node.path("type").asText("");
            if ("ACK".equalsIgnoreCase(type)) {
                deliveryTracker.acknowledge(node.path("messageId").asText(null), clientIdOf(session));
                return;
            }
            if (CountResultReceiver.MESSAGE_TYPE.equalsIgnoreCase(type)) {
                Optional<ClientConnection> connection = sessionManager.find(session.getId());
                if (connection.isEmpty()) {
                    log.warn("Conteo recibido de una sesion no registrada sessionId={}", session.getId());
                    return;
                }
                countResultReceiver.receive(node, connection.get());
                return;
            }
            if (CatalogRequestReceiver.MESSAGE_TYPE.equalsIgnoreCase(type)) {
                Optional<ClientConnection> connection = sessionManager.find(session.getId());
                if (connection.isEmpty()) {
                    log.warn("Catalogo pedido por una sesion no registrada sessionId={}", session.getId());
                    return;
                }
                catalogRequestReceiver.receive(node, connection.get());
                return;
            }
            log.debug("Mensaje entrante ignorado sessionId={} type={}", session.getId(), type);
        } catch (Exception e) {
            // Un cliente que envia basura no puede tumbar la conexion ni el servicio.
            log.debug("Mensaje entrante no interpretable sessionId={} error={}", session.getId(), e.toString());
        }
    }

    @Override
    protected void handlePongMessage(WebSocketSession session, PongMessage message) {
        sessionManager.touch(session.getId());
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.warn("Error de transporte sessionId={} error={}", session.getId(), exception.toString());
        sessionManager.unregister(session.getId(), "error de transporte");
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        MDC.put(LogFields.SESSION_ID, session.getId());
        try {
            sessionManager.unregister(session.getId(), "cierre " + status.getCode());
        } finally {
            MDC.remove(LogFields.SESSION_ID);
        }
    }

    private String clientIdOf(WebSocketSession session) {
        return sessionManager.find(session.getId())
                .map(ClientConnection::clientId)
                .orElse("desconocido");
    }

    /**
     * Extrae los parametros del handshake. Las APK envian el identificador y el token
     * como query params porque los clientes WebSocket de Android no siempre permiten
     * cabeceras personalizadas.
     */
    private Map<String, String> handshakeAttributes(WebSocketSession session) {
        Map<String, String> attributes = new HashMap<>();
        String query = session.getUri() == null ? null : session.getUri().getQuery();
        if (query != null && !query.isBlank()) {
            for (String pair : query.split("&")) {
                int eq = pair.indexOf('=');
                if (eq > 0) {
                    attributes.put(pair.substring(0, eq), pair.substring(eq + 1));
                }
            }
        }
        List<String> userAgent = session.getHandshakeHeaders().get("User-Agent");
        if (userAgent != null && !userAgent.isEmpty()) {
            attributes.put("userAgent", userAgent.get(0));
        }
        return attributes;
    }
}
