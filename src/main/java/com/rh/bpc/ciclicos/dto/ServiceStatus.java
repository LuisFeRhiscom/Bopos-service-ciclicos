package com.rh.bpc.ciclicos.dto;

import java.util.List;

/**
 * Estado operativo expuesto por el endpoint de diagnostico.
 */
public record ServiceStatus(boolean watcherRunning, String watchPath, String uploadPath, String processedPath,
                            String failedPath, int queueDepth, int inFlight, int exhaustedFiles,
                            int connectedClients, int pendingMessages, int pendingUploads,
                            List<ClientInfo> clients) {
}
