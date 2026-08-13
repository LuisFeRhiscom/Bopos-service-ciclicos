package com.rh.bpc.ciclicos.watcher;

import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.exceptions.FileNotStableException;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Determina si un archivo termino de copiarse.
 *
 * <p>El WatchService notifica {@code ENTRY_CREATE} en cuanto se crea el inodo, mucho
 * antes de que el contenido este completo. Leer en ese momento produce CSV truncados,
 * por eso se exige:</p>
 * <ol>
 *   <li>tamano y fecha de modificacion estables durante N comprobaciones consecutivas;</li>
 *   <li>que el archivo no este vacio;</li>
 *   <li>opcionalmente, poder tomar un lock exclusivo (en Windows falla mientras el
 *       proceso escritor lo mantiene abierto).</li>
 * </ol>
 */
@Component
public class FileStabilityChecker {

    private static final Logger log = LoggerFactory.getLogger(FileStabilityChecker.class);

    private final CsvProperties properties;

    public FileStabilityChecker(CsvProperties properties) {
        this.properties = properties;
    }

    /**
     * Espera a que el archivo se estabilice.
     *
     * @throws FileNotStableException si expira el tiempo maximo o el archivo desaparece
     * @throws InterruptedException   si el hilo se interrumpe durante la espera
     */
    public void awaitStable(Path file) throws InterruptedException {
        CsvProperties.Stability cfg = properties.getStability();
        long deadline = System.currentTimeMillis() + cfg.getTimeoutMs();

        long previousSize = -1;
        long previousModified = -1;
        int stableRounds = 0;

        while (System.currentTimeMillis() < deadline) {
            long size;
            long modified;
            try {
                size = Files.size(file);
                modified = Files.getLastModifiedTime(file).toMillis();
            } catch (NoSuchFileException e) {
                throw new FileNotStableException("el archivo desaparecio antes de procesarse: " + file);
            } catch (IOException e) {
                throw new FileNotStableException("no se pudo inspeccionar " + file + ": " + e.getMessage());
            }

            boolean unchanged = size == previousSize && modified == previousModified;
            stableRounds = unchanged ? stableRounds + 1 : 0;
            previousSize = size;
            previousModified = modified;

            if (stableRounds >= cfg.getChecks()) {
                if (size == 0) {
                    // Estable y vacio: no tiene sentido esperar al timeout, es un archivo invalido.
                    throw new FileNotStableException("el archivo esta vacio: " + file.getFileName());
                }
                if (!cfg.isLockCheck() || probeLock(file) != LockState.LOCKED) {
                    log.debug("Archivo estable file={} bytes={}", file.getFileName(), size);
                    return;
                }
            }
            Thread.sleep(cfg.getIntervalMs());
        }
        throw new FileNotStableException(
                "el archivo seguia cambiando tras " + cfg.getTimeoutMs() + "ms: " + file.getFileName());
    }

    enum LockState {
        /** Se obtuvo el lock: nadie mas escribe el archivo. */
        FREE,
        /** Otro proceso mantiene el archivo abierto para escritura. */
        LOCKED,
        /** El sistema de archivos no soporta locks; manda la estabilidad de tamano. */
        UNSUPPORTED
    }

    /** Intenta tomar un lock exclusivo para descartar que el archivo siga escribiendose. */
    LockState probeLock(Path file) {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            FileLock lock = channel.tryLock();
            if (lock == null) {
                return LockState.LOCKED;
            }
            lock.release();
            return LockState.FREE;
        } catch (OverlappingFileLockException e) {
            return LockState.LOCKED;
        } catch (IOException e) {
            // Windows devuelve "used by another process" mientras el escritor tiene el
            // archivo abierto; el resto de errores suelen ser sistemas de archivos que no
            // implementan locks (NFS, algunos volumenes de contenedor), donde bloquear el
            // pipeline seria peor que confiar en la estabilidad de tamano.
            String detail = String.valueOf(e.getMessage()).toLowerCase();
            if (detail.contains("another process") || detail.contains("being used")) {
                return LockState.LOCKED;
            }
            log.debug("Lock no soportado file={} error={}", file.getFileName(), e.toString());
            return LockState.UNSUPPORTED;
        }
    }
}
