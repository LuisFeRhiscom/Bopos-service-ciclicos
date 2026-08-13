package com.rh.bpc.ciclicos.catalog;

/** No se pudo entregar el catalogo por ninguno de los dos origenes. */
public class CatalogUnavailableException extends RuntimeException {

    public CatalogUnavailableException(String message) {
        super(message);
    }
}
