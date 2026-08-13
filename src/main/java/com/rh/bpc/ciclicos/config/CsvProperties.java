package com.rh.bpc.ciclicos.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.nio.file.Path;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Configuracion del pipeline de ingesta de archivos (prefijo {@code csv}).
 *
 * <p>Ninguna ruta esta codificada en el binario: todas provienen de application.yml,
 * de variables de entorno (CSV_WATCH_PATH, CSV_PROCESSED_PATH, ...) o de argumentos
 * de linea de comandos.</p>
 */
@Validated
@ConfigurationProperties(prefix = "csv")
public class CsvProperties {

    /**
     * Directorio monitoreado donde aparecen los archivos nuevos: el CSV que el cliente
     * web descarga con el detalle del conteo y que el servicio entrega a las APK.
     */
    @NotNull
    private Path watchPath;

    /**
     * Directorio de salida donde el servicio deja el CSV que la APK genera al cerrar el
     * conteo, para que el operador lo suba a BoposSuite desde el cliente web.
     *
     * <p>Debe ser distinto de {@code csv.watch-path}: si coincidieran, el archivo escrito
     * aqui seria detectado por el vigilante y reenviado a las APK en bucle.</p>
     */
    @NotNull
    private Path uploadPath;

    /** Directorio historico al que se mueven los archivos procesados con exito. */
    @NotNull
    private Path processedPath;

    /** Directorio de cuarentena para archivos que fallaron. Nunca se elimina nada. */
    @NotNull
    private Path failedPath;

    /** Patrones glob (sobre el nombre del archivo) admitidos en la ingesta. */
    @NotEmpty
    private List<String> filePatterns = List.of("*.csv", "*.CSV");

    /** Habilita el WatchService nativo de Java NIO. */
    private boolean watchServiceEnabled = true;

    /**
     * Intervalo del barrido de reconciliacion, en milisegundos. Recupera archivos que el
     * WatchService no reporto (montajes de red, NFS/SMB, contenedores, eventos perdidos
     * por desbordamiento de la cola del SO). Es tambien el modo de operacion cuando
     * {@code watch-service-enabled=false}.
     */
    @Min(250)
    private long pollingMs = 2000;

    /** Crea los directorios configurados durante el arranque si no existen. */
    private boolean createDirectories = true;

    /**
     * Tamano maximo admitido de un archivo de entrada, en bytes. El contenido se carga
     * completo en memoria y se serializa a un unico JSON, por lo que un archivo
     * desmedido agotaria el heap del proceso. Un archivo que supere el limite se envia a
     * cuarentena sin intentar leerlo. {@code 0} deshabilita la comprobacion.
     */
    @Min(0)
    private long maxFileBytes = 32L * 1024 * 1024;

    /**
     * Tamano maximo admitido del CSV que una APK devuelve, en bytes. El contenido llega
     * completo dentro de un mensaje WebSocket y se mantiene en memoria hasta escribirlo,
     * asi que este tope protege al proceso de un dispositivo defectuoso o malicioso.
     *
     * <p>Debe ser menor o igual que {@code websocket.max-text-message-size}: ese es el
     * limite del transporte y, si es mas bajo, corta el mensaje antes de que este control
     * llegue a ejecutarse.</p>
     */
    @Min(1)
    private long maxUploadBytes = 8L * 1024 * 1024;

    @Valid
    private Stability stability = new Stability();

    @Valid
    private Intake intake = new Intake();

    @Valid
    private Format format = new Format();

    /** Deteccion de "copia terminada" antes de leer un archivo. */
    public static class Stability {

        /** Numero de comprobaciones consecutivas con tamano y fecha estables. */
        @Min(1)
        private int checks = 2;

        /** Espera entre comprobaciones, en milisegundos. */
        @Min(50)
        private long intervalMs = 500;

        /** Intenta tomar un lock exclusivo del archivo para descartar escrituras en curso. */
        private boolean lockCheck = true;

        /** Tiempo maximo esperando a que un archivo se estabilice, en milisegundos. */
        @Min(1000)
        private long timeoutMs = 60_000;

        public int getChecks() {
            return checks;
        }

        public void setChecks(int checks) {
            this.checks = checks;
        }

        public long getIntervalMs() {
            return intervalMs;
        }

        public void setIntervalMs(long intervalMs) {
            this.intervalMs = intervalMs;
        }

        public boolean isLockCheck() {
            return lockCheck;
        }

        public void setLockCheck(boolean lockCheck) {
            this.lockCheck = lockCheck;
        }

        public long getTimeoutMs() {
            return timeoutMs;
        }

        public void setTimeoutMs(long timeoutMs) {
            this.timeoutMs = timeoutMs;
        }
    }

    /** Cola interna y pool de procesamiento. */
    public static class Intake {

        /** Capacidad de la cola que desacopla la deteccion del procesamiento. */
        @Min(1)
        private int queueCapacity = 500;

        /** Numero de workers que consumen la cola. */
        @Min(1)
        private int workers = 2;

        /** Espera maxima al encolar antes de descartar (contrapresion), en milisegundos. */
        @Min(0)
        private long offerTimeoutMs = 5000;

        /**
         * Intentos maximos sobre un mismo archivo antes de darlo por irrecuperable.
         *
         * <p>Un archivo que falla y que tampoco se puede mover a cuarentena permanece en
         * el directorio de entrada, donde el barrido de reconciliacion lo volveria a
         * detectar indefinidamente. Al agotar los intentos el archivo se deja de admitir
         * y se registra un error para que el operador intervenga. Si el archivo cambia en
         * disco, el contador se reinicia solo.</p>
         */
        @Min(1)
        private int maxAttempts = 3;

        public int getQueueCapacity() {
            return queueCapacity;
        }

        public void setQueueCapacity(int queueCapacity) {
            this.queueCapacity = queueCapacity;
        }

        public int getWorkers() {
            return workers;
        }

        public void setWorkers(int workers) {
            this.workers = workers;
        }

        public long getOfferTimeoutMs() {
            return offerTimeoutMs;
        }

        public void setOfferTimeoutMs(long offerTimeoutMs) {
            this.offerTimeoutMs = offerTimeoutMs;
        }

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }
    }

    /** Dialecto del CSV. */
    public static class Format {

        private char delimiter = ';';

        private char quote = '"';

        private String charset = "UTF-8";

        /** La primera linea contiene los nombres de columna. */
        private boolean header = true;

        private boolean skipEmptyLines = true;

        private boolean trimValues = true;

        /** Rechaza el archivo completo si una fila no tiene el numero de columnas esperado. */
        private boolean failOnMalformedRow = false;

        /** Tipo logico publicado en el mensaje JSON. */
        private String messageType = "CICLICOS_CSV";

        /**
         * Numero maximo de filas admitidas por archivo. Complementa a
         * {@code csv.max-file-bytes}: acota el consumo de memoria del arbol de objetos en
         * lugar del tamano en disco. {@code 0} deshabilita la comprobacion.
         */
        @Min(0)
        private int maxRows = 200_000;

        public char getDelimiter() {
            return delimiter;
        }

        public void setDelimiter(char delimiter) {
            this.delimiter = delimiter;
        }

        public char getQuote() {
            return quote;
        }

        public void setQuote(char quote) {
            this.quote = quote;
        }

        public String getCharset() {
            return charset;
        }

        public void setCharset(String charset) {
            this.charset = charset;
        }

        public boolean isHeader() {
            return header;
        }

        public void setHeader(boolean header) {
            this.header = header;
        }

        public boolean isSkipEmptyLines() {
            return skipEmptyLines;
        }

        public void setSkipEmptyLines(boolean skipEmptyLines) {
            this.skipEmptyLines = skipEmptyLines;
        }

        public boolean isTrimValues() {
            return trimValues;
        }

        public void setTrimValues(boolean trimValues) {
            this.trimValues = trimValues;
        }

        public boolean isFailOnMalformedRow() {
            return failOnMalformedRow;
        }

        public void setFailOnMalformedRow(boolean failOnMalformedRow) {
            this.failOnMalformedRow = failOnMalformedRow;
        }

        public String getMessageType() {
            return messageType;
        }

        public void setMessageType(String messageType) {
            this.messageType = messageType;
        }

        public int getMaxRows() {
            return maxRows;
        }

        public void setMaxRows(int maxRows) {
            this.maxRows = maxRows;
        }
    }

    public Path getWatchPath() {
        return watchPath;
    }

    public void setWatchPath(Path watchPath) {
        this.watchPath = watchPath;
    }

    public Path getUploadPath() {
        return uploadPath;
    }

    public void setUploadPath(Path uploadPath) {
        this.uploadPath = uploadPath;
    }

    public Path getProcessedPath() {
        return processedPath;
    }

    public void setProcessedPath(Path processedPath) {
        this.processedPath = processedPath;
    }

    public Path getFailedPath() {
        return failedPath;
    }

    public void setFailedPath(Path failedPath) {
        this.failedPath = failedPath;
    }

    public List<String> getFilePatterns() {
        return filePatterns;
    }

    public void setFilePatterns(List<String> filePatterns) {
        this.filePatterns = filePatterns;
    }

    public boolean isWatchServiceEnabled() {
        return watchServiceEnabled;
    }

    public void setWatchServiceEnabled(boolean watchServiceEnabled) {
        this.watchServiceEnabled = watchServiceEnabled;
    }

    public long getPollingMs() {
        return pollingMs;
    }

    public void setPollingMs(long pollingMs) {
        this.pollingMs = pollingMs;
    }

    public boolean isCreateDirectories() {
        return createDirectories;
    }

    public void setCreateDirectories(boolean createDirectories) {
        this.createDirectories = createDirectories;
    }

    public long getMaxFileBytes() {
        return maxFileBytes;
    }

    public void setMaxFileBytes(long maxFileBytes) {
        this.maxFileBytes = maxFileBytes;
    }

    public long getMaxUploadBytes() {
        return maxUploadBytes;
    }

    public void setMaxUploadBytes(long maxUploadBytes) {
        this.maxUploadBytes = maxUploadBytes;
    }

    public Stability getStability() {
        return stability;
    }

    public void setStability(Stability stability) {
        this.stability = stability;
    }

    public Intake getIntake() {
        return intake;
    }

    public void setIntake(Intake intake) {
        this.intake = intake;
    }

    public Format getFormat() {
        return format;
    }

    public void setFormat(Format format) {
        this.format = format;
    }
}
