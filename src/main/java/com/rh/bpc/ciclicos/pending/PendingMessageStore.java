package com.rh.bpc.ciclicos.pending;

import com.rh.bpc.ciclicos.dto.BroadcastReport;
import com.rh.bpc.ciclicos.dto.OutboundMessage;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Puerto del spool de mensajes retenidos. La implementacion por defecto escribe en disco;
 * sustituirla por una en base de datos no obliga a tocar el resto del modulo.
 */
public interface PendingMessageStore {

    /** Retiene un mensaje recien difundido junto con el resultado por destinatario. */
    void record(OutboundMessage message, BroadcastReport report, Instant now);

    /** Cuerpo JSON de un mensaje retenido, vacio si ya se purgo. */
    Optional<String> payloadOf(String messageId);

    /** Mensajes que un cliente todavia no tiene resueltos, del mas antiguo al mas reciente. */
    List<PendingMessage> pendingFor(String clientId, Instant now);

    /** Anota un envio escrito en el socket. */
    void markDelivered(String messageId, String clientId, Instant now);

    /** Anota un envio fallido para que el siguiente barrido lo reintente. */
    void markFailed(String messageId, String clientId, Instant now, String error);

    /** Anota la confirmacion del cliente. Devuelve false si el mensaje ya no esta retenido. */
    boolean markAcked(String messageId, String clientId, Instant now);

    /**
     * Cierra los envios que agotaron {@code websocket.pending.max-attempts} sin llegar:
     * el ACK que nunca vuelve y la escritura que siempre falla.
     *
     * @return numero de entregas marcadas como agotadas
     */
    int exhaust(Instant now);

    /**
     * Descarta lo vencido por edad o por exceso de cantidad.
     *
     * @return numero de mensajes descartados
     */
    int purge(Instant now);

    /** Mensajes actualmente retenidos. */
    int size();
}
