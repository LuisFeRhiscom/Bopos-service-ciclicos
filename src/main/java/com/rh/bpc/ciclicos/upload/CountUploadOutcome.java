package com.rh.bpc.ciclicos.upload;

import java.util.List;

/**
 * Desenlace de subir un conteo a BoposSuite.
 *
 * @param destino      donde acabo el conteo
 * @param cerrado      true si finalizeCycleCountDocument completo
 * @param desviados    articulos fuera del umbral de desviacion, que obligan a recontar
 * @param actualizados lineas que BoposSuite actualizo
 * @param insertados   lineas que BoposSuite creo
 * @param descartados  lineas que BoposSuite ignoro
 * @param fallidos     articulos que BoposSuite no pudo procesar
 * @param detalle      mensaje del servicio, para el log y para el operario
 * @param reintentable si volver a intentarlo puede dar otro resultado
 * @param documentoId  documento que el servicio creo para el conteo, vacio si no creo ninguno
 */
public record CountUploadOutcome(
        Destino destino,
        boolean cerrado,
        List<String> desviados,
        int actualizados,
        int insertados,
        int descartados,
        List<String> fallidos,
        String detalle,
        boolean reintentable,
        String documentoId) {

    /** Donde acabo el conteo que devolvio la APK. */
    public enum Destino {
        /** Subido a BoposSuite. */
        BOPOSSUITE,
        /** Quedo como archivo en la carpeta del PC, para gestionarlo a mano. */
        ARCHIVO,
        /** Escrito en la carpeta y esperando a que el barrido lo suba. */
        EN_COLA,
        /** BoposSuite no contesta. El conteo no se toco: decide el operario. */
        SIN_SUITE
    }

    public CountUploadOutcome {
        desviados = desviados == null ? List.of() : List.copyOf(desviados);
        fallidos = fallidos == null ? List.of() : List.copyOf(fallidos);
        detalle = detalle == null ? "" : detalle;
        documentoId = documentoId == null ? "" : documentoId;
    }

    /** Desenlace definitivo, sin reintento. */
    public CountUploadOutcome(Destino destino, boolean cerrado, List<String> desviados, int actualizados,
                              int insertados, int descartados, List<String> fallidos, String detalle) {
        this(destino, cerrado, desviados, actualizados, insertados, descartados, fallidos, detalle, false);
    }

    public CountUploadOutcome(Destino destino, boolean cerrado, List<String> desviados, int actualizados,
                              int insertados, int descartados, List<String> fallidos, String detalle,
                              boolean reintentable) {
        this(destino, cerrado, desviados, actualizados, insertados, descartados, fallidos, detalle,
                reintentable, "");
    }

    /**
     * El conteo no llego a BoposSuite y no va a llegar: falta configuracion, falta el XML
     * o BoposSuite lo rechazo por algo que no cambia repitiendo. Espera en la carpeta.
     */
    public static CountUploadOutcome enArchivo(String detalle) {
        return new CountUploadOutcome(Destino.ARCHIVO, false, List.of(), 0, 0, 0, List.of(), detalle, false);
    }

    /**
     * El conteo no llego por algo que puede cambiar: BoposSuite caido, sin red, una
     * respuesta ilegible. Se reintenta.
     */
    public static CountUploadOutcome reintentable(String detalle) {
        return new CountUploadOutcome(Destino.ARCHIVO, false, List.of(), 0, 0, 0, List.of(), detalle, true);
    }

    /** Aceptado y encolado: el ACK no espero al desenlace real. */
    /**
     * BoposSuite no responde y el conteo queda intacto.
     *
     * <p>Ni CSV escrito ni reintentos en marcha: los dos caminos los abre el operario desde
     * la APK. Dejar el CSV en la carpeta mientras el conteo sigue vivo en el dispositivo es
     * lo que permitiria cargarlo a mano y subirlo despues, contandolo dos veces.</p>
     */
    public static CountUploadOutcome sinSuite(String detalle) {
        return new CountUploadOutcome(Destino.SIN_SUITE, false, List.of(), 0, 0, 0, List.of(), detalle, false);
    }

    public static CountUploadOutcome enCola(String detalle) {
        return new CountUploadOutcome(Destino.EN_COLA, false, List.of(), 0, 0, 0, List.of(), detalle, true);
    }

    /** El mismo desenlace con el documento creado, para que la APK lo adopte. */
    public CountUploadOutcome conDocumento(String documento) {
        return new CountUploadOutcome(destino, cerrado, desviados, actualizados, insertados, descartados,
                fallidos, detalle, reintentable, documento);
    }

    /** Hay articulos por recontar, asi que el documento no se cerro. */
    public boolean necesitaReconteo() {
        return !desviados.isEmpty();
    }

    /** true si el conteo esta en BoposSuite, se cerrara o no el documento. */
    public boolean subido() {
        return destino == Destino.BOPOSSUITE;
    }
}
