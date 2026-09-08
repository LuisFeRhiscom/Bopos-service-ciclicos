package com.rh.bpc.ciclicos.websocket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.rh.bpc.ciclicos.catalog.CatalogItem;
import com.rh.bpc.ciclicos.catalog.CatalogReason;
import com.rh.bpc.ciclicos.catalog.CatalogScope;
import com.rh.bpc.ciclicos.catalog.CatalogService;
import com.rh.bpc.ciclicos.catalog.CatalogUnavailableException;
import com.rh.bpc.ciclicos.config.WebSocketProperties;
import com.rh.bpc.ciclicos.models.ClientConnection;
import com.rh.bpc.ciclicos.util.LogFields;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

/**
 * Atiende la solicitud de catalogo que envia la APK.
 *
 * <p>La APK indica que catalogo quiere con {@code scope} y no le hace falta saber de donde
 * saldra: {@link CatalogService} decide entre el CSV de la carpeta y BoposSuite.</p>
 *
 * <p>El catalogo completo puede tardar cerca de una hora, muy por encima de cualquier
 * espera razonable en el dispositivo. Para ese caso la APK pide {@code async} y recibe
 * primero un {@code CICLICOS_CATALOG_PENDING} que confirma que el trabajo arranco; el
 * catalogo llega despues por el mismo socket. Sin eso la peticion vencia por timeout con
 * el trabajo todavia en curso, y el operario no tenia forma de distinguirlo de un fallo.</p>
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
    /** Tipo de la confirmacion de que un trabajo largo arranco. */
    public static final String PENDING_TYPE = "CICLICOS_CATALOG_PENDING";
    /** Tipo de la respuesta cuando no se pudo entregar. */
    public static final String ERROR_TYPE = "CICLICOS_CATALOG_ERROR";

    /** Columnas con las que viaja el catalogo, iguales para ambos origenes. */
    private static final List<String> COLUMNAS =
            List.of("Código Artículo", "EAN", "Nombre", "Unidad de Medida");

    private final CatalogService catalogService;
    private final WebSocketProperties webSocketProperties;
    private final ObjectMapper objectMapper;

    /**
     * Un solo hilo para los trabajos largos.
     *
     * <p>Con un pool, dos APK pidiendo a la vez lanzarian dos recorridos de una hora contra
     * el mismo servidor. En serie, la segunda espera y acaba leyendo el CSV que dejo la
     * primera.</p>
     */
    private final ExecutorService trabajos = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "catalogo-largo");
        t.setDaemon(true);
        return t;
    });

    public CatalogRequestReceiver(CatalogService catalogService, WebSocketProperties webSocketProperties,
                                  ObjectMapper objectMapper) {
        this.catalogService = catalogService;
        this.webSocketProperties = webSocketProperties;
        this.objectMapper = objectMapper;
    }

    @PreDestroy
    void detener() {
        trabajos.shutdownNow();
    }

    /** Procesa la solicitud y responde. No propaga excepciones. */
    public void receive(JsonNode message, ClientConnection connection) {
        CatalogScope scope = CatalogScope.desde(message.path("scope").asText(""));
        List<String> solicitados = leerItems(message);

        if (message.path("async").asBoolean(false)) {
            log.info("Solicitud de catalogo en segundo plano clientId={} ambito={}",
                    connection.clientId(), scope);
            responderPendiente(connection, scope);
            trabajos.execute(() -> resolver(scope, solicitados, connection));
            return;
        }
        resolver(scope, solicitados, connection);
    }

    private void resolver(CatalogScope scope, List<String> solicitados, ClientConnection connection) {
        MDC.put(LogFields.CLIENT_ID, connection.clientId());
        try {
            log.info("Resolviendo catalogo clientId={} ambito={} articulosSolicitados={}",
                    connection.clientId(), scope, solicitados.size());

            CatalogService.Resultado resultado = catalogService.resolve(scope, solicitados);
            responder(connection, scope, resultado);

        } catch (CatalogUnavailableException e) {
            log.warn("No se pudo entregar el catalogo clientId={} ambito={} motivo={} detalle={}",
                    connection.clientId(), scope, e.reason(), e.getMessage());
            responderError(connection, scope, e.reason(), e.getMessage());
        } catch (RuntimeException e) {
            log.error("Error inesperado resolviendo el catalogo error={}", e.toString(), e);
            responderError(connection, scope, CatalogReason.SERVICIO_RECHAZO, e.toString());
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

    private void responder(ClientConnection connection, CatalogScope scope,
                           CatalogService.Resultado resultado) {
        ObjectNode respuesta = objectMapper.createObjectNode();
        respuesta.put("type", RESPONSE_TYPE);
        respuesta.put("messageId", UUID.randomUUID().toString());
        respuesta.put("scope", scope.name());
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

    private void responderPendiente(ClientConnection connection, CatalogScope scope) {
        ObjectNode respuesta = objectMapper.createObjectNode();
        respuesta.put("type", PENDING_TYPE);
        respuesta.put("scope", scope.name());
        enviar(connection, respuesta);
    }

    private void responderError(ClientConnection connection, CatalogScope scope,
                                CatalogReason reason, String detalle) {
        ObjectNode respuesta = objectMapper.createObjectNode();
        respuesta.put("type", ERROR_TYPE);
        respuesta.put("scope", scope.name());
        respuesta.put("reason", reason.name());
        respuesta.put("detail", detalle);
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
