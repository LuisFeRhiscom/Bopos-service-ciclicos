package com.rh.bpc.ciclicos.upload;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.bpc.ciclicos.config.UploadProperties;
import com.rh.bpc.ciclicos.util.SpoolFiles;
import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Spool en disco de los conteos que faltan por subir a BoposSuite.
 *
 * <p>Mismo reparto que el spool de difusiones: {@code <uploadId>.xml} con el documento,
 * que se escribe una vez, y {@code <uploadId>.json} con los metadatos, que es lo unico
 * que se reescribe en cada intento.</p>
 *
 * <p>Existe para que un BoposSuite caido no obligue a nadie a acordarse: sin el, el CSV
 * se quedaba en la carpeta y el reintento era que alguien lo subiera a mano.</p>
 */
@Component
@ConditionalOnProperty(prefix = "count-upload", name = "enabled", havingValue = "true", matchIfMissing = true)
public class PendingUploadStore {

    private static final Logger log = LoggerFactory.getLogger(PendingUploadStore.class);

    private static final String META_SUFFIX = ".json";
    private static final String BODY_SUFFIX = ".xml";
    private static final String DOCUMENTS_DIR = "documentos-creados";
    private static final String DOCUMENT_SUFFIX = ".id";

    private final Map<String, PendingUpload> index = new ConcurrentHashMap<>();
    private final ObjectMapper objectMapper;
    private final Path directory;

    public PendingUploadStore(UploadProperties properties, ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.directory = properties.getSpoolPath().toAbsolutePath().normalize();
    }

    /**
     * Reconstruye el indice desde el disco. Lo ilegible se descarta en el arranque en vez
     * de fallar: un spool corrupto no puede impedir que el servicio vuelva a levantar.
     */
    @PostConstruct
    void load() {
        try {
            Files.createDirectories(directory);
        } catch (IOException e) {
            throw new IllegalStateException("no se pudo preparar count-upload.spool-path: " + directory, e);
        }
        try (Stream<Path> archivos = Files.list(directory)) {
            archivos.filter(p -> p.getFileName().toString().endsWith(META_SUFFIX)).forEach(this::loadOne);
        } catch (IOException e) {
            log.error("No se pudo leer el spool de subidas path={} error={}", directory, e.toString(), e);
        }
        if (!index.isEmpty()) {
            log.info("Subidas pendientes recuperadas del spool path={} conteos={}", directory, index.size());
        }
    }

    private void loadOne(Path meta) {
        try {
            PendingUpload upload = objectMapper.readValue(Files.readString(meta, StandardCharsets.UTF_8),
                    PendingUpload.class);
            if (!Files.isRegularFile(bodyOf(upload.uploadId()))) {
                log.warn("Subida pendiente sin documento, se descarta uploadId={}", upload.uploadId());
                remove(upload.uploadId());
                return;
            }
            index.put(upload.uploadId(), upload);
        } catch (IOException | RuntimeException e) {
            log.warn("Metadatos de subida ilegibles, se descartan archivo={} error={}", meta, e.toString());
            SpoolFiles.deleteQuietly(meta);
        }
    }

    /**
     * Retiene el conteo para poder reintentarlo.
     *
     * @return false si no se pudo dejar en disco, en cuyo caso no habra reintento
     */
    public boolean save(PendingUpload upload, String inventoryXml) {
        try {
            SpoolFiles.writeAtomically(bodyOf(upload.uploadId()), inventoryXml);
            SpoolFiles.writeAtomically(metaOf(upload.uploadId()), objectMapper.writeValueAsString(upload));
            index.put(upload.uploadId(), upload);
            return true;
        } catch (IOException | RuntimeException e) {
            log.error("No se pudo retener la subida uploadId={} error={}", upload.uploadId(), e.toString(), e);
            remove(upload.uploadId());
            return false;
        }
    }

    /** Documento XML retenido, vacio si ya no esta. */
    public Optional<String> xmlOf(String uploadId) {
        Path body = bodyOf(uploadId);
        if (!Files.isRegularFile(body)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Files.readString(body, StandardCharsets.UTF_8));
        } catch (IOException e) {
            log.error("No se pudo leer el documento retenido uploadId={} error={}", uploadId, e.toString(), e);
            return Optional.empty();
        }
    }

    /** Anota un intento fallido y devuelve el estado resultante. */
    public Optional<PendingUpload> attempted(String uploadId, Instant now, String error) {
        return Optional.ofNullable(index.computeIfPresent(uploadId, (id, actual) -> {
            PendingUpload siguiente = actual.intentado(now, error);
            try {
                SpoolFiles.writeAtomically(metaOf(id), objectMapper.writeValueAsString(siguiente));
            } catch (IOException | RuntimeException e) {
                // El indice en memoria sigue siendo correcto: solo se pierde la cuenta de
                // intentos si el servicio se reinicia ahora.
                log.error("No se pudo persistir el intento uploadId={} error={}", id, e.toString(), e);
            }
            return siguiente;
        }));
    }

    /** Conteos retenidos, del mas antiguo al mas reciente. */
    public List<PendingUpload> all() {
        return index.values().stream().sorted(Comparator.comparing(PendingUpload::createdAt)).toList();
    }

    public Optional<PendingUpload> find(String uploadId) {
        return Optional.ofNullable(index.get(uploadId));
    }

    public void remove(String uploadId) {
        index.remove(uploadId);
        SpoolFiles.deleteQuietly(metaOf(uploadId));
        SpoolFiles.deleteQuietly(bodyOf(uploadId));
    }

    public int size() {
        return index.size();
    }

    /**
     * Documento que el servicio ya creo en BoposSuite para ese conteo.
     *
     * <p>Se guarda aparte de la subida, en un subdirectorio que {@link #load()} no recorre: la
     * subida se borra al terminar, y un reenvio posterior del mismo conteo tiene que encontrar
     * el documento para no crear otro.</p>
     */
    public Optional<String> documentoCreado(String messageId) {
        Path archivo = documentOf(messageId);
        if (!Files.isRegularFile(archivo)) {
            return Optional.empty();
        }
        try {
            String documento = Files.readString(archivo, StandardCharsets.UTF_8).trim();
            return documento.isEmpty() ? Optional.empty() : Optional.of(documento);
        } catch (IOException e) {
            log.error("No se pudo leer el documento creado messageId={} error={}", messageId, e.toString(), e);
            return Optional.empty();
        }
    }

    /**
     * Recuerda el documento creado para un conteo.
     *
     * @return false si no quedo en disco, en cuyo caso un reenvio crearia otro documento
     */
    public boolean recordarDocumento(String messageId, String documentoId) {
        try {
            Files.createDirectories(directory.resolve(DOCUMENTS_DIR));
            SpoolFiles.writeAtomically(documentOf(messageId), documentoId);
            return true;
        } catch (IOException | RuntimeException e) {
            log.error("No se pudo recordar el documento creado messageId={} documento={} error={}",
                    messageId, documentoId, e.toString(), e);
            return false;
        }
    }

    private Path metaOf(String uploadId) {
        return directory.resolve(SpoolFiles.safeName(uploadId) + META_SUFFIX);
    }

    private Path bodyOf(String uploadId) {
        return directory.resolve(SpoolFiles.safeName(uploadId) + BODY_SUFFIX);
    }

    private Path documentOf(String messageId) {
        return directory.resolve(DOCUMENTS_DIR).resolve(SpoolFiles.safeName(messageId) + DOCUMENT_SUFFIX);
    }
}
