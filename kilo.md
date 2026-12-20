# kilo.md — База знаний проекта «Радио няня» / VideoMonitor

## 1. Что это за проект

Android-приложение «Радио няня» (в лаунчере может отображаться как **VideoMonitor**, пакет `Code_SyS.videomonitor`). Два Android-телефона в одной локальной Wi-Fi-сети: один — **наблюдатель** (фоновый сервис, камера, микрофон, QR-код), второй — **клиент** (сканирует QR, смотрит видео, слушает, говорит, управляет фонариком, видит заряд батареи). Интернет и облака не используются. WebRTC без STUN/TURN (LAN only), сигнализация через Ktor WebSocket (`ws://`). Сервер принимает одного клиента за раз (второй получает «busy»).

---

## 2. Файлы документации

| Файл | Содержание |
|------|------------|
| `README.md` | Каноническая пользовательская документация (ru): возможности, требования, сборка, инструкция, ограничения, устранение проблем, структура пакетов. |
| `idea.md` | Очищенное ТЗ (требования R1–R18), чек-лист «сделано/частично», отклонения от плана. |
| `plan.md` | План разработки: стек, 7 этапов, связи с требованиями, сроки, риски, открытые вопросы, детальные спецификации этапов 2–3 (QR-формат, Ktor-сервер/клиент, Foreground Service, Envelope-протокол, Ping/Pong, backoff). |
| `next_plan.md` | Реализация настроек качества видео (LOW/MEDIUM/HIGH через `RTCRtpSender.Parameters`), обзор аналогов, идеи (детекция движения, плача, ночной режим, запись, PTT, общий доступ). |
| `future.md` | Анализ текущего состояния: проблемы (S1–S8, M1–M10, U1–U8), предложения P0/P1/P2, дорожная карта 4 этапа, приоритизация, чек-лист ручной проверки на устройствах, источники. |
| `AGENTS.md` | Инструкция для агентов: сборка, тесты, конвенции, пакеты, стеллоны, тесты, протокол, обработка ошибок. |

---

## 3. Сборка и тесты (из AGENTS.md / README.md)

- **JDK 25** (`gradle/gradle-daemon-jvm.properties`), Android SDK **API 37**, minSdk **31**, targetSdk **37**.
- AGP 9.4.1, Kotlin 2.2.10, Compose BOM 2026.02.01.
- На Windows: `gradlew.bat`; иначе `./gradlew`.
- Сборка: `gradlew.bat assembleDebug`, `gradlew.bat assembleRelease` (release **unsigned**, R8/minification **выключены**).
- Тесты и lint: `gradlew.bat testDebugUnitTest lintDebug`.
- Один тест: `gradlew.bat testDebugUnitTest --tests "Code_SyS.videomonitor.protocol.ProtocolTest"`.
- Keep-правила: `app/src/main/keepRules/`, НЕ `proguard-rules.pro`.

---

## 4. Архитектура и конвенции

- **Пакет**: `Code_SyS.videomonitor` → `app/src/main/java/Code_SyS/videomonitor/`.
- **Единый модуль** `app` (вместо запланированной многомодульной схемы), ~39 Kotlin-файлов, ~4900 строк основного кода, 49 юнит-тестов.
- **Кросскомпонентное состояние**: singletons `object`, не DI/bound-сервисы: `ObserverSessionManager`, `LocalPreview`, `WebRtcCore`, `CameraCatalog`, `BatteryReporter`, `ClipStorage`.
- **Android-free доменная логика** (`protocol`, `session`, `media/*Analyzer`, `AudioLevelParser`, `BatteryInfo`) → юнит-тесты в `src/test`; Android-зависимый код → `androidTest`.
- **Тесты**: JUnit4, `@Test`. Один файл = несколько тест-классов, сгруппированных по домену (например, `DomainLogicTest.kt`). Singletons имеют `internal resetForTest()`.
- **Протокол**: JSON `Envelope` по WebSocket. QR: `rn://ipv4:port/uuid`. Токен наблюдателя — постоянный UUID в DataStore, порт переиспользуется → старые QR остаются валидными после перезапуска.
- **WebRTC**: без STUN/TURN (`RTCConfiguration(emptyList<IceServer>())`), только LAN. `usesCleartextTraffic=true` для `ws://`.
- **Обработка ошибок**: `runCatching { … }.getOrNull() / .getOrDefault(…) / .onFailure { … }` вместо выбрасывания исключений.
- **KDoc/комментарии**: на **русском**.

---

## 5. Пакеты и назначение

| Пакет | Назначение |
|-------|------------|
| `protocol` | JSON `Envelope`, типы `MsgType`, формат QR `rn://ip:port/uuid`, `QrCodec` |
| `session` | `BackoffPolicy`, `PingTracker`, `VolumeAnalyzer` (Android-free, покрыты тестами) |
| `network` | `SignalingServer` (Ktor WS + `/health`), `SignalingClient`, `NetworkUtils` |
| `media` | `ObserverMediaSession`, `ClientMediaSession`, `ObserverCameraCapturer` (Camera2), `WebRtcCore`, `MotionDetector`/`MotionAnalyzer`, `AudioLevelParser`, `ClipStorage`, `CameraCatalog` |
| `observer` | `ObserverForegroundService`, `ObserverScreen`, `ObserverViewModel`, `ObserverSessionManager`, `LocalPreview`, `TorchController`, `BatteryReporter` |
| `client` | `ClientConnectionManager`, `ClientScreen`, `ClientViewModel` |
| `data`, `notify`, `ui` | `SettingsRepository`, `VideoQuality`, `AlertNotifier`, онбординг, выбор роли, QR, настройки, тема |

---

## 6. Поток данных (из future.md)

**Наблюдатель:**
`Camera2 → SurfaceTextureHelper → VideoSource → VideoTrack`; `JavaAudioDeviceModule → AudioSource → AudioTrack`; `PeerConnection (Unified Plan, без STUN/TURN) ==== DTLS-SRTP по LAN ====`; SDP/ICE и команды (JSON) по WebSocket `ws://ip:port/ws?token=...`; `SignalingServer (Ktor, один активный клиент)`; `ObserverForegroundService`: громкость (`getStats audioLevel`), движение (Y-сетка кадра), запись клипов, фонарик, батарея, камеры.

**Клиент:**
`QR (rn://ip:port/uuid) → SignalingClient (Ktor WS) → ClientConnectionManager`; `OFFER/ANSWER/ICE`; `PeerConnection (video recv-only + audio sendrecv) → VideoTrack → SurfaceViewRenderer → AudioTrack → динамик`; `ClientViewModel`: состояние, уведомления, качество видео, камера, фонарик.

---

## 7. Функциональные требования (R1–R18, из idea.md)

| ID | Требование | Статус |
|----|------------|--------|
| R1 | Android-приложение | сделано |
| R2 | Архитектура клиент-сервер | сделано |
| R3 | Роль «телефон-наблюдатель» | сделано |
| R4 | Роль «клиент» | сделано |
| R5 | Работа наблюдателя при заблокированном экране | сделано (не проверено на устройстве) |
| R6 | Энергосберегающий режим наблюдателя | частично |
| R7 | Анализ громкости на наблюдателе | сделано |
| R8 | Настраиваемое уведомление при срабатывании громкости | сделано |
| R9 | Подключение клиента к наблюдателю | сделано |
| R10 | Клиент может смотреть | сделано (не проверено на устройстве) |
| R11 | Клиент может слушать | сделано (не проверено на устройстве) |
| R12 | Клиент может говорить | сделано (не проверено на устройстве) |
| R13 | Функция включения фонарика | сделано |
| R14 | Клиент видит заряд батареи наблюдателя | сделано |
| R15 | Работа в локальной сети | сделано |
| R16 | Подключение по QR-коду | сделано |
| R17 | Реализация на Kotlin | сделано |
| R18 | План разработки | сделано |

**Отклонения от плана:** один модуль вместо многомодульной схемы; minSdk 31 вместо 26; QR через ZXing core вместо QRCode-Kotlin; разрешения через Activity Result API; уровень громкости из WebRTC-статистики.

---

## 8. Технологический стек (из plan.md)

| Слой | Выбор |
|------|-------|
| Язык | Kotlin + Coroutines/Flow |
| UI | Jetpack Compose, Material 3 |
| Архитектура | MVVM + Clean (упрощённо) |
| Сеть | Ktor Server CIO + Ktor Client CIO по WebSocket |
| Аудио/видео | WebRTC `io.github.webrtc-sdk:android:144.7559.15` |
| QR-генерация | ZXing core (в плане QRCode-Kotlin) |
| QR-сканирование | ZXing Android Embedded (CameraX) |
| Фон | Foreground Service (`foregroundServiceType="microphone|camera"`) |
| Хранение | DataStore Preferences |
| Разрешения | Activity Result API (в плане Accompanist) |

---

## 9. QR-формат

```
rn://<host>:<port>/<token>
```
Пример: `rn://192.168.1.10:54721/550e8400-e29b-41d4-a716-446655440000`
- scheme строго `rn`
- host — IPv4, валидировать
- port — 1..65535
- token — UUID v4, 36 символов
- опционально `?v=1` версия протокола

---

## 10. Сообщения протокола (Envelope, из plan.md)

| type | Направление | payload | Назначение |
|------|-------------|---------|------------|
| `hello` | client → server | `token`, `version` | Рукопожатие |
| `hello_ack` | server → client | `version`, `device_name` | Подтверждение |
| `ping` | обе стороны | `ts` | Проверка жизни |
| `pong` | обе стороны | `ts` | Ответ |
| `error` | server → client | `code`, `message` | Ошибка |

Любое незнакомое `type` игнорировать с логированием.

---

## 11. Найденные проблемы и технический долг (future.md)

### Безопасность и сеть (S)
- **S1**: `ws://` cleartext, токен в query-строке и QR, `usesCleartextTraffic=true`. Высокий.
- **S2**: нет подтверждения подключения на’observере; токен статичен до ручного сброса. Высокий.
- **S3**: `/health` без токена; `allowBackup=true`, DataStore с токеном не исключён из бэкапа. Средний.
- **S4**: гонка при выборе активного клиента (не атомарно). Средний.
- **S5**: `maxFrameSize = Long.MAX_VALUE`, нет лимита размера/частоты handshake. Средний.
- **S6**: клиент не сверяет версию протокола. Средний.
- **S7**: бесконечный backoff для постоянных ошибок (`busy`, `bad token`). Средний.
- **S8**: `localWifiIpv4()` ручной перебор, нет IPv6/mDNS/ручного ввода. Средний.

### Медиа, камера, энергия (M)
- **M1**: FPS игнорируется в `startCapture`. Высокий.
- **M2**: ориентация кадра через устаревший API; `VIDEO_ROT` правки незавершены. Высокий.
- **M3**: `PendingRemoteIce` — `mutableListOf` без синхронизации. Средний.
- **M4**: `MotionDetector` читает почти все Y-пиксели в потоке камеры. Средний.
- **M5**: остановка сервиса блокирует главный поток (`CountDownLatch` до 2 с). Средний.
- **M6**: нет `WifiLock`/`WAKE_LOCK`. Средний.
- **M7**: фонарик в режиме предпросмотра конфликтует. Средний.
- **M8**: клипы без звука, фиксированная длительность 10 с, нет истории. Средний.
- **M9**: анализ громкости/движения только при активной видеосессии. Высокий.
- **M10**: клиент без foreground service; связь может пропасть при выключенном экране. Высокий.

### UI и прочее (U)
- U1: качество видео не синхронизировано между устройствами. Низ/сред.
- U2: переключатель звука уведомлений через `setSilent(true)` на канале HIGH. Низкий.
- U3: строки UI захардкожены, нет локализации. Низкий.
- U4: крупные файлы со смешанной ответственностью. Низ/сред.
- U5: fallback с несохранённым токеном. Низкий.
- U6: уведомление без `contentIntent`. Низкий.
- U7: нет диагностики в UI (битрейт, fps, RTT, потери). Средний.
- U8: нет CI, подписи release, R8, инструментальных тестов медиа. Низ/сред.

---

## 12. Предложения по улучшению

### P0 (1–2 недели)
1. Синхронизация очереди ICE-кандидатов (`ConcurrentLinkedQueue`/`synchronized`).
2. Харденинг WebSocket-сервера: лимит `maxFrameSize`, атомарный `busy`, `/health` минимальный.
3. Различать постоянные и временные ошибки подключения (версия протокола, `busy`, `bad token`).
4. Ограничить FPS камеры (сохранять `fps`, `CONTROL_AE_TARGET_FPS_RANGE`).
5. Довести ориентацию видео (`VIDEO_ROT`, `currentWindowMetrics`/`DisplayManager`).
6. Асинхронная остановка сервиса (не блокировать главный поток).
7. Фонарик в режиме предпросмотра.
8. Синхронизация качества видео (`VIDEO_QUALITY_STATE`).
9. Мелкие исправления: токен fallback, два канала уведомлений, `contentIntent`, исключение секретов из бэкапа.

### P1 (1–2 месяца)
- Режим «только звук» (ночной дозор).
- FGS клиента + работа при выключенном экране.
- `WifiLock`/`WakeLock`, замер батареи 8 ч.
- История событий, клипы со звуком, настраиваемая длительность.
- mDNS, ручной ввод, недавние подключения, подтверждение клиента, токен не в URL.
- Детекция плача (on-device), зоны/маски движения, авто-ночной режим.
- Адаптивное качество AUTO, экран диагностики.
- WSS/TLS с пиннингом, мультиклиент view-only (прототип).
- Fit/fill, PiP, keep-screen-on, PTT, аудио-маршруты.
- Обновление WebRTC до 150.x.

### P2 (3–6+ месяцев)
- Интеграции RTSP/Home Assistant/web, умная аналитика (лицо/ребёнок в кроватке), Wear OS, семейный доступ, модуляризация, типизированный протокол, CI, подпись release, R8, локализация.

---

## 13. Дорожная карта

| Этап | Содержание | Срок |
|------|------------|------|
| Этап 0 | Завершить текущее: `VIDEO_ROT`, проверка на 2 устройствах | сейчас |
| Этап 1 | P0-пункты стабильности и энергии, замер батареи 8 ч | 1–2 недели |
| Этап 2 | Режим «только звук», FGS клиента, keep-screen-on/PiP, fit/fill/zoom, WifiLock, оптимизация MotionDetector, история событий, клипы со звуком, mDNS/ручной ввод, подтверждение клиента, токен не в URL | 3–6 недель |
| Этап 3 | Детекция плача, зоны/маски, авто-ночной режим, адаптивное качество, диагностика, WSS/TLS, мультиклиент, CI, подпись, R8, WebRTC 150.x, локализация | 2–3 месяца |
| Этап 4 | Интеграции (HA/RTSP/web), умная аналитика, Wear OS, семейный доступ | 3–6+ месяцев |

---

## 14. Чек-лист ручной проверки на устройствах

Два физических телефона (разные вендоры, Android 12–16):
- Ландшафт/портрет, повороты, передняя/задняя камера, планшет/складной: ориентация видео, логи `VIDEO_ROT`.
- Первое подключение по QR, повторное по сохранённому адресу, сброс токена.
- Второй клиент → «занято»; неверный/устаревший QR → понятная ошибка; обновление одного приложения (версия протокола).
- Wi-Fi: обрыв/восстановление, смена IP, AP isolation, роутер с изоляцией, смена Wi-Fi/сотовая (ошибка без зависаний).
- Заблокированный экран наблюдателя 30 мин и 8 ч; вендорские настройки батареи; замер расхода; нагрев.
- Клиент в фоне и с заблокированным экраном: уведомления, соединение (после FGS клиента).
- Режим «только звук» и переключение на видео.
- Уведомления: звук/вибрация вкл/выкл, громкий звук, движение, DND, повторные события.
- Запись клипов: галерея, звук, длительность, переполнение хранилища.
- Фонарик: день/ночь, активное видео, предпросмотр, смена камеры, «вспышка занята».
- Камера: переключение передняя/задняя, занятость другим приложением, отключение.
- Безопасность: подтверждение подключения, отказ, токен не в URL, бэкап, WSS-пиннинг.
- Производительность: CPU/нагрев при 15 fps MEDIUM, стабильность 1–2 часа, пропуски кадров.

---

## 15. Аналоги (из next_plan.md и future.md)

| Приложение | Модель | Что взять |
|------------|--------|-----------|
| Alfred Camera | Облако + Premium, iOS/Android | QR-сопряжение, уведомления о движении, запись событий, low-light фильтр |
| Dormi | Два телефона, Wi-Fi/удалённо, подписка | Фоновый режим, простота сопряжения, keep-alive клиента |
| Baby Monitor 3G | Кроссплатформенное платное | Детекция плача, ночной режим, журнал активности |
| Annie Baby Monitor | Подписка/облако | AI-детекция плача, ночной режим, аналитика сна, общий доступ |
| Miniland / MyVTech / Nanit / Cubo Ai / Miku | Железо + приложение | HD/4K, ночное видение, детекция плача, зоны/опасные зоны, общий доступ, клипы, датчики |
| IP Webcam / DroidCam | Телефон как веб-камера | Ручной ввод адреса, просмотр с ПК/браузера, диагностика |
| Frigate NVR | Локальный NVR с AI | Локальная аналитика, зоны, события, приватность |
| go2rtc | Шлюз RTSP/RTMP/WebRTC/HLS/MJPEG | Двусторонний звук, протоколы, статистика |

---

## 16. Статус проверки на реальных устройствах

Не проверено: WebRTC-видео/звук/голос, камера, микрофон, фонарик, работа при заблокированном экране, ночной расход батареи, Wi-Fi-связь, уведомления, запись клипов, поведение на вендорских прошивках. Покрыто юнит-тестами: протокол, доменная логика, сигнализация, менеджер соединений, автоперезапуск медиа, детектор движения (49 `@Test`).

---

## 17. Исправление поворота видео (2026-12-19)

Проблема: видео с камеры наблюдателя и запись клипов передавались с поворотом.

Причина: в `Foreground Service` нет прикреплённого окна, поэтому `WindowManager.defaultDisplay.rotation` всегда возвращает `ROTATION_0` и не обновляется при повороте телефона. rotation-метаданные кадров получались неверными. Плюс кадр запрашивался портретным (`720×1280`).

Исправление:
- `ObserverCameraCapturer.kt:232` — `frameRotation()` возвращает `0` вместо чтения `defaultDisplay`.
- `ObserverCameraCapturer.kt:226` — `pickSize()` предпочитает ландшафтные размеры (`width >= height`).
- `WebRtcSessions.kt:178` — `startCapture(1280, 720, 15)` вместо `startCapture(720, 1280, 15)`.

Права на камеру не при чем — видео шло, просто повернуто.

## 18. Исправление растяжения видео (2026-12-19)

Проблема: картинка растягивается после исправления поворота.

Причина:
- Дефолтный aspect ratio на клиенте был `4f / 3f` (4:3), а сервер теперь шлёт ландшафтное видео `1280×720` (16:9).
- `sizeReporter` в `ClientMediaSession` срабатывал только один раз (`sizeReported` флаг) — если первый кадр пришёл с неверным размером, aspect ratio не обновлялся.

Исправление:
- `ClientScreen.kt` — дефолтный aspect ratio изменён с `4f / 3f` на `16f / 9f`.
- `ClientMediaSession.kt` — убран `sizeReported` флаг, `onVideoSize` вызывается при каждом кадре с новым размером.
- `ClientMediaSession.kt` — убрана строка `sizeReported = false` в `attachRemoteVideo`.

## 19. Ключевые файлы исходного кода (ссылки)

- `app/src/main/AndroidManifest.xml` — манифест, разрешения, сервис
- `app/src/main/java/Code_SyS/videomonitor/protocol/Protocol.kt` — протокол, QR-формат, версия
- `app/src/main/java/Code_SyS/videomonitor/network/SignalingServer.kt` — Ktor WS сервер
- `app/src/main/java/Code_SyS/videomonitor/network/SignalingClient.kt` — Ktor WS клиент
- `app/src/main/java/Code_SyS/videomonitor/network/NetworkUtils.kt` — локальный IP
- `app/src/main/java/Code_SyS/videomonitor/observer/ObserverForegroundService.kt` — foreground service
- `app/src/main/java/Code_SyS/videomonitor/observer/ObserverSessionManager.kt` — singleton состояния сессии
- `app/src/main/java/Code_SyS/videomonitor/media/ObserverCameraCapturer.kt` — Camera2 захват
- `app/src/main/java/Code_SyS/videomonitor/media/ClientMediaSession.kt` — клиентская медиасессия
- `app/src/main/java/Code_SyS/videomonitor/media/WebRtcSessions.kt` — WebRTC сессии
- `app/src/main/java/Code_SyS/videomonitor/media/MotionDetector.kt` — детектор движения
- `app/src/main/java/Code_SyS/videomonitor/media/ClipStorage.kt` — хранение клипов
- `app/src/main/java/Code_SyS/videomonitor/media/TorchController.kt` — управление фонариком
- `app/src/main/java/Code_SyS/videomonitor/media/BatteryReporter.kt` — заряд батареи
- `app/src/main/java/Code_SyS/videomonitor/client/ClientConnectionManager.kt` — менеджер соединения клиента
- `app/src/main/java/Code_SyS/videomonitor/client/ClientScreen.kt` — экран клиента
- `app/src/main/java/Code_SyS/videomonitor/client/ClientViewModel.kt` — ViewModel клиента
- `app/src/main/java/Code_SyS/videomonitor/observer/ObserverScreen.kt` — экран наблюдателя
- `app/src/main/java/Code_SyS/videomonitor/data/SettingsRepository.kt` — настройки, токен
- `app/src/main/java/Code_SyS/videomonitor/notify/AlertNotifier.kt` — уведомления о громкости

## 20. Исправление локального превью наблюдателя (2026-12-19)

Проблема: переключатель «Просмотр камеры» на экране наблюдателя не включал превью — видео не отображалось.

Причина:
- `previewEnabled` (状态 UI) и `LocalPreview.visible` (состояние сервиса) не были синхронизированы — переключатель менял локальную переменную, а сервис ничего не знал о запросе.
- Жёсткий `aspectRatio(4f / 3f)` не соответствовал реальному соотношению сторон кадра.

Исправление:
- `ObserverScreen.kt` — добавлена двусторонняя синхронизация через `LaunchedEffect`: `previewEnabled` ↔ `LocalPreview.visible`.
- `ObserverScreen.kt` — `ObserverPreviewView` принимает первый кадр и через `onAspectChanged` устанавливает реальное соотношение сторон видео вместо жесткого `4/3`.
- `ObserverScreen.kt` — `LocalPreview.sink` теперь обёрнут в `VideoSink`, который пересылает кадры в `renderer.onFrame()` после фиксации aspect ratio.
