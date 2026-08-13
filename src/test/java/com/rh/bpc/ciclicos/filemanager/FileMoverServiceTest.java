package com.rh.bpc.ciclicos.filemanager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.exceptions.ArchiveException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileMoverServiceTest {

    @TempDir
    Path root;

    private Path input;
    private Path processed;
    private Path failed;
    private FileMoverService mover;

    @BeforeEach
    void setUp() throws Exception {
        input = Files.createDirectories(root.resolve("input"));
        processed = Files.createDirectories(root.resolve("processed"));
        failed = Files.createDirectories(root.resolve("failed"));

        CsvProperties properties = new CsvProperties();
        properties.setWatchPath(input);
        properties.setProcessedPath(processed);
        properties.setFailedPath(failed);
        mover = new FileMoverService(properties, Clock.fixed(Instant.parse("2026-08-04T15:30:00Z"), ZoneOffset.UTC));
    }

    private Path givenFile(String name, String content) throws Exception {
        Path file = input.resolve(name);
        Files.writeString(file, content);
        return file;
    }

    @Test
    @DisplayName("mueve el archivo al historico y lo saca del directorio de entrada")
    void movesToProcessed() throws Exception {
        Path file = givenFile("inventario.csv", "codigo\n1\n");

        Path target = mover.archiveProcessed(file);

        assertThat(Files.exists(file)).isFalse();
        assertThat(target).isEqualTo(processed.resolve("inventario.csv"));
        assertThat(Files.readString(target)).isEqualTo("codigo\n1\n");
    }

    @Test
    @DisplayName("nunca elimina: el contenido se conserva integro en destino")
    void neverDeletesContent() throws Exception {
        Path file = givenFile("datos.csv", "una,linea\notra,linea\n");

        Path target = mover.archiveProcessed(file);

        assertThat(Files.readString(target)).isEqualTo("una,linea\notra,linea\n");
    }

    @Test
    @DisplayName("ante colision de nombres agrega marca de tiempo y no sobrescribe")
    void doesNotOverwriteOnCollision() throws Exception {
        Files.writeString(processed.resolve("inventario.csv"), "anterior\n");
        Path file = givenFile("inventario.csv", "nuevo\n");

        Path target = mover.archiveProcessed(file);

        assertThat(target.getFileName().toString()).isEqualTo("inventario_20260804-153000-000.csv");
        assertThat(Files.readString(processed.resolve("inventario.csv"))).isEqualTo("anterior\n");
        assertThat(Files.readString(target)).isEqualTo("nuevo\n");
    }

    @Test
    @DisplayName("dos colisiones seguidas producen nombres distintos")
    void resolvesRepeatedCollisions() throws Exception {
        Files.writeString(processed.resolve("dup.csv"), "0\n");
        Path first = mover.archiveProcessed(givenFile("dup.csv", "1\n"));
        Path second = mover.archiveProcessed(givenFile("dup.csv", "2\n"));

        assertThat(first).isNotEqualTo(second);
        assertThat(Files.exists(first)).isTrue();
        assertThat(Files.exists(second)).isTrue();
    }

    @Test
    @DisplayName("un archivo fallido va a cuarentena, no al historico")
    void movesFailedToQuarantine() throws Exception {
        Path file = givenFile("corrupto.csv", "###");

        Path target = mover.archiveFailed(file, "csv invalido");

        assertThat(target.getParent()).isEqualTo(failed);
        assertThat(Files.exists(file)).isFalse();
        assertThat(Files.exists(processed.resolve("corrupto.csv"))).isFalse();
    }

    @Test
    @DisplayName("crea el directorio destino si todavia no existe")
    void createsTargetDirectory() throws Exception {
        Path nested = root.resolve("historico/2026");
        CsvProperties properties = new CsvProperties();
        properties.setWatchPath(input);
        properties.setProcessedPath(nested);
        properties.setFailedPath(failed);
        FileMoverService service = new FileMoverService(properties, Clock.systemUTC());

        Path target = service.archiveProcessed(givenFile("a.csv", "x\n"));

        assertThat(Files.isDirectory(nested)).isTrue();
        assertThat(Files.exists(target)).isTrue();
    }

    @Test
    @DisplayName("mover un archivo inexistente produce ArchiveException, no un fallo del proceso")
    void missingSourceIsWrapped() {
        assertThatThrownBy(() -> mover.archiveProcessed(input.resolve("fantasma.csv")))
                .isInstanceOf(ArchiveException.class);
    }

    @Test
    @DisplayName("un movimiento fallido no deja marcadores vacios en destino")
    void failedMoveLeavesNoResidue() {
        assertThatThrownBy(() -> mover.archiveProcessed(input.resolve("fantasma.csv")))
                .isInstanceOf(ArchiveException.class);

        assertThat(processed).isEmptyDirectory();
    }

    @Test
    @DisplayName("archivar en paralelo archivos homonimos no pierde ninguno")
    void concurrentMovesDoNotOverwrite() throws Exception {
        int total = 12;
        // Cada worker mueve su propio archivo, todos con el mismo nombre de destino.
        List<Path> sources = new ArrayList<>();
        for (int i = 0; i < total; i++) {
            Path dir = Files.createDirectories(input.resolve("w" + i));
            Path file = dir.resolve("inventario.csv");
            Files.writeString(file, "contenido-" + i + "\n");
            sources.add(file);
        }

        ExecutorService pool = Executors.newFixedThreadPool(6);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Path>> futures = new ArrayList<>();
        for (Path source : sources) {
            futures.add(pool.submit(() -> {
                start.await();
                return mover.archiveProcessed(source);
            }));
        }
        start.countDown();

        Set<Path> targets = new HashSet<>();
        for (Future<Path> future : futures) {
            targets.add(future.get(20, TimeUnit.SECONDS));
        }
        pool.shutdownNow();

        assertThat(targets).as("cada archivo debe recibir un destino propio").hasSize(total);
        Set<String> contents = new HashSet<>();
        for (Path target : targets) {
            contents.add(Files.readString(target));
        }
        assertThat(contents).as("ningun contenido se pierde por sobrescritura").hasSize(total);
    }
}
