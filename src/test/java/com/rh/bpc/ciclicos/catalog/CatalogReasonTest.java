package com.rh.bpc.ciclicos.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CatalogReasonTest {

    @Test
    void elAmbitoSeLeeSinDistinguirMayusculas() {
        assertThat(CatalogScope.desde("CATALOGO")).isEqualTo(CatalogScope.CATALOGO);
        assertThat(CatalogScope.desde("documento")).isEqualTo(CatalogScope.DOCUMENTO);
    }

    @Test
    void sinAmbitoSeAsumeElDelDocumento() {
        // Una APK anterior al ambito no manda scope y espera el comportamiento de siempre,
        // que es el catalogo de los conteos que tiene descargados.
        assertThat(CatalogScope.desde(null)).isEqualTo(CatalogScope.DOCUMENTO);
        assertThat(CatalogScope.desde("")).isEqualTo(CatalogScope.DOCUMENTO);
        assertThat(CatalogScope.desde("otra-cosa")).isEqualTo(CatalogScope.DOCUMENTO);
    }

    @Test
    void laExcepcionLlevaMotivoYDetalle() {
        CatalogUnavailableException e =
                new CatalogUnavailableException(CatalogReason.SIN_CSV_NI_CONEXION, "no hay nada en /catalog");

        assertThat(e.reason()).isEqualTo(CatalogReason.SIN_CSV_NI_CONEXION);
        assertThat(e.getMessage()).isEqualTo("no hay nada en /catalog");
    }
}
