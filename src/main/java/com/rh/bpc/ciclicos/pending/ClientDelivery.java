package com.rh.bpc.ciclicos.pending;

import java.time.Instant;

/**
 * Estado de un mensaje retenido respecto a un cliente concreto.
 *
 * @param clientId    identificador logico de la APK
 * @param status      resultado del ultimo intento
 * @param attempts    envios realizados a este cliente
 * @param lastAttempt marca del ultimo envio
 * @param confirmedAt marca del ACK, null mientras no llegue
 * @param error       motivo del ultimo fallo, null si el envio salio bien
 */
public record ClientDelivery(String clientId, Status status, int attempts, Instant lastAttempt,
                             Instant confirmedAt, String error) {

    /**
     * Estados posibles.
     *
     * <p>{@code DELIVERED} significa escrito en el socket, no leido por la APK. Sin ACK
     * habilitado no hay forma de distinguirlos y se da por bueno; con ACK habilitado es
     * un estado intermedio que se reintenta hasta convertirse en {@code ACKED}.</p>
     */
    public enum Status { DELIVERED, ACKED, FAILED, EXHAUSTED }

    public static ClientDelivery delivered(String clientId, int attempts, Instant at) {
        return new ClientDelivery(clientId, Status.DELIVERED, attempts, at, null, null);
    }

    public static ClientDelivery failed(String clientId, int attempts, Instant at, String error) {
        return new ClientDelivery(clientId, Status.FAILED, attempts, at, null, error);
    }

    public ClientDelivery acked(Instant at) {
        return new ClientDelivery(clientId, Status.ACKED, attempts, lastAttempt, at, null);
    }

    public ClientDelivery exhausted() {
        return new ClientDelivery(clientId, Status.EXHAUSTED, attempts, lastAttempt, null, error);
    }

    public boolean confirmed() {
        return status == Status.ACKED;
    }

    /** Ya no se reintenta: o se confirmo, o se agotaron los intentos. */
    public boolean settled() {
        return status == Status.ACKED || status == Status.EXHAUSTED;
    }
}
