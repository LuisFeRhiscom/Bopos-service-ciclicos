package com.rh.bpc.ciclicos.watcher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.metrics.ProcessingMetrics;
import com.rh.bpc.ciclicos.models.IntakeTask;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DirectorySweeperTest {

    @TempDir
    Path watchDir;

    private CsvProperties properties;
    private FileIntakeQueue queue;
    private DirectorySweeper sweeper;

    @BeforeEach
    void setUp() {
        properties = new CsvProperties();
        properties.setWatchPath(watchDir);
        properties.setProcessedPath(watchDir);
        properties.setFailedPath(watchDir);
        queue = new FileIntakeQueue(properties, new ProcessingMetrics(new SimpleMeterRegistry()), Clock.systemUTC());
        sweeper = new DirectorySweeper(properties, queue);
    }

    @Test
    @DisplayName("el barrido inicial recoge los archivos que ya estaban en el directorio")
    void startupSweepPicksExistingFiles() throws Exception {
        Files.writeString(watchDir.resolve("previo1.csv"), "codigo\n1\n");
        Files.writeString(watchDir.resolve("previo2.csv"), "codigo\n2\n");
        Files.writeString(watchDir.resolve("ignorado.txt"), "x");

        sweeper.sweepOnStartup();

        assertThat(queue.depth()).isEqualTo(2);
        assertThat(queue.poll(100).origin()).isEqualTo(IntakeTask.DetectionOrigin.STARTUP);
    }

    @Test
    @DisplayName("el barrido periodico recupera archivos cuyo evento se perdio")
    void periodicSweepRecoversMissedFiles() throws Exception {
        Files.writeString(watchDir.resolve("perdido.csv"), "codigo\n1\n");

        sweeper.sweepPeriodically();

        assertThat(queue.depth()).isEqualTo(1);
        assertThat(queue.poll(100).origin()).isEqualTo(IntakeTask.DetectionOrigin.SWEEP);
    }

    @Test
    @DisplayName("no reencola lo que ya esta en vuelo")
    void doesNotRequeueInFlightFiles() throws Exception {
        Files.writeString(watchDir.resolve("unico.csv"), "codigo\n1\n");

        sweeper.sweepPeriodically();
        sweeper.sweepPeriodically();

        assertThat(queue.depth()).isEqualTo(1);
    }

    @Test
    @DisplayName("un directorio inexistente se registra como error sin detener el servicio")
    void missingDirectoryDoesNotThrow() {
        properties.setWatchPath(watchDir.resolve("no-existe"));

        assertThatCode(() -> sweeper.sweepPeriodically()).doesNotThrowAnyException();
        assertThat(queue.depth()).isZero();
    }
}
