# Clear Mic Router

**Force your Android phone's own microphone (and its noise-suppression pipeline) during calls — instead of your Bluetooth earbuds' weaker single mic. No root required.**

<p align="center">
  <img src="play-store-assets/icon-512.png" width="120" alt="Clear Mic Router icon" />
</p>

---

## Why this exists

Modern Pixel phones have excellent call noise suppression (**Clear Calling**) that relies on the phone's **multi-microphone array + beamforming**. But the moment you connect Bluetooth earbuds, calls route through the **Hands-Free Profile (HFP)** — your voice goes through the earbuds' single mic, and the phone's whole noise-suppression array is **bypassed**. The other party hears your background noise (traffic, music, chatter).

**Clear Mic Router** fixes that. When a call starts, it uses the public `AudioManager.setCommunicationDevice()` API (Android 12+, no root) to force the call's microphone back onto the **phone's built-in mic**, re-engaging the phone's full noise-suppression pipeline — while you keep listening through whatever output you choose.

This is **not** an app that processes audio itself. It only changes *which microphone the OS uses for the call*, then lets the phone's own (much better) noise suppression do the work.

## Features

- 🎙️ **Forces the phone's built-in mic during calls** via `setCommunicationDevice()` (public API, no root).
- 📞 **Works with cellular and VoIP calls** — detects both `MODE_IN_CALL` and `MODE_IN_COMMUNICATION` (WhatsApp, Teams, Meet, etc.) via `AudioManager.OnModeChangedListener`.
- 🔀 **Auto-engage toggle** — automatically routes when any call starts, hands routing back when it ends.
- ⚡ **Quick Settings tile** — flip routing on/off per call without opening the app (great for the desk-vs-pocket decision).
- 🔊 **Earpiece or speaker** output selection to pair with the phone mic.
- 🧪 **Built-in test tools (no call needed):**
  - *Test routing* — opens a fake communication session and confirms the OS actually switches to the built-in mic on your device.
  - *Record & play back* — record a few seconds with the real call-mode routing + voice-communication processing, then hear it through your earbuds and judge the noise yourself. Includes a raw-mic A/B.
- 🪫 **Idle when not in a call** — no background mic access, no battery drain; it only changes routing.
- 🎨 Jetpack Compose UI with Material 3 dynamic color.

## The honest tradeoff

Android's `setCommunicationDevice()` couples the **mic and the output** into one communication route. Forcing the built-in mic therefore also moves call **audio output** to the phone's earpiece/speaker.

To keep listening through your earbuds *and* use the phone's mic, disable the earbuds' **"Call audio" (HFP)** in Android's Bluetooth device settings while keeping **"Media audio" (A2DP)** on. The app's in-screen guidance walks you through this. (A future Shizuku-based helper to automate that toggle is stubbed out — see [Roadmap](#roadmap).)

**Physical reality:** because this uses the phone's mic, your phone needs to be reasonably near you (in hand / on a desk, ~30–50 cm is the sweet spot). For pocket calls, the phone mic can't hear you — turn routing off and fall back to your earbuds' own noise cancellation.

## Requirements

- **Android 12 (API 31) or newer** — `setCommunicationDevice()` is API 31+.
- Permissions: microphone, Bluetooth (connect), notifications.

## Install

### Option A — download a build
Grab the latest `app-debug.apk` from the [Releases](../../releases) page and sideload it.

### Option B — build it yourself
```bash
git clone https://github.com/shivarya/clear-mic-router.git
cd clear-mic-router
# Point Gradle at your Android SDK (or set ANDROID_HOME / sdk.dir in local.properties)
./gradlew :app:assembleDebug
# APK at app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

> `local.properties` is git-ignored. Create it with `sdk.dir=/path/to/Android/sdk` (Windows: `sdk.dir=D:\\Android_SDK`), or define the `ANDROID_HOME` environment variable.

## Usage

1. Open the app and grant the requested permissions.
2. Flip **Auto-engage on calls** on.
3. (Recommended) Add the **Clear Mic** Quick Settings tile so you can toggle per call.
4. In Android Bluetooth settings for your earbuds, turn **Call audio (HFP) OFF**, keep **Media audio (A2DP) ON**, so audio stays in the buds while the phone mic is used.
5. Make a call. Use the in-app **Record & play back** test to hear the difference for yourself.

## How it works

| Component | Responsibility |
|-----------|----------------|
| `audio/CommunicationRouter.kt` | Selects `TYPE_BUILTIN_EARPIECE` / `TYPE_BUILTIN_SPEAKER` from `availableCommunicationDevices` and calls `setCommunicationDevice()` / `clearCommunicationDevice()`. |
| `audio/CallStateMonitor.kt` | `OnModeChangedListener` — treats `MODE_IN_CALL` / `MODE_IN_COMMUNICATION` as "in a call". |
| `audio/MicTester.kt` | No-call test: records via `VOICE_COMMUNICATION` with real routing engaged, then plays back. |
| `service/RoutingService.kt` | Foreground service (type `microphone`) that holds routing for the call's duration. |
| `tile/ClearMicTileService.kt` | Quick Settings tile. |
| `shizuku/HfpProfileController.kt` | Stub for a future no-root HFP auto-toggle via Shizuku. |
| `ui/HomeScreen.kt` | Compose UI: toggle, output choice, test tools, guidance. |

## Tech stack

Kotlin 2.0 · Jetpack Compose (Material 3) · AGP 8.7 · Gradle 8.14 · minSdk 31 / targetSdk 35 · Java 17.

## Roadmap

- [ ] On-device validation of the Shizuku-based `HfpProfileController` to keep earbuds output *and* phone mic automatically (no manual Bluetooth toggle).
- [ ] Per-app routing rules.
- [ ] Optional personalized voice isolation (VoiceFilter-Lite) — note this needs root or a standalone VoIP pipeline; documented but out of scope for the no-root core.

## Contributing

Issues and PRs welcome — see [CONTRIBUTING.md](CONTRIBUTING.md). Fork the repo, create a branch, and open a pull request.

## License

[MIT](LICENSE) © 2026 Shivarya. Free to use, modify, and distribute.

## Disclaimer

This app only changes audio *routing* using public Android APIs; it does not record, store, or transmit your audio anywhere. The microphone permission is required solely so the OS will let it select the communication device. Provided "as is" without warranty.
