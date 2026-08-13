package com.rh.bpc.ciclicos.websocket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rh.bpc.ciclicos.config.WebSocketProperties;
import com.rh.bpc.ciclicos.models.ClientConnection;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

class ClientSessionManagerTest {

    private static final Instant T0 = Instant.parse("2026-08-04T15:00:00Z");

    private WebSocketProperties properties;
    private MutableClock clock;
    private ClientSessionManager manager;

    /** Reloj controlable para simular inactividad sin dormir el hilo. */
    private static final class MutableClock extends Clock {
        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @BeforeEach
    void setUp() {
        properties = new WebSocketProperties();
        properties.getHeartbeat().setIdleTimeoutMs(60_000);
        clock = new MutableClock(T0);
        manager = new ClientSessionManager(properties, clock);
    }

    private WebSocketSession openSession(String id) {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(id);
        when(session.isOpen()).thenReturn(true);
        when(session.getRemoteAddress()).thenReturn(new InetSocketAddress("10.0.0.5", 55000));
        return session;
    }

    @Test
    @DisplayName("acepta multiples conexiones simultaneas y las lista")
    void registersMultipleClients() {
        manager.register(openSession("s1"), "apk-1", Map.of());
        manager.register(openSession("s2"), "apk-2", Map.of());

        assertThat(manager.activeCount()).isEqualTo(2);
        assertThat(manager.describeClients()).extracting("clientId").containsExactlyInAnyOrder("apk-1", "apk-2");
    }

    @Test
    @DisplayName("al desconectarse un cliente se elimina del registro")
    void unregistersOnDisconnect() {
        manager.register(openSession("s1"), "apk-1", Map.of());

        manager.unregister("s1", "cierre normal");

        assertThat(manager.activeCount()).isZero();
    }

    @Test
    @DisplayName("expulsa sesiones cuyo socket ya esta cerrado")
    void evictsClosedSessions() {
        WebSocketSession session = openSession("s1");
        manager.register(session, "apk-1", Map.of());
        when(session.isOpen()).thenReturn(false);

        assertThat(manager.evictDeadConnections()).isEqualTo(1);
        assertThat(manager.activeCount()).isZero();
    }

    @Test
    @DisplayName("expulsa conexiones sin trafico mas alla del idle timeout")
    void evictsIdleConnections() throws Exception {
        WebSocketSession session = openSession("s1");
        manager.register(session, "apk-1", Map.of());

        clock.advance(Duration.ofMinutes(5));

        assertThat(manager.evictDeadConnections()).isEqualTo(1);
        assertThat(manager.activeCount()).isZero();
        verify(session).close(any(CloseStatus.class));
    }

    @Test
    @DisplayName("el trafico del cliente renueva su marca de actividad")
    void touchKeepsConnectionAlive() {
        manager.register(openSession("s1"), "apk-1", Map.of());

        clock.advance(Duration.ofSeconds(50));
        manager.touch("s1");
        clock.advance(Duration.ofSeconds(50));

        assertThat(manager.evictDeadConnections()).isZero();
        assertThat(manager.activeCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("un ping fallido retira la conexion muerta")
    void failedPingEvictsConnection() throws Exception {
        WebSocketSession session = openSession("s1");
        doThrow(new IOException("socket roto")).when(session).sendMessage(any());
        manager.register(session, "apk-1", Map.of());

        manager.pingAll();

        assertThat(manager.activeCount()).isZero();
    }

    @Test
    @DisplayName("cerrar todo desconecta a cada cliente registrado")
    void closeAllClosesEverySession() throws Exception {
        WebSocketSession s1 = openSession("s1");
        WebSocketSession s2 = openSession("s2");
        manager.register(s1, "apk-1", Map.of());
        manager.register(s2, "apk-2", Map.of());

        manager.closeAll(CloseStatus.GOING_AWAY);

        verify(s1, times(1)).close(CloseStatus.GOING_AWAY);
        verify(s2, times(1)).close(CloseStatus.GOING_AWAY);
        assertThat(manager.activeCount()).isZero();
    }

    @Test
    @DisplayName("cada conexion conserva su identidad y metadatos")
    void keepsClientMetadata() {
        ClientConnection connection = manager.register(openSession("s1"), "apk-1",
                Map.of("userAgent", "okhttp/4.12"));

        assertThat(connection.clientId()).isEqualTo("apk-1");
        assertThat(connection.sessionId()).isEqualTo("s1");
        assertThat(connection.connectedAt()).isEqualTo(T0);
        assertThat(connection.attributes()).containsEntry("userAgent", "okhttp/4.12");
        assertThat(connection.remoteAddress()).contains("10.0.0.5");
    }
}
