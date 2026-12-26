# План проекта «Радио няня» (VideoMonitor)

**Дата обновления:** 2026-12-23  
**Статус кода:** ветка `master`, ~52 файла, ~6000 строк, 52 юнит-теста, `assembleDebug` и `testDebugUnitTest` проходят.  
**Этап 1:** ✅ выполнен 2026-12-23 (C1–C4, H1–H3 исправлены; H4, M3, M4 уже были реализованы в коде).  
**Этап 2:** частично выполнен 2026-12-23 — камера (зум/экспозиция/фокус), подтверждение нового клиента, таймаут mDNS.

---

## Сводка: что уже сделано

Все этапы 0–7 из `plan.md` реализованы:

| Этап | Что сделано | Статус |
|------|------------|--------|
| 0. Подготовка | Проект, зависимости, манифест, модуль `app` | ✅ |
| 1. Роли и UI | Онбординг, выбор роли, Compose-навигация, DataStore | ✅ |
| 2. Сеть и QR | Ktor WS-сервер/клиент, `rn://` формат, handshake, ping/pong | ✅ |
| 3. Фоновая работа | `ObserverForegroundService` + `ClientForegroundService`, уведомления | ✅ |
| 4. Аудио/видео | WebRTC-сессии, Camera2-захват, двусторонняя связь | ✅ |
| 5. Громкость и уведомления | `VolumeAnalyzer`, `MotionDetector`, `AlertNotifier` | ✅ |
| 6. Фонарик и батарея | `TorchController`, `BatteryReporter`, `ClipStorage` | ✅ |
| 7. Стабилизация | Автопереподключение, `BackoffPolicy`, `PingTracker`, `MediaAutoRestart` | ✅ |

**Требования R1–R18** (`idea.md`) — все выполнены.

---

## Критические уязвимости (исправить в первую очередь)

### C1. `maxFrameSize = Long.MAX_VALUE` — DoS-уязвимость
- **Файл:** `network/SignalingServer.kt:68`
- **Проблема:** Нет лимита на размер WebSocket-кадра. Злоумышленник в LAN может отправить гигантский кадр → OOM.
- **Исправление:** `maxFrameSize = 65536` (64 КБ достаточно для SDP/ICE).
- **Статус:** ✅ исправлено 2026-12-23 — лимит снижен до 64 КБ.

### C2. Race condition: `lateinit var session`
- **Файл:** `observer/ObserverForegroundService.kt:271`
- **Проблема:** `lateinit` внутри `collectMessages`, колбэк может сработать до присваивания → `UninitializedPropertyAccessException`.
- **Исправление:** Заменить на `var session: ObserverMediaSession? = null`, проверки `===` → `if (mediaSession == session)`.
- **Статус:** ✅ исправлено 2026-12-23 — nullable-переменная и проверка `mediaSession === current`.

### C3. `lateinit settings` в `RadioNannyApp`
- **Файл:** `RadioNannyApp.kt:7`
- **Проблема:** Доступ до `onCreate()` → краш.
- **Исправление:** `val settings by lazy { SettingsRepository(applicationContext) }`.
- **Статус:** ✅ исправлено 2026-12-23 — `by lazy`.

### C4. Токен в URL query parameter
- **Файл:** `network/SignalingClient.kt:57`
- **Проблема:** Токен попадает в логи прокси/отладчиков.
- **Исправление:** Убрать `?token=...` из URL (токен уже передаётся в `HELLO` body).
- **Статус:** ✅ исправлено 2026-12-23 — query-параметр убран.

---

## Высокий приоритет

### H1. `error()` крашит ForegroundService
- **Файл:** `observer/ObserverForegroundService.kt:169, 172`
- **Исправление:** `error(...)` → `return` или кастомный `ServiceStartException`.
- **Статус:** ✅ исправлено 2026-12-23 — `error()` заменены на обработку с уведомлением и остановкой сервиса.

### H2. `NetworkUtils.localWifiIpv4()` может вернуть мобильный IP
- **Файл:** `network/NetworkUtils.kt:8-22`
- **Исправление:** Убрать fallback на `interfaces`, вернуть `null` если нет Wi-Fi.
- **Статус:** ✅ исправлено 2026-12-23 — fallback убран.

### H3. Бесконечный ретрай `BackoffPolicy`
- **Файл:** `client/ClientConnectionManager.kt:47`
- **Исправление:** `maxAttempts = Int.MAX_VALUE` → 50–100 или добавить таймаут.
- **Статус:** ✅ исправлено 2026-12-23 — `maxAttempts = 50`.

### H4. `scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)`
- **Файл:** `observer/ObserverForegroundService.kt:46`
- **Исправление:** `Dispatchers.IO` для I/O операций.
- **Статус:** ✅ проверено 2026-12-23 — в коде уже используется `Dispatchers.IO`.

---

## Средний приоритет

| № | Проблема | Файл | Исправление |
|---|----------|------|-------------|
| M1 | `SurfaceViewRenderer` без `key` в `AndroidView` | `ClientScreen.kt:579`, `ObserverScreen.kt:518` | Добавить `key` |
| M2 | `LocalPreview.sharedEglBase()` не освобождается | `observer/LocalPreview.kt:36-44` | `release()` при переключении роли |
| M3 | `pendingRemoteIce` — `mutableListOf` без синхронизации | `ClientMediaSession.kt:53`, `WebRtcSessions.kt:74` | `ConcurrentLinkedQueue` или `synchronized` |
| M4 | Остановка сервиса блокирует главный поток | `ObserverForegroundService.kt:491-503` | Асинхронная очистка в `Dispatchers.IO` |
| M5 | `resolvedConnectors().first()` без проверки | `network/SignalingServer.kt:150` | `firstOrNull() ?: error(...)` |
| M6 | `PingTracker.maxUnanswered = 2` слишком агрессивный | `session/SessionLogic.kt:27` | Увеличить до 4 |
| M7 | `ObserverCameraCapturer` — `switchCamera` без проверки `disposed` | `media/ObserverCameraCapturer.kt:150` | Добавить проверку в `reopenCameraInternal` |
| M8 | `onTrack` и `onAddTrack` могут вызвать `attachRemoteVideo` дважды | `media/ClientMediaSession.kt:186-193` | Добавить проверку |

> M3 и M4 (из Этапа 1) уже были реализованы в коде: ICE-очереди защищены `synchronized(iceLock)`, а очистка в `onDestroy` выполняется в `cleanupScope` на `Dispatchers.IO`.

---

## Низкий приоритет

| № | Проблема | Файл | Исправление |
|---|----------|------|-------------|
| L1 | `QrCodec.parse` — `URI` без проверки scheme | `protocol/Protocol.kt:75` | Оставить `runCatching` |
| L2 | `ObserverViewModel.resetToken` — таймаут 3с мал | `observer/ObserverViewModel.kt:71-73` | Увеличить до 5–8с |
| L3 | `ClientViewModel.eglBase` — `by lazy` без синхронизации | `client/ClientViewModel.kt:68` | `LazyThreadSafetyMode.SYNCHRONIZED` |
| L4 | `onTaskRemoved` ничего не делает | `observer/ObserverForegroundService.kt:486-489` | Добавить комментарий |

---

## Запланированные функции (не реализованы)

### Зум, экспозиция, фокус камеры
- **Файлы:** `ObserverCameraCapturer.kt`, `ObserverScreen.kt`, `CameraControls.kt`, `ObserverForegroundService.kt`, `ObserverViewModel.kt`
- **Статус:** ✅ реализовано 2026-12-23.
- **Что сделано:**
  1. `SCALER_CROP_REGION` для зума 1.0–3.0×
  2. `CONTROL_AE_EXPOSURE_COMPENSATION` для экспозиции
  3. `CONTROL_AF_REGIONS` для фокуса по тапу
  4. Singleton `CameraControls` (`observer/CameraControls.kt`)
  5. UI-элементы на экране наблюдателя (ползунки, кнопки, сетка, точка фокуса)

### Режим «только звук» (ночной дозор)
- **Проблема:** `M9` — анализ громкости и движение работают только при активной видеосессии.
- **Статус:** ✅ реализовано 2026-12-24.
  - `protocol/SessionMode` (`video`/`audio`) + тесты `SessionModeTest`; режим передаётся в payload `OFFER` (`mode`), по умолчанию — `video` (обратная совместимость).
  - `ClientMediaSession(audioOnly = true)` не добавляет видео-трансивер и не создаёт EGL-контекст сессии.
  - `ObserverMediaSession(audioOnly = true)` не открывает камеру и не создаёт видеотрек; `usesCamera` используется в `syncPreview()` — локальный предпросмотр наблюдателя при ночном дозоре продолжает работать.
  - Наблюдатель: движение выключено, клипы не пишутся (`recordEventClip` → `false`), уведомление «Клиент слушает: только звук».
  - Клиент: настройка `audio_only` в DataStore, переключатель в «Настройки» клиента, UI без видео/камеры/фонарика, кнопка «Слушать»; при смене режима во время просмотра медиа-сессия перезапускается.
  - Ограничение: без видео нет детекции движения и клипов, тревога только по громкости.

### История событий в приложении
- **Проблема:** клипы уходят в галерею, в приложении от них нет следа.
- **Что нужно:** локальная база (Room), список тревог, привязка к клипам.

### Клипы со звуком
- **Проблема:** `M8` — клипы записываются без звука.
- **Что нужно:** `MediaMuxer` + PCM из `JavaAudioDeviceModule`.

### ZONE/MASK для детекции движения
- **Что нужно:** прямоугольники на сетке 32×24, исключение кроватки/окна.

### Детекция плача (TFLite)
- **Что нужно:** on-device классификатор (YAMNet) на PCM-потоке.

### Подтверждение нового клиента
- **Проблема:** `S2` — получивший QR получает полный доступ без подтверждения.
- **Что нужно:** UI на наблюдателе «Принять/Отклонить» нового клиента.
- **Статус:** ✅ реализовано 2026-12-23.
  - `SignalingServer` получил `approveClient` — подключение ждёт решения пользователя.
  - `ObserverSessionManager.requestClientApproval()` с таймаутом 60 с и `pendingClient` StateFlow.
  - `ObserverScreen` показывает диалог «Принять / Отклонить» с адресом клиента.
  - Отказ передаётся клиенту как `CloseReasons.REJECTED` («Наблюдатель отклонил подключение»).
  - `SignalingClient` ждёт `HELLO_ACK` до 75 с (пользователь может думать дольше 5 с).

### WSS/TLS
- **Проблема:** `S1` — сигналинг по `ws://` без TLS.
- **Что нужно:** самоподписанный сертификат, `wss://`.

### Адаптивное качество AUTO
- **Что нужно:** `getStats` (RTT, потери, `availableOutgoingBitrate`), `PowerManager.getCurrentThermalStatus`, автоматическое снижение битрейта.

### mDNS без таймаута
- **Проблема:** `NsdDiscovery` не имеет таймаута, поиск не останавливается.
- **Что нужно:** `handler.postDelayed(stop, 10000)`.
- **Статус:** ✅ реализовано 2026-12-23 — в `NsdDiscovery` добавлен `Handler` с `postDelayed(stop, 10_000)` и снятием callback в `stop()`.

### Ручной ввод адреса
- **Что нужно:** поле ввода `ip:port:token` в UI клиента.

---

## Дорожная карта

### Этап 1 — выполнен (2026-12-23): исправление багов и уязвимостей
1. [x] C1 `maxFrameSize` — снижен до 64 КБ
2. [x] C2 race condition `lateinit session` — nullable + проверка `===`
3. [x] C3 `lateinit settings` — `by lazy`
4. [x] C4 токен из URL — убран `?token=...`
5. [x] H1 `error()` → `return` — обработка с ошибкой и остановкой
6. [x] H2 `NetworkUtils` — fallback убран
7. [x] H3 ограничить `maxAttempts` — 50 попыток
8. [x] H4 `Dispatchers.IO` — уже было в коде
9. [x] M3 синхронизация ICE-очередей — уже было в коде (`synchronized(iceLock)`)
10. [x] M4 асинхронная очистка в `onDestroy` — уже было в коде (`cleanupScope`)

**Факт:** выполнено 2026-12-23; `assembleDebug` и `testDebugUnitTest` проходят.

### Этап 2 — частично выполнен (2026-12-23): запланированные функции (приоритетные)
1. [x] Зум, экспозиция, фокус камеры (`CameraControls`)
2. [x] Подтверждение нового клиента
3. [ ] История событий (Room)
4. [ ] Клипы со звуком (`MediaMuxer`)
5. [x] Таймаут mDNS (10 секунд)
6. [ ] Ручной ввод адреса

**Факт:** пункты 1, 2, 5 выполнены 2026-12-23; `assembleDebug` и `testDebugUnitTest` проходят.

### Этап 3 — улучшение надёжности
1. [x] Режим «только звук» (ночной дозор) — выполнено 2026-12-24
2. `WifiLock` / `WakeLock`
3. Зоны/маски движения
4. Адаптивное качество AUTO
5. WSS/TLS
6. Обновление WebRTC до 150.x

**Ожидаемый срок:** 2–4 недели

### Этап 4 — развитие
1. Детекция плача (TFLite)
2. Интеграции (Home Assistant, RTSP)
3. Семейный доступ (мультиклиент view-only)
4. CI, подпись release, R8, локализация
5. Wear OS, PiP, PTT

**Ожидаемый срок:** 2–3 месяца

---

## Связанные файлы

| Файл | Назначение |
|------|------------|
| `README.md` | Пользовательская документация |
| `about.md` | Техническое описание архитектуры (исправлено 2026-12-23) |
| `idea.md` | Требования R1–R18 + чек-лист |
| `plan.md` | Оригинальный план разработки (не трогать) |
| `future.md` | Анализ проблем, road map, аналоги (частично устарел) |
| `error.md` | Аудит кода: 25 проблем (4 CRITICAL, 7 HIGH, 8 MEDIUM, 6 LOW) |
| `camera.md.md` | Планируемые функции камеры (не реализованы) |
| `kilo.md` | База знаний проекта |
| `next_plan.md` | Настройки качества видео (частично реализовано) |
| `open.md` | Исходный концепт (устарел, не актуален) |
| `AGENTS.md` | Инструкции для агентов |
