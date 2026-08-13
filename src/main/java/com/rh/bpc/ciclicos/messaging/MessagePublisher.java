package com.rh.bpc.ciclicos.messaging;

import com.rh.bpc.ciclicos.dto.BroadcastReport;
import com.rh.bpc.ciclicos.dto.OutboundMessage;

/**
 * Puerto de distribucion. El orquestador solo conoce esta interfaz, por lo que agregar
 * MQTT o Kafka consiste en publicar otro bean; no se modifica el pipeline.
 */
public interface MessagePublisher {

    /** Identificador del transporte, por ejemplo {@code websocket}. */
    String channel();

    /** Envia el mensaje a todos los destinatarios activos del canal. */
    BroadcastReport publish(OutboundMessage message);
}
