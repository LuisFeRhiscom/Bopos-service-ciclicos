package com.rh.bpc.ciclicos.upload;

import java.time.Duration;
import java.time.Instant;

/**
 * Subida a BoposSuite que todavia no salio.
 *
 * <p>No lleva el {@code inventoryXml}. Un conteo grande pesa lo que pese el documento y
 * el spool puede acumular varios: el XML vive en disco y
 * {@link PendingUploadStore#xmlOf(String)} lo lee en el momento del intento.</p>
 *
 * @param uploadId    identificador del intento, nombre de sus archivos en el spool
 * @param clientId    APK que devolvio el conteo, para avisarle del desenlace
 * @param messageId   correlacion del mensaje original de la APK
 * @param csvPath     CSV ya escrito en la carpeta de subida
 * @param businessUnitReferenceId tienda, para cerrar el documento
 * @param physicalCountDocumentId documento, para cerrarlo
 * @param createdAt   momento en que la APK lo devolvio, base de la ventana de retencion
 * @param attempts    intentos realizados
 * @param lastAttempt marca del ultimo intento, null si aun no hubo ninguno
 * @param lastError   motivo del ultimo fallo
 */
public record PendingUpload(String uploadId, String clientId, String messageId, String csvPath,
                            String businessUnitReferenceId, String physicalCountDocumentId,
                            Instant createdAt, int attempts, Instant lastAttempt, String lastError) {

    public static PendingUpload nuevo(String uploadId, String clientId, String messageId, String csvPath,
                                      String businessUnitReferenceId, String physicalCountDocumentId,
                                      Instant now) {
        return new PendingUpload(uploadId, clientId, messageId, csvPath, businessUnitReferenceId,
                physicalCountDocumentId, now, 0, null, null);
    }

    public PendingUpload intentado(Instant now, String error) {
        return new PendingUpload(uploadId, clientId, messageId, csvPath, businessUnitReferenceId,
                physicalCountDocumentId, createdAt, attempts + 1, now, error);
    }

    public boolean expired(Instant now, long retentionMs) {
        return Duration.between(createdAt, now).toMillis() > retentionMs;
    }

    /** true si toca reintentarlo: quedan intentos, no vencio y paso el periodo de espera. */
    public boolean due(Instant now, long intervalMs, int maxAttempts, long retentionMs) {
        if (attempts >= maxAttempts || expired(now, retentionMs)) {
            return false;
        }
        return lastAttempt == null || Duration.between(lastAttempt, now).toMillis() >= intervalMs;
    }

    /** true si ya no se va a reintentar mas. */
    public boolean agotado(Instant now, int maxAttempts, long retentionMs) {
        return attempts >= maxAttempts || expired(now, retentionMs);
    }
}
