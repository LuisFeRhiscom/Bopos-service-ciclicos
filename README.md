# Bopos-service-ciclicos

Servicio demonio autónomo que hace de puente entre el PC del operador y las APK de conteo, en el
flujo de cíclicos **offline**. Es el óvalo "JAR" del esquema funcional: cruza la frontera PC ↔
dispositivo en los dos sentidos. Del lado del PC habla con BoposSuite por SOAP: pide el catálogo
de artículos y devuelve el conteo que termina la APK.

- Java 17 o superior, Spring Boot 3.5, Maven.
- No depende de ningún otro microservicio del sistema (no hereda del `pom.xml` padre, sin Eureka,
  sin Config Server, sin base de datos).
- Diseño y decisiones técnicas: [`docs/ARQUITECTURA.md`](docs/ARQUITECTURA.md).

## Flujo

El servicio cubre los dos sentidos del recorrido. Cada uno tiene su propio directorio.

**Bajada — del cliente web a la APK** (pasos 3 y 4 del esquema)

```
El operador descarga el CSV del conteo → aparece en csv.watch-path → valida fin de copia → lee
→ transforma a JSON → mueve el CSV a csv.processed-path → lo envía a las APK conectadas
```

El CSV se archiva antes de enviarlo: es lo único que garantiza que no se vuelva a detectar y que
las APK no reciban el mismo inventario dos veces.

**Subida — de la APK al cliente web** (pasos 7 y 8 del esquema)

```
La APK cierra el conteo → envía el CSV por WebSocket → el servicio lo valida y lo escribe en
csv.upload-path → lo sube a BoposSuite y cierra el documento → confirma a la APK
```

El CSV se escribe **antes** de intentar la subida: si BoposSuite está caído el conteo no se pierde,
se reintenta en segundo plano, y si se agotan los intentos el archivo espera en `csv.upload-path`
para subirlo a mano. Sólo cuando el documento queda cerrado el CSV se aparta a
`csv.processed-path`, para que en la carpeta de subida sólo quede lo que alguien tiene que
gestionar.

El archivo se escribe primero como temporal y solo aparece en el directorio cuando está completo,
para que el operador nunca pueda subir un conteo a medio escribir. El nombre lleva marca de tiempo,
así que recontar el mismo documento no pisa el envío anterior. Detalle del contrato en la
[sección 8](#8-camino-de-retorno-el-conteo-que-devuelve-la-apk).

Un archivo que falla en cualquier punto se mueve a `/failed` (cuarentena) y el servicio continúa.
Nunca se elimina nada. Si tampoco se puede mover a cuarentena, se reintenta hasta
`csv.intake.max-attempts` veces y luego se deja quieto con un error en el log, para no reprocesarlo
en bucle; corregir el archivo en disco lo reactiva sin reiniciar el servicio.

## 1. Requisitos

- JDK 17 o superior (el JAR se compila para 17 y corre también sobre 21 y 25)
- Maven 3.9+

```bash
java -version   # debe reportar 17 o superior
mvn -version
```

## 2. Construcción

```bash
cd Bopos-service-ciclicos
mvn clean package
```

Genera `target/bopos-service-ciclicos.jar` (ejecutable, con servidor embebido).

Para saltar las pruebas: `mvn clean package -DskipTests`.

## 3. Instalación y configuración de las rutas

**Esta es la forma recomendada de operar el servicio.** Las rutas no se compilan dentro del JAR:
se escriben en un archivo de texto que vive **junto al JAR** y que el servicio lee en cada arranque.
Cambiar una ruta es editar ese archivo y reiniciar. No hay que recompilar nada.

> ⚠️ **Antes de instalar, leer la advertencia de la sección 3.3.** El archivo de configuración se
> ignora en silencio, sin ningún mensaje de error, si el JAR se arranca desde un directorio que no
> es el que contiene la carpeta `config/`. Es el error de despliegue más común de este servicio.

### 3.1 Estructura de la instalación

Copiar el JAR y la carpeta `config/` que viene en el repositorio a la máquina donde va a correr:

```
/opt/bopos-service-ciclicos/          (o C:\Bopos\ en Windows)
├── bopos-service-ciclicos.jar
└── config/
    └── application.properties        ← aquí se configuran las rutas
```

El archivo `config/application.properties` ya viene en el repositorio con todas las claves
documentadas y comentadas.

### 3.2 Contenido del archivo

```properties
# ENTRADA: donde se deposita el CSV descargado del cliente web
csv.watch-path=/data/input

# SALIDA: donde el servicio deja el CSV que genera la APK, para subirlo a BoposSuite
csv.upload-path=/data/upload

# Histórico de archivos procesados y cuarentena de fallos
csv.processed-path=/data/processed
csv.failed-path=/data/failed

# Puerto HTTP y del WebSocket
server.port=8085
```

En Windows, usar barra normal o barra invertida doble:

```properties
csv.watch-path=C:/Bopos/input
csv.upload-path=C:/Bopos/upload
```

### 3.3 Arranque

> ## ⚠️ ADVERTENCIA: hay que arrancar el JAR DESDE la carpeta que contiene `config/`
>
> El servicio busca `config/application.properties` **relativo al directorio de trabajo del
> proceso**, no relativo a la ubicación del JAR.
>
> Si se arranca desde otro directorio, **el archivo de configuración se ignora en silencio**: el
> servicio arranca igual, sin ningún error, pero usando las rutas por defecto (`./input`,
> `./upload`, `./processed`, `./failed`) creadas donde sea que se haya lanzado. Los CSV nunca
> aparecerán donde se esperaba y no habrá ningún mensaje que explique por qué.
>
> **CORRECTO** — `cd` primero:
>
> ```bash
> cd /opt/bopos-service-ciclicos
> java -jar bopos-service-ciclicos.jar
> ```
>
> **INCORRECTO** — el `config/` queda fuera de alcance y se ignora:
>
> ```bash
> cd /home/usuario
> java -jar /opt/bopos-service-ciclicos/bopos-service-ciclicos.jar
> ```
>
> **ALTERNATIVA CORRECTA** — si no se puede hacer `cd`, indicar la ruta absoluta del `config/`.
> Ojo: la ruta termina en `/` y lleva el prefijo `file:`.
>
> ```bash
> java -jar /opt/bopos-service-ciclicos/bopos-service-ciclicos.jar \
>   --spring.config.additional-location=file:/opt/bopos-service-ciclicos/config/
> ```
>
> Lo mismo aplica a los accesos directos, tareas programadas y servicios de Windows, y a systemd:
> lo que manda es el directorio de trabajo configurado, no dónde esté el JAR. En systemd es la
> línea `WorkingDirectory=` (ver 3.8).
>
> **Después de arrancar, comprobar siempre el log de inicio (sección 3.4).** Es la única forma de
> saber si el archivo se leyó.

El servicio queda escuchando en `http://localhost:8085` y el WebSocket en `ws://localhost:8085/socket`.

### 3.4 Cómo verificar que leyó el archivo

**Este paso no es opcional.** Como el archivo se ignora en silencio si el directorio de trabajo no
es el correcto, el log de arranque es la única confirmación de que la configuración se aplicó.

Al iniciar, el servicio imprime las cuatro rutas ya resueltas a ruta absoluta:

```
Servicio Bopos-service-ciclicos inicializado watchPath=/data/input uploadPath=/data/upload
  processedPath=/data/processed failedPath=/data/failed watchService=true pollingMs=2000
```

- **Coinciden con lo que se escribió en `config/application.properties`** → correcto.
- **Aparecen rutas terminadas en `/input`, `/upload`, `/processed`, `/failed` que no son las
  configuradas** → el archivo NO se leyó. Volver a la advertencia de la sección 3.3: casi siempre
  es que se arrancó desde otro directorio.

Los directorios se crean solos si no existen. Si alguno no se puede crear o no tiene permisos de
escritura, el servicio **no arranca** y dice cuál es y por qué. Tampoco arranca si `upload-path`,
`processed-path` o `failed-path` apuntan al mismo directorio que `watch-path`: el archivo escrito
allí sería detectado otra vez por el vigilante y se reprocesaría en bucle.

### 3.5 Alternativa: argumentos de línea de comandos

Útil para pruebas rápidas. Tiene prioridad sobre el archivo de configuración.

```bash
java -jar bopos-service-ciclicos.jar \
  --csv.watch-path=/data/input \
  --csv.upload-path=/data/upload \
  --csv.processed-path=/data/processed \
  --csv.failed-path=/data/failed \
  --server.port=8085
```

```cmd
java -jar bopos-service-ciclicos.jar ^
  --csv.watch-path=C:\Bopos\input ^
  --csv.upload-path=C:\Bopos\upload ^
  --csv.processed-path=C:\Bopos\processed ^
  --csv.failed-path=C:\Bopos\failed
```

### 3.6 Alternativa: variables de entorno

```bash
export CSV_WATCH_PATH=/data/input
export CSV_UPLOAD_PATH=/data/upload
export CSV_PROCESSED_PATH=/data/processed
export CSV_FAILED_PATH=/data/failed
export SERVER_PORT=8085
java -jar target/bopos-service-ciclicos.jar
```

### 3.7 En desarrollo

```bash
mvn spring-boot:run
```

Toma el `config/application.properties` de la raíz del proyecto.

### 3.8 Como demonio con systemd (Linux)

`/etc/systemd/system/bopos-service-ciclicos.service`:

> ⚠️ **`WorkingDirectory=` es obligatorio y debe ser la carpeta que contiene `config/`.** Sin esa
> línea, systemd arranca el proceso en `/` y el archivo de configuración se ignora en silencio.

```ini
[Unit]
Description=Bopos Service Ciclicos
After=network.target

[Service]
User=bopos
# OBLIGATORIO: carpeta que contiene config/application.properties.
# Sin esto el archivo de configuracion NO se lee y se usan las rutas por defecto.
WorkingDirectory=/opt/bopos-service-ciclicos
ExecStart=/usr/bin/java -jar /opt/bopos-service-ciclicos/bopos-service-ciclicos.jar
SuccessExitStatus=143
Restart=always
RestartSec=10

[Install]
WantedBy=multi-user.target
```

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now bopos-service-ciclicos
sudo journalctl -u bopos-service-ciclicos -f
```

## 4. Configuración

**Ninguna ruta está codificada en el JAR.** Cualquiera de las propiedades de la tabla se puede
definir en `config/application.properties`, junto al JAR.

Cuando una misma propiedad aparece en varios sitios, gana la de más arriba:

1. Argumento de línea de comandos: `--csv.watch-path=/data/input`
2. Variable de entorno: `CSV_WATCH_PATH=/data/input`
3. **`config/application.properties` junto al JAR** ← el mecanismo de operación normal
4. Valores por defecto empaquetados en `src/main/resources/application.yml`

La columna "Defecto" es el valor del punto 4: lo que aplica si nadie configura nada. Las rutas
relativas (`./input`) se resuelven contra el directorio de trabajo del proceso.

| Propiedad | Variable de entorno | Defecto | Descripción |
|---|---|---|---|
| `csv.watch-path` | `CSV_WATCH_PATH` | `./input` | **Entrada**: directorio monitoreado, donde llega el CSV descargado del cliente web |
| `csv.upload-path` | `CSV_UPLOAD_PATH` | `./upload` | **Salida**: donde se deja el CSV generado por la APK para subirlo a BoposSuite |
| `csv.processed-path` | `CSV_PROCESSED_PATH` | `./processed` | Histórico de archivos procesados |
| `csv.failed-path` | `CSV_FAILED_PATH` | `./failed` | Cuarentena de archivos con error |
| `csv.file-patterns` | | `*.csv`, `*.CSV` | Patrones glob admitidos |
| `csv.watch-service-enabled` | `CSV_WATCH_SERVICE_ENABLED` | `true` | Usa `WatchService` de Java NIO |
| `csv.polling-ms` | `CSV_POLLING_MS` | `2000` | Periodo del barrido de reconciliación |
| `csv.max-file-bytes` | `CSV_MAX_FILE_BYTES` | `33554432` | Tamaño máximo del CSV de entrada (32 MiB). `0` lo deshabilita |
| `csv.max-upload-bytes` | `CSV_MAX_UPLOAD_BYTES` | `8388608` | Tamaño máximo del CSV que devuelve la APK (8 MiB) |
| `csv.stability.checks` | | `2` | Comprobaciones estables antes de leer |
| `csv.stability.interval-ms` | | `500` | Espera entre comprobaciones |
| `csv.stability.lock-check` | | `true` | Verifica que nadie escriba el archivo |
| `csv.stability.timeout-ms` | | `60000` | Espera máxima a que el archivo se estabilice |
| `csv.intake.workers` | | `2` | Workers de procesamiento en paralelo |
| `csv.intake.queue-capacity` | | `500` | Capacidad de la cola de ingesta |
| `csv.intake.max-attempts` | `CSV_MAX_ATTEMPTS` | `3` | Intentos sobre un mismo archivo antes de dejarlo quieto |
| `csv.format.delimiter` | | `;` | Separador preferente. Si la cabecera separa mejor con `;`, `,`, tab o `|`, se usa ese |
| `csv.format.charset` | | `UTF-8` | Codificación del archivo |
| `csv.format.header` | | `true` | La primera línea es la cabecera |
| `csv.format.fail-on-malformed-row` | | `false` | Rechaza el archivo si una fila es irregular |
| `csv.format.message-type` | | `CICLICOS_CSV` | Tipo lógico publicado en el JSON |
| `csv.format.max-rows` | `CSV_MAX_ROWS` | `200000` | Filas máximas por archivo. `0` lo deshabilita |
| `websocket.endpoint` | `WEBSOCKET_ENDPOINT` | `/socket` | Path del WebSocket |
| `websocket.max-text-message-size` | | `12582912` | Tamaño máximo de un mensaje, en ambos sentidos. Debe superar con margen a `csv.max-upload-bytes` |
| `websocket.heartbeat.interval-ms` | | `20000` | Periodo del ping |
| `websocket.heartbeat.idle-timeout-ms` | | `90000` | Expulsión por inactividad |
| `websocket.auth.enabled` | `WEBSOCKET_AUTH_ENABLED` | `false` | Autenticación de APK (simulada) |
| `websocket.ack.enabled` | `WEBSOCKET_ACK_ENABLED` | `false` | Exige ACK a la APK. Sólo con una APK que lo responda |
| `websocket.ack.timeout-ms` | | `30000` | Espera antes de reenviar un mensaje sin confirmar |
| `websocket.pending.enabled` | | `true` | Retiene lo difundido para entregarlo a las APK que estaban desconectadas |
| `websocket.pending.path` | | `pending` | Carpeta del spool, relativa al directorio de trabajo |
| `websocket.pending.retention-ms` | | `86400000` | Edad máxima de un conteo retenido (24 h) |
| `websocket.pending.max-messages` | | `200` | Tope de conteos retenidos |
| `websocket.pending.sweep-interval-ms` | | `15000` | Periodo del barrido de reintento y purga |
| `websocket.pending.max-per-pass` | | `20` | Tope de mensajes por APK y pasada |
| `websocket.pending.max-attempts` | | `3` | Envíos por cliente antes de rendirse con un mensaje |
| `websocket.pending.max-bytes` | | `1073741824` | Tope de disco del spool (1 GiB). Complementa al tope por cantidad |
| `count-upload.enabled` | | `true` | Sube a BoposSuite el conteo que devuelve la APK |
| `count-upload.spool-path` | | `upload-spool` | Carpeta de las subidas pendientes de reintento, y en `documentos-creados/` los documentos creados para conteos libres |
| `count-upload.reply-timeout-ms` | | `10000` | Espera del ACK por el desenlace antes de responder "en cola" |
| `count-upload.probe-timeout-ms` | | `5000` | Espera de la comprobación previa de BoposSuite |
| `count-upload.retry-interval-ms` | | `60000` | Periodo del barrido que reintenta las subidas |
| `count-upload.max-attempts` | | `5` | Intentos por conteo antes de dejarlo para gestión manual |
| `count-upload.retention-ms` | | `86400000` | Edad máxima de una subida pendiente (24 h) |
| `count-upload.workers` | | `2` | Subidas simultáneas |
| `count-upload.queue-capacity` | | `64` | Tope de subidas encoladas a la vez |
| `server.port` | `SERVER_PORT` | `8085` | Puerto HTTP/WebSocket |

El separador se comprueba contra la cabecera de cada archivo: el configurado manda salvo
que otro produzca más columnas. Un CSV con coma se lee bien aunque esté configurado `;`,
y al revés; el log deja un WARN diciendo cuál se usó.

El separador detectado viaja a la APK en el campo `delimiter` del mensaje, y la APK devuelve
el conteo con ese mismo separador: BoposSuite empareja el archivo importado con el que
exportó, y no todos sus documentos salen igual. Una APK anterior al campo lo ignora y sigue
devolviendo con coma.

## 5. Cómo probar la detección automática del CSV

Durante esta fase la aplicación que genera los CSV todavía no existe, así que se simula colocando
archivos manualmente. El diseño no depende de esa simulación.

1. Arranca el servicio (sección 3).
2. Copia un CSV de ejemplo al directorio vigilado:

```bash
cp samples/inventario-ciclico.csv ./input/
```

Para simular una copia lenta y comprobar la validación de fin de copia, escribe primero a un
nombre temporal y renombra al final (es lo que hará el sistema origen en producción):

```bash
cp samples/inventario-ciclico.csv ./input/.tmp-inventario && mv ./input/.tmp-inventario ./input/inventario.csv
```

3. Observa los logs. La secuencia esperada es:

```
CSV detectado file=inventario-ciclico.csv origen=WATCH_SERVICE traceId=53b7637b3d0e enCola=1
CSV leido filas=5 columnas=6
JSON generado messageId=d7e51a36-... registros=5 bytes=387
Broadcast completado messageId=d7e51a36-... destinatarios=1 entregados=1 fallidos=0 durationMs=1
Archivo movido a historico file=inventario-ciclico.csv destino=.../processed/inventario-ciclico.csv
Procesamiento completado messageId=d7e51a36-... destino=inventario-ciclico.csv durationMs=110
```

4. Verifica el resultado en disco:

```bash
ls ./input       # vacío
ls ./processed   # inventario-ciclico.csv
```

5. Comprueba el manejo de errores con un archivo inválido:

```bash
cp samples/archivo-invalido.csv ./input/
ls ./failed      # archivo-invalido.csv, el servicio sigue vivo
```

6. Estado del servicio en cualquier momento:

```bash
curl http://localhost:8085/actuator/health | jq
curl http://localhost:8085/actuator/ciclicos | jq
curl http://localhost:8085/actuator/metrics/ciclicos.files.processed | jq
```

Ambos endpoints devuelven las **cuatro rutas** ya resueltas a ruta absoluta, así que sirven para
confirmar en caliente qué configuración está aplicando el servicio sin abrir los logs:

```bash
curl -s http://localhost:8085/actuator/ciclicos | jq '{watchPath, uploadPath, processedPath, failedPath}'
```

`/actuator/health` añade además si cada directorio sigue siendo accesible. El componente `intake`
pasa a `DOWN` si alguno deja de existir o pierde los permisos de escritura, incluida la ruta de
salida.

## 6. Cómo conectarse con un cliente WebSocket para validar el envío

### 6.1 Cliente HTML incluido (lo más rápido)

Abre `docs/websocket-client.html` en el navegador, pulsa **Conectar** y copia un CSV al directorio
vigilado. El JSON aparece en el panel. La casilla "responder ACK" permite probar el mecanismo de
confirmación cuando se habilite `websocket.ack.enabled`, y la casilla "subir a BoposSuite" añade
`inventoryXml` al conteo de vuelta para ejercitar el camino completo.

### 6.2 Desde la terminal con websocat

```bash
websocat "ws://localhost:8085/socket?clientId=apk-prueba-01"
# en otra terminal:
cp samples/inventario-ciclico.csv ./input/
```

Con `wscat`:

```bash
wscat -c "ws://localhost:8085/socket?clientId=apk-prueba-01"
```

### 6.3 Desde Python

```python
# pip install websocket-client
import websocket
ws = websocket.create_connection("ws://localhost:8085/socket?clientId=apk-prueba-01")
print(ws.recv())
```

### 6.4 Desde una APK Android (OkHttp)

```kotlin
val request = Request.Builder()
    .url("ws://<host>:8085/socket?clientId=$deviceId")
    .build()

OkHttpClient().newWebSocket(request, object : WebSocketListener() {
    override fun onMessage(webSocket: WebSocket, text: String) {
        val mensaje = JSONObject(text)          // messageId, type, sourceFile, recordCount, records
        // Confirmación opcional, disponible cuando se habilite websocket.ack.enabled
        // webSocket.send("""{"type":"ACK","messageId":"${mensaje.getString("messageId")}"}""")
    }
})
```

### 6.5 Verificar quién está conectado

```bash
curl http://localhost:8085/actuator/ciclicos | jq '.clients'
```

## 7. Contrato del mensaje JSON (bajada: servicio → APK)

```json
{
  "messageId": "d7e51a36-562d-4dbe-9652-5d293a08faca",
  "type": "CICLICOS_CSV",
  "schemaVersion": "1.0",
  "sourceFile": "inventario-ciclico.csv",
  "generatedAt": "2026-08-04T20:47:22.610Z",
  "recordCount": 5,
  "columns": ["codigo", "descripcion", "ubicacion", "cantidad_sistema", "cantidad_contada", "fecha_conteo"],
  "records": [
    {
      "codigo": "1001", "descripcion": "Arroz Diana 1kg", "ubicacion": "BOD-A-01",
      "cantidad_sistema": "120", "cantidad_contada": "118", "fecha_conteo": "2026-08-04"
    },
    {
      "codigo": "1002", "descripcion": "Aceite Premier 900ml", "ubicacion": "BOD-A-02",
      "cantidad_sistema": "80", "cantidad_contada": "80", "fecha_conteo": "2026-08-04"
    }
  ],
  "ackRequired": false
}
```

Los valores viajan como texto: el servicio no infiere tipos del CSV, la APK interpreta según el
tipo de archivo. El `messageId` se deriva del contenido del archivo: reprocesarlo produce el mismo
identificador, así que la APK reconoce el duplicado en lugar de contar dos veces.

### 7.1 Lo que se difunde sin APK conectadas no se pierde

El broadcast escribe en los sockets abiertos en ese instante. El servicio retiene además cada
mensaje en `websocket.pending.path` y lo entrega a cada APK que se conecte y no lo tenga, dentro de
la ventana de `websocket.pending.retention-ms`. Un conteo depositado de noche, con todas las PDA en
la base, llega a la primera que encienda por la mañana.

Con `websocket.ack.enabled=true` el criterio se endurece: escribir en el socket deja de contar como
entregado y el servicio reenvía cada `websocket.ack.timeout-ms` hasta que llegue

```json
{"type": "ACK", "messageId": "d7e51a36-…"}
```

o hasta agotar `websocket.pending.max-attempts`, momento en el que queda un `ERROR` en el log. **Sólo
habilitarlo con una versión de la APK que responda el ACK**: una que no lo haga dejaría todos sus
envíos en reintento.

Cuántos mensajes hay retenidos se consulta en `/actuator/ciclicos` (`pendingMessages`) y en la
métrica `ciclicos.pending.delivered`.

## 8. Camino de retorno: el conteo que devuelve la APK

Cuando la APK termina el conteo (paso 7 del esquema), envía el CSV ya armado por el mismo
WebSocket. El servicio lo escribe en `csv.upload-path` y, si el mensaje trae el documento XML, lo
sube él mismo a BoposSuite (paso 8). Sin XML, o con `count-upload.enabled=false`, el archivo se
queda en la carpeta y lo sube el operador.

### 8.1 Mensaje que envía la APK

```json
{
  "type": "COUNT_RESULT_CSV",
  "messageId": "d7e51a36-562d-4dbe-9652-5d293a08faca",
  "fileName": "conteo-10090.csv",
  "content": "codigo;cantidad_contada\n1001;118\n1002;80\n",
  "inventoryXml": "<Inventory>…</Inventory>",
  "businessUnitReferenceId": "115",
  "physicalCountDocumentId": "10072"
}
```

| Campo | Obligatorio | Descripción |
|---|---|---|
| `type` | sí | Debe ser exactamente `COUNT_RESULT_CSV` |
| `content` | sí | CSV completo, tal cual debe quedar en el archivo |
| `fileName` | no | Nombre propuesto. Si falta se usa `conteo.csv` |
| `messageId` | no | Se devuelve en la confirmación para correlacionar |
| `inventoryXml` | no | Documento ARTS para BoposSuite con todas las líneas: solo las contadas llevan `DispatchGuideNumber`, y BoposSuite deja como están las demás. Sin él el conteo sólo se escribe en la carpeta |
| `businessUnitReferenceId` | no | Tienda, necesaria para cerrar el documento |
| `physicalCountDocumentId` | no | Documento, necesario para cerrarlo. Vacío si el servicio debe crearlo |
| `documentReferenceText` | no | Referencia del documento a crear. Con ella y sin `physicalCountDocumentId`, el servicio crea el documento |
| `longDescription` | no | Descripción del documento a crear. Si viene vacía no se manda a BoposSuite |
| `percentageDeviation` | no | Umbral de desviación por línea del documento a crear |

**Conteo libre sin documento.** La APK crea el conteo sin llamar a BoposSuite y lo devuelve con
`physicalCountDocumentId` vacío, los tres campos de creación y un `messageId` estable. Antes de
subir, el servicio llama a `createCycleCountDocument`, anota el documento contra ese `messageId`
en `count-upload.spool-path/documentos-creados/` y escribe el identificador en el
`DocumentIdentifier` vacío del XML. Un reenvío del mismo conteo, o un reintento del barrido,
reutiliza el documento anotado en lugar de crear otro. El CSV de ese conteo llega con `New` en
`Cód. Documento`: el servicio lo escribe tal cual y no lo reescribe con el documento creado. La
APK lo nombra con la fecha de creación del conteo (`ConteoCiclico_New_20260915-1120.csv`) y el
servicio le agrega la de recepción, como a cualquier otro. La creación sigue la misma regla que la
subida: un rechazo deja el conteo en la carpeta y un fallo temporal entra en el spool.

**La cabecera y el orden de las columnas los decide la APK.** El servicio no impone esquema ni
valida el contenido: escribe lo que recibe. Lo mismo con `inventoryXml`: se reenvía sin
interpretarlo, porque armarlo aquí obligaría a reimplementar en Java el mapeo que ya vive en el
dispositivo, y dos copias de eso se desincronizan.

### 8.2 Respuesta del servicio

Siempre responde, acepte o rechace. Sin esa confirmación la APK no puede distinguir "entregado" de
"perdido".

```json
{"type": "COUNT_RESULT_ACK", "status": "OK", "messageId": "d7e51a36-…", "file": "conteo-10090_20260805-124930-812.csv",
 "destino": "BOPOSSUITE", "cerrado": true, "actualizados": 42, "insertados": 0, "descartados": 0, "detalle": "ok"}
```

```json
{"type": "COUNT_RESULT_ACK", "status": "ERROR", "messageId": "d7e51a36-…", "reason": "el conteo recibido no trae contenido CSV"}
```

Con `status: "ERROR"` el archivo **no** se escribió y la APK debe conservar el conteo y reintentar.

Con `status: "OK"` el CSV ya está en disco y los campos del desenlace dicen qué pasó con la subida:

| Campo | Descripción |
|---|---|
| `destino` | `BOPOSSUITE` subido, `EN_COLA` esperando reintento, `ARCHIVO` en la carpeta para gestión manual |
| `cerrado` | `true` si `finalizeCycleCountDocument` completó |
| `desviados` | Artículos fuera del umbral de desviación. Si viene, hay que recontar y el documento sigue abierto |
| `actualizados`, `insertados`, `descartados` | Líneas que BoposSuite actualizó, creó e ignoró |
| `fallidos` | Artículos que BoposSuite no pudo procesar |
| `reintentando` | `true` si el conteo sigue en cola de reintento |
| `detalle` | Mensaje del servicio, para el log y para el operario |
| `path` | Ruta del CSV, sólo cuando no llegó a subirse |
| `documentoId` | Documento que el servicio creó para un conteo libre. Viene también en `COUNT_UPLOAD_RESULT` |

**Nunca se manda `forceFinalize`.** Saltarse el umbral de desviación es una decisión de persona y
este es un proceso desatendido: con artículos desviados el documento queda abierto.

### 8.2.1 BoposSuite no contesta: `SIN_SUITE`

Antes de tocar un conteo que trae documento XML, el servicio comprueba que BoposSuite responde
(`count-upload.probe-timeout-ms`). Si no responde, el conteo **no se escribe en `upload/` y no
entra en el spool de reintentos**, y el ACK lo dice:

```json
{"type": "COUNT_RESULT_ACK", "status": "OK", "destino": "SIN_SUITE", "detalle": "BoposSuite no contesta desde el PC"}
```

Decide el operario desde la APK, porque los dos caminos se excluyen: conservar el conteo en el
dispositivo para reintentar, o entregarlo como archivo. Si el servicio dejara el CSV en la
carpeta mientras el conteo sigue vivo en el dispositivo, alguien podría cargarlo a mano y el
conteo entraría dos veces.

La entrega como archivo es el mismo mensaje sin `inventoryXml`: sin documento no hay nada que
subir, el servicio solo escribe el CSV y responde `destino: "ARCHIVO"`.

### 8.2.1 Aviso tardío: `COUNT_UPLOAD_RESULT`

La subida no corre en el hilo del WebSocket: son dos llamadas SOAP encadenadas y dejarían muda la
sesión de esa APK mientras duren. El ACK espera el desenlace como mucho
`count-upload.reply-timeout-ms`; si tarda más responde `destino: "EN_COLA"` y el resultado llega
después en un mensaje aparte, con los mismos campos:

```json
{"type": "COUNT_UPLOAD_RESULT", "status": "OK", "messageId": "d7e51a36-…", "destino": "BOPOSSUITE", "cerrado": true}
```

Una APK que no conozca este tipo puede ignorarlo: el ACK ya le dijo que el conteo estaba a salvo.

### 8.2.2 Reintentos

Un rechazo de BoposSuite (documento cerrado, datos inválidos) no se reintenta: repetirlo daría el
mismo rechazo. Un fallo temporal (servidor caído, sin red, respuesta ilegible) sí: el conteo queda
en `count-upload.spool-path`, sobrevive a un reinicio del servicio y el barrido lo reintenta cada
`count-upload.retry-interval-ms` hasta `count-upload.max-attempts` o hasta que venza
`count-upload.retention-ms`. Agotado, queda un `ERROR` en el log y el CSV espera en
`csv.upload-path`. Cuántas subidas hay pendientes se consulta en `/actuator/ciclicos`
(`pendingUploads`).

### 8.3 Nombre del archivo generado

`conteo-10090.csv` → `conteo-10090_20260805-124930-812.csv`

La marca de tiempo conserva la trazabilidad con el CSV descargado y evita que un recuento del mismo
documento pise al anterior. Nunca se sobrescribe nada: si dos APK envían en el mismo milisegundo, la
segunda recibe un sufijo numérico.

### 8.4 Garantías

- **Escritura atómica.** El CSV se construye como temporal y se traslada al nombre definitivo de una
  sola vez. En el directorio de salida nunca aparece un archivo a medio escribir, que es justo lo que
  el operador podría subir sin darse cuenta.
- **Sin escape de directorio.** El `fileName` se depura: se descarta cualquier componente de ruta y
  los caracteres que el sistema de archivos interpreta. Un `../../etc/passwd.csv` acaba como
  `passwd_<marca>.csv` dentro de `csv.upload-path`.
- **Tope de tamaño.** `csv.max-upload-bytes` (8 MiB por defecto), medido en bytes codificados.
  `websocket.max-text-message-size` (12 MiB) debe quedar **holgadamente por encima**: el CSV viaja
  dentro de un JSON que lo infla al escapar saltos de línea y comillas, y si el transporte corta
  primero la APK recibe un cierre `1009` sin explicación en vez de un `COUNT_RESULT_ACK` con el
  motivo. El servicio avisa en el log al arrancar si los dos valores no dejan margen.

### 8.5 Probarlo a mano

Con el cliente HTML incluido (`docs/websocket-client.html`) hay un panel para enviar un conteo de
prueba, con o sin `inventoryXml`; el desenlace de la subida se desglosa en el log, igual que el
`COUNT_UPLOAD_RESULT` que llega después. Desde Python:

```python
import json, websocket
ws = websocket.create_connection("ws://localhost:8085/socket?clientId=apk-prueba")
ws.send(json.dumps({
    "type": "COUNT_RESULT_CSV",
    "messageId": "prueba-1",
    "fileName": "conteo-10090.csv",
    "content": "codigo;cantidad_contada\n1001;118\n",
}))
print(ws.recv())   # {"type":"COUNT_RESULT_ACK","status":"OK",...}
```

El archivo aparece en `csv.upload-path`. Contadores: `ciclicos.uploads.received`,
`ciclicos.uploads.sent`, `ciclicos.uploads.retries`, `ciclicos.uploads.abandoned` y
`ciclicos.uploads.failed`.

## 9. Pruebas

```bash
mvn test
```

Cobertura de los componentes críticos (191 pruebas):

| Suite | Qué valida |
|---|---|
| `CsvWatcherServiceTest` | Detección real vía `WatchService`, filtrado por patrón, no duplicación, detección continua |
| `DirectorySweeperTest` | Barrido inicial, recuperación de eventos perdidos, directorio inexistente sin caída |
| `FileStabilityCheckerTest` | Fin de copia, espera de copias en curso, timeout, archivo vacío, archivo desaparecido |
| `CsvParserTest` | Cabecera, comillas, BOM, líneas vacías, filas irregulares, delimitador configurado y detectado, sin cabecera, archivo vacío |
| `JsonConverterTest` | Sobre completo, unicidad del `messageId`, tipo configurable, ACK, serialización ISO-8601 |
| `FileMoverServiceTest` | Movimiento al histórico, no borrado, colisión de nombres, cuarentena, creación de destino |
| `ClientSessionManagerTest` | Conexiones simultáneas, desconexión, expulsión de muertas e inactivas, metadatos |
| `BroadcastServiceTest` | Broadcast, confirmación por cliente, aislamiento de fallos, expulsión del cliente caído |
| `CsvProcessingServiceTest` | Flujo completo, orden envío→archivado, cuarentena, formato no soportado, lotes |
| `UploadFileWriterTest` | Camino de retorno: marca de tiempo, codificación, escape de directorio, no sobrescritura, sin temporales, escritura concurrente |
| `CountResultReceiverTest` | Contrato del conteo devuelto: confirmación, contenido vacío, tope en bytes, fallo de escritura |
| `CountResultUploadTest` | Qué le cuenta el ACK a la APK: subido y cerrado, reconteo pendiente, rechazo definitivo, fallo temporal en cola, conteo sin XML |
| `CountUploadClientTest` | Diálogo con BoposSuite: cierre sólo sin desviación, desviados como texto y como estructura, prefijos de espacio de nombres, respuesta ilegible que no se confunde con éxito, rechazo que no se reintenta |
| `CountUploadServiceTest` | Subida fuera del hilo del WebSocket, spool de reintento, abandono por intentos y por edad, aviso tardío del desenlace, no subir dos veces el mismo conteo |
| `PendingUploadStoreTest` | Subidas pendientes: supervivencia a un reinicio, cuenta de intentos, descarte de lo incompleto o ilegible |
| `SpoolFilesTest` | Escritura atómica sin temporales sueltos, apartado sin pisar lo que ya estaba, identificadores que no escapan del spool |
| `FileIntakeQueueTest` | Conteo de intentos, reinicio por cambio de contenido, bloqueo tras agotarlos |
| `PendingMessageTest` | Criterio de pendiente: cliente desconocido, entrega sin ACK, reintento del fallido, espera y agotamiento del ACK, vencimiento por edad |
| `FilePendingMessageStoreTest` | Spool en disco: difusión sin clientes, persistencia del ACK, supervivencia a un reinicio, purga por edad y por tope, reproceso sin duplicar |
| `PendingDeliveryServiceTest` | Reenvío a la APK que conecta después, no reenvío de lo ya entregado, parada ante fallo de escritura, orden cronológico, sin entrega duplicada cuando el handshake y el barrido coinciden |
| `PendingDisabledContextTest` | Con `websocket.pending.enabled=false` el servicio arranca sin spool y vuelve al tracker de sólo log |
| `UploadDisabledContextTest` | Con `count-upload.enabled=false` el servicio arranca sin el camino de subida y el conteo se queda en la carpeta |
| `EndToEndIntegrationTest` | Servicio real, los tres caminos: la APK recibe el JSON del CSV depositado, su conteo devuelto aparece en el directorio de subida, y un CSV difundido sin nadie conectado llega a la APK que conecta después |

## 10. Logs

SLF4J + Logback. Consola y archivo rotado en `./logs/bopos-service-ciclicos.log`
(50 MB por archivo, 30 días, tope 2 GB). Cada línea lleva contexto MDC: `traceId`, `file`, `stage`,
`messageId`, `clientId`, `sessionId`.

Seguir un archivo concreto de principio a fin:

```bash
grep "traceId=53b7637b3d0e" logs/bopos-service-ciclicos.log
```

Logs en JSON por línea (para ELK/Loki):

```bash
java -jar target/bopos-service-ciclicos.jar --spring.profiles.active=json
```

Eventos registrados: inicio del servicio, conexión y desconexión de APK, CSV detectado, CSV leído,
JSON generado, envío realizado con destinatarios y fallos, errores, y archivo movido.

## 11. Estructura del proyecto

```
Bopos-service-ciclicos/
├── pom.xml
├── README.md
├── config/
│   └── application.properties   configuración externa: rutas de entrada y salida
├── docs/
│   ├── ARQUITECTURA.md          diseño, decisiones técnicas y justificación
│   └── websocket-client.html    cliente de prueba
├── samples/                     CSV de ejemplo para la simulación
└── src/
    ├── main/java/com/rh/bpc/ciclicos/
    │   ├── config/ watcher/ parser/ websocket/ messaging/
    │   ├── processor/ filemanager/ models/ dto/
    │   └── exceptions/ util/ health/ metrics/
    ├── main/resources/          application.yml, logback-spring.xml
    └── test/java/…              pruebas unitarias e integración
```
