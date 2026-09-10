package com.rh.bpc.ciclicos.pending;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.rh.bpc.ciclicos.config.WebSocketProperties;
import com.rh.bpc.ciclicos.dto.BroadcastReport;
import com.rh.bpc.ciclicos.dto.DeliveryOutcome;
import com.rh.bpc.ciclicos.dto.OutboundMessage;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FilePendingMessageStoreTest {

    private static final Instant T0 = Instant.parse("2026-01-15T10:00:00Z");

    @TempDir
    Path spool;

    private WebSocketProperties properties;
    private ObjectMapper objectMapper;
    private FilePendingMessageStore store;

    @BeforeEach
    void setUp() {
        properties = new WebSocketProperties();
        properties.getPending().setPath(spool);
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        store = nuevoStore();
    }

    private FilePendingMessageStore nuevoStore() {
        FilePendingMessageStore creado = new FilePendingMessageStore(properties, objectMapper);
        creado.load();
        return creado;
    }

    private OutboundMessage mensaje(String id, boolean ackRequired) {
        return new OutboundMessage(id, "CICLICOS_CSV", "{\"messageId\":\"" + id + "\"}", ackRequired);
    }

    private BroadcastReport reporte(String id, DeliveryOutcome... outcomes) {
        return new BroadcastReport(id, "websocket", List.of(outcomes), Duration.ofMillis(5));
    }

    @Test
    @DisplayName("un mensaje difundido sin APK conectadas queda pendiente para quien se conecte")
    void broadcastWithoutClientsStaysPending() {
        store.record(mensaje("msg-1", false), reporte("msg-1"), T0);

        assertThat(store.size()).isEqualTo(1);
        assertThat(store.pendingFor("apk-tarde", T0)).extracting(PendingMessage::messageId).containsExactly("msg-1");
        assertThat(store.payloadOf("msg-1")).contains("{\"messageId\":\"msg-1\"}");
    }

    @Test
    @DisplayName("quien ya lo recibio no vuelve a recibirlo")
    void deliveredClientIsNotPending() {
        store.record(mensaje("msg-1", false), reporte("msg-1", DeliveryOutcome.ok("apk-1", "s1")), T0);

        assertThat(store.pendingFor("apk-1", T0)).isEmpty();
        assertThat(store.pendingFor("apk-2", T0)).hasSize(1);
    }

    @Test
    @DisplayName("a quien le fallo el envio se le reintenta")
    void failedClientIsPending() {
        store.record(mensaje("msg-1", false),
                reporte("msg-1", DeliveryOutcome.failed("apk-1", "s1", "socket cerrado")), T0);

        assertThat(store.pendingFor("apk-1", T0)).hasSize(1);
    }

    @Test
    @DisplayName("el spool sobrevive a un reinicio del servicio")
    void survivesRestart() {
        store.record(mensaje("msg-1", false), reporte("msg-1", DeliveryOutcome.ok("apk-1", "s1")), T0);

        FilePendingMessageStore reiniciado = nuevoStore();

        assertThat(reiniciado.size()).isEqualTo(1);
        assertThat(reiniciado.pendingFor("apk-1", T0)).isEmpty();
        assertThat(reiniciado.pendingFor("apk-2", T0)).hasSize(1);
        assertThat(reiniciado.payloadOf("msg-1")).isPresent();
    }

    @Test
    @DisplayName("el ACK cierra el pendiente y se conserva tras reiniciar")
    void ackIsPersisted() {
        properties.getAck().setEnabled(true);
        store.record(mensaje("msg-1", true), reporte("msg-1", DeliveryOutcome.ok("apk-1", "s1")), T0);

        assertThat(store.markAcked("msg-1", "apk-1", T0.plusSeconds(2))).isTrue();

        assertThat(nuevoStore().pendingFor("apk-1", T0.plusSeconds(600))).isEmpty();
    }

    @Test
    @DisplayName("el ACK de un mensaje ya purgado se rechaza sin romper nada")
    void ackOfUnknownMessage() {
        assertThat(store.markAcked("msg-desconocido", "apk-1", T0)).isFalse();
    }

    @Test
    @DisplayName("con ACK, agotados los intentos se deja de reintentar")
    void exhaustStopsRetrying() {
        properties.getAck().setEnabled(true);
        properties.getPending().setMaxAttempts(2);
        store.record(mensaje("msg-1", true), reporte("msg-1", DeliveryOutcome.ok("apk-1", "s1")), T0);
        store.markDelivered("msg-1", "apk-1", T0.plusSeconds(31));

        Instant vencido = T0.plusSeconds(120);
        assertThat(store.pendingFor("apk-1", vencido)).isEmpty();
        assertThat(store.exhaust(vencido)).isEqualTo(1);
        assertThat(store.exhaust(vencido)).isZero();
    }

    @Test
    @DisplayName("sin ACK, lo ya entregado no se agota")
    void exhaustLeavesDeliveredAloneWithoutAck() {
        properties.getPending().setMaxAttempts(1);
        store.record(mensaje("msg-1", false), reporte("msg-1", DeliveryOutcome.ok("apk-1", "s1")), T0);

        assertThat(store.exhaust(T0.plusSeconds(600))).isZero();
    }

    @Test
    @DisplayName("un envio que siempre falla se abandona en vez de reintentarse en cada reconexion")
    void exhaustStopsRetryingAPoisonMessage() {
        properties.getPending().setMaxAttempts(2);
        store.record(mensaje("msg-1", false),
                reporte("msg-1", DeliveryOutcome.failed("apk-1", "s1", "mensaje demasiado grande")), T0);
        assertThat(store.pendingFor("apk-1", T0)).hasSize(1);

        store.markFailed("msg-1", "apk-1", T0.plusSeconds(10), "mensaje demasiado grande");

        assertThat(store.pendingFor("apk-1", T0.plusSeconds(20))).isEmpty();
        assertThat(store.exhaust(T0.plusSeconds(20))).isEqualTo(1);
        assertThat(store.exhaust(T0.plusSeconds(20))).isZero();
    }

    @Test
    @DisplayName("la purga descarta lo vencido y borra sus archivos")
    void purgeRemovesExpired() throws IOException {
        properties.getPending().setRetentionMs(60_000);
        store.record(mensaje("msg-1", false), reporte("msg-1"), T0);

        assertThat(store.purge(T0.plusSeconds(30))).isZero();
        assertThat(store.purge(T0.plusSeconds(120))).isEqualTo(1);
        assertThat(store.size()).isZero();
        assertThat(store.payloadOf("msg-1")).isEmpty();
        try (var archivos = java.nio.file.Files.list(spool)) {
            assertThat(archivos).isEmpty();
        }
    }

    @Test
    @DisplayName("la purga respeta el tope de mensajes descartando los mas antiguos")
    void purgeRespectsMaxMessages() {
        properties.getPending().setMaxMessages(2);
        store.record(mensaje("msg-1", false), reporte("msg-1"), T0);
        store.record(mensaje("msg-2", false), reporte("msg-2"), T0.plusSeconds(10));
        store.record(mensaje("msg-3", false), reporte("msg-3"), T0.plusSeconds(20));

        assertThat(store.purge(T0.plusSeconds(30))).isEqualTo(1);
        assertThat(store.pendingFor("apk-1", T0.plusSeconds(30)))
                .extracting(PendingMessage::messageId).containsExactly("msg-2", "msg-3");
    }

    @Test
    @DisplayName("los pendientes salen del mas antiguo al mas reciente y acotados por pasada")
    void pendingIsOrderedAndCapped() {
        properties.getPending().setMaxPerPass(2);
        store.record(mensaje("msg-3", false), reporte("msg-3"), T0.plusSeconds(20));
        store.record(mensaje("msg-1", false), reporte("msg-1"), T0);
        store.record(mensaje("msg-2", false), reporte("msg-2"), T0.plusSeconds(10));

        assertThat(store.pendingFor("apk-1", T0.plusSeconds(30)))
                .extracting(PendingMessage::messageId).containsExactly("msg-1", "msg-2");
    }

    @Test
    @DisplayName("reprocesar el mismo archivo no duplica el retenido ni pierde el estado previo")
    void reprocessingKeepsState() {
        store.record(mensaje("msg-1", false), reporte("msg-1", DeliveryOutcome.ok("apk-1", "s1")), T0);
        store.record(mensaje("msg-1", false), reporte("msg-1", DeliveryOutcome.ok("apk-2", "s2")), T0.plusSeconds(5));

        assertThat(store.size()).isEqualTo(1);
        assertThat(store.pendingFor("apk-1", T0.plusSeconds(5))).isEmpty();
        assertThat(store.pendingFor("apk-2", T0.plusSeconds(5))).isEmpty();
    }

    @Test
    @DisplayName("el spool tambien se acota por disco, no solo por numero de mensajes")
    void purgeHonoursMaxBytes() {
        // Doscientos conteos pequenos caben; tres grandes no tienen por que.
        String cuerpo = "x".repeat(4096);
        properties.getPending().setMaxBytes(9000);

        for (int i = 1; i <= 3; i++) {
            String id = "msg-" + i;
            store.record(new OutboundMessage(id, "CICLICOS_CSV", cuerpo, false), reporte(id),
                    T0.plusSeconds(i));
        }

        assertThat(store.purge(T0.plusSeconds(10))).isEqualTo(1);
        // Cae el mas antiguo, que es el que menos falta hace.
        assertThat(store.pendingFor("apk-1", T0.plusSeconds(10)))
                .extracting(PendingMessage::messageId).containsExactly("msg-2", "msg-3");
    }

    @Test
    @DisplayName("el tope de disco no descarta nada mientras quepa")
    void purgeKeepsEverythingUnderMaxBytes() {
        properties.getPending().setMaxBytes(1024 * 1024);
        store.record(mensaje("msg-1", false), reporte("msg-1"), T0);

        assertThat(store.purge(T0.plusSeconds(10))).isZero();
        assertThat(store.size()).isEqualTo(1);
    }
}
