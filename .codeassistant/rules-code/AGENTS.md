# Project Coding Rules (Non-Obvious Only)

This file provides guidance to agents when working with code in this repository.

- Keep domain classes Android-free (no `android.*` imports) so they stay unit-testable: `protocol/*`, `session/*`, `media/MotionAnalyzer`, `media/AudioLevelParser`, `observer/BatteryInfo`. Put anything touching `Context`/WebRTC/MediaStore in a separate Android-only class.
- Adding a protocol message: add a `const` to `MsgType` in `protocol/Protocol.kt`, then handle it in BOTH ends — server `SignalingServer.kt` (built-in ping/pong only) + `ObserverForegroundService.collectMessages`, and client `ClientConnectionManager`/`ClientMediaSession`. Payload is always `Map<String, String>`.
- Persist new settings only via `SettingsRepository` (DataStore name `radio_nanny_settings`): add a key in `Keys`, expose a `Flow`, add a suspend setter. Never read/write DataStore directly.
- Expose shared state as `StateFlow` (`_x.asStateFlow()`); ViewModels use `stateIn(SharingStarted.Eagerly, …)`. Cross-service/UI state goes through the singleton `object`s, not callbacks or bound services.
- Error handling: prefer `runCatching { … }.getOrNull()/.getOrDefault()/.onFailure{}`; do not throw for optional/cleanup paths. Only `SignalingClient`/`Protocol` throw (`SignalingException`).
- `@Synchronized` on stateful analyzers (`VolumeAnalyzer`, `MotionAnalyzer`, `MotionDetector`); `@Volatile` on cross-thread flags in the service/media session.
- KDoc and inline comments are written in **Russian** — match that.
