package com.rh.bpc.ciclicos.processor;

import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.models.IntakeTask;
import com.rh.bpc.ciclicos.watcher.FileIntakeQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Pool de workers que consume la cola de ingesta y ejecuta el pipeline.
 *
 * <p>Separar deteccion y procesamiento permite procesar varios archivos en paralelo sin
 * bloquear el hilo del WatchService, y aplica contrapresion natural mediante la cola.</p>
 */
@Component
public class IntakeWorkerService implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(IntakeWorkerService.class);
    private static final long POLL_TIMEOUT_MS = 500;

    private final FileIntakeQueue intakeQueue;
    private final CsvProcessingService processingService;
    private final CsvProperties properties;
    private final AtomicBoolean running = new AtomicBoolean(false);

    private ExecutorService executor;

    public IntakeWorkerService(FileIntakeQueue intakeQueue, CsvProcessingService processingService,
                               CsvProperties properties) {
        this.intakeQueue = intakeQueue;
        this.processingService = processingService;
        this.properties = properties;
    }

    @Override
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        int workers = properties.getIntake().getWorkers();
        AtomicInteger counter = new AtomicInteger();
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "csv-worker-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        executor = Executors.newFixedThreadPool(workers, factory);
        for (int i = 0; i < workers; i++) {
            executor.submit(this::workerLoop);
        }
        log.info("Workers de procesamiento iniciados workers={} capacidadCola={}",
                workers, properties.getIntake().getQueueCapacity());
    }

    private void workerLoop() {
        while (running.get()) {
            IntakeTask task = null;
            try {
                task = intakeQueue.poll(POLL_TIMEOUT_MS);
                if (task == null) {
                    continue;
                }
                processingService.process(task);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException e) {
                // El worker es la ultima linea de defensa: nunca muere.
                log.error("Error no controlado en el worker error={}", e.toString(), e);
            } finally {
                if (task != null) {
                    intakeQueue.release(task.file());
                }
            }
        }
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        if (executor != null) {
            executor.shutdown();
            try {
                if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                    executor.shutdownNow();
                }
            } catch (InterruptedException e) {
                executor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        log.info("Workers de procesamiento detenidos");
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    /** Arranca despues del watcher y se detiene antes que el. */
    @Override
    public int getPhase() {
        return 1;
    }
}
