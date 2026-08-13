package com.rh.bpc.ciclicos.config;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Catalogo de articulos que la APK pide para poder validar lo que escanea.
 *
 * <p>Tiene dos origenes con prioridad: el CSV que el operador deja en {@link #path}, y
 * si ese archivo no existe, el servicio SOAP de BoposSuite. El CSV manda porque es el
 * unico que funciona sin red, que es el escenario del modo offline.</p>
 */
@Component
@ConfigurationProperties(prefix = "catalog")
public class CatalogProperties {

    /** Directorio donde se busca el CSV del catalogo. */
    private Path path;

    /** Nombre exacto del archivo dentro de {@link #path}. */
    private String fileName = "CatalogoItemsConteoCiclico.csv";

    /** Endpoint SOAP de BoposSuite, sin el nombre del servicio. */
    private String soapUrl;

    /** Tienda con la que se consulta a BoposSuite. */
    private String businessUnitReferenceId;

    /** Espera maxima por consulta individual. */
    private long timeoutMs = 20_000;

    /** Consultas SOAP simultaneas. Son peticiones pequenas; no conviene saturar OFBiz. */
    private int concurrency = 4;

    /** Tope de articulos por solicitud, para acotar el tiempo y el tamano del mensaje. */
    private int maxItems = 2000;

    /**
     * Delimitador del CSV de catalogo. Va aparte del de los conteos porque son archivos
     * distintos: BoposSuite exporta los conteos con coma y el catalogo con punto y coma.
     */
    private char delimiter = ';';

    public Path getPath() {
        return path;
    }

    public void setPath(Path path) {
        this.path = path;
    }

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
    }

    public String getSoapUrl() {
        return soapUrl;
    }

    public void setSoapUrl(String soapUrl) {
        this.soapUrl = soapUrl;
    }

    public String getBusinessUnitReferenceId() {
        return businessUnitReferenceId;
    }

    public void setBusinessUnitReferenceId(String businessUnitReferenceId) {
        this.businessUnitReferenceId = businessUnitReferenceId;
    }

    public long getTimeoutMs() {
        return timeoutMs;
    }

    public void setTimeoutMs(long timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    public int getConcurrency() {
        return concurrency;
    }

    public void setConcurrency(int concurrency) {
        this.concurrency = concurrency;
    }

    public int getMaxItems() {
        return maxItems;
    }

    public void setMaxItems(int maxItems) {
        this.maxItems = maxItems;
    }

    public char getDelimiter() {
        return delimiter;
    }

    public void setDelimiter(char delimiter) {
        this.delimiter = delimiter;
    }

    /** Ruta completa del CSV, o null si no se configuro el directorio. */
    public Path resolvedFile() {
        return path == null ? null : path.resolve(fileName);
    }
}
