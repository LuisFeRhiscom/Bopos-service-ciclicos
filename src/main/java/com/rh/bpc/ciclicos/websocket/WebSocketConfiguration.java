package com.rh.bpc.ciclicos.websocket;

import com.rh.bpc.ciclicos.config.WebSocketProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

/**
 * Publica el endpoint WebSocket configurado en {@code websocket.endpoint}.
 *
 * <p>Se usa WebSocket "crudo" en lugar de STOMP: el trafico es un broadcast de
 * servidor a cliente, no requiere enrutamiento por destinos ni broker, y los clientes
 * Android (OkHttp) hablan WebSocket nativo sin librerias adicionales.</p>
 */
@Configuration
@EnableWebSocket
public class WebSocketConfiguration implements WebSocketConfigurer {

    private final ApkWebSocketHandler handler;
    private final WebSocketProperties properties;

    public WebSocketConfiguration(ApkWebSocketHandler handler, WebSocketProperties properties) {
        this.handler = handler;
        this.properties = properties;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, properties.getEndpoint())
                .setAllowedOriginPatterns(properties.getAllowedOrigins().toArray(String[]::new));
    }

    /** Limites del contenedor JSR-356 subyacente (Tomcat). */
    @Bean
    public ServletServerContainerFactoryBean webSocketContainer() {
        ServletServerContainerFactoryBean container = new ServletServerContainerFactoryBean();
        container.setMaxTextMessageBufferSize(properties.getMaxTextMessageSize());
        container.setMaxBinaryMessageBufferSize(properties.getMaxTextMessageSize());
        container.setMaxSessionIdleTimeout(properties.getHeartbeat().getIdleTimeoutMs());
        return container;
    }
}
