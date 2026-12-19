# Project Debug Rules (Non-Obvious Only)

This file provides guidance to agents when working with code in this repository.

- Observer service logs use tag `RadioNanny/Observer` (`Log.i/d/e`). The Compose UI has **no** logging — session problems surface only through the singleton `ObserverSessionManager.state` (`SessionState.Error(reason)`), not exceptions or Logcat alone.
- Start-up failures in `ObserverForegroundService.runSession()` are caught and pushed to `ObserverSessionManager.onError(...)` + the foreground notification; they do NOT crash the app, so a silent "nothing happens" usually means `SessionState.Error`.
- `startForeground` can throw (Android 14+ needs the app foregrounded for camera/mic service types); it's caught and turned into an error state.
- No Wi-Fi / no site-local IPv4 → `NetworkUtils.localWifiIpv4()` returns null and session start fails with "Нет подключения к Wi-Fi".
- Port reuse: `startStableServer` retries the saved port 7× (250 ms apart) before falling back to a random port. Changing Wi-Fi/IP requires stopping and restarting observation (IP is captured at start).
- `onTaskRemoved` deliberately keeps the service alive after the app is swiped from Recents — not a bug.
- Real WebRTC media/camera/torch/locked-screen behavior is untested by unit tests; only protocol/domain/network-manager logic is covered. Verify media on physical devices.
