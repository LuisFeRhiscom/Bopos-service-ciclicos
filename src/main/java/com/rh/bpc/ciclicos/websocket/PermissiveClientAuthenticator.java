package com.rh.bpc.ciclicos.websocket;

import com.rh.bpc.ciclicos.config.WebSocketProperties;
import com.rh.bpc.ciclicos.util.TraceIds;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Autenticacion simulada de esta fase: acepta toda conexion y asigna un identificador
 * estable al cliente. Se declara con {@link ConditionalOnMissingBean}, asi que basta
 * con publicar otro {@link ClientAuthenticator} para sustituirla.
 */
@Configuration
public class PermissiveClientAuthenticator {

    private static final Logger log = LoggerFactory.getLogger(PermissiveClientAuthenticator.class);

    @Bean
    @ConditionalOnMissingBean(ClientAuthenticator.class)
    public ClientAuthenticator permissiveAuthenticator(WebSocketProperties properties) {
        return (clientId, token, attributes) -> {
            if (properties.getAuth().isEnabled()) {
                // Fail closed: si alguien activa la autenticacion sin desplegar una
                // implementacion real, no se abre la puerta por accidente.
                log.error("websocket.auth.enabled=true pero no hay ClientAuthenticator real registrado");
                return ClientAuthenticator.AuthResult.denied("autenticacion no configurada");
            }
            String resolved = (clientId == null || clientId.isBlank()) ? "apk-" + TraceIds.next() : clientId;
            return ClientAuthenticator.AuthResult.granted(resolved);
        };
    }
}
