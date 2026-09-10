package com.rh.bpc.ciclicos.upload;

import java.nio.file.Path;

/**
 * Avisa del desenlace de una subida que termino despues de que el ACK ya se hubiera
 * respondido.
 *
 * <p>Es un puerto para que este paquete no dependa del WebSocket: el que avisa hoy es la
 * conexion de la APK, pero podria ser un correo al operador o una fila en un tablero.</p>
 */
public interface UploadOutcomeListener {

    /**
     * @param clientId  APK que devolvio el conteo
     * @param messageId correlacion del mensaje original, puede ser null
     * @param outcome   desenlace definitivo
     * @param csv       CSV del conteo, en su ubicacion actual
     */
    void onOutcome(String clientId, String messageId, CountUploadOutcome outcome, Path csv);
}
