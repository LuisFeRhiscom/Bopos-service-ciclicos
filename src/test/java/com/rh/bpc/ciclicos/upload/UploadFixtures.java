package com.rh.bpc.ciclicos.upload;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.rh.bpc.ciclicos.config.CatalogProperties;
import com.rh.bpc.ciclicos.config.CsvProperties;
import com.rh.bpc.ciclicos.config.UploadProperties;
import com.rh.bpc.ciclicos.metrics.ProcessingMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.function.Supplier;

/** Montaje del camino de subida para las pruebas que no lo estan ejercitando. */
public final class UploadFixtures {

    private UploadFixtures() {
    }

    /** Cliente que devuelve siempre el mismo desenlace, sin abrir ningun socket. */
    public static CountUploadClient cliente(Supplier<CountUploadOutcome> desenlace) {
        return cliente(desenlace, true);
    }

    /** Igual, pudiendo fingir que BoposSuite no contesta. */
    public static CountUploadClient cliente(Supplier<CountUploadOutcome> desenlace, boolean alcanzable) {
        return new CountUploadClient(new CatalogProperties(), new UploadProperties()) {
            @Override
            public boolean isConfigured() {
                return true;
            }

            @Override
            public boolean alcanzable() {
                return alcanzable;
            }

            @Override
            public CountUploadOutcome upload(String xml, String unidad, String documento) {
                return desenlace.get();
            }
        };
    }

    public static UploadProperties propiedades(Path spool) {
        UploadProperties properties = new UploadProperties();
        properties.setSpoolPath(spool);
        // Las pruebas no esperan a un servidor real: el desenlace esta listo enseguida.
        properties.setReplyTimeoutMs(5000);
        return properties;
    }

    /** Store con su directorio ya preparado, como lo dejaria el arranque. */
    public static PendingUploadStore store(UploadProperties properties, ObjectMapper objectMapper) {
        PendingUploadStore store = new PendingUploadStore(properties, objectMapper);
        store.load();
        return store;
    }

    public static ObjectMapper objectMapper() {
        return new ObjectMapper().registerModule(new JavaTimeModule());
    }

    public static CountUploadService servicio(CountUploadClient cliente, UploadProperties properties,
                                              CsvProperties csvProperties, ProcessingMetrics metrics,
                                              List<UploadOutcomeListener> listeners, Clock clock) {
        return new CountUploadService(cliente, store(properties, objectMapper()), properties,
                csvProperties, metrics, listeners, clock);
    }

    /** Servicio con lo minimo: un desenlace fijo y un spool en el directorio indicado. */
    public static CountUploadService servicio(Supplier<CountUploadOutcome> desenlace, Path spool,
                                              CsvProperties csvProperties) {
        return servicio(cliente(desenlace), propiedades(spool), csvProperties,
                new ProcessingMetrics(new SimpleMeterRegistry()), List.of(), Clock.systemUTC());
    }
}
