package com.rh.bpc.ciclicos.websocket;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.config.WebSocketProperties;
import com.rh.bpc.ciclicos.metrics.ProcessingMetrics;
import com.rh.bpc.ciclicos.models.ClientConnection;
import com.rh.bpc.ciclicos.upload.CountUploadOutcome;
import com.rh.bpc.ciclicos.upload.CountUploadService;
import com.rh.bpc.ciclicos.upload.UploadFixtures;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

/** Que hace el servicio con un conteo que puede subir a BoposSuite, y que le cuenta a la APK. */
class CountResultUploadTest {

    @TempDir
    Path tmp;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<String> enviados = new ArrayList<>();

    private ClientConnection connection;
    private CsvProperties csvProperties;
    private ProcessingMetrics metrics;
    private SimpleMeterRegistry registry;
    private Path escrito;

    @BeforeEach
    void setUp() throws Exception {
        WebSocketSession session = Mockito.mock(WebSocketSession.class);
        Mockito.when(session.getId()).thenReturn("s1");
        Mockito.when(session.isOpen()).thenReturn(true);
        Mockito.doAnswer(i -> {
            WebSocketMessage<?> m = i.getArgument(0);
            enviados.add(((TextMessage) m).getPayload());
            return null;
        }).when(session).sendMessage(Mockito.any());
        connection = new ClientConnection("APK-01", session, Instant.now(), Map.of());

        csvProperties = new CsvProperties();
        csvProperties.setUploadPath(tmp.resolve("subida"));
        csvProperties.setProcessedPath(tmp.resolve("procesados"));
        registry = new SimpleMeterRegistry();
        metrics = new ProcessingMetrics(registry);

        Files.createDirectories(tmp.resolve("subida"));
        escrito = tmp.resolve("subida/conteo.csv");
    }

    private CountResultReceiver receptor(CountUploadOutcome desenlace) {
        return receptor(desenlace, true);
    }

    private CountResultReceiver receptor(CountUploadOutcome desenlace, boolean suiteEnLinea) {
        CountUploadService servicio = UploadFixtures.servicio(
                UploadFixtures.cliente(() -> desenlace, suiteEnLinea),
                UploadFixtures.propiedades(tmp.resolve("spool")),
                csvProperties, metrics, List.of(), java.time.Clock.systemUTC());

        return new CountResultReceiver(result -> {
            try {
                Files.writeString(escrito, result.content());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return escrito;
        }, Optional.of(servicio), csvProperties, new WebSocketProperties(),
                UploadFixtures.propiedades(tmp.resolve("spool")), metrics, objectMapper);
    }

    /** Como el de arriba, pero con BoposSuite sin contestar. */
    private CountResultReceiver receptorSinSuite() {
        return receptor(CountUploadOutcome.enArchivo("no deberia llegar aqui"), false);
    }

    private JsonNode mensaje(boolean conXml) throws Exception {
        String xml = conXml ? "<Inventory/>" : "";
        return objectMapper.readTree("""
                {"type":"COUNT_RESULT_CSV","messageId":"m1","fileName":"conteo.csv",
                 "content":"a;b\\n","inventoryXml":"%s",
                 "businessUnitReferenceId":"115","physicalCountDocumentId":"10072"}"""
                .formatted(xml));
    }

    private JsonNode ack() throws Exception {
        return objectMapper.readTree(enviados.get(enviados.size() - 1));
    }

    @Test
    void subidoYCerradoSeApartaElArchivo() throws Exception {
        receptor(new CountUploadOutcome(CountUploadOutcome.Destino.BOPOSSUITE, true, List.of(),
                2, 1, 0, List.of(), "ok")).receive(mensaje(true), connection);

        JsonNode ack = ack();
        assertThat(ack.path("status").asText()).isEqualTo("OK");
        assertThat(ack.path("destino").asText()).isEqualTo("BOPOSSUITE");
        assertThat(ack.path("cerrado").asBoolean()).isTrue();
        assertThat(ack.path("actualizados").asInt()).isEqualTo(2);
        assertThat(ack.has("path")).isFalse();
        // Solo se aparta lo que ya no requiere a nadie.
        assertThat(Files.exists(tmp.resolve("procesados/conteo.csv"))).isTrue();
        assertThat(Files.exists(escrito)).isFalse();
        assertThat(registry.counter("ciclicos.uploads.sent").count()).isEqualTo(1);
    }

    @Test
    void conReconteoElArchivoSeQuedaYViajanLosDesviados() throws Exception {
        receptor(new CountUploadOutcome(CountUploadOutcome.Destino.BOPOSSUITE, false,
                List.of("97246", "100004"), 2, 0, 0, List.of(), "revisar")).receive(mensaje(true), connection);

        JsonNode ack = ack();
        assertThat(ack.path("cerrado").asBoolean()).isFalse();
        assertThat(ack.path("desviados")).hasSize(2);
        assertThat(ack.path("desviados").get(0).asText()).isEqualTo("97246");
        // El documento sigue abierto: el archivo se queda a la vista.
        assertThat(Files.exists(escrito)).isTrue();
        assertThat(Files.exists(tmp.resolve("procesados/conteo.csv"))).isFalse();
    }

    @Test
    void sinBoposSuiteNoSeEscribeNadaYSeDevuelveLaDecisionALaApk() throws Exception {
        receptorSinSuite().receive(mensaje(true), connection);

        JsonNode ack = ack();
        assertThat(ack.path("status").asText()).isEqualTo("OK");
        assertThat(ack.path("destino").asText()).isEqualTo("SIN_SUITE");
        // Ni CSV ni reintentos: decide el operario, y un archivo en la carpeta lo podria
        // cargar alguien a mano mientras el conteo sigue vivo en el dispositivo.
        assertThat(ack.has("path")).isFalse();
        assertThat(ack.has("reintentando")).isFalse();
        assertThat(Files.exists(escrito)).isFalse();
    }

    @Test
    void sinBoposSuiteUnConteoSoloParaArchivoSeEscribeIgual() throws Exception {
        receptorSinSuite().receive(mensaje(false), connection);

        JsonNode ack = ack();
        assertThat(ack.path("destino").asText()).isEqualTo("ARCHIVO");
        assertThat(ack.path("path").asText()).endsWith("conteo.csv");
        assertThat(Files.exists(escrito)).isTrue();
    }

    @Test
    void unRechazoDefinitivoDejaElConteoEnLaCarpeta() throws Exception {
        receptor(CountUploadOutcome.enArchivo("documento cerrado"))
                .receive(mensaje(true), connection);

        JsonNode ack = ack();
        assertThat(ack.path("destino").asText()).isEqualTo("ARCHIVO");
        assertThat(ack.path("path").asText()).endsWith("conteo.csv");
        assertThat(ack.path("detalle").asText()).isEqualTo("documento cerrado");
        assertThat(ack.has("reintentando")).isFalse();
        assertThat(Files.exists(escrito)).isTrue();
    }

    @Test
    void unFalloTemporalDejaElConteoEnColaDeReintento() throws Exception {
        // BoposSuite caido no es un rechazo: el conteo se queda esperando otro intento.
        receptor(CountUploadOutcome.reintentable("BoposSuite no respondio"))
                .receive(mensaje(true), connection);

        JsonNode ack = ack();
        assertThat(ack.path("destino").asText()).isEqualTo("EN_COLA");
        assertThat(ack.path("reintentando").asBoolean()).isTrue();
        assertThat(ack.path("detalle").asText()).isEqualTo("BoposSuite no respondio");
        assertThat(Files.exists(escrito)).isTrue();
    }

    @Test
    void sinXmlNoSeIntentaLaSubida() throws Exception {
        // Una APK que pide el camino manual, o una version anterior al campo.
        receptor(new CountUploadOutcome(CountUploadOutcome.Destino.BOPOSSUITE, true, List.of(),
                9, 9, 9, List.of(), "no deberia usarse")).receive(mensaje(false), connection);

        JsonNode ack = ack();
        assertThat(ack.path("destino").asText()).isEqualTo("ARCHIVO");
        assertThat(ack.path("actualizados").asInt()).isZero();
        assertThat(Files.exists(escrito)).isTrue();
    }

    @Test
    void elDocumentoCreadoViajaEnElAck() throws Exception {
        receptor(new CountUploadOutcome(CountUploadOutcome.Destino.BOPOSSUITE, true, List.of(),
                1, 1, 0, List.of(), "ok").conDocumento("10190")).receive(mensaje(true), connection);

        assertThat(ack().path("documentoId").asText()).isEqualTo("10190");
    }

    @Test
    void sinDocumentoCreadoElAckNoTraeElCampo() throws Exception {
        receptor(new CountUploadOutcome(CountUploadOutcome.Destino.BOPOSSUITE, true, List.of(),
                1, 1, 0, List.of(), "ok")).receive(mensaje(true), connection);

        assertThat(ack().has("documentoId")).isFalse();
    }
}
