package com.rh.bpc.ciclicos.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.rh.bpc.ciclicos.config.CatalogProperties;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ItemDetailClientTest {

    private CatalogProperties propiedades() {
        CatalogProperties p = new CatalogProperties();
        p.setSoapUrl("http://servidor/webtools/control/SOAPService");
        p.setBusinessUnitReferenceId("115");
        p.setPageSize(2);
        return p;
    }

    private String fixture(String nombre) throws Exception {
        try (var in = getClass().getResourceAsStream("/soap/" + nombre)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** Cliente que devuelve respuestas preparadas y guarda los cuerpos enviados. */
    private static class ClienteFalso extends ItemDetailClient {
        final List<String> enviados = new ArrayList<>();
        final List<String> respuestas = new ArrayList<>();
        int llamada = 0;

        ClienteFalso(CatalogProperties p) {
            super(p);
        }

        @Override
        protected String post(String servicio, String cuerpo) {
            enviados.add(cuerpo);
            return respuestas.get(Math.min(llamada++, respuestas.size() - 1));
        }
    }

    @Test
    void unaPaginaTraeSusArticulosYLaMetadata() throws Exception {
        ClienteFalso cliente = new ClienteFalso(propiedades());
        cliente.respuestas.add(fixture("getItemDetailForCycleCount-all-page.xml"));

        ItemDetailClient.Pagina pagina = cliente.fetchPage(1);

        assertThat(pagina.items()).hasSize(2);
        assertThat(pagina.hasNextPage()).isTrue();
        assertThat(pagina.totalItems()).isEqualTo(40686);
        // El cuerpo pide "all" y lleva la paginacion.
        assertThat(cliente.enviados.get(0))
                .contains("<itemId>all</itemId>")
                .contains("<pageNumber>1</pageNumber>")
                .contains("<pageSize>2</pageSize>");
    }

    @Test
    void elRecorridoSeDetieneCuandoNoHayPaginaSiguiente() throws Exception {
        ClienteFalso cliente = new ClienteFalso(propiedades());
        cliente.respuestas.add(fixture("getItemDetailForCycleCount-all-page.xml"));
        cliente.respuestas.add(
                fixture("getItemDetailForCycleCount-all-page.xml").replace(">true<", ">false<"));

        List<Integer> paginas = new ArrayList<>();
        List<CatalogItem> todos = cliente.fetchAll(paginas::add);

        assertThat(cliente.enviados).hasSize(2);
        assertThat(paginas).containsExactly(1, 2);
        // Las dos paginas del fixture traen los mismos articulos: se deduplican por itemId y EAN.
        assertThat(todos).hasSize(2);
    }

    @Test
    void unCodigoDeErrorDetieneElRecorrido() {
        ClienteFalso cliente = new ClienteFalso(propiedades());
        cliente.respuestas.add("<r><inventoryResponseCode>02</inventoryResponseCode>"
                + "<inventoryResponseMessage>Item [all] does not exist</inventoryResponseMessage></r>");

        assertThat(cliente.fetchPage(1).items()).isEmpty();
        assertThat(cliente.fetchPage(1).hasNextPage()).isFalse();
    }

    @Test
    void sinConfigurarNoSeConsulta() {
        ItemDetailClient cliente = new ItemDetailClient(new CatalogProperties());
        assertThat(cliente.isConfigured()).isFalse();
        assertThat(cliente.fetchAll(p -> {})).isEmpty();
    }
}
