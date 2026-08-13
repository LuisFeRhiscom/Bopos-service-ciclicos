package com.rh.bpc.ciclicos.exceptions;

/**
 * El conteo devuelto por una APK no se pudo dejar en el directorio de salida.
 *
 * <p>Se distingue de {@link ArchiveException} porque afecta al camino de retorno, no al
 * archivado del CSV de entrada: aqui no hay archivo de origen que preservar, y la APK
 * espera una respuesta que le diga si debe reintentar.</p>
 */
public class UploadException extends FileProcessingException {

    public UploadException(String message) {
        super(message);
    }

    public UploadException(String message, Throwable cause) {
        super(message, cause);
    }
}
