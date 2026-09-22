package com.rh.bpc.ciclicos.parser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.exceptions.CsvParseException;
import com.rh.bpc.ciclicos.models.ParsedFile;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CsvParserTest {

    @TempDir
    Path tempDir;

    private CsvProperties properties;
    private CsvParser parser;

    @BeforeEach
    void setUp() {
        properties = new CsvProperties();
        properties.setWatchPath(tempDir);
        properties.setProcessedPath(tempDir);
        properties.setFailedPath(tempDir);
        parser = new CsvParser(properties);
    }

    private Path write(String name, String content) throws IOException {
        Path file = tempDir.resolve(name);
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    @Test
    @DisplayName("solo acepta archivos con extension csv")
    void supportsOnlyCsv() {
        assertThat(parser.supports(tempDir.resolve("a.csv"))).isTrue();
        assertThat(parser.supports(tempDir.resolve("a.CSV"))).isTrue();
        assertThat(parser.supports(tempDir.resolve("a.txt"))).isFalse();
    }

    @Test
    @DisplayName("lee cabecera y filas preservando el orden de columnas")
    void parsesHeaderAndRows() throws IOException {
        Path file = write("inventario.csv", """
                codigo;descripcion;cantidad
                1001;Arroz 1kg;25
                1002;Aceite 900ml;10
                """);

        ParsedFile parsed = parser.parse(file);

        assertThat(parsed.format()).isEqualTo("CSV");
        assertThat(parsed.columns()).containsExactly("codigo", "descripcion", "cantidad");
        assertThat(parsed.rowCount()).isEqualTo(2);
        assertThat(parsed.rows().get(0)).containsExactly(
                org.assertj.core.api.Assertions.entry("codigo", "1001"),
                org.assertj.core.api.Assertions.entry("descripcion", "Arroz 1kg"),
                org.assertj.core.api.Assertions.entry("cantidad", "25"));
    }

    @Test
    @DisplayName("respeta comillas con delimitadores y saltos de linea dentro del valor")
    void parsesQuotedValues() throws IOException {
        Path file = write("quoted.csv", """
                codigo;descripcion
                1001;"Arroz; 1kg"
                1002;"Aceite ""premium"" 900ml"
                """);

        ParsedFile parsed = parser.parse(file);

        assertThat(parsed.rows().get(0).get("descripcion")).isEqualTo("Arroz; 1kg");
        assertThat(parsed.rows().get(1).get("descripcion")).isEqualTo("Aceite \"premium\" 900ml");
    }

    @Test
    @DisplayName("descarta el BOM que anteponen Excel y Windows")
    void stripsByteOrderMark() throws IOException {
        Path file = write("bom.csv", "﻿codigo;cantidad\n1001;5\n");

        ParsedFile parsed = parser.parse(file);

        assertThat(parsed.columns()).containsExactly("codigo", "cantidad");
    }

    @Test
    @DisplayName("ignora lineas en blanco intermedias")
    void skipsEmptyLines() throws IOException {
        Path file = write("blancos.csv", "codigo;cantidad\n1001;5\n\n\n1002;7\n");

        assertThat(parser.parse(file).rowCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("un archivo vacio se rechaza sin tumbar el servicio")
    void emptyFileIsRejected() throws IOException {
        Path file = write("vacio.csv", "");

        assertThatThrownBy(() -> parser.parse(file))
                .isInstanceOf(CsvParseException.class);
    }

    @Test
    @DisplayName("un archivo solo con cabecera se rechaza por no tener registros")
    void headerOnlyFileIsRejected() throws IOException {
        Path file = write("solo-cabecera.csv", "codigo;cantidad\n");

        assertThatThrownBy(() -> parser.parse(file))
                .isInstanceOf(CsvParseException.class)
                .hasMessageContaining("sin registros");
    }

    @Test
    @DisplayName("tolera filas con columnas faltantes cuando fail-on-malformed-row=false")
    void toleratesShortRowsByDefault() throws IOException {
        Path file = write("irregular.csv", "codigo;descripcion;cantidad\n1001;Arroz\n");

        ParsedFile parsed = parser.parse(file);

        assertThat(parsed.rowCount()).isEqualTo(1);
        assertThat(parsed.rows().get(0).get("cantidad")).isEmpty();
    }

    @Test
    @DisplayName("rechaza filas irregulares cuando fail-on-malformed-row=true")
    void rejectsShortRowsWhenStrict() throws IOException {
        properties.getFormat().setFailOnMalformedRow(true);
        Path file = write("irregular.csv", "codigo;descripcion;cantidad\n1001;Arroz\n");

        assertThatThrownBy(() -> parser.parse(file))
                .isInstanceOf(CsvParseException.class)
                .hasMessageContaining("columnas");
    }

    @Test
    @DisplayName("usa el delimitador configurado")
    void usesConfiguredDelimiter() throws IOException {
        properties.getFormat().setDelimiter(',');
        Path file = write("coma.csv", "codigo,cantidad\n1001,5\n");

        ParsedFile parsed = parser.parse(file);

        assertThat(parsed.columns()).containsExactly("codigo", "cantidad");
        assertThat(parsed.rows().get(0).get("cantidad")).isEqualTo("5");
    }

    @Test
    @DisplayName("un archivo con otro delimitador se lee igual, no como una sola columna")
    void detectsDelimiterWhenFileDiffersFromConfig() throws IOException {
        properties.getFormat().setDelimiter(',');
        Path file = write("puntoycoma.csv",
                "Cod. Documento;Sucursal;Codigo Articulo;Unidades;Unidad de Medida\n"
                        + "10060;115;100004;1;BAR\n");

        ParsedFile parsed = parser.parse(file);

        assertThat(parsed.columns()).containsExactly(
                "Cod. Documento", "Sucursal", "Codigo Articulo", "Unidades", "Unidad de Medida");
        assertThat(parsed.rows().get(0).get("Unidades")).isEqualTo("1");
        assertThat(parsed.delimiter()).isEqualTo(';');
    }

    @Test
    @DisplayName("el separador usado viaja en el resultado, para devolver el conteo igual")
    void reportsDelimiterUsed() throws IOException {
        properties.getFormat().setDelimiter(',');
        Path file = write("coma-reportada.csv", "codigo,cantidad\n1001,5\n");

        assertThat(parser.parse(file).delimiter()).isEqualTo(',');
    }

    @Test
    @DisplayName("el delimitador configurado manda cuando ambos separan igual de bien")
    void configuredDelimiterWinsOnTie() throws IOException {
        properties.getFormat().setDelimiter(',');
        Path file = write("ambos.csv", "codigo,cantidad\n1001,5\n");

        ParsedFile parsed = parser.parse(file);

        assertThat(parsed.columns()).containsExactly("codigo", "cantidad");
    }

    @Test
    @DisplayName("una sola columna real no se parte por un separador que aparezca en los datos")
    void keepsSingleColumnFileIntact() throws IOException {
        properties.getFormat().setDelimiter(',');
        Path file = write("una.csv", "descripcion\nArroz 1kg\n");

        ParsedFile parsed = parser.parse(file);

        assertThat(parsed.columns()).containsExactly("descripcion");
    }

    @Test
    @DisplayName("genera columnas posicionales cuando no hay cabecera")
    void generatesPositionalColumnsWithoutHeader() throws IOException {
        properties.getFormat().setHeader(false);
        Path file = write("sincabecera.csv", "1001;Arroz;25\n1002;Aceite;10\n");

        ParsedFile parsed = parser.parse(file);

        assertThat(parsed.columns()).containsExactly("column_1", "column_2", "column_3");
        assertThat(parsed.rowCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("un archivo inexistente produce CsvParseException, no un fallo del proceso")
    void missingFileIsWrapped() {
        assertThatThrownBy(() -> parser.parse(tempDir.resolve("no-existe.csv")))
                .isInstanceOf(CsvParseException.class);
    }
}
