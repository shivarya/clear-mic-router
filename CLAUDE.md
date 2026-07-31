# CLAUDE.md — Clear Mic Router

Native **Kotlin / Jetpack Compose** Android app. Forces a call onto the **phone's built-in mic**
(so the phone's own uplink noise suppression — Pixel "Clear Calling", OEM equivalents — engages)
instead of a connected Bluetooth earbud's single mic, **without root**. Public repo:
`github.com/shivarya/clear-mic-router` (branch `main`). Package (applicationId) and code
namespace are both `com.clearmic`. minSdk 31 / targetSdk 35 / Java 17.

**User's primary target is WhatsApp calls.** Dev device: Pixel 10, Android 17. Test earbuds:
realme Buds Air8, HFP-only (no LE Audio).

## Build / run / verify

Use the **`clearmic-dev`** skill (build debug + install + adb routing verification) and
**`clearmic-release`** skill (release build + signing status). adb on this machine:
`D:\Android_SDK\platform-tools\adb.exe`. Native Kotlin — the RN/CMake long-path junction trick
does **not** apply here.

```powershell
cd "c:\Users\Ash\Documents\Projects\apps\clear-mic-router" ; .\gradlew.bat :app:assembleDebug -x lint
```

## Architecture (one process, `com.clearmic`)

| File | Role |
|------|------|
| `audio/CommunicationRouter.kt` | Route-hold state machine (IDLE/ASSERTING/HELD/FIGHTING/LOST). Asserts `TYPE_BUILTIN_EARPIECE`/`SPEAKER` via `setCommunicationDevice()`, re-asserts on Bluetooth grabs, **`routeWatchdog` polls the real route every 2s** (because some grabs fire no callback — see below). |
| `audio/CallStateMonitor.kt` | `OnModeChangedListener`; treats `MODE_IN_CALL` (cellular/telecom, incl. WhatsApp on new Android) **and** `MODE_IN_COMMUNICATION` (VoIP) as "in a call". |
| `audio/MicTester.kt` | No-call record test; `VOICE_COMMUNICATION` capture through the real `beginHold`. |
| `service/RoutingService.kt` | Foreground service (type `microphone`); starts/ends hold sessions; re-applies Shizuku policy on headset reconnect; **`startForegroundCompat()` catches `ForegroundServiceStartNotAllowedException`** (no longer crashes). |
| `tile/ClearMicTileService.kt` | QS tile; **unlocks before starting the FGS** (lockscreen taps used to crash). |
| `shizuku/HfpPolicyService.kt` | Runs under Shizuku shell uid (holds `BLUETOOTH_PRIVILEGED` + `MODIFY_AUDIO_ROUTING`); flips `BluetoothHeadset`/`BluetoothLeAudio` `setConnectionPolicy` to forbid call audio on the buds. **`adapterFromBinder()` resolves the BluetoothAdapter** in the bare shell process (see below). Also `pinCallOutputToBuds`/`clearCallOutputPin` (best-effort A2DP call-output pin via `AudioSystem.setDevicesRoleForStrategy`) and `currentCallOutputType` (reads the *actual* in-call output via `getDevicesForAttributes` so the app can report the truth — the pin is overridden on this Pixel, see hard facts). |
| `shizuku/ShizukuHfpProfileController.kt` | App-side Shizuku binding + policy persistence (`Prefs.savedPolicies`) for safe restore. |
| `MainActivity.kt` | `rearmServiceIfEnabled()` restarts the FGS on open (the `enabled` pref outlives the service). |
| `core/DiagnosticsLog.kt` | In-memory ring buffer behind the in-app Route log. |

`app/bin/` holds **stale duplicate sources — never edit them.**

## Hard platform facts (settled; do not re-litigate)

- Android **cannot** carry call audio over A2DP. Mic + output are one coupled communication
  route → "phone mic + earbuds output" is impossible, for cellular *and* VoIP, even with root.
  Winning the route moves the **whole call** to the phone (earpiece/speaker); the buds keep
  **media** (A2DP) and resume it after the call. The user accepted this tradeoff.
- **Proven 2026-07-20 with a shell-uid probe (not just docs):** even the privileged
  preferred-device override can't beat this. `AudioSystem.setDevicesRoleForStrategy(STRATEGY_PHONE,
  DEVICE_ROLE_PREFERRED, [A2DP buds])` from the shell uid *returns status=0 (accepted)* and the
  readback confirms the pin, **but** in `MODE_IN_COMMUNICATION` the policy engine drops it —
  `getDevicesForAttributes(VOICE_COMMUNICATION)` resolves to `earpiece`, not the pinned A2DP.
  Outside a call it resolves to `bt_a2dp`; the moment a call sets communication mode, A2DP is
  *suspended* (see `dumpsys audio` "Bluetooth A2DP suspended … applied true") and excluded from
  the phone strategy's eligible device set. Forbidding HFP only removes `bt_sco` from that set;
  it can't *add* A2DP → fallback is earpiece, never A2DP. So the earbud-output goal is blocked
  for **third-party calls on HFP-only buds**, at every layer including privileged routing.
  The only real paths: **LE Audio** buds (bidirectional call audio in-bud, good quality — but
  the test buds realme Buds Air8 are HFP-only), or the sibling **ClearCall** app (owns the
  pipeline, stays in media mode). Probe sources: scratchpad `probe/RouteProbe.java`.
- `setCommunicationDevice()` is API 31+ (hence minSdk 31).
- The shell uid (Shizuku, no root) **does** hold `BLUETOOTH_PRIVILEGED` *and*
  `MODIFY_AUDIO_ROUTING` → hidden `setConnectionPolicy()` and `AudioSystem.setDevicesRoleForStrategy()`
  both work from a Shizuku UserService (verified granted=true on `com.android.shell`).

## Two Android-17 bugs fixed 2026-07-16 (root causes — keep in mind)

1. **Telecom silently outranks `setCommunicationDevice()`.** WhatsApp calls on Android 17 are
   telecom-managed (`com.android.server.telecom` sets `MODE_IN_CALL`); the audio-mode owner wins
   route arbitration. Our call returns `true` but is ignored and **no
   `OnCommunicationDeviceChanged` callback fires** → the state machine used to sit in a false
   `HELD`. `routeWatchdog` now polls and reports honestly — but the plain path genuinely
   **cannot win** on this device. The fix that forces the phone mic is the HFP-drop.
2. **The Shizuku HFP-drop was a silent no-op.** In the Shizuku user-service (shell) process,
   `getSystemService(BLUETOOTH_SERVICE)` is null, `systemContext()` throws, and
   `BluetoothAdapter.getDefaultAdapter()` fails with "BluetoothServiceManager is null" (the
   process skips the ActivityThread bootstrap that registers `BluetoothFrameworkInitializer`).
   `HfpPolicyService.adapterFromBinder()` fixes it: reflectively
   `BluetoothFrameworkInitializer.setBluetoothServiceManager(new BluetoothServiceManager())`,
   then `getDefaultAdapter()` constructs normally. Verified: HeadsetService active → null,
   A2DP intact, HAL capture patch → `AUDIO_DEVICE_IN_BACK_MIC`, zero `IN_BLUETOOTH_SCO`.

Full session write-up + adb commands: `SESSION-2026-07-16-whatsapp-mic-fix.md`.
**Pending:** user to confirm on a real telecom `MODE_IN_CALL` WhatsApp call.

## Publishing — the Shizuku problem and the viable path

Shizuku must be **restarted via adb / wireless debugging after every reboot** on non-rooted
devices. Fine for the developer; **not acceptable to ask of Play Store users.** And there is
**no public API** for a third-party app to disable a headset's HFP profile —
`setConnectionPolicy` is `@SystemApi` gated by `BLUETOOTH_PRIVILEGED`. So the shipped UX must be:

1. **Primary path (no Shizuku, survives reboot): guide the user to turn OFF "Phone calls"**
   for their earbuds in the system Bluetooth device page. One-time, per earbud, persists. The
   app should deep-link there (`Settings.ACTION_BLUETOOTH_SETTINGS`, or the specific device page
   where available) and use the `routeWatchdog` to detect whether HFP still grabbed the route,
   prompting the user if so. Downside to state plainly: the buds can't take calls until the user
   flips it back.
2. **Shizuku = optional power-user "automate it" upgrade** (rooted devices can auto-start
   Shizuku on boot). Keep it, but don't market it as the default.
3. **Plain `setCommunicationDevice()` alone = best-effort**; loses to telecom on WhatsApp /
   Android 17. Honest status reporting (via the watchdog) instead of pretending.

Do not present Shizuku as a requirement in store copy or onboarding.

## Related

- Noise *removal* (not just routing) is out of scope here — no app can do it for third-party
  calls without root. That's the sibling **`clear-call/`** app (both parties install it, owns
  the pipeline, DeepFilterNet3). Clear Mic Router is the routing-only companion.
- Dependencies of note: `dev.rikka.shizuku:api/provider:13.1.5`,
  `org.lsposed.hiddenapibypass:4.3`, Compose BOM 2024.12.01. `aidl = true` (Shizuku UserService
  interface). `buildConfig = true`.
