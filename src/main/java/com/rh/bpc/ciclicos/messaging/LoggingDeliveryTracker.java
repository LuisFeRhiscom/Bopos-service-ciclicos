package com.rh.bpc.ciclicos.messaging;

import com.rh.bpc.ciclicos.dto.BroadcastReport;
import com.rh.bpc.ciclicos.dto.DeliveryOutcome;
import com.rh.bpc.ciclicos.dto.OutboundMessage;
import com.rh.bpc.ciclicos.metrics.ProcessingMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Implementacion por defecto: deja trazabilidad completa de quien recibio y quien no.
 * Se reemplaza por una persistente cuando se habiliten reintentos.
 */
@Component
public class LoggingDeliveryTracker implements DeliveryTracker {

    private static final Logger log = LoggerFactory.getLogger(LoggingDeliveryTracker.class);

    private final ProcessingMetrics metrics;

    public LoggingDeliveryTracker(ProcessingMetrics metrics) {
        this.metrics = metrics;
    }

    @Override
    public void record(OutboundMessage message, BroadcastReport report) {
        log.info("Broadcast completado messageId={} channel={} destinatarios={} entregados={} fallidos={} durationMs={}",
                message.messageId(), report.channel(), report.targeted(), report.delivered(), report.failed(),
                report.duration().toMillis());
        for (DeliveryOutcome outcome : report.failures()) {
            log.error("Entrega fallida messageId={} clientId={} sessionId={} error={}",
                    message.messageId(), outcome.clientId(), outcome.sessionId(), outcome.error());
        }
        metrics.recordBroadcast(report);
    }

    @Override
    public void acknowledge(String messageId, String clientId) {
        log.info("ACK recibido messageId={} clientId={}", messageId, clientId);
        metrics.recordAck();
    }
}
