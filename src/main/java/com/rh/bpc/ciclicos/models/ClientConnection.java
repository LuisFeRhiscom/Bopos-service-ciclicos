package com.rh.bpc.ciclicos.models;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.web.socket.PingMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * Conexion viva de una APK.
 *
 * <p>{@link WebSocketSession} no es thread-safe para escritura concurrente: el broadcast
 * y el heartbeat pueden coincidir, por lo que todo envio pasa por un lock propio de la
 * conexion con tiempo de espera acotado (un cliente lento no bloquea al resto).</p>
 */
public final class ClientConnection {

    private final String clientId;
    private final WebSocketSession session;
    private final Instant connectedAt;
    private final Map<String, String> attributes;
    private final ReentrantLock writeLock = new ReentrantLock();
    private final AtomicReference<Instant> lastSeen;

    public ClientConnection(String clientId, WebSocketSession session, Instant connectedAt,
                            Map<String, String> attributes) {
        this.clientId = clientId;
        this.session = session;
        this.connectedAt = connectedAt;
        this.attributes = Map.copyOf(attributes);
        this.lastSeen = new AtomicReference<>(connectedAt);
    }

    public String clientId() {
        return clientId;
    }

    public String sessionId() {
        return session.getId();
    }

    public WebSocketSession session() {
        return session;
    }

    public Instant connectedAt() {
        return connectedAt;
    }

    public Instant lastSeen() {
        return lastSeen.get();
    }

    public Map<String, String> attributes() {
        return attributes;
    }

    public String remoteAddress() {
        return session.getRemoteAddress() == null ? "unknown" : session.getRemoteAddress().toString();
    }

    public boolean isOpen() {
        return session.isOpen();
    }

    public void touch(Instant now) {
        lastSeen.set(now);
    }

    /**
     * Envia texto de forma exclusiva.
     *
     * @throws IOException          si la sesion esta cerrada o el envio falla
     * @throws InterruptedException si el hilo se interrumpe esperando el lock
     */
    public void sendText(String payload, long timeoutMs) throws IOException, InterruptedException {
        if (!writeLock.tryLock(timeoutMs, TimeUnit.MILLISECONDS)) {
            throw new IOException("timeout esperando el lock de escritura de la sesion " + sessionId());
        }
        try {
            if (!session.isOpen()) {
                throw new IOException("sesion cerrada " + sessionId());
            }
            session.sendMessage(new TextMessage(payload));
        } finally {
            writeLock.unlock();
        }
    }

    public void sendPing(long timeoutMs) throws IOException, InterruptedException {
        if (!writeLock.tryLock(timeoutMs, TimeUnit.MILLISECONDS)) {
            throw new IOException("timeout esperando el lock de escritura de la sesion " + sessionId());
        }
        try {
            if (session.isOpen()) {
                session.sendMessage(new PingMessage());
            }
        } finally {
            writeLock.unlock();
        }
    }
}
