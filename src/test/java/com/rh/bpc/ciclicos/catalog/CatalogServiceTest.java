package com.rh.bpc.ciclicos.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rh.bpc.ciclicos.config.CatalogProperties;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.IntConsumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CatalogServiceTest {

    @TempDir
    Path tmp;

    private CatalogProperties propiedades() {
        CatalogProperties p = new CatalogProperties();
        p.setPath(tmp.resolve("catalogo"));
        p.setDocumentPath(tmp.resolve("documento"));
        p.setSoapUrl("http://servidor/SOAPService");
        p.setBusinessUnitReferenceId("115");
        return p;
    }

    private void escribirCsv(Path destino, String contenido) throws Exception {
        Files.createDirectories(destino.getParent());
        Files.writeString(destino, contenido, StandardCharsets.UTF_8);
    }

    /** Cliente del catalogo completo que no consulta: devuelve lo que se le ponga. */
    private ItemDetailClient detalle(List<CatalogItem> items, boolean configurado) {
        return new ItemDetailClient(propiedades()) {
            @Override
            public boolean isConfigured() {
                return configurado;
            }

            @Override
            public List<CatalogItem> fetchAll(IntConsumer onPagina) {
                return items;
            }
        };
    }

    private ItemCatalogClient documento(List<CatalogItem> items, boolean configurado) {
        return new ItemCatalogClient(propiedades()) {
            @Override
            public boolean isConfigured() {
                return configurado;
            }

            @Override
            public List<CatalogItem> fetch() {
                return items;
            }
        };
    }

    private CatalogService servicio(CatalogProperties p, List<CatalogItem> completo,
                                    List<CatalogItem> porDocumento, boolean configurado) {
        return new CatalogService(p, detalle(completo, configurado),
                documento(porDocumento, configurado), new CatalogCsvWriter());
    }

    @Test
    void elCsvDelCatalogoCompletoMandaSobreElServicio() throws Exception {
        CatalogProperties p = propiedades();
        escribirCsv(p.resolvedFile(), "Código Artículo;EAN;Nombre;Unidad de Medida\n9;8;DEL ARCHIVO;UN\n");

        CatalogService.Resultado r =
                servicio(p, List.of(), List.of(), true).resolve(CatalogScope.CATALOGO, List.of());

        assertThat(r.origen()).isEqualTo(CatalogService.Origen.CSV);
        assertThat(r.items()).singleElement().extracting(CatalogItem::name).isEqualTo("DEL ARCHIVO");
    }

    @Test
    void sinCsvSeConsultaBoposSuiteYSeDejaElArchivoEnElPath() {
        CatalogProperties p = propiedades();
        CatalogService s = servicio(p, List.of(new CatalogItem("100022", "770", "MEXSANA", "FCO")),
                List.of(), true);

        CatalogService.Resultado r = s.resolve(CatalogScope.CATALOGO, List.of());

        assertThat(r.origen()).isEqualTo(CatalogService.Origen.GENERADO);
        assertThat(r.items()).hasSize(1);
        // Lo generado queda en disco para que la siguiente peticion no repita la hora.
        assertThat(Files.exists(p.resolvedFile())).isTrue();
    }

    @Test
    void sinCsvYSinConexionSeInformaElMotivoExacto() {
        CatalogService s = servicio(propiedades(), List.of(), List.of(), true);

        assertThatThrownBy(() -> s.resolve(CatalogScope.CATALOGO, List.of()))
                .isInstanceOf(CatalogUnavailableException.class)
                .extracting(e -> ((CatalogUnavailableException) e).reason())
                .isEqualTo(CatalogReason.SIN_CSV_NI_CONEXION);
    }

    @Test
    void sinConfigurarElMotivoEsDistinto() {
        CatalogService s = servicio(propiedades(), List.of(), List.of(), false);

        assertThatThrownBy(() -> s.resolve(CatalogScope.CATALOGO, List.of()))
                .isInstanceOf(CatalogUnavailableException.class)
                .extracting(e -> ((CatalogUnavailableException) e).reason())
                .isEqualTo(CatalogReason.SIN_CONFIGURAR);
    }

    @Test
    void elAmbitoDelDocumentoUsaSuPropioArchivoYSuPropioCliente() {
        CatalogProperties p = propiedades();
        CatalogService s = servicio(p, List.of(),
                List.of(new CatalogItem("17531", "770", "ATROPINA", "AMP")), true);

        CatalogService.Resultado r = s.resolve(CatalogScope.DOCUMENTO, List.of());

        assertThat(r.items()).singleElement().extracting(CatalogItem::itemId).isEqualTo("17531");
        assertThat(Files.exists(p.resolvedDocumentFile())).isTrue();
        // El catalogo completo no se toca al resolver el del documento.
        assertThat(Files.exists(p.resolvedFile())).isFalse();
    }
}
