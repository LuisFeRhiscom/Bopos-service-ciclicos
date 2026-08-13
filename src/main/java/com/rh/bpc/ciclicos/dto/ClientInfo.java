package com.rh.bpc.ciclicos.dto;

import java.time.Instant;

/**
 * Vista de solo lectura de un cliente conectado, para el endpoint de estado y los logs.
 */
public record ClientInfo(String clientId, String sessionId, String remoteAddress,
                         Instant connectedAt, Instant lastSeen) {
}
