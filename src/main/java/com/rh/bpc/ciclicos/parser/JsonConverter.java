package com.rh.bpc.ciclicos.parser;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.config.WebSocketProperties;
import com.rh.bpc.ciclicos.dto.DataMessage;
import com.rh.bpc.ciclicos.dto.OutboundMessage;
import com.rh.bpc.ciclicos.exceptions.FileProcessingException;
import com.rh.bpc.ciclicos.models.ParsedFile;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Unica responsabilidad: transformar el archivo parseado a JSON.
 *
 * <p>No lee del disco ni envia nada por la red.</p>
 */
@Component
public class JsonConverter implements PayloadConverter {

    private final ObjectMapper objectMapper;
    private final CsvProperties csvProperties;
    private final WebSocketProperties webSocketProperties;
    private final Clock clock;

    public JsonConverter(ObjectMapper objectMapper, CsvProperties csvProperties,
                         WebSocketProperties webSocketProperties, Clock clock) {
        this.objectMapper = objectMapper;
        this.csvProperties = csvProperties;
        this.webSocketProperties = webSocketProperties;
        this.clock = clock;
    }

    /**
     * Identificador del mensaje.
     *
     * <p>Se deriva del nombre y del contenido del archivo cuando el parser aporta una
     * huella, de forma que un reproceso del mismo archivo genera el mismo
     * {@code messageId} y la APK puede reconocerlo como duplicado en lugar de contar dos
     * veces el mismo inventario. Sin huella no hay nada estable de donde derivarlo y se
     * cae a un identificador aleatorio.</p>
     */
    private String messageIdFor(ParsedFile parsedFile) {
        if (parsedFile.contentHash() == null) {
            return UUID.randomUUID().toString();
        }
        String seed = parsedFile.fileName() + ":" + parsedFile.contentHash();
        return UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8)).toString();
    }

    @Override
    public DataMessage toMessage(ParsedFile parsedFile) {
        return new DataMessage(
                messageIdFor(parsedFile),
                csvProperties.getFormat().getMessageType(),
                DataMessage.SCHEMA_VERSION,
                parsedFile.fileName(),
                clock.instant(),
                parsedFile.rowCount(),
                parsedFile.columns(),
                parsedFile.rows(),
                webSocketProperties.getAck().isEnabled(),
                parsedFile.delimiterAsText());
    }

    @Override
    public OutboundMessage serialize(DataMessage message) {
        try {
            return new OutboundMessage(
                    message.messageId(),
                    message.type(),
                    objectMapper.writeValueAsString(message),
                    message.ackRequired());
        } catch (JsonProcessingException e) {
            throw new FileProcessingException(
                    "no se pudo serializar el mensaje " + message.messageId() + ": " + e.getMessage(), e);
        }
    }
}
