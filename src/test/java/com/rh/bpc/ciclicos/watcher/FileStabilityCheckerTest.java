package com.rh.bpc.ciclicos.watcher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.exceptions.FileNotStableException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileStabilityCheckerTest {

    @TempDir
    Path tempDir;

    private CsvProperties properties;
    private FileStabilityChecker checker;

    @BeforeEach
    void setUp() {
        properties = new CsvProperties();
        properties.setWatchPath(tempDir);
        properties.setProcessedPath(tempDir);
        properties.setFailedPath(tempDir);
        properties.getStability().setChecks(2);
        properties.getStability().setIntervalMs(50);
        properties.getStability().setTimeoutMs(3000);
        checker = new FileStabilityChecker(properties);
    }

    @Test
    @DisplayName("un archivo ya escrito por completo se considera estable")
    void completedFileIsStable() throws Exception {
        Path file = tempDir.resolve("listo.csv");
        Files.writeString(file, "codigo;cantidad\n1001;5\n");

        assertThatCode(() -> checker.awaitStable(file)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("espera a que termine una copia en curso antes de dar el archivo por estable")
    void waitsForOngoingCopy() throws Exception {
        Path file = tempDir.resolve("copiando.csv");
        Files.writeString(file, "codigo;cantidad\n");
        AtomicBoolean writing = new AtomicBoolean(true);

        Thread writer = new Thread(() -> {
            try {
                for (int i = 0; i < 6; i++) {
                    Files.writeString(file, "100" + i + ";5\n", StandardOpenOption.APPEND);
                    Thread.sleep(60);
                }
            } catch (IOException | InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                writing.set(false);
            }
        });
        writer.start();

        checker.awaitStable(file);

        assertThat(writing.get()).as("no debe declararse estable mientras se escribe").isFalse();
        writer.join();
    }

    @Test
    @DisplayName("un archivo que nunca deja de crecer se descarta al expirar el tiempo maximo")
    void neverEndingFileTimesOut() throws Exception {
        properties.getStability().setTimeoutMs(1000);
        Path file = tempDir.resolve("infinito.csv");
        Files.writeString(file, "codigo\n");
        AtomicBoolean stop = new AtomicBoolean(false);

        Thread writer = new Thread(() -> {
            while (!stop.get()) {
                try {
                    Files.writeString(file, "x\n", StandardOpenOption.APPEND);
                    Thread.sleep(30);
                } catch (IOException | InterruptedException e) {
                    return;
                }
            }
        });
        writer.start();
        try {
            assertThatThrownBy(() -> checker.awaitStable(file))
                    .isInstanceOf(FileNotStableException.class)
                    .hasMessageContaining("seguia cambiando");
        } finally {
            stop.set(true);
            writer.join();
        }
    }

    @Test
    @DisplayName("un archivo vacio se rechaza de inmediato, sin esperar al timeout")
    void emptyFileIsRejectedFast() throws Exception {
        properties.getStability().setTimeoutMs(60_000);
        Path file = tempDir.resolve("vacio.csv");
        Files.createFile(file);

        long start = System.currentTimeMillis();
        assertThatThrownBy(() -> checker.awaitStable(file))
                .isInstanceOf(FileNotStableException.class)
                .hasMessageContaining("vacio");
        assertThat(System.currentTimeMillis() - start).isLessThan(5000);
    }

    @Test
    @DisplayName("si el archivo desaparece se informa sin propagar errores de E/S")
    void missingFileIsReported() {
        assertThatThrownBy(() -> checker.awaitStable(tempDir.resolve("fantasma.csv")))
                .isInstanceOf(FileNotStableException.class)
                .hasMessageContaining("desaparecio");
    }

    @Test
    @DisplayName("un archivo libre reporta el lock como disponible")
    void unlockedFileReportsFree() throws Exception {
        Path file = tempDir.resolve("libre.csv");
        Files.writeString(file, "dato\n");

        assertThat(checker.probeLock(file)).isEqualTo(FileStabilityChecker.LockState.FREE);
    }
}
