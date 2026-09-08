package com.rh.bpc.ciclicos.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CatalogCsvWriterTest {

    @TempDir
    Path tmp;

    @Test
    void escribeElCsvQueElPropioServicioSabeLeer() throws Exception {
        Path destino = tmp.resolve("sub/CatalogoItemsConteoCiclico.csv");
        int escritos = new CatalogCsvWriter().write(destino, List.of(
                new CatalogItem("100022", "7702502017991", "MEXSANA SPRAY", "FCO"),
                new CatalogItem("17708", "111", "DOS EAN", "CAJ"),
                new CatalogItem("17708", "222", "DOS EAN", "CAJ")));

        assertThat(escritos).isEqualTo(3);
        List<String> lineas = Files.readAllLines(destino, StandardCharsets.UTF_8);
        assertThat(lineas.get(0)).isEqualTo("Código Artículo;EAN;Nombre;Unidad de Medida");
        assertThat(lineas.get(1)).isEqualTo("100022;7702502017991;MEXSANA SPRAY;FCO");
        // El directorio intermedio se crea solo.
        assertThat(Files.isDirectory(tmp.resolve("sub"))).isTrue();
    }

    @Test
    void entrecomillaLoQueLleveElDelimitador() throws Exception {
        Path destino = tmp.resolve("c.csv");
        new CatalogCsvWriter().write(destino,
                List.of(new CatalogItem("1", "2", "NOMBRE; CON PUNTO Y COMA", "UN")));

        assertThat(Files.readAllLines(destino).get(1))
                .isEqualTo("1;2;\"NOMBRE; CON PUNTO Y COMA\";UN");
    }

    @Test
    void noDejaTemporalesSueltosTrasEscribir() {
        Path destino = tmp.resolve("c.csv");
        new CatalogCsvWriter().write(destino, List.of(new CatalogItem("1", "", "X", "")));
        assertThat(tmp.toFile().list()).containsExactly("c.csv");
    }
}
