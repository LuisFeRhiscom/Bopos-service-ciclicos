package com.rh.bpc.ciclicos.parser;

import com.rh.bpc.ciclicos.models.ParsedFile;
import java.nio.file.Path;

/**
 * Puerto de lectura y parseo. Un formato nuevo (TXT, XML, JSON) se agrega implementando
 * esta interfaz y registrando el bean: ni el orquestador ni el transporte cambian.
 */
public interface FileParser {

    /** Identificador del formato, por ejemplo {@code CSV}. */
    String format();

    /** True si este parser puede procesar el archivo indicado. */
    boolean supports(Path file);

    /**
     * Lee el archivo y devuelve su representacion neutra.
     *
     * @throws com.rh.bpc.ciclicos.exceptions.CsvParseException si el contenido es invalido
     */
    ParsedFile parse(Path file);
}
