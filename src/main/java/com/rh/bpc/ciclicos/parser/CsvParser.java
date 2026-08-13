package com.rh.bpc.ciclicos.parser;

import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.exceptions.CsvParseException;
import com.rh.bpc.ciclicos.models.ParsedFile;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.commons.csv.QuoteMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Unica responsabilidad: leer un CSV y devolverlo como filas neutras.
 *
 * <p>No conoce JSON, ni WebSocket, ni el movimiento de archivos.</p>
 */
@Component
public class CsvParser implements FileParser {

    private static final Logger log = LoggerFactory.getLogger(CsvParser.class);
    private static final String FORMAT = "CSV";
    /** Marca BOM que Excel antepone en los CSV UTF-8. */
    private static final char BOM = '\uFEFF';

    private final CsvProperties properties;

    public CsvParser(CsvProperties properties) {
        this.properties = properties;
    }

    @Override
    public String format() {
        return FORMAT;
    }

    @Override
    public boolean supports(Path file) {
        String name = file.getFileName().toString().toLowerCase();
        return name.endsWith(".csv");
    }

    @Override
    public ParsedFile parse(Path file) {
        CsvProperties.Format cfg = properties.getFormat();
        Charset charset = resolveCharset(cfg.getCharset());
        MessageDigest digest = newDigest();

        // La huella se calcula sobre los bytes que se van leyendo: no obliga a un segundo
        // recorrido del archivo.
        try (InputStream input = Files.newInputStream(file);
             DigestInputStream digested = new DigestInputStream(input, digest);
             Reader reader = new BufferedReader(new InputStreamReader(digested, charset));
             CSVParser parser = buildFormat(cfg).parse(reader)) {

            // Columnas efectivas: la cabecera declarada, o posicionales si no hay cabecera.
            List<String> columns = new ArrayList<>(resolveColumns(parser, cfg));
            List<Map<String, String>> rows = readRows(parser, columns, cfg, file);

            if (rows.isEmpty()) {
                throw new CsvParseException("archivo sin registros: " + file.getFileName());
            }
            log.debug("CSV parseado file={} columnas={} filas={}", file.getFileName(), columns.size(), rows.size());
            return new ParsedFile(file, FORMAT, columns, rows, HexFormat.of().formatHex(digest.digest()));

        } catch (CsvParseException e) {
            throw e;
        } catch (IOException | IllegalArgumentException | IllegalStateException e) {
            throw new CsvParseException("no se pudo parsear el CSV " + file.getFileName() + ": " + e.getMessage(), e);
        }
    }

    private CSVFormat buildFormat(CsvProperties.Format cfg) {
        CSVFormat.Builder builder = CSVFormat.DEFAULT.builder()
                .setDelimiter(cfg.getDelimiter())
                .setQuote(cfg.getQuote())
                .setQuoteMode(QuoteMode.MINIMAL)
                .setIgnoreSurroundingSpaces(cfg.isTrimValues())
                .setIgnoreEmptyLines(cfg.isSkipEmptyLines())
                .setTrim(cfg.isTrimValues())
                .setAllowMissingColumnNames(true);
        if (cfg.isHeader()) {
            builder.setHeader().setSkipHeaderRecord(true);
        }
        return builder.get();
    }

    private List<String> resolveColumns(CSVParser parser, CsvProperties.Format cfg) {
        if (!cfg.isHeader()) {
            return List.of();
        }
        List<String> headers = parser.getHeaderNames();
        if (headers.isEmpty()) {
            throw new CsvParseException("el archivo no tiene cabecera y csv.format.header=true");
        }
        List<String> normalized = new ArrayList<>(headers.size());
        for (int i = 0; i < headers.size(); i++) {
            String header = stripBom(headers.get(i));
            normalized.add(header.isBlank() ? "column_" + (i + 1) : header);
        }
        return normalized;
    }

    /** Consume las filas; {@code columns} se completa con nombres posicionales si venia vacia. */
    private List<Map<String, String>> readRows(CSVParser parser, List<String> columns,
                                               CsvProperties.Format cfg, Path file) {
        List<Map<String, String>> rows = new ArrayList<>();

        for (CSVRecord record : parser) {
            if (cfg.isSkipEmptyLines() && isBlank(record)) {
                continue;
            }
            if (cfg.getMaxRows() > 0 && rows.size() >= cfg.getMaxRows()) {
                // Se corta al superar el tope, sin haber construido el resto en memoria.
                throw new CsvParseException("el archivo supera las " + cfg.getMaxRows()
                        + " filas admitidas (csv.format.max-rows): " + file.getFileName());
            }
            if (columns.isEmpty()) {
                columns.addAll(positionalColumns(record.size()));
            }
            if (record.size() != columns.size()) {
                String detail = "fila %d con %d columnas, se esperaban %d"
                        .formatted(record.getRecordNumber(), record.size(), columns.size());
                if (cfg.isFailOnMalformedRow()) {
                    throw new CsvParseException(detail + " en " + file.getFileName());
                }
                log.warn("Fila irregular tolerada file={} {}", file.getFileName(), detail);
            }
            rows.add(toRow(record, columns, cfg));
        }
        return rows;
    }

    private Map<String, String> toRow(CSVRecord record, List<String> columns, CsvProperties.Format cfg) {
        Map<String, String> row = new LinkedHashMap<>();
        for (int i = 0; i < columns.size(); i++) {
            String value = i < record.size() ? record.get(i) : "";
            row.put(columns.get(i), cfg.isTrimValues() ? value.trim() : value);
        }
        // Columnas extra sin nombre: se preservan en vez de descartarse silenciosamente.
        for (int i = columns.size(); i < record.size(); i++) {
            row.put("column_" + (i + 1), record.get(i));
        }
        return row;
    }

    private List<String> positionalColumns(int size) {
        List<String> columns = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            columns.add("column_" + (i + 1));
        }
        return columns;
    }

    private boolean isBlank(CSVRecord record) {
        for (String value : record) {
            if (value != null && !value.isBlank()) {
                return false;
            }
        }
        return true;
    }

    private String stripBom(String value) {
        return !value.isEmpty() && value.charAt(0) == BOM ? value.substring(1) : value;
    }

    /** SHA-256 forma parte de toda JVM; su ausencia seria un entorno roto. */
    private MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("la JVM no provee SHA-256", e);
        }
    }

    private Charset resolveCharset(String name) {
        try {
            return Charset.forName(name);
        } catch (IllegalArgumentException e) {
            throw new CsvParseException("charset invalido en csv.format.charset: " + name, e);
        }
    }
}
