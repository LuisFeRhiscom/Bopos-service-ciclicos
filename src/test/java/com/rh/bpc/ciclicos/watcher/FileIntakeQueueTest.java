package com.rh.bpc.ciclicos.watcher;

import static org.assertj.core.api.Assertions.assertThat;

import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.metrics.ProcessingMetrics;
import com.rh.bpc.ciclicos.models.IntakeTask;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifica el corte del reproceso en bucle: un archivo que falla y que se queda en el
 * directorio de entrada no puede reencolarse indefinidamente.
 */
class FileIntakeQueueTest {

    @TempDir
    Path watchDir;

    private CsvProperties properties;
    private FileIntakeQueue queue;

    @BeforeEach
    void setUp() {
        properties = new CsvProperties();
        properties.setWatchPath(watchDir);
        properties.setProcessedPath(watchDir);
        properties.setFailedPath(watchDir);
        properties.getIntake().setMaxAttempts(3);
        queue = new FileIntakeQueue(properties, new ProcessingMetrics(new SimpleMeterRegistry()), Clock.systemUTC());
    }

    private Path givenFile(String name) throws Exception {
        Path file = watchDir.resolve(name);
        Files.writeString(file, "codigo\n1\n");
        return file;
    }

    /** Simula un ciclo completo en el que el archivo no logra salir del directorio. */
    private void failedCycle(Path file) throws Exception {
        queue.submit(file, IntakeTask.DetectionOrigin.SWEEP);
        queue.poll(100);
        queue.release(file);
    }

    @Test
    @DisplayName("un archivo que sigue en entrada se reintenta hasta agotar los intentos")
    void stopsRetryingAfterMaxAttempts() throws Exception {
        Path file = givenFile("atascado.csv");

        failedCycle(file);
        failedCycle(file);
        failedCycle(file);

        assertThat(queue.submit(file, IntakeTask.DetectionOrigin.SWEEP))
                .as("tras agotar los intentos deja de admitirse").isFalse();
        assertThat(queue.depth()).isZero();
        assertThat(queue.exhausted()).isEqualTo(1);
    }

    @Test
    @DisplayName("antes de agotar los intentos el archivo se sigue admitiendo")
    void keepsRetryingBeforeLimit() throws Exception {
        Path file = givenFile("reintenta.csv");

        failedCycle(file);

        assertThat(queue.submit(file, IntakeTask.DetectionOrigin.SWEEP)).isTrue();
        assertThat(queue.exhausted()).isZero();
    }

    @Test
    @DisplayName("un archivo que sale del directorio olvida su historial de intentos")
    void successfulCycleClearsAttempts() throws Exception {
        Path file = givenFile("procesado.csv");

        failedCycle(file);
        failedCycle(file);
        Files.delete(file); // el archivo se movio al historico
        queue.release(file);

        Path reappeared = givenFile("procesado.csv");
        assertThat(queue.submit(reappeared, IntakeTask.DetectionOrigin.SWEEP)).isTrue();
        assertThat(queue.exhausted()).isZero();
    }

    @Test
    @DisplayName("corregir el archivo en disco lo readmite sin reiniciar el servicio")
    void modifiedFileIsReadmitted() throws Exception {
        Path file = givenFile("corregible.csv");
        failedCycle(file);
        failedCycle(file);
        failedCycle(file);
        assertThat(queue.submit(file, IntakeTask.DetectionOrigin.SWEEP)).isFalse();

        Files.writeString(file, "codigo\n1\n2\n");
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 5000));

        assertThat(queue.submit(file, IntakeTask.DetectionOrigin.SWEEP))
                .as("un archivo corregido vuelve al pipeline").isTrue();
        assertThat(queue.exhausted()).isZero();
    }
}
