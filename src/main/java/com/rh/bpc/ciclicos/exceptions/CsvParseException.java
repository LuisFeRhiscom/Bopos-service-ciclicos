package com.rh.bpc.ciclicos.exceptions;

/** El archivo existe y es legible pero su contenido no es un CSV valido o esta vacio. */
public class CsvParseException extends FileProcessingException {

    public CsvParseException(String message) {
        super(message);
    }

    public CsvParseException(String message, Throwable cause) {
        super(message, cause);
    }
}
