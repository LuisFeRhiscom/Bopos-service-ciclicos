package com.rh.bpc.ciclicos.exceptions;

/** No se pudo mover el archivo al directorio historico o de cuarentena. */
public class ArchiveException extends FileProcessingException {

    public ArchiveException(String message, Throwable cause) {
        super(message, cause);
    }
}
