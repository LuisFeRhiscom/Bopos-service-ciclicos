package com.rh.bpc.ciclicos.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Contrato JSON publicado a las APK. Es el unico formato que conoce el cliente, asi que
 * cambia de forma independiente al CSV de origen.
 *
 * <p>{@code messageId} y {@code ackRequired} existen desde el dia uno para que el ACK
 * de la APK se pueda activar sin romper compatibilidad.</p>
 *
 * @param messageId    identificador unico del mensaje (idempotencia y futuro ACK)
 * @param type         tipo logico del payload, por ejemplo {@code CICLICOS_CSV}
 * @param schemaVersion version del contrato
 * @param sourceFile   nombre del archivo de origen
 * @param generatedAt  instante de generacion (UTC)
 * @param recordCount  numero de registros
 * @param columns      columnas en su orden original
 * @param records      registros
 * @param ackRequired  si la APK debe confirmar recepcion
 * @param delimiter    separador del archivo de origen, o null si no se conoce. La APK lo
 *                     conserva para devolver el conteo en el mismo formato
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DataMessage(
        String messageId,
        String type,
        String schemaVersion,
        String sourceFile,
        Instant generatedAt,
        int recordCount,
        List<String> columns,
        List<Map<String, String>> records,
        boolean ackRequired,
        String delimiter) {

    public static final String SCHEMA_VERSION = "1.0";
}
