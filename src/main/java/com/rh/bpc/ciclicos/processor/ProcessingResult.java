package com.rh.bpc.ciclicos.processor;

import com.rh.bpc.ciclicos.dto.BroadcastReport;
import java.nio.file.Path;
import java.util.List;

/**
 * Desenlace del procesamiento de un archivo. Se devuelve en lugar de propagar
 * excepciones: el worker debe seguir vivo pase lo que pase.
 *
 * @param status      desenlace
 * @param source      archivo de entrada
 * @param destination ubicacion final, nula si no se pudo mover
 * @param messageId   identificador del mensaje generado, nulo si no se llego a generar
 * @param recordCount registros procesados
 * @param reports     resultado de la distribucion por canal
 * @param detail      motivo cuando no fue exitoso
 */
public record ProcessingResult(Status status, Path source, Path destination, String messageId,
                               int recordCount, List<BroadcastReport> reports, String detail) {

    public enum Status {
        SUCCESS, FAILED, SKIPPED
    }

    public static ProcessingResult success(Path source, Path destination, String messageId, int recordCount,
                                           List<BroadcastReport> reports) {
        return new ProcessingResult(Status.SUCCESS, source, destination, messageId, recordCount,
                List.copyOf(reports), null);
    }

    public static ProcessingResult failure(Path source, Path destination, String detail) {
        return new ProcessingResult(Status.FAILED, source, destination, null, 0, List.of(), detail);
    }

    public static ProcessingResult skipped(Path source, String detail) {
        return new ProcessingResult(Status.SKIPPED, source, null, null, 0, List.of(), detail);
    }

    public boolean isSuccess() {
        return status == Status.SUCCESS;
    }
}
