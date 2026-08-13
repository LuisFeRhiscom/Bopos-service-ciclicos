package com.rh.bpc.ciclicos.websocket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rh.bpc.ciclicos.config.WebSocketProperties;
import com.rh.bpc.ciclicos.dto.BroadcastReport;
import com.rh.bpc.ciclicos.dto.OutboundMessage;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Clock;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

class BroadcastServiceTest {

    private ClientSessionManager sessionManager;
    private BroadcastService broadcastService;

    private final OutboundMessage message =
            new OutboundMessage("msg-1", "CICLICOS_CSV", "{\"recordCount\":2}", false);

    @BeforeEach
    void setUp() {
        WebSocketProperties properties = new WebSocketProperties();
        sessionManager = new ClientSessionManager(properties, Clock.systemUTC());
        broadcastService = new BroadcastService(sessionManager, properties);
    }

    private WebSocketSession register(String sessionId, String clientId) {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(sessionId);
        when(session.isOpen()).thenReturn(true);
        when(session.getRemoteAddress()).thenReturn(new InetSocketAddress("10.0.0.5", 55000));
        sessionManager.register(session, clientId, Map.of());
        return session;
    }

    @Test
    @DisplayName("envia el mismo JSON a todas las APK conectadas")
    void broadcastsToAllClients() throws Exception {
        WebSocketSession s1 = register("s1", "apk-1");
        WebSocketSession s2 = register("s2", "apk-2");

        BroadcastReport report = broadcastService.publish(message);

        assertThat(report.targeted()).isEqualTo(2);
        assertThat(report.delivered()).isEqualTo(2);
        assertThat(report.failed()).isZero();

        ArgumentCaptor<WebSocketMessage<?>> captor = ArgumentCaptor.forClass(WebSocketMessage.class);
        verify(s1).sendMessage(captor.capture());
        verify(s2).sendMessage(any());
        assertThat(((TextMessage) captor.getValue()).getPayload()).isEqualTo(message.payload());
    }

    @Test
    @DisplayName("confirma que clientes recibieron la informacion")
    void reportsPerClientDelivery() {
        register("s1", "apk-1");
        register("s2", "apk-2");

        BroadcastReport report = broadcastService.publish(message);

        assertThat(report.outcomes()).extracting("clientId").containsExactlyInAnyOrder("apk-1", "apk-2");
        assertThat(report.outcomes()).allMatch(outcome -> outcome.delivered());
        assertThat(report.messageId()).isEqualTo("msg-1");
        assertThat(report.channel()).isEqualTo("websocket");
    }

    @Test
    @DisplayName("el fallo de un cliente no impide la entrega al resto")
    void oneFailureDoesNotBlockOthers() throws Exception {
        WebSocketSession broken = register("s1", "apk-rota");
        doThrow(new IOException("conexion perdida")).when(broken).sendMessage(any());
        WebSocketSession healthy = register("s2", "apk-sana");

        BroadcastReport report = broadcastService.publish(message);

        assertThat(report.delivered()).isEqualTo(1);
        assertThat(report.failed()).isEqualTo(1);
        assertThat(report.failures()).extracting("clientId").containsExactly("apk-rota");
        verify(healthy).sendMessage(any());
    }

    @Test
    @DisplayName("la conexion que falla se retira del registro")
    void failedClientIsEvicted() throws Exception {
        WebSocketSession broken = register("s1", "apk-rota");
        doThrow(new IOException("conexion perdida")).when(broken).sendMessage(any());

        broadcastService.publish(message);

        assertThat(sessionManager.activeCount()).isZero();
    }

    @Test
    @DisplayName("sin clientes conectados el broadcast se registra vacio y no falla")
    void broadcastWithoutClients() {
        BroadcastReport report = broadcastService.publish(message);

        assertThat(report.targeted()).isZero();
        assertThat(report.delivered()).isZero();
        assertThat(report.messageId()).isEqualTo("msg-1");
    }
}
