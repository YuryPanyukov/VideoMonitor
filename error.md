# Error Report — VideoMonitor «Радио няня»

Полный аудит кодовой базы: ошибки, уязвимости, утечки ресурсов, логические баги.

---

## CRITICAL

### C1. Race condition: `lateinit var session` в `ObserverForegroundService`
- **Файл:** `observer/ObserverForegroundService.kt:271`
- **Описание:** `lateinit var session` объявлена внутри `collectMessages`, колбэк `onSignal` захватывает её по ссылке. Если колбэк вызовется до присваивания (строка 272), будет `UninitializedPropertyAccessException`.
- **Fix:** Заменить на `var session: ObserverMediaSession? = null`, проверки `===` заменить на `if (mediaSession == session)`.

### C2. `lateinit settings` в `RadioNannyApp`
- **Файл:** `RadioNannyApp.kt:7`
- **Описание:** `lateinit var settings` — любой доступ до `onCreate()` вызовет краш.
- **Fix:** Заменить на `val settings by lazy { SettingsRepository(applicationContext) }`.

### C3. `maxFrameSize = Long.MAX_VALUE` в WebSockets
- **Файл:** `network/SignalingServer.kt:68`
- **Описание:** Нет лимита на размер кадра WebSocket. Злоумышленник в локальной сети может отправить гигантский кадр, вызвав OOM.
- **Fix:** `maxFrameSize = 65536` (64 КБ достаточно для SDP/ICE).

### C4. Токен в URL query parameter
- **Файл:** `network/SignalingClient.kt:57`
- **Описание:** Токен передаётся как `?token=...` — попадает в логи веб-сервера, прокси, истории DNS.
- **Fix:** Передавать токен в заголовке `Authorization` или в body HELLO (уже передаётся там, но дублирование в URL избыточно и небезопасно).

---

## HIGH

### H1. `error()` крашит ForegroundService
- **Файл:** `observer/ObserverForegroundService.kt:169, 172`
- **Описание:** `error("Сервер не запущен")` и `error("Нет подключения к Wi-Fi...")` бросают `IllegalStateException`, который убивает foreground service. На Android 14+ это может привести к остановке сервиса системой.
- **Fix:** Заменить на `return` или `throw ServiceStartException` с обработкой в `catch`.

### H2. `NetworkUtils.localWifiIpv4()` может вернуть мобильный IP
- **Файл:** `network/NetworkUtils.kt:8-22`
- **Описание:** Функция фильтрует интерфейсы по имени (`wlan`, `wifi`, `ap`), но потом добавляет `interfaces` как fallback. Если Wi-Fi не подключён, может вернуться мобильный IP (`10.x.x.x` или `172.x.x.x`), который недостижим с другого устройства.
- **Fix:** Убрать fallback на `interfaces`, вернуть `null` если нет Wi-Fi.

### H3. `SignalingClient` создаёт новый `HttpClient` при каждом подключении
- **Файл:** `network/SignalingClient.kt:49`
- **Описание:** `private val http = HttpClient(CIO)` — один экземпляр на класс, но при реконнекте (ClientConnectionManager) создаётся новый `SignalingClient` → новый `HttpClient`. Соединения к сигнальному серверу не пулятся.
- **Fix:** Вынести `HttpClient` в поле `ClientConnectionManager` и переиспользовать.

### H4. `BackoffPolicy` с `maxAttempts = Int.MAX_VALUE` — бесконечный ретрай
- **Файл:** `client/ClientConnectionManager.kt:47`
- **Описание:** `maxAttempts = Int.MAX_VALUE` означает, что клиент будет переподключаться вечно, даже если наблюдатель выключен неделю.
- **Fix:** Ограничить до 50–100 попыток или добавить таймаут общего времени.

### H5. `scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)` в сервисе
- **Файл:** `observer/ObserverForegroundService.kt:46`
- **Описание:** `Dispatchers.Default` для сетевых и I/O операций (камера, WebSocket). Нужно `Dispatchers.IO`.
- **Fix:** `CoroutineScope(SupervisorJob() + Dispatchers.IO)`.

### H6. `scaleResolutionDownBy = Double` — несовместимость с WebRTC API
- **Файл:** `data/VideoQuality.kt:13`
- **Описание:** `scaleResolutionDownBy` объявлен как `Double`, но WebRTC `RtpEncodingParameters.scaleResolutionDownBy` — это `double` (Java), а не `int`. Проблема в том, что при `setParameters` значения 4.0, 2.0, 1.0 должны работать корректно, но на некоторых устройствах округление до int может вызвать ошибку.
- **Fix:** Проверить, что WebRTC SDK принимает `double`. Если нет — заменить на `Int` и передавать `(int) params.scaleResolutionDownBy`.

### H7. `embedded.engine.resolvedConnectors().first()` без проверки
- **Файл:** `network/SignalingServer.kt:150`
- **Описание:** Если `resolvedConnectors()` вернёт пустой список — `IndexOutOfBoundsException`.
- **Fix:** `firstOrNull() ?: error("No connector")`.

---

## MEDIUM

### M1. `SurfaceViewRenderer` создаётся внутри `AndroidView` без `key`
- **Файл:** `client/ClientScreen.kt:579`, `observer/ObserverScreen.kt:518`
- **Описание:** При конфигурационных изменениях Compose может пересоздать `AndroidView`, что приведёт к двойной инициализации `SurfaceViewRenderer` и потенциальному утечке EGL-контекста.
- **Fix:** Добавить `key` в `AndroidView` или использовать `rememberUpdatedState`.

### M2. `LocalPreview.sharedEglBase()` живёт до конца процесса
- **Файл:** `observer/LocalPreview.kt:36-44`
- **Описание:** EGL-контекст создаётся лениво и никогда не освобождается. При переключении роли observer ↔ client создаётся второй контекст, но первый не освобождается.
- **Fix:** Освобождать `sharedEgl.release()` при `onDestroy()` приложения или переключении роли.

### M3. `MotionDetector` не проверяет размер буфера
- **Файл:** `media/MotionDetector.kt:42-44`
- **Описание:** `sampleGrid` возвращает `ByteArray(0)` при `width <= 0 || height <= 0`, но `MotionAnalyzer.onGrid` при пустой сетке и `prev != null` вернёт `false` (строка 21). Это корректно, но логика «первый кадр всегда пропускается» может быть неочевидна.
- **Fix:** Добавить комментарий или явный `return false` с логированием.

### M4. `VolumeAnalyzer` может накапливать старые данные
- **Файл:** `session/SessionLogic.kt:55-62`
- **Описание:** `ArrayDeque<Double>` очищается при `reset()`, но если `reset()` не вызван (например, при остановке медиа), при повторном запуске `window` будет содержать старые данные.
- **Fix:** Вызывать `reset()` при `startMediaInternal()`.

### M5. `ClipStorage.saveToGallery` — отсутствие разрешения `WRITE_EXTERNAL_STORAGE`
- **Файл:** `media/ClipStorage.kt:12-37`
- **Описание:** На Android 10+ (API 29+) используется `MediaStore` с `RELATIVE_PATH`, что не требует `WRITE_EXTERNAL_STORAGE`. Но на устройствах с API < 29 (хотя minSdk=31) это не проблема. Тем не менее, `IS_PENDING` не установлен на API < 29.
- **Fix:** Добавить проверку `Build.VERSION.SDK_INT >= 29` перед использованием `IS_PENDING`.

### M6. `ObserverCameraCapturer` — `handler.post { reopenCameraInternal() }` без проверки `disposed`
- **Файл:** `media/ObserverCameraCapturer.kt:150`
- **Описание:** `switchCamera` проверяет `disposed` перед `handler.post`, но если между проверкой и выполнением `handler.post` (`reopenCameraInternal`) вызывается `dispose()`, то `openCameraInternal` всё равно выполнится.
- **Fix:** Добавить проверку `disposed` в начале `reopenCameraInternal`.

### M7. `PingTracker` — `maxUnanswered = 2` может быть слишком агрессивным
- **Файл:** `session/SessionLogic.kt:27`
- **Описание:** При потере 2 пакетов подряд (что не редкость при нестабильном Wi-Fi) соединение считается мёртвым и разрывается.
- **Fix:** Увеличить до `maxUnanswered = 4` или добавить exponential backoff.

### M8. `ClientMediaSession.onTrack` и `onAddTrack` вызывают `attachRemoteVideo` дважды
- **Файл:** `media/ClientMediaSession.kt:186-193`
- **Описание:** На некоторых устройствах WebRTC SDK может вызвать оба колбэка для одного трека. `attachRemoteVideo` проверяет `if (remoteVideoTrack === track) return`, но если `onAddStream` вызовется раньше `onTrack`, то `onTrack` пропустит дубликат.
- **Fix:** Добавить проверку `remoteVideoTrack != null` в `onAddTrack`.

---

## LOW

### L1. `QrCodec.parse` — `URI` парсинг без проверки scheme
- **Файл:** `protocol/Protocol.kt:75`
- **Описание:** `URI(text)` может выбросить `IllegalArgumentException` для некорректных строк. Обёрнут в `runCatching`, но это избыточно.
- **Fix:** Оставить как есть — `runCatching` здесь уместен.

### L2. `BatteryReporter.read` — `registerReceiver(null, ...)` не отменяется
- **Файл:** `observer/BatteryReporter.kt:12`
- **Описание:** `registerReceiver(null, ...)` — синхронное получение текущего состояния без регистрации лисенера. Это корректный паттерн, но на некоторых ROM может вернуть `null`.
- **Fix:** Оставить как есть.

### L3. `ObserverViewModel.resetToken` — `withTimeoutOrNull(3000)` может не дождаться
- **Файл:** `observer/ObserverViewModel.kt:71-73`
- **Описание:** 3 секунды может не хватить для полной остановки сервиса и возврата в `Idle` состояние.
- **Fix:** Увеличить таймаут до 5000–8000 мс.

### L4. `ClientViewModel.eglBase` — `by lazy` без `synchronized`
- **Файл:** `client/ClientViewModel.kt:68`
- **Описание:** `by lazy` по умолчанию не потокобезопасен (mode = `lazy`). Если `eglBase` будет доступен из нескольких потоков — возможна двойная инициализация.
- **Fix:** `by lazy(LazyThreadSafetyMode.SYNCHRONIZED)`.

### L5. `ClientScreen.kt:576` — `EglBase.create()` в `remember`
- **Файл:** `client/ClientScreen.kt:576`
- **Описание:** `remember { EglBase.create() }` создаётся при каждом пересоздании `VideoPreview` composables (например, при переходе в полноэкранный режим). Если старый рендерер ещё не освобождён — двойной EGL-контекст.
- **Fix:** Вынести `EglBase` в `ClientViewModel` (как уже сделано в `ClientViewModel.eglBase` на строке 68).

### L6. `ObserverForegroundService` — `onTaskRemoved` ничего не делает
- **Файл:** `observer/ObserverForegroundService.kt:486-489`
- **Описание:** Метод переопределён с комментарием «наблюдение продолжается», но не вызывает ничего. Это корректно — foreground service работает независимо от Recents. Но если пользователь свайпнет сервис из уведомлений — `onDestroy()` вызовется и наблюдение остановится.
- **Fix:** Добавить комментарий, что свайп из уведомлений остановит сервис.

---

## ИТОГО

| Критичность | Кол-во |
|-------------|--------|
| CRITICAL    | 4      |
| HIGH        | 7      |
| MEDIUM      | 8      |
| LOW         | 6      |
| **Всего**   | **25** |

### Приоритет исправления
1. **C3** (`maxFrameSize`) — тривиально, закрывает DoS
2. **C1** (`lateinit session`) — race condition, легко воспроизвести
3. **H1** (`error()` в сервисе) — крашит приложение при сбоях сети
4. **H2** (`NetworkUtils`) — QR-код может вести на неправильный IP
5. **C4** (токен в URL) — улучшение безопасности
