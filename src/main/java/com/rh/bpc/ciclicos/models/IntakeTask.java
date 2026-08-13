package com.rh.bpc.ciclicos.models;

import java.nio.file.Path;
import java.time.Instant;

/**
 * Unidad de trabajo encolada por los detectores y consumida por los workers.
 *
 * @param file        archivo a procesar
 * @param origin      quien lo detecto
 * @param detectedAt  instante de deteccion
 * @param traceId     identificador de correlacion propagado a los logs y al mensaje
 */
public record IntakeTask(Path file, DetectionOrigin origin, Instant detectedAt, String traceId) {

    public enum DetectionOrigin {
        /** Evento nativo del WatchService (Java NIO). */
        WATCH_SERVICE,
        /** Barrido de reconciliacion / polling. */
        SWEEP,
        /** Barrido inicial al arrancar el servicio. */
        STARTUP
    }

    public String fileName() {
        return file.getFileName().toString();
    }
}
