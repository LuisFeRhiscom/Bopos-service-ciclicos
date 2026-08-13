package com.rh.bpc.ciclicos.exceptions;

/** El archivo seguia creciendo o bloqueado cuando expiro el tiempo de espera. */
public class FileNotStableException extends FileProcessingException {

    public FileNotStableException(String message) {
        super(message);
    }
}
