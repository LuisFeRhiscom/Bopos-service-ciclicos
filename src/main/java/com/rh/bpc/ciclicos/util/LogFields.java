package com.rh.bpc.ciclicos.util;

/**
 * Claves del contexto de log (MDC). Centralizarlas evita que cada clase invente su
 * propio nombre y permite consultar los logs de forma estructurada.
 */
public final class LogFields {

    public static final String TRACE_ID = "traceId";
    public static final String FILE = "file";
    public static final String MESSAGE_ID = "messageId";
    public static final String CLIENT_ID = "clientId";
    public static final String SESSION_ID = "sessionId";
    public static final String STAGE = "stage";

    private LogFields() {
    }
}
