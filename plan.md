# План разработки приложения «Радио няня» (Android, Kotlin)

План построен на основе очищенного ТЗ (требования R1–R18) и разбит на 6 этапов. Каждый этап завершается работающим инкрементом, который можно проверить на реальных устройствах.

---

## 1. Технологический стек и обоснование

| Слой | Выбор | Зачем |
|---|---|---|
| Язык | Kotlin + Coroutines/Flow | Требование R17, современный асинхронный код |
| UI | Jetpack Compose | Быстрый UI для двух ролей |
| Архитектура | MVVM + Clean (упрощённо) | Разделение логики и UI |
| Сеть (команды, сигнализация) | Ktor Server (наблюдатель) + Ktor Client (клиент) по WebSocket | Лёгкий, Kotlin-native, работает в локальной сети |
| Аудио/видео | WebRTC (`io.github.webrtc-sdk:android`) | Низкая задержка, встроенное эхоподавление/шумоподавление |
| QR-генерация | QRCode-Kotlin | Без лишних зависимостей |
| QR-сканирование | ZXing Android Embedded | Проверенная библиотека, CameraX под капотом |
| Фоновая работа | Foreground Service (`foregroundServiceType="microphone"`, `camera` опц.) | Требование R5 (работа с заблокированным экраном) |
| Локальное хранилище | DataStore | Настройки порога громкости, токен и т.п. |
| Разрешения | Accompanist Permissions | Удобный запрос `RECORD_AUDIO`, `CAMERA` |

---

## 2. Этапы разработки

### Этап 0. Подготовка проекта (R1, R17)

**Задачи:**
- Создать Android-проект (minSdk 26, targetSdk 34+).
- Настроить модули: `app`, `core:network`, `core:webrtc`, `feature:observer`, `feature:client`.
- Подключить зависимости (Compose, Ktor, WebRTC, ZXing, QRCode-Kotlin, DataStore).
- Настроить `AndroidManifest.xml`: разрешения `INTERNET`, `ACCESS_NETWORK_STATE`, `RECORD_AUDIO`, `CAMERA`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`.

**Результат:** пустое приложение с двумя экранами-заглушками «Наблюдатель» и «Клиент».

---

### Этап 1. Выбор роли и каркас UI (R1, R3, R4)

**Задачи:**
- Экран выбора роли при первом запуске (Observer / Client), сохраняется в DataStore.
- Навигация Compose между экранами ролей.
- Базовые ViewModel для каждой роли.

**Результат:** можно запустить приложение и выбрать роль, экраны открываются.

---

### Этап 2. Сетевое соединение и QR-подключение (R2, R9, R15, R16)

**Задачи:**
- **Наблюдатель:**
  - Запустить встроенный Ktor-сервер (WebSocket + HTTP для health-check) на случайном свободном порту.
  - Сгенерировать токен сессии (UUID).
  - Сформировать строку `ip|port|token`, отрисовать QR (QRCode-Kotlin) на экране.
- **Клиент:**
  - Экран сканирования QR (ZXing).
  - Парсинг строки, подключение по WebSocket с передачей токена.
  - Ping/Pong для контроля соединения, автопереподключение при обрыве.
- Обмен тестовыми сообщениями (`HELLO`, `PING`, `PONG`).

**Результат:** клиент по QR-коду подключается к наблюдателю, видит статус «Подключено».

---

### Этап 3. Фоновая работа наблюдателя (R5, R6)

**Задачи:**
- Foreground Service с типом `microphone` и постоянным уведомлением.
- Запуск сервиса только после явного действия пользователя (требование Android 14+).
- Запрос `POST_NOTIFICATIONS` и `RECORD_AUDIO`.
- Запрос на отключение оптимизации батареи (`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`).
- Проверка поведения при заблокированном экране: сервис жив, WebSocket-соединение не рвётся.

**Результат:** наблюдатель держит соединение и сервис живыми при выключенном экране (проверить на 2–3 реальных устройствах).

---

### Этап 4. Аудиоканал (R10, R11, R12)

**Задачи:**
- **WebRTC на наблюдателе:**
  - `AudioTrack` с микрофона (16 кГц моно, эхоподавление включено).
  - `PeerConnection` + сигнализация через WebSocket (обмен SDP/ICE).
- **WebRTC на клиенте:**
  - Приём аудиопотока и воспроизведение (режим «слушать»).
  - Отправка собственного аудиопотока (режим «говорить») — кнопка PTT либо постоянный канал.
- **Видео (уточнить в открытых вопросах):**
  - Если «смотреть» = видео: `VideoTrack` с камеры наблюдателя (Camera2/CameraX → WebRTC).
  - Если «смотреть» = стрим кадров: упрощённый вариант через WebSocket + JPEG/WebP.
- Индикатор уровня громкости на клиенте (визуальная шкала).

**Результат:** клиент слышит наблюдателя, может говорить; при согласовании — видит видео.

---

### Этап 5. Анализ громкости и уведомления (R7, R8)

**Задачи:**
- **Наблюдатель:**
  - В сервисе — корутина, читающая амплитуду из `AudioRecord` (или `AudioStats` WebRTC) каждые 100–200 мс.
  - Сглаживание (скользящее среднее) для отсечения случайных всплесков.
  - Порог громкости настраивается в UI наблюдателя и сохраняется в DataStore.
  - При превышении порога — отправка события `ALERT` клиенту по WebSocket (с антидребезгом, например не чаще раза в 10 с).
- **Клиент:**
  - Приём `ALERT` → локальное уведомление + вибрация + звук (настраиваемо).
  - Экран настроек уведомлений на клиенте.

**Результат:** при громком звуке у наблюдателя клиент получает уведомление.

---

### Этап 6. Управление и телеметрия (R13, R14)

**Задачи:**
- **Фонарик (R13):**
  - Команда `TORCH_ON` / `TORCH_OFF` от клиента по WebSocket.
  - Наблюдатель через `CameraManager.setTorchMode()` включает/выключает фонарик (в том же Foreground Service).
  - Обратная связь клиенту об успехе/ошибке (нет камеры, нет разрешения).
- **Заряд батареи (R14):**
  - Наблюдатель слушает `ACTION_BATTERY_CHANGED` (sticky intent) и шлёт `BATTERY <percent>` клиенту при изменении (или раз в 30 с).
  - Клиент отображает заряд в шапке экрана.

**Результат:** клиент видит заряд наблюдателя и управляет фонариком.

---

### Этап 7. Стабилизация и релиз

**Задачи:**
- Обработка ошибок сети и автопереподключение WebRTC.
- Тесты на 3+ устройствах, ночной прогон (8–10 часов) для проверки энергопотребления.
- Оптимизация: снижение частоты анализа громкости при отсутствии клиента, остановка WebRTC при отключении.
- Инструкция для пользователя (как подключить QR, как разрешить фоновую работу на разных вендорах — Xiaomi, Samsung и т.п.).
- Внутренний релиз APK (debug/release).

**Результат:** готовый к использованию APK.

---

## 3. Связь этапов с требованиями ТЗ

| ID | Требование | Этап |
|---|---|---|
| R1 | Android-приложение | 0 |
| R2 | Клиент-сервер | 2 |
| R3 | Роль наблюдателя | 1, 3–6 |
| R4 | Роль клиента | 1, 2, 4–6 |
| R5 | Работа с заблокированным экраном | 3 |
| R6 | Энергосбережение | 3, 7 |
| R7 | Анализ громкости | 5 |
| R8 | Уведомление по громкости | 5 |
| R9 | Подключение клиента | 2 |
| R10 | Клиент смотрит | 4 |
| R11 | Клиент слушает | 4 |
| R12 | Клиент говорит | 4 |
| R13 | Фонарик | 6 |
| R14 | Заряд батареи | 6 |
| R15 | Локальная сеть | 2 |
| R16 | QR-код | 2 |
| R17 | Kotlin | 0 |
| R18 | План разработки | этот документ |

---

## 4. Ориентировочные сроки (для одного разработчика)

| Этап | Длительность |
|---|---|
| 0. Подготовка | 0,5 дня |
| 1. Роли и каркас UI | 1 день |
| 2. Сеть и QR | 2–3 дня |
| 3. Фоновая работа | 2 дня |
| 4. Аудио (WebRTC) | 4–5 дней |
| 5. Громкость и уведомления | 2 дня |
| 6. Фонарик и заряд | 1–2 дня |
| 7. Стабилизация | 3–4 дня |
| **Итого** | **~16–20 рабочих дней** |

Видео (если «смотреть» = видео) может добавить ещё 3–5 дней.

---

## 5. Риски и способы снижения

| Риск | Влияние | Митигация |
|---|---|---|
| Система убивает Foreground Service на некоторых вендорах (Xiaomi, Huawei) | Высокое | Инструкция по отключению оптимизации батареи; проверка на реальных устройствах; `START_STICKY` + перезапуск |
| Ограничения Android 14+ на запуск `microphone`-сервиса из фона | Высокое | Запуск только из UI; чёткий UX-сценарий |
| WebRTC сложен в отладке на локальной сети | Среднее | Использовать `iceServers = emptyList()`, host-кандидаты; логирование SDP |
| Энергопотребление при длительной работе | Среднее | Низкая частота дискретизации, отключение анализа без клиента, ночной тест |
| Неоднозначность требования «смотреть» | Среднее | Уточнить до этапа 4 (см. открытые вопросы из ТЗ) |

---

## 6. Открытые вопросы, которые нужно закрыть до этапа 4

- «Смотреть» = видеопоток с камеры или что-то другое?
- Фонарик управляется только с клиента или также локально?
- Уведомление о громкости приходит только на клиент, или дублируется на наблюдателе?
- Нужны ли несколько клиентов на одного наблюдателя?

---

# Этап 2. Сетевое соединение и QR-подключение (детально)

## 1. Цель и результат этапа

**Цель:** клиент по QR-коду находит наблюдателя в локальной сети, устанавливает WebSocket-соединение и поддерживает его живым.

**Результат этапа (definition of done):**
- Наблюдатель поднимает встроенный Ktor-сервер на случайном свободном порту и показывает QR-код.
- Клиент сканирует QR-код, подключается по WebSocket, проходит рукопожатие с проверкой токена.
- Обе стороны видят статус соединения (`Disconnected` / `Connecting` / `Connected` / `Reconnecting`).
- Реализованы Ping/Pong и автопереподключение.
- Есть логирование обмена сообщениями (для отладки).

Требования ТЗ, закрываемые этапом: **R2, R9, R15, R16**.

---

## 2. Разбиение на подзадачи

### 2.1. Наблюдатель: встроенный WebSocket-сервер

**Задачи:**
- Добавить зависимости Ktor Server (CIO-движок) в модуль `feature:observer`.
- Создать класс `SignalingServer` с методами `start()`, `stop()`, `port: Int`.
- Привязаться к `0.0.0.0` на порту `0` (ОС сама выберет свободный порт), затем прочитать реальный порт через `engine.resolvedConnectors()`.
- Установить `WebSockets` плагин с `pingPeriod = 20s`, `timeout = 30s`.
- Маршрут `/ws`, параметр `?token=...` — при несовпадении закрыть соединение с кодом `VIOLATED_POLICY`.
- Управлять жизненным циклом сервера: старт/стоп привязать к экрану наблюдателя (на этом этапе — не к сервису, сервис появится на этапе 3).

**Ключевой фрагмент:**

```kotlin
class SignalingServer(private val expectedToken: String) {
    private var engine: EmbeddedServer<*, *>? = null
    var port: Int = 0; private set
    private val _events = MutableSharedFlow<ServerEvent>()
    val events: SharedFlow<ServerEvent> = _events

    suspend fun start(): Int {
        engine = embeddedServer(CIO, port = 0, host = "0.0.0.0") {
            install(WebSockets) {
                pingPeriod = 20.seconds
                timeout = 30.seconds
                maxFrameSize = Long.MAX_VALUE
                masking = false
            }
            install(ContentNegotiation) { json() }
            routing {
                webSocket("/ws") {
                    val token = call.request.queryParameters["token"]
                    if (token != expectedToken) {
                        close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "bad token"))
                        return@webSocket
                    }
                    _events.emit(ServerEvent.ClientConnected(call.request.origin.remoteHost))
                    try {
                        for (frame in incoming) {
                            if (frame is Frame.Text) {
                                _events.emit(ServerEvent.MessageReceived(frame.readText()))
                            }
                        }
                    } finally {
                        _events.emit(ServerEvent.ClientDisconnected)
                    }
                }
            }
        }.start(wait = false)

        port = engine!!.engine.resolvedConnectors().first().port
        return port
    }

    fun stop() {
        engine?.stop(500, 1000)
        engine = null
    }
}

sealed interface ServerEvent {
    data class ClientConnected(val remote: String) : ServerEvent
    data class MessageReceived(val raw: String) : ServerEvent
    data object ClientDisconnected : ServerEvent
}
```

**Замечания:**
- `resolvedConnectors()` — suspend, вызывать из корутины.
- На Android для сервера достаточно CIO-движка (Netty тяжелее и тянет лишние зависимости).
- Не запускать сервер в `Application.onCreate` — только по действию пользователя (это ещё и пригодится на этапе 3 для Android 14+).

---

### 2.2. Наблюдатель: токен сессии и QR-строка

**Задачи:**
- Генерировать токен как UUID при каждом старте сессии (новый токен = новая сессия).
- Получить локальный IP-адрес наблюдателя в Wi-Fi-сети.
- Собрать строку формата (см. раздел 3).
- Отрисовать QR-код.

**Ключевой фрагмент — определение локального IP:**

```kotlin
fun localWifiIpv4(): String? =
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .firstOrNull { it.isSiteLocalAddress }
        ?.hostAddress
```

**Замечания:**
- Если IP не получен (нет Wi-Fi / только мобильная сеть) — показать пользователю понятную ошибку. В локальной сети обычно нужен Wi-Fi.
- Токен хранить в `DataStore` не нужно — он живёт только в памяти текущей сессии.

---

### 2.3. Наблюдатель: экран с QR-кодом и статусом

**Задачи:**
- Composable-экран: QR-код, IP:порт, токен (в свёрнутом виде), статус `Ожидание / Клиент подключён`, кнопка «Остановить».
- ViewModel: `startSession()`, `stopSession()`, подписка на `events` из `SignalingServer`.
- При подключении клиента — обновить статус и (временно, до этапа 3) показать тост.

**Библиотека для QR:**
```kotlin
// build.gradle
implementation("io.github.g0dkar:qrcode-kotlin:4.1.0")
```
```kotlin
val image = qrcode(data = qrString) { size = 800 }.render()
Image(bitmap = image.toComposeImageBitmap(), contentDescription = "QR")
```

---

### 2.4. Клиент: сканирование QR-кода

**Задачи:**
- Добавить зависимость ZXing Embedded.
- Composable-экран сканирования с `rememberLauncherForActivityResult(ScanContract())`.
- Ограничить формат `QR_CODE`, включить фонарик в сканере (это отдельный фонарик — встроенный в ZXing, не путать с R13, который будет управлять фонариком наблюдателя).
- Парсинг строки в `ConnectionInfo(host, port, token)` с валидацией.
- При ошибке парсинга — показать понятное сообщение и вернуться к сканированию.

**Ключевой фрагмент:**

```kotlin
data class ConnectionInfo(val host: String, val port: Int, val token: String)

fun parseQr(raw: String): ConnectionInfo? {
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    if (uri.scheme != "rn") return null
    val host = uri.host ?: return null
    val port = uri.port.takeIf { it in 1..65535 } ?: return null
    val token = uri.path?.trimStart('/')?.takeIf { it.isNotBlank() } ?: return null
    return ConnectionInfo(host, port, token)
}
```

---

### 2.5. Клиент: WebSocket-клиент с рукопожатием

**Задачи:**
- Добавить Ktor Client (CIO-движок) в модуль `feature:client`.
- Реализовать `SignalingClient.connect(info: ConnectionInfo): Flow<ClientEvent>` — либо suspend-функцию с callback, либо Flow.
- Сразу после подключения отправить `HELLO` с токеном и версией протокола.
- Дождаться `HELLO_ACK` (таймаут 5 с) — иначе разорвать соединение и перейти в `Reconnecting`.
- Запустить приём входящих сообщений и передачу их во Flow.

**Ключевой фрагмент:**

```kotlin
class SignalingClient {
    private val http = HttpClient(CIO) { install(WebSockets) }

    fun connect(info: ConnectionInfo): Flow<ClientEvent> = flow {
        val session = http.webSocketSession(
            urlString = "ws://${info.host}:${info.port}/ws?token=${info.token}"
        )
        try {
            emit(ClientEvent.Connecting)
            session.send(Frame.Text(Json.encodeToString(HelloEnvelope(token = info.token))))
            emit(ClientEvent.AwaitingAck)

            withTimeout(5.seconds) {
                while (true) {
                    val frame = session.incoming.receive() as? Frame.Text ?: continue
                    val msg = Json.decodeFromString<Envelope>(frame.readText())
                    if (msg.type == "hello_ack") {
                        emit(ClientEvent.Connected(serverVersion = msg.payload["version"] ?: "?"))
                        break
                    }
                }
            }
            // основной цикл чтения
            for (frame in session.incoming) {
                if (frame is Frame.Text) {
                    emit(ClientEvent.Message(frame.readText()))
                }
            }
            emit(ClientEvent.Disconnected(reason = "eof"))
        } catch (t: Throwable) {
            emit(ClientEvent.Disconnected(reason = t.message ?: t::class.simpleName.orEmpty()))
        } finally {
            runCatching { session.close() }
        }
    }
}
```

---

### 2.6. Клиент: экран подключения и статус

**Задачи:**
- Composable-экран с состояниями: `Idle` (кнопка «Сканировать QR»), `Connecting`, `Connected` (IP:порт, версия сервера), `Reconnecting` (обратный отсчёт), `Error` (причина + кнопка повтора).
- ViewModel держит `StateFlow<ConnectionState>`.
- При успешном подключении сохранить последний `ConnectionInfo` в `DataStore` (для быстрого переподключения при следующем запуске, без повторного сканирования — опционально).

---

### 2.7. Протокол сообщений (JSON-конверт)

Определить общий конверт для всех сообщений (пригодится на всех следующих этапах):

```kotlin
@Serializable
data class Envelope(
    val type: String,
    val ts: Long = System.currentTimeMillis(),
    val payload: Map<String, String> = emptyMap()
)
```

Минимальный набор сообщений этапа 2:

| type | Направление | payload | Назначение |
|---|---|---|---|
| `hello` | client → server | `token`, `version` | Рукопожатие |
| `hello_ack` | server → client | `version`, `device_name` | Подтверждение |
| `ping` | обе стороны | `ts` | Проверка жизни |
| `pong` | обе стороны | `ts` | Ответ |
| `error` | server → client | `code`, `message` | Ошибка |

Правило: любое незнакомое `type` игнорировать с логированием, не рвать соединение.

---

### 2.8. Ping/Pong и контроль соединения

**Задачи:**
- Сервер: `pingPeriod = 20s` (встроенно в Ktor WebSockets) уже покрывает большую часть.
- Клиент: собственный Ping каждые 15 с; если 2 Ping подряд без Pong — считать соединение мёртвым, перейти в `Reconnecting`.
- Наблюдатель дополнительно раз в 5 с проверяет, есть ли активная сессия; если нет — статус `Ожидание`.

---

### 2.9. Автопереподключение

**Задачи:**
- Клиент: экспоненциальный backoff (1s, 2s, 4s, 8s, макс 30s).
- Переподключаться к **тому же** `host:port` — если сервер не перезапускался, всё сработает.
- После 5 неудач — вернуть пользователя на экран сканирования с подсказкой «Проверьте, что наблюдатель запущен в той же Wi-Fi-сети».
- Наблюдатель: не требовать повторного сканирования после обрыва — токен тот же, пока сессия жива.

---

## 3. Формат QR-строки

Рекомендуемый короткий вариант (меньше плотность QR → быстрее сканирование):

```
rn://<host>:<port>/<token>
```

Пример:
```
rn://192.168.1.10:54721/550e8400-e29b-41d4-a716-446655440000
```

Правила:
- `scheme` — строго `rn` (защита от случайных QR из других приложений).
- `host` — IPv4 (валидировать как IPv4; IPv6 отложить).
- `port` — 1..65535.
- `token` — UUID v4, 36 символов.

Допустимо добавить версию протокола как query-параметр `?v=1`, если планируются будущие изменения протокола; на этом этапе можно не включать.

---

## 4. Приёмочные критерии этапа

1. Наблюдатель запускает сессию → на экране появляется валидный QR-код, IP и порт отображаются.
2. Клиент сканирует QR → в течение 3 секунд переходит в состояние `Connected` на том же устройстве (локально, через Wi-Fi).
3. Клиент с неверным токеном (вручную подменённый QR) → сервер закрывает соединение, клиент показывает ошибку.
4. Выключение Wi-Fi на наблюдателе → клиент в течение ~20 секунд переходит в `Reconnecting`, затем — обратно в `Connected` после восстановления.
5. Убийство процесса наблюдателя → клиент переходит в `Reconnecting`, после 5 попыток показывает сообщение об ошибке.
6. Логи обеих сторон содержат trace обмена (hello/hello_ack/ping/pong).
7. Работает на 2+ физических устройствах в одной Wi-Fi-сети (разные вендоры — минимум Xiaomi и Samsung).

---

## 5. План тестирования этапа

| Тест | Как воспроизвести | Ожидание |
|---|---|---|
| Нормальное подключение | Сканировать QR с наблюдателя | `Connected` < 3 с |
| Неверный токен | Подменить токен в QR-строке | Соединение закрыто, ошибка на клиенте |
| Обрыв Wi-Fi у клиента | Выключить Wi-Fi на 10 с | `Reconnecting` → `Connected` |
| Обрыв Wi-Fi у наблюдателя | Выключить Wi-Fi на 10 с | `Reconnecting` → `Connected` (после восстановления) |
| Убийство приложения наблюдателя | `adb shell am force-stop ...` | Клиент уходит в `Reconnecting`, затем `Error` |
| Повторный запуск наблюдателя | Перезапустить сессию | Новый токен, клиент требует повторного сканирования |
| Сканирование «чужого» QR | Сканировать QR из другого приложения | Ошибка парсинга, возврат на экран сканирования |
| Нет Wi-Fi у наблюдателя | Включить только мобильные данные | Понятная ошибка на экране наблюдателя, QR не показывается |

---

## 6. Риски этапа и их снижение

| Риск | Митигация |
|---|---|
| Android-фаервол / изоляция клиентов в Wi-Fi (AP isolation) | Явно предупредить пользователя в UI; проверка на реальном роутере |
| Ktor Server CIO на Android — нестабильность на некоторых прошивках | Держать зависимость изолированной в модуле; при проблемах — переключиться на `ktor-server-android` или Netty |
| Порт `0` не всегда возвращает корректный `resolvedConnectors()` на Android | Проверить на 2+ устройствах; при необходимости — подбирать порт вручную (перебор из диапазона 50000–60000) |
| Плотный QR из-за длинного токена | UUID v4 → 36 символов, приемлемо; при желании — base64url 16 байт = 22 символа |
| Клиент сканирует QR, но IP не тот (несколько сетевых интерфейсов) | В `localWifiIpv4()` фильтровать по `isSiteLocalAddress`, при нескольких — выбирать интерфейс Wi-Fi (`wlan0`/`wlan1`) |

---

## 7. Оценка трудозатрат этапа

| Подзадача | Оценка |
|---|---|
| 2.1. Ktor WebSocket-сервер | 4–5 ч |
| 2.2. Токен + IP + QR-строка | 1–2 ч |
| 2.3. Экран наблюдателя с QR | 3 ч |
| 2.4. Сканер QR (ZXing) | 2–3 ч |
| 2.5. WebSocket-клиент + handshake | 4–5 ч |
| 2.6. Экран клиента со статусами | 3 ч |
| 2.7. Протокол Envelope | 1–2 ч |
| 2.8. Ping/Pong | 1–2 ч |
| 2.9. Автопереподключение | 2–3 ч |
| Интеграционное тестирование на устройствах | 3–4 ч |
| **Итого** | **~24–33 ч (~3–4 рабочих дня)** |

---

# Этап 3. Фоновая работа наблюдателя (детально)

## 1. Цель и результат этапа

**Цель:** наблюдатель продолжает работать (держит WebSocket-соединение, готов принимать команды и передавать аудио) при заблокированном экране, с минимальным энергопотреблением.

**Результат этапа (definition of done):**
- Ktor WebSocket-сервер и (в перспективе) WebRTC-сессия живут внутри **Foreground Service** с типом `microphone`.
- Экран можно заблокировать — соединение не рвётся, сервис не убивается.
- Уведомление в статус-баре отображает статус сессии (ожидание/подключён клиент).
- Реализован корректный запрос разрешений и запуск сервиса по явному действию пользователя.
- Учтены ограничения Android 14+ и особенности вендорских прошивок.
- Проведён ночной прогон (8–10 часов) с оценкой расхода батареи.

Требования ТЗ, закрываемые этапом: **R5, R6** (частично — оптимизация под клиента появится на этапе 4).

---

## 2. Ключевая идея архитектуры

На этапе 2 сервер жил в `ViewModel` экрана наблюдателя. На этапе 3 он **переезжает в Foreground Service**, а `ViewModel` становится лишь «пультом» управления: посылает команды `start`/`stop` и наблюдает за состоянием через `StateFlow`, который публикует сервис.

```
┌──────────────────────────────────────────────────────────┐
│  ObserverActivity / ViewModel                            │
│  (UI: QR, статус, кнопки)                                │
│         │  start/stop      ▲ StateFlow<SessionState>     │
│         ▼                  │                             │
│  ObserverForegroundService (START_STICKY)                │
│    ├─ Notification (ongoing)                            │
│    ├─ SignalingServer (Ktor WS) — из этапа 2             │
│    ├─ AudioCapture (этап 4)                              │
│    ├─ VolumeAnalyzer (этап 5)                            │
│    ├─ TorchController (этап 6)                           │
│    └─ BatteryReporter (этап 6)                           │
└──────────────────────────────────────────────────────────┘
```

Важно: сервис — единственный владелец ресурсов (сокет, микрофон, камера). `Activity` не держит ссылок на сервис напрямую — только через `Binder` или через `StateFlow` в `ObserverSessionManager` (синглтон в `Application`).

---

## 3. Разбиение на подзадачи

### 3.1. Разрешения и манифест

**Задачи:**
- В `AndroidManifest.xml` объявить сервис:

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
<uses-permission android:name="android.permission.RECORD_AUDIO" />
<uses-permission android:name="android.permission.CAMERA" />
<uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />

<service
    android:name=".observer.ObserverForegroundService"
    android:exported="false"
    android:foregroundServiceType="microphone|camera" />
```

- `foregroundServiceType` перечисляет **все** типы, которые сервис может использовать. `camera` нужен для фонарика (этап 6), `microphone` — для аудио (этап 4).
- На Android 14+ запуск `microphone`-сервиса **из фона запрещён** — только из видимой Activity. Это учтено в UX (пользователь жмёт «Старт» на экране).

**Результат:** манифест готов, разрешения объявлены.

---

### 3.2. Запрос разрешений в UI

**Задачи:**
- При нажатии «Начать наблюдение» — последовательно запросить:
  1. `POST_NOTIFICATIONS` (обязательно для показа уведомления сервиса на Android 13+).
  2. `RECORD_AUDIO`.
  3. `CAMERA` — можно отложить до этапа 6, если фонарик ещё не реализован.
- Если пользователь отказал — показать объяснение и кнопку «Открыть настройки».
- Если сервис не может работать без разрешения — не запускать его.

**Ключевой фрагмент (Compose):**

```kotlin
@Composable
fun RequestObserverPermissions(onAllGranted: () -> Unit) {
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) onAllGranted()
        else /* показать объяснение */ Unit
    }
    LaunchedEffect(Unit) {
        val required = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        launcher.launch(required.toTypedArray())
    }
}
```

**Замечание:** `POST_NOTIFICATIONS` можно запросить и раньше — при первом запуске приложения, — но лучше запрашивать в момент действия («Начать наблюдение»), чтобы пользователь понимал контекст.

---

### 3.3. Скелет Foreground Service

**Задачи:**
- Создать `ObserverForegroundService : Service()`.
- В `onCreate` — создать NotificationChannel (`importance = LOW`, чтобы не пиликало).
- В `onStartCommand` — `startForeground(id, notification, FOREGROUND_SERVICE_TYPE_MICROPHONE or CAMERA)`.
- Реализовать `onBind` для доступа к `StateFlow` (или использовать синглтон-менеджер — см. 3.4).
- Возвращать `START_STICKY`, чтобы система пересоздала сервис при нехватке памяти.
- В `onDestroy` — остановить Ktor-сервер, закрыть сокеты, освободить ресурсы.

**Ключевой фрагмент:**

```kotlin
class ObserverForegroundService : Service() {

    private lateinit var server: SignalingServer
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf(); return START_NOT_STICKY
        }
        val notification = buildNotification(state = "Ожидание клиента")
        startForeground(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        )

        scope.launch {
            val token = UUID.randomUUID().toString()
            server = SignalingServer(token)
            val port = server.start()
            ObserverSessionManager.onSessionStarted(
                token = token,
                port = port,
                ip = localWifiIpv4().orEmpty()
            )
            server.events.collect { event ->
                when (event) {
                    is ServerEvent.ClientConnected ->
                        updateNotification("Клиент подключён: ${event.remote}")
                    is ServerEvent.ClientDisconnected ->
                        updateNotification("Ожидание клиента")
                    else -> Unit
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.launch { runCatching { server.stop() } }
        scope.cancel()
        ObserverSessionManager.onSessionStopped()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
    companion object {
        const val ACTION_STOP = "stop"
        const val NOTIFICATION_ID = 1001
    }
}
```

**Важные детали:**
- `startForeground` вызывать **сразу** в `onStartCommand`, иначе на Android 12+ получите `ForegroundServiceDidNotStartInTimeException`.
- `FOREGROUND_SERVICE_TYPE_MICROPHONE` (битовая маска) — обязателен на Android 14+; до этого можно передавать `0` или не указывать тип.
- Сервис не должен пересоздавать токен при перезапуске системы — если хотите стабильности, сохраняйте токен в `DataStore` и переиспользуйте; для радио-няни это скорее нежелательно (новый запуск = новая сессия = новое сканирование QR). Рекомендую оставить новую сессию при каждом старте.

---

### 3.4. Канал состояния: `ObserverSessionManager`

**Задачи:**
- Сделать объект-синглтон (или DI-компонент), который доступен и сервису, и `ViewModel`.
- Публиковать `StateFlow<SessionState>`:

```kotlin
sealed interface SessionState {
    data object Idle : SessionState
    data class Waiting(val ip: String, val port: Int, val token: String) : SessionState
    data class ClientConnected(val remote: String) : SessionState
    data class Error(val reason: String) : SessionState
}

object ObserverSessionManager {
    private val _state = MutableStateFlow<SessionState>(SessionState.Idle)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    fun onSessionStarted(token: String, port: Int, ip: String) {
        _state.value = SessionState.Waiting(ip, port, token)
    }
    fun onClientConnected(remote: String) {
        _state.update { current ->
            if (current is SessionState.Waiting) SessionState.ClientConnected(remote)
            else current
        }
    }
    fun onClientDisconnected() {
        _state.update { current ->
            if (current is SessionState.ClientConnected)
                (current as? SessionState.Waiting) ?: SessionState.Idle
            else current
        }
    }
    fun onSessionStopped() { _state.value = SessionState.Idle }
}
```

**Замечание:** для сохранения `ip/port/token` при переходе `ClientConnected → Waiting` нужна отдельная переменная — при реализации уточнить форму состояния (например, `data class Waiting(info: ConnectionInfo, connectedClient: String? = null)`). Это упростит логику.

---

### 3.5. Уведомление сервиса

**Задачи:**
- Создать канал `observer_session` с `importance = IMPORTANCE_LOW`.
- Содержимое: заголовок «Радио няня — активна», текст = текущий статус (см. 3.3), иконка — `ic_stat_radio`, действие «Остановить» (`PendingIntent` → `ACTION_STOP`).
- Обновлять уведомление при смене состояния (подключение/отключение клиента).

**Ключевой фрагмент:**

```kotlin
private fun createChannel() {
    val nm = getSystemService(NotificationManager::class.java)
    val channel = NotificationChannel(
        CHANNEL_ID, "Радио няня",
        NotificationManager.IMPORTANCE_LOW
    ).apply { setShowBadge(false) }
    nm.createNotificationChannel(channel)
}

private fun buildNotification(state: String): Notification {
    val stopIntent = PendingIntent.getService(
        this, 0,
        Intent(this, ObserverForegroundService::class.java).apply { action = ACTION_STOP },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
    return NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_stat_radio)
        .setContentTitle("Радио няня — активна")
        .setContentText(state)
        .setOngoing(true)
        .setSilent(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .addAction(0, "Остановить", stopIntent)
        .build()
}
```

---

### 3.6. Запуск сервиса из UI

**Задачи:**
- Кнопка «Начать наблюдение» в `ObserverActivity`:
  1. Проверить/запросить разрешения (3.2).
  2. Запустить сервис: `ContextCompat.startForegroundService(context, Intent(context, ObserverForegroundService::class.java))`.
  3. Подписаться на `ObserverSessionManager.state` и отрисовать QR, когда состояние станет `Waiting`.
- Кнопка «Остановить наблюдение»: `context.startService(Intent(...).apply { action = ACTION_STOP })` (или `stopService()`).

**Важно:** запускать сервис **только при видимой Activity** — иначе на Android 14+ получите `ForegroundServiceStartNotAllowedException`.

---

### 3.7. Игнорирование оптимизации батареи

**Задачи:**
- Показать пользователю мягкое предложение (диалог / баннер на экране наблюдателя): «Чтобы приложение работало стабильно, отключите оптимизацию батареи».
- Открыть системный диалог:

```kotlin
val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
    data = Uri.parse("package:$packageName")
}
startActivity(intent)
```

- Проверять текущее состояние через `PowerManager.isIgnoringBatteryOptimizations(packageName)`.

**Замечание:** это не обязательно для работы, но на многих вендорах (Xiaomi, Huawei) без этого сервис будет убит через 15–30 минут. На Android 6+ этот диалог требует явного согласия пользователя.

---

### 3.8. Вендорские особенности (Xiaomi, Samsung, Huawei, Oppo, Vivo)

**Задачи:**
- Подготовить **инструкцию в UI** (экран «Настройка фоновой работы») с шагами для типовых вендоров:
  - **Xiaomi / Redmi (MIUI):** Настройки → Приложения → Радио няня → Автозапуск (вкл), Экономия батареи → «Нет ограничений».
  - **Huawei (EMUI):** Настройки → Батарея → Запуск приложений → Радио няня → «Управлять вручную» (все три пункта вкл).
  - **Samsung (One UI):** Настройки → Уход за устройством → Батарея → Ограничения в фоне → «Никогда не спать» для приложения.
  - **Oppo / Vivo / Realme:** аналогично — «Разрешить фоновую активность» + «Автозапуск».
- Кнопка «Открыть настройки приложения» через `Settings.ACTION_APPLICATION_DETAILS_SETTINGS`.

**Замечание:** нет универсального API для этих настроек; придётся вести пользователя по шагам.

---

### 3.9. Обработка `onTaskRemoved` и `START_STICKY`

**Задачи:**
- В `onTaskRemoved(rootIntent)` — **не** останавливать сервис (это ожидаемое поведение для радио-няни: пользователь смахивает приложение, а наблюдение продолжается).
- Убедиться, что `START_STICKY` действительно пересоздаёт сервис после убийства системой (на некоторых вендорах всё равно не пересоздаст — см. 3.8).

**Замечание:** на Android 14+ при убийстве задачи система может ограничить пересоздание `microphone`-сервиса — стоит проверить на реальных устройствах.

---

### 3.10. Логирование и наблюдаемость

**Задачи:**
- Писать в logcat (или в файл) события сервиса: старт/стоп, подключение/отключение клиента, ошибки Ktor, время жизни сервиса.
- Полезно для отладки энергопотребления: добавить периодический (раз в 5 минут) лог с текущим зарядом батареи.

---

## 4. Приёмочные критерии этапа

1. Наблюдатель запускает сервис из UI → появляется ongoing-уведомление, на экране — QR-код.
2. Экран блокируется → в течение 5 минут соединение с клиентом не рвётся (проверить, что клиент по-прежнему `Connected`).
3. Экран заблокирован 8+ часов → на следующее утро клиент всё ещё `Connected` (при условии, что не убит вендором; проверять после отключения оптимизации батареи по инструкции).
4. Убийство Activity через Recents (свайп) → сервис продолжает работать, уведомление на месте.
5. `adb shell am force-stop com.example.radionanny` → сервис остановлен (ожидаемо), клиент уходит в `Reconnecting`.
6. Отказ пользователя в `RECORD_AUDIO` → сервис не запускается, показывается понятное сообщение.
7. Отказ в `POST_NOTIFICATIONS` → сервис не может работать (на Android 13+ без уведомления запуск невозможен), показывается объяснение.
8. Пользователь отключает Wi-Fi → клиент переходит в `Reconnecting`, сервис остаётся жив, при восстановлении Wi-Fi соединение восстанавливается.
9. Расход батареи за ночь (8 часов, экран выключен, клиент подключён, аудио ещё не передаётся) — не более **5–8 %** на устройстве среднего класса.
10. Инструкция по вендорским настройкам доступна из UI наблюдателя.

---

## 5. План тестирования этапа

| Тест | Как воспроизвести | Ожидание |
|---|---|---|
| Запуск сервиса из UI | Нажать «Старт», разрешить | Уведомление появилось, QR на экране |
| Блокировка экрана на 5 минут | Power → 5 минут | Клиент остаётся `Connected` |
| Блокировка на ночь | 8–10 часов | Клиент остаётся `Connected`, расход ≤ 8 % |
| Свайп из Recents | Смахнуть приложение | Сервис жив, уведомление на месте |
| Убийство процесса из настроек | Settings → Force stop | Сервис остановлен, клиент `Reconnecting` |
| Отказ в разрешении | Отклонить `RECORD_AUDIO` | Понятное сообщение, сервис не стартует |
| Потеря Wi-Fi | Выключить Wi-Fi на 10 с | Клиент `Reconnecting` → `Connected` |
| Пропадание питания / Doze | Оставить устройство в покое на 15 мин | Сервис жив, WS не порвался |
| Вендорские прошивки | Xiaomi, Samsung, Huawei | По инструкции сервис живёт всю ночь |
| Расход батареи | `adb shell dumpsys batterystats` до/после ночи | ≤ 8 % за 8 часов |

---

## 6. Риски этапа и их снижение

| Риск | Влияние | Митигация |
|---|---|---|
| Android 14+ блокирует запуск `microphone`-сервиса из фона | Высокое | Запуск только из видимой Activity; явное сообщение об ошибке при попытке старта из фона |
| Вендорские прошивки убивают сервис | Высокое | Инструкция по настройкам (3.8), запрос `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (3.7) |
| Потеря `RECORD_AUDIO` во время работы (отзыв через настройки) | Среднее | Ловить `SecurityException` в `onStartCommand`, показывать ошибку, останавливать сервис |
| Doze / App Standby ограничивает сеть | Среднее | Foreground Service обычно не подпадает под Doze, но проверить на 8-часовом прогоне |
| Убийство по памяти на слабых устройствах | Среднее | `START_STICKY`, минимальный footprint (без аудио на этом этапе) |
| Пользователь не понимает, зачем разрешения | Среднее | Онбординг с объяснением каждого разрешения |
| Запуск сервиса дважды подряд | Низкое | Идемпотентный `onStartCommand` (если сервис уже запущен — игнорировать) |
| Токен меняется при перезапуске сервиса | Низкое | Документировать: новый запуск = новое сканирование QR (приемлемо для радио-няни) |

---

## 7. Оценка трудозатрат этапа

| Подзадача | Оценка |
|---|---|
| 3.1. Разрешения и манифест | 1–2 ч |
| 3.2. Запрос разрешений в UI | 2–3 ч |
| 3.3. Скелет Foreground Service | 4–5 ч |
| 3.4. `ObserverSessionManager` (StateFlow) | 2 ч |
| 3.5. Уведомление сервиса | 2–3 ч |
| 3.6. Запуск сервиса из UI | 2 ч |
| 3.7. Игнорирование оптимизации батареи | 1–2 ч |
| 3.8. Инструкция по вендорским настройкам | 2–3 ч |
| 3.9. `onTaskRemoved`, `START_STICKY` | 1 ч |
| 3.10. Логирование | 1 ч |
| Ночной прогон и стабилизация | 4–6 ч |
| **Итого** | **~22–30 ч (~3–4 рабочих дня)** |

---

## 8. Что явно НЕ входит в этап 3

- Захват микрофона и передача аудио — этап 4.
- Анализ громкости — этап 5.
- Фонарик, заряд батареи — этап 6.
- Оптимизация энергопотребления за счёт отключения анализа при отсутствии клиента — этап 7.

Сервис на этапе 3 только «держит» сокет и жизненный цикл. Это сознательное упрощение: сначала убедиться, что сервис выживает, потом добавлять нагрузку.

---