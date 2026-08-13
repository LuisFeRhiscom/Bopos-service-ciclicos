# Diseño arquitectónico - Bopos-service-ciclicos

Documento de diseño previo a la implementación: componentes, responsabilidades, flujo de datos y
decisiones técnicas, con la justificación de las alternativas adoptadas.

## 1. Objetivo y forma del servicio

Demonio autónomo que hace de puente bidireccional entre el PC del operador y las APK de conteo, en
el flujo de cíclicos offline. Corresponde al óvalo "JAR" del esquema funcional y tiene, como allí,
un directorio a cada lado.

**Bajada** (el CSV descargado del cliente web llega al dispositivo):

1. monitorea un directorio y detecta archivos CSV nuevos,
2. administra las conexiones persistentes de las APK,
3. lee, parsea y transforma el CSV a JSON,
4. mueve el CSV al histórico,
5. distribuye el JSON a todas las APK conectadas.

**Subida** (el conteo terminado vuelve para cargarse en BoposSuite):

1. recibe por WebSocket el CSV que genera la APK al cerrar el conteo,
2. lo valida y lo escribe de forma atómica en el directorio de salida,
3. confirma el resultado a la APK.

El servicio nunca habla directamente con BoposSuite: el transporte hacia el servidor lo hace
siempre el operador desde el navegador, descargando y subiendo. Por eso el flujo se llama offline.

No depende de ningún otro microservicio del sistema: no hereda del `pom.xml` padre, no consulta
Eureka/Config Server, no usa base de datos y no requiere que otro proceso esté vivo para arrancar.

## 2. Estilo arquitectónico

Arquitectura hexagonal ligera (puertos y adaptadores) sobre una organización modular por
responsabilidad. El núcleo (`processor`) sólo conoce interfaces; los mecanismos concretos son
adaptadores intercambiables.

| Puerto | Implementación actual | Extensión prevista |
|---|---|---|
| `FileParser` | `CsvParser` | `TxtParser`, `XmlParser` (mismo contrato, otro bean) |
| `PayloadConverter` | `JsonConverter` | otro formato de salida sin tocar el pipeline |
| `MessagePublisher` | `BroadcastService` (WebSocket) | `MqttPublisher`, `KafkaPublisher` |
| `DeliveryTracker` | `LoggingDeliveryTracker` | tracker persistente con reintentos y ACK |
| `FileArchiver` | `FileMoverService` | archivado a NFS/S3, política de retención |
| `UploadWriter` | `UploadFileWriter` | publicación del conteo por otra vía (recurso de red, API de BoposSuite) |
| `ClientAuthenticator` | permisiva (simulada) | JWT / API key / mTLS |

Agregar MQTT es publicar un bean `MessagePublisher`: `MessageDispatcher` lo recoge automáticamente
y difunde por todos los canales registrados. Ningún componente del pipeline cambia.

## 3. Componentes y responsabilidades

```
config/       CsvProperties, WebSocketProperties, DirectoryInitializer, ApplicationConfiguration,
              JacksonConfiguration
watcher/      CsvWatcherService (WatchService NIO), DirectorySweeper (reconciliación),
              FileStabilityChecker (fin de copia), FileIntakeQueue (cola + deduplicación)
parser/       FileParser (puerto), CsvParser, ParserRegistry,
              PayloadConverter (puerto), JsonConverter
messaging/    MessagePublisher (puerto), MessageDispatcher, DeliveryTracker (puerto),
              LoggingDeliveryTracker
websocket/    WebSocketConfiguration, ApkWebSocketHandler, ClientSessionManager, BroadcastService,
              ClientAuthenticator (puerto), ConnectionMaintenanceTask, CountResultReceiver
processor/    CsvProcessingService (orquestador), IntakeWorkerService (pool), ProcessingResult
filemanager/  FileArchiver (puerto), FileMoverService, UploadWriter (puerto), UploadFileWriter
models/       ParsedFile, IntakeTask, ClientConnection
dto/          DataMessage, OutboundMessage, BroadcastReport, DeliveryOutcome, ClientInfo,
              ServiceStatus, CountResult
exceptions/   FileProcessingException y especializaciones
util/         FileNames, TraceIds, LogFields
health/       IntakeHealthIndicator, WebSocketHealthIndicator, CiclicosStatusEndpoint
metrics/      ProcessingMetrics
```

Cada clase tiene una sola razón para cambiar: `CsvParser` sólo si cambia el formato de entrada,
`JsonConverter` sólo si cambia el contrato de salida, `BroadcastService` sólo si cambia el
transporte, `FileMoverService` sólo si cambia la política de archivado.

## 4. Flujo de datos

### 4.1 Bajada: del directorio vigilado a la APK

```
[Detector]                       [Cola]              [Worker]                         [Salida]

CsvWatcherService  ─┐
 (inotify / NIO)    ├─► FileIntakeQueue ─► IntakeWorkerService ─► CsvProcessingService
DirectorySweeper   ─┘   (dedup + backpressure)                         │
 (reconciliación)                                                      ├─ 1. FileStabilityChecker
                                                                       ├─ 2. ParserRegistry → CsvParser
                                                                       ├─ 3. JsonConverter
                                                                       ├─ 4. FileMoverService → /processed
                                                                       │     (o /failed ante error)
                                                                       └─ 5. MessageDispatcher → BroadcastService → APK
```

### 4.2 Subida: de la APK al directorio de salida

```
APK ─► ApkWebSocketHandler ─► CountResultReceiver ─► UploadFileWriter ─► csv.upload-path
        (despacha por type)    │                      │
                               ├─ valida contenido    ├─ depura el nombre propuesto
                               ├─ valida tamaño       ├─ agrega marca de tiempo
                               └─ responde ACK/NACK   ├─ escribe en temporal
                                     ▲                └─ traslado atómico al nombre final
                                     └──────────────────────────┘
```

El camino de subida es deliberadamente más corto que el de bajada: no hay cola ni pool de workers.
El mensaje llega ya completo en memoria y la única operación costosa es una escritura local, así
que se atiende en el hilo del propio WebSocket. Una cola añadiría latencia a la confirmación y un
estado que recuperar tras un reinicio, sin resolver ningún problema real: si la escritura falla, la
APK lo sabe de inmediato y conserva el conteo para reintentar.

Tres decisiones sostienen la fiabilidad de este tramo:

- **Escritura en dos tiempos.** El CSV se construye como temporal en el mismo directorio y solo
  después se traslada al nombre definitivo con `ATOMIC_MOVE`. Escribir directamente dejaría el
  archivo visible mientras aún se llena, y el operador puede abrir el explorador en cualquier
  momento: un conteo a medias llegaría a BoposSuite sin que nada lo delatara.
- **El nombre nunca se sobrescribe.** El destino se reserva con `Files.createFile`, que es atómico,
  igual que en `FileMoverService`. Comprobar con `Files.exists` y escribir después dejaría una
  ventana en la que dos APK eligen el mismo nombre.
- **Confirmación obligatoria.** El servicio responde siempre, acepte o rechace. Sin ella la APK no
  puede distinguir "entregado" de "perdido", y las dos salidas posibles son malas: reenviar a ciegas
  o dar por bueno un conteo que no llegó.

## 5. Decisiones técnicas

### 5.1 WatchService como mecanismo primario, con barrido de reconciliación

`WatchService` (Java NIO) es el mecanismo pedido y el que se usa: en Linux se apoya en inotify y en
Windows en `ReadDirectoryChangesW`, sin polling ni consumo de CPU en reposo.

Se añade un barrido periódico de baja frecuencia (`csv.polling-ms`, por defecto 2000 ms) porque el
`WatchService` tiene límites conocidos que en producción provocan pérdida silenciosa de archivos:

- una ráfaga de creaciones puede desbordar la cola del sistema operativo y generar `OVERFLOW`,
- los montajes de red (NFS, SMB) no emiten eventos,
- en macOS la implementación de la JDK es de polling interno con latencia alta,
- los archivos ya presentes al arrancar no generan ningún evento.

El barrido no es "polling agresivo": recorre un directorio pequeño cada dos segundos y
`FileIntakeQueue` descarta lo que ya está en vuelo, así que un archivo nunca se procesa dos veces.
Con `csv.watch-service-enabled=false` el servicio queda operando sólo con barrido, que es el modo
soportado para volúmenes de red.

**Justificación**: cumple el requisito (API nativa, sin polling agresivo, polling configurable) y
elimina la única forma en que este servicio podría perder un archivo sin que nadie se entere.

### 5.2 Cola intermedia entre detección y procesamiento

El hilo del `WatchService` debe volver de inmediato a esperar eventos; si procesara el archivo en
línea (lectura + parseo + envío + movimiento), la cola de eventos del SO se desbordaría durante una
ráfaga. Se introduce `FileIntakeQueue` (`LinkedBlockingQueue` acotada) y un pool de workers
(`csv.intake.workers`).

Beneficios: procesamiento paralelo de varios archivos, contrapresión natural cuando la cola se
llena (el archivo permanece en entrada y el barrido lo reintenta) y deduplicación entre los dos
detectores.

### 5.3 Detección de "copia terminada"

Un `ENTRY_CREATE` llega cuando se crea el inodo, no cuando termina la escritura. `FileStabilityChecker`
exige tamaño y fecha de modificación estables durante N comprobaciones consecutivas, tamaño mayor
que cero y, opcionalmente, poder tomar un lock exclusivo (`FileChannel.tryLock`), que es lo que
detecta en Windows que el proceso escritor sigue con el archivo abierto. En sistemas de archivos sin
soporte de locks la comprobación se degrada de forma segura y manda la estabilidad de tamaño.

### 5.4 WebSocket crudo en lugar de STOMP

El tráfico es un broadcast unidireccional de servidor a clientes: no hay enrutamiento por destinos,
suscripciones ni necesidad de un broker. STOMP añadiría un protocolo de mensajería encima y
obligaría a las APK a incorporar una librería STOMP. Con WebSocket nativo, un cliente Android con
OkHttp se conecta sin dependencias adicionales. El endpoint sigue siendo Spring WebSocket
(`spring-boot-starter-websocket`), como se pedía.

### 5.5 Envío thread-safe por conexión

`WebSocketSession` no admite escrituras concurrentes. `ClientConnection` encapsula la sesión con un
`ReentrantLock` propio y un tiempo de espera acotado, de modo que el heartbeat y el broadcast nunca
corrompen una trama y un cliente lento no bloquea al resto.

### 5.6 Detección de conexiones muertas

Una APK que pierde cobertura no siempre cierra el socket. `ConnectionMaintenanceTask` envía ping
periódico y expulsa las sesiones cerradas y las inactivas más allá de `idle-timeout-ms`. Además,
todo envío fallido retira la conexión de inmediato.

### 5.7 Cuarentena en vez de borrado

El requisito es que el archivo nunca se elimine. Los archivos procesados van a `csv.processed-path`
y los que fallan a `csv.failed-path`. Se prefiere `ATOMIC_MOVE`; si origen y destino están en
volúmenes distintos, se degrada a copiar + borrar el origen, que es la única forma de mover entre
sistemas de archivos. Ante colisión de nombres se agrega marca de tiempo: nunca se sobrescribe.

El nombre de destino se reserva con `Files.createFile`, que es atómico y sólo puede ganarlo un
único hilo. Comprobar con `Files.exists` y mover después dejaría una ventana en la que dos workers
eligen el mismo nombre, y `ATOMIC_MOVE` reemplaza el destino en silencio: dos archivos homónimos
procesados en paralelo perderían uno.

Esta separación evita el fallo clásico de reprocesar en bucle un archivo corrupto que permanece en
el directorio de entrada.

### 5.7.1 Se archiva antes de distribuir

Sacar el archivo del directorio vigilado es lo único que garantiza que no se vuelva a detectar. Si
se distribuyera primero, un fallo al mover dejaría el archivo en entrada y cada barrido reenviaría
el mismo contenido a las APK. La distribución, en cambio, no puede abortar el flujo:
`MessageDispatcher` aísla el fallo de cada canal y reporta el resultado por destinatario.

### 5.7.2 Corte del reproceso en bucle

Si un archivo falla y tampoco se puede mover a cuarentena (permisos, disco lleno), permanece en
entrada y el barrido lo detectaría indefinidamente. `FileIntakeQueue` cuenta los intentos por
archivo y, al llegar a `csv.intake.max-attempts`, deja de admitirlo y registra un error. El
contador se reinicia solo si el archivo cambia en disco, así que corregirlo basta para reactivarlo
sin reiniciar el servicio. El número de archivos bloqueados se expone en `/actuator/health` y en
`/actuator/ciclicos`, y como contador `ciclicos.files.exhausted`.

### 5.7.3 Límites de tamaño

El contenido se carga completo en memoria y se serializa a un único JSON, de modo que un archivo
desmedido agotaría el heap. `csv.max-file-bytes` se comprueba antes de leer y
`csv.format.max-rows` corta durante el parseo, sin llegar a construir el resto de las filas. Un
archivo que supere cualquiera de los dos límites va a cuarentena.

### 5.8 Contrato de mensaje preparado para ACK e idempotencia

El `messageId` se deriva del nombre y de una huella SHA-256 del contenido del archivo, calculada
sobre los bytes que se van leyendo durante el parseo. Reprocesar el mismo archivo produce el mismo
identificador, así que la APK puede reconocerlo como duplicado en lugar de contar dos veces el
mismo inventario.

`DataMessage` viaja desde el día uno con `messageId`, `schemaVersion` y `ackRequired`. Activar el
ACK (`websocket.ack.enabled=true`) no rompe compatibilidad: el handler ya interpreta
`{"type":"ACK","messageId":"..."}` y lo entrega a `DeliveryTracker`. `BroadcastReport` registra
quién recibió y quién no, que es exactamente la entrada que necesitará el mecanismo de reintentos.

### 5.9 Resiliencia: el servicio nunca termina por un archivo

`CsvProcessingService.process` no propaga excepciones: devuelve un `ProcessingResult`. El bucle del
worker atrapa además cualquier `RuntimeException`. El hilo del watcher aísla los errores por evento.
`MessageDispatcher` aísla la caída de un canal. Si ni siquiera se puede mover a cuarentena, se
registra el error y el archivo se deja donde está, sin borrarlo; tras `csv.intake.max-attempts`
intentos se deja de procesar para no entrar en bucle (5.7.2).

### 5.10 Logging estructurado con MDC

SLF4J + Logback con contexto en MDC (`traceId`, `file`, `stage`, `messageId`, `clientId`,
`sessionId`). Filtrando por un `traceId` se reconstruye el recorrido completo de un CSV. El perfil
`json` emite una línea JSON por evento para ingestión en ELK/Loki sin dependencias adicionales.

### 5.11 Observabilidad

Actuator expone `/actuator/health` (con indicadores propios de directorios y monitor),
`/actuator/metrics` (contadores de archivos detectados/procesados/fallidos, registros, entregas y
duración del pipeline) y `/actuator/ciclicos` con el estado operativo y el listado de APK conectadas.

### 5.12 Dependencias

Sólo `spring-boot-starter-web`, `-websocket`, `-validation`, `-actuator` y `commons-csv`. Se usa
Commons CSV en lugar de un `split(",")` propio porque el parseo RFC 4180 real (comillas, comas y
saltos de línea dentro del valor, comillas escapadas) es una fuente conocida de corrupción de datos
y no aporta valor reimplementarlo.

## 6. Preparado, no implementado

| Capacidad futura | Punto de extensión existente |
|---|---|
| Autenticación de APK | `ClientAuthenticator` + `websocket.auth.*` (falla cerrado si se activa sin implementación) |
| ACK de la APK | `DataMessage.ackRequired`, `DeliveryTracker.acknowledge`, `websocket.ack.*` |
| Reintentos de envío | `BroadcastReport` por cliente + `DeliveryTracker` |
| Otros formatos (TXT, XML) | `FileParser` + `ParserRegistry` |
| MQTT / Kafka | `MessagePublisher` + `MessageDispatcher` |
| Varias carpetas monitoreadas | `CsvProperties` con lista de orígenes y una instancia de watcher por ruta |
| Varios nodos del servicio | sin estado en memoria compartida; falta coordinar la toma de archivos (lock distribuido o partición por directorio) |
| Política de limpieza del histórico | `FileArchiver` |
