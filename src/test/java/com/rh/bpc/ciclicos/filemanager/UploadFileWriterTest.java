package com.rh.bpc.ciclicos.filemanager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.dto.CountResult;
import com.rh.bpc.ciclicos.exceptions.UploadException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UploadFileWriterTest {

    @TempDir
    Path tempDir;

    private Path upload;
    private CsvProperties properties;
    private UploadFileWriter writer;

    @BeforeEach
    void setUp() throws IOException {
        upload = Files.createDirectories(tempDir.resolve("upload"));
        properties = new CsvProperties();
        properties.setWatchPath(tempDir.resolve("input"));
        properties.setUploadPath(upload);
        properties.setProcessedPath(tempDir.resolve("processed"));
        properties.setFailedPath(tempDir.resolve("failed"));
        Clock clock = Clock.fixed(Instant.parse("2026-08-05T17:30:00Z"), ZoneOffset.UTC);
        writer = new UploadFileWriter(properties, clock);
    }

    @Test
    void escribeElContenidoConMarcaDeTiempo() throws IOException {
        String csv = "codigo;cantidad_contada\n1001;118\n";

        Path written = writer.write(new CountResult("APK-01", "conteo-10090.csv", csv, "msg-1"));

        assertThat(written.getFileName().toString()).isEqualTo("conteo-10090_20260805-173000-000.csv");
        assertThat(Files.readString(written, StandardCharsets.UTF_8)).isEqualTo(csv);
        assertThat(written.getParent()).isEqualTo(upload);
    }

    @Test
    void respetaLaCodificacionConfigurada() throws IOException {
        properties.getFormat().setCharset("ISO-8859-1");
        String csv = "codigo;descripcion\n1001;Azúcar\n";

        Path written = writer.write(new CountResult("APK-01", "conteo.csv", csv, null));

        assertThat(Files.readString(written, StandardCharsets.ISO_8859_1)).isEqualTo(csv);
    }

    @Test
    void agregaLaExtensionCsvSiFalta() {
        Path written = writer.write(new CountResult("APK-01", "conteo-10090", "a;b\n", null));

        assertThat(written.getFileName().toString()).endsWith(".csv");
    }

    @Test
    void usaUnNombrePorDefectoSiLaApkNoEnviaNinguno() {
        Path written = writer.write(new CountResult("APK-01", null, "a;b\n", null));

        assertThat(written.getFileName().toString()).isEqualTo("conteo_20260805-173000-000.csv");
    }

    @Test
    void neutralizaLosIntentosDeEscapeDeDirectorio() {
        Path written = writer.write(new CountResult("APK-01", "../../../etc/passwd.csv", "a;b\n", null));

        assertThat(written.getParent()).isEqualTo(upload);
        assertThat(written.getFileName().toString()).isEqualTo("passwd_20260805-173000-000.csv");
    }

    @Test
    void noSobrescribeUnEnvioAnterior() throws IOException {
        Path primero = writer.write(new CountResult("APK-01", "conteo.csv", "primero\n", null));
        Path segundo = writer.write(new CountResult("APK-02", "conteo.csv", "segundo\n", null));

        assertThat(segundo).isNotEqualTo(primero);
        assertThat(Files.readString(primero)).isEqualTo("primero\n");
        assertThat(Files.readString(segundo)).isEqualTo("segundo\n");
    }

    @Test
    void noDejaTemporalesNiArchivosVaciosTrasEscribir() throws IOException {
        writer.write(new CountResult("APK-01", "conteo.csv", "a;b\n", null));

        try (var listado = Files.list(upload)) {
            List<Path> archivos = listado.toList();
            assertThat(archivos).hasSize(1);
            assertThat(archivos.get(0).getFileName().toString()).doesNotContain(".tmp");
        }
    }

    @Test
    void elArchivoFinalNuncaEsVisibleVacio() throws Exception {
        // El operador puede abrir el explorador en cualquier momento: si el nombre definitivo
        // llegara a existir vacio o a medias, subiria a BoposSuite un conteo incompleto.
        String csv = "codigo;cantidad_contada\n" + "1001;118\n".repeat(200_000);
        List<Long> tamanosVistos = new java.util.concurrent.CopyOnWriteArrayList<>();
        var vigilando = new java.util.concurrent.atomic.AtomicBoolean(true);

        Thread vigilante = new Thread(() -> {
            while (vigilando.get()) {
                try (var listado = Files.list(upload)) {
                    listado.filter(p -> p.getFileName().toString().endsWith(".csv"))
                            .forEach(p -> {
                                try {
                                    tamanosVistos.add(Files.size(p));
                                } catch (IOException ignored) {
                                    // el archivo puede desaparecer entre listar y medir
                                }
                            });
                } catch (IOException ignored) {
                    // directorio en mutacion
                }
            }
        });
        vigilante.start();

        Path written = writer.write(new CountResult("APK-01", "grande.csv", csv, null));
        vigilando.set(false);
        vigilante.join(5_000);

        assertThat(Files.size(written)).isEqualTo(csv.getBytes(StandardCharsets.UTF_8).length);
        assertThat(tamanosVistos)
                .as("ningun .csv debe haberse visto con tamaño distinto del definitivo")
                .doesNotContain(0L);
    }

    @Test
    void elArchivoGeneradoEsLegibleParaElResotDelSistema() throws IOException {
        // Files.createTempFile crea con permisos 600 en POSIX: el operador no podria leer el
        // CSV si el servicio corre bajo otro usuario del sistema (systemd User=bopos).
        Path written = writer.write(new CountResult("APK-01", "conteo.csv", "a;b\n", null));

        var permisos = Files.getPosixFilePermissions(written);
        assertThat(permisos)
                .as("el archivo debe seguir el umask del proceso, no quedar restringido al dueño")
                .contains(java.nio.file.attribute.PosixFilePermission.GROUP_READ,
                        java.nio.file.attribute.PosixFilePermission.OTHERS_READ);
    }

    @Test
    void acotaUnNombreDesmedido() {
        String largo = "c".repeat(500) + ".csv";

        Path written = writer.write(new CountResult("APK-01", largo, "a;b\n", null));

        assertThat(written.getFileName().toString().length()).isLessThan(200);
        assertThat(Files.exists(written)).isTrue();
    }

    @Test
    void fallaConUploadExceptionSiElDirectorioNoEsEscribible() throws IOException {
        Path bloqueado = Files.createDirectories(tempDir.resolve("bloqueado"));
        properties.setUploadPath(bloqueado);
        bloqueado.toFile().setWritable(false);

        try {
            assertThatThrownBy(() -> writer.write(new CountResult("APK-01", "conteo.csv", "a;b\n", null)))
                    .isInstanceOf(UploadException.class);
        } finally {
            bloqueado.toFile().setWritable(true);
        }
    }

    @Test
    void variasApkEscribiendoALaVezNoSePisan() throws Exception {
        int envios = 20;
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Path>> futures = IntStream.range(0, envios)
                    .mapToObj(i -> pool.submit(() ->
                            writer.write(new CountResult("APK-" + i, "conteo.csv", "linea-" + i + "\n", null))))
                    .toList();

            Set<Path> destinos = futures.stream().map(f -> {
                try {
                    return f.get(10, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }).collect(Collectors.toSet());

            assertThat(destinos).hasSize(envios);
            try (var listado = Files.list(upload)) {
                assertThat(listado.toList()).hasSize(envios);
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
