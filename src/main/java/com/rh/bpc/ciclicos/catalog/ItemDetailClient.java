package com.rh.bpc.ciclicos.catalog;

import com.rh.bpc.ciclicos.config.CatalogProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Cliente del servicio getItemDetailForCycleCount de BoposSuite.
 *
 * <p>Contrato verificado contra el servidor: estilo rpc/literal, namespace
 * {@code http://ofbiz.apache.org/service/}, entrada {@code businessUnitReferenceId} e
 * {@code itemId}, salida {@code itemId}, {@code barCode}, {@code name} y
 * {@code unitOfMeasureCode}. Responde {@code inventoryResponseCode} 01 en exito y 02 en
 * error de validacion.</p>
 *
 * <p>Devuelve un articulo por llamada, no una lista: el catalogo se arma consultando uno
 * a uno los articulos de los conteos pendientes.</p>
 *
 * <p>Se usa HttpClient con extraccion por expresiones regulares en vez de un stack SOAP:
 * la respuesta es plana y una dependencia de JAX-WS costaria mas de lo que resuelve.</p>
 */
@Component
public class ItemDetailClient {

    private static final Logger log = LoggerFactory.getLogger(ItemDetailClient.class);

    private static final String SERVICIO = "getItemDetailForCycleCount";
    private static final String CODIGO_EXITO = "01";

    private final CatalogProperties properties;
    private final HttpClient http;

    public ItemDetailClient(CatalogProperties properties) {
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

    /**
     * Consulta un articulo. {@link Optional#empty()} cuando no existe en el catalogo o la
     * consulta falla: el detalle queda en el log y el llamador solo necesita saber que no
     * lo obtuvo.
     */
    public Optional<CatalogItem> fetch(String itemId) {
        if (!isConfigured() || itemId == null || itemId.isBlank()) {
            return Optional.empty();
        }
        String base = properties.getSoapUrl().replaceAll("/+$", "");
        String cuerpo = """
                <?xml version="1.0" encoding="UTF-8"?>
                <soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/">
                 <soapenv:Body>
                  <ns:%s xmlns:ns="http://ofbiz.apache.org/service/">
                   <businessUnitReferenceId>%s</businessUnitReferenceId>
                   <itemId>%s</itemId>
                  </ns:%s>
                 </soapenv:Body>
                </soapenv:Envelope>
                """.formatted(SERVICIO, escape(properties.getBusinessUnitReferenceId()),
                escape(itemId), SERVICIO);

        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/" + SERVICIO))
                    .timeout(Duration.ofMillis(properties.getTimeoutMs()))
                    .header("Content-Type", "text/xml; charset=UTF-8")
                    .header("SOAPAction", "\"\"")
                    .POST(HttpRequest.BodyPublishers.ofString(cuerpo))
                    .build();

            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.debug("Consulta de articulo con HTTP {} itemId={}", response.statusCode(), itemId);
                return Optional.empty();
            }

            String xml = response.body();
            String codigo = tag(xml, "inventoryResponseCode");
            if (!CODIGO_EXITO.equals(codigo)) {
                // Un articulo inexistente es informacion del catalogo, no una averia.
                log.debug("Articulo no resuelto itemId={} codigo={} motivo={}",
                        itemId, codigo, tag(xml, "errorMessage"));
                return Optional.empty();
            }

            String unidad = tag(xml, "unitOfMeasureCode");
            return Optional.of(new CatalogItem(
                    valueOrDefault(tag(xml, "itemId"), itemId),
                    tag(xml, "barCode"),
                    tag(xml, "name"),
                    unidad.contains(":") ? unidad.substring(unidad.indexOf(':') + 1).trim() : unidad));

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (Exception e) {
            log.debug("Fallo consultando el articulo itemId={} error={}", itemId, e.toString());
            return Optional.empty();
        }
    }

    private static String tag(String xml, String nombre) {
        Matcher m = Pattern.compile("<(?:\\w+:)?" + nombre + "[^>]*>([\\s\\S]*?)</(?:\\w+:)?" + nombre + ">")
                .matcher(xml);
        return m.find() ? m.group(1).trim() : "";
    }

    private static String valueOrDefault(String valor, String porDefecto) {
        return valor == null || valor.isBlank() ? porDefecto : valor;
    }

    private static String escape(String valor) {
        return valor.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
