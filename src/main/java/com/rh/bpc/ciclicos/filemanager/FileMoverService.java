package com.rh.bpc.ciclicos.filemanager;

import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.exceptions.ArchiveException;
import com.rh.bpc.ciclicos.util.FileNames;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Unica responsabilidad: mover archivos ya procesados fuera del directorio vigilado.
 *
 * <p>Reglas: nunca borrar, nunca sobrescribir (ante colision se agrega marca de tiempo)
 * y preferir el movimiento atomico; si origen y destino estan en volumenes distintos se
 * degrada a copiar + borrar el origen, que es la unica forma de "mover" entre sistemas
 * de archivos.</p>
 *
 * <p>La regla de no sobrescribir se sostiene reservando el nombre destino con
 * {@link Files#createFile(Path, java.nio.file.attribute.FileAttribute...)}, que es
 * atomico y solo puede ganarlo un unico hilo o proceso. Comprobar antes con
 * {@code Files.exists} y mover despues dejaria una ventana en la que dos workers eligen
 * el mismo nombre, y {@code ATOMIC_MOVE} reemplaza el destino en silencio.</p>
 */
@Service
public class FileMoverService implements FileArchiver {

    private static final Logger log = LoggerFactory.getLogger(FileMoverService.class);
    /** Tope de nombres alternativos probados ante colisiones consecutivas. */
    private static final int MAX_NAME_ATTEMPTS = 1000;

    private final CsvProperties properties;
    private final Clock clock;

    public FileMoverService(CsvProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public Path archiveProcessed(Path file) {
        Path target = move(file, properties.getProcessedPath());
        log.info("Archivo movido a historico file={} destino={}", file.getFileName(), target);
        return target;
    }

    @Override
    public Path archiveFailed(Path file, String reason) {
        Path target = move(file, properties.getFailedPath());
        log.warn("Archivo movido a cuarentena file={} destino={} motivo={}", file.getFileName(), target, reason);
        return target;
    }

    private Path move(Path source, Path targetDir) {
        try {
            Files.createDirectories(targetDir);
            Path target = reserveTarget(source, targetDir);
            try {
                return moveOnto(source, target);
            } catch (IOException | RuntimeException e) {
                // El destino reservado quedaria como archivo vacio si no se libera.
                deleteQuietly(target);
                throw e;
            }
        } catch (IOException e) {
            throw new ArchiveException("no se pudo mover " + source + " a " + targetDir + ": " + e.getMessage(), e);
        }
    }

    /**
     * Traslada el contenido al nombre ya reservado. {@code REPLACE_EXISTING} es seguro
     * aqui porque el destino es el marcador vacio que acaba de crear este mismo hilo.
     */
    private Path moveOnto(Path source, Path target) throws IOException {
        try {
            return Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            log.debug("Movimiento atomico no soportado entre volumenes, se copia y elimina el origen file={}",
                    source.getFileName());
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            Files.delete(source);
            return target;
        }
    }

    /**
     * Reserva un nombre libre en destino creandolo vacio. Si ya existe se prueba con una
     * marca de tiempo y, de persistir la colision, con un sufijo incremental.
     *
     * @throws ArchiveException si no se encuentra un nombre libre
     */
    private Path reserveTarget(Path source, Path targetDir) throws IOException {
        String fileName = source.getFileName().toString();
        String stamped = FileNames.withTimestamp(fileName, clock.instant(), clock.getZone());

        for (int attempt = 0; attempt <= MAX_NAME_ATTEMPTS; attempt++) {
            Path candidate = targetDir.resolve(candidateName(fileName, stamped, attempt));
            try {
                Files.createFile(candidate);
                return candidate;
            } catch (FileAlreadyExistsException e) {
                // Nombre tomado por otro worker o por una ejecucion previa: siguiente.
            }
        }
        throw new ArchiveException("no se encontro un nombre libre en " + targetDir + " para " + fileName,
                new IOException("colisiones agotadas tras " + MAX_NAME_ATTEMPTS + " intentos"));
    }

    private String candidateName(String fileName, String stamped, int attempt) {
        if (attempt == 0) {
            return fileName;
        }
        if (attempt == 1) {
            return stamped;
        }
        return FileNames.baseName(stamped) + "_" + (attempt - 1) + FileNames.extension(fileName);
    }

    private void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("No se pudo limpiar el marcador de destino path={} error={}", path, e.toString());
        }
    }
}
