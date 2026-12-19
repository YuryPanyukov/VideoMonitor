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
