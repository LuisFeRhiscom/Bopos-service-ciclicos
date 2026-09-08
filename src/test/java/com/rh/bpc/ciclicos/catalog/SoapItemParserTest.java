package com.rh.bpc.ciclicos.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class SoapItemParserTest {

    private String fixture(String nombre) throws Exception {
        try (var in = getClass().getResourceAsStream("/soap/" + nombre)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void leeLaPaginaDeItemDetailList() throws Exception {
        List<CatalogItem> items =
                SoapItemParser.parseList(fixture("getItemDetailForCycleCount-all-page.xml"), "itemDetailList");

        assertThat(items).hasSize(2);
        assertThat(items.get(0).itemId()).isEqualTo("100000");
        assertThat(items.get(0).barCode()).isEqualTo("8130000075");
        assertThat(items.get(0).name()).startsWith("PROTEC LAB MINI");
        // La unidad llega con prefijo y se entrega limpia.
        assertThat(items.get(0).unitOfMeasure()).isEqualTo("PZA");
        assertThat(items.get(1).itemId()).isEqualTo("100003");
    }

    @Test
    void leeElCatalogoPorDocumento() throws Exception {
        List<CatalogItem> items =
                SoapItemParser.parseList(fixture("getCycleCountItemCatalog-response.xml"), "itemCatalogList");

        assertThat(items).hasSize(2);
        assertThat(items.get(0).itemId()).isEqualTo("17531");
        assertThat(items.get(0).unitOfMeasure()).isEqualTo("AMP");
    }

    @Test
    void unaListaVaciaNoEsUnError() {
        String xml = "<resp><itemCatalogList/></resp>";
        assertThat(SoapItemParser.parseList(xml, "itemCatalogList")).isEmpty();
    }

    @Test
    void leeUnaEtiquetaConOSinPrefijoDeNamespace() {
        assertThat(SoapItemParser.tag("<ns1:totalPages>82</ns1:totalPages>", "totalPages")).isEqualTo("82");
        assertThat(SoapItemParser.tag("<hasNextPage xsi:type=\"xsd:boolean\">true</hasNextPage>", "hasNextPage"))
                .isEqualTo("true");
        assertThat(SoapItemParser.tag("<a>1</a>", "ausente")).isEmpty();
    }
}
