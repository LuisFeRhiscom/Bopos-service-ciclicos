package com.rh.bpc.ciclicos.websocket;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.config.WebSocketProperties;
import com.rh.bpc.ciclicos.dto.CountResult;
import com.rh.bpc.ciclicos.config.UploadProperties;
import com.rh.bpc.ciclicos.upload.CountUploadService;
import com.rh.bpc.ciclicos.exceptions.UploadException;
import com.rh.bpc.ciclicos.filemanager.UploadWriter;
import com.rh.bpc.ciclicos.metrics.ProcessingMetrics;
import com.rh.bpc.ciclicos.models.ClientConnection;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

class CountResultReceiverTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<String> enviados = new ArrayList<>();
    private final AtomicReference<CountResult> escrito = new AtomicReference<>();

    private CsvProperties csvProperties;
    private ProcessingMetrics metrics;
    private SimpleMeterRegistry registry;
    private ClientConnection connection;
    private CountResultReceiver receiver;
    private UploadWriter writer;

    @BeforeEach
    void setUp() throws IOException {
        csvProperties = new CsvProperties();
        registry = new SimpleMeterRegistry();
        metrics = new ProcessingMetrics(registry);

        WebSocketSession session = Mockito.mock(WebSocketSession.class);
        Mockito.when(session.getId()).thenReturn("sesion-1");
        Mockito.when(session.isOpen()).thenReturn(true);
        Mockito.doAnswer(invocation -> {
            WebSocketMessage<?> message = invocation.getArgument(0);
            enviados.add(((TextMessage) message).getPayload());
            return null;
        }).when(session).sendMessage(Mockito.any());

        connection = new ClientConnection("APK-01", session, Instant.now(), Map.of());
        writer = result -> {
            escrito.set(result);
            return Path.of("/salida/conteo_20260805-173000-000.csv");
        };
        receiver = receptor(writer);
    }

    /** Sin subida automatica: los casos de este test son sobre la escritura del archivo. */
    private CountResultReceiver receptor(UploadWriter writer) {
        return new CountResultReceiver(writer, Optional.<CountUploadService>empty(), csvProperties,
                new WebSocketProperties(), new UploadProperties(), metrics, objectMapper);
    }

    private JsonNode mensaje(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode respuesta() {
        assertThat(enviados).hasSize(1);
        return mensaje(enviados.get(0));
    }

    @Test
    void escribeElConteoYConfirmaALaApk() {
        receiver.receive(mensaje("""
                {"type":"COUNT_RESULT_CSV","messageId":"msg-1","fileName":"conteo-10090.csv",
                 "content":"codigo;cantidad_contada\\n1001;118\\n"}"""), connection);

        assertThat(escrito.get().clientId()).isEqualTo("APK-01");
        assertThat(escrito.get().fileName()).isEqualTo("conteo-10090.csv");
        assertThat(escrito.get().content()).isEqualTo("codigo;cantidad_contada\n1001;118\n");

        JsonNode ack = respuesta();
        assertThat(ack.path("type").asText()).isEqualTo("COUNT_RESULT_ACK");
        assertThat(ack.path("status").asText()).isEqualTo("OK");
        assertThat(ack.path("messageId").asText()).isEqualTo("msg-1");
        assertThat(ack.path("file").asText()).isEqualTo("conteo_20260805-173000-000.csv");
        assertThat(registry.counter("ciclicos.uploads.received").count()).isEqualTo(1);
    }

    @Test
    void rechazaUnConteoSinContenido() {
        receiver.receive(mensaje("""
                {"type":"COUNT_RESULT_CSV","messageId":"msg-2","fileName":"conteo.csv","content":"  "}"""),
                connection);

        assertThat(escrito.get()).isNull();
        JsonNode ack = respuesta();
        assertThat(ack.path("status").asText()).isEqualTo("ERROR");
        assertThat(ack.path("reason").asText()).contains("no trae contenido");
        assertThat(registry.counter("ciclicos.uploads.failed").count()).isEqualTo(1);
    }

    @Test
    void rechazaUnConteoQueSuperaElTope() {
        csvProperties.setMaxUploadBytes(10);

        receiver.receive(mensaje("""
                {"type":"COUNT_RESULT_CSV","messageId":"msg-3","fileName":"conteo.csv",
                 "content":"esto pesa bastante mas de diez bytes"}"""), connection);

        assertThat(escrito.get()).isNull();
        assertThat(respuesta().path("reason").asText()).contains("csv.max-upload-bytes");
        assertThat(registry.counter("ciclicos.uploads.failed").count()).isEqualTo(1);
    }

    @Test
    void mideElTopeEnBytesNoEnCaracteres() {
        // "áááá" son 4 caracteres pero 8 bytes en UTF-8.
        csvProperties.setMaxUploadBytes(5);

        receiver.receive(mensaje("""
                {"type":"COUNT_RESULT_CSV","messageId":"msg-4","fileName":"c.csv","content":"áááá"}"""),
                connection);

        assertThat(escrito.get()).isNull();
        assertThat(respuesta().path("status").asText()).isEqualTo("ERROR");
    }

    @Test
    void informaALaApkCuandoLaEscrituraFalla() {
        receiver = receptor(result -> {
            throw new UploadException("disco lleno");
        });

        receiver.receive(mensaje("""
                {"type":"COUNT_RESULT_CSV","messageId":"msg-5","fileName":"c.csv","content":"a;b\\n"}"""),
                connection);

        JsonNode ack = respuesta();
        assertThat(ack.path("status").asText()).isEqualTo("ERROR");
        assertThat(ack.path("reason").asText()).isEqualTo("disco lleno");
        assertThat(registry.counter("ciclicos.uploads.failed").count()).isEqualTo(1);
    }

    @Test
    void unConteoSinNombreLlegaAlEscritorParaQueElDecida() {
        receiver.receive(mensaje("""
                {"type":"COUNT_RESULT_CSV","messageId":"msg-6","content":"a;b\\n"}"""), connection);

        assertThat(escrito.get().fileName()).isNull();
        assertThat(respuesta().path("status").asText()).isEqualTo("OK");
    }
}
