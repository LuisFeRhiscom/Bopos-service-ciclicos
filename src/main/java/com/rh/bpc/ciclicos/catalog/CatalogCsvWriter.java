package com.rh.bpc.ciclicos.catalog;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Escribe el catalogo como el mismo CSV que el operador dejaria a mano.
 *
 * <p>Encabezado y delimitador son los que {@link CatalogService} ya sabe leer, asi que lo
 * generado y lo depositado por el operador son intercambiables: la siguiente peticion lo
 * lee del disco sin distinguir quien lo puso.</p>
 *
 * <p>Se escribe en un temporal y se renombra. Un catalogo completo tarda cerca de una
 * hora, y un archivo a medias seria peor que ninguno: la siguiente peticion lo leeria
 * como valido y entregaria un catalogo truncado sin que nada lo delatara.</p>
 */
@Component
public class CatalogCsvWriter {

    private static final Logger log = LoggerFactory.getLogger(CatalogCsvWriter.class);

    private static final char DELIMITADOR = ';';
    private static final String ENCABEZADO = "Código Artículo;EAN;Nombre;Unidad de Medida";

    /** Devuelve cuantas filas quedaron escritas, o 0 si no se pudo. */
    public int write(Path destino, List<CatalogItem> items) {
        if (destino == null) {
            return 0;
        }
        Path temporal = null;
        try {
            Files.createDirectories(destino.getParent());
            temporal = Files.createTempFile(destino.getParent(), ".catalogo-", ".tmp");
            try (BufferedWriter out = Files.newBufferedWriter(temporal, StandardCharsets.UTF_8)) {
                out.write(ENCABEZADO);
                out.newLine();
                for (CatalogItem item : items) {
                    out.write(campo(item.itemId()));
                    out.write(DELIMITADOR);
                    out.write(campo(item.barCode()));
                    out.write(DELIMITADOR);
                    out.write(campo(item.name()));
                    out.write(DELIMITADOR);
                    out.write(campo(item.unitOfMeasure()));
                    out.newLine();
                }
            }
            Files.move(temporal, destino, StandardCopyOption.REPLACE_EXISTING);
            log.info("Catalogo escrito archivo={} articulos={}", destino, items.size());
            return items.size();
        } catch (IOException | RuntimeException e) {
            log.error("No se pudo escribir el catalogo archivo={} error={}", destino, e.toString(), e);
            borrar(temporal);
            return 0;
        }
    }

    private static void borrar(Path temporal) {
        if (temporal == null) {
            return;
        }
        try {
            Files.deleteIfExists(temporal);
        } catch (IOException ignored) {
            // Un temporal huerfano no justifica tapar el error real que trajo hasta aqui.
        }
    }

    /** Entrecomilla solo cuando hace falta, para que el archivo siga siendo legible a ojo. */
    private static String campo(String valor) {
        if (valor.indexOf(DELIMITADOR) < 0 && valor.indexOf('"') < 0 && valor.indexOf('\n') < 0) {
            return valor;
        }
        return '"' + valor.replace("\"", "\"\"") + '"';
    }
}
