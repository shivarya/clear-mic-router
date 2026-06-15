# Contributing to Clear Mic Router

Thanks for your interest! This is a small, focused open-source project and contributions are welcome.

## Ways to contribute

- **Report a bug** — open an issue with your device model, Android version, the earbuds you use, and what you observed (especially whether `setCommunicationDevice()` succeeded — the in-app *Test routing* button shows this).
- **Suggest a feature** — open an issue describing the use case.
- **Submit a fix or feature** — fork, branch, and open a pull request.

## Development setup

1. Install Android Studio (or the Android SDK + command-line tools).
2. Clone your fork:
   ```bash
   git clone https://github.com/<your-username>/clear-mic-router.git
   cd clear-mic-router
   ```
3. Create `local.properties` with your SDK path (this file is git-ignored):
   ```properties
   sdk.dir=/path/to/Android/sdk
   ```
4. Build:
   ```bash
   ./gradlew :app:assembleDebug
   ```

## Project layout

```
app/src/main/java/com/clearmic/
├── MainActivity.kt
├── audio/        # CommunicationRouter, CallStateMonitor, MicTester
├── service/      # RoutingService (foreground service)
├── tile/         # Quick Settings tile
├── shizuku/      # HfpProfileController stub
├── core/         # RouterState, Prefs
└── ui/           # Compose screens + theme
```

## Pull request guidelines

- Keep changes focused; one logical change per PR.
- Match the existing Kotlin style and naming.
- Test on a real device when the change touches audio routing — the emulator does not reproduce Bluetooth HFP behavior.
- Describe what you tested (device, Android version, call type) in the PR.

## Code of conduct

Be respectful and constructive. That's it.
