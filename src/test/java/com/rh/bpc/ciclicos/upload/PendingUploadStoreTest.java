package com.rh.bpc.ciclicos.upload;

import static org.assertj.core.api.Assertions.assertThat;

import com.rh.bpc.ciclicos.config.UploadProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** El spool que hace que un reinicio no pierda una subida pendiente. */
class PendingUploadStoreTest {

    private static final Instant T0 = Instant.parse("2026-01-15T10:00:00Z");

    @TempDir
    Path spool;

    private UploadProperties properties;
    private PendingUploadStore store;

    @BeforeEach
    void setUp() {
        properties = UploadFixtures.propiedades(spool);
        store = UploadFixtures.store(properties, UploadFixtures.objectMapper());
    }

    private PendingUpload pendiente(String id) {
        return PendingUpload.nuevo(id, "APK-01", "m1", spool.resolve("conteo.csv").toString(),
                "115", "10072", T0);
    }

    @Test
    void loRetenidoSobreviveAUnReinicio() {
        store.save(pendiente("u1"), "<Inventory/>");

        PendingUploadStore reiniciado = UploadFixtures.store(properties, UploadFixtures.objectMapper());

        assertThat(reiniciado.size()).isEqualTo(1);
        assertThat(reiniciado.xmlOf("u1")).contains("<Inventory/>");
        assertThat(reiniciado.find("u1")).get()
                .extracting(PendingUpload::physicalCountDocumentId).isEqualTo("10072");
    }

    @Test
    void losIntentosSeCuentanYSePersisten() {
        store.save(pendiente("u1"), "<Inventory/>");

        store.attempted("u1", T0.plusSeconds(60), "sin red");
        store.attempted("u1", T0.plusSeconds(120), "sin red");

        PendingUploadStore reiniciado = UploadFixtures.store(properties, UploadFixtures.objectMapper());
        assertThat(reiniciado.find("u1")).get().extracting(PendingUpload::attempts).isEqualTo(2);
        assertThat(reiniciado.find("u1")).get().extracting(PendingUpload::lastError).isEqualTo("sin red");
    }

    @Test
    void unosMetadatosSinDocumentoSeDescartanEnElArranque() throws Exception {
        // Un corte entre las dos escrituras deja metadatos que no se pueden reintentar.
        store.save(pendiente("u1"), "<Inventory/>");
        Files.delete(spool.resolve("u1.xml"));

        PendingUploadStore reiniciado = UploadFixtures.store(properties, UploadFixtures.objectMapper());

        assertThat(reiniciado.size()).isZero();
        assertThat(Files.exists(spool.resolve("u1.json"))).isFalse();
    }

    @Test
    void unosMetadatosIlegiblesNoImpidenArrancar() throws Exception {
        Files.writeString(spool.resolve("roto.json"), "{ esto no es json");

        PendingUploadStore reiniciado = UploadFixtures.store(properties, UploadFixtures.objectMapper());

        assertThat(reiniciado.size()).isZero();
        assertThat(Files.exists(spool.resolve("roto.json"))).isFalse();
    }

    @Test
    void quitarloBorraLosDosArchivos() {
        store.save(pendiente("u1"), "<Inventory/>");

        store.remove("u1");

        assertThat(store.size()).isZero();
        assertThat(Files.exists(spool.resolve("u1.json"))).isFalse();
        assertThat(Files.exists(spool.resolve("u1.xml"))).isFalse();
    }
}
