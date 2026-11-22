# corp-app

Corporate BYOD app deployed on the `smartphone` guest. This is a
complete, original implementation built for this scenario (it does
**not** reuse any code from Tectonic's base Android/MultiDex RCE
lab) — same general attack shape (plain-HTTP update check → ZIP path
traversal → unverified dynamic code loading), implemented from
scratch and self-contained.

## What it does

- `MainActivity`: login form. `AuthClient` POSTs the credentials to
  `http://api-server:5000/login` (plain HTTP — stage 1). On success,
  `TokenStore` writes the returned token and employee id to
  **plaintext** `SharedPreferences` (`auth.xml`, no encryption, no
  expiry — stage 4 / C4).
- Right after login, `UpdateChecker` fetches
  `http://update.corp-app.internal/update/latest.zip` and extracts it.
  The extraction code (`UpdateChecker.extract`) builds the destination
  path from each ZIP entry's raw name **with no containment check** —
  classic Zip Slip (CWE-22). A legitimate entry (`version.txt`) stays
  inside the intended quarantine directory; a malicious one named
  `../secondary-dexes/plugin.dex` escapes it (stages 1–2).
- `CorpApplication.onCreate()` runs `PluginLoader.loadPlugins()` on
  **every** process start. It scans `secondary-dexes/` for `.dex`
  files and loads/executes any it finds via `DexClassLoader`, with no
  signature check, no allowlist (stage 3 / C1, C6). This is what turns
  "the student restarts the app after the fake update" into code
  execution.
- The loaded class (`com.corp.lab.payload.Entry`, built in
  `../malicious-payload/`) then reads `auth.xml` and exfiltrates the
  token — see that project's README.

## Design notes worth knowing before you touch this

- `android:usesCleartextTraffic="true"` is required and intentional —
  both the login call and the update check are plain HTTP on purpose.
- The app never hardcodes `attacker`'s or `api-server`'s IP: it relies
  on `after_clone.yml` setting the device's **global HTTP proxy** to
  `attacker:8080`. mitmproxy there forwards the login request upstream
  to `api-server` unmodified (attacker sits on both `byod_net` and
  `perimeter_net`, the phone doesn't), and answers the update-check
  request itself without ever resolving `update.corp-app.internal` —
  see `../../ansible/files/attacker/mitm_inject.py`.
- `PluginLoader`/`Entry` are wired together only by a reflection
  convention (class `com.corp.lab.payload.Entry`, static method
  `run(Context)`) — there is no compile-time dependency between the
  two Gradle projects, which is the point: a real attacker would not
  have this app's source either.

## Requirements

- JDK 11 or 17, Android SDK with **platform `android-30`** and
  **build-tools 30.0.3** (must match the `api_level: "30"` the
  `tectonic.android.install` role installs on the guest, set in
  `ansible/base_config.yml`).
- Gradle 7.5.x (AGP `7.2.2`, declared in `build.gradle`) — if you open
  this in Android Studio it will offer to generate the wrapper for
  you; for a pure CLI build without Android Studio, run
  `gradle wrapper --gradle-version 7.5.1` once inside this directory
  first (this repo does not ship the wrapper jar binary).

## Build

### Option A — Android Studio

1. Open this directory (`corp-app/`) as a project, let Gradle sync.
2. `Build > Build Bundle(s) / APK(s) > Build APK(s)`.
3. Output: `app/build/outputs/apk/debug/app-debug.apk`.

### Option B — command line

```bash
cd corp-app/
./gradlew assembleDebug        # or: gradle assembleDebug
```

### Packaging it for the scenario

```bash
cp app/build/outputs/apk/debug/app-debug.apk corp-app.apk
```

`ansible/base_config.yml` expects the built APK at exactly
`apps/corp-app/corp-app.apk` (this directory, next to this README).

Do **not** build/ship the `release` variant — the lab depends on the
`debug` variant's `debuggable=true` (for `run-as` access during the
original RCE's manual-verification steps, kept here for consistency
even though this app's own detection doesn't require it).

## Points to confirm empirically

- That `adb shell settings put global http_proxy <attacker-ip>:8080`
  (run in `after_clone.yml`) actually takes effect for
  `HttpURLConnection` without a device reboot — this is the commonly
  documented behavior, but verify it on the exact API 30 system image
  the role installs.
- That `getCodeCacheDir()` behaves as expected (not cleared) across
  the app restart between stages 2 and 3 on that same system image.
