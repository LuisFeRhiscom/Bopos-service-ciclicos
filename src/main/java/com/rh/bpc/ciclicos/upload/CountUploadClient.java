package com.rh.bpc.ciclicos.upload;

import com.rh.bpc.ciclicos.config.CatalogProperties;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Devuelve a BoposSuite el conteo que termino la APK.
 *
 * <p>Son dos servicios en orden. {@code updateCycleCountDocumentDetail} sube las cantidades
 * y responde, entre otras listas, {@code deviationExceededItemList}: los articulos que
 * superan el porcentaje de desviacion del documento. Si esa lista trae algo, el documento
 * no se cierra y el operario tiene que recontar, asi que
 * {@code finalizeCycleCountDocument} solo se llama cuando viene vacia.</p>
 *
 * <p>Nunca se manda {@code forceFinalize}. Saltarse el umbral de desviacion es una decision
 * de persona y este es un proceso desatendido.</p>
 *
 * <p>La respuesta se lee con un parser XML y no con expresiones regulares. La diferencia
 * importa en un solo punto, pero es el que decide si el documento se cierra: si BoposSuite
 * devuelve los articulos desviados como estructuras en lugar de como texto, una regex de
 * {@code [^<]*} no encuentra ninguno y el documento se cerraria dando por bueno un conteo
 * que hay que recontar. Una respuesta que no se puede leer se trata como fallo temporal,
 * nunca como exito.</p>
 */
@Component
public class CountUploadClient {

    private static final Logger log = LoggerFactory.getLogger(CountUploadClient.class);

    private static final String ACTUALIZAR = "updateCycleCountDocumentDetail";
    private static final String FINALIZAR = "finalizeCycleCountDocument";
    private static final String CODIGO_EXITO = "01";
    /** Nombres con los que BoposSuite identifica un articulo dentro de una estructura. */
    private static final List<String> CAMPOS_ID =
            List.of("itemid", "productid", "itemcode", "sku", "id", "code");

    private final CatalogProperties properties;
    private final HttpClient http;

    public CountUploadClient(CatalogProperties properties) {
        this.properties = properties;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /** true si hay endpoint configurado. La tienda viaja en cada conteo, no en la config. */
    public boolean isConfigured() {
        return properties.getSoapUrl() != null && !properties.getSoapUrl().isBlank();
    }

    /**
     * Sube el conteo y, si no hay desviacion, cierra el documento.
     *
     * <p>Nunca lanza: el conteo ya esta escrito en disco y lo que el llamador necesita saber
     * es donde acabo, no por que excepcion. Lo que si distingue es si tiene sentido volver
     * a intentarlo, porque de eso depende que el conteo entre en el spool de reintentos.</p>
     */
    public CountUploadOutcome upload(String inventoryXml, String businessUnitReferenceId,
                                     String physicalCountDocumentId) {
        if (!isConfigured()) {
            return CountUploadOutcome.enArchivo("BoposSuite no esta configurado en el servicio");
        }
        if (inventoryXml == null || inventoryXml.isBlank()) {
            return CountUploadOutcome.enArchivo("el conteo no trae el documento XML para subirlo");
        }

        String respuesta = post(ACTUALIZAR, sobre(ACTUALIZAR, "inventoryDocument", inventoryXml));
        if (respuesta.isEmpty()) {
            return CountUploadOutcome.reintentable("BoposSuite no respondio a la actualizacion");
        }
        Document actualizacion = parse(respuesta);
        if (actualizacion == null) {
            return CountUploadOutcome.reintentable("la respuesta de la actualizacion no es XML legible");
        }
        if (!CODIGO_EXITO.equals(tag(actualizacion, "inventoryResponseCode"))) {
            return CountUploadOutcome.enArchivo(motivo(actualizacion));
        }

        List<String> desviados = lista(actualizacion, "deviationExceededItemList");
        int actualizados = lista(actualizacion, "updatedItemList").size();
        int insertados = lista(actualizacion, "insertedItemList").size();
        int descartados = lista(actualizacion, "discardedItemList").size();
        List<String> fallidos = lista(actualizacion, "failedItemList");
        String detalle = tag(actualizacion, "inventoryResponseMessage");

        if (!desviados.isEmpty()) {
            // El documento queda abierto a proposito: cerrarlo exigiria forceFinalize.
            log.info("Conteo subido con articulos fuera de desviacion documento={} desviados={}",
                    physicalCountDocumentId, desviados.size());
            return new CountUploadOutcome(CountUploadOutcome.Destino.BOPOSSUITE, false, desviados,
                    actualizados, insertados, descartados, fallidos, detalle);
        }

        boolean cerrado = finalizar(businessUnitReferenceId, physicalCountDocumentId);
        log.info("Conteo subido a BoposSuite documento={} actualizados={} insertados={} cerrado={}",
                physicalCountDocumentId, actualizados, insertados, cerrado);
        return new CountUploadOutcome(CountUploadOutcome.Destino.BOPOSSUITE, cerrado, List.of(),
                actualizados, insertados, descartados, fallidos, detalle);
    }

    private boolean finalizar(String businessUnitReferenceId, String physicalCountDocumentId) {
        if (physicalCountDocumentId == null || physicalCountDocumentId.isBlank()) {
            log.warn("No se cierra el documento: el conteo no trae identificador");
            return false;
        }
        String cuerpo = """
                <?xml version="1.0" encoding="UTF-8"?>
                <soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/">
                 <soapenv:Body>
                  <ns:%s xmlns:ns="http://ofbiz.apache.org/service/">
                   <businessUnitReferenceId>%s</businessUnitReferenceId>
                   <physicalCountDocumentId>%s</physicalCountDocumentId>
                  </ns:%s>
                 </soapenv:Body>
                </soapenv:Envelope>
                """.formatted(FINALIZAR, escape(businessUnitReferenceId),
                escape(physicalCountDocumentId), FINALIZAR);

        Document respuesta = parse(post(FINALIZAR, cuerpo));
        if (respuesta != null && CODIGO_EXITO.equals(tag(respuesta, "inventoryResponseCode"))) {
            return true;
        }
        log.warn("El documento no se cerro documento={} motivo={}",
                physicalCountDocumentId, respuesta == null ? "sin respuesta legible" : motivo(respuesta));
        return false;
    }

    /** Sobre SOAP de un solo parametro, que es lo que necesita la actualizacion. */
    private static String sobre(String servicio, String parametro, String valor) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/">
                 <soapenv:Body>
                  <ns:%s xmlns:ns="http://ofbiz.apache.org/service/">
                   <%s>%s</%s>
                  </ns:%s>
                 </soapenv:Body>
                </soapenv:Envelope>
                """.formatted(servicio, parametro, escape(valor), parametro, servicio);
    }

    /** Aislado para que las pruebas lo sustituyan sin abrir un socket. */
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
                log.warn("Servicio {} respondio HTTP {}", servicio, response.statusCode());
                return "";
            }
            return response.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        } catch (Exception e) {
            log.warn("Fallo llamando a {} error={}", servicio, e.toString());
            return "";
        }
    }

    /**
     * Lee la respuesta.
     *
     * <p>Sin espacios de nombres y comparando por nombre local: da igual que el servidor
     * cambie el prefijo, y una respuesta con un prefijo sin declarar se sigue leyendo en
     * lugar de convertirse en un fallo. Sin DTD ni entidades externas, porque el XML lo
     * escribe otro sistema.</p>
     *
     * @return null si no es XML legible
     */
    private static Document parse(String xml) {
        if (xml == null || xml.isBlank()) {
            return null;
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setNamespaceAware(false);
            factory.setExpandEntityReferences(false);
            return factory.newDocumentBuilder()
                    .parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            log.warn("Respuesta de BoposSuite ilegible error={}", e.toString());
            return null;
        }
    }

    /** Texto del primer elemento con ese nombre local, vacio si no aparece. */
    private static String tag(Document xml, String nombre) {
        List<Element> encontrados = elementos(xml, nombre);
        return encontrados.isEmpty() ? "" : encontrados.get(0).getTextContent().trim();
    }

    /**
     * Valores de una lista, como {@code deviationExceededItemList}.
     *
     * <p>Admite las dos formas en que puede venir: un elemento repetido por articulo, y un
     * unico elemento que contiene un hijo por articulo. Un articulo que no expone
     * identificador cuenta igual: lo que decide si hay que recontar es que la lista traiga
     * algo, no que se sepa nombrarlo.</p>
     */
    private static List<String> lista(Document xml, String etiqueta) {
        List<Element> encontrados = elementos(xml, etiqueta);
        List<Element> entradas = encontrados.size() == 1 && !hijos(encontrados.get(0)).isEmpty()
                ? hijos(encontrados.get(0))
                : encontrados;

        List<String> valores = new ArrayList<>();
        for (Element entrada : entradas) {
            String valor = identificador(entrada);
            if (!valor.isEmpty()) {
                valores.add(valor);
            }
        }
        return valores;
    }

    /** Identificador legible de una entrada de lista, venga como texto o como estructura. */
    private static String identificador(Element entrada) {
        List<Element> hijos = hijos(entrada);
        if (hijos.isEmpty()) {
            return entrada.getTextContent().trim();
        }
        for (Element hijo : hijos) {
            if (CAMPOS_ID.contains(local(hijo).toLowerCase()) && !hijo.getTextContent().isBlank()) {
                return hijo.getTextContent().trim();
            }
        }
        String texto = entrada.getTextContent().trim().replaceAll("\\s+", " ");
        return texto.isEmpty() ? "(sin identificador)" : texto;
    }

    private static String motivo(Document xml) {
        String detalle = tag(xml, "errorMessage");
        if (detalle.isEmpty()) {
            detalle = tag(xml, "inventoryResponseMessage");
        }
        if (detalle.isEmpty()) {
            detalle = tag(xml, "faultstring");
        }
        return detalle.isEmpty() ? "BoposSuite rechazo la peticion" : detalle;
    }

    /** Todos los elementos del documento cuyo nombre local coincide, en orden. */
    private static List<Element> elementos(Document xml, String nombre) {
        List<Element> encontrados = new ArrayList<>();
        NodeList todos = xml.getElementsByTagName("*");
        for (int i = 0; i < todos.getLength(); i++) {
            Element elemento = (Element) todos.item(i);
            if (local(elemento).equalsIgnoreCase(nombre)) {
                encontrados.add(elemento);
            }
        }
        return encontrados;
    }

    private static List<Element> hijos(Element padre) {
        List<Element> hijos = new ArrayList<>();
        NodeList nodos = padre.getChildNodes();
        for (int i = 0; i < nodos.getLength(); i++) {
            if (nodos.item(i).getNodeType() == Node.ELEMENT_NODE) {
                hijos.add((Element) nodos.item(i));
            }
        }
        return hijos;
    }

    private static String local(Element elemento) {
        String nombre = elemento.getNodeName();
        int dosPuntos = nombre.indexOf(':');
        return dosPuntos < 0 ? nombre : nombre.substring(dosPuntos + 1);
    }

    private static String escape(String valor) {
        return valor == null ? "" : valor.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
