package com.rh.bpc.ciclicos.parser;

import com.rh.bpc.ciclicos.dto.DataMessage;
import com.rh.bpc.ciclicos.dto.OutboundMessage;
import com.rh.bpc.ciclicos.models.ParsedFile;

/**
 * Puerto de transformacion: convierte la representacion neutra del archivo en el
 * mensaje que viaja a las APK. Cambiar el formato de salida (JSON hoy, protobuf o
 * Avro manana) es sustituir la implementacion.
 */
public interface PayloadConverter {

    /** Construye el sobre de dominio a partir del archivo parseado. */
    DataMessage toMessage(ParsedFile parsedFile);

    /** Serializa el sobre al formato de transporte. */
    OutboundMessage serialize(DataMessage message);
}
