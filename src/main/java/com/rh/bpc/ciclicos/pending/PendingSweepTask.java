package com.rh.bpc.ciclicos.pending;

import com.rh.bpc.ciclicos.models.ClientConnection;
import com.rh.bpc.ciclicos.websocket.ClientSessionManager;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Barrido periodico del spool: agota lo que no se va a reintentar mas, purga lo vencido y
 * entrega a cada APK conectada lo que le falta.
 *
 * <p>Este barrido, y no el enganche del handshake, es el camino fiable. El enganche solo
 * adelanta la entrega para que el operador no espere un ciclo completo; si falla o se
 * descarta, la siguiente pasada de aqui lo recoge. Por eso el enganche puede permitirse
 * ser oportunista.</p>
 */
@Component
@ConditionalOnProperty(prefix = "websocket.pending", name = "enabled", havingValue = "true", matchIfMissing = true)
public class PendingSweepTask {

    private static final Logger log = LoggerFactory.getLogger(PendingSweepTask.class);

    private final PendingMessageStore store;
    private final PendingDeliveryService deliveryService;
    private final ClientSessionManager sessionManager;
    private final Clock clock;

    public PendingSweepTask(PendingMessageStore store, PendingDeliveryService deliveryService,
                            ClientSessionManager sessionManager, Clock clock) {
        this.store = store;
        this.deliveryService = deliveryService;
        this.sessionManager = sessionManager;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${websocket.pending.sweep-interval-ms:15000}")
    public void sweep() {
        try {
            Instant now = clock.instant();
            store.exhaust(now);
            int purgados = store.purge(now);

            int entregados = 0;
            for (ClientConnection connection : sessionManager.activeConnections()) {
                entregados += deliveryService.deliverTo(connection);
            }

            if (entregados > 0 || purgados > 0) {
                log.info("Barrido de pendientes entregados={} purgados={} retenidos={}",
                        entregados, purgados, store.size());
            }
        } catch (RuntimeException e) {
            // El barrido jamas puede detener el scheduler.
            log.error("Fallo el barrido de pendientes error={}", e.toString(), e);
        }
    }
}
