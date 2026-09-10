package com.rh.bpc.ciclicos.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.nio.file.Path;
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

    @Valid
    private Pending pending = new Pending();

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
     * Confirmacion de recepcion por parte de la APK.
     *
     * <p>Deshabilitada por defecto porque exige que el cliente responda: una APK que no
     * implemente el ACK dejaria todos sus envios en reintento perpetuo hasta agotarlos.
     * Habilitarla solo cuando la version desplegada devuelva {@code {"type":"ACK"}} con
     * el {@code messageId} recibido.</p>
     *
     * <p>Con el ACK activo, {@link Pending} pasa a reintentar los envios sin confirmar: un
     * mensaje escrito en el socket no cuenta como recibido hasta que llega el ACK. El tope
     * de intentos es {@code websocket.pending.max-attempts}.</p>
     */
    public static class Ack {

        private boolean enabled = false;

        /** Espera antes de dar por perdido un envio y reintentarlo. */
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

    /**
     * Retencion de los mensajes difundidos para poder reenviarlos.
     *
     * <p>El broadcast escribe en los sockets abiertos en ese instante y nada mas. Una APK
     * apagada, sin cobertura o reiniciando no recibe el conteo, y el archivo de entrada ya
     * fue archivado, asi que no vuelve a distribuirse: el conteo se pierde. Reteniendo el
     * mensaje se entrega en cuanto el dispositivo aparece.</p>
     *
     * <p>La retencion es por ventana (edad y cantidad) y no por destinatario porque no
     * existe un censo de APK: con {@code websocket.auth.enabled=false} cualquier cliente
     * se identifica con el {@code clientId} que declara en el handshake, y hasta que se
     * conecta el servicio no sabe que existe. La consecuencia buscada es que un
     * dispositivo nuevo reciba lo retenido; la no buscada, que uno reinstalado reciba lo
     * que ya habia contado. El {@code messageId} se deriva del contenido del archivo, por
     * lo que la APK reconoce el duplicado en lugar de contar dos veces.</p>
     */
    public static class Pending {

        private boolean enabled = true;

        /**
         * Directorio del spool. Relativo al directorio de trabajo del proceso, igual que
         * {@code config/}, por lo que un despliegue estandar lo deja junto al JAR.
         */
        private Path path = Path.of("pending");

        /** Edad maxima de un mensaje retenido. Cumplida, se descarta aunque nadie lo haya recibido. */
        @Min(60_000)
        private long retentionMs = 24 * 60 * 60 * 1000L;

        /** Tope de mensajes retenidos. Superado, se descartan los mas antiguos. */
        @Min(1)
        private int maxMessages = 200;

        /**
         * Tope de disco del spool, en bytes. Superado, se descartan los mas antiguos hasta
         * volver por debajo.
         *
         * <p>Va aparte de {@link #maxMessages} porque los dos limites protegen de cosas
         * distintas: un conteo admite hasta {@code csv.max-file-bytes} y doscientos de los
         * grandes llenan un disco que doscientos de los pequenos ni rozan.</p>
         */
        @Min(1024)
        private long maxBytes = 1024L * 1024 * 1024;

        /** Periodo del barrido que reintenta pendientes y purga lo vencido. */
        @Min(1000)
        private long sweepIntervalMs = 15_000;

        /**
         * Tope de mensajes enviados a un cliente en una misma pasada. Acota la rafaga que
         * recibe una APK que estuvo mucho tiempo desconectada; el resto sale en la
         * siguiente pasada del barrido.
         */
        @Min(1)
        private int maxPerPass = 20;

        /**
         * Envios por cliente antes de rendirse con un mensaje. Cubre las dos formas de no
         * llegar: el ACK que nunca vuelve y la escritura que siempre falla. Sin este tope,
         * un mensaje que ninguna version de la APK puede aceptar se reintentaria en cada
         * reconexion hasta que venciera la retencion.
         */
        @Min(1)
        private int maxAttempts = 3;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Path getPath() {
            return path;
        }

        public void setPath(Path path) {
            this.path = path;
        }

        public long getRetentionMs() {
            return retentionMs;
        }

        public void setRetentionMs(long retentionMs) {
            this.retentionMs = retentionMs;
        }

        public int getMaxMessages() {
            return maxMessages;
        }

        public void setMaxMessages(int maxMessages) {
            this.maxMessages = maxMessages;
        }

        public long getMaxBytes() {
            return maxBytes;
        }

        public void setMaxBytes(long maxBytes) {
            this.maxBytes = maxBytes;
        }

        public long getSweepIntervalMs() {
            return sweepIntervalMs;
        }

        public void setSweepIntervalMs(long sweepIntervalMs) {
            this.sweepIntervalMs = sweepIntervalMs;
        }

        public int getMaxPerPass() {
            return maxPerPass;
        }

        public void setMaxPerPass(int maxPerPass) {
            this.maxPerPass = maxPerPass;
        }

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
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

    public Pending getPending() {
        return pending;
    }

    public void setPending(Pending pending) {
        this.pending = pending;
    }
}
