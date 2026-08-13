package com.rh.bpc.ciclicos.config;

import com.fasterxml.jackson.databind.SerializationFeature;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Serializacion JSON del contrato publicado a las APK.
 */
@Configuration
public class JacksonConfiguration {

    /**
     * Las marcas de tiempo viajan como ISO-8601 en UTC y no como numero de epoch:
     * es lo que una APK puede parsear sin ambiguedad de zona horaria.
     */
    @Bean
    public Jackson2ObjectMapperBuilderCustomizer ciclicosJacksonCustomizer() {
        return builder -> builder
                .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .simpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX");
    }
}
