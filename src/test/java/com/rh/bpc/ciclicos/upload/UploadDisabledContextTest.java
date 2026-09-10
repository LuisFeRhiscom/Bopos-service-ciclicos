package com.rh.bpc.ciclicos.upload;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Con {@code count-upload.enabled=false} el conteo devuelto solo se escribe en la carpeta
 * y lo sube el operador, que es el comportamiento previo. Se comprueba que el cableado
 * aguanta: sin el servicio de subida nada puede quedar pidiendo un bean que no existe.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "count-upload.enabled=false")
class UploadDisabledContextTest {

    @TempDir
    static Path root;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        registry.add("csv.watch-path", Files.createDirectories(root.resolve("input"))::toString);
        registry.add("csv.upload-path", Files.createDirectories(root.resolve("upload"))::toString);
        registry.add("csv.processed-path", Files.createDirectories(root.resolve("processed"))::toString);
        registry.add("csv.failed-path", Files.createDirectories(root.resolve("failed"))::toString);
        registry.add("websocket.pending.path", root.resolve("pending")::toString);
        registry.add("count-upload.spool-path", root.resolve("upload-spool")::toString);
    }

    @Autowired
    Optional<CountUploadService> service;

    @Autowired
    Optional<PendingUploadStore> store;

    @Test
    @DisplayName("sin subida automatica el servicio arranca y no crea el spool")
    void startsWithoutTheUploadPath() {
        assertThat(service).isEmpty();
        assertThat(store).isEmpty();
        assertThat(Files.exists(root.resolve("upload-spool"))).isFalse();
    }
}
