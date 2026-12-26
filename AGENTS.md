# AGENTS.md

This file provides guidance to agents when working with code in this repository.

## Project

"Радио няня" / VideoMonitor: Android baby-monitor over LAN. Observer phone runs a
foreground service (WebRTC media + Ktor WebSocket signaling); client phone connects by QR.
README.md (Russian) is the canonical user doc; `idea.md`/`plan.md` are the spec/plan.

## Build / test

- Requires **JDK 25** (`gradle/gradle-daemon-jvm.properties`), Android SDK **API 37**, minSdk 31. AGP 9.4.1 / Kotlin 2.2.10.
- On Windows use `gradlew.bat`; otherwise `./gradlew`.
- `gradlew.bat assembleDebug`, `gradlew.bat testDebugUnitTest lintDebug`.
- Single test: `gradlew.bat testDebugUnitTest --tests "Code_SyS.videomonitor.protocol.ProtocolTest"`.
- Release is **unsigned** and **R8/minification is disabled** (`optimization { enable = false }`). Keep rules live in `app/src/main/keepRules/`, NOT `proguard-rules.pro`.

## Non-obvious conventions

- Package namespace is `Code_SyS.videomonitor` (mixed case + underscore) → sources in `app/src/main/java/Code_SyS/videomonitor/`.
- Cross-component state uses singleton `object`s, not DI/bound services: `ObserverSessionManager` (service ↔ UI), `LocalPreview` (service preview sink → Compose), `WebRtcCore`, `CameraCatalog`, `BatteryReporter`, `ClipStorage`.
- Domain logic (`protocol`, `session`, `media/*Analyzer`, `AudioLevelParser`, `BatteryInfo`) is Android-free → unit tests in `src/test`. Android-dependent code → `androidTest`.
- Tests: JUnit4, plain `@Test`. One file holds multiple test classes grouped by domain (e.g. `DomainLogicTest.kt`). Singletons expose `internal resetForTest()` for test isolation.
- Protocol: JSON `Envelope` over WebSocket; QR is `rn://<ipv4>:<port>/<uuid>`. Observer token is a persistent DataStore UUID and the bound port is reused, so old QR codes stay valid across restarts.
- WebRTC uses **no STUN/TURN** (`RTCConfiguration(emptyList<IceServer>())`) — LAN only; `usesCleartextTraffic=true` for `ws://`. Server accepts **one client at a time** (rejects "busy").
- Error handling idiom: `runCatching { … }.getOrNull() / .getOrDefault(…) / .onFailure { … }` instead of throwing. KDoc/comments are in **Russian**.

## Камера и ориентация кадров (не ломать)

- Camera2/SurfaceTexture уже применяет `SENSOR_ORIENTATION` и зеркалирование фронтальной камеры к OES-текстуре. **Нельзя** передавать `sensorOrientation` вторым поворотом через `setFrameRotation()`/`VideoFrame.rotation` без отмены в матрице — получается двойной поворот, и картинка в предпросмотре/у клиента перестаёт совпадать с положением телефона.
- Все кадры `ObserverCameraCapturer` обязаны проходить через `transformFrame()`: матрица текстуры отменяет OS-поворот (`CameraFrameTransform.textureUndoRotation`) и зеркало фронталки (`undoFrontMirror`), а итоговый поворот (`CameraFrameTransform.frameRotation`) передаётся в `VideoFrame.rotation`. Не дублируй формулы в других местах и не возвращай `frameRotation() = 0`.
- Пропорции предпросмотра на наблюдателе считаются только через `CameraFrameTransform.aspectRatio(width, height, frame.rotation)`, фокус по тапу — через `CameraFrameTransform.displayToSensor(...)`.
- Это регрессионный контракт: тесты `CameraOrientationTest` (`app/src/test/java/Code_SyS/videomonitor/media/CameraOrientationTest.kt`) запускать после любых изменений камеры, предпросмотра или WebRTC-видео: `gradlew.bat testDebugUnitTest --tests "*CameraOrientationTest"` (точное имя класса в AGP 9 фильтром не находится), плюс полный `testDebugUnitTest`. Не ослаблять/не удалять эти тесты без осознанного изменения схемы ориентации и обновления `about.md`.
- Проверка на устройстве обязательна: портрет + оба ландшафта, передняя/задняя камера, после поворота экрана картинка должна поворачиваться вместе с телефоном.
