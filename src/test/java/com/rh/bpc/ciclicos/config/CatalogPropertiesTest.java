package com.rh.bpc.ciclicos.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class CatalogPropertiesTest {

    @Test
    void resuelveLosDosArchivosPorSeparado() {
        CatalogProperties p = new CatalogProperties();
        p.setPath(Path.of("/datos/catalogo"));
        p.setDocumentPath(Path.of("/datos/documento"));

        assertThat(p.resolvedFile()).isEqualTo(Path.of("/datos/catalogo/CatalogoItemsConteoCiclico.csv"));
        assertThat(p.resolvedDocumentFile())
                .isEqualTo(Path.of("/datos/documento/CatalogoItemsDocumentosCiclicos.csv"));
    }

    @Test
    void sinPathConfiguradoNoHayArchivo() {
        CatalogProperties p = new CatalogProperties();
        assertThat(p.resolvedFile()).isNull();
        assertThat(p.resolvedDocumentFile()).isNull();
    }

    @Test
    void elTamanoDePaginaSeRecortaAlTopeDelServidor() {
        CatalogProperties p = new CatalogProperties();
        assertThat(p.getPageSize()).isEqualTo(500);

        p.setPageSize(5000);
        assertThat(p.getPageSize()).isEqualTo(500);

        p.setPageSize(0);
        assertThat(p.getPageSize()).isEqualTo(1);
    }
}
