package com.rh.bpc.ciclicos.websocket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.config.UploadProperties;
import com.rh.bpc.ciclicos.config.WebSocketProperties;
import com.rh.bpc.ciclicos.dto.CountResult;
import com.rh.bpc.ciclicos.exceptions.UploadException;
import com.rh.bpc.ciclicos.filemanager.UploadWriter;
import com.rh.bpc.ciclicos.metrics.ProcessingMetrics;
import com.rh.bpc.ciclicos.models.ClientConnection;
import com.rh.bpc.ciclicos.upload.CountUploadOutcome;
import com.rh.bpc.ciclicos.upload.CountUploadService;
import com.rh.bpc.ciclicos.util.LogFields;
import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

/**
 * Recibe el conteo terminado que devuelve una APK, lo deja en el directorio de salida y
 * lo encamina hacia BoposSuite.
 *
 * <p>Es la mitad de subida del flujo offline: el CSV descargado baja al dispositivo por
 * {@link BroadcastService} y el conteo resuelto vuelve por aqui.</p>
 *
 * <p>Siempre responde a la APK, tanto si acepta como si rechaza. Sin esa confirmacion el
 * dispositivo no puede distinguir "entregado" de "perdido", y la unica salida sensata
 * seria reenviar a ciegas o dar el conteo por bueno sin estarlo.</p>
 *
 * <p>La subida a BoposSuite no corre en este hilo. Es el hilo del contenedor que atiende
 * a esa APK, y encadenar dos llamadas SOAP en el dejaria su sesion muda mientras duren.
 * El ACK espera el desenlace como mucho {@code count-upload.reply-timeout-ms}; lo que
 * tarde mas se responde como encolado y termina en un
 * {@link CountUploadNotifier#MESSAGE_TYPE}.</p>
 */
@Component
public class CountResultReceiver {

    private static final Logger log = LoggerFactory.getLogger(CountResultReceiver.class);

    /** Tipo del mensaje entrante que transporta el conteo. */
    public static final String MESSAGE_TYPE = "COUNT_RESULT_CSV";
    /** Tipo de la respuesta que devuelve el servicio. */
    public static final String RESPONSE_TYPE = "COUNT_RESULT_ACK";

    private final UploadWriter uploadWriter;
    private final Optional<CountUploadService> uploadService;
    private final CsvProperties csvProperties;
    private final WebSocketProperties webSocketProperties;
    private final UploadProperties uploadProperties;
    private final ProcessingMetrics metrics;
    private final ObjectMapper objectMapper;

    public CountResultReceiver(UploadWriter uploadWriter, Optional<CountUploadService> uploadService,
                               CsvProperties csvProperties, WebSocketProperties webSocketProperties,
                               UploadProperties uploadProperties, ProcessingMetrics metrics,
                               ObjectMapper objectMapper) {
        this.uploadWriter = uploadWriter;
        this.uploadService = uploadService;
        this.csvProperties = csvProperties;
        this.webSocketProperties = webSocketProperties;
        this.uploadProperties = uploadProperties;
        this.metrics = metrics;
        this.objectMapper = objectMapper;
    }

    /**
     * Avisa si el limite del transporte no deja margen para el tope de la aplicacion.
     *
     * <p>Cuando {@code websocket.max-text-message-size} no supera a
     * {@code csv.max-upload-bytes}, el contenedor cierra la sesion con el codigo 1009 antes
     * de que {@link #receive} llegue a ejecutarse: la APK ve una desconexion sin motivo en
     * lugar de un rechazo explicado. Se avisa en vez de fallar el arranque porque el
     * servicio sigue siendo util para los conteos que si caben.</p>
     */
    @PostConstruct
    void verificarMargenDelTransporte() {
        long transporte = webSocketProperties.getMaxTextMessageSize();
        long tope = csvProperties.getMaxUploadBytes();
        if (transporte <= tope) {
            log.warn("websocket.max-text-message-size ({}) no supera a csv.max-upload-bytes ({}): "
                            + "un conteo grande cerrara la sesion con codigo 1009 en lugar de recibir "
                            + "un {} con el motivo. Ademas el CSV viaja dentro de un JSON, que lo infla.",
                    transporte, tope, RESPONSE_TYPE);
        }
    }

    /**
     * Procesa el mensaje y responde al emisor. No propaga excepciones: un conteo malo de
     * una APK no puede tumbar su conexion ni afectar al resto.
     */
    public void receive(JsonNode message, ClientConnection connection) {
        String messageId = text(message, "messageId");
        MDC.put(LogFields.CLIENT_ID, connection.clientId());
        MDC.put(LogFields.MESSAGE_ID, messageId);

        try {
            CountResult result = new CountResult(connection.clientId(), text(message, "fileName"),
                    message.path("content").asText(""), messageId,
                    message.path("inventoryXml").asText(""),
                    text(message, "businessUnitReferenceId"),
                    text(message, "physicalCountDocumentId"),
                    text(message, "documentReferenceText"),
                    text(message, "longDescription"),
                    text(message, "percentageDeviation"));
            validate(result);

            // Con BoposSuite caido el conteo no se toca: ni CSV en la carpeta ni reintentos.
            // Los dos caminos los abre el operario desde la APK, que es quien sabe si va a
            // volver a intentarlo. Dejar el CSV aqui permitiria cargarlo a mano mientras el
            // conteo sigue vivo en el dispositivo, y acabaria contado dos veces.
            if (quiereSubir(result) && !puedeSubir()) {
                reply(connection, messageId, "OK", null, null,
                        CountUploadOutcome.sinSuite("BoposSuite no contesta desde el PC"), null);
                return;
            }

            // El CSV se escribe antes de intentar nada: si el conteo llego, no se pierde
            // aunque BoposSuite falle a mitad.
            Path written = uploadWriter.write(result);
            metrics.recordUploadReceived();

            CountUploadOutcome desenlace = subir(result, written, messageId);
            reply(connection, messageId, "OK", written.getFileName().toString(), null, desenlace, written);

        } catch (UploadException e) {
            metrics.recordUploadFailure();
            log.error("No se pudo guardar el conteo devuelto por la APK error={}", e.toString(), e);
            reply(connection, messageId, "ERROR", null, e.getMessage(), null, null);
        } catch (RuntimeException e) {
            // Red de seguridad: cualquier error inesperado se contiene aqui.
            metrics.recordUploadFailure();
            log.error("Error inesperado procesando el conteo devuelto error={}", e.toString(), e);
            reply(connection, messageId, "ERROR", null, e.toString(), null, null);
        } finally {
            MDC.remove(LogFields.MESSAGE_ID);
            MDC.remove(LogFields.CLIENT_ID);
        }
    }

    /** El conteo trae el documento XML: la APK esta pidiendo que se suba. */
    private boolean quiereSubir(CountResult result) {
        return result.inventoryXml() != null && !result.inventoryXml().isBlank();
    }

    /**
     * BoposSuite contesta.
     *
     * <p>Con la subida deshabilitada no se comprueba nada: ese conteo va a la carpeta por
     * configuracion, y preguntarselo a un servidor no cambiaria el desenlace.</p>
     */
    private boolean puedeSubir() {
        return uploadService.isEmpty() || uploadService.get().suiteAlcanzable();
    }

    /**
     * Encamina el conteo hacia BoposSuite y espera el desenlace lo justo para poder
     * contarselo a la APK en el mismo ACK.
     */
    private CountUploadOutcome subir(CountResult result, Path escrito, String messageId) {
        if (uploadService.isEmpty()) {
            return CountUploadOutcome.enArchivo("la subida automatica esta deshabilitada");
        }
        CountUploadService servicio = uploadService.get();
        CompletableFuture<CountUploadOutcome> subida = servicio.submit(result, escrito);
        try {
            return subida.get(uploadProperties.getReplyTimeoutMs(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            servicio.notifyOnCompletion(subida, result.clientId(), messageId, escrito);
            return CountUploadOutcome.enCola("la subida sigue en curso, el resultado llegara en un "
                    + CountUploadNotifier.MESSAGE_TYPE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            servicio.notifyOnCompletion(subida, result.clientId(), messageId, escrito);
            return CountUploadOutcome.enCola("la subida sigue en curso");
        } catch (ExecutionException e) {
            // El servicio no deberia completar con error; si lo hace, el CSV esta en disco.
            log.error("La subida termino con error inesperado error={}", e.toString(), e);
            return CountUploadOutcome.enArchivo(String.valueOf(e.getCause()));
        }
    }

    /**
     * Rechaza lo que no tiene sentido escribir. El tope de tamano se mide sobre los bytes
     * codificados, no sobre el numero de caracteres: con UTF-8 un acento ocupa dos.
     */
    private void validate(CountResult result) {
        if (result.content() == null || result.content().isBlank()) {
            throw new UploadException("el conteo recibido no trae contenido CSV");
        }
        Charset charset = Charset.forName(csvProperties.getFormat().getCharset());
        long size = result.content().getBytes(charset).length;
        long max = csvProperties.getMaxUploadBytes();
        if (size > max) {
            throw new UploadException("el conteo recibido pesa " + size + " bytes y el maximo admitido "
                    + "(csv.max-upload-bytes) es " + max);
        }
    }

    private void reply(ClientConnection connection, String messageId, String status, String file,
                       String reason, CountUploadOutcome desenlace, Path escrito) {
        ObjectNode response = objectMapper.createObjectNode();
        response.put("type", RESPONSE_TYPE);
        response.put("status", status);
        if (desenlace != null) {
            CountUploadReplies.write(response, desenlace, escrito);
        }
        if (messageId != null) {
            response.put("messageId", messageId);
        }
        if (file != null) {
            response.put("file", file);
        }
        if (reason != null) {
            response.put("reason", reason);
        }
        try {
            connection.sendText(objectMapper.writeValueAsString(response), webSocketProperties.getSendTimeoutMs());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException e) {
            // El archivo ya esta en disco; que la APK no reciba la confirmacion no lo invalida.
            log.warn("No se pudo confirmar el conteo a la APK clientId={} error={}",
                    connection.clientId(), e.toString());
        }
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }
}
