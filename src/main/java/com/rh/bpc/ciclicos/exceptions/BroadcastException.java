package com.rh.bpc.ciclicos.exceptions;

/** Fallo irrecuperable al intentar distribuir un mensaje. */
public class BroadcastException extends FileProcessingException {

    public BroadcastException(String message, Throwable cause) {
        super(message, cause);
    }
}
