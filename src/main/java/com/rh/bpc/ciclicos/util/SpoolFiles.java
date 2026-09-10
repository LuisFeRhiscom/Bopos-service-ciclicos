package com.rh.bpc.ciclicos.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Escrituras de los spool en disco. Sin estado. */
public final class SpoolFiles {

    private static final Logger log = LoggerFactory.getLogger(SpoolFiles.class);
    private static final String TEMP_SUFFIX = ".tmp";

    private SpoolFiles() {
    }

    /** Escribe en un temporal y lo mueve encima: nadie llega a leer un archivo a medias. */
    public static void writeAtomically(Path destino, String contenido) throws IOException {
        Path temp = destino.resolveSibling(destino.getFileName() + TEMP_SUFFIX);
        Files.writeString(temp, contenido, StandardCharsets.UTF_8);
        try {
            Files.move(temp, destino, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            // Algunos montajes de red no lo admiten. Se pierde la atomicidad del cambio de
            // nombre, no la del contenido: el temporal ya esta completo cuando se mueve.
            Files.move(temp, destino, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static void deleteQuietly(Path archivo) {
        try {
            Files.deleteIfExists(archivo);
        } catch (IOException e) {
            log.warn("No se pudo borrar del spool archivo={} error={}", archivo, e.toString());
        }
    }

    /**
     * Nombre de archivo derivado de un identificador. Los identificadores los genera el
     * servicio, pero acaban siendo nombres de archivo: se depuran igualmente para que
     * ninguna ruta relativa pueda escapar del spool.
     */
    public static String safeName(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("identificador vacio en el spool");
        }
        return id.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /**
     * Mueve un archivo a otro directorio sin pisar lo que ya haya alli.
     *
     * <p>{@code REPLACE_EXISTING} no sirve: dos conteos distintos con el mismo nombre
     * dejarian uno solo, y el que desaparece es justamente el que nadie va a echar de
     * menos hasta que cuadren el inventario.</p>
     *
     * @return la ruta final, o null si no se pudo mover
     */
    public static Path moveWithoutClobbering(Path origen, Path directorioDestino, int maxIntentos) {
        try {
            Files.createDirectories(directorioDestino);
            String nombre = origen.getFileName().toString();
            for (int intento = 0; intento <= maxIntentos; intento++) {
                String candidato = intento == 0 ? nombre
                        : FileNames.baseName(nombre) + "_" + intento + FileNames.extension(nombre);
                Path destino = directorioDestino.resolve(candidato);
                if (Files.exists(destino)) {
                    continue;
                }
                try {
                    return Files.move(origen, destino);
                } catch (java.nio.file.FileAlreadyExistsException e) {
                    // Otro hilo se adelanto con ese nombre: se prueba el siguiente.
                }
            }
            log.warn("No se encontro un nombre libre en {} para {}", directorioDestino, origen);
            return null;
        } catch (IOException | RuntimeException e) {
            log.warn("No se pudo apartar el archivo origen={} destino={} error={}",
                    origen, directorioDestino, e.toString());
            return null;
        }
    }
}
