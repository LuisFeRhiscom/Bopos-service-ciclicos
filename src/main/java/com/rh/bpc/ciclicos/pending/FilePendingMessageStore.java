package com.rh.bpc.ciclicos.pending;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.bpc.ciclicos.config.WebSocketProperties;
import com.rh.bpc.ciclicos.dto.BroadcastReport;
import com.rh.bpc.ciclicos.dto.DeliveryOutcome;
import com.rh.bpc.ciclicos.dto.OutboundMessage;
import com.rh.bpc.ciclicos.util.SpoolFiles;
import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Spool en disco de los mensajes difundidos.
 *
 * <p>Cada mensaje ocupa dos archivos en {@code websocket.pending.path}:</p>
 * <ul>
 *   <li>{@code <messageId>.msg} con el cuerpo JSON. Se escribe una vez y no se vuelve a
 *       tocar, porque el reenvio tiene que entregar los mismos bytes.</li>
 *   <li>{@code <messageId>.json} con los metadatos y el estado por cliente. Es lo unico
 *       que se reescribe, y pesa unos cientos de bytes frente a los megas del cuerpo.</li>
 * </ul>
 *
 * <p>El indice en memoria es la fuente de verdad durante la ejecucion; el disco existe
 * para sobrevivir a un reinicio. Las transiciones de estado se aplican dentro de
 * {@link ConcurrentHashMap#compute}, incluida la escritura del archivo de metadatos: es lo
 * que garantiza que el orden en disco coincida con el orden en memoria sin un lock por
 * mensaje. El cuerpo queda fuera de esa seccion precisamente por su tamano.</p>
 */
@Component
@ConditionalOnProperty(prefix = "websocket.pending", name = "enabled", havingValue = "true", matchIfMissing = true)
public class FilePendingMessageStore implements PendingMessageStore {

    private static final Logger log = LoggerFactory.getLogger(FilePendingMessageStore.class);

    private static final String META_SUFFIX = ".json";
    private static final String BODY_SUFFIX = ".msg";

    private final Map<String, PendingMessage> index = new ConcurrentHashMap<>();
    private final WebSocketProperties properties;
    private final ObjectMapper objectMapper;
    private final Path directory;

    public FilePendingMessageStore(WebSocketProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.directory = properties.getPending().getPath().toAbsolutePath().normalize();
    }

    /**
     * Reconstruye el indice desde el disco. Lo ilegible o incompleto se descarta en el
     * arranque en vez de fallar: un spool corrupto no puede impedir que el servicio
     * vuelva a levantar, que es justo cuando mas falta hace.
     */
    @PostConstruct
    void load() {
        try {
            Files.createDirectories(directory);
        } catch (IOException e) {
            throw new IllegalStateException("no se pudo preparar websocket.pending.path: " + directory, e);
        }
        try (Stream<Path> archivos = Files.list(directory)) {
            archivos.filter(p -> p.getFileName().toString().endsWith(META_SUFFIX)).forEach(this::loadOne);
        } catch (IOException e) {
            log.error("No se pudo leer el spool de pendientes path={} error={}", directory, e.toString(), e);
        }
        log.info("Spool de pendientes cargado path={} mensajes={} retencionMs={} maxMensajes={}",
                directory, index.size(), properties.getPending().getRetentionMs(),
                properties.getPending().getMaxMessages());
    }

    private void loadOne(Path meta) {
        try {
            PendingMessage message = objectMapper.readValue(Files.readString(meta, StandardCharsets.UTF_8),
                    PendingMessage.class);
            if (!Files.isRegularFile(bodyOf(message.messageId()))) {
                log.warn("Mensaje retenido sin cuerpo, se descarta messageId={}", message.messageId());
                discard(message.messageId());
                return;
            }
            index.put(message.messageId(), message);
        } catch (IOException | RuntimeException e) {
            log.warn("Metadatos de pendiente ilegibles, se descartan archivo={} error={}", meta, e.toString());
            SpoolFiles.deleteQuietly(meta);
        }
    }

    /**
     * El cuerpo solo se escribe la primera vez. Reprocesar el mismo archivo produce el
     * mismo {@code messageId} y los mismos bytes, asi que reescribirlo no aportaria nada
     * y podria pisar un cuerpo que otro hilo esta leyendo para reenviarlo.
     */
    @Override
    public void record(OutboundMessage message, BroadcastReport report, Instant now) {
        try {
            Path body = bodyOf(message.messageId());
            if (!Files.isRegularFile(body)) {
                SpoolFiles.writeAtomically(body, message.payload());
            }
        } catch (IOException e) {
            // Sin cuerpo no hay reenvio posible: mejor no retener nada que dejar
            // metadatos apuntando a un archivo inexistente.
            log.error("No se pudo retener el cuerpo del mensaje messageId={} error={}",
                    message.messageId(), e.toString(), e);
            return;
        }

        index.compute(message.messageId(), (id, previo) -> {
            PendingMessage actual = previo == null ? PendingMessage.of(message, now) : previo;
            for (DeliveryOutcome outcome : report.outcomes()) {
                int intentos = actual.attemptsFor(outcome.clientId()) + 1;
                actual = actual.with(outcome.delivered()
                        ? ClientDelivery.delivered(outcome.clientId(), intentos, now)
                        : ClientDelivery.failed(outcome.clientId(), intentos, now, outcome.error()));
            }
            return saveMeta(actual);
        });
        log.debug("Mensaje retenido messageId={} destinatarios={} retenidos={}",
                message.messageId(), report.targeted(), index.size());
    }

    @Override
    public Optional<String> payloadOf(String messageId) {
        Path body = bodyOf(messageId);
        if (!Files.isRegularFile(body)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Files.readString(body, StandardCharsets.UTF_8));
        } catch (IOException e) {
            log.error("No se pudo leer el cuerpo retenido messageId={} error={}", messageId, e.toString(), e);
            return Optional.empty();
        }
    }

    @Override
    public List<PendingMessage> pendingFor(String clientId, Instant now) {
        long ackTimeout = properties.getAck().getTimeoutMs();
        int maxAttempts = properties.getPending().getMaxAttempts();
        return index.values().stream()
                .filter(m -> m.needsSend(clientId, now, ackTimeout, maxAttempts))
                .sorted(Comparator.comparing(PendingMessage::createdAt))
                .limit(properties.getPending().getMaxPerPass())
                .toList();
    }

    @Override
    public void markDelivered(String messageId, String clientId, Instant now) {
        update(messageId, actual -> actual.with(
                ClientDelivery.delivered(clientId, actual.attemptsFor(clientId) + 1, now)));
    }

    @Override
    public void markFailed(String messageId, String clientId, Instant now, String error) {
        update(messageId, actual -> actual.with(
                ClientDelivery.failed(clientId, actual.attemptsFor(clientId) + 1, now, error)));
    }

    @Override
    public boolean markAcked(String messageId, String clientId, Instant now) {
        PendingMessage resultado = update(messageId, actual -> {
            ClientDelivery previo = actual.deliveries().get(clientId);
            ClientDelivery confirmado = previo == null
                    // Un ACK de un mensaje que este proceso no le envio: reinicio del
                    // servicio entre el envio y la respuesta. Se acepta igual, porque lo
                    // que confirma es que la APK lo tiene.
                    ? ClientDelivery.delivered(clientId, 1, now).acked(now)
                    : previo.acked(now);
            return actual.with(confirmado);
        });
        return resultado != null;
    }

    /**
     * Cierra los envios que gastaron todos sus intentos: el ACK que nunca volvio y la
     * escritura que siempre falla. El mensaje sigue retenido hasta que venza la ventana,
     * porque el operador todavia puede consultarlo en el spool.
     *
     * <p>Un envio con ACK pendiente ademas tiene que haber agotado la ultima espera: hasta
     * entonces la confirmacion todavia puede llegar.</p>
     */
    @Override
    public int exhaust(Instant now) {
        long ackTimeout = properties.getAck().getTimeoutMs();
        int maxAttempts = properties.getPending().getMaxAttempts();
        int agotados = 0;

        for (PendingMessage message : List.copyOf(index.values())) {
            for (ClientDelivery delivery : message.deliveries().values()) {
                if (delivery.settled() || delivery.attempts() < maxAttempts) {
                    continue;
                }
                if (delivery.status() == ClientDelivery.Status.DELIVERED
                        && (!message.ackRequired()
                            || Duration.between(delivery.lastAttempt(), now).toMillis() < ackTimeout)) {
                    continue;
                }
                update(message.messageId(), actual -> {
                    ClientDelivery previo = actual.deliveries().get(delivery.clientId());
                    return previo == null || previo.settled() ? actual : actual.with(previo.exhausted());
                });
                agotados++;
                log.error("Mensaje no entregado tras {} intentos, se deja de reintentar "
                                + "messageId={} clientId={} estado={} ultimoError={}",
                        delivery.attempts(), message.messageId(), delivery.clientId(),
                        delivery.status(), delivery.error());
            }
        }
        return agotados;
    }

    @Override
    public int purge(Instant now) {
        long retention = properties.getPending().getRetentionMs();
        List<String> aDescartar = new ArrayList<>(index.values().stream()
                .filter(m -> m.expired(now, retention))
                .map(PendingMessage::messageId)
                .toList());

        List<PendingMessage> vigentes = index.values().stream()
                .filter(m -> !m.expired(now, retention))
                .sorted(Comparator.comparing(PendingMessage::createdAt))
                .toList();

        int exceso = vigentes.size() - properties.getPending().getMaxMessages();
        for (int i = 0; i < exceso; i++) {
            aDescartar.add(vigentes.get(i).messageId());
        }

        descartarPorTamano(vigentes, exceso, aDescartar);

        for (String messageId : aDescartar) {
            PendingMessage descartado = index.remove(messageId);
            discard(messageId);
            if (descartado != null && descartado.confirmedCount() == 0) {
                log.warn("Mensaje descartado del spool sin que ninguna APK lo confirmara messageId={} creadoEl={}",
                        messageId, descartado.createdAt());
            }
        }
        return aDescartar.size();
    }

    /**
     * Anade a la lista de descarte los mensajes mas antiguos que sobran por disco.
     *
     * <p>El tamano se lee del archivo y no de los metadatos: es el dato que de verdad
     * ocupa el disco, y evita que el spool crezca sin limite cuando los conteos son
     * grandes pero pocos.</p>
     *
     * @param vigentes    mensajes no vencidos, del mas antiguo al mas reciente
     * @param yaDescartados cuantos de la cabeza de {@code vigentes} van a caer ya por cantidad
     */
    private void descartarPorTamano(List<PendingMessage> vigentes, int yaDescartados, List<String> aDescartar) {
        long tope = properties.getPending().getMaxBytes();
        int desde = Math.max(yaDescartados, 0);

        long total = 0;
        for (int i = desde; i < vigentes.size(); i++) {
            total += bytesOf(vigentes.get(i).messageId());
        }
        for (int i = desde; i < vigentes.size() && total > tope; i++) {
            PendingMessage descartado = vigentes.get(i);
            total -= bytesOf(descartado.messageId());
            aDescartar.add(descartado.messageId());
            log.warn("Spool por encima de websocket.pending.max-bytes ({}), se descarta el mas antiguo "
                    + "messageId={}", tope, descartado.messageId());
        }
    }

    private long bytesOf(String messageId) {
        try {
            Path body = bodyOf(messageId);
            return Files.isRegularFile(body) ? Files.size(body) : 0L;
        } catch (IOException e) {
            return 0L;
        }
    }

    @Override
    public int size() {
        return index.size();
    }

    /**
     * Aplica una transicion de estado. La escritura del archivo de metadatos ocurre dentro
     * del {@code compute} para que disco y memoria no puedan quedar en ordenes distintos.
     *
     * @return el estado resultante, o null si el mensaje ya no estaba retenido
     */
    private PendingMessage update(String messageId, UnaryOperator<PendingMessage> cambio) {
        return index.computeIfPresent(messageId, (id, actual) -> saveMeta(cambio.apply(actual)));
    }

    private PendingMessage saveMeta(PendingMessage message) {
        try {
            SpoolFiles.writeAtomically(metaOf(message.messageId()), objectMapper.writeValueAsString(message));
        } catch (IOException e) {
            // El indice en memoria sigue siendo correcto: solo se pierde la capacidad de
            // recuperar este estado tras un reinicio.
            log.error("No se pudo persistir el estado del pendiente messageId={} error={}",
                    message.messageId(), e.toString(), e);
        }
        return message;
    }

    private void discard(String messageId) {
        SpoolFiles.deleteQuietly(metaOf(messageId));
        SpoolFiles.deleteQuietly(bodyOf(messageId));
    }

    private Path metaOf(String messageId) {
        return directory.resolve(SpoolFiles.safeName(messageId) + META_SUFFIX);
    }

    private Path bodyOf(String messageId) {
        return directory.resolve(SpoolFiles.safeName(messageId) + BODY_SUFFIX);
    }
}
