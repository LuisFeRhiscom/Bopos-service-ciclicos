package com.rh.bpc.ciclicos.dto;

/**
 * Mensaje ya serializado, listo para cualquier transporte (WebSocket hoy; MQTT o Kafka
 * despues). El publicador no vuelve a serializar ni conoce el dominio.
 *
 * @param messageId   identificador del mensaje
 * @param type        tipo logico
 * @param payload     cuerpo JSON serializado
 * @param ackRequired si se espera confirmacion del receptor
 */
public record OutboundMessage(String messageId, String type, String payload, boolean ackRequired) {

    public int payloadSize() {
        return payload.length();
    }
}
