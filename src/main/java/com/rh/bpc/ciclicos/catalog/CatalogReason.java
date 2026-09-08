package com.rh.bpc.ciclicos.catalog;

/**
 * Por que no se pudo entregar el catalogo.
 *
 * <p>Viaja a la APK y decide que se le explica al operario, asi que es un codigo y no un
 * texto: el mensaje libre sirve para el log, no para ramificar.</p>
 */
public enum CatalogReason {
    /** Ni archivo en la carpeta ni respuesta de BoposSuite. Es el caso que hay que resolver. */
    SIN_CSV_NI_CONEXION,
    /** Falta soapUrl o businessUnitReferenceId en la configuracion del servicio. */
    SIN_CONFIGURAR,
    /** El archivo existe pero no aporta ningun articulo utilizable. */
    CSV_INVALIDO,
    /** BoposSuite respondio con un inventoryResponseCode distinto de 01. */
    SERVICIO_RECHAZO
}
