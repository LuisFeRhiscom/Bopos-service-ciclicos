package com.rh.bpc.ciclicos.websocket;

import java.util.Map;

/**
 * Puerto de autenticacion de las APK, evaluado durante el handshake.
 *
 * <p>La implementacion real (JWT, API key o mTLS) se conecta aqui sin tocar el handler
 * ni el registro de sesiones.</p>
 */
public interface ClientAuthenticator {

    /**
     * @param clientId   identificador declarado por el cliente, puede ser nulo
     * @param token      credencial presentada, puede ser nula
     * @param attributes atributos del handshake (query params, cabeceras relevantes)
     * @return resultado de la autenticacion
     */
    AuthResult authenticate(String clientId, String token, Map<String, String> attributes);

    /**
     * @param authenticated si la conexion se acepta
     * @param clientId      identificador definitivo asignado al cliente
     * @param reason        motivo del rechazo cuando {@code authenticated} es false
     */
    record AuthResult(boolean authenticated, String clientId, String reason) {

        public static AuthResult granted(String clientId) {
            return new AuthResult(true, clientId, null);
        }

        public static AuthResult denied(String reason) {
            return new AuthResult(false, null, reason);
        }
    }
}
