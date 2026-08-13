package com.rh.bpc.ciclicos.watcher;

import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.models.IntakeTask;
import java.io.IOException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.context.SmartLifecycle;

/**
 * Monitor del directorio de entrada basado en la API nativa de Java NIO
 * ({@link WatchService}). Es el mecanismo primario de deteccion: en Linux se apoya en
 * inotify y en Windows en ReadDirectoryChangesW, sin polling.
 *
 * <p>Unica responsabilidad: traducir eventos del sistema de archivos en tareas
 * encoladas. No lee, no parsea y no envia.</p>
 *
 * <p>Limitaciones asumidas y compensadas por {@link DirectorySweeper}: la
 * implementacion de macOS es de polling interno, los montajes de red (NFS/SMB) no
 * generan eventos, y una rafaga puede desbordar la cola del sistema operativo
 * ({@code OVERFLOW}).</p>
 */
@Component
@ConditionalOnProperty(prefix = "csv", name = "watch-service-enabled", havingValue = "true", matchIfMissing = true)
public class CsvWatcherService implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(CsvWatcherService.class);
    private static final long POLL_TIMEOUT_MS = 1000;

    private final CsvProperties properties;
    private final FileIntakeQueue intakeQueue;
    private final AtomicBoolean running = new AtomicBoolean(false);

    private WatchService watchService;
    private Thread watchThread;

    public CsvWatcherService(CsvProperties properties, FileIntakeQueue intakeQueue) {
        this.properties = properties;
        this.intakeQueue = intakeQueue;
    }

    @Override
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        Path watchPath = properties.getWatchPath().toAbsolutePath().normalize();
        try {
            watchService = FileSystems.getDefault().newWatchService();
            watchPath.register(watchService,
                    StandardWatchEventKinds.ENTRY_CREATE,
                    StandardWatchEventKinds.ENTRY_MODIFY);
        } catch (IOException e) {
            running.set(false);
            // Sin WatchService el servicio sigue vivo: el barrido de reconciliacion
            // cubre la deteccion, degradado pero funcional.
            log.error("No se pudo registrar el WatchService sobre {}: {}. Se opera solo con barrido periodico",
                    watchPath, e.getMessage(), e);
            return;
        }
        watchThread = new Thread(this::watchLoop, "csv-watcher");
        watchThread.setDaemon(true);
        watchThread.start();
        log.info("Monitor de directorio iniciado path={} patrones={}", watchPath, properties.getFilePatterns());
    }

    private void watchLoop() {
        while (running.get()) {
            WatchKey key;
            try {
                key = watchService.poll(POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (ClosedWatchServiceException e) {
                return;
            }
            if (key == null) {
                continue;
            }
            try {
                processKey(key);
            } catch (RuntimeException e) {
                // Ningun evento defectuoso puede matar el hilo de monitoreo.
                log.error("Error procesando eventos del watcher error={}", e.toString(), e);
            } finally {
                if (!key.reset()) {
                    log.error("El directorio monitoreado dejo de ser accesible, se detiene el WatchService");
                    running.set(false);
                }
            }
        }
    }

    private void processKey(WatchKey key) {
        Path directory = (Path) key.watchable();
        for (WatchEvent<?> event : key.pollEvents()) {
            if (event.kind() == StandardWatchEventKinds.OVERFLOW) {
                log.warn("Eventos perdidos por desbordamiento del sistema operativo, el barrido los recuperara");
                continue;
            }
            Path relative = (Path) event.context();
            Path file = directory.resolve(relative);
            intakeQueue.submit(file, IntakeTask.DetectionOrigin.WATCH_SERVICE);
        }
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        try {
            if (watchService != null) {
                watchService.close();
            }
        } catch (IOException e) {
            log.debug("Error cerrando el WatchService: {}", e.toString());
        }
        if (watchThread != null) {
            watchThread.interrupt();
        }
        log.info("Monitor de directorio detenido");
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    /** Arranca antes que los workers y el resto de componentes de ciclo de vida por defecto. */
    @Override
    public int getPhase() {
        return 0;
    }
}
