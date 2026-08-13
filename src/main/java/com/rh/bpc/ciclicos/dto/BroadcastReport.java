package com.rh.bpc.ciclicos.dto;

import java.time.Duration;
import java.util.List;

/**
 * Resumen del broadcast de un mensaje: a cuantos clientes se dirigio, cuales lo
 * recibieron y cuales fallaron. Es la entrada natural de un futuro mecanismo de
 * reintentos o de una cola de pendientes por cliente.
 *
 * @param messageId identificador del mensaje distribuido
 * @param channel   transporte utilizado, por ejemplo {@code websocket}
 * @param outcomes  resultado por cliente
 * @param duration  tiempo total del broadcast
 */
public record BroadcastReport(String messageId, String channel, List<DeliveryOutcome> outcomes, Duration duration) {

    public BroadcastReport {
        outcomes = List.copyOf(outcomes);
    }

    public static BroadcastReport empty(String messageId, String channel) {
        return new BroadcastReport(messageId, channel, List.of(), Duration.ZERO);
    }

    public int targeted() {
        return outcomes.size();
    }

    public long delivered() {
        return outcomes.stream().filter(DeliveryOutcome::delivered).count();
    }

    public long failed() {
        return targeted() - delivered();
    }

    public List<DeliveryOutcome> failures() {
        return outcomes.stream().filter(o -> !o.delivered()).toList();
    }
}
