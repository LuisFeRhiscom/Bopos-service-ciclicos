package com.rh.bpc.ciclicos.filemanager;

import java.nio.file.Path;

/**
 * Puerto de archivado. Los archivos nunca se eliminan: se mueven. Una futura politica
 * de retencion o un archivador hacia S3/NFS sustituyen la implementacion sin tocar el
 * pipeline.
 */
public interface FileArchiver {

    /** Mueve el archivo al historico de procesados y devuelve la ruta destino. */
    Path archiveProcessed(Path file);

    /** Mueve el archivo a cuarentena tras un fallo y devuelve la ruta destino. */
    Path archiveFailed(Path file, String reason);
}
