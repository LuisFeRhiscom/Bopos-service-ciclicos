package com.rh.bpc.ciclicos.parser;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Selecciona el parser adecuado para un archivo. Es el punto donde entran formatos
 * futuros (TXT, XML) sin tocar el orquestador: basta con publicar otro bean
 * {@link FileParser}.
 */
@Component
public class ParserRegistry {

    private final List<FileParser> parsers;

    public ParserRegistry(List<FileParser> parsers) {
        this.parsers = List.copyOf(parsers);
    }

    public Optional<FileParser> find(Path file) {
        return parsers.stream().filter(parser -> parser.supports(file)).findFirst();
    }

    public List<String> supportedFormats() {
        return parsers.stream().map(FileParser::format).toList();
    }
}
