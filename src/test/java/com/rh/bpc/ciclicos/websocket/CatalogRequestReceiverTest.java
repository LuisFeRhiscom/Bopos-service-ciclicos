package com.rh.bpc.ciclicos.websocket;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.bpc.ciclicos.catalog.CatalogItem;
import com.rh.bpc.ciclicos.catalog.CatalogReason;
import com.rh.bpc.ciclicos.catalog.CatalogScope;
import com.rh.bpc.ciclicos.catalog.CatalogService;
import com.rh.bpc.ciclicos.catalog.CatalogUnavailableException;
import com.rh.bpc.ciclicos.config.WebSocketProperties;
import com.rh.bpc.ciclicos.models.ClientConnection;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

class CatalogRequestReceiverTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<String> enviados = new CopyOnWriteArrayList<>();
    private final AtomicReference<CatalogScope> ambitoPedido = new AtomicReference<>();

    /** El camino asincrono responde desde otro hilo: hay que esperarlo, no suponerlo. */
    private final CountDownLatch recibidos = new CountDownLatch(2);

    private ClientConnection connection;

    @BeforeEach
    void setUp() throws Exception {
        WebSocketSession session = Mockito.mock(WebSocketSession.class);
        Mockito.when(session.getId()).thenReturn("sesion-1");
        Mockito.when(session.isOpen()).thenReturn(true);
        Mockito.doAnswer(i -> {
            WebSocketMessage<?> m = i.getArgument(0);
            enviados.add(((TextMessage) m).getPayload());
            recibidos.countDown();
            return null;
        }).when(session).sendMessage(Mockito.any());
        connection = new ClientConnection("APK-01", session, Instant.now(), Map.of());
    }

    private CatalogRequestReceiver receptor(CatalogService servicio) {
        return new CatalogRequestReceiver(servicio, new WebSocketProperties(), objectMapper);
    }

    private JsonNode mensaje(String json) throws Exception {
        return objectMapper.readTree(json);
    }

    private JsonNode ultimo() throws Exception {
        return objectMapper.readTree(enviados.get(enviados.size() - 1));
    }

    private CatalogService servicioQueDevuelve(List<CatalogItem> items, CatalogService.Origen origen) {
        return new CatalogService(null, null, null, null) {
            @Override
            public Resultado resolve(CatalogScope scope, Collection<String> solicitados) {
                ambitoPedido.set(scope);
                return new Resultado(items, origen, List.of());
            }
        };
    }

    @Test
    void elAmbitoDelMensajeLlegaAlServicioYVuelveEnLaRespuesta() throws Exception {
        CatalogRequestReceiver r = receptor(servicioQueDevuelve(
                List.of(new CatalogItem("100022", "770", "MEXSANA", "FCO")), CatalogService.Origen.CSV));

        r.receive(mensaje("{\"type\":\"CICLICOS_CATALOG_REQUEST\",\"scope\":\"CATALOGO\"}"), connection);

        assertThat(ambitoPedido.get()).isEqualTo(CatalogScope.CATALOGO);
        JsonNode respuesta = ultimo();
        assertThat(respuesta.path("type").asText()).isEqualTo("CICLICOS_CATALOG");
        assertThat(respuesta.path("scope").asText()).isEqualTo("CATALOGO");
        assertThat(respuesta.path("records")).hasSize(1);
        assertThat(respuesta.path("records").get(0).path("Código Artículo").asText()).isEqualTo("100022");
    }

    @Test
    void sinAmbitoSeResuelveElDelDocumento() throws Exception {
        receptor(servicioQueDevuelve(List.of(new CatalogItem("1", "", "X", "")), CatalogService.Origen.CSV))
                .receive(mensaje("{\"type\":\"CICLICOS_CATALOG_REQUEST\",\"items\":[\"1\"]}"), connection);

        assertThat(ambitoPedido.get()).isEqualTo(CatalogScope.DOCUMENTO);
        assertThat(ultimo().path("scope").asText()).isEqualTo("DOCUMENTO");
    }

    @Test
    void elMotivoViajaComoCodigoYNoComoTexto() throws Exception {
        CatalogService servicio = new CatalogService(null, null, null, null) {
            @Override
            public Resultado resolve(CatalogScope scope, Collection<String> solicitados) {
                throw new CatalogUnavailableException(CatalogReason.SIN_CSV_NI_CONEXION, "detalle largo");
            }
        };

        receptor(servicio).receive(
                mensaje("{\"type\":\"CICLICOS_CATALOG_REQUEST\",\"scope\":\"CATALOGO\"}"), connection);

        JsonNode error = ultimo();
        assertThat(error.path("type").asText()).isEqualTo("CICLICOS_CATALOG_ERROR");
        assertThat(error.path("reason").asText()).isEqualTo("SIN_CSV_NI_CONEXION");
        assertThat(error.path("scope").asText()).isEqualTo("CATALOGO");
        assertThat(error.path("detail").asText()).isEqualTo("detalle largo");
    }

    @Test
    void elTrabajoLargoSeConfirmaAntesDeArrancar() throws Exception {
        CatalogRequestReceiver r = receptor(servicioQueDevuelve(
                List.of(new CatalogItem("1", "", "X", "")), CatalogService.Origen.GENERADO));

        r.receive(
                mensaje("{\"type\":\"CICLICOS_CATALOG_REQUEST\",\"scope\":\"CATALOGO\",\"async\":true}"),
                connection);

        assertThat(recibidos.await(5, TimeUnit.SECONDS)).isTrue();
        // Primero la confirmacion, y el catalogo despues.
        assertThat(objectMapper.readTree(enviados.get(0)).path("type").asText())
                .isEqualTo("CICLICOS_CATALOG_PENDING");
        assertThat(ultimo().path("type").asText()).isEqualTo("CICLICOS_CATALOG");
    }
}
