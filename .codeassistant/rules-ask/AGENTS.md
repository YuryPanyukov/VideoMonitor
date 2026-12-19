# Project Documentation Rules (Non-Obvious Only)

This file provides guidance to agents when working with code in this repository.

- App has two names: launcher label **VideoMonitor**, user-facing Russian name **"Радио няня"**; package `Code_SyS.videomonitor`. README.md (Russian) is the canonical user documentation; `idea.md`/`plan.md` are the original spec/plan, `next_plan.md` is a follow-up plan.
- Two roles: **observer** (baby-side phone, runs the foreground service + WebSocket server) and **client** (parent-side phone, connects by scanning QR). "client" in code = parent phone, not a generic client.
- `ObserverSessionManager` lives in `observer/SessionState.kt` (not its own file) — same for `LocalPreview` in `observer/LocalPreview.kt`. Multiple `object`s can share a file.
- Test files are grouped by domain, not per class: `session/DomainLogicTest.kt` contains `BackoffPolicyTest`, `PingTrackerTest`, `VolumeAnalyzerTest`, `SessionStateTest`, `AudioLevelParserTest`, `BatteryInfoTest`.
- `androidTest/` only has the template `ExampleInstrumentedTest`; all real tests are unit tests in `src/test`.
- LAN-only by design: no internet/STUN/TURN, single client at a time — these are intended limits, not missing features.
