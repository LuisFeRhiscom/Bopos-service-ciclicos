package com.rh.bpc.ciclicos.messaging;

import com.rh.bpc.ciclicos.dto.BroadcastReport;
import com.rh.bpc.ciclicos.dto.OutboundMessage;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Difunde el mensaje por todos los canales registrados y consolida los resultados.
 *
 * <p>Con un unico canal (WebSocket) el comportamiento es identico al envio directo;
 * cuando se agregue MQTT o Kafka no habra que tocar el orquestador.</p>
 */
@Service
public class MessageDispatcher {

    private static final Logger log = LoggerFactory.getLogger(MessageDispatcher.class);

    private final List<MessagePublisher> publishers;
    private final DeliveryTracker deliveryTracker;

    public MessageDispatcher(List<MessagePublisher> publishers, DeliveryTracker deliveryTracker) {
        this.publishers = List.copyOf(publishers);
        this.deliveryTracker = deliveryTracker;
    }

    public List<BroadcastReport> dispatch(OutboundMessage message) {
        List<BroadcastReport> reports = new ArrayList<>(publishers.size());
        for (MessagePublisher publisher : publishers) {
            try {
                BroadcastReport report = publisher.publish(message);
                deliveryTracker.record(message, report);
                reports.add(report);
            } catch (RuntimeException e) {
                // Un canal caido no puede impedir la entrega por los demas ni detener el servicio.
                log.error("Fallo el canal channel={} messageId={} error={}",
                        publisher.channel(), message.messageId(), e.toString(), e);
                reports.add(BroadcastReport.empty(message.messageId(), publisher.channel()));
            }
        }
        return reports;
    }
}
