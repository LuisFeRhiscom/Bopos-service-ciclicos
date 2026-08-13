package com.rh.bpc.ciclicos.dto;

/**
 * Conteo terminado que una APK devuelve al servicio (paso 7 del flujo offline).
 *
 * <p>El contenido viaja como CSV ya armado por la APK: el servicio no impone cabecera ni
 * orden de columnas, solo lo escribe en el directorio de salida. Esa decision mantiene al
 * servicio ajeno al layout que espera BoposSuite, a costa de que sea la APK quien deba
 * generarlo correctamente.</p>
 *
 * @param clientId  identificador de la APK que lo envio
 * @param fileName  nombre propuesto por la APK; se depura antes de tocar el disco
 * @param content   CSV completo, tal cual debe quedar en el archivo
 * @param messageId identificador del envio original, si la APK lo correlaciona
 */
public record CountResult(String clientId, String fileName, String content, String messageId) {
}
