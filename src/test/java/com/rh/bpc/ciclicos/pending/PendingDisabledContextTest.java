package com.rh.bpc.ciclicos.pending;

import static org.assertj.core.api.Assertions.assertThat;

import com.rh.bpc.ciclicos.messaging.DeliveryTracker;
import com.rh.bpc.ciclicos.messaging.LoggingDeliveryTracker;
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
 * Con {@code websocket.pending.enabled=false} el servicio vuelve al comportamiento previo
 * a la retencion. Se comprueba que el cableado aguanta: sin el spool, el tracker inyectado
 * tiene que ser el de solo log y nada puede quedar pidiendo un bean que no existe.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "websocket.pending.enabled=false")
class PendingDisabledContextTest {

    @TempDir
    static Path root;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        registry.add("csv.watch-path", Files.createDirectories(root.resolve("input"))::toString);
        registry.add("csv.upload-path", Files.createDirectories(root.resolve("upload"))::toString);
        registry.add("csv.processed-path", Files.createDirectories(root.resolve("processed"))::toString);
        registry.add("csv.failed-path", Files.createDirectories(root.resolve("failed"))::toString);
        registry.add("count-upload.spool-path", root.resolve("upload-spool")::toString);
    }

    @Autowired
    DeliveryTracker deliveryTracker;

    @Autowired
    Optional<PendingMessageStore> store;

    @Autowired
    Optional<PendingDeliveryService> deliveryService;

    @Test
    @DisplayName("sin retencion el servicio arranca con el tracker de solo log")
    void fallsBackToLoggingTracker() {
        assertThat(deliveryTracker).isInstanceOf(LoggingDeliveryTracker.class);
        assertThat(store).isEmpty();
        assertThat(deliveryService).isEmpty();
        assertThat(Files.exists(root.resolve("pending"))).isFalse();
    }
}
