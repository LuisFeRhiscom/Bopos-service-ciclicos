package com.rh.bpc.ciclicos.pending;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.rh.bpc.ciclicos.config.WebSocketProperties;
import com.rh.bpc.ciclicos.dto.BroadcastReport;
import com.rh.bpc.ciclicos.dto.DeliveryOutcome;
import com.rh.bpc.ciclicos.dto.OutboundMessage;
import com.rh.bpc.ciclicos.metrics.ProcessingMetrics;
import com.rh.bpc.ciclicos.models.ClientConnection;
import com.rh.bpc.ciclicos.websocket.BroadcastService;
import com.rh.bpc.ciclicos.websocket.ClientSessionManager;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

class PendingDeliveryServiceTest {

    private static final Instant T0 = Instant.parse("2026-01-15T10:00:00Z");

    @TempDir
    Path spool;

    private WebSocketProperties properties;
    private FilePendingMessageStore store;
    private ClientSessionManager sessionManager;
    private PendingDeliveryService service;

    @BeforeEach
    void setUp() {
        properties = new WebSocketProperties();
        properties.getPending().setPath(spool);
        Clock clock = Clock.fixed(T0, ZoneOffset.UTC);

        store = new FilePendingMessageStore(properties, new ObjectMapper().registerModule(new JavaTimeModule()));
        store.load();
        sessionManager = new ClientSessionManager(properties, clock);
        service = new PendingDeliveryService(store, new BroadcastService(sessionManager, properties),
                new ProcessingMetrics(new SimpleMeterRegistry()), clock);
    }

    private ClientConnection conectar(String sessionId, String clientId, WebSocketSession session) {
        when(session.getId()).thenReturn(sessionId);
        when(session.isOpen()).thenReturn(true);
        when(session.getRemoteAddress()).thenReturn(new InetSocketAddress("10.0.0.5", 55000));
        return sessionManager.register(session, clientId, Map.of());
    }

    private void difundirSinNadie(String id) {
        store.record(new OutboundMessage(id, "CICLICOS_CSV", "{\"messageId\":\"" + id + "\"}", false),
                new BroadcastReport(id, "websocket", List.of(), Duration.ZERO), T0);
    }

    @Test
    @DisplayName("la APK que conecta despues recibe el conteo que se difundio sin ella")
    void deliversWhatWasBroadcastWhileOffline() throws Exception {
        difundirSinNadie("msg-1");
        WebSocketSession session = mock(WebSocketSession.class);

        int entregados = service.deliverTo(conectar("s1", "apk-1", session));

        assertThat(entregados).isEqualTo(1);
        verify(session).sendMessage(new TextMessage("{\"messageId\":\"msg-1\"}"));
        assertThat(store.pendingFor("apk-1", T0)).isEmpty();
    }

    @Test
    @DisplayName("no reenvia lo que ese cliente ya tiene")
    void doesNotResendWhatClientAlreadyHas() throws Exception {
        store.record(new OutboundMessage("msg-1", "CICLICOS_CSV", "{}", false),
                new BroadcastReport("msg-1", "websocket", List.of(DeliveryOutcome.ok("apk-1", "s0")), Duration.ZERO),
                T0);
        WebSocketSession session = mock(WebSocketSession.class);

        assertThat(service.deliverTo(conectar("s1", "apk-1", session))).isZero();
        verify(session, never()).sendMessage(any());
    }

    @Test
    @DisplayName("un fallo de escritura detiene la pasada y deja el resto pendiente")
    void stopsOnWriteFailure() throws Exception {
        difundirSinNadie("msg-1");
        difundirSinNadie("msg-2");
        WebSocketSession session = mock(WebSocketSession.class);
        doThrow(new IOException("socket cerrado")).when(session).sendMessage(any());

        assertThat(service.deliverTo(conectar("s1", "apk-1", session))).isZero();
        assertThat(store.pendingFor("apk-1", T0)).hasSize(2);
    }

    @Test
    @DisplayName("entrega en orden cronologico")
    void deliversInOrder() {
        store.record(new OutboundMessage("msg-2", "CICLICOS_CSV", "{\"n\":2}", false),
                new BroadcastReport("msg-2", "websocket", List.of(), Duration.ZERO), T0.plusSeconds(10));
        store.record(new OutboundMessage("msg-1", "CICLICOS_CSV", "{\"n\":1}", false),
                new BroadcastReport("msg-1", "websocket", List.of(), Duration.ZERO), T0);
        WebSocketSession session = mock(WebSocketSession.class);

        assertThat(service.deliverTo(conectar("s1", "apk-1", session))).isEqualTo(2);
        assertThat(store.pendingFor("apk-1", T0)).isEmpty();
    }


    @Test
    @DisplayName("el enganche del handshake y el barrido no entregan el mismo mensaje dos veces")
    void doesNotDeliverTwiceWhenTwoPassesOverlap() throws Exception {
        difundirSinNadie("msg-1");
        CountDownLatch dentro = new CountDownLatch(1);
        CountDownLatch soltar = new CountDownLatch(1);
        AtomicInteger envios = new AtomicInteger();

        WebSocketSession session = mock(WebSocketSession.class);
        doAnswer(invocacion -> {
            envios.incrementAndGet();
            dentro.countDown();
            soltar.await(5, TimeUnit.SECONDS);
            return null;
        }).when(session).sendMessage(any());
        ClientConnection connection = conectar("s1", "apk-1", session);

        Thread primera = new Thread(() -> service.deliverTo(connection));
        primera.start();
        assertThat(dentro.await(5, TimeUnit.SECONDS)).isTrue();

        // El barrido pasa mientras la primera entrega sigue escribiendo en el socket.
        assertThat(service.deliverTo(connection)).isZero();

        soltar.countDown();
        primera.join(5000);
        assertThat(envios.get()).isEqualTo(1);
    }
}
