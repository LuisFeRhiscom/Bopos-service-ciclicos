package com.rh.bpc.ciclicos.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SpoolFilesTest {

    @TempDir
    Path tmp;

    @Test
    void apartarNoPisaUnArchivoQueYaEstaEnElDestino() throws Exception {
        // Dos conteos distintos pueden llamarse igual: el que ya estaba no puede desaparecer.
        Path destino = tmp.resolve("procesados");
        Files.createDirectories(destino);
        Files.writeString(destino.resolve("conteo.csv"), "el de ayer");
        Path origen = tmp.resolve("conteo.csv");
        Files.writeString(origen, "el de hoy");

        Path movido = SpoolFiles.moveWithoutClobbering(origen, destino, 10);

        assertThat(movido).isEqualTo(destino.resolve("conteo_1.csv"));
        assertThat(Files.readString(destino.resolve("conteo.csv"))).isEqualTo("el de ayer");
        assertThat(Files.readString(movido)).isEqualTo("el de hoy");
    }

    @Test
    void apartarCreaElDirectorioSiNoExiste() throws Exception {
        Path origen = tmp.resolve("conteo.csv");
        Files.writeString(origen, "contenido");

        Path movido = SpoolFiles.moveWithoutClobbering(origen, tmp.resolve("nuevo"), 10);

        assertThat(movido).isEqualTo(tmp.resolve("nuevo/conteo.csv"));
        assertThat(Files.exists(origen)).isFalse();
    }

    @Test
    void apartarDevuelveNullSiNoHaySitio() throws Exception {
        Path destino = tmp.resolve("procesados");
        Files.createDirectories(destino);
        Files.writeString(destino.resolve("conteo.csv"), "ocupado");
        Files.writeString(destino.resolve("conteo_1.csv"), "ocupado");
        Path origen = tmp.resolve("conteo.csv");
        Files.writeString(origen, "el de hoy");

        assertThat(SpoolFiles.moveWithoutClobbering(origen, destino, 1)).isNull();
        // El origen sigue donde estaba: no se pierde nada por no encontrar nombre.
        assertThat(Files.exists(origen)).isTrue();
    }

    @Test
    void escribirNoDejaTemporalesSueltos() throws Exception {
        Path destino = tmp.resolve("dato.json");

        SpoolFiles.writeAtomically(destino, "{\"a\":1}");
        SpoolFiles.writeAtomically(destino, "{\"a\":2}");

        assertThat(Files.readString(destino)).isEqualTo("{\"a\":2}");
        try (var archivos = Files.list(tmp)) {
            assertThat(archivos.map(p -> p.getFileName().toString())).containsExactly("dato.json");
        }
    }

    @Test
    void unIdentificadorConRutaNoEscapaDelSpool() {
        assertThat(SpoolFiles.safeName("../../etc/passwd")).isEqualTo(".._.._etc_passwd");
    }
}
