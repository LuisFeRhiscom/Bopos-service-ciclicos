package com.rh.bpc.ciclicos.watcher;

import static org.assertj.core.api.Assertions.assertThat;

import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.metrics.ProcessingMetrics;
import com.rh.bpc.ciclicos.models.IntakeTask;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Prueba el monitor contra el sistema de archivos real: es la unica forma de validar
 * que el WatchService realmente notifica.
 */
class CsvWatcherServiceTest {

    private static final long TIMEOUT_MS = 10_000;

    @TempDir
    Path watchDir;

    private CsvProperties properties;
    private FileIntakeQueue queue;
    private CsvWatcherService watcher;

    @BeforeEach
    void setUp() {
        properties = new CsvProperties();
        properties.setWatchPath(watchDir);
        properties.setProcessedPath(watchDir);
        properties.setFailedPath(watchDir);
        queue = new FileIntakeQueue(properties, new ProcessingMetrics(new SimpleMeterRegistry()), Clock.systemUTC());
        watcher = new CsvWatcherService(properties, queue);
        watcher.start();
    }

    @AfterEach
    void tearDown() {
        watcher.stop();
    }

    private List<IntakeTask> drain(int expected) throws InterruptedException {
        List<IntakeTask> tasks = new ArrayList<>();
        long deadline = System.currentTimeMillis() + TIMEOUT_MS;
        while (tasks.size() < expected && System.currentTimeMillis() < deadline) {
            IntakeTask task = queue.poll(200);
            if (task != null) {
                tasks.add(task);
            }
        }
        return tasks;
    }

    @Test
    @DisplayName("el monitor queda activo tras arrancar")
    void watcherIsRunning() {
        assertThat(watcher.isRunning()).isTrue();
    }

    @Test
    @DisplayName("detecta automaticamente un CSV nuevo sin reiniciar el servicio")
    void detectsNewCsv() throws Exception {
        Files.writeString(watchDir.resolve("nuevo.csv"), "codigo;cantidad\n1001;5\n");

        List<IntakeTask> tasks = drain(1);

        assertThat(tasks).hasSize(1);
        assertThat(tasks.get(0).fileName()).isEqualTo("nuevo.csv");
        assertThat(tasks.get(0).origin()).isEqualTo(IntakeTask.DetectionOrigin.WATCH_SERVICE);
        assertThat(tasks.get(0).traceId()).isNotBlank();
    }

    @Test
    @DisplayName("ignora los archivos que no coinciden con los patrones configurados")
    void ignoresNonMatchingFiles() throws Exception {
        Files.writeString(watchDir.resolve("notas.txt"), "contenido");
        Files.writeString(watchDir.resolve("valido.csv"), "codigo\n1\n");

        List<IntakeTask> tasks = drain(1);

        assertThat(tasks).hasSize(1);
        assertThat(tasks.get(0).fileName()).isEqualTo("valido.csv");
    }

    @Test
    @DisplayName("no encola dos veces el mismo archivo aunque genere varios eventos")
    void doesNotDuplicateInFlightFiles() throws Exception {
        Path file = watchDir.resolve("repetido.csv");
        Files.writeString(file, "codigo\n1\n");
        List<IntakeTask> first = drain(1);
        assertThat(first).hasSize(1);

        // El archivo sigue "en vuelo" porque nadie llamo a release().
        assertThat(queue.submit(file, IntakeTask.DetectionOrigin.SWEEP)).isFalse();

        // Se detiene el monitor antes de comprobar la readmision: un evento MODIFY
        // pendiente reencolaria el archivo y la asercion dejaria de medir lo que dice
        // medir. El contrato release() -> submit() se verifica en FileIntakeQueueTest.
        watcher.stop();
        queue.release(file);
        assertThat(queue.submit(file, IntakeTask.DetectionOrigin.SWEEP)).isTrue();
    }

    @Test
    @DisplayName("sigue detectando archivos posteriores, el servicio no se agota")
    void keepsDetectingAfterFirstFile() throws Exception {
        Files.writeString(watchDir.resolve("uno.csv"), "codigo\n1\n");
        Files.writeString(watchDir.resolve("dos.csv"), "codigo\n2\n");

        List<IntakeTask> tasks = drain(2);

        assertThat(tasks).extracting(IntakeTask::fileName).containsExactlyInAnyOrder("uno.csv", "dos.csv");
    }
}
