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
 * <p>Los campos de creacion viajan con el conteo y no con el intento: el documento se crea
 * en el primer intento que alcanza BoposSuite, que puede ser un reintento horas despues.</p>
 *
 * @param uploadId    identificador del intento, nombre de sus archivos en el spool
 * @param clientId    APK que devolvio el conteo, para avisarle del desenlace
 * @param messageId   correlacion del mensaje original de la APK
 * @param csvPath     CSV ya escrito en la carpeta de subida
 * @param businessUnitReferenceId tienda, para cerrar el documento
 * @param physicalCountDocumentId documento, para cerrarlo; vacio si hay que crearlo
 * @param createdAt   momento en que la APK lo devolvio, base de la ventana de retencion
 * @param attempts    intentos realizados
 * @param lastAttempt marca del ultimo intento, null si aun no hubo ninguno
 * @param lastError   motivo del ultimo fallo
 * @param documentReferenceText referencia del documento a crear
 * @param longDescription       descripcion del documento a crear
 * @param percentageDeviation   umbral de desviacion del documento a crear
 */
public record PendingUpload(String uploadId, String clientId, String messageId, String csvPath,
                            String businessUnitReferenceId, String physicalCountDocumentId,
                            Instant createdAt, int attempts, Instant lastAttempt, String lastError,
                            String documentReferenceText, String longDescription,
                            String percentageDeviation) {

    public static PendingUpload nuevo(String uploadId, String clientId, String messageId, String csvPath,
                                      String businessUnitReferenceId, String physicalCountDocumentId,
                                      Instant now) {
        return nuevo(uploadId, clientId, messageId, csvPath, businessUnitReferenceId,
                physicalCountDocumentId, now, null, null, null);
    }

    public static PendingUpload nuevo(String uploadId, String clientId, String messageId, String csvPath,
                                      String businessUnitReferenceId, String physicalCountDocumentId,
                                      Instant now, String documentReferenceText, String longDescription,
                                      String percentageDeviation) {
        return new PendingUpload(uploadId, clientId, messageId, csvPath, businessUnitReferenceId,
                physicalCountDocumentId, now, 0, null, null, documentReferenceText, longDescription,
                percentageDeviation);
    }

    public PendingUpload intentado(Instant now, String error) {
        return new PendingUpload(uploadId, clientId, messageId, csvPath, businessUnitReferenceId,
                physicalCountDocumentId, createdAt, attempts + 1, now, error, documentReferenceText,
                longDescription, percentageDeviation);
    }

    /**
     * true si el documento hay que crearlo antes de subir el conteo.
     *
     * <p>Exige el messageId: es la clave con la que el servicio recuerda el documento que ya
     * creo, y sin ella un reenvio crearia otro.</p>
     */
    public boolean creaDocumento() {
        return vacio(physicalCountDocumentId) && !vacio(messageId) && !vacio(businessUnitReferenceId)
                && !vacio(documentReferenceText);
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

    private static boolean vacio(String valor) {
        return valor == null || valor.isBlank();
    }
}
