package com.rh.bpc.ciclicos.pending;

import com.rh.bpc.ciclicos.dto.DeliveryOutcome;
import com.rh.bpc.ciclicos.dto.OutboundMessage;
import com.rh.bpc.ciclicos.metrics.ProcessingMetrics;
import com.rh.bpc.ciclicos.models.ClientConnection;
import com.rh.bpc.ciclicos.util.LogFields;
import com.rh.bpc.ciclicos.websocket.BroadcastService;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Entrega a un cliente los mensajes retenidos que le faltan.
 *
 * <p>Cubre las dos situaciones con el mismo recorrido, porque son la misma: la APK que
 * estaba desconectada cuando se difundio el conteo, y la que lo recibio pero no confirmo
 * dentro de {@code websocket.ack.timeout-ms}. Lo que decide en ambos casos es
 * {@link PendingMessage#needsSend}.</p>
 */
@Service
@ConditionalOnProperty(prefix = "websocket.pending", name = "enabled", havingValue = "true", matchIfMissing = true)
public class PendingDeliveryService {

    private static final Logger log = LoggerFactory.getLogger(PendingDeliveryService.class);

    private final PendingMessageStore store;
    private final BroadcastService broadcastService;
    private final ProcessingMetrics metrics;
    private final Clock clock;

    /** Clientes a los que un hilo ya les esta entregando. Evita el envio por duplicado. */
    private final Set<String> enCurso = ConcurrentHashMap.newKeySet();

    /**
     * Hilo propio para la entrega inmediata al conectar. El handshake corre en un hilo del
     * contenedor: escribir alli hasta {@code websocket.pending.max-per-pass} mensajes, que
     * pueden pesar megas cada uno, retrasaria el establecimiento de la conexion y el de las
     * demas APK que esten conectando a la vez.
     *
     * <p>Cola acotada y rechazo sin reintento: si se llena, la entrega no se pierde, se
     * aplaza al barrido periodico, que es el camino fiable.</p>
     */
    private final ExecutorService entregaInmediata = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(64),
            tarea -> {
                Thread hilo = new Thread(tarea, "ciclicos-pendientes");
                hilo.setDaemon(true);
                return hilo;
            },
            new ThreadPoolExecutor.AbortPolicy());

    public PendingDeliveryService(PendingMessageStore store, BroadcastService broadcastService,
                                  ProcessingMetrics metrics, Clock clock) {
        this.store = store;
        this.broadcastService = broadcastService;
        this.metrics = metrics;
        this.clock = clock;
    }

    /**
     * Programa la entrega de lo pendiente sin bloquear al llamador. Es el camino que usa
     * el handshake para que la APK reciba lo suyo nada mas conectarse.
     */
    public void deliverToAsync(ClientConnection connection) {
        try {
            entregaInmediata.execute(() -> deliverTo(connection));
        } catch (RejectedExecutionException e) {
            log.debug("Entrega inmediata aplazada al barrido clientId={}", connection.clientId());
        }
    }

    @PreDestroy
    void shutdown() {
        entregaInmediata.shutdownNow();
    }

    /**
     * Envia lo pendiente a una conexion viva.
     *
     * <p>Se detiene al primer fallo de escritura: el envio fallido cierra la sesion y
     * expulsa la conexion, asi que insistir con los siguientes solo produciria una lista
     * de errores identicos. Quedan pendientes y salen en la proxima conexion.</p>
     *
     * @return numero de mensajes entregados
     */
    public int deliverTo(ClientConnection connection) {
        // El enganche del handshake y el barrido pueden mirar al mismo cliente a la vez:
        // los dos verian el mensaje como pendiente y la APK lo recibiria dos veces.
        if (!enCurso.add(connection.clientId())) {
            return 0;
        }
        try {
            return entregar(connection);
        } finally {
            enCurso.remove(connection.clientId());
        }
    }

    private int entregar(ClientConnection connection) {
        Instant now = clock.instant();
        List<PendingMessage> pendientes = store.pendingFor(connection.clientId(), now);
        if (pendientes.isEmpty()) {
            return 0;
        }

        MDC.put(LogFields.CLIENT_ID, connection.clientId());
        int entregados = 0;
        try {
            for (PendingMessage pendiente : pendientes) {
                if (!connection.isOpen()) {
                    break;
                }
                if (!send(connection, pendiente, now)) {
                    break;
                }
                entregados++;
            }
            if (entregados > 0) {
                log.info("Pendientes entregados clientId={} entregados={} deLosPendientes={}",
                        connection.clientId(), entregados, pendientes.size());
            }
        } finally {
            MDC.remove(LogFields.CLIENT_ID);
        }
        return entregados;
    }

    /** @return true si el mensaje se escribio en el socket */
    private boolean send(ClientConnection connection, PendingMessage pendiente, Instant now) {
        Optional<String> payload = store.payloadOf(pendiente.messageId());
        if (payload.isEmpty()) {
            log.warn("Pendiente sin cuerpo en el spool, no se puede reenviar messageId={}", pendiente.messageId());
            return true;
        }

        int intento = pendiente.attemptsFor(connection.clientId()) + 1;
        OutboundMessage mensaje = pendiente.toOutbound(payload.get());
        DeliveryOutcome resultado = broadcastService.publishTo(connection, mensaje);

        if (resultado.delivered()) {
            store.markDelivered(pendiente.messageId(), connection.clientId(), now);
            metrics.recordPendingDelivered();
            log.info("Pendiente reenviado messageId={} clientId={} intento={}",
                    pendiente.messageId(), connection.clientId(), intento);
            return true;
        }

        store.markFailed(pendiente.messageId(), connection.clientId(), now, resultado.error());
        log.warn("Reenvio de pendiente fallido messageId={} clientId={} intento={} error={}",
                pendiente.messageId(), connection.clientId(), intento, resultado.error());
        return false;
    }
}
