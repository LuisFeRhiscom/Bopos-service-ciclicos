package com.rh.bpc.ciclicos.metrics;

import com.rh.bpc.ciclicos.dto.BroadcastReport;
import com.rh.bpc.ciclicos.models.IntakeTask;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * Metricas del pipeline expuestas via Micrometer y el actuator.
 *
 * <p>Centralizar los contadores evita que cada componente conozca el registro y deja
 * el camino abierto a exportarlas a Prometheus agregando solo el binding.</p>
 */
@Component
public class ProcessingMetrics {

    private final Counter detectedWatch;
    private final Counter detectedSweep;
    private final Counter processed;
    private final Counter failed;
    private final Counter exhausted;
    private final Counter records;
    private final Counter delivered;
    private final Counter deliveryErrors;
    private final Counter acks;
    private final Counter pendingDelivered;
    private final Counter uploadsReceived;
    private final Counter uploadsFailed;
    private final Counter uploadsSent;
    private final Counter uploadRetries;
    private final Counter uploadsAbandoned;
    private final Timer processingTimer;

    public ProcessingMetrics(MeterRegistry registry) {
        this.detectedWatch = Counter.builder("ciclicos.files.detected")
                .tag("origin", "watch_service").register(registry);
        this.detectedSweep = Counter.builder("ciclicos.files.detected")
                .tag("origin", "sweep").register(registry);
        this.processed = Counter.builder("ciclicos.files.processed").register(registry);
        this.failed = Counter.builder("ciclicos.files.failed").register(registry);
        this.exhausted = Counter.builder("ciclicos.files.exhausted").register(registry);
        this.records = Counter.builder("ciclicos.records.parsed").register(registry);
        this.delivered = Counter.builder("ciclicos.broadcast.delivered").register(registry);
        this.deliveryErrors = Counter.builder("ciclicos.broadcast.failed").register(registry);
        this.acks = Counter.builder("ciclicos.broadcast.acked").register(registry);
        this.pendingDelivered = Counter.builder("ciclicos.pending.delivered").register(registry);
        this.uploadsReceived = Counter.builder("ciclicos.uploads.received").register(registry);
        this.uploadsFailed = Counter.builder("ciclicos.uploads.failed").register(registry);
        this.uploadsSent = Counter.builder("ciclicos.uploads.sent").register(registry);
        this.uploadRetries = Counter.builder("ciclicos.uploads.retries").register(registry);
        this.uploadsAbandoned = Counter.builder("ciclicos.uploads.abandoned").register(registry);
        this.processingTimer = Timer.builder("ciclicos.processing.duration").register(registry);
    }

    public void recordDetected(IntakeTask.DetectionOrigin origin) {
        if (origin == IntakeTask.DetectionOrigin.WATCH_SERVICE) {
            detectedWatch.increment();
        } else {
            detectedSweep.increment();
        }
    }

    public void recordProcessed(long elapsedMs, int recordCount) {
        processed.increment();
        records.increment(recordCount);
        processingTimer.record(elapsedMs, TimeUnit.MILLISECONDS);
    }

    public void recordFailure() {
        failed.increment();
    }

    /** Un archivo agoto sus intentos y quedo bloqueado a la espera del operador. */
    public void recordExhausted() {
        exhausted.increment();
    }

    public void recordBroadcast(BroadcastReport report) {
        delivered.increment(report.delivered());
        deliveryErrors.increment(report.failed());
    }

    public void recordAck() {
        acks.increment();
    }

    /** Un mensaje retenido llego a una APK que no lo tenia. */
    public void recordPendingDelivered() {
        pendingDelivered.increment();
    }

    /** Un conteo devuelto por una APK llego a BoposSuite. */
    public void recordUploadSent() {
        uploadsSent.increment();
    }

    /** El barrido volvio a intentar una subida que no habia salido. */
    public void recordUploadRetry() {
        uploadRetries.increment();
    }

    /** Se dejo de intentar subir un conteo: queda en la carpeta para gestion manual. */
    public void recordUploadAbandoned() {
        uploadsAbandoned.increment();
    }

    /** Una APK devolvio un conteo y quedo escrito en el directorio de salida. */
    public void recordUploadReceived() {
        uploadsReceived.increment();
    }

    /** Un conteo devuelto por una APK se rechazo o no se pudo escribir. */
    public void recordUploadFailure() {
        uploadsFailed.increment();
    }
}
