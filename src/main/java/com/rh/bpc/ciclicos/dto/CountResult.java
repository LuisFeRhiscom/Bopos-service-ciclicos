package com.rh.bpc.ciclicos.dto;

/**
 * Conteo terminado que una APK devuelve al servicio (paso 7 del flujo offline).
 *
 * <p>El contenido viaja como CSV ya armado por la APK: el servicio no impone cabecera ni
 * orden de columnas, solo lo escribe en el directorio de salida. Esa decision mantiene al
 * servicio ajeno al layout que espera BoposSuite, a costa de que sea la APK quien deba
 * generarlo correctamente.</p>
 *
 * <p>{@code inventoryXml} acompana al CSV cuando el conteo puede subirse a BoposSuite. Lo
 * construye la APK y el servicio lo reenvia sin interpretarlo: armarlo aqui a partir del
 * CSV obligaria a reimplementar en Java el mapeo de columnas, cabecera y unidades que ya
 * vive en el dispositivo, y dos copias de eso se desincronizan.</p>
 *
 * @param clientId                 identificador de la APK que lo envio
 * @param fileName                 nombre propuesto por la APK; se depura antes de tocar el disco
 * @param content                  CSV completo, tal cual debe quedar en el archivo
 * @param messageId                identificador del envio original, si la APK lo correlaciona
 * @param inventoryXml             documento ARTS para BoposSuite, vacio si no viaja
 * @param businessUnitReferenceId  tienda, para cerrar el documento
 * @param physicalCountDocumentId  documento, para cerrarlo
 */
public record CountResult(
        String clientId,
        String fileName,
        String content,
        String messageId,
        String inventoryXml,
        String businessUnitReferenceId,
        String physicalCountDocumentId) {

    /** Conteo que solo se escribe en disco, sin intentar subirlo. */
    public CountResult(String clientId, String fileName, String content, String messageId) {
        this(clientId, fileName, content, messageId, "", "", "");
    }

    /** true si trae lo necesario para intentar la subida a BoposSuite. */
    public boolean subible() {
        return inventoryXml != null && !inventoryXml.isBlank();
    }
}
