# Project Architecture Rules (Non-Obvious Only)

This file provides guidance to agents when working with code in this repository.

- The observer `ObserverForegroundService` is the single source of truth for the session; the UI is a passive view over the singleton `ObserverSessionManager` state. Do not introduce DI frameworks or bound services — the project intentionally uses `object` singletons for service ↔ UI communication.
- Signaling is Ktor WebSocket with a JSON `Envelope`; media is WebRTC with **no ICE servers** (LAN-only). Keep this coupling: `SignalingServer`/`SignalingClient` carry SDP/ICE as `Map<String, String>` payloads; `ObserverMediaSession`/`ClientMediaSession` own the peer connections.
- One client at a time is enforced in `SignalingServer` via a single `activeSession` (second connection closed with "busy").
- The observer token is a persistent DataStore UUID and the WebSocket port is persisted/reused so previously issued QR codes keep working across restarts. Resetting the token invalidates old QRs (see `ObserverViewModel.resetToken`).
- Volume analysis reuses WebRTC stats (`audioLevel` from `media-source`) rather than a separate mic recording, so the mic can stream to the client simultaneously — do not "fix" this by adding a second recorder.
- Adding an `android.*`/WebRTC dependency to `protocol`/`session`/analyzers breaks the Android-free boundary that keeps them unit-testable in `src/test`.
- R8 is disabled for release; `app/src/main/keepRules/` exists but is not the conventional `proguard-rules.pro`.
