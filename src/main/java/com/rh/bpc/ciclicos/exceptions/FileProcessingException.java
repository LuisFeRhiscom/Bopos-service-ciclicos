package com.rh.bpc.ciclicos.exceptions;

/**
 * Raiz de la jerarquia de errores del pipeline. Nunca escapa del worker: se registra
 * y el archivo se envia a cuarentena, el servicio sigue monitoreando.
 */
public class FileProcessingException extends RuntimeException {

    public FileProcessingException(String message) {
        super(message);
    }

    public FileProcessingException(String message, Throwable cause) {
        super(message, cause);
    }
}
