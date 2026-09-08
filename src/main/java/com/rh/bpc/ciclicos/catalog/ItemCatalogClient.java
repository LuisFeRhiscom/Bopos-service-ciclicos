package com.rh.bpc.ciclicos.catalog;

import com.rh.bpc.ciclicos.config.CatalogProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Cliente del servicio getCycleCountItemCatalog de BoposSuite.
 *
 * <p>Contrato verificado contra el servidor: entrada {@code businessUnitReferenceId} y
 * {@code documentStatus}, salida {@code itemCatalogList}. Sin paginacion, porque son los
 * articulos de los documentos de una tienda y no el maestro entero: en la tienda 115 son
 * 21 articulos en menos de tres segundos.</p>
 *
 * <p>Esta acotado por tienda y estado, no por documento: el WSDL no acepta
 * {@code physicalCountDocumentId}. Con varios documentos abiertos en la misma tienda
 * devuelve la union de todos.</p>
 */
@Component
public class ItemCatalogClient {

    private static final Logger log = LoggerFactory.getLogger(ItemCatalogClient.class);

    private static final String SERVICIO = "getCycleCountItemCatalog";
    private static final String CODIGO_EXITO = "01";

    private final CatalogProperties properties;
    private final HttpClient http;

    public ItemCatalogClient(CatalogProperties properties) {
        this.properties = properties;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /** true si hay endpoint y tienda configurados. */
    public boolean isConfigured() {
        return properties.getSoapUrl() != null && !properties.getSoapUrl().isBlank()
                && properties.getBusinessUnitReferenceId() != null
                && !properties.getBusinessUnitReferenceId().isBlank();
    }

    /** Articulos de los documentos de la tienda en el estado configurado. Vacio si falla. */
    public List<CatalogItem> fetch() {
        if (!isConfigured()) {
            return List.of();
        }
        String cuerpo = """
                <?xml version="1.0" encoding="UTF-8"?>
                <soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/">
                 <soapenv:Body>
                  <ns:%s xmlns:ns="http://ofbiz.apache.org/service/">
                   <businessUnitReferenceId>%s</businessUnitReferenceId>
                   <documentStatus>%s</documentStatus>
                  </ns:%s>
                 </soapenv:Body>
                </soapenv:Envelope>
                """.formatted(SERVICIO, escape(properties.getBusinessUnitReferenceId()),
                escape(properties.getDocumentStatus()), SERVICIO);

        String xml = post(cuerpo);
        if (!CODIGO_EXITO.equals(SoapItemParser.tag(xml, "inventoryResponseCode"))) {
            log.debug("Catalogo por documento no entregado motivo={}",
                    SoapItemParser.tag(xml, "inventoryResponseMessage"));
            return List.of();
        }
        return SoapItemParser.parseList(xml, "itemCatalogList");
    }

    /** Aislado para que las pruebas lo sustituyan sin abrir un socket. */
    protected String post(String cuerpo) {
        String base = properties.getSoapUrl().replaceAll("/+$", "");
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/" + SERVICIO))
                    .timeout(Duration.ofMillis(properties.getTimeoutMs()))
                    .header("Content-Type", "text/xml; charset=UTF-8")
                    .header("SOAPAction", "\"\"")
                    .POST(HttpRequest.BodyPublishers.ofString(cuerpo))
                    .build();

            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200 ? response.body() : "";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        } catch (Exception e) {
            log.debug("Fallo consultando el catalogo por documento error={}", e.toString());
            return "";
        }
    }

    private static String escape(String valor) {
        return valor.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
