---
name: clearmic-release
description: Build the release APK/AAB for Clear Mic Router and report the signing SHA-1. Use when shipping a clear-mic-router build. NOTE the app currently signs release with the DEBUG key (sideload only) — swap in a real keystore before any Play Store submission.
---

Produce a release Clear Mic Router build. Package (applicationId) and namespace are both
`com.clearmic`.

## ⚠️ Signing status — read first

There is **no dedicated release keystore yet.** `app/build.gradle.kts` deliberately signs the
`release` build with the auto-generated **debug** key (`signingConfig = signingConfigs.getByName("debug")`)
so `assembleRelease` is installable for personal sideloading — same convention as
`ps5-tracker/mobile`. This is fine for GitHub releases / sideload, **not** for the Play Store
(Google rejects debug-signed uploads, and the debug key rotates per machine).

`isMinifyEnabled = false` — the release build behaves identically to the smoke-tested debug
build. If you enable R8/minify, re-test the Shizuku path first: `HfpPolicyService` and
`ShizukuHfpProfileController` use reflection + AIDL (`aidl = true`) and the Shizuku provider is
referenced from the manifest — add keep rules and verify the forbid still applies.

## Build (release, debug-signed today)

```powershell
cd "c:\Users\Ash\Documents\Projects\apps\clear-mic-router" ; .\gradlew.bat :app:assembleRelease -x lint
```
- APK: `app\build\outputs\apk\release\app-release.apk` (sideload / GitHub Releases).
- Bundle (only meaningful once a real keystore is in place):
  `.\gradlew.bat :app:bundleRelease` → `app\build\outputs\bundle\release\app-release.aab`.

## Before a real Play Store submission

1. Generate a real keystore (keep it + its `keystore.properties` **gitignored** and backed up —
   losing them means never updating the app under the same identity):
   ```powershell
   $keytool = Join-Path $env:JAVA_HOME "bin\keytool.exe"
   & $keytool -genkeypair -v -keystore clear-mic-router-release.jks -alias clearmic `
       -keyalg RSA -keysize 2048 -validity 10000 -storepass <pw> -keypass <pw> `
       -dname "CN=Clear Mic Router, O=Shivarya, C=IN"
   ```
2. Wire it into `signingConfigs.release` (mirror `voice-recorder`'s `keystore.properties`
   loader) and point the `release` buildType at it instead of the debug config.
3. Bump `versionCode`/`versionName` in `app/build.gradle.kts` (currently 1 / "1.0").
4. Read the SHA-1 for the record:
   ```powershell
   $bt = Get-ChildItem "D:\Android_SDK\build-tools" -Directory | Sort-Object Name -Descending | Select-Object -First 1
   & (Join-Path $bt.FullName "apksigner.bat") verify --print-certs "app\build\outputs\apk\release\app-release.apk"
   ```

## Publishing caveats specific to this app

- **Shizuku is a dev/power-user feature, not an end-user requirement** — it must be restarted
  after every reboot on non-rooted devices. The published UX must lead with the manual
  "Phone calls"-off Bluetooth toggle (see `CLAUDE.md` → "Publishing"). Don't market Shizuku as
  the default path.
- For launcher/Play icons + feature graphic, use the root `play-store-assets` skill (it runs
  this app's own `scripts/generate-icons.js`).
- Requires Android 12+ (`setCommunicationDevice()` is API 31); minSdk already enforces it.
