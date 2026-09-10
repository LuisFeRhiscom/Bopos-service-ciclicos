package com.rh.bpc.ciclicos.websocket;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.rh.bpc.ciclicos.config.WebSocketProperties;
import com.rh.bpc.ciclicos.models.ClientConnection;
import com.rh.bpc.ciclicos.upload.CountUploadOutcome;
import com.rh.bpc.ciclicos.upload.UploadOutcomeListener;
import java.io.IOException;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Avisa a la APK del desenlace de una subida que termino despues del ACK.
 *
 * <p>El ACK solo puede esperar {@code count-upload.reply-timeout-ms}. Lo que tarde mas
 * (BoposSuite lento, o un reintento horas despues) llega por aqui, con los mismos campos.
 * Una APK que no conozca este tipo de mensaje lo ignora y no pierde nada: el ACK ya le
 * dijo que el conteo estaba a salvo.</p>
 *
 * <p>Si la APK ya no esta conectada no se guarda nada para despues: el aviso es
 * informativo y el conteo ya esta en BoposSuite o en la carpeta del operador.</p>
 */
@Component
public class CountUploadNotifier implements UploadOutcomeListener {

    private static final Logger log = LoggerFactory.getLogger(CountUploadNotifier.class);

    /** Tipo del aviso tardio con el desenlace de la subida. */
    public static final String MESSAGE_TYPE = "COUNT_UPLOAD_RESULT";

    private final ClientSessionManager sessionManager;
    private final WebSocketProperties properties;
    private final ObjectMapper objectMapper;

    public CountUploadNotifier(ClientSessionManager sessionManager, WebSocketProperties properties,
                               ObjectMapper objectMapper) {
        this.sessionManager = sessionManager;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    public void onOutcome(String clientId, String messageId, CountUploadOutcome outcome, Path csv) {
        ObjectNode aviso = objectMapper.createObjectNode();
        aviso.put("type", MESSAGE_TYPE);
        aviso.put("status", outcome.subido() ? "OK" : "ERROR");
        if (messageId != null) {
            aviso.put("messageId", messageId);
        }
        CountUploadReplies.write(aviso, outcome, csv);

        String payload;
        try {
            payload = objectMapper.writeValueAsString(aviso);
        } catch (JsonProcessingException | RuntimeException e) {
            log.warn("No se pudo serializar el aviso de subida clientId={} error={}", clientId, e.toString());
            return;
        }

        int avisados = 0;
        for (ClientConnection connection : sessionManager.activeConnections()) {
            if (!connection.clientId().equals(clientId)) {
                continue;
            }
            try {
                connection.sendText(payload, properties.getSendTimeoutMs());
                avisados++;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (IOException | RuntimeException e) {
                log.debug("No se pudo avisar del desenlace clientId={} error={}", clientId, e.toString());
            }
        }
        if (avisados == 0) {
            log.info("Desenlace de subida sin avisar, la APK no esta conectada clientId={} destino={}",
                    clientId, outcome.destino());
        }
    }
}
