package com.rh.bpc.ciclicos;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Punto de entrada del servicio demonio Bopos-service-ciclicos.
 *
 * <p>El proceso permanece vivo indefinidamente: el contenedor servlet mantiene el
 * servidor WebSocket, el hilo del {@code WatchService} vigila el directorio de entrada
 * y un pool de workers procesa los archivos detectados.</p>
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class BoposServiceCiclicosApplication {

    public static void main(String[] args) {
        SpringApplication.run(BoposServiceCiclicosApplication.class, args);
    }
}
