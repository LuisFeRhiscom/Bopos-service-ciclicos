package com.rh.bpc.ciclicos.catalog;

/** No se pudo entregar el catalogo. El motivo es el que la APK usa para decidir que mostrar. */
public class CatalogUnavailableException extends RuntimeException {

    private final CatalogReason reason;

    public CatalogUnavailableException(CatalogReason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public CatalogReason reason() {
        return reason;
    }
}
