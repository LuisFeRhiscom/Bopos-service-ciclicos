package com.rh.bpc.ciclicos.pending;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.rh.bpc.ciclicos.dto.OutboundMessage;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Metadatos de un mensaje difundido que se conserva para poder reenviarlo.
 *
 * <p>No lleva el cuerpo. Un conteo admite hasta {@code csv.max-file-bytes} (32 MiB por
 * defecto) y el spool retiene {@code websocket.pending.max-messages}: mantenerlos todos
 * en memoria agotaria el heap del servicio. El cuerpo vive en disco y
 * {@link PendingMessageStore#payloadOf(String)} lo lee en el momento del envio.</p>
 *
 * @param messageId   identificador del mensaje, estable entre reprocesos del mismo archivo
 * @param type        tipo logico, para diagnostico
 * @param ackRequired si se exige confirmacion explicita de la APK
 * @param createdAt   momento de la primera difusion, base de la ventana de retencion
 * @param deliveries  estado por cliente
 */
public record PendingMessage(String messageId, String type, boolean ackRequired, Instant createdAt,
                             Map<String, ClientDelivery> deliveries) {

    public PendingMessage {
        deliveries = deliveries == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(deliveries));
    }

    public static PendingMessage of(OutboundMessage message, Instant now) {
        return new PendingMessage(message.messageId(), message.type(), message.ackRequired(), now, Map.of());
    }

    /** Copia con el estado de un cliente reemplazado. */
    public PendingMessage with(ClientDelivery delivery) {
        Map<String, ClientDelivery> copia = new LinkedHashMap<>(deliveries);
        copia.put(delivery.clientId(), delivery);
        return new PendingMessage(messageId, type, ackRequired, createdAt, copia);
    }

    /** Reconstruye el mensaje enviable uniendo estos metadatos con el cuerpo leido del spool. */
    @JsonIgnore
    public OutboundMessage toOutbound(String payload) {
        return new OutboundMessage(messageId, type, payload, ackRequired);
    }

    public boolean expired(Instant now, long retentionMs) {
        return Duration.between(createdAt, now).toMillis() > retentionMs;
    }

    /**
     * Decide si hay que enviarlo a un cliente.
     *
     * <p>Es el unico criterio del modulo: la cola de pendientes y el reintento por ACK son
     * la misma pregunta hecha en momentos distintos. Sin ACK basta con no haberlo entregado
     * nunca, o haber fallado al intentarlo. Con ACK, un envio escrito en el socket sigue
     * pendiente hasta que llegue la confirmacion, y se repite cada {@code ackTimeoutMs}
     * mientras queden intentos.</p>
     *
     * @param maxAttempts tope de envios a un mismo cliente. Acota los dos caminos: un fallo
     *                    de escritura expulsa la sesion, pero la APK reconecta y volveria a
     *                    intentarlo indefinidamente si el mensaje fuera de los que nunca
     *                    puede aceptar
     */
    public boolean needsSend(String clientId, Instant now, long ackTimeoutMs, int maxAttempts) {
        ClientDelivery delivery = deliveries.get(clientId);
        if (delivery == null) {
            return true;
        }
        if (delivery.settled() || delivery.attempts() >= maxAttempts) {
            return false;
        }
        if (delivery.status() == ClientDelivery.Status.FAILED) {
            return true;
        }
        if (!ackRequired) {
            return false;
        }
        return Duration.between(delivery.lastAttempt(), now).toMillis() >= ackTimeoutMs;
    }

    /** Intentos ya realizados con un cliente. */
    public int attemptsFor(String clientId) {
        ClientDelivery delivery = deliveries.get(clientId);
        return delivery == null ? 0 : delivery.attempts();
    }

    /**
     * true si ningun cliente lo tiene sin resolver. No implica que lo haya recibido
     * alguien: un mensaje difundido sin APK conectadas no tiene ninguna entrega
     * registrada y nunca esta {@code settled}, que es justo lo que lo mantiene en el
     * spool hasta que aparezca un dispositivo.
     */
    @JsonIgnore
    public boolean settled() {
        return !deliveries.isEmpty() && deliveries.values().stream().allMatch(ClientDelivery::settled);
    }

    @JsonIgnore
    public long confirmedCount() {
        return deliveries.values().stream().filter(ClientDelivery::confirmed).count();
    }
}
