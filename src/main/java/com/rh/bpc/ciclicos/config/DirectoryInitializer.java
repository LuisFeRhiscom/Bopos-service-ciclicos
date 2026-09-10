package com.rh.bpc.ciclicos.config;

import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Prepara y valida los directorios configurados durante el arranque.
 *
 * <p>Falla rapido: es preferible no arrancar a quedarse vivo sin poder archivar nada.</p>
 */
@Component
public class DirectoryInitializer {

    private static final Logger log = LoggerFactory.getLogger(DirectoryInitializer.class);

    private final CsvProperties properties;
    private final WebSocketProperties webSocketProperties;
    private final UploadProperties uploadProperties;

    public DirectoryInitializer(CsvProperties properties, WebSocketProperties webSocketProperties,
                                UploadProperties uploadProperties) {
        this.properties = properties;
        this.webSocketProperties = webSocketProperties;
        this.uploadProperties = uploadProperties;
    }

    @PostConstruct
    public void prepare() {
        Path watch = normalize(properties.getWatchPath());
        Path upload = normalize(properties.getUploadPath());
        Path processed = normalize(properties.getProcessedPath());
        Path failed = normalize(properties.getFailedPath());

        ensureDirectory(watch, "csv.watch-path");
        ensureDirectory(upload, "csv.upload-path");
        ensureDirectory(processed, "csv.processed-path");
        ensureDirectory(failed, "csv.failed-path");
        rejectIfSameAsWatch(watch, upload, "csv.upload-path");
        rejectIfSameAsWatch(watch, processed, "csv.processed-path");
        rejectIfSameAsWatch(watch, failed, "csv.failed-path");

        WebSocketProperties.Pending pending = webSocketProperties.getPending();
        if (pending.isEnabled()) {
            Path spool = normalize(pending.getPath());
            ensureDirectory(spool, "websocket.pending.path");
            rejectIfSameAsWatch(watch, spool, "websocket.pending.path");
            log.info("Retencion de pendientes activa path={} retencionMs={} maxMensajes={}",
                    spool, pending.getRetentionMs(), pending.getMaxMessages());
        } else {
            log.warn("websocket.pending.enabled=false: un conteo difundido sin APK conectadas se pierde");
        }

        if (uploadProperties.isEnabled()) {
            Path spool = normalize(uploadProperties.getSpoolPath());
            ensureDirectory(spool, "count-upload.spool-path");
            rejectIfSameAsWatch(watch, spool, "count-upload.spool-path");
            log.info("Subida automatica a BoposSuite activa spool={} reintentos={} intervaloMs={}",
                    spool, uploadProperties.getMaxAttempts(), uploadProperties.getRetryIntervalMs());
        } else {
            log.warn("count-upload.enabled=false: el operador sube a mano los conteos que devuelven las APK");
        }

        log.info("Servicio Bopos-service-ciclicos inicializado watchPath={} uploadPath={} processedPath={} "
                        + "failedPath={} watchService={} pollingMs={}",
                watch, upload, processed, failed, properties.isWatchServiceEnabled(), properties.getPollingMs());
    }

    /**
     * Ningun directorio de escritura puede coincidir con el vigilado. Si coincidieran, cada
     * archivo depositado alli seria detectado de nuevo por el vigilante y reprocesado en
     * bucle.
     */
    private void rejectIfSameAsWatch(Path watch, Path candidate, String propertyName) {
        if (watch.equals(candidate)) {
            throw new IllegalStateException(propertyName + " no puede apuntar al mismo directorio que "
                    + "csv.watch-path: " + candidate);
        }
    }

    private Path normalize(Path path) {
        return path.toAbsolutePath().normalize();
    }

    private void ensureDirectory(Path path, String propertyName) {
        try {
            if (!Files.exists(path)) {
                if (!properties.isCreateDirectories()) {
                    throw new IllegalStateException(
                            "el directorio configurado en " + propertyName + " no existe: " + path);
                }
                Files.createDirectories(path);
                log.info("Directorio creado path={} propiedad={}", path, propertyName);
            }
            if (!Files.isDirectory(path)) {
                throw new IllegalStateException(propertyName + " no apunta a un directorio: " + path);
            }
            if (!Files.isWritable(path)) {
                throw new IllegalStateException("sin permisos de escritura en " + propertyName + ": " + path);
            }
        } catch (IOException e) {
            throw new IllegalStateException("no se pudo preparar el directorio de " + propertyName + ": " + path, e);
        }
    }
}
