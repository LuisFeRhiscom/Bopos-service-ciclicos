package com.rh.bpc.ciclicos.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.rh.bpc.ciclicos.config.CatalogProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/**
 * Comprobacion contra el BoposSuite real. No corre en la suite normal.
 *
 * <p>Necesita la VPN y el servidor en pie, asi que se activa a proposito:</p>
 * <pre>CATALOGO_REAL=1 mvn test -Dtest=VerificacionRealTest</pre>
 *
 * <p>No cubre el recorrido completo del catalogo: son 82 paginas y cerca de una hora.
 * Comprueba la primera pagina, que es donde se veria un cambio de contrato.</p>
 */
@EnabledIfEnvironmentVariable(named = "CATALOGO_REAL", matches = "1")
class VerificacionRealTest {

    @TempDir
    Path tmp;

    private CatalogProperties propiedades() {
        CatalogProperties p = new CatalogProperties();
        p.setPath(tmp.resolve("catalogo"));
        p.setDocumentPath(tmp.resolve("documento"));
        p.setSoapUrl("http://128.1.175.64:8080/webtools/control/SOAPService");
        p.setBusinessUnitReferenceId("115");
        p.setDocumentStatus("CLOSED");
        p.setPageSize(3);
        return p;
    }

    @Test
    void catalogoPorDocumentoContraElServidorReal() {
        CatalogProperties p = propiedades();
        CatalogService s = new CatalogService(p, new ItemDetailClient(p),
                new ItemCatalogClient(p), new CatalogCsvWriter());

        CatalogService.Resultado r = s.resolve(CatalogScope.DOCUMENTO, List.of());
        System.out.println(">>> DOCUMENTO origen=" + r.origen() + " articulos=" + r.items().size());
        System.out.println(">>> primero=" + r.items().get(0));

        assertThat(r.origen()).isEqualTo(CatalogService.Origen.GENERADO);
        assertThat(r.items()).isNotEmpty();
        assertThat(Files.exists(p.resolvedDocumentFile())).isTrue();

        // Segunda vuelta: ya hay CSV, debe salir del disco y coincidir.
        CatalogService.Resultado dos = s.resolve(CatalogScope.DOCUMENTO, List.of());
        System.out.println(">>> segunda vuelta origen=" + dos.origen() + " articulos=" + dos.items().size());
        assertThat(dos.origen()).isEqualTo(CatalogService.Origen.CSV);
        assertThat(dos.items()).hasSameSizeAs(r.items());
    }

    @Test
    void unaPaginaDelCatalogoCompletoContraElServidorReal() {
        ItemDetailClient cliente = new ItemDetailClient(propiedades());

        ItemDetailClient.Pagina pagina = cliente.fetchPage(1);
        System.out.println(">>> CATALOGO pagina1 articulos=" + pagina.items().size()
                + " hasNext=" + pagina.hasNextPage()
                + " totalItems=" + pagina.totalItems()
                + " totalPages=" + pagina.totalPages());
        System.out.println(">>> primero=" + pagina.items().get(0));

        assertThat(pagina.items()).isNotEmpty();
        assertThat(pagina.hasNextPage()).isTrue();
        assertThat(pagina.totalItems()).isGreaterThan(1000);
    }
}
