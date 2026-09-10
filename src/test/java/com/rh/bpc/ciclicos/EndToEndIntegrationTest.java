package com.rh.bpc.ciclicos;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * Prueba de extremo a extremo con el servicio real levantado: se conecta una APK
 * simulada, se deja caer un CSV en el directorio vigilado y se comprueba que llega el
 * JSON y que el archivo termina en el historico.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class EndToEndIntegrationTest {

    @TempDir
    static Path root;

    static Path input;
    static Path processed;
    static Path upload;

    @LocalServerPort
    int port;

    @Autowired
    ObjectMapper objectMapper;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        input = Files.createDirectories(root.resolve("input"));
        processed = Files.createDirectories(root.resolve("processed"));
        Path failed = Files.createDirectories(root.resolve("failed"));
        upload = Files.createDirectories(root.resolve("upload"));
        registry.add("csv.watch-path", input::toString);
        registry.add("csv.upload-path", upload::toString);
        registry.add("csv.processed-path", processed::toString);
        registry.add("csv.failed-path", failed::toString);
        registry.add("csv.polling-ms", () -> "500");
        registry.add("csv.stability.checks", () -> "1");
        registry.add("csv.stability.interval-ms", () -> "100");
        registry.add("websocket.pending.path", root.resolve("pending")::toString);
        registry.add("websocket.pending.sweep-interval-ms", () -> "1000");
        registry.add("count-upload.spool-path", root.resolve("upload-spool")::toString);
    }

    /** Cliente de prueba que hace las veces de APK. */
    private static final class RecordingClient extends TextWebSocketHandler {
        private final BlockingQueue<String> received = new LinkedBlockingQueue<>();

        @Override
        public void handleTextMessage(WebSocketSession session, TextMessage message) {
            received.add(message.getPayload());
        }
    }

    @Test
    @DisplayName("un CSV colocado en el directorio llega como JSON a la APK conectada y se archiva")
    void csvReachesConnectedClient() throws Exception {
        RecordingClient client = new RecordingClient();
        WebSocketSession session = new StandardWebSocketClient()
                .execute(client, "ws://localhost:" + port + "/socket?clientId=apk-test")
                .get(10, TimeUnit.SECONDS);
        assertThat(session.isOpen()).isTrue();

        try {
            // El delimitador es la coma (csv.format.delimiter en application.yml), que es
            // el formato que exporta BoposSuite.
            Files.writeString(input.resolve("ciclico.csv"), "codigo,descripcion,cantidad\n"
                    + "1001,Arroz 1kg,25\n"
                    + "1002,Aceite 900ml,10\n");

            JsonNode json = await(client, tipo("CICLICOS_CSV")
                    .and(m -> "ciclico.csv".equals(m.path("sourceFile").asText())));

            assertThat(json).as("la APK debe recibir el JSON").isNotNull();
            assertThat(json.get("recordCount").asInt()).isEqualTo(2);
            assertThat(json.get("messageId").asText()).isNotBlank();
            assertThat(json.get("records").get(0).get("descripcion").asText()).isEqualTo("Arroz 1kg");

            waitUntilArchived("ciclico.csv");
            assertThat(Files.exists(processed.resolve("ciclico.csv"))).isTrue();
            assertThat(Files.exists(input.resolve("ciclico.csv"))).isFalse();
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @DisplayName("el conteo que devuelve la APK queda como CSV en el directorio de subida")
    void countResultFromClientLandsInUploadDirectory() throws Exception {
        RecordingClient client = new RecordingClient();
        WebSocketSession session = new StandardWebSocketClient()
                .execute(client, "ws://localhost:" + port + "/socket?clientId=apk-conteo")
                .get(10, TimeUnit.SECONDS);
        assertThat(session.isOpen()).isTrue();

        try {
            String csv = "codigo;cantidad_contada\n1001;118\n1002;80\n";
            session.sendMessage(new TextMessage(objectMapper.createObjectNode()
                    .put("type", "COUNT_RESULT_CSV")
                    .put("messageId", "conteo-e2e")
                    .put("fileName", "conteo-10090.csv")
                    .put("content", csv)
                    .toString()));

            JsonNode ack = await(client, tipo("COUNT_RESULT_ACK"));

            assertThat(ack).as("la APK debe recibir la confirmacion").isNotNull();
            assertThat(ack.get("status").asText()).isEqualTo("OK");
            assertThat(ack.get("messageId").asText()).isEqualTo("conteo-e2e");

            Path escrito = upload.resolve(ack.get("file").asText());
            assertThat(Files.exists(escrito)).as("el CSV debe existir en el directorio de subida").isTrue();
            assertThat(Files.readString(escrito)).isEqualTo(csv);
            assertThat(escrito.getFileName().toString()).startsWith("conteo-10090_").endsWith(".csv");
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    /**
     * Espera un mensaje que cumpla el criterio, descartando los demas.
     *
     * <p>Con la retencion activa una APK recibe al conectarse todo lo difundido antes, asi
     * que el primer mensaje de la cola no tiene por que ser el que busca la prueba.</p>
     */
    private JsonNode await(RecordingClient client, Predicate<JsonNode> criterio) throws Exception {
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            String payload = client.received.poll(1, TimeUnit.SECONDS);
            if (payload == null) {
                continue;
            }
            JsonNode json = objectMapper.readTree(payload);
            if (criterio.test(json)) {
                return json;
            }
        }
        return null;
    }

    private static Predicate<JsonNode> tipo(String type) {
        return json -> type.equals(json.path("type").asText());
    }

    @Test
    @DisplayName("un CSV difundido sin APK conectadas llega a la APK que se conecta despues")
    void csvBroadcastWithoutClientsReachesLateClient() throws Exception {
        // Sin retencion este conteo se perderia: el broadcast escribe en los sockets
        // abiertos en ese instante y el archivo ya quedo archivado.
        Files.writeString(input.resolve("tardio.csv"), "codigo,descripcion,cantidad\n"
                + "2001,Azucar 1kg,40\n");
        waitUntilArchived("tardio.csv");

        RecordingClient client = new RecordingClient();
        WebSocketSession session = new StandardWebSocketClient()
                .execute(client, "ws://localhost:" + port + "/socket?clientId=apk-tardia")
                .get(10, TimeUnit.SECONDS);

        try {
            JsonNode json = await(client, tipo("CICLICOS_CSV")
                    .and(m -> "tardio.csv".equals(m.path("sourceFile").asText())));

            assertThat(json).as("la APK debe recibir el conteo retenido").isNotNull();
            assertThat(json.get("recordCount").asInt()).isEqualTo(1);
            assertThat(json.get("records").get(0).get("descripcion").asText()).isEqualTo("Azucar 1kg");
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    private void waitUntilArchived(String fileName) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline && !Files.exists(processed.resolve(fileName))) {
            Thread.sleep(200);
        }
    }
}
