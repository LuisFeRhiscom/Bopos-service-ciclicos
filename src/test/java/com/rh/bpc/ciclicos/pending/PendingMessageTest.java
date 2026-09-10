package com.rh.bpc.ciclicos.pending;

import static org.assertj.core.api.Assertions.assertThat;

import com.rh.bpc.ciclicos.dto.OutboundMessage;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PendingMessageTest {

    private static final Instant T0 = Instant.parse("2026-01-15T10:00:00Z");
    private static final long ACK_TIMEOUT = 30_000;
    private static final int MAX_ATTEMPTS = 3;

    private PendingMessage retenido(boolean ackRequired) {
        return PendingMessage.of(new OutboundMessage("msg-1", "CICLICOS_CSV", "{}", ackRequired), T0);
    }

    @Test
    @DisplayName("un cliente que nunca lo recibio siempre lo tiene pendiente")
    void unknownClientIsAlwaysPending() {
        assertThat(retenido(false).needsSend("apk-1", T0, ACK_TIMEOUT, MAX_ATTEMPTS)).isTrue();
    }

    @Test
    @DisplayName("sin ACK, escribirlo en el socket lo da por resuelto")
    void withoutAckDeliveredIsEnough() {
        PendingMessage message = retenido(false).with(ClientDelivery.delivered("apk-1", 1, T0));

        assertThat(message.needsSend("apk-1", T0.plus(Duration.ofHours(1)), ACK_TIMEOUT, MAX_ATTEMPTS)).isFalse();
    }

    @Test
    @DisplayName("un envio fallido se reintenta")
    void failedIsRetried() {
        PendingMessage message = retenido(false).with(ClientDelivery.failed("apk-1", 1, T0, "socket cerrado"));

        assertThat(message.needsSend("apk-1", T0, ACK_TIMEOUT, MAX_ATTEMPTS)).isTrue();
    }

    @Test
    @DisplayName("con ACK, lo entregado sigue pendiente hasta que vence el plazo")
    void withAckDeliveredWaitsForTimeout() {
        PendingMessage message = retenido(true).with(ClientDelivery.delivered("apk-1", 1, T0));

        assertThat(message.needsSend("apk-1", T0.plusSeconds(10), ACK_TIMEOUT, MAX_ATTEMPTS)).isFalse();
        assertThat(message.needsSend("apk-1", T0.plusSeconds(30), ACK_TIMEOUT, MAX_ATTEMPTS)).isTrue();
    }

    @Test
    @DisplayName("agotados los intentos, un envio fallido tampoco se reintenta")
    void failedStopsAfterMaxAttempts() {
        PendingMessage message = retenido(false)
                .with(ClientDelivery.failed("apk-1", MAX_ATTEMPTS, T0, "mensaje demasiado grande"));

        assertThat(message.needsSend("apk-1", T0.plusSeconds(600), ACK_TIMEOUT, MAX_ATTEMPTS)).isFalse();
    }

    @Test
    @DisplayName("con ACK, agotados los intentos deja de reintentarse")
    void withAckStopsAfterMaxAttempts() {
        PendingMessage message = retenido(true).with(ClientDelivery.delivered("apk-1", MAX_ATTEMPTS, T0));

        assertThat(message.needsSend("apk-1", T0.plusSeconds(600), ACK_TIMEOUT, MAX_ATTEMPTS)).isFalse();
    }

    @Test
    @DisplayName("el ACK cierra el reenvio para ese cliente y no para los demas")
    void ackSettlesOnlyThatClient() {
        PendingMessage message = retenido(true)
                .with(ClientDelivery.delivered("apk-1", 1, T0))
                .with(ClientDelivery.delivered("apk-2", 1, T0));
        message = message.with(message.deliveries().get("apk-1").acked(T0.plusSeconds(5)));

        Instant vencido = T0.plusSeconds(60);
        assertThat(message.needsSend("apk-1", vencido, ACK_TIMEOUT, MAX_ATTEMPTS)).isFalse();
        assertThat(message.needsSend("apk-2", vencido, ACK_TIMEOUT, MAX_ATTEMPTS)).isTrue();
        assertThat(message.confirmedCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("un mensaje difundido sin APK conectadas nunca queda resuelto")
    void broadcastWithoutClientsIsNeverSettled() {
        assertThat(retenido(false).settled()).isFalse();
    }

    @Test
    @DisplayName("vence por edad segun la ventana de retencion")
    void expiresByAge() {
        PendingMessage message = retenido(false);

        assertThat(message.expired(T0.plusSeconds(60), 120_000)).isFalse();
        assertThat(message.expired(T0.plusSeconds(180), 120_000)).isTrue();
    }
}
