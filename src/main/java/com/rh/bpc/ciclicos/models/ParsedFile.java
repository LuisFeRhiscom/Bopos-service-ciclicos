package com.rh.bpc.ciclicos.models;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Resultado neutro de la lectura de un archivo de entrada, independiente del formato
 * de origen (CSV hoy; TXT o XML manana implementan el mismo puerto {@code FileParser}).
 *
 * @param source      ruta del archivo leido
 * @param format      identificador del formato de origen, por ejemplo {@code CSV}
 * @param columns     nombres de columna en su orden original
 * @param rows        filas como mapa columna -> valor, preservando el orden de columnas
 * @param contentHash huella del contenido leido, o null si el parser no la calcula. Sirve
 *                    para que dos lecturas del mismo archivo produzcan el mismo
 *                    {@code messageId} y la APK pueda descartar un duplicado
 */
public record ParsedFile(Path source, String format, List<String> columns, List<Map<String, String>> rows,
                         String contentHash) {

    public ParsedFile {
        columns = List.copyOf(columns);
        rows = List.copyOf(rows);
    }

    /** Variante sin huella de contenido: el {@code messageId} sera aleatorio. */
    public ParsedFile(Path source, String format, List<String> columns, List<Map<String, String>> rows) {
        this(source, format, columns, rows, null);
    }

    public String fileName() {
        return source.getFileName().toString();
    }

    public int rowCount() {
        return rows.size();
    }
}
