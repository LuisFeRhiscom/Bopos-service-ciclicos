package com.rh.bpc.ciclicos.catalog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lectura de las respuestas de catalogo de BoposSuite.
 *
 * <p>Las dos respuestas utiles entregan listas de la misma forma: un elemento contenedor
 * con un hijo por articulo, y cada hijo es un Map SOAP de pares key/value. Entre
 * {@code itemDetailList} y {@code itemCatalogList} cambia el nombre del elemento y nada
 * mas, asi que el parseo se comparte.</p>
 *
 * <p>Expresiones regulares y no un stack XML, por la misma razon que el resto del modulo:
 * la respuesta es plana y una dependencia de JAX-WS costaria mas de lo que resuelve.</p>
 */
public final class SoapItemParser {

    private static final Pattern PAR =
            Pattern.compile("<key[^>]*>([\\s\\S]*?)</key>\\s*<value[^>]*>([\\s\\S]*?)</value>");

    private SoapItemParser() {}

    /** Un {@link CatalogItem} por cada Map de la lista. Sin coincidencias, lista vacia. */
    public static List<CatalogItem> parseList(String xml, String elemento) {
        List<CatalogItem> items = new ArrayList<>();
        if (xml == null || xml.isBlank()) {
            return items;
        }
        // Solo los hijos con atributos: el contenedor lleva el mismo nombre y sin este
        // detalle se capturaria a si mismo, devolviendo un articulo fantasma con los
        // campos del primero.
        Matcher m = Pattern.compile("<" + elemento + "\\s[^>]*>([\\s\\S]*?)</" + elemento + ">").matcher(xml);
        while (m.find()) {
            Map<String, String> campos = pares(m.group(1));
            CatalogItem item = new CatalogItem(
                    campos.getOrDefault("itemId", ""),
                    campos.getOrDefault("barCode", ""),
                    campos.getOrDefault("name", ""),
                    limpiarUnidad(campos.getOrDefault("unitOfMeasureCode", "")));
            if (item.usable()) {
                items.add(item);
            }
        }
        return items;
    }

    private static Map<String, String> pares(String bloque) {
        Map<String, String> campos = new LinkedHashMap<>();
        Matcher m = PAR.matcher(bloque);
        while (m.find()) {
            campos.put(m.group(1).trim(), m.group(2).trim());
        }
        return campos;
    }

    /** Contenido de una etiqueta, con o sin prefijo de namespace. Vacio si no esta. */
    public static String tag(String xml, String nombre) {
        if (xml == null) {
            return "";
        }
        Matcher m = Pattern.compile("<(?:\\w+:)?" + nombre + "[^>]*>([\\s\\S]*?)</(?:\\w+:)?" + nombre + ">")
                .matcher(xml);
        return m.find() ? m.group(1).trim() : "";
    }

    /** "RHISCOM:FCO" -> "FCO". */
    public static String limpiarUnidad(String valor) {
        if (valor == null) {
            return "";
        }
        int sep = valor.indexOf(':');
        return sep >= 0 ? valor.substring(sep + 1).trim() : valor.trim();
    }
}
