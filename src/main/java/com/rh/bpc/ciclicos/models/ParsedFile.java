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
 * @param delimiter   separador con el que se leyo el archivo, o {@code 0} si el formato no
 *                    tiene ninguno. Viaja hasta la APK porque el conteo se devuelve con el
 *                    mismo separador con el que entro: BoposSuite empareja el archivo
 *                    importado con el que exporto
 */
public record ParsedFile(Path source, String format, List<String> columns, List<Map<String, String>> rows,
                         String contentHash, char delimiter) {

    public ParsedFile {
        columns = List.copyOf(columns);
        rows = List.copyOf(rows);
    }

    /** Variante sin separador conocido, para formatos que no lo tienen. */
    public ParsedFile(Path source, String format, List<String> columns, List<Map<String, String>> rows,
                      String contentHash) {
        this(source, format, columns, rows, contentHash, (char) 0);
    }

    /** Variante sin huella de contenido: el {@code messageId} sera aleatorio. */
    public ParsedFile(Path source, String format, List<String> columns, List<Map<String, String>> rows) {
        this(source, format, columns, rows, null);
    }

    /** El separador como texto, o null si no hay ninguno. */
    public String delimiterAsText() {
        return delimiter == 0 ? null : String.valueOf(delimiter);
    }

    public String fileName() {
        return source.getFileName().toString();
    }

    public int rowCount() {
        return rows.size();
    }
}
