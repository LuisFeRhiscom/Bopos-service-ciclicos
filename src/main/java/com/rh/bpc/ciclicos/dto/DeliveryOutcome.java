package com.rh.bpc.ciclicos.dto;

/**
 * Resultado del envio a un cliente concreto.
 *
 * @param clientId  identificador logico de la APK
 * @param sessionId identificador de la sesion WebSocket
 * @param delivered true si el mensaje se escribio en el socket
 * @param error     descripcion del fallo cuando {@code delivered} es false
 */
public record DeliveryOutcome(String clientId, String sessionId, boolean delivered, String error) {

    public static DeliveryOutcome ok(String clientId, String sessionId) {
        return new DeliveryOutcome(clientId, sessionId, true, null);
    }

    public static DeliveryOutcome failed(String clientId, String sessionId, String error) {
        return new DeliveryOutcome(clientId, sessionId, false, error);
    }
}
