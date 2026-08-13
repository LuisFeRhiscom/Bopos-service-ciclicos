package com.rh.bpc.ciclicos.websocket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.rh.bpc.ciclicos.catalog.CatalogItem;
import com.rh.bpc.ciclicos.catalog.CatalogService;
import com.rh.bpc.ciclicos.catalog.CatalogUnavailableException;
import com.rh.bpc.ciclicos.config.WebSocketProperties;
import com.rh.bpc.ciclicos.models.ClientConnection;
import com.rh.bpc.ciclicos.util.LogFields;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

/**
 * Atiende la solicitud de catalogo que envia la APK en modo offline.
 *
 * <p>La APK no sabe si el catalogo saldra del CSV o de BoposSuite, ni le hace falta:
 * pide la lista y {@link CatalogService} decide el origen. Con eso el dispositivo puede
 * traducir el EAN que escanea al codigo interno con el que viene el conteo, y rechazar lo
 * que no pertenece al documento.</p>
 *
 * <p>Siempre responde, con el catalogo o con el motivo. Un silencio dejaria a la APK
 * esperando sin saber si el servicio esta vivo.</p>
 */
@Component
public class CatalogRequestReceiver {

    private static final Logger log = LoggerFactory.getLogger(CatalogRequestReceiver.class);

    /** Tipo del mensaje que envia la APK. */
    public static final String MESSAGE_TYPE = "CICLICOS_CATALOG_REQUEST";
    /** Tipo de la respuesta con el catalogo. */
    public static final String RESPONSE_TYPE = "CICLICOS_CATALOG";
    /** Tipo de la respuesta cuando no se pudo entregar. */
    public static final String ERROR_TYPE = "CICLICOS_CATALOG_ERROR";

    /** Columnas con las que viaja el catalogo, iguales para ambos origenes. */
    private static final List<String> COLUMNAS =
            List.of("Código Artículo", "EAN", "Nombre", "Unidad de Medida");

    private final CatalogService catalogService;
    private final WebSocketProperties webSocketProperties;
    private final ObjectMapper objectMapper;

    public CatalogRequestReceiver(CatalogService catalogService, WebSocketProperties webSocketProperties,
                                  ObjectMapper objectMapper) {
        this.catalogService = catalogService;
        this.webSocketProperties = webSocketProperties;
        this.objectMapper = objectMapper;
    }

    /** Procesa la solicitud y responde. No propaga excepciones. */
    public void receive(JsonNode message, ClientConnection connection) {
        MDC.put(LogFields.CLIENT_ID, connection.clientId());
        try {
            List<String> solicitados = leerItems(message);
            log.info("Solicitud de catalogo clientId={} articulosSolicitados={}",
                    connection.clientId(), solicitados.size());

            CatalogService.Resultado resultado = catalogService.resolve(solicitados);
            responder(connection, resultado);

        } catch (CatalogUnavailableException e) {
            log.warn("No se pudo entregar el catalogo clientId={} motivo={}",
                    connection.clientId(), e.getMessage());
            responderError(connection, e.getMessage());
        } catch (RuntimeException e) {
            log.error("Error inesperado resolviendo el catalogo error={}", e.toString(), e);
            responderError(connection, e.toString());
        } finally {
            MDC.remove(LogFields.CLIENT_ID);
        }
    }

    private List<String> leerItems(JsonNode message) {
        List<String> items = new ArrayList<>();
        JsonNode nodo = message.path("items");
        if (nodo.isArray()) {
            nodo.forEach(n -> {
                String v = n.asText("");
                if (!v.isBlank()) {
                    items.add(v.trim());
                }
            });
        }
        return items;
    }

    private void responder(ClientConnection connection, CatalogService.Resultado resultado) {
        ObjectNode respuesta = objectMapper.createObjectNode();
        respuesta.put("type", RESPONSE_TYPE);
        respuesta.put("messageId", UUID.randomUUID().toString());
        respuesta.put("origen", resultado.origen().name());
        respuesta.put("generatedAt", Instant.now().toString());
        respuesta.put("recordCount", resultado.items().size());

        ArrayNode columnas = respuesta.putArray("columns");
        COLUMNAS.forEach(columnas::add);

        ArrayNode filas = respuesta.putArray("records");
        for (CatalogItem item : resultado.items()) {
            ObjectNode fila = filas.addObject();
            fila.put(COLUMNAS.get(0), item.itemId());
            fila.put(COLUMNAS.get(1), item.barCode());
            fila.put(COLUMNAS.get(2), item.name());
            fila.put(COLUMNAS.get(3), item.unitOfMeasure());
        }

        if (!resultado.sinResolver().isEmpty()) {
            ArrayNode pendientes = respuesta.putArray("sinResolver");
            resultado.sinResolver().forEach(pendientes::add);
        }
        enviar(connection, respuesta);
    }

    private void responderError(ClientConnection connection, String motivo) {
        ObjectNode respuesta = objectMapper.createObjectNode();
        respuesta.put("type", ERROR_TYPE);
        respuesta.put("reason", motivo);
        enviar(connection, respuesta);
    }

    private void enviar(ClientConnection connection, ObjectNode respuesta) {
        try {
            connection.sendText(objectMapper.writeValueAsString(respuesta),
                    webSocketProperties.getSendTimeoutMs());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException e) {
            log.warn("No se pudo enviar el catalogo a la APK clientId={} error={}",
                    connection.clientId(), e.toString());
        }
    }
}
