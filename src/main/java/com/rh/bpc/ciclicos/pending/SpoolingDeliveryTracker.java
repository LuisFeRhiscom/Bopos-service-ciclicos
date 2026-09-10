package com.rh.bpc.ciclicos.pending;

import com.rh.bpc.ciclicos.dto.BroadcastReport;
import com.rh.bpc.ciclicos.dto.OutboundMessage;
import com.rh.bpc.ciclicos.messaging.DeliveryTracker;
import com.rh.bpc.ciclicos.messaging.LoggingDeliveryTracker;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * Implementacion de {@link DeliveryTracker} que ademas de dejar traza retiene el mensaje
 * para poder reenviarlo.
 *
 * <p>Es la implementacion que anticipaba el javadoc del puerto. No sustituye a
 * {@link LoggingDeliveryTracker}: lo envuelve, porque los logs de entrega siguen haciendo
 * la misma falta y no tienen por que duplicarse aqui.</p>
 *
 * <p>Con {@code websocket.pending.enabled=false} este bean no se crea y el inyectado
 * vuelve a ser el de solo log, con el comportamiento previo: lo que no se entrega en el
 * momento se pierde.</p>
 */
@Component
@Primary
@ConditionalOnProperty(prefix = "websocket.pending", name = "enabled", havingValue = "true", matchIfMissing = true)
public class SpoolingDeliveryTracker implements DeliveryTracker {

    private static final Logger log = LoggerFactory.getLogger(SpoolingDeliveryTracker.class);

    private final LoggingDeliveryTracker logging;
    private final PendingMessageStore store;
    private final Clock clock;

    public SpoolingDeliveryTracker(LoggingDeliveryTracker logging, PendingMessageStore store, Clock clock) {
        this.logging = logging;
        this.store = store;
        this.clock = clock;
    }

    @Override
    public void record(OutboundMessage message, BroadcastReport report) {
        logging.record(message, report);
        store.record(message, report, clock.instant());
    }

    @Override
    public void acknowledge(String messageId, String clientId) {
        logging.acknowledge(messageId, clientId);
        if (messageId == null || messageId.isBlank()) {
            log.warn("ACK sin messageId clientId={}", clientId);
            return;
        }
        if (!store.markAcked(messageId, clientId, clock.instant())) {
            // Llego tarde: la ventana de retencion ya vencio. No es un fallo, pero si una
            // senal de que websocket.pending.retention-ms se queda corta.
            log.info("ACK de un mensaje ya no retenido messageId={} clientId={}", messageId, clientId);
        }
    }
}
