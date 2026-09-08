package com.rh.bpc.ciclicos.catalog;

import com.rh.bpc.ciclicos.config.CatalogProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.IntConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Cliente del servicio getItemDetailForCycleCount de BoposSuite.
 *
 * <p>Contrato verificado contra el servidor: estilo rpc/literal, namespace
 * {@code http://ofbiz.apache.org/service/}, entrada {@code businessUnitReferenceId},
 * {@code itemId}, {@code pageNumber} y {@code pageSize}; salida {@code itemDetailList},
 * {@code hasNextPage}, {@code totalItems} y {@code totalPages}, mas los campos planos del
 * articulo cuando se pide uno concreto. Responde {@code inventoryResponseCode} 01 en
 * exito y 02 en error de validacion.</p>
 *
 * <p>Dos modos con costes muy distintos:</p>
 * <ul>
 *   <li>Un {@code itemId} concreto responde ese articulo en menos de un segundo, pero
 *       solo resuelve por codigo interno: consultarlo con un EAN devuelve 02.</li>
 *   <li>{@code itemId=all} pagina el catalogo entero. El servidor topa {@code pageSize}
 *       en 500, asi que son unas 82 paginas y cerca de una hora para las 40.000 fichas de
 *       una tienda.</li>
 * </ul>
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
     * Consulta un articulo por su codigo interno. {@link Optional#empty()} cuando no
     * existe en el catalogo o la consulta falla: el detalle queda en el log y el llamador
     * solo necesita saber que no lo obtuvo.
     */
    public Optional<CatalogItem> fetch(String itemId) {
        if (!isConfigured() || itemId == null || itemId.isBlank()) {
            return Optional.empty();
        }
        Map<String, String> parametros = new LinkedHashMap<>();
        parametros.put("businessUnitReferenceId", properties.getBusinessUnitReferenceId());
        parametros.put("itemId", itemId);

        String xml = post(SERVICIO, sobre(parametros));
        if (!CODIGO_EXITO.equals(SoapItemParser.tag(xml, "inventoryResponseCode"))) {
            // Un articulo inexistente es informacion del catalogo, no una averia.
            log.debug("Articulo no resuelto itemId={} motivo={}",
                    itemId, SoapItemParser.tag(xml, "inventoryResponseMessage"));
            return Optional.empty();
        }
        return Optional.of(new CatalogItem(
                valueOrDefault(SoapItemParser.tag(xml, "itemId"), itemId),
                SoapItemParser.tag(xml, "barCode"),
                SoapItemParser.tag(xml, "name"),
                SoapItemParser.limpiarUnidad(SoapItemParser.tag(xml, "unitOfMeasureCode"))));
    }

    /** Una pagina del catalogo completo. */
    public record Pagina(List<CatalogItem> items, boolean hasNextPage, int totalItems, int totalPages) {}

    /**
     * Pide una pagina con {@code itemId=all}.
     *
     * <p>Cuando parar sale de {@code hasNextPage}, que es lo que responde el servidor tras
     * aplicar su propio tope de tamano, y no de una division local que podria no
     * coincidir con el recorte que hace el.</p>
     */
    public Pagina fetchPage(int pageNumber) {
        if (!isConfigured()) {
            return new Pagina(List.of(), false, 0, 0);
        }
        Map<String, String> parametros = new LinkedHashMap<>();
        parametros.put("businessUnitReferenceId", properties.getBusinessUnitReferenceId());
        parametros.put("itemId", "all");
        parametros.put("pageNumber", String.valueOf(pageNumber));
        parametros.put("pageSize", String.valueOf(properties.getPageSize()));

        String xml = post(SERVICIO, sobre(parametros));
        if (!CODIGO_EXITO.equals(SoapItemParser.tag(xml, "inventoryResponseCode"))) {
            log.debug("Pagina no entregada pageNumber={} motivo={}",
                    pageNumber, SoapItemParser.tag(xml, "inventoryResponseMessage"));
            return new Pagina(List.of(), false, 0, 0);
        }
        return new Pagina(
                SoapItemParser.parseList(xml, "itemDetailList"),
                "true".equalsIgnoreCase(SoapItemParser.tag(xml, "hasNextPage")),
                entero(SoapItemParser.tag(xml, "totalItems")),
                entero(SoapItemParser.tag(xml, "totalPages")));
    }

    /**
     * Recorre el catalogo completo.
     *
     * <p>{@code onPagina} recibe el numero de cada pagina antes de pedirla, para que el
     * llamador pueda dejar rastro del avance: es un trabajo de cerca de una hora y sin eso
     * no hay forma de saber si sigue vivo.</p>
     *
     * <p>Se deduplica por codigo interno y EAN. Un articulo con dos codigos de barras
     * aparece dos veces, y las dos filas hacen falta para que ambos codigos encuentren el
     * mismo articulo, pero repetidas no aportan nada.</p>
     */
    public List<CatalogItem> fetchAll(IntConsumer onPagina) {
        if (!isConfigured()) {
            return List.of();
        }
        LinkedHashMap<String, CatalogItem> unicos = new LinkedHashMap<>();
        int pagina = 1;
        for (;;) {
            onPagina.accept(pagina);
            Pagina p = fetchPage(pagina);
            for (CatalogItem item : p.items()) {
                unicos.putIfAbsent(item.itemId() + " " + item.barCode(), item);
            }
            if (!p.hasNextPage() || p.items().isEmpty()) {
                return new ArrayList<>(unicos.values());
            }
            pagina += 1;
        }
    }

    /**
     * Envia el sobre y devuelve el cuerpo de la respuesta, o vacio si no se pudo.
     *
     * <p>Aislado en su propio metodo para que las pruebas puedan sustituirlo sin abrir un
     * socket ni levantar un servidor.</p>
     */
    protected String post(String servicio, String cuerpo) {
        String base = properties.getSoapUrl().replaceAll("/+$", "");
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/" + servicio))
                    .timeout(Duration.ofMillis(properties.getTimeoutMs()))
                    .header("Content-Type", "text/xml; charset=UTF-8")
                    .header("SOAPAction", "\"\"")
                    .POST(HttpRequest.BodyPublishers.ofString(cuerpo))
                    .build();

            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.debug("Consulta con HTTP {} servicio={}", response.statusCode(), servicio);
                return "";
            }
            return response.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        } catch (Exception e) {
            log.debug("Fallo consultando servicio={} error={}", servicio, e.toString());
            return "";
        }
    }

    /** Sobre SOAP con los parametros en el orden en que se pusieron. */
    private static String sobre(Map<String, String> parametros) {
        StringBuilder cuerpo = new StringBuilder();
        parametros.forEach((k, v) -> cuerpo.append("   <").append(k).append('>')
                .append(escape(v)).append("</").append(k).append(">\n"));
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/">
                 <soapenv:Body>
                  <ns:%s xmlns:ns="http://ofbiz.apache.org/service/">
                %s  </ns:%s>
                 </soapenv:Body>
                </soapenv:Envelope>
                """.formatted(SERVICIO, cuerpo, SERVICIO);
    }

    private static int entero(String valor) {
        try {
            return Integer.parseInt(valor.trim());
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static String valueOrDefault(String valor, String porDefecto) {
        return valor == null || valor.isBlank() ? porDefecto : valor;
    }

    private static String escape(String valor) {
        return valor.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
