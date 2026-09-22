package com.rh.bpc.ciclicos.config;

import jakarta.validation.constraints.Min;
import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Devolucion a BoposSuite del conteo que termina la APK (prefijo {@code count-upload}).
 *
 * <p>Va aparte de {@code csv.upload-path}, que es la carpeta donde queda el CSV, porque
 * son dos cosas distintas: alli se escribe siempre, y esto decide si ademas se sube.</p>
 *
 * <p>La subida no puede correr en el hilo del WebSocket. Son dos llamadas SOAP encadenadas
 * y cada una admite {@code catalog.timeout-ms}: un BoposSuite lento dejaria la sesion de
 * esa APK bloqueada todo ese tiempo. Se ejecuta en un pool propio y el ACK espera como
 * mucho {@link #replyTimeoutMs}.</p>
 */
@Validated
@ConfigurationProperties(prefix = "count-upload")
public class UploadProperties {

    /**
     * Con false el conteo solo se escribe en la carpeta y lo sube el operador a mano,
     * que es el comportamiento anterior a esta funcionalidad.
     */
    private boolean enabled = true;

    /**
     * Si el servicio cierra el documento cuando la actualizacion sale sin desviacion.
     *
     * <p>La APK ya no lo hace: subir las lineas y cerrar el documento son dos actos con su
     * endpoint cada uno, y encadenarlos dejaba el conteo cerrado por haber pulsado
     * Sincronizar. Aqui sigue en true porque no hay nadie a quien pedirle el cierre: el
     * operario que devuelve por esta via trabaja sin acceso a BoposSuite, que es la razon
     * de que vaya por el PC.</p>
     *
     * <p>En false el documento queda abierto con las lineas subidas, y cerrarlo pasa a ser
     * tarea de una persona desde BoposSuite. Ponerlo en false sin avisar a operaciones deja
     * documentos abiertos que nadie esta esperando cerrar.</p>
     */
    private boolean finalizeOnCleanUpdate = true;

    /**
     * Directorio del spool de subidas pendientes. Relativo al directorio de trabajo del
     * proceso, igual que {@code config/}.
     */
    private Path spoolPath = Path.of("upload-spool");

    /**
     * Espera maxima del ACK por el desenlace de la subida. Agotada, la APK recibe el ACK
     * diciendo que el conteo quedo en cola y el resultado le llega despues en un
     * {@code COUNT_UPLOAD_RESULT}.
     */
    @Min(0)
    private long replyTimeoutMs = 10_000;

    /**
     * Espera de la comprobacion previa de BoposSuite.
     *
     * Mas corta que la subida a proposito: el operario esta delante esperando a que la
     * APK le diga si puede subir o no.
     */
    private long probeTimeoutMs = 5_000;

    /** Periodo del barrido que reintenta las subidas que no salieron. */
    @Min(1000)
    private long retryIntervalMs = 60_000;

    /** Intentos por conteo antes de rendirse y dejarlo para gestion manual. */
    @Min(1)
    private int maxAttempts = 5;

    /** Edad maxima de una subida pendiente. Cumplida, se abandona aunque queden intentos. */
    @Min(60_000)
    private long retentionMs = 24 * 60 * 60 * 1000L;

    /**
     * Subidas simultaneas. Mas de una para que un conteo lento no retenga a los demas;
     * pocas para no saturar OFBiz, que es el mismo servidor que atiende el catalogo.
     */
    @Min(1)
    private int workers = 2;

    /** Tope de subidas encoladas a la vez. Superado, el conteo queda para el barrido. */
    @Min(1)
    private int queueCapacity = 64;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isFinalizeOnCleanUpdate() {
        return finalizeOnCleanUpdate;
    }

    public void setFinalizeOnCleanUpdate(boolean finalizeOnCleanUpdate) {
        this.finalizeOnCleanUpdate = finalizeOnCleanUpdate;
    }

    public Path getSpoolPath() {
        return spoolPath;
    }

    public void setSpoolPath(Path spoolPath) {
        this.spoolPath = spoolPath;
    }

    public long getReplyTimeoutMs() {
        return replyTimeoutMs;
    }

    public void setReplyTimeoutMs(long replyTimeoutMs) {
        this.replyTimeoutMs = replyTimeoutMs;
    }

    public long getProbeTimeoutMs() {
        return probeTimeoutMs;
    }

    public void setProbeTimeoutMs(long probeTimeoutMs) {
        this.probeTimeoutMs = probeTimeoutMs;
    }

    public long getRetryIntervalMs() {
        return retryIntervalMs;
    }

    public void setRetryIntervalMs(long retryIntervalMs) {
        this.retryIntervalMs = retryIntervalMs;
    }

    public int getMaxAttempts() {
        return maxAttempts;
    }

    public void setMaxAttempts(int maxAttempts) {
        this.maxAttempts = maxAttempts;
    }

    public long getRetentionMs() {
        return retentionMs;
    }

    public void setRetentionMs(long retentionMs) {
        this.retentionMs = retentionMs;
    }

    public int getWorkers() {
        return workers;
    }

    public void setWorkers(int workers) {
        this.workers = workers;
    }

    public int getQueueCapacity() {
        return queueCapacity;
    }

    public void setQueueCapacity(int queueCapacity) {
        this.queueCapacity = queueCapacity;
    }
}
