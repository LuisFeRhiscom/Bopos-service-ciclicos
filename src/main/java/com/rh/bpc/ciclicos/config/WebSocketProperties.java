package com.rh.bpc.ciclicos.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Configuracion del servidor WebSocket que atiende a las APK (prefijo {@code websocket}).
 */
@Validated
@ConfigurationProperties(prefix = "websocket")
public class WebSocketProperties {

    /** Path del endpoint WebSocket. */
    @NotBlank
    private String endpoint = "/socket";

    /** Origenes permitidos en el handshake. Las APK nativas no envian Origin. */
    private List<String> allowedOrigins = List.of("*");

    /** Tamano maximo de un mensaje de texto entrante, en bytes. */
    @Min(1024)
    private int maxTextMessageSize = 256 * 1024;

    /** Tamano maximo del buffer de envio por sesion, en bytes. */
    @Min(1024)
    private int maxSessionBufferSize = 2 * 1024 * 1024;

    /** Tiempo maximo esperando el lock de escritura de una sesion, en milisegundos. */
    @Min(100)
    private long sendTimeoutMs = 5000;

    @Valid
    private Heartbeat heartbeat = new Heartbeat();

    @Valid
    private Auth auth = new Auth();

    @Valid
    private Ack ack = new Ack();

    /** Ping/pong de aplicacion y expulsion de conexiones muertas. */
    public static class Heartbeat {

        private boolean enabled = true;

        /** Periodo del ping enviado a cada cliente, en milisegundos. */
        @Min(1000)
        private long intervalMs = 20_000;

        /** Sin trafico del cliente durante este tiempo, la sesion se cierra, en milisegundos. */
        @Min(1000)
        private long idleTimeoutMs = 90_000;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getIntervalMs() {
            return intervalMs;
        }

        public void setIntervalMs(long intervalMs) {
            this.intervalMs = intervalMs;
        }

        public long getIdleTimeoutMs() {
            return idleTimeoutMs;
        }

        public void setIdleTimeoutMs(long idleTimeoutMs) {
            this.idleTimeoutMs = idleTimeoutMs;
        }
    }

    /**
     * Autenticacion de las APK. Deshabilitada en esta fase: el punto de extension es
     * {@code ClientAuthenticator}, la implementacion real (JWT/mTLS) se inyecta sin
     * tocar el resto del modulo.
     */
    public static class Auth {

        private boolean enabled = false;

        /** Nombre del parametro de query o cabecera que transporta el token. */
        private String tokenParam = "token";

        /** Nombre del parametro de query o cabecera que identifica al dispositivo. */
        private String clientIdParam = "clientId";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getTokenParam() {
            return tokenParam;
        }

        public void setTokenParam(String tokenParam) {
            this.tokenParam = tokenParam;
        }

        public String getClientIdParam() {
            return clientIdParam;
        }

        public void setClientIdParam(String clientIdParam) {
            this.clientIdParam = clientIdParam;
        }
    }

    /**
     * Confirmacion de recepcion por parte de la APK. No se exige en esta fase; el
     * mensaje ya viaja con {@code messageId} y {@code ackRequired} para habilitarlo
     * sin cambiar el contrato.
     */
    public static class Ack {

        private boolean enabled = false;

        @Min(1000)
        private long timeoutMs = 30_000;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getTimeoutMs() {
            return timeoutMs;
        }

        public void setTimeoutMs(long timeoutMs) {
            this.timeoutMs = timeoutMs;
        }
    }

    public String getEndpoint() {
        return endpoint;
    }

    public void setEndpoint(String endpoint) {
        this.endpoint = endpoint;
    }

    public List<String> getAllowedOrigins() {
        return allowedOrigins;
    }

    public void setAllowedOrigins(List<String> allowedOrigins) {
        this.allowedOrigins = allowedOrigins;
    }

    public int getMaxTextMessageSize() {
        return maxTextMessageSize;
    }

    public void setMaxTextMessageSize(int maxTextMessageSize) {
        this.maxTextMessageSize = maxTextMessageSize;
    }

    public int getMaxSessionBufferSize() {
        return maxSessionBufferSize;
    }

    public void setMaxSessionBufferSize(int maxSessionBufferSize) {
        this.maxSessionBufferSize = maxSessionBufferSize;
    }

    public long getSendTimeoutMs() {
        return sendTimeoutMs;
    }

    public void setSendTimeoutMs(long sendTimeoutMs) {
        this.sendTimeoutMs = sendTimeoutMs;
    }

    public Heartbeat getHeartbeat() {
        return heartbeat;
    }

    public void setHeartbeat(Heartbeat heartbeat) {
        this.heartbeat = heartbeat;
    }

    public Auth getAuth() {
        return auth;
    }

    public void setAuth(Auth auth) {
        this.auth = auth;
    }

    public Ack getAck() {
        return ack;
    }

    public void setAck(Ack ack) {
        this.ack = ack;
    }
}
