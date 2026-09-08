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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Resuelve el catalogo de articulos que pide la APK.
 *
 * <p>Dos origenes con prioridad clara:</p>
 * <ol>
 *   <li>El CSV que el operador deja en la carpeta de catalogo. Manda porque funciona sin
 *       red, que es el escenario del modo offline.</li>
 *   <li>Si ese archivo no existe, se consulta articulo por articulo a BoposSuite.</li>
 * </ol>
 *
 * <p>El segundo camino necesita saber que articulos resolver. Los envia la APK, que los
 * conoce por los conteos que ya tiene descargados; el servicio no mantiene ese estado.</p>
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

    public CatalogService(CatalogProperties properties, ItemDetailClient itemDetailClient) {
        this.properties = properties;
        this.itemDetailClient = itemDetailClient;
    }

    /** De donde salio el catalogo entregado. */
    public enum Origen { CSV, SERVICIO }

    /**
     * @param items articulos resueltos
     * @param origen de donde se obtuvieron
     * @param sinResolver codigos que se pidieron y no se pudieron resolver
     */
    public record Resultado(List<CatalogItem> items, Origen origen, List<String> sinResolver) {}

    /**
     * Entrega el catalogo. {@code solicitados} solo se usa cuando hay que caer al servicio;
     * si existe el CSV se devuelve completo, porque leerlo entero no cuesta mas.
     *
     * @throws CatalogUnavailableException si ninguno de los dos origenes puede responder
     */
    public Resultado resolve(Collection<String> solicitados) {
        Path archivo = properties.resolvedFile();
        if (archivo != null && Files.isRegularFile(archivo)) {
            List<CatalogItem> desdeCsv = leerCsv(archivo);
            if (!desdeCsv.isEmpty()) {
                log.info("Catalogo entregado desde CSV archivo={} articulos={}", archivo, desdeCsv.size());
                return new Resultado(desdeCsv, Origen.CSV, List.of());
            }
            log.warn("El CSV de catalogo existe pero no aporto articulos utiles archivo={}", archivo);
        }

        if (!itemDetailClient.isConfigured()) {
            throw new CatalogUnavailableException(CatalogReason.SIN_CONFIGURAR,
                    "no hay CSV de catalogo en " + (archivo == null ? "(sin configurar)" : archivo)
                            + " y el servicio de BoposSuite no esta configurado");
        }

        List<String> pedidos = normalizarSolicitud(solicitados);
        if (pedidos.isEmpty()) {
            throw new CatalogUnavailableException(CatalogReason.SIN_CSV_NI_CONEXION,
                    "no hay CSV de catalogo y la solicitud no indica que articulos consultar");
        }

        Resultado desdeServicio = consultarServicio(pedidos);
        if (desdeServicio.items().isEmpty()) {
            throw new CatalogUnavailableException(CatalogReason.SIN_CSV_NI_CONEXION,
                    "BoposSuite no resolvio ninguno de los " + pedidos.size() + " articulos solicitados");
        }
        log.info("Catalogo entregado desde BoposSuite resueltos={} sinResolver={}",
                desdeServicio.items().size(), desdeServicio.sinResolver().size());
        return desdeServicio;
    }

    private List<String> normalizarSolicitud(Collection<String> solicitados) {
        if (solicitados == null) {
            return List.of();
        }
        LinkedHashSet<String> unicos = new LinkedHashSet<>();
        for (String s : solicitados) {
            if (s != null && !s.isBlank()) {
                unicos.add(s.trim());
            }
        }
        List<String> lista = new ArrayList<>(unicos);
        // Se recorta en vez de rechazar: mejor entregar una parte util que nada.
        return lista.size() > properties.getMaxItems() ? lista.subList(0, properties.getMaxItems()) : lista;
    }

    private Resultado consultarServicio(List<String> pedidos) {
        int hilos = Math.max(1, Math.min(properties.getConcurrency(), pedidos.size()));
        List<CatalogItem> resueltos = new ArrayList<>();
        List<String> sinResolver = new ArrayList<>();

        // Cierre explicito: ExecutorService solo es AutoCloseable desde Java 19 y este
        // servicio compila con 17.
        ExecutorService pool = Executors.newFixedThreadPool(hilos);
        try {
            List<Callable<Optional<CatalogItem>>> tareas = pedidos.stream()
                    .map(item -> (Callable<Optional<CatalogItem>>) () -> itemDetailClient.fetch(item))
                    .toList();

            List<Future<Optional<CatalogItem>>> futuros = pool.invokeAll(tareas);
            for (int i = 0; i < futuros.size(); i++) {
                Optional<CatalogItem> item = futuros.get(i).get();
                if (item.isPresent() && item.get().usable()) {
                    resueltos.add(item.get());
                } else {
                    sinResolver.add(pedidos.get(i));
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CatalogUnavailableException(CatalogReason.SERVICIO_RECHAZO, "consulta de catalogo interrumpida");
        } catch (Exception e) {
            throw new CatalogUnavailableException(CatalogReason.SERVICIO_RECHAZO, "fallo consultando BoposSuite: " + e);
        } finally {
            pool.shutdown();
        }
        return new Resultado(resueltos, Origen.SERVICIO, sinResolver);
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
