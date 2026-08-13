package com.rh.bpc.ciclicos.util;

import java.util.UUID;

/** Generador de identificadores de correlacion cortos para logs y mensajes. */
public final class TraceIds {

    private TraceIds() {
    }

    public static String next() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }
}
