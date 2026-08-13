package com.rh.bpc.ciclicos.filemanager;

import com.rh.bpc.ciclicos.dto.CountResult;
import java.nio.file.Path;

/**
 * Puerto de salida del camino de retorno: deja el conteo devuelto por una APK en el
 * directorio desde el que el operador lo sube a BoposSuite.
 *
 * <p>Sustituir la implementacion permite publicar el conteo por otra via (un recurso de
 * red, un endpoint de BoposSuite el dia que exista) sin tocar el receptor WebSocket.</p>
 */
public interface UploadWriter {

    /**
     * Escribe el conteo y devuelve la ruta del archivo generado.
     *
     * @throws com.rh.bpc.ciclicos.exceptions.UploadException si no se pudo dejar en disco
     */
    Path write(CountResult result);
}
