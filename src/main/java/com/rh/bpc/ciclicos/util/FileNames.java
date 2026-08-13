package com.rh.bpc.ciclicos.util;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/** Utilidades de nombres de archivo. Sin estado. */
public final class FileNames {

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");
    /** Longitud maxima del nombre propuesto por un cliente, antes de añadirle la marca de tiempo. */
    private static final int MAX_BASE_LENGTH = 120;

    private FileNames() {
    }

    public static String baseName(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot <= 0 ? fileName : fileName.substring(0, dot);
    }

    public static String extension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot <= 0 ? "" : fileName.substring(dot);
    }

    /**
     * Nombre con marca de tiempo, usado cuando el destino ya contiene un archivo con el
     * mismo nombre. Preserva la extension original.
     *
     * <p>La zona es explicita para que el nombre generado no dependa de la configuracion
     * del servidor donde corra el demonio.</p>
     */
    public static String withTimestamp(String fileName, Instant instant, ZoneId zone) {
        return baseName(fileName) + "_" + STAMP.format(instant.atZone(zone)) + extension(fileName);
    }

    /**
     * Depura un nombre de archivo propuesto por un cliente externo.
     *
     * <p>Descarta cualquier componente de ruta y los caracteres que el sistema de archivos
     * rechaza o interpreta. Una APK no puede, por tanto, escribir fuera del directorio de
     * salida enviando algo como {@code ../../etc/passwd}.</p>
     *
     * @param fallback nombre a usar si lo recibido no deja nada aprovechable
     */
    public static String sanitize(String fileName, String fallback) {
        if (fileName == null || fileName.isBlank()) {
            return fallback;
        }
        String name = fileName.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replaceAll("[\\p{Cntrl}<>:\"|?*]", "_").trim();
        if (name.isBlank() || ".".equals(name) || "..".equals(name)) {
            return fallback;
        }
        return truncate(name);
    }

    /**
     * Acota la longitud del nombre dejando sitio para la marca de tiempo, el sufijo de
     * colision y el prefijo del archivo temporal. Los sistemas de archivos habituales
     * rechazan nombres de mas de 255 bytes, y el error llegaria en mitad de la escritura.
     */
    private static String truncate(String name) {
        if (name.length() <= MAX_BASE_LENGTH) {
            return name;
        }
        String extension = extension(name);
        return baseName(name).substring(0, MAX_BASE_LENGTH - extension.length()) + extension;
    }

    /** Garantiza que el nombre termine en la extension indicada (con punto). */
    public static String withExtension(String fileName, String extensionWithDot) {
        return extension(fileName).equalsIgnoreCase(extensionWithDot) ? fileName : fileName + extensionWithDot;
    }

    public static boolean hasExtension(Path path, String extensionWithoutDot) {
        String name = path.getFileName().toString();
        return extension(name).equalsIgnoreCase("." + extensionWithoutDot);
    }
}
