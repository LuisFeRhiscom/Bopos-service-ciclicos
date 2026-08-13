package com.rh.bpc.ciclicos.filemanager;

import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.dto.CountResult;
import com.rh.bpc.ciclicos.exceptions.UploadException;
import com.rh.bpc.ciclicos.util.FileNames;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Escribe en el directorio de salida el CSV que devuelve una APK.
 *
 * <p>El contenido se vuelca primero en un archivo temporal oculto y solo cuando esta
 * completo aparece con su nombre definitivo. El operador puede abrir el explorador en
 * cualquier momento para subir el archivo: un CSV a medio escribir llegaria a BoposSuite
 * como un conteo incompleto sin ningun error de por medio.</p>
 *
 * <p>La publicacion se hace con {@link Files#createLink}, que crea el nombre definitivo
 * apuntando al contenido ya escrito en un solo paso atomico y falla si el nombre esta
 * tomado. Es la unica operacion que da las dos garantias a la vez. El renombrado no sirve:
 * {@link StandardCopyOption#ATOMIC_MOVE} reemplaza el destino en silencio aunque no se pida
 * {@code REPLACE_EXISTING}, porque por debajo es {@code rename(2)}.</p>
 *
 * <p>Los sistemas de archivos que no admiten enlaces (algunos montajes de red) usan la
 * alternativa de reservar el nombre con {@link Files#createFile} y renombrar encima. Ahi el
 * nombre definitivo si existe vacio durante un instante, pero acotado a dos operaciones de
 * metadatos, no a lo que tarde la escritura del contenido.</p>
 *
 * <p>No se usa {@link Files#createTempFile}: en POSIX crea con permisos {@code 600}, y el
 * archivo resultante quedaria ilegible para el operador si el servicio corre bajo otro
 * usuario del sistema, que es justo lo que propone el despliegue con systemd.</p>
 */
@Service
public class UploadFileWriter implements UploadWriter {

    private static final Logger log = LoggerFactory.getLogger(UploadFileWriter.class);
    private static final String CSV_EXTENSION = ".csv";
    private static final String DEFAULT_NAME = "conteo.csv";
    private static final String TEMP_PREFIX = ".parcial-";
    private static final String TEMP_SUFFIX = ".tmp";
    /** Tope de nombres alternativos probados ante colisiones consecutivas. */
    private static final int MAX_NAME_ATTEMPTS = 1000;

    private final CsvProperties properties;
    private final Clock clock;
    /** Distingue los temporales de envios simultaneos dentro de este proceso. */
    private final AtomicLong tempSequence = new AtomicLong();

    public UploadFileWriter(CsvProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public Path write(CountResult result) {
        Path targetDir = properties.getUploadPath();
        String fileName = targetName(result.fileName());

        try {
            Files.createDirectories(targetDir);
            Path temp = writeToTempFile(result.content(), fileName, targetDir);
            Path target;
            try {
                target = publish(temp, fileName, targetDir);
            } finally {
                // Tras un enlace exitoso el temporal sobra; tras un fallo, tampoco sirve.
                deleteQuietly(temp);
            }
            log.info("Conteo recibido escrito para subir a BoposSuite clientId={} destino={} bytes={}",
                    result.clientId(), target, result.content().length());
            return target;
        } catch (IOException e) {
            throw new UploadException("no se pudo escribir " + fileName + " en " + targetDir + ": " + e.getMessage(), e);
        }
    }

    /**
     * Vuelca el contenido en un temporal del mismo directorio. Compartir directorio con el
     * destino garantiza el mismo sistema de archivos, requisito tanto del enlace como del
     * renombrado atomico.
     */
    private Path writeToTempFile(String content, String fileName, Path targetDir) throws IOException {
        Charset charset = Charset.forName(properties.getFormat().getCharset());

        for (int attempt = 0; attempt <= MAX_NAME_ATTEMPTS; attempt++) {
            Path temp = targetDir.resolve(TEMP_PREFIX + tempSequence.incrementAndGet() + "-" + fileName + TEMP_SUFFIX);
            try {
                Files.writeString(temp, content, charset, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                return temp;
            } catch (FileAlreadyExistsException e) {
                // Temporal huerfano de una ejecucion anterior: se prueba con el siguiente.
            } catch (IOException | RuntimeException e) {
                deleteQuietly(temp);
                throw e;
            }
        }
        throw new UploadException("no se encontro un nombre libre para el temporal en " + targetDir,
                new IOException("colisiones agotadas tras " + MAX_NAME_ATTEMPTS + " intentos"));
    }

    /** Da al contenido ya escrito su nombre definitivo, sin pisar ningun envio anterior. */
    private Path publish(Path temp, String fileName, Path targetDir) throws IOException {
        boolean linksSupported = true;

        for (int attempt = 0; attempt <= MAX_NAME_ATTEMPTS; attempt++) {
            Path candidate = targetDir.resolve(candidateName(fileName, attempt));

            if (linksSupported) {
                try {
                    return Files.createLink(candidate, temp);
                } catch (FileAlreadyExistsException e) {
                    continue;
                } catch (UnsupportedOperationException | IOException e) {
                    log.debug("El directorio de salida no admite enlaces, se reserva y renombra error={}", e.toString());
                    linksSupported = false;
                }
            }

            try {
                Files.createFile(candidate);
            } catch (FileAlreadyExistsException e) {
                continue;
            }
            try {
                // REPLACE_EXISTING es seguro: el destino es el marcador vacio que acaba de
                // reservar este mismo hilo.
                return Files.move(temp, candidate,
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException | RuntimeException e) {
                deleteQuietly(candidate);
                throw e;
            }
        }
        throw new UploadException("no se encontro un nombre libre en " + targetDir + " para " + fileName,
                new IOException("colisiones agotadas tras " + MAX_NAME_ATTEMPTS + " intentos"));
    }

    /** Nombre depurado, con extension .csv garantizada y marca de tiempo. */
    private String targetName(String proposed) {
        String safe = FileNames.withExtension(FileNames.sanitize(proposed, DEFAULT_NAME), CSV_EXTENSION);
        return FileNames.withTimestamp(safe, clock.instant(), clock.getZone());
    }

    private String candidateName(String fileName, int attempt) {
        return attempt == 0 ? fileName
                : FileNames.baseName(fileName) + "_" + attempt + FileNames.extension(fileName);
    }

    private void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("No se pudo limpiar el archivo temporal path={} error={}", path, e.toString());
        }
    }
}
