package com.rh.bpc.ciclicos.catalog;

import com.rh.bpc.ciclicos.config.CatalogProperties;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Resuelve el catalogo de articulos que pide la APK.
 *
 * <p>Hay dos catalogos con propositos distintos, y cada uno tiene su carpeta y su
 * servicio en BoposSuite:</p>
 * <ul>
 *   <li>{@link CatalogScope#DOCUMENTO}: los articulos de los documentos de la tienda, que
 *       es con lo que se coteja el conteo abierto y se traduce lo escaneado. Decenas de
 *       articulos, segundos.</li>
 *   <li>{@link CatalogScope#CATALOGO}: el maestro completo, necesario para dar de alta un
 *       articulo que no venia en el documento. Unas 40.000 fichas y cerca de una hora.</li>
 * </ul>
 *
 * <p>Los dos siguen el mismo orden: el CSV de su carpeta manda, porque funciona sin red y
 * ese es el escenario del modo offline. Si no esta, se consulta a BoposSuite y lo obtenido
 * se deja escrito en esa misma carpeta, de forma que la siguiente peticion salga del disco.
 * En el catalogo completo eso es la diferencia entre responder al instante o repetir una
 * hora de consultas.</p>
 *
 */
@Service
public class CatalogService {

    private static final Logger log = LoggerFactory.getLogger(CatalogService.class);

    /** Nombres admitidos para cada columna del CSV, ya normalizados. */
    private static final List<String> COLUMNAS_ITEM =
            List.of("codigo articulo", "codigo interno", "item id", "itemid", "codigo", "articulo", "item");
    private static final List<String> COLUMNAS_EAN =
            List.of("ean", "codigo de barra", "codigo barra", "codigo de barras", "codigo barras", "barcode", "bar code");
    private static final List<String> COLUMNAS_NOMBRE =
            List.of("nombre", "name", "descripcion", "description", "producto");
    private static final List<String> COLUMNAS_UNIDAD =
            List.of("unidad de medida", "unidad", "unit of measure", "unitofmeasurecode", "um");

    private final CatalogProperties properties;
    private final ItemDetailClient itemDetailClient;
    private final ItemCatalogClient itemCatalogClient;
    private final CatalogCsvWriter csvWriter;

    public CatalogService(CatalogProperties properties, ItemDetailClient itemDetailClient,
                          ItemCatalogClient itemCatalogClient, CatalogCsvWriter csvWriter) {
        this.properties = properties;
        this.itemDetailClient = itemDetailClient;
        this.itemCatalogClient = itemCatalogClient;
        this.csvWriter = csvWriter;
    }

    /** De donde salio el catalogo entregado. */
    public enum Origen {
        /** Estaba en la carpeta, lo dejara quien lo dejara. */
        CSV,
        /** Se consulto a BoposSuite articulo por articulo. */
        SERVICIO,
        /** Se construyo consultando a BoposSuite y quedo escrito en la carpeta. */
        GENERADO
    }

    /**
     * @param items articulos resueltos
     * @param origen de donde se obtuvieron
     * @param sinResolver codigos que se pidieron y no se pudieron resolver
     */
    public record Resultado(List<CatalogItem> items, Origen origen, List<String> sinResolver) {}

    /**
     * Entrega el catalogo del ambito pedido.
     *
     * <p>{@code solicitados} se conserva para el registro: identifica que conteos tenia la
     * APK cuando pidio. Ninguno de los dos servicios de BoposSuite acepta una lista de
     * codigos, asi que ya no decide que se consulta.</p>
     *
     * @throws CatalogUnavailableException si ninguno de los dos origenes puede responder
     */
    public Resultado resolve(CatalogScope scope, Collection<String> solicitados) {
        Path archivo = scope == CatalogScope.CATALOGO
                ? properties.resolvedFile()
                : properties.resolvedDocumentFile();

        if (archivo != null && Files.isRegularFile(archivo)) {
            List<CatalogItem> desdeCsv = leerCsv(archivo);
            if (!desdeCsv.isEmpty()) {
                log.info("Catalogo entregado desde CSV ambito={} archivo={} articulos={}",
                        scope, archivo, desdeCsv.size());
                return new Resultado(desdeCsv, Origen.CSV, List.of());
            }
            log.warn("El CSV de catalogo existe pero no aporto articulos utiles archivo={}", archivo);
        }

        boolean configurado = scope == CatalogScope.CATALOGO
                ? itemDetailClient.isConfigured()
                : itemCatalogClient.isConfigured();
        if (!configurado) {
            throw new CatalogUnavailableException(CatalogReason.SIN_CONFIGURAR,
                    "no hay CSV en " + (archivo == null ? "(sin configurar)" : archivo)
                            + " y BoposSuite no esta configurado");
        }

        log.info("Sin CSV en {}: se consulta a BoposSuite ambito={} solicitados={}",
                archivo, scope, solicitados == null ? 0 : solicitados.size());
        List<CatalogItem> obtenidos = scope == CatalogScope.CATALOGO
                ? itemDetailClient.fetchAll(pagina -> log.info("Catalogo completo pagina={}", pagina))
                : itemCatalogClient.fetch();

        if (obtenidos.isEmpty()) {
            throw new CatalogUnavailableException(CatalogReason.SIN_CSV_NI_CONEXION,
                    "no hay CSV en " + (archivo == null ? "(sin configurar)" : archivo)
                            + " y BoposSuite no entrego ningun articulo");
        }

        // Se deja escrito antes de responder: si la APK se cae al recibirlo, el trabajo ya
        // esta hecho y la siguiente peticion no lo repite.
        csvWriter.write(archivo, obtenidos);
        log.info("Catalogo generado desde BoposSuite ambito={} articulos={}", scope, obtenidos.size());
        return new Resultado(obtenidos, Origen.GENERADO, List.of());
    }

    /**
     * Lee el CSV resolviendo las columnas por nombre normalizado, para no atarse a un
     * encabezado exacto. Se descartan las filas sin codigo de articulo: sin el, la fila no
     * sirve para lo unico que existe el catalogo.
     */
    private List<CatalogItem> leerCsv(Path archivo) {
        // Lectura propia y no CsvParser: ese usa el delimitador de los conteos, que es la
        // coma, mientras que el catalogo viene con punto y coma. Compartirlo dejaria todo
        // el encabezado como una sola columna, sin ningun error visible.
        CSVFormat formato = CSVFormat.DEFAULT.builder()
                .setDelimiter(properties.getDelimiter())
                .setHeader()
                .setSkipHeaderRecord(true)
                .setIgnoreSurroundingSpaces(true)
                .setIgnoreEmptyLines(true)
                .build();

        try (Reader reader = Files.newBufferedReader(archivo, StandardCharsets.UTF_8);
             CSVParser parser = CSVParser.parse(reader, formato)) {

            // El archivo trae BOM: sin limpiarlo, la primera columna nunca coincide.
            List<String> columnas = parser.getHeaderNames().stream()
                    .map(c -> c.replace("﻿", "").trim())
                    .toList();
            Map<String, String> mapa = mapearColumnas(columnas);

            String colItem = mapa.get("item");
            if (colItem == null) {
                log.warn("El CSV de catalogo no tiene columna de codigo de articulo columnas={}", columnas);
                return List.of();
            }

            List<String> originales = parser.getHeaderNames();
            List<CatalogItem> items = new ArrayList<>();
            for (CSVRecord fila : parser) {
                CatalogItem item = new CatalogItem(
                        celda(fila, originales, columnas, colItem),
                        celda(fila, originales, columnas, mapa.get("ean")),
                        celda(fila, originales, columnas, mapa.get("nombre")),
                        limpiarUnidad(celda(fila, originales, columnas, mapa.get("unidad"))));
                if (item.usable()) {
                    items.add(item);
                }
            }
            return items;
        } catch (IOException | RuntimeException e) {
            log.error("No se pudo leer el CSV de catalogo archivo={} error={}", archivo, e.toString(), e);
            return List.of();
        }
    }

    /** Lee por el nombre limpio, traduciendolo al original que conoce commons-csv. */
    private static String celda(CSVRecord fila, List<String> originales, List<String> limpias, String columna) {
        if (columna == null) {
            return "";
        }
        int i = limpias.indexOf(columna);
        if (i < 0 || i >= originales.size()) {
            return "";
        }
        String valor = fila.isSet(originales.get(i)) ? fila.get(originales.get(i)) : "";
        return valor == null ? "" : valor.trim();
    }

    /** "RHISCOM:FCO" -> "FCO", igual que hace el resto del modulo. */
    private static String limpiarUnidad(String valor) {
        int sep = valor.indexOf(':');
        return sep >= 0 ? valor.substring(sep + 1).trim() : valor;
    }

    private static Map<String, String> mapearColumnas(List<String> columnas) {
        Map<String, String> resultado = new LinkedHashMap<>();
        for (String columna : columnas) {
            String norma = normalizar(columna);
            if (!resultado.containsKey("item") && COLUMNAS_ITEM.contains(norma)) {
                resultado.put("item", columna);
            } else if (!resultado.containsKey("ean") && COLUMNAS_EAN.contains(norma)) {
                resultado.put("ean", columna);
            } else if (!resultado.containsKey("nombre") && COLUMNAS_NOMBRE.contains(norma)) {
                resultado.put("nombre", columna);
            } else if (!resultado.containsKey("unidad") && COLUMNAS_UNIDAD.contains(norma)) {
                resultado.put("unidad", columna);
            }
        }
        return resultado;
    }

    /** Sin BOM, sin acentos y sin puntuacion, para comparar encabezados con tolerancia. */
    private static String normalizar(String nombre) {
        String limpio = nombre.replace("﻿", "").toLowerCase(Locale.ROOT);
        limpio = limpio.replace('á', 'a').replace('é', 'e').replace('í', 'i')
                .replace('ó', 'o').replace('ú', 'u').replace('ü', 'u').replace('ñ', 'n');
        return limpio.replaceAll("[^a-z0-9]+", " ").trim();
    }
}
