package com.rh.bpc.ciclicos.upload;

import static org.assertj.core.api.Assertions.assertThat;

import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.config.UploadProperties;
import com.rh.bpc.ciclicos.dto.CountResult;
import com.rh.bpc.ciclicos.metrics.ProcessingMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Que pasa con un conteo cuando BoposSuite no colabora. */
class CountUploadServiceTest {

    private static final Instant T0 = Instant.parse("2026-01-15T10:00:00Z");

    @TempDir
    Path tmp;

    private UploadProperties properties;
    private CsvProperties csvProperties;
    private SimpleMeterRegistry registry;
    private ProcessingMetrics metrics;
    private PendingUploadStore store;
    private Path csv;

    /** Desenlace que devolvera el cliente falso en el proximo intento. */
    private final AtomicReference<CountUploadOutcome> respuesta = new AtomicReference<>();
    private final List<CountUploadOutcome> avisos = new ArrayList<>();
    private final AtomicReference<Instant> ahora = new AtomicReference<>(T0);

    @BeforeEach
    void setUp() throws Exception {
        properties = UploadFixtures.propiedades(tmp.resolve("spool"));
        csvProperties = new CsvProperties();
        csvProperties.setUploadPath(tmp.resolve("subida"));
        csvProperties.setProcessedPath(tmp.resolve("procesados"));
        registry = new SimpleMeterRegistry();
        metrics = new ProcessingMetrics(registry);
        store = UploadFixtures.store(properties, UploadFixtures.objectMapper());

        Files.createDirectories(tmp.resolve("subida"));
        csv = tmp.resolve("subida/conteo.csv");
        Files.writeString(csv, "codigo;cantidad\n1001;5\n");
    }

    /** Reloj movible: los reintentos dependen del tiempo transcurrido, no de esperarlo. */
    private Clock reloj() {
        return new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return ahora.get();
            }
        };
    }

    private CountUploadService servicio() {
        UploadOutcomeListener listener = (clientId, messageId, outcome, archivo) -> avisos.add(outcome);
        return new CountUploadService(UploadFixtures.cliente(respuesta::get), store, properties,
                csvProperties, metrics, List.of(listener), reloj());
    }

    private CountResult conteo() {
        return new CountResult("APK-01", "conteo.csv", "codigo;cantidad\n", "m1",
                "<Inventory/>", "115", "10072");
    }

    /** El aviso lo emite el hilo que completa la subida, no el que la pidio. */
    private void esperarAvisos(int cuantos) throws InterruptedException {
        long limite = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (avisos.size() < cuantos && System.nanoTime() < limite) {
            Thread.sleep(10);
        }
        assertThat(avisos).hasSize(cuantos);
    }

    private CountUploadOutcome esperar(CountUploadService servicio) throws Exception {
        return servicio.submit(conteo(), csv).get(5, TimeUnit.SECONDS);
    }

    @Test
    void subidoYCerradoElConteoSeAparta() throws Exception {
        respuesta.set(new CountUploadOutcome(CountUploadOutcome.Destino.BOPOSSUITE, true, List.of(),
                2, 0, 0, List.of(), "ok"));

        CountUploadOutcome desenlace = esperar(servicio());

        assertThat(desenlace.subido()).isTrue();
        assertThat(Files.exists(tmp.resolve("procesados/conteo.csv"))).isTrue();
        assertThat(store.size()).isZero();
        assertThat(registry.counter("ciclicos.uploads.sent").count()).isEqualTo(1);
    }

    @Test
    void unRechazoDefinitivoNoSeQuedaEnElSpool() throws Exception {
        respuesta.set(CountUploadOutcome.enArchivo("documento cerrado"));

        CountUploadOutcome desenlace = esperar(servicio());

        assertThat(desenlace.destino()).isEqualTo(CountUploadOutcome.Destino.ARCHIVO);
        assertThat(store.size()).isZero();
        assertThat(Files.exists(csv)).isTrue();
    }

    @Test
    void unFalloTemporalSeQuedaEnElSpoolYElBarridoLoSaca() throws Exception {
        CountUploadService servicio = servicio();
        respuesta.set(CountUploadOutcome.reintentable("BoposSuite no respondio"));

        assertThat(esperar(servicio).destino()).isEqualTo(CountUploadOutcome.Destino.EN_COLA);
        assertThat(store.size()).isEqualTo(1);

        // BoposSuite vuelve y pasa el intervalo de reintento.
        respuesta.set(new CountUploadOutcome(CountUploadOutcome.Destino.BOPOSSUITE, true, List.of(),
                2, 0, 0, List.of(), "ok"));
        ahora.set(T0.plus(Duration.ofMillis(properties.getRetryIntervalMs())));

        assertThat(servicio.retryDue()).isEqualTo(1);
        assertThat(store.size()).isZero();
        assertThat(Files.exists(tmp.resolve("procesados/conteo.csv"))).isTrue();
        // La APK se entera aunque el ACK ya se hubiera respondido.
        assertThat(avisos).hasSize(1);
        assertThat(avisos.get(0).subido()).isTrue();
        assertThat(registry.counter("ciclicos.uploads.retries").count()).isEqualTo(1);
    }

    @Test
    void antesDelIntervaloElBarridoNoInsiste() throws Exception {
        CountUploadService servicio = servicio();
        respuesta.set(CountUploadOutcome.reintentable("sin red"));
        esperar(servicio);

        ahora.set(T0.plusMillis(properties.getRetryIntervalMs() - 1));

        assertThat(servicio.retryDue()).isZero();
        assertThat(store.size()).isEqualTo(1);
    }

    @Test
    void agotadosLosIntentosSeAbandonaYElCsvSeQueda() throws Exception {
        properties.setMaxAttempts(2);
        CountUploadService servicio = servicio();
        respuesta.set(CountUploadOutcome.reintentable("sin red"));

        esperar(servicio);
        ahora.set(T0.plusMillis(properties.getRetryIntervalMs()));
        servicio.retryDue();

        assertThat(store.size()).isZero();
        // El conteo no se pierde: espera en la carpeta del operador.
        assertThat(Files.exists(csv)).isTrue();
        assertThat(registry.counter("ciclicos.uploads.abandoned").count()).isEqualTo(1);
        assertThat(avisos).hasSize(1);
        assertThat(avisos.get(0).destino()).isEqualTo(CountUploadOutcome.Destino.ARCHIVO);
        assertThat(avisos.get(0).detalle()).contains("se agotaron los 2 intentos");
    }

    @Test
    void vencidaLaVentanaSeAbandonaAunqueQuedenIntentos() throws Exception {
        CountUploadService servicio = servicio();
        respuesta.set(CountUploadOutcome.reintentable("sin red"));
        esperar(servicio);

        ahora.set(T0.plusMillis(properties.getRetentionMs() + 1));

        assertThat(servicio.retryDue()).isZero();
        assertThat(store.size()).isZero();
        assertThat(avisos).isEmpty();
        assertThat(registry.counter("ciclicos.uploads.abandoned").count()).isEqualTo(1);
    }

    @Test
    void sinXmlNoSeIntentaNiSeRetiene() throws Exception {
        CountResult sinXml = new CountResult("APK-01", "conteo.csv", "codigo;cantidad\n", "m1");

        CountUploadOutcome desenlace = servicio().submit(sinXml, csv).get(5, TimeUnit.SECONDS);

        assertThat(desenlace.destino()).isEqualTo(CountUploadOutcome.Destino.ARCHIVO);
        assertThat(desenlace.reintentable()).isFalse();
        assertThat(store.size()).isZero();
    }

    @Test
    void laSubidaNoBloqueaAlQueLaPide() throws Exception {
        // El hilo del WebSocket no puede quedarse esperando a un BoposSuite lento.
        CountUploadClient lento = new CountUploadClient(new com.rh.bpc.ciclicos.config.CatalogProperties(), new com.rh.bpc.ciclicos.config.UploadProperties()) {
            @Override
            public boolean isConfigured() {
                return true;
            }

            @Override
            public CountUploadOutcome upload(String xml, String unidad, String documento) {
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return CountUploadOutcome.enArchivo("tarde");
            }
        };
        CountUploadService servicio = new CountUploadService(lento, store, properties, csvProperties,
                metrics, List.of(), reloj());

        long inicio = System.nanoTime();
        var futuro = servicio.submit(conteo(), csv);
        long transcurrido = Duration.ofNanos(System.nanoTime() - inicio).toMillis();

        assertThat(transcurrido).isLessThan(500);
        assertThat(futuro.isDone()).isFalse();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> futuro.get(100, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
        futuro.cancel(true);
    }

    @Test
    void elBarridoNoSubeDosVecesElMismoConteo() throws Exception {
        // El primer intento sigue corriendo cuando el barrido pasa: solo uno debe salir.
        java.util.concurrent.CountDownLatch dentro = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch soltar = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger subidas = new java.util.concurrent.atomic.AtomicInteger();

        CountUploadClient bloqueante = new CountUploadClient(new com.rh.bpc.ciclicos.config.CatalogProperties(), new com.rh.bpc.ciclicos.config.UploadProperties()) {
            @Override
            public boolean isConfigured() {
                return true;
            }

            @Override
            public CountUploadOutcome upload(String xml, String unidad, String documento) {
                subidas.incrementAndGet();
                dentro.countDown();
                try {
                    soltar.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return CountUploadOutcome.reintentable("sin red");
            }
        };
        CountUploadService servicio = new CountUploadService(bloqueante, store, properties, csvProperties,
                metrics, List.of(), reloj());

        var futuro = servicio.submit(conteo(), csv);
        assertThat(dentro.await(5, TimeUnit.SECONDS)).isTrue();
        ahora.set(T0.plusMillis(properties.getRetryIntervalMs()));

        servicio.retryDue();
        soltar.countDown();
        futuro.get(5, TimeUnit.SECONDS);

        assertThat(subidas.get()).isEqualTo(1);
    }

    @Test
    void unSpoolPerdidoNoImpideElIntentoInmediato() throws Exception {
        // Sin poder retener no hay reintento, pero el conteo se intenta igual.
        respuesta.set(new CountUploadOutcome(CountUploadOutcome.Destino.BOPOSSUITE, true, List.of(),
                1, 0, 0, List.of(), "ok"));
        PendingUploadStore roto = new PendingUploadStore(properties, UploadFixtures.objectMapper()) {
            @Override
            public boolean save(PendingUpload upload, String inventoryXml) {
                return false;
            }
        };
        CountUploadService servicio = new CountUploadService(UploadFixtures.cliente(respuesta::get), roto,
                properties, csvProperties, metrics, List.of(), reloj());

        CountUploadOutcome desenlace = servicio.submit(conteo(), csv).get(5, TimeUnit.SECONDS);

        assertThat(desenlace.subido()).isTrue();
    }

    @Test
    void elDesenlaceLlegaAlListenerCuandoElAckYaNoEspera() throws Exception {
        respuesta.set(CountUploadOutcome.enArchivo("documento cerrado"));
        CountUploadService servicio = servicio();

        var futuro = servicio.submit(conteo(), csv);
        servicio.notifyOnCompletion(futuro, "APK-01", "m1", csv);
        futuro.get(5, TimeUnit.SECONDS);

        esperarAvisos(1);
        assertThat(avisos.get(0).detalle()).isEqualTo("documento cerrado");
    }

    @Test
    void unClienteQueLanzaNoPierdeElConteo() throws Exception {
        CountUploadClient explosivo = new CountUploadClient(new com.rh.bpc.ciclicos.config.CatalogProperties(), new com.rh.bpc.ciclicos.config.UploadProperties()) {
            @Override
            public boolean isConfigured() {
                return true;
            }

            @Override
            public CountUploadOutcome upload(String xml, String unidad, String documento) {
                throw new IllegalStateException("boom");
            }
        };
        CountUploadService servicio = new CountUploadService(explosivo, store, properties, csvProperties,
                metrics, List.of(), reloj());

        CountUploadOutcome desenlace = servicio.submit(conteo(), csv).get(5, TimeUnit.SECONDS);

        assertThat(desenlace.destino()).isEqualTo(CountUploadOutcome.Destino.EN_COLA);
        assertThat(store.size()).isEqualTo(1);
    }

    @Test
    void unaSubidaSinDocumentoEnElSpoolSeDescarta() throws Exception {
        CountUploadService servicio = servicio();
        respuesta.set(CountUploadOutcome.reintentable("sin red"));
        esperar(servicio);

        PendingUpload retenido = store.all().get(0);
        Files.delete(tmp.resolve("spool").resolve(retenido.uploadId() + ".xml"));
        ahora.set(T0.plusMillis(properties.getRetryIntervalMs()));

        assertThat(servicio.retryDue()).isZero();
        assertThat(store.size()).isZero();
    }

    @Test
    void loQueTerminaConExcepcionNoRompeElFuturo() throws Exception {
        respuesta.set(new CountUploadOutcome(CountUploadOutcome.Destino.BOPOSSUITE, false, List.of("97246"),
                1, 0, 0, List.of(), "recontar"));

        CountUploadOutcome desenlace = esperar(servicio());

        assertThat(desenlace.necesitaReconteo()).isTrue();
        // Con reconteo el documento sigue abierto: el CSV no se aparta.
        assertThat(Files.exists(csv)).isTrue();
        assertThat(store.size()).isZero();
    }

    /** Cliente que numera los documentos que crea y anota con que documento subio cada conteo. */
    private static class ClienteCreador extends CountUploadClient {
        final java.util.concurrent.atomic.AtomicInteger creados = new java.util.concurrent.atomic.AtomicInteger();
        final List<String> documentosSubidos = new java.util.concurrent.CopyOnWriteArrayList<>();
        final List<String> xmlSubidos = new java.util.concurrent.CopyOnWriteArrayList<>();
        volatile Creacion fallo;

        ClienteCreador() {
            super(new com.rh.bpc.ciclicos.config.CatalogProperties(), new UploadProperties());
        }

        @Override
        public boolean isConfigured() {
            return true;
        }

        @Override
        public Creacion crearDocumento(String unidad, String referencia, String descripcion, String desviacion) {
            if (fallo != null) {
                return fallo;
            }
            return Creacion.creado(String.valueOf(10190 + creados.getAndIncrement()));
        }

        @Override
        public CountUploadOutcome upload(String xml, String unidad, String documento) {
            xmlSubidos.add(xml);
            documentosSubidos.add(documento);
            return new CountUploadOutcome(CountUploadOutcome.Destino.BOPOSSUITE, false, List.of("97246"),
                    1, 0, 0, List.of(), "recontar");
        }
    }

    private CountUploadService servicio(CountUploadClient cliente) {
        UploadOutcomeListener listener = (clientId, messageId, outcome, archivo) -> avisos.add(outcome);
        return new CountUploadService(cliente, store, properties, csvProperties, metrics, List.of(listener),
                reloj());
    }

    private CountResult conteoLibre(String messageId) {
        return new CountResult("APK-01", "conteo.csv", "codigo;cantidad\n", messageId,
                "<Inventory><ext:DocumentIdentifier></ext:DocumentIdentifier></Inventory>", "115", "",
                "Pasillo 3", "", "10");
    }

    @Test
    void unConteoSinDocumentoCreaElDocumentoAntesDeSubirlo() throws Exception {
        ClienteCreador cliente = new ClienteCreador();

        CountUploadOutcome desenlace = servicio(cliente).submit(conteoLibre("libre-115-1"), csv)
                .get(5, TimeUnit.SECONDS);

        assertThat(desenlace.subido()).isTrue();
        assertThat(desenlace.documentoId()).isEqualTo("10190");
        assertThat(cliente.documentosSubidos).containsExactly("10190");
        assertThat(cliente.xmlSubidos.get(0)).contains("<ext:DocumentIdentifier>10190</ext:DocumentIdentifier>");
    }

    @Test
    void reenviarElMismoConteoNoCreaOtroDocumento() throws Exception {
        ClienteCreador cliente = new ClienteCreador();
        CountUploadService servicio = servicio(cliente);

        servicio.submit(conteoLibre("libre-115-1"), csv).get(5, TimeUnit.SECONDS);
        CountUploadOutcome segundo = servicio.submit(conteoLibre("libre-115-1"), csv).get(5, TimeUnit.SECONDS);

        assertThat(cliente.creados).hasValue(1);
        assertThat(cliente.documentosSubidos).containsExactly("10190", "10190");
        assertThat(segundo.documentoId()).isEqualTo("10190");
    }

    @Test
    void conteosDistintosCreanDocumentosDistintos() throws Exception {
        ClienteCreador cliente = new ClienteCreador();
        CountUploadService servicio = servicio(cliente);

        servicio.submit(conteoLibre("libre-115-1"), csv).get(5, TimeUnit.SECONDS);
        servicio.submit(conteoLibre("libre-115-2"), csv).get(5, TimeUnit.SECONDS);

        assertThat(cliente.documentosSubidos).containsExactly("10190", "10191");
    }

    @Test
    void elDocumentoCreadoSobreviveAUnReinicioSinParecerUnaSubidaPendiente() throws Exception {
        servicio(new ClienteCreador()).submit(conteoLibre("libre-115-1"), csv).get(5, TimeUnit.SECONDS);

        PendingUploadStore reiniciado = UploadFixtures.store(properties, UploadFixtures.objectMapper());

        assertThat(reiniciado.documentoCreado("libre-115-1")).contains("10190");
        assertThat(reiniciado.size()).isZero();
    }

    @Test
    void siNoSePuedeCrearElDocumentoElBarridoLoCreaDespues() throws Exception {
        ClienteCreador cliente = new ClienteCreador();
        cliente.fallo = CountUploadClient.Creacion.fallida(CountUploadOutcome.reintentable("sin red"));
        CountUploadService servicio = servicio(cliente);

        CountUploadOutcome primero = servicio.submit(conteoLibre("libre-115-1"), csv).get(5, TimeUnit.SECONDS);

        assertThat(primero.destino()).isEqualTo(CountUploadOutcome.Destino.EN_COLA);
        assertThat(primero.documentoId()).isEmpty();
        assertThat(cliente.documentosSubidos).isEmpty();
        assertThat(store.size()).isEqualTo(1);

        cliente.fallo = null;
        ahora.set(T0.plusMillis(properties.getRetryIntervalMs()));

        assertThat(servicio.retryDue()).isEqualTo(1);
        assertThat(cliente.documentosSubidos).containsExactly("10190");
        assertThat(store.size()).isZero();
        assertThat(avisos).hasSize(1);
        assertThat(avisos.get(0).documentoId()).isEqualTo("10190");
    }

    @Test
    void unRechazoAlCrearDejaElConteoEnLaCarpetaSinSubirlo() throws Exception {
        ClienteCreador cliente = new ClienteCreador();
        cliente.fallo = CountUploadClient.Creacion.fallida(CountUploadOutcome.enArchivo("tienda inexistente"));

        CountUploadOutcome desenlace = servicio(cliente).submit(conteoLibre("libre-115-1"), csv)
                .get(5, TimeUnit.SECONDS);

        assertThat(desenlace.destino()).isEqualTo(CountUploadOutcome.Destino.ARCHIVO);
        assertThat(desenlace.detalle()).isEqualTo("tienda inexistente");
        assertThat(cliente.documentosSubidos).isEmpty();
        assertThat(store.size()).isZero();
        assertThat(Files.exists(csv)).isTrue();
    }

    @Test
    void unConteoConDocumentoNoIntentaCrearOtro() throws Exception {
        ClienteCreador cliente = new ClienteCreador();

        CountUploadOutcome desenlace = servicio(cliente).submit(conteo(), csv).get(5, TimeUnit.SECONDS);

        assertThat(cliente.creados).hasValue(0);
        assertThat(cliente.documentosSubidos).containsExactly("10072");
        assertThat(desenlace.documentoId()).isEmpty();
    }
}
