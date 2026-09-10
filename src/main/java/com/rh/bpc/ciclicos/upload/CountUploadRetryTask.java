package com.rh.bpc.ciclicos.upload;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Barrido que reintenta las subidas que no salieron.
 *
 * <p>Es lo que convierte "BoposSuite estaba caido" en un retraso en lugar de en trabajo
 * manual para alguien que ademas tiene que enterarse.</p>
 */
@Component
@ConditionalOnProperty(prefix = "count-upload", name = "enabled", havingValue = "true", matchIfMissing = true)
public class CountUploadRetryTask {

    private static final Logger log = LoggerFactory.getLogger(CountUploadRetryTask.class);

    private final CountUploadService service;

    public CountUploadRetryTask(CountUploadService service) {
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${count-upload.retry-interval-ms:60000}")
    public void sweep() {
        try {
            int atendidos = service.retryDue();
            if (atendidos > 0) {
                log.info("Barrido de subidas atendidos={} pendientes={}", atendidos, service.pendingCount());
            }
        } catch (RuntimeException e) {
            // El barrido jamas puede detener el scheduler.
            log.error("Fallo el barrido de subidas error={}", e.toString(), e);
        }
    }
}
