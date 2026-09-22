package com.rh.bpc.ciclicos.parser;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.config.WebSocketProperties;
import com.rh.bpc.ciclicos.dto.DataMessage;
import com.rh.bpc.ciclicos.dto.OutboundMessage;
import com.rh.bpc.ciclicos.models.ParsedFile;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class JsonConverterTest {

    private static final Instant FIXED = Instant.parse("2026-08-04T15:30:00Z");

    private ObjectMapper objectMapper;
    private CsvProperties csvProperties;
    private WebSocketProperties webSocketProperties;
    private JsonConverter converter;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        csvProperties = new CsvProperties();
        webSocketProperties = new WebSocketProperties();
        converter = new JsonConverter(objectMapper, csvProperties, webSocketProperties,
                Clock.fixed(FIXED, ZoneOffset.UTC));
    }

    private ParsedFile sample() {
        Map<String, String> row = new LinkedHashMap<>();
        row.put("codigo", "1001");
        row.put("cantidad", "25");
        return new ParsedFile(Path.of("/data/input/inventario.csv"), "CSV",
                List.of("codigo", "cantidad"), List.of(row));
    }

    @Test
    @DisplayName("el sobre lleva identificador, tipo, origen y conteo de registros")
    void buildsEnvelope() {
        DataMessage message = converter.toMessage(sample());

        assertThat(message.messageId()).isNotBlank();
        assertThat(message.type()).isEqualTo("CICLICOS_CSV");
        assertThat(message.schemaVersion()).isEqualTo(DataMessage.SCHEMA_VERSION);
        assertThat(message.sourceFile()).isEqualTo("inventario.csv");
        assertThat(message.generatedAt()).isEqualTo(FIXED);
        assertThat(message.recordCount()).isEqualTo(1);
        assertThat(message.columns()).containsExactly("codigo", "cantidad");
    }

    @Test
    @DisplayName("el separador del archivo viaja a la APK: es con el que tiene que devolverlo")
    void publishesDelimiter() {
        ParsedFile conPuntoYComa = new ParsedFile(
                Path.of("/data/input/inventario.csv"), "CSV",
                List.of("codigo"), List.of(Map.of("codigo", "1001")), null, ';');

        assertThat(converter.toMessage(conPuntoYComa).delimiter()).isEqualTo(";");
    }

    @Test
    @DisplayName("sin separador conocido no se publica ninguno, en vez de inventar la coma")
    void omitsUnknownDelimiter() {
        assertThat(converter.toMessage(sample()).delimiter()).isNull();
    }

    @Test
    @DisplayName("sin huella de contenido cada mensaje recibe un identificador aleatorio")
    void messageIdIsRandomWithoutContentHash() {
        assertThat(converter.toMessage(sample()).messageId())
                .isNotEqualTo(converter.toMessage(sample()).messageId());
    }

    @Test
    @DisplayName("con huella de contenido el identificador es estable: la APK puede descartar duplicados")
    void messageIdIsDerivedFromContentHash() {
        ParsedFile first = withHash("abc123");
        ParsedFile second = withHash("abc123");

        assertThat(converter.toMessage(first).messageId())
                .isEqualTo(converter.toMessage(second).messageId());
    }

    @Test
    @DisplayName("huellas distintas producen identificadores distintos")
    void messageIdChangesWithContent() {
        assertThat(converter.toMessage(withHash("abc123")).messageId())
                .isNotEqualTo(converter.toMessage(withHash("def456")).messageId());
    }

    private ParsedFile withHash(String hash) {
        ParsedFile base = sample();
        return new ParsedFile(base.source(), base.format(), base.columns(), base.rows(), hash);
    }

    @Test
    @DisplayName("el tipo de mensaje es configurable")
    void messageTypeIsConfigurable() {
        csvProperties.getFormat().setMessageType("INVENTARIO_CICLICO");

        assertThat(converter.toMessage(sample()).type()).isEqualTo("INVENTARIO_CICLICO");
    }

    @Test
    @DisplayName("ackRequired refleja websocket.ack.enabled")
    void ackFlagFollowsConfiguration() {
        assertThat(converter.toMessage(sample()).ackRequired()).isFalse();

        webSocketProperties.getAck().setEnabled(true);

        assertThat(converter.toMessage(sample()).ackRequired()).isTrue();
    }

    @Test
    @DisplayName("serializa a JSON con fechas ISO-8601 y registros completos")
    void serializesToJson() throws Exception {
        DataMessage message = converter.toMessage(sample());

        OutboundMessage outbound = converter.serialize(message);

        assertThat(outbound.messageId()).isEqualTo(message.messageId());
        JsonNode json = objectMapper.readTree(outbound.payload());
        assertThat(json.get("generatedAt").asText()).startsWith("2026-08-04T15:30:00");
        assertThat(json.get("recordCount").asInt()).isEqualTo(1);
        assertThat(json.get("records")).hasSize(1);
        assertThat(json.get("records").get(0).get("codigo").asText()).isEqualTo("1001");
        assertThat(json.get("columns")).hasSize(2);
    }
}
