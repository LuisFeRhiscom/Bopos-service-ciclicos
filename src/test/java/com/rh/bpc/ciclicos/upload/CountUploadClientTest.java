package com.rh.bpc.ciclicos.upload;

import static org.assertj.core.api.Assertions.assertThat;

import com.rh.bpc.ciclicos.config.CatalogProperties;
import com.rh.bpc.ciclicos.config.UploadProperties;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CountUploadClientTest {

    private static final String XML = "<Inventory><MessageID>m1</MessageID></Inventory>";

    private CatalogProperties propiedades() {
        CatalogProperties p = new CatalogProperties();
        p.setSoapUrl("http://servidor/webtools/control/SOAPService");
        return p;
    }

    /** Cliente que responde lo que se le prepare por servicio y guarda lo enviado. */
    private static class ClienteFalso extends CountUploadClient {
        final Map<String, String> respuestas = new LinkedHashMap<>();
        final List<String> llamados = new ArrayList<>();
        final List<String> cuerpos = new ArrayList<>();

        ClienteFalso(CatalogProperties p) {
            this(p, new UploadProperties());
        }

        ClienteFalso(CatalogProperties p, UploadProperties u) {
            super(p, u);
        }

        @Override
        protected String post(String servicio, String cuerpo) {
            llamados.add(servicio);
            cuerpos.add(cuerpo);
            return respuestas.getOrDefault(servicio, "");
        }
    }

    private static String actualizacionOk(String extra) {
        return "<r><inventoryResponseCode>01</inventoryResponseCode>"
                + "<inventoryResponseMessage>ok</inventoryResponseMessage>"
                + "<updatedItemList>100022</updatedItemList>"
                + "<updatedItemList>100003</updatedItemList>"
                + "<insertedItemList>100024</insertedItemList>"
                + extra + "</r>";
    }

    @Test
    void sinDesviacionSubeYCierra() {
        ClienteFalso cliente = new ClienteFalso(propiedades());
        cliente.respuestas.put("updateCycleCountDocumentDetail", actualizacionOk(""));
        cliente.respuestas.put("finalizeCycleCountDocument",
                "<r><inventoryResponseCode>01</inventoryResponseCode></r>");

        CountUploadOutcome r = cliente.upload(XML, "115", "10072");

        assertThat(r.destino()).isEqualTo(CountUploadOutcome.Destino.BOPOSSUITE);
        assertThat(r.cerrado()).isTrue();
        assertThat(r.actualizados()).isEqualTo(2);
        assertThat(r.insertados()).isEqualTo(1);
        assertThat(cliente.llamados)
                .containsExactly("updateCycleCountDocumentDetail", "finalizeCycleCountDocument");
        // El cierre identifica tienda y documento, y nunca fuerza.
        assertThat(cliente.cuerpos.get(1))
                .contains("<businessUnitReferenceId>115</businessUnitReferenceId>")
                .contains("<physicalCountDocumentId>10072</physicalCountDocumentId>")
                .doesNotContain("forceFinalize");
    }

    @Test
    void conDesviacionNoSeCierraYSePideReconteo() {
        ClienteFalso cliente = new ClienteFalso(propiedades());
        cliente.respuestas.put("updateCycleCountDocumentDetail", actualizacionOk(
                "<deviationExceededItemList>97246</deviationExceededItemList>"
                        + "<deviationExceededItemList>100004</deviationExceededItemList>"));

        CountUploadOutcome r = cliente.upload(XML, "115", "10072");

        assertThat(r.destino()).isEqualTo(CountUploadOutcome.Destino.BOPOSSUITE);
        assertThat(r.cerrado()).isFalse();
        assertThat(r.necesitaReconteo()).isTrue();
        assertThat(r.desviados()).containsExactly("97246", "100004");
        // Cerrar con desviacion exigiria forceFinalize, que es decision de persona.
        assertThat(cliente.llamados).containsExactly("updateCycleCountDocumentDetail");
    }

    @Test
    void unRechazoDeLaActualizacionNoSeReintenta() {
        ClienteFalso cliente = new ClienteFalso(propiedades());
        cliente.respuestas.put("updateCycleCountDocumentDetail",
                "<r><inventoryResponseCode>02</inventoryResponseCode>"
                        + "<errorMessage>documento cerrado</errorMessage></r>");

        CountUploadOutcome r = cliente.upload(XML, "115", "10072");

        assertThat(r.destino()).isEqualTo(CountUploadOutcome.Destino.ARCHIVO);
        assertThat(r.detalle()).isEqualTo("documento cerrado");
        // Repetir un rechazo da el mismo rechazo.
        assertThat(r.reintentable()).isFalse();
        assertThat(cliente.llamados).containsExactly("updateCycleCountDocumentDetail");
    }

    @Test
    void sinRespuestaDelServidorSeReintenta() {
        ClienteFalso cliente = new ClienteFalso(propiedades());

        CountUploadOutcome r = cliente.upload(XML, "115", "10072");

        assertThat(r.destino()).isEqualTo(CountUploadOutcome.Destino.ARCHIVO);
        assertThat(r.cerrado()).isFalse();
        // BoposSuite caido no es un rechazo: repetirlo puede dar otro resultado.
        assertThat(r.reintentable()).isTrue();
    }

    @Test
    void sinEndpointConfiguradoNoSeIntenta() {
        ClienteFalso cliente = new ClienteFalso(new CatalogProperties());

        CountUploadOutcome r = cliente.upload(XML, "115", "10072");

        assertThat(r.destino()).isEqualTo(CountUploadOutcome.Destino.ARCHIVO);
        assertThat(cliente.llamados).isEmpty();
    }

    @Test
    void elDocumentoNoSeCierraSinIdentificador() {
        ClienteFalso cliente = new ClienteFalso(propiedades());
        cliente.respuestas.put("updateCycleCountDocumentDetail", actualizacionOk(""));

        CountUploadOutcome r = cliente.upload(XML, "115", "");

        assertThat(r.destino()).isEqualTo(CountUploadOutcome.Destino.BOPOSSUITE);
        assertThat(r.cerrado()).isFalse();
        assertThat(cliente.llamados).containsExactly("updateCycleCountDocumentDetail");
    }

    @Test
    void losDesviadosSeReconocenAunqueVenganComoEstructura() {
        // El caso que una regex de texto plano no ve: la lista trae elementos, no valores.
        ClienteFalso cliente = new ClienteFalso(propiedades());
        cliente.respuestas.put("updateCycleCountDocumentDetail",
                "<r><inventoryResponseCode>01</inventoryResponseCode>"
                        + "<deviationExceededItemList>"
                        + "<item><itemId>97246</itemId><quantity>3</quantity></item>"
                        + "<item><itemId>100004</itemId><quantity>7</quantity></item>"
                        + "</deviationExceededItemList></r>");

        CountUploadOutcome r = cliente.upload(XML, "115", "10072");

        assertThat(r.necesitaReconteo()).isTrue();
        assertThat(r.desviados()).containsExactly("97246", "100004");
        // Lo que importa: con desviacion el documento no se cierra.
        assertThat(r.cerrado()).isFalse();
        assertThat(cliente.llamados).containsExactly("updateCycleCountDocumentDetail");
    }

    @Test
    void elPrefijoDeEspacioDeNombresNoImpideLeerLaRespuesta() {
        ClienteFalso cliente = new ClienteFalso(propiedades());
        cliente.respuestas.put("updateCycleCountDocumentDetail",
                "<ns:r xmlns:ns=\"urn:bopos\"><ns:inventoryResponseCode>01</ns:inventoryResponseCode>"
                        + "<ns:updatedItemList>100022</ns:updatedItemList>"
                        + "<ns:deviationExceededItemList>97246</ns:deviationExceededItemList></ns:r>");

        CountUploadOutcome r = cliente.upload(XML, "115", "10072");

        assertThat(r.actualizados()).isEqualTo(1);
        assertThat(r.desviados()).containsExactly("97246");
    }

    @Test
    void unaRespuestaIlegibleNoSeConfundeConExito() {
        // Un proxy que devuelve HTML, o un XML truncado: no se sabe que paso, asi que ni
        // se cierra el documento ni se da el conteo por perdido.
        ClienteFalso cliente = new ClienteFalso(propiedades());
        cliente.respuestas.put("updateCycleCountDocumentDetail", "<html><body>502 Bad Gateway");

        CountUploadOutcome r = cliente.upload(XML, "115", "10072");

        assertThat(r.destino()).isEqualTo(CountUploadOutcome.Destino.ARCHIVO);
        assertThat(r.reintentable()).isTrue();
        assertThat(cliente.llamados).containsExactly("updateCycleCountDocumentDetail");
    }

    @Test
    void unCierreIlegibleDejaElDocumentoAbierto() {
        ClienteFalso cliente = new ClienteFalso(propiedades());
        cliente.respuestas.put("updateCycleCountDocumentDetail", actualizacionOk(""));
        cliente.respuestas.put("finalizeCycleCycleCountDocument", "");

        CountUploadOutcome r = cliente.upload(XML, "115", "10072");

        assertThat(r.destino()).isEqualTo(CountUploadOutcome.Destino.BOPOSSUITE);
        assertThat(r.cerrado()).isFalse();
    }

    @Test
    void conElCierreApagadoElDocumentoQuedaAbierto() {
        UploadProperties sinCierre = new UploadProperties();
        sinCierre.setFinalizeOnCleanUpdate(false);
        ClienteFalso cliente = new ClienteFalso(propiedades(), sinCierre);
        cliente.respuestas.put("updateCycleCountDocumentDetail", actualizacionOk(""));

        CountUploadOutcome r = cliente.upload(XML, "115", "10072");

        assertThat(r.destino()).isEqualTo(CountUploadOutcome.Destino.BOPOSSUITE);
        assertThat(r.cerrado()).isFalse();
        assertThat(r.necesitaReconteo()).isFalse();
        // Las lineas subieron y el documento sigue abierto: no se llamo a finalize.
        assertThat(cliente.llamados).containsExactly("updateCycleCountDocumentDetail");
    }

    @Test
    void porDefectoElCierreSigueEncadenado() {
        ClienteFalso cliente = new ClienteFalso(propiedades());
        cliente.respuestas.put("updateCycleCountDocumentDetail", actualizacionOk(""));
        cliente.respuestas.put("finalizeCycleCountDocument", actualizacionOk(""));

        CountUploadOutcome r = cliente.upload(XML, "115", "10072");

        assertThat(r.cerrado()).isTrue();
        // Por esta via no hay a quien pedirle el finalize, asi que viene encendido.
        assertThat(cliente.llamados)
                .containsExactly("updateCycleCountDocumentDetail", "finalizeCycleCountDocument");
    }

    @Test
    void crearDocumentoDevuelveElIdentificadorYOmiteLaDescripcionVacia() {
        ClienteFalso cliente = new ClienteFalso(propiedades());
        cliente.respuestas.put("createCycleCountDocument",
                "<r><responseMessage>success</responseMessage>"
                        + "<inventoryResponseCode>01</inventoryResponseCode>"
                        + "<physicalCountDocumentId>10190</physicalCountDocumentId></r>");

        CountUploadClient.Creacion r = cliente.crearDocumento("115", "Pasillo 3", " ", "10");

        assertThat(r.ok()).isTrue();
        assertThat(r.documentoId()).isEqualTo("10190");
        assertThat(cliente.llamados).containsExactly("createCycleCountDocument");
        assertThat(cliente.cuerpos.get(0))
                .contains("<businessUnitReferenceId>115</businessUnitReferenceId>")
                .contains("<documentReferenceText>Pasillo 3</documentReferenceText>")
                .contains("<percentageDeviation>10</percentageDeviation>")
                .doesNotContain("longDescription");
    }

    @Test
    void unRechazoAlCrearElDocumentoNoSeReintenta() {
        ClienteFalso cliente = new ClienteFalso(propiedades());
        cliente.respuestas.put("createCycleCountDocument",
                "<r><responseMessage>error</responseMessage><errorMessage>tienda inexistente</errorMessage></r>");

        CountUploadClient.Creacion r = cliente.crearDocumento("999", "Pasillo 3", "", "10");

        assertThat(r.ok()).isFalse();
        assertThat(r.fallo().destino()).isEqualTo(CountUploadOutcome.Destino.ARCHIVO);
        assertThat(r.fallo().reintentable()).isFalse();
        assertThat(r.fallo().detalle()).isEqualTo("tienda inexistente");
    }

    @Test
    void sinRespuestaAlCrearElDocumentoSeReintenta() {
        ClienteFalso cliente = new ClienteFalso(propiedades());

        CountUploadClient.Creacion r = cliente.crearDocumento("115", "Pasillo 3", "", "10");

        assertThat(r.ok()).isFalse();
        assertThat(r.fallo().reintentable()).isTrue();
    }

    @Test
    void unaCreacionSinIdentificadorNoSeDaPorBuena() {
        ClienteFalso cliente = new ClienteFalso(propiedades());
        cliente.respuestas.put("createCycleCountDocument",
                "<r><inventoryResponseCode>01</inventoryResponseCode></r>");

        CountUploadClient.Creacion r = cliente.crearDocumento("115", "Pasillo 3", "", "10");

        assertThat(r.ok()).isFalse();
        assertThat(r.fallo().reintentable()).isFalse();
    }

    @Test
    void elDocumentoCreadoSoloSeEscribeDondeLaApkLoDejoVacio() {
        assertThat(CountUploadClient.rellenarDocumento(
                "<a><ext:DocumentIdentifier></ext:DocumentIdentifier></a>", "10190"))
                .isEqualTo("<a><ext:DocumentIdentifier>10190</ext:DocumentIdentifier></a>");
        assertThat(CountUploadClient.rellenarDocumento(
                "<a><ext:DocumentIdentifier>10072</ext:DocumentIdentifier></a>", "10190"))
                .isEqualTo("<a><ext:DocumentIdentifier>10072</ext:DocumentIdentifier></a>");
    }
}
