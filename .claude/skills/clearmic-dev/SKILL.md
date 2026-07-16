---
name: clearmic-dev
description: Build the Clear Mic Router debug APK, install/launch it on a connected Android device, and drive/verify its call-audio routing over adb. Use to develop or debug clear-mic-router locally, or to prove the phone-mic routing actually engages.
---

Build and run Clear Mic Router (native Kotlin/Compose) for local iteration and on-device
routing verification. Package (applicationId) **and** code namespace are both `com.clearmic`;
minSdk 31, targetSdk 35, Java 17.

## Build (debug)

```powershell
cd "c:\Users\Ash\Documents\Projects\apps\clear-mic-router" ; .\gradlew.bat :app:assembleDebug -x lint
```
Debug APK lands at `app\build\outputs\apk\debug\app-debug.apk`. Native Kotlin — the
RN/CMake 260-char long-path junction trick is NOT needed here. First configure build takes
~2 min; incremental builds are seconds.

## Install + launch on a device

```powershell
$adb = "D:\Android_SDK\platform-tools\adb.exe"
& $adb devices -l                                     # confirm a device is attached
& $adb install -r "app\build\outputs\apk\debug\app-debug.apk"
& $adb shell am start -n com.clearmic/.MainActivity
```
Debug and release are both signed with the debug key (see `clearmic-release`), so no
uninstall dance is needed between them right now.

## Permissions (first run)

```powershell
& $adb shell pm grant com.clearmic android.permission.RECORD_AUDIO
& $adb shell pm grant com.clearmic android.permission.BLUETOOTH_CONNECT
& $adb shell pm grant com.clearmic android.permission.POST_NOTIFICATIONS
```

## Reading app state without a UI

Single-process app, so `enabled`/`output`/`shizuku_upgrade`/`saved_policies` all live in one
prefs file (debug build → readable via run-as):
```powershell
& $adb shell run-as com.clearmic cat /data/data/com.clearmic/shared_prefs/clear_mic.xml
```
The in-app **Route log** (`core/DiagnosticsLog.kt`) is in-memory only — for adb, use the tags:
```powershell
& $adb logcat -s CommunicationRouter:* RoutingService:* CallStateMonitor:* HfpPolicyService:* MicTester:*
```

## Verifying routing actually lands on the phone mic (the whole point of the app)

You do **not** need a real call to prove the mechanism. Two levels:

1. **Bluetooth-profile level (deterministic).** With the Shizuku upgrade applied, the earbuds'
   call-audio (HFP) profile is forbidden — so no call can use the earbud mic:
   ```powershell
   & $adb shell "dumpsys bluetooth_manager | grep -A3 'Profile: HeadsetService' | grep mActiveDevice"   # expect: null
   & $adb shell "dumpsys bluetooth_manager | grep -A3 'Profile: A2dpService'  | grep mActiveDevice"      # expect: the earbuds (media intact)
   ```
2. **Audio-HAL level (empirical).** Drive the in-app **Record → "Processed (call mode)"** test
   (it opens a real `MODE_IN_COMMUNICATION` + `VOICE_COMMUNICATION` capture through
   `CommunicationRouter.beginHold`), then while it's recording:
   ```powershell
   & $adb shell "dumpsys audio | grep -A2 '## Audio mode'"                       # expect MODE_IN_COMMUNICATION
   & $adb shell "dumpsys media.audio_flinger | grep -iE 'Input device: 0x'"      # expect BUILTIN_MIC / BACK_MIC, NOT BLUETOOTH_SCO
   ```
   Screenshot + tap the UI over adb when a device isn't in reach:
   `& $adb exec-out screencap -p > screen.png`, then `& $adb shell input tap <x> <y>`
   (uiautomator dumps drift if the list scrolls — re-dump right before each tap).

**Known Android 17 / telecom gotcha:** a real WhatsApp call is telecom-managed (`MODE_IN_CALL`),
and the OS silently outranks `setCommunicationDevice()` — no callback fires, so the plain
(no-Shizuku) path cannot win and the watchdog will report a grab. The Shizuku HFP-drop (or the
manual "Phone calls"-off toggle) is what actually forces the phone mic. See `CLAUDE.md`.

## Shizuku (for testing the reliability upgrade)

Shizuku must be running under the shell uid. On this dev Pixel it was started over USB from its
own starter binary; after any reboot it must be restarted (adb/wireless debugging) — this is a
Shizuku limitation and the reason it's not viable for published end users (`CLAUDE.md`).
Confirm it's up: `& $adb shell "ps -A | grep shizuku_server"`.
