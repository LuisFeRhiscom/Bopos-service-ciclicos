package com.rh.bpc.ciclicos.messaging;

import com.rh.bpc.ciclicos.dto.BroadcastReport;
import com.rh.bpc.ciclicos.dto.OutboundMessage;

/**
 * Punto de extension para reintentos y ACK.
 *
 * <p>En esta fase solo registra el resultado. La implementacion futura persistira los
 * envios fallidos y reintentara cuando el cliente vuelva a conectarse, o esperara el
 * ACK que la APK devuelva con el {@code messageId}.</p>
 */
public interface DeliveryTracker {

    void record(OutboundMessage message, BroadcastReport report);

    /** Confirmacion recibida desde el cliente. Sin efecto mientras el ACK este deshabilitado. */
    void acknowledge(String messageId, String clientId);
}
