package com.rh.bpc.ciclicos.upload;

import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.config.UploadProperties;
import com.rh.bpc.ciclicos.dto.CountResult;
import com.rh.bpc.ciclicos.metrics.ProcessingMetrics;
import com.rh.bpc.ciclicos.util.LogFields;
import com.rh.bpc.ciclicos.util.SpoolFiles;
import jakarta.annotation.PreDestroy;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Sube a BoposSuite los conteos que devuelven las APK, fuera del hilo del WebSocket y con
 * reintentos.
 *
 * <p>El CSV ya esta escrito cuando esto empieza, asi que ningun fallo de aqui pierde el
 * conteo: lo que se juega es si acaba en BoposSuite solo o hay que subirlo a mano. Por eso
 * un fallo temporal (BoposSuite caido, sin red) entra en el spool y se reintenta, mientras
 * que un rechazo explicito del servidor no: repetirlo daria el mismo rechazo.</p>
 *
 * <p>El primer intento sale inmediatamente y el que llama puede esperarlo un rato acotado
 * para responder a la APK con el desenlace real. Lo que tarde de mas ya no bloquea a
 * nadie: {@link CountUploadRetryTask} lo recoge y el aviso llega por
 * {@link UploadOutcomeListener}.</p>
 */
@Service
@ConditionalOnProperty(prefix = "count-upload", name = "enabled", havingValue = "true", matchIfMissing = true)
public class CountUploadService {

    private static final Logger log = LoggerFactory.getLogger(CountUploadService.class);
    /** Tope de nombres alternativos al apartar un CSV ya subido. */
    private static final int MAX_NAME_ATTEMPTS = 1000;

    private final CountUploadClient client;
    private final PendingUploadStore store;
    private final UploadProperties properties;
    private final CsvProperties csvProperties;
    private final ProcessingMetrics metrics;
    private final List<UploadOutcomeListener> listeners;
    private final Clock clock;

    /**
     * Subidas que un hilo ya esta atendiendo. El primer intento y el barrido pueden mirar
     * el mismo conteo a la vez, y subirlo dos veces significa contarlo dos veces.
     */
    private final Set<String> enCurso = ConcurrentHashMap.newKeySet();
    private final AtomicLong secuencia = new AtomicLong();
    /** Serializa la creacion de documentos: dos intentos del mismo conteo crearian dos. */
    private final Object cerrojoCreacion = new Object();
    private final ExecutorService pool;

    /** true si BoposSuite contesta ahora mismo y tiene sentido intentar la subida. */
    public boolean suiteAlcanzable() {
        return client.alcanzable();
    }

    public CountUploadService(CountUploadClient client, PendingUploadStore store, UploadProperties properties,
                              CsvProperties csvProperties, ProcessingMetrics metrics,
                              List<UploadOutcomeListener> listeners, Clock clock) {
        this.client = client;
        this.store = store;
        this.properties = properties;
        this.csvProperties = csvProperties;
        this.metrics = metrics;
        this.listeners = listeners;
        this.clock = clock;
        this.pool = new ThreadPoolExecutor(properties.getWorkers(), properties.getWorkers(),
                0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(properties.getQueueCapacity()),
                tarea -> {
                    Thread hilo = new Thread(tarea, "ciclicos-subida-" + secuencia.incrementAndGet());
                    hilo.setDaemon(true);
                    return hilo;
                },
                new ThreadPoolExecutor.AbortPolicy());
    }

    @PreDestroy
    void shutdown() {
        pool.shutdown();
        try {
            // Una subida a medias no se puede repetir a ciegas: se le da margen a terminar
            // y lo que no termine queda en el spool para el proximo arranque.
            if (!pool.awaitTermination(properties.getReplyTimeoutMs(), TimeUnit.MILLISECONDS)) {
                pool.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            pool.shutdownNow();
        }
    }

    /**
     * Encola la subida y devuelve el desenlace cuando se sepa.
     *
     * <p>Un conteo sin XML no es un fallo: es una APK que pidio expresamente el camino
     * manual, o una version anterior al campo.</p>
     *
     * @param csv CSV ya escrito, que se apartara si el documento llega a cerrarse
     */
    public CompletableFuture<CountUploadOutcome> submit(CountResult result, Path csv) {
        if (!result.subible()) {
            return CompletableFuture.completedFuture(
                    CountUploadOutcome.enArchivo("el conteo se entrego para gestion manual"));
        }
        if (!client.isConfigured()) {
            return CompletableFuture.completedFuture(
                    CountUploadOutcome.enArchivo("BoposSuite no esta configurado en el servicio"));
        }

        PendingUpload pendiente = PendingUpload.nuevo(UUID.randomUUID().toString(), result.clientId(),
                result.messageId(), csv.toAbsolutePath().toString(), result.businessUnitReferenceId(),
                result.physicalCountDocumentId(), clock.instant(), result.documentReferenceText(),
                result.longDescription(), result.percentageDeviation());

        // Sin spool no hay reintento, pero el intento inmediato sigue teniendo sentido.
        boolean retenido = store.save(pendiente, result.inventoryXml());
        try {
            return CompletableFuture.supplyAsync(
                    () -> intentar(pendiente, result.inventoryXml(), retenido), pool);
        } catch (RejectedExecutionException e) {
            if (!retenido) {
                return CompletableFuture.completedFuture(CountUploadOutcome.enArchivo(
                        "no hay sitio en la cola de subidas y el conteo no se pudo retener"));
            }
            log.info("Cola de subidas llena, el conteo espera al barrido uploadId={}", pendiente.uploadId());
            return CompletableFuture.completedFuture(
                    CountUploadOutcome.enCola("hay subidas por delante, se reintentara en segundo plano"));
        }
    }

    /**
     * Avisa por el listener cuando la subida termine. Lo usa quien ya respondio a la APK
     * sin esperar al desenlace.
     */
    public void notifyOnCompletion(CompletableFuture<CountUploadOutcome> future, String clientId,
                                   String messageId, Path csv) {
        future.whenComplete((desenlace, error) -> {
            if (desenlace != null && desenlace.destino() != CountUploadOutcome.Destino.EN_COLA) {
                notificar(clientId, messageId, desenlace, csv);
            }
        });
    }

    /**
     * Reintenta lo que toca y abandona lo que ya no. Lo llama el barrido.
     *
     * @return numero de conteos atendidos
     */
    public int retryDue() {
        Instant now = clock.instant();
        int atendidos = 0;

        for (PendingUpload pendiente : store.all()) {
            if (pendiente.agotado(now, properties.getMaxAttempts(), properties.getRetentionMs())) {
                abandonar(pendiente, now);
                continue;
            }
            if (!pendiente.due(now, properties.getRetryIntervalMs(), properties.getMaxAttempts(),
                    properties.getRetentionMs())) {
                continue;
            }
            Optional<String> xml = store.xmlOf(pendiente.uploadId());
            if (xml.isEmpty()) {
                log.warn("Subida pendiente sin documento en el spool, se descarta uploadId={}",
                        pendiente.uploadId());
                store.remove(pendiente.uploadId());
                continue;
            }
            metrics.recordUploadRetry();
            CountUploadOutcome desenlace = intentar(pendiente, xml.get(), true);
            atendidos++;
            if (desenlace.destino() != CountUploadOutcome.Destino.EN_COLA) {
                notificar(pendiente.clientId(), pendiente.messageId(), desenlace, Path.of(pendiente.csvPath()));
            }
        }
        return atendidos;
    }

    /** Conteos esperando a subir. Lo publica el endpoint de estado. */
    public int pendingCount() {
        return store.size();
    }

    /**
     * Un intento completo, con su desenlace ya aplicado al spool y al archivo.
     *
     * @param retenido si el conteo esta en el spool y por tanto admite reintento
     * @return lo que hay que contarle a la APK
     */
    private CountUploadOutcome intentar(PendingUpload pendiente, String inventoryXml, boolean retenido) {
        if (!enCurso.add(pendiente.uploadId())) {
            return CountUploadOutcome.enCola("la subida ya esta en curso");
        }
        MDC.put(LogFields.CLIENT_ID, pendiente.clientId());
        try {
            if (!pendiente.creaDocumento()) {
                return aplicar(pendiente, client.upload(inventoryXml, pendiente.businessUnitReferenceId(),
                        pendiente.physicalCountDocumentId()), retenido);
            }
            CountUploadClient.Creacion creacion = documentoPara(pendiente);
            if (!creacion.ok()) {
                return aplicar(pendiente, creacion.fallo(), retenido);
            }
            String documento = creacion.documentoId();
            CountUploadOutcome desenlace = client.upload(
                    CountUploadClient.rellenarDocumento(inventoryXml, documento),
                    pendiente.businessUnitReferenceId(), documento);
            return aplicar(pendiente, desenlace, retenido).conDocumento(documento);

        } catch (RuntimeException e) {
            // El cliente no deberia lanzar; si lo hace, el conteo no se pierde por ello.
            log.error("Error inesperado subiendo el conteo uploadId={} error={}",
                    pendiente.uploadId(), e.toString(), e);
            return retenido
                    ? aplazar(pendiente, CountUploadOutcome.reintentable(e.toString()))
                    : CountUploadOutcome.enArchivo(e.toString());
        } finally {
            MDC.remove(LogFields.CLIENT_ID);
            enCurso.remove(pendiente.uploadId());
        }
    }

    /** Refleja el desenlace en el spool y en el archivo, y decide si queda otro intento. */
    private CountUploadOutcome aplicar(PendingUpload pendiente, CountUploadOutcome desenlace, boolean retenido) {
        if (desenlace.subido()) {
            metrics.recordUploadSent();
            if (desenlace.cerrado()) {
                apartar(Path.of(pendiente.csvPath()));
            }
            store.remove(pendiente.uploadId());
            return desenlace;
        }
        if (!desenlace.reintentable() || !retenido) {
            store.remove(pendiente.uploadId());
            return desenlace;
        }
        return aplazar(pendiente, desenlace);
    }

    /**
     * Documento del conteo: el que ya se creo en un intento o envio anterior, o uno nuevo.
     *
     * <p>Serializado porque el intento inmediato, el barrido y un reenvio de la APK pueden
     * llegar a la vez con el mismo conteo. Solo espera quien crea, y crear es poco frecuente.</p>
     */
    private CountUploadClient.Creacion documentoPara(PendingUpload pendiente) {
        synchronized (cerrojoCreacion) {
            Optional<String> previo = store.documentoCreado(pendiente.messageId());
            if (previo.isPresent()) {
                return CountUploadClient.Creacion.creado(previo.get());
            }
            CountUploadClient.Creacion creacion = client.crearDocumento(pendiente.businessUnitReferenceId(),
                    pendiente.documentReferenceText(), pendiente.longDescription(),
                    pendiente.percentageDeviation());
            if (creacion.ok() && !store.recordarDocumento(pendiente.messageId(), creacion.documentoId())) {
                log.error("Documento creado sin poder recordarlo, un reenvio del conteo crearia otro "
                        + "documento={} messageId={}", creacion.documentoId(), pendiente.messageId());
            }
            return creacion;
        }
    }

    /** Anota el fallo y decide si queda otro intento o se abandona. */
    private CountUploadOutcome aplazar(PendingUpload pendiente, CountUploadOutcome fallo) {
        Instant now = clock.instant();
        PendingUpload actual = store.attempted(pendiente.uploadId(), now, fallo.detalle()).orElse(null);
        if (actual == null) {
            return fallo;
        }
        if (actual.agotado(now, properties.getMaxAttempts(), properties.getRetentionMs())) {
            return abandonar(actual, now);
        }
        log.warn("Subida aplazada uploadId={} intento={} de {} motivo={}",
                actual.uploadId(), actual.attempts(), properties.getMaxAttempts(), fallo.detalle());
        return CountUploadOutcome.enCola(fallo.detalle());
    }

    /**
     * Deja de intentarlo. El CSV sigue en la carpeta de subida, que es exactamente donde
     * el operador lo busca para subirlo a mano.
     */
    private CountUploadOutcome abandonar(PendingUpload pendiente, Instant now) {
        String motivo = pendiente.expired(now, properties.getRetentionMs())
                ? "vencio la ventana de reintentos"
                : "se agotaron los " + properties.getMaxAttempts() + " intentos";
        log.error("Conteo no subido a BoposSuite, queda para gestion manual archivo={} clientId={} "
                        + "motivo={} ultimoError={}",
                pendiente.csvPath(), pendiente.clientId(), motivo, pendiente.lastError());
        metrics.recordUploadAbandoned();
        store.remove(pendiente.uploadId());
        return CountUploadOutcome.enArchivo(motivo + ": " + pendiente.lastError());
    }

    /**
     * Aparta el CSV ya subido y cerrado.
     *
     * <p>En la carpeta de subida solo deben quedar los conteos que alguien tiene que
     * gestionar a mano: si se quedan todos, el operador no distingue cual le falta.</p>
     */
    private void apartar(Path csv) {
        Path destino = csvProperties.getProcessedPath();
        if (destino == null) {
            return;
        }
        // El conteo ya esta en BoposSuite: no moverlo es desorden, no perdida.
        SpoolFiles.moveWithoutClobbering(csv, destino, MAX_NAME_ATTEMPTS);
    }

    private void notificar(String clientId, String messageId, CountUploadOutcome desenlace, Path csv) {
        for (UploadOutcomeListener listener : listeners) {
            try {
                listener.onOutcome(clientId, messageId, desenlace, csv);
            } catch (RuntimeException e) {
                log.warn("Fallo avisando del desenlace de la subida clientId={} error={}",
                        clientId, e.toString());
            }
        }
    }
}
