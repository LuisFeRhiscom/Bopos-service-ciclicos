package com.rh.bpc.ciclicos.websocket;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.rh.bpc.ciclicos.upload.CountUploadOutcome;
import java.nio.file.Path;

/**
 * Traduce el desenlace de una subida a los campos que entiende la APK.
 *
 * <p>Esta aparte porque el mismo desenlace viaja por dos caminos: el ACK inmediato y el
 * aviso posterior cuando la subida tardo mas de lo que el ACK podia esperar. Escribirlo
 * dos veces garantizaria que un dia solo uno de los dos tenga el campo nuevo.</p>
 */
final class CountUploadReplies {

    private CountUploadReplies() {
    }

    /**
     * Vuelca el desenlace en la respuesta.
     *
     * @param csv CSV del conteo, para decirle a la APK donde quedo si no llego a subirse
     */
    static void write(ObjectNode response, CountUploadOutcome desenlace, Path csv) {
        // La APK necesita distinguir desenlaces que sin esto se ven identicos: subido y
        // cerrado, subido con reconteo pendiente, en cola de reintento, guardado en la
        // carpeta, y guardado porque BoposSuite rechazo.
        response.put("destino", desenlace.destino().name());
        response.put("cerrado", desenlace.cerrado());
        response.put("actualizados", desenlace.actualizados());
        response.put("insertados", desenlace.insertados());
        response.put("descartados", desenlace.descartados());
        if (desenlace.reintentable()) {
            response.put("reintentando", true);
        }
        if (!desenlace.fallidos().isEmpty()) {
            var fallidos = response.putArray("fallidos");
            desenlace.fallidos().forEach(fallidos::add);
        }
        if (!desenlace.detalle().isBlank()) {
            response.put("detalle", desenlace.detalle());
        }
        if (!desenlace.documentoId().isBlank()) {
            response.put("documentoId", desenlace.documentoId());
        }
        if (desenlace.necesitaReconteo()) {
            var desviados = response.putArray("desviados");
            desenlace.desviados().forEach(desviados::add);
        }
        if (!desenlace.subido() && csv != null) {
            response.put("path", csv.toAbsolutePath().toString());
        }
    }
}
