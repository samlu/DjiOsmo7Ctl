# Om7Ctl — AI Agent Working Guide (AGENTS.md)

Welcome to **Om7Ctl** (`com.a0soft.gphone.om7ctl`). This guide is the authoritative reference for autonomous AI agents and coding assistants collaborating on this repository.

---

## 1. Core Operating Directives

1. **Mandatory Specification Review**:
   - [`Specification.md`](Specification.md) is the **single authoritative source of truth** for Om7Ctl's architecture, BLE/DUML protocol, safety allow-list, 3-axis control model, logging/export pipeline, and UI flows.
   - Before designing, implementing, refactoring, or reviewing any code, agents **MUST read `Specification.md`** in full.
   - Any architectural change, protocol finding, UI update, or new feature MUST be reflected in [`Specification.md`](Specification.md). Its §7.2 is the single source of truth for the test plan; §8 tracks the verification status of each opcode.
2. **Hardware Safety First (Non-Negotiable)**:
   - Every outgoing DUML command MUST pass through `GimbalSafetyGate.check(cmdSet, cmdId, payload)`.
   - **NEVER** send blocked/dangerous commands: calibration (`04/08`), parameter save/reset (`04/11`, `04/13`), suspend (`04/0D`), lock (`04/39`), `04/4C` (not allow-listed in v1.0.0; `mode >= 3` always blocked), firmware update commands, or fuzzed/unknown opcodes.
   - Unverified opcodes (currently `04/14` angle move; `04/0C` roll and `04/3A` orientation are live-verified on OM7 `0x6A`) are sent ONLY when the **Experimental commands** toggle is ON (default OFF, auto-reset on every launch, logged at `WARN`). Experimental mode never unblocks the blocked list. Each allow-list entry carries a `verified` flag; flip it only after a logged hardware check recorded in `Specification.md` §8.
   - Every continuous speed command (`04/0C`) MUST carry a short watchdog duration (`0.2 s` = byte `2`) so the gimbal halts automatically if BLE stalls or the app crashes. The gate rejects `04/0C` duration `0` or `> 3`, and any axis `|v| > 1200` (hard limit; the user speed cap is clamped earlier in `GimbalCommands`). Emergency STOP zero-speed frames also use byte `2`, clear the write queue, dispatch frame 1 immediately and schedule frame 2 `40 ms` later (neither coalesced); they are ordinary valid `04/0C` frames — the gate has NO bypass path.
   - Before triggering physical motor moves on a connected device over ADB, confirm the phone is safely mounted and unobstructed, and start with gentle speeds (`≤ 10–15°/s` for `≤ 600 ms`).
3. **Concrete Implementations Only**:
   - Never provide vague or high-level hand-waving. Provide exact code, file paths, diffs, and precise terminal commands.
   - Preserve existing code comments, docstrings, and formatting conventions unless explicitly asked to modify them.
4. **Strict Commit & Push Policy**:
   - **NEVER** execute `git commit` or `git push` automatically. Always ask or wait for explicit user approval before committing or pushing.
5. **Mandatory Test Coverage & Verification**:
   - Write dedicated JVM unit tests under `om7lib/src/test/java/com/a0soft/gphone/om7ctl/om7/` and `app/src/test/java/com/a0soft/gphone/om7ctl/` for **every main function** (BLE permissions/state machine, protocol codecs, CRCs, safety gates, telemetry decoders, motion shapers, 3-axis button/joystick/recenter/Set Home/Go Home/orientation/STOP controller arbitration, ViewModel state transitions, preferences, persistent BLE notification spec, device info/email export, version-code validation — in `buildSrc/src/test/kotlin/` — and logger behavior).
   - Run `.\gradlew.bat :om7lib:testDebugUnitTest :app:testDebugUnitTest` **and** `.\gradlew.bat -p buildSrc test` and verify a 100% pass rate before concluding any implementation task.
   - Keep `README.md` synchronized with any user-visible workflow, permission, or control change.
   - **BLE / DUML Command Sync Rule**: Whenever any BT/DUML command is added, changed, verified/re-classified, or removed (`GimbalCommands.kt`, `GimbalSafetyGate.kt`, `TelemetryDecoder.kt`, `DumlCodec.kt`), you **MUST** update the **Known Bluetooth (BLE / DUML) Commands** section of [`README.md`](README.md) in the same change (alongside `Specification.md` §3.3 / §3.4 / §8).

---

## 2. Scope & Localization Rules

1. **Strictly Controller-Only Scope**:
   - Do **NOT** add CameraX/Camera2, video/audio capture, AI tracking, MediaPipe, YOLO, OpenCV, WebRTC, or `INTERNET` / `CAMERA` / `RECORD_AUDIO` permissions.
2. **English-Only (v1.0.0) with Clean Resource Discipline**:
   - Support English only in `app/src/main/res/values/strings.xml`.
   - Do **NOT** hardcode user-facing UI strings in Kotlin/Compose files — always reference `stringResource(R.string.*)` so future localization requires zero code refactoring.
3. **Versioning Rule**:
   - `appVersionName` in `app/build.gradle.kts` MUST follow `X.Y.Z` (or `X.Y.Z-betaNN`, `NN` in `01..98`; `-beta00`/`-beta99` rejected; no `v` prefix or other suffixes; major `0..20`, minor/patch `0..999`).
   - `versionCode` MUST be derived exclusively via `computeAndValidateVersionCode(appVersionName)` (`major * 100_000_000 + minor * 100_000 + patch * 100 + stage`, where stable `stage = 99`, e.g., `1.0.0` → `100_000_099`). The function lives in `buildSrc/src/main/kotlin/`; `VersionCodeTest` lives in `buildSrc/src/test/kotlin/` (app tests can't see buildSrc classes) and runs via `.\gradlew.bat -p buildSrc test`.

---

## 3. Build, Test & Device Execution Commands

All commands run via Windows PowerShell 5.1 (do not use `&&` chaining; use `;` and check `$LASTEXITCODE`).

### Environment Paths
Set `ANDROID_HOME` (your Android SDK path) and `JAVA_HOME` (JDK 17+). On Linux/macOS, replace `.\gradlew.bat` with `./gradlew`.

### Compilation & Unit Tests
```powershell
$env:ANDROID_HOME = "<PATH_TO_ANDROID_SDK>"
$env:JAVA_HOME = "<PATH_TO_JDK_17>"

# Run all JVM unit tests
.\gradlew.bat :om7lib:testDebugUnitTest :app:testDebugUnitTest
.\gradlew.bat -p buildSrc test   # VersionCodeTest

# Build & publish :om7lib AAR to mavenLocal()
.\gradlew.bat :om7lib:assembleRelease :om7lib:publishToMavenLocal

# Assemble debug & release (R8) APKs
.\gradlew.bat :app:assembleDebug :app:assembleRelease

# Output APK path patterns:
# app/build/outputs/apk/debug/Om7Ctl-v<VERSION>-<TIMESTAMP>-debug.apk
# app/build/outputs/apk/release/Om7Ctl-v<VERSION>-<TIMESTAMP>.apk
```

### ADB Device Operations
```powershell
$adb = "$env:ANDROID_HOME\platform-tools\adb.exe"

# List connected devices
& $adb devices -l

# Install latest debug APK (granting runtime permissions for testing)
$apk = Get-ChildItem app\build\outputs\apk\debug\*.apk | Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName
& $adb -s <DEVICE_ID> install -r -g $apk

# Launch MainActivity
& $adb -s <DEVICE_ID> shell am start -n com.a0soft.gphone.om7ctl/.MainActivity

# Inspect Om7Ctl logs via logcat
& $adb -s <DEVICE_ID> logcat -d -v time | Select-String -Pattern "Om7Ctl|OM7|AppLogger|BLE|DUML"
```

---

## 4. Critical OM7 BLE & Architecture Gotchas

1. **DJI Mimo Conflict (`mimo.sz`)**:
   - Only one app can control the OM7 over BLE at a time. DJI Mimo often stays connected in the background (`BluetoothProfile.GATT`).
   - Always check `BluetoothManager.getConnectedDevices(BluetoothProfile.GATT)` on connect and warn the user to force-stop DJI Mimo if the MAC is already held.
2. **Do Not Require OS Bluetooth Bonding**:
   - OM7 DUML control (`FFF0`/`FFF4`/`FFF5`) works unbonded. OS bonding exposes HID (`0x1812`) and can interfere with control/reconnection. Surface a warning if `device.bondState == BOND_BONDED`.
3. **Background 5 s Grace Disconnect & Quit Teardown**:
   - In `MainActivity.onStop()` check `if (isChangingConfigurations) return` first (screen rotation while clamped in the gimbal must NOT cancel Re-center/Go Home/Orientation jobs or disconnect BLE).
   - On genuine background `onStop` (`!isChangingConfigurations`), immediately send zero-speed stop and cancel Re-center/Go Home/Orientation jobs; after a `5 s` grace delay (so quick switches/choosers stay live), cleanly disconnect GATT (`gatt.disconnect()` + `gatt.close()`) and clear the persistent notification while retaining the saved MAC for fast (`~180 ms`) auto-reconnect on `onStart`.
   - On explicit **App Quit** (root `BackHandler` on `ControlScreen`, finishing `MainActivity.onDestroy`, or Recents swipe-away via `Om7TaskRemovalService.onTaskRemoved`), immediately (`0 s`) call `emergencyStop()`, synchronous `Om7Gimbal.disconnectSync(forget = false)`, cancel the notification, and call `AppLogger.markCleanShutdownSync(...)`.
4. **Duplicate `discoverServices()` / `CCCD` Race**:
   - Android can fire `onMtuChanged` more than once on connect. Guard `discoverServices()` with a per-connection flag and track a monotonic `connectEpoch` so stale GATT callbacks never overwrite a newer session.
5. **1 Hz Attitude Telemetry vs 18.4 Hz Physical Joystick**:
   - OM7 pushes authoritative 3-axis quaternion attitude (`04/05`) at **1.0 Hz** only (no *decoded* faster push; `04/66` at 5 Hz is a candidate pending decoding — see `Specification.md` §8).
   - Physical handle joystick deflection (`04/57`) arrives at **~18.4 Hz** (`int16` `±660`). Use `04/57` for instant visual physical-stick feedback and recenter cancellation, while keeping numeric `Yaw / Pitch / Roll` degrees anchored to `04/05` so values never drift.
6. **Hardware Verification Status (OM7 `0x6A`, `GB98W`)**:
   - `04/0C` (Yaw, Pitch, and Roll — camera-view signs `SIGN_YAW/PITCH/ROLL = -1f`, `SIGN_PAN_MOTOR = +1f`) and `04/3A` (Portrait/Landscape) are **verified** on OM7 (`0x6A`). `04/14` angle move returned no ACK / zero movement and remains Experimental (`angleMoveVerified = false`). Future bring-up probes run via debug-only `BringUpScreen` (≤ 10°/s, ≤ 600 ms per probe); log results clearly and handle non-ACK or ignored commands gracefully without crashing or looping.
   - `04/27` decode: test exact standby signatures (`00 00 11 00 01` legacy and `00 84 00 00 21` live OM7 `0x6A`) BEFORE the portrait bit (`0x10`), or standby misreads as Portrait/Landscape.
7. **Write Queue & Arbitration**:
   - All DUML writes on `FFF5` use `WRITE_TYPE_NO_RESPONSE` (`250 ms` in-flight callback watchdog; DUML `flags 0x40` → `0x80` on `FFF4` provides application-layer ACKs, awaited separately with a `1 s` timeout, logged, no retry loop). Latest-wins coalescing for `04/0C` operates strictly at the unstarted **whole-frame** level *before* chunking so `MTU = 23` multi-chunk frames are never interleaved. Emergency STOP clears the queue, preempts any stalled write after `200 ms`, dispatches frame 1 immediately, and schedules frame 2 `40 ms` later (both exempt from coalescing; `clearEpoch` cancels the 40 ms callback if disconnected first).
   - Speed-source arbitration is per axis (highest priority wins, equal priorities summed and clamped; `PRIORITY_MANUAL` clamped to user `maxSpeedDps`, autonomous `PRIORITY_RECENTER` clamped to `HARD_MAX_SPEED_DPS`). User axis-invert applies only to manual controls (`applyUserInvert = true`), never closed-loop `SRC_RECENTER`. Whenever an opcode has `verified = false` and Experimental is OFF, the controller blocks/zeroes it and the UI disables that control. The controller reads the raw `04/57` flow (never conflated) for physical-stick cancel/suppression.
8. **Pointer Cancellation & Stuck-Motion Prevention**:
   - Every press-and-hold button and virtual joystick MUST reset velocity to `0` in `finally` / `onCancel` / `DisposableEffect` and on app pause. Never leave a non-zero speed source active after touch loss or rotation.
9. **Log Disk & Thermal Discipline**:
   - Never log 25 Hz control ticks or 18.4 Hz raw idle `04/57` frames at `INFO` level. Log high-frequency detail only at `DEBUG` (and summarize movement stretches at `INFO`).
   - Default log level is `INFO` (file and viewer); Verbose/DEBUG is opt-in and auto-resets.
   - Always flush `AppLogger` before building the ZIP bundle for Email Share, and include `device_info.txt` (app/device/OM7 diagnostics, MAC masked by default) inside the archive. Set `ClipData` on the share intent, cap the ZIP at 20 MB, and delete old exports.
10. **Android 12+ vs Android 9–11 BLE & Notification Permissions**:
   - Request `BLUETOOTH_SCAN` (`neverForLocation`) + `BLUETOOTH_CONNECT` on API 31+; request `ACCESS_FINE_LOCATION` on API 28–30. Handle `SecurityException` defensively in all BLE calls.
   - In `:app` only, request `POST_NOTIFICATIONS` once on first cold launch on API 33+ for the persistent BLE status notification (never re-prompt on rotation or after denial).

---

## 5. Code Review Checklist

Before merging PRs or cutting a release, verify every domain below:

1. **Hardware Safety & Protocol (`S1`–`S4`)**:
   - `S1`: All BLE writes route through `GimbalSafetyGate`; blocked opcodes (`04/08`, `04/11`, `04/13`, `04/0D`, `04/39`, `04/4C`) have unit tests proving rejection; unverified opcodes are rejected unless Experimental mode is ON.
   - `S2`: CRC-8 (`0x77`) and CRC-16 (`0x3692`) match DUML v1 reference vectors; `DumlParser` survives split, merged, and malformed frames without OOM.
   - `S3`: Every `04/0C` speed frame carries a short watchdog duration (`0.2 s`, gate accepts 1..3); Emergency STOP cancels all sources, clears the write queue, dispatches frame 1 immediately and schedules frame 2 `40 ms` later (neither coalesced).
   - `S4`: No `CAMERA`, `RECORD_AUDIO`, or `INTERNET` permissions exist in `AndroidManifest.xml`.
2. **Concurrency & BLE Lifecycle (`C1`–`C4`)**:
   - `C1`: Single-threaded BLE write queue with `250 ms` in-flight watchdog and whole-frame coalescing safe under `MTU = 23`; no concurrent GATT writes/descriptor writes.
   - `C2`: `connectEpoch` guards stale `BluetoothGattCallback` events; `discoverServices()` runs once per connect.
   - `C3`: Genuine background `onStop` (`!isChangingConfigurations`) stops motion, cancels Re-center/Go Home/Orientation jobs, and cleanly disconnects BLE after a `5 s` grace period; rotation keeps BLE & autonomous jobs alive; foreground resume cancels the timer or auto-reconnects cleanly; quit (`BackHandler` / finishing `onDestroy` / `onTaskRemoved`) disconnects synchronously. Bluetooth-off/permission-revoked is treated as link loss.
   - `C4`: Pointer cancel and screen rotation immediately zero active manual button holds/joystick (no stuck velocity); physical stick movement immediately suppresses app Yaw/Pitch and cancels Re-center jobs.
3. **Logging, Diagnostics & Platform (`P1`–`P4`)**:
   - `P1`: Every main function logs clear diagnostic messages; `UncaughtExceptionHandler` writes synchronously before crash exit.
   - `P2`: Email Share flushes writer, bundles `device_info.txt` + active/rotated logs via `FileProvider`, grants `FLAG_GRANT_READ_URI_PERMISSION` and sets `ClipData`; ZIP ≤ 20 MB; old exports deleted.
   - `P3`: API 28–37 BLE + API 33+ one-shot `POST_NOTIFICATIONS` permission handling verified; `computeAndValidateVersionCode` matches `appVersionName` and cannot overflow; all UI strings live in `values/strings.xml`; edge-to-edge and landscape layouts keep STOP reachable (enabled only while moving); Experimental-gated controls render disabled when unverified & Experimental is OFF; Volume-Down STOP is opt-in (default OFF).
   - `P4`: R8 release build (`assembleRelease`) succeeds without stripping DUML/Compose/FileProvider classes.
4. **Automated Verification (`T1`–`T2`)**:
   - `T1`: `.\gradlew.bat :om7lib:testDebugUnitTest :app:testDebugUnitTest` and `.\gradlew.bat -p buildSrc test` pass 100%.
   - `T2`: `Specification.md` and `README.md` (including the **Known Bluetooth (BLE / DUML) Commands** section) reflect the current implementation.
