package com.rh.bpc.ciclicos.websocket;

import com.rh.bpc.ciclicos.config.WebSocketProperties;
import com.rh.bpc.ciclicos.dto.ClientInfo;
import com.rh.bpc.ciclicos.models.ClientConnection;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

/**
 * Registro de las APK conectadas. Unica responsabilidad: saber quien esta vivo.
 *
 * <p>No parsea, no serializa y no decide que se envia; expone la lista de conexiones
 * para que {@link BroadcastService} las utilice.</p>
 */
@Component
public class ClientSessionManager {

    private static final Logger log = LoggerFactory.getLogger(ClientSessionManager.class);

    /** sessionId -> conexion. */
    private final Map<String, ClientConnection> connections = new ConcurrentHashMap<>();
    private final WebSocketProperties properties;
    private final Clock clock;

    public ClientSessionManager(WebSocketProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    public ClientConnection register(WebSocketSession session, String clientId, Map<String, String> attributes) {
        ClientConnection connection = new ClientConnection(clientId, session, clock.instant(), attributes);
        connections.put(session.getId(), connection);
        log.info("APK conectada clientId={} sessionId={} remote={} activos={}",
                clientId, connection.sessionId(), connection.remoteAddress(), connections.size());
        return connection;
    }

    public void unregister(String sessionId, String reason) {
        ClientConnection removed = connections.remove(sessionId);
        if (removed != null) {
            log.info("APK desconectada clientId={} sessionId={} motivo={} conectadaPor={}s activos={}",
                    removed.clientId(), sessionId, reason,
                    Duration.between(removed.connectedAt(), clock.instant()).toSeconds(), connections.size());
        }
    }

    public void touch(String sessionId) {
        ClientConnection connection = connections.get(sessionId);
        if (connection != null) {
            connection.touch(clock.instant());
        }
    }

    /** Conexion registrada para una sesion, este abierta o no. */
    public Optional<ClientConnection> find(String sessionId) {
        return Optional.ofNullable(connections.get(sessionId));
    }

    /** Conexiones abiertas en este instante. La coleccion devuelta es una instantanea. */
    public List<ClientConnection> activeConnections() {
        return connections.values().stream().filter(ClientConnection::isOpen).toList();
    }

    public int activeCount() {
        return (int) connections.values().stream().filter(ClientConnection::isOpen).count();
    }

    public List<ClientInfo> describeClients() {
        return connections.values().stream()
                .map(c -> new ClientInfo(c.clientId(), c.sessionId(), c.remoteAddress(), c.connectedAt(), c.lastSeen()))
                .toList();
    }

    /**
     * Elimina conexiones muertas: sesiones ya cerradas y sesiones sin trafico durante
     * mas de {@code websocket.heartbeat.idle-timeout-ms}. Una APK que pierde cobertura
     * no siempre cierra el socket, por eso no basta con {@code session.isOpen()}.
     *
     * @return numero de conexiones expulsadas
     */
    public int evictDeadConnections() {
        Instant now = clock.instant();
        long idleTimeout = properties.getHeartbeat().getIdleTimeoutMs();
        int evicted = 0;

        for (ClientConnection connection : List.copyOf(connections.values())) {
            if (!connection.isOpen()) {
                unregister(connection.sessionId(), "socket cerrado");
                evicted++;
                continue;
            }
            long idleMs = Duration.between(connection.lastSeen(), now).toMillis();
            if (idleMs > idleTimeout) {
                closeQuietly(connection, CloseStatus.SESSION_NOT_RELIABLE);
                unregister(connection.sessionId(), "inactiva " + idleMs + "ms");
                evicted++;
            }
        }
        return evicted;
    }

    /** Envia un ping a cada conexion viva; las que fallan quedan marcadas para expulsion. */
    public void pingAll() {
        for (ClientConnection connection : activeConnections()) {
            try {
                connection.sendPing(properties.getSendTimeoutMs());
            } catch (IOException | RuntimeException e) {
                log.warn("Ping fallido clientId={} sessionId={} error={}",
                        connection.clientId(), connection.sessionId(), e.toString());
                closeQuietly(connection, CloseStatus.SESSION_NOT_RELIABLE);
                unregister(connection.sessionId(), "ping fallido");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    public void closeAll(CloseStatus status) {
        Collection<ClientConnection> all = List.copyOf(connections.values());
        for (ClientConnection connection : all) {
            closeQuietly(connection, status);
        }
        connections.clear();
    }

    private void closeQuietly(ClientConnection connection, CloseStatus status) {
        try {
            if (connection.isOpen()) {
                connection.session().close(status);
            }
        } catch (IOException | RuntimeException e) {
            log.debug("Cierre de sesion con error sessionId={} error={}", connection.sessionId(), e.toString());
        }
    }
}
