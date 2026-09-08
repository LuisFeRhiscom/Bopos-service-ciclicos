package com.rh.bpc.ciclicos.catalog;

import java.util.Locale;

/**
 * Que catalogo se esta pidiendo.
 *
 * <p>{@link #DOCUMENTO} son los articulos de los conteos de la tienda: decenas, se
 * resuelve en segundos y sirve para cotejar el documento y traducir lo escaneado.
 * {@link #CATALOGO} es el maestro completo: decenas de miles, y hace falta para dar de
 * alta un articulo que no venia en el documento.</p>
 */
public enum CatalogScope {
    DOCUMENTO,
    CATALOGO;

    /** Lo desconocido cae en DOCUMENTO: es lo que pedian las APK anteriores al ambito. */
    public static CatalogScope desde(String valor) {
        if (valor == null || valor.isBlank()) {
            return DOCUMENTO;
        }
        try {
            return valueOf(valor.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return DOCUMENTO;
        }
    }
}
