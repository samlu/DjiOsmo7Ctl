# Om7Ctl — System & Functional Specification

## 1. Overview

**Om7Ctl** is a lightweight, dedicated Android controller application for the **DJI Osmo Mobile 7 (OM7)** handheld gimbal over Bluetooth Low Energy (BLE) using DJI's DUML v1 binary protocol — requiring **no DJI Mimo app**, **no camera/video preview**, and **no AI subject tracking**.

### 1.1 Product Goals & Scope
* **In Scope:**
  * BLE discovery, connection, auto-reconnection, and clean disconnection for DJI OM7 gimbals.
  * Real-time 3-axis (**Pan / Tilt / Roll**) attitude & telemetry display, reflecting both app-driven moves and physical gimbal handle joystick/button movements.
  * 3-axis manual control via **directional step/hold buttons** AND an interactive **on-screen 3-axis joystick UI** (2-axis Pan/Tilt thumbstick + spring-return Roll control), with the active Buttons/Joystick tab persisted in preferences.
  * One-tap **Re-center**, persistent **Set Home / Go Home** (handle-relative pose), **Portrait / Landscape** orientation toggle, persistent **BLE status notification** (Disconnect action), and always-accessible **Emergency STOP** (enabled while moving).
  * Comprehensive **file-backed rolling diagnostics logger**, an **in-app Log Viewer** with severity/subsystem filters and verbosity toggle, and **Email Share** bundling logs with full app/device/gimbal diagnostics.
  * **Hardware Bring-Up Gate (Completed on Pixel 6 Pro + OM7 `0x6A` `GB98W`):** `04/0C` (all 3 axes including Roll) and `04/3A` (Portrait/Landscape) are live-verified (`verified = true`) and enabled out of the box; `04/14` angle move was confirmed unsupported/ignored by OM7 firmware and remains behind the `Experimental commands` toggle (§8).
  * **Comprehensive Test Coverage:** Dedicated automated test cases covering **every main function** (BLE connect/disconnect, 3-axis buttons, 3-axis joystick, re-center, portrait/landscape, live 3-axis position + physical joystick tracking, emergency STOP, safety gate, logging/viewer/email export, preferences, permissions, and version-code validation). **§7.2 is the single source of truth for the test plan.**
  * **Repository Guidance:** Maintain `AGENTS.md` alongside this spec prior to implementation.
  * English-only UI for v1.0.0 (all UI copy externalized in `res/values/strings.xml` for clean future localization).
* **Explicitly Out of Scope:**
  * Camera preview, photo/video capture, CameraX/Camera2 integration, MediaStore gallery.
  * AI subject tracking, hand gesture recognition, face/object detection, Mirage/YOLO/MediaPipe/OpenCV.
  * WebRTC live view / remote web server.
  * Gimbal calibration, parameter persistence/reset, firmware flashing, or DJI cloud services.

### 1.2 Platform, Identity & Versioning
| Property | Value |
|---|---|
| **App Name** | `Om7Ctl` |
| **Application ID / Package** | `com.a0soft.gphone.om7ctl` |
| **Current Version Name** | `1.0.0` |
| **Computed `versionCode`** | `100000099` (via `computeAndValidateVersionCode("1.0.0")`) |
| **Minimum SDK (`minSdk`)** | `28` (Android 9 Pie) |
| **Target SDK (`targetSdk`)** | `37` (Android 17) |
| **Compile SDK (`compileSdk`)** | `37` (minor API level `1`) — `AGP 9.5.3`, `Kotlin 2.5.0`, `compose-bom:2026.12.00`; with AGP 9 use built-in Kotlin (no separate `kotlin-android` plugin) |
| **Language & JVM Target** | Kotlin `2.5.0`, Java `17` |
| **AGP & Compose** | AGP `9.5.3`, Jetpack Compose Material 3 (`compose-bom:2026.12.00`) |
| **Supported Languages** | English (`values/strings.xml`) only in v1.0.0 |

#### Version Code Calculation Formula
`app/build.gradle.kts` derives `versionCode` deterministically from `appVersionName` via `computeAndValidateVersionCode(version: String): Int`:
```text
regex: ^(\d+)\.(\d+)\.(\d+)(?:-beta(\d{2}))?$      (no `v` prefix, no other suffixes)

major ∈ [0, 20], minor ∈ [0, 999], patch ∈ [0, 999]
stage = 99 (stable release) | NN from `-betaNN` (exactly two digits, 01..98; `-beta00` and `-beta99` are REJECTED)

versionCode = major * 100_000_000 + minor * 100_000 + patch * 100 + stage

The computed value MUST be ≤ 2_100_000_000 (Play limit; also < Int.MAX_VALUE = 2_147_483_647). With major ≤ 20 the maximum is 2_099_999_999, so it is always in range; the function still asserts it.
```
* Example: `0.0.1` → `0*100_000_000 + 0*100_000 + 1*100 + 99 = 199`.
* Example: `0.1.0-beta02` → `100_002`.
* Example: `1.0.0` → `100_000_099`.
* **Testability:** `computeAndValidateVersionCode` lives in `buildSrc/src/main/kotlin/` as plain Kotlin; `app/build.gradle.kts` only calls it. `VersionCodeTest` lives in `buildSrc/src/test/kotlin/` (app unit tests cannot see buildSrc classes) and runs via `.\gradlew.bat -p buildSrc test` (Gradle 8+ no longer runs buildSrc tests automatically; `buildSrc/settings.gradle.kts` makes `-p buildSrc` resolve as its own build, and `buildSrc/build.gradle.kts` declares its own `repositories { mavenCentral() }` to resolve JUnit).
* Output APK filename format: `Om7Ctl-v<versionName>-<yyyyMMdd_HHmmss>[-debug].apk`.
* **Release Build & Signing:** Optional `keystore.properties` release signing config (file git-ignored) (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) with `isMinifyEnabled = true` and `isShrinkResources = true` on `release`.

---

## 2. System Architecture & Directory Map

Single-Activity MVVM architecture with unidirectional data flow (`StateFlow` / `SharedFlow`), Application-scoped BLE/controller singletons (surviving Activity rotation), clean hardware abstraction interfaces for deterministic JVM testing, and zero camera/ML dependencies.

```mermaid
flowchart LR
    subgraph UI["Compose Material 3 UI"]
        Main["ControlScreen\n(Status + 3-Axis HUD + Buttons + Joystick)"]
        Scan["ConnectSheet\n(BLE Scanner & Link Diagnostics)"]
        Logs["LogViewerScreen\n(Filter, Verbosity, Email Share)"]
    end

    subgraph VM["State & Orchestration"]
        CVM["ControlViewModel\n(UI State, Speed Sources, Recenter/Orient)"]
    end

    subgraph Domain["Gimbal & Control Core (Pure Kotlin where possible)"]
        Ctrl["GimbalController\n(25 Hz Tick Loop, Priority Arbiter,\nMotionShaper, ACK Waiters)"]
        Gate["GimbalSafetyGate\n(Strict Command Allow-List)"]
        Duml["DumlCodec & DumlParser\n(CRC-8/16, Frame Reassembly)"]
        Telem["TelemetryDecoder\n(04/05 Quat, 04/27 Mount,\n04/57 Stick, 05/06 Battery)"]
    end

    subgraph Platform["Android Platform Layer"]
        Ble["Om7BleClient\n(Android BLE GATT, 5 s Grace Disconnect,\nAuto-Reconnect)"]
        Log["AppLogger\n(Rolling Files, Crash Handler,\nZIP + Device Info Export)"]
    end

    UI <--> CVM
    CVM --> Ctrl
    Ctrl --> Gate --> Duml --> Ble
    Ble --> Duml --> Telem --> Ctrl --> CVM
    UI -.-> Log
    CVM -.-> Log
    Ctrl -.-> Log
    Ble -.-> Log
```

### 2.1 Current Repository & Package Layout (Standalone `:om7lib` Library Module)

All UI-independent OM7 BLE, DUML protocol, safety-gate, telemetry, and 3-axis control APIs live in the standalone Android library module **`:om7lib`** (`io.github.samlu:om7lib:1.0.1`, `om7lib/build.gradle.kts`, `com.vanniktech.maven.publish` + `consumer-rules.pro` + BLE-only `AndroidManifest.xml` + `testFixtures` containing `FakeGimbal`) behind the single public facade class **`Om7Gimbal`** (`Om7Gimbal.create(context, logger)` for production, `Om7Gimbal.createForTransport(...)` for tests). `:om7lib` depends only on the Android SDK, `androidx.core:core-ktx`, and `kotlinx-coroutines-core` — zero Compose, `R`, `AppLogger`, `AppPreferences`, `ControlViewModel`, or `MainActivity` coupling. `:app` consumes `:om7lib` via `implementation(project(":om7lib"))` and `testImplementation(testFixtures(project(":om7lib")))`.

```text
DjiOsmo7Ctl/
├── AGENTS.md
├── Specification.md
├── README.md
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties
├── gradle/
│   ├── libs.versions.toml
│   └── wrapper/
├── buildSrc/
│   ├── settings.gradle.kts                  # Lets `.\gradlew.bat -p buildSrc test` run standalone
│   ├── build.gradle.kts                     # `kotlin-dsl` + JUnit
│   └── src/
│       ├── main/kotlin/VersionCode.kt       # computeAndValidateVersionCode (pure Kotlin)
│       └── test/kotlin/VersionCodeTest.kt   # Parity checks, malformed/overflow rejection
├── om7lib/                                  # Standalone UI-independent Android library module (`io.github.samlu:om7lib`)
│   ├── build.gradle.kts                     # android-library, maven-publish, sourcesJar, testFixtures
│   ├── consumer-rules.pro                   # Consumer R8 keep rules for Om7Gimbal / control models
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml          # BLE-only permissions & uses-feature (no INTERNET/CAMERA/AUDIO)
│       │   └── java/com/a0soft/gphone/om7ctl/om7/
│       │       ├── Om7Gimbal.kt             # Single public facade class (all BLE/control/telemetry/permission APIs)
│       │       ├── Om7Logger.kt             # Pluggable UI-independent logger hook (NO_OP default)
│       │       ├── ble/
│       │       │   ├── BleTransport.kt          # Transport interface for testability
│       │       │   ├── BleQueueAndReconnect.kt  # BleWriteQueue, ReconnectPolicy, BleSessionGuard (pure Kotlin)
│       │       │   ├── Om7BleClient.kt          # Android GATT client, scanner, 5 s grace disconnect
│       │       │   └── BlePermissionHelper.kt   # Runtime permissions (API 28–30 vs 31+) & scan ranking
│       │       ├── protocol/
│       │       │   ├── DumlCodec.kt             # DUML v1 builder + CRC-8 (0x77) + CRC-16 (0x3692)
│       │       │   ├── DumlParser.kt            # Streaming BLE notification reassembler
│       │       │   ├── GimbalCommands.kt        # Payload builders (speed, angle, orient, version)
│       │       │   ├── GimbalSafetyGate.kt      # Hard safety allow-list & blocked command audit
│       │       │   └── TelemetryDecoder.kt      # 04/05 quat/Euler, 04/27 mount, 04/57 stick, 05/06 batt, 04/1C type
│       │       └── control/
│       │           ├── MotionShaper.kt          # Accel + jerk limited velocity shaper & deadband
│       │           ├── GimbalController.kt      # 25 Hz arbiter, ACK waiters, recenter/moveToPose/orient ops, STOP
│       │           └── ControlModels.kt         # Public immutable state/diagnostic/pose models
│       ├── testFixtures/java/com/a0soft/gphone/om7ctl/om7/fakes/
│       │   └── FakeGimbal.kt                # Reusable deterministic JVM fake BleTransport
│       └── test/java/com/a0soft/gphone/om7ctl/om7/
│           ├── Om7GimbalTest.kt
│           ├── ble/{BlePermissionHelperTest,Om7BleStateMachineTest,ScanRankingTest}.kt
│           ├── protocol/{DumlCodecTest,GimbalCommandsTest,GimbalSafetyGateTest,TelemetryDecoderTest,TelemetryReplayTest}.kt
│           └── control/{MotionShaperTest,GimbalControllerTest}.kt
└── app/
    ├── build.gradle.kts
    ├── proguard-rules.pro
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml          # BLE + POST_NOTIFICATIONS + <queries> mailto + FileProvider + TaskRemovalService
        │   ├── res/
        │   │   ├── drawable/{ic_launcher_foreground,ic_launcher_monochrome,ic_stat_gimbal}.xml
        │   │   ├── mipmap-anydpi-v26/ic_launcher.xml
        │   │   ├── values/{colors,strings,themes}.xml
        │   │   └── xml/{data_extraction_rules,file_paths}.xml
        │   └── java/com/a0soft/gphone/om7ctl/
        │       ├── Om7CtlApp.kt                     # Application init (AppLogger + AppPreferences + Om7Gimbal + Notifications)
        │       ├── MainActivity.kt                  # Single-activity Compose host, lifecycle hooks (!isChangingConfigurations), FLAG_KEEP_SCREEN_ON
        │       ├── Om7TaskRemovalService.kt         # Non-foreground service disconnecting BLE on Recents swipe-away
        │       ├── notify/
        │       │   ├── Om7BleNotificationManager.kt     # Persistent BLE status notification (Disconnect action)
        │       │   └── Om7NotificationActionReceiver.kt # Handles notification Disconnect taps
        │       ├── log/
        │       │   ├── AppLogger.kt                 # Rolling file logger, lock-free crash.log, ZIP + device info export
        │       │   ├── LogEntry.kt                  # Timestamped structured log entry + LogLevel + LogSubsystem
        │       │   └── DeviceInfoCollector.kt       # App/OS/hardware/BT/OM7 diagnostics for email share
        │       ├── prefs/
        │       │   └── AppPreferences.kt            # Jetpack DataStore<Preferences>
        │       └── ui/
        │           ├── ControlViewModel.kt          # Single source of truth for UI actions & telemetry StateFlow
        │           ├── theme/Theme.kt               # Material 3 dark theme & semantic status colors
        │           ├── control/
        │           │   ├── ControlScreen.kt         # Main screen (portrait & wide two-pane landscape)
        │           │   ├── AttitudeHudCard.kt       # Pan/Tilt/Roll icon+text readouts + Handle Pan + physical stick reticle
        │           │   ├── AxisButtonsPanel.kt      # Hold/step directional controls for Pan, Tilt, Roll
        │           │   ├── JoystickPanel.kt         # 2-axis Pan/Tilt thumbstick + spring-return Roll rocker
        │           │   └── SettingsSheet.kt         # Axis invert, auto-reconnect, keep-screen-on, speed, Experimental, Vol-Down STOP, debug Bring-Up
        │           ├── connect/
        │           │   └── ConnectBottomSheet.kt    # BLE scanner, conflict warnings, Ping (00/01), disconnect/forget
        │           ├── log/
        │           │   └── LogViewerScreen.kt       # Live log stream, filters, verbosity toggle, Email Share dialog
        │           └── debug/
        │               └── BringUpScreen.kt         # Debug-build only safe opcode probes (§8)
        └── test/java/com/a0soft/gphone/om7ctl/
            ├── log/{AppLoggerTest,DeviceInfoCollectorTest,LogExportTest}.kt
            ├── notify/Om7BleNotificationTest.kt
            ├── prefs/{AppPreferencesTest,InMemoryPreferencesDataStore}.kt
            └── ui/ControlViewModelTest.kt
```

---

## 3. DJI OM7 BLE & DUML v1 Protocol Specification

All protocol constants below are verified against community research (`om7-tracker`, `om-research`, `om6-ble-protocol`, `om6-gimbal`) and confirmed live on an actual **DJI Osmo Mobile 7 (`OM7-40TB3T`, HW `"GB98W"`, type `0x6A`)** connected to a **Pixel 6**, **except entries explicitly marked Experimental / Unverified**, which are validated during bring-up (§8).

### 3.1 BLE GATT Profile
| Attribute | UUID | Direction / Properties | Purpose |
|---|---|---|---|
| **Vendor Service** | `0000FFF0-0000-1000-8000-00805F9B34FB` | Primary Service | DJI DUML transport |
| **Notify Char** | `0000FFF4-0000-1000-8000-00805F9B34FB` | `NOTIFY` (CCCD `0x2902`) | Gimbal → App DUML stream |
| **Write Char** | `0000FFF5-0000-1000-8000-00805F9B34FB` | `WRITE`, `WRITE_NO_RESPONSE` | App → Gimbal DUML commands |
| **Auxiliary Char** | `0000FFF3-0000-1000-8000-00805F9B34FB` | `WRITE`, `NOTIFY` | Unused by default (silent on OM6/OM7) |

* **MTU Negotiation & Fallback:** Request `MTU = 247` immediately after GATT connect (`STATE_CONNECTED`); chunk writes at `mtu - 3` bytes. Start a **`2 s` MTU timeout watchdog**: if `onMtuChanged` does not fire within `2 s`, log a `WARN`, fall back to default `MTU = 23`, and proceed with `discoverServices()`.
* **API 33+ GATT Branching (`minSdk 28` / `targetSdk 37`):** Branch on `Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU` (API 33) for `writeCharacteristic(char, value, writeType)`, `writeDescriptor(desc, value)`, and the 3-arg `onCharacteristicChanged(gatt, char, value)` callback; retain legacy overloads with `@Suppress("DEPRECATION")` for API 28–32.
* **Connection Priority:** Request `CONNECTION_PRIORITY_HIGH` while active in the foreground.
* **No OS Bonding Required:** Connecting over unbonded GATT avoids OS HID interception. Detect and warn the user if:
  1. `device.bondState == BluetoothDevice.BOND_BONDED` (recommend forgetting in Android Bluetooth settings if commands are ignored).
  2. `BluetoothManager.getConnectedDevices(BluetoothProfile.GATT)` already includes the target MAC (another app — typically **DJI Mimo** — is sharing the GATT link; warn user to force-stop DJI Mimo). Suppress false positives from our own lingering OS-level LE ACL teardown via a `10 s` self-disconnect grace window (`SelfDisconnectTracker`, recorded only on clean self-initiated closes from `SETTING_UP`/`CONNECTED`, cleared on `forget`, adapter-off, or once `getConnectedDevices` clears).
* **Service Discovery Guard (`BleSessionGuard`):** Track a monotonic `connectEpoch` and `claimServiceDiscovery(epoch)` so duplicate `onMtuChanged` callbacks or the MTU fallback timer never trigger concurrent `discoverServices()` / `CCCD` writes, and stale callbacks from closed sessions are ignored.
* **Background 5 s Grace Disconnect Policy:** When the app genuinely leaves the foreground (`onStop` **only when `!activity.isChangingConfigurations`** — screen rotation when clamped in the gimbal MUST NOT trigger background disconnect or cancel autonomous Re-center / Go Home / Orientation jobs; active manual touch holds/joystick still zero on pointer cancel / `DisposableEffect` per §6.3):
  * **Immediately** stop any active motor motion (`04/0C` zero speed) and cancel Re-center / Go Home / Orientation jobs (§6.5).
  * Then wait a `5 s` grace delay (avoids thrashing on quick app switches or email-share chooser) before disconnecting BLE cleanly.
  * After the `5 s` grace period, close GATT cleanly (`gatt.disconnect()` + `gatt.close()`), set state to `DISCONNECTED` (`quietPaused = true`), and clear the persistent notification while retaining the saved MAC for fast (~180 ms) auto-reconnect on return. (Live tests on OM7 `GB98W` confirmed 6/6 clean `GATT_CH_CLOSE` disconnects reconnect in ~180 ms.)
  * On `onStart` (foreground return), cancel any pending grace timer (keeping the link live if `< 5 s`) or auto-reconnect immediately to the saved MAC if `> 5 s`.
  * Call `gatt.disconnect()` + `gatt.close()` immediately on explicit user **Disconnect**, **Forget**, **App Quit** (Back on root screen or swipe-away from Recents), or error recovery.
* **Quit vs Rotation vs Background Policy:**
  * **Device rotation** (`isChangingConfigurations = true`): `onStop` and `onDestroy` ignore the transition — BLE link and autonomous Re-center / Orientation jobs stay alive uninterrupted.
  * **Swipe-up / Home / App-switch** (`onStop`, `!isChangingConfigurations`): immediately stops motor motion, cancels autonomous jobs, waits the `5 s` grace delay (quick switches `< 5 s` stay connected), then cleanly disconnects BLE and clears the notification; reopening reconnects automatically.
  * **App Quit**: root `BackHandler` on `ControlScreen` (since Android 12+ otherwise moves the task to background instead of finishing) and `Om7TaskRemovalService.onTaskRemoved` (swipe-away from Recents, `android:stopWithTask="false"`, no foreground-service permission) immediately (`0 s`) call `emergencyStop()`, synchronous `Om7Gimbal.disconnectSync(forget = false)` (`CountDownLatch` on `om7-ble`, `500 ms` timeout), cancel the persistent status notification, and mark clean shutdown. `MainActivity.onDestroy()` repeats this guard only when `!isChangingConfigurations && isFinishing`. Reopening auto-reconnects to the saved OM7.

### 3.2 DUML v1 Framing & CRCs
```text
Offset  Size  Field
0       1     SOF = 0x55
1..2    2     LE16: (length & 0x03FF) | (version << 10), where version = 1 (byte2 |= 0x04)
3       1     CRC-8 over bytes [0..2] (reflected poly 0x8C, init 0x77)
4       1     Sender   (App = 0x02, Gimbal = 0x04, Handle = 0x27)
5       1     Receiver (Gimbal = 0x04, App = 0x02)
6..7    2     Sequence number (uint16 LE, 1..65535 wrapping)
8       1     Flags (0x00 = no ACK, 0x40 = ACK requested, 0x80 = reply)
9       1     cmdSet
10      1     cmdId
11..N-3 var   Payload
N-2..N-1 2    CRC-16 LE over bytes [0..N-3] (reflected poly 0x8408, init 0x3692)
```

### 3.3 Hard Safety Allow-List (`GimbalSafetyGate`)
Every outgoing frame **MUST** pass `GimbalSafetyGate.check(cmdSet, cmdId, payload)` before serialization. Any disallowed command is rejected, logged at `WARN`, and never written to BLE.

| `cmdSet/cmdId` | Name | Payload Format | Status / Policy |
|---|---|---|---|
| `00/01` | Version Query | Empty (`0` bytes) | **Allowed (`verified = true`)** — read-only ping; OM7 replies with HW ID e.g. `"GB98W"` |
| `04/0C` | 3-Axis Speed Control | `int16 yaw, int16 roll, int16 pitch` (`0.1 °/s`, clamped ±1200 = ±120°/s) + `0x80` + `uint8 duration` (`0.1 s`; **gate accepts only 1..3**, app always sends `2` = 0.2 s watchdog) | **Allowed (`verified = true` for Yaw, Pitch & Roll)** — primary motion command. Yaw/Pitch/Roll all verified live on Pixel 6 Pro + OM7 (`0x6A`, `GB98W`). Gate rejects any axis `|v| > 1200` (hard limit, independent of preferences) and duration outside `1..3`. |
| `04/14` | 3-Axis Angle Move | `int16 yaw, int16 roll, int16 pitch` (`0.1°`, clamped ±1800) + `mode` (`0x04` relative / `0x05` absolute) + `uint8 duration` (`0.1 s`) | **Experimental (`verified = false`)** — live probe on OM7 (`GB98W`) returned **no ACK and zero movement**; kept behind Experimental mode. Closed-loop `04/0C` Re-center is the verified path. |
| `04/3A` | Orientation | `int16 angle` (`900` = portrait, `0` = landscape) | **Allowed (`verified = true`)** — verified live both ways on OM7 (`0x6A`, `GB98W`): ACK `fl=80 [00]`, `04/27` flips Portrait (`0x10`) ↔ Landscape (`0x00`), rotation keeps BLE alive. |

**Verification & Experimental Mode Rules:**
* Every allow-list entry carries a `verified` flag in code. Unverified entries are sent ONLY when **Experimental commands** is enabled in Settings (default OFF, auto-reset to OFF on every app launch, logged at `WARN` when enabled).
* Entries move to `verified = true` after a logged Pixel 6 + OM7 hardware check (§8); once `verified = true`, they work unconditionally without Experimental mode.
* Experimental mode can never unblock anything in the Explicitly Blocked list.
* Emergency STOP is an ordinary valid `04/0C` frame (zero speed, duration byte `2`) and passes the gate on its own merits — **the gate has no bypass path**.

**Explicitly Blocked (Unconditionally Rejected in Code in v1.0.0):**
* `04/08` (Auto-calibration), `04/11` (Save params), `04/13` (Reset params), `04/0D` (Suspend), `04/39` (Lock), **`04/4C` (Follow Mode — all modes blocked in v1.0.0; no builder shipped)**, all firmware-update and unknown command sets, and non-empty `00/01` payloads.

### 3.4 Incoming Telemetry Streams (Gimbal → App on `FFF4`)
| Route & Cmd | Verified OM7 Rate | Payload Decoding | Used For |
|---|---|---|---|
| `04→02 04/05` | ~1.0 Hz (49 B) | Bytes `24..39`: unit quaternion `(w, x, y, z)` LE float32 → ZYX Euler `(yaw°, pitch°, roll°)`; legacy fallback bytes `0..5` int16 `0.1°` in order **`pitch` (0..1), `roll` (2..3), `yaw` (4..5)** (legacy DJI layout, distinct from `04/0C`). Byte `6`: mode (`0x86`). Bytes `8..9`: `panMotor` int16 `0.1°`. Byte `10`: `limitFlags` (bit `0x80` = asleep/folded). Bytes `20..21`: `tiltMotor` int16 `0.1°`. | **Primary 3-axis position readout**, recenter feedback, sleep/fold warning |
| `04→02 04/71` | ~1.0 Hz (35 B) | Secondary attitude quaternion (`bytes 0..15`) + 3 floats | Diagnostic telemetry log / cross-check |
| `04→02 04/27` | ~10.0 Hz (5 B) | **Decode order matters:** first test exact standby signatures `00 00 11 00 01` (legacy) and `00 84 00 00 21` (observed live on OM7 `0x6A`, flashing mode icon / motors cut) → `STANDBY`; only otherwise read byte `2` bit `0x10`: `1` = Portrait, `0` = Landscape. (`byte 3 = 0x02` toggles normally during motion.) | **Fast mount orientation state** & standby detection |
| `27→02 04/57` | ~18.4 Hz (8 B) | Bytes `0..1`: `joyX` int16 LE (`±660`), bytes `2..3`: `joyY` int16 LE (`±660`), bytes `4..6`: expected OM7 (`0x6A`) flag layout from `om7-tracker` (`Om7Handle`) — `byte 4`: `0x01` idle, `0x10` trigger 1×, `0x20`/`0x40` trigger double/hold, `0x80` zoom-up end/click; `byte 5`: `0x20` switch, `0x03` zoom-up hold, `0x18` zoom-down hold, `0x04` zoom-down click; `byte 6`: `0x08` record (confirm on this unit during §8 bring-up; log raw bytes on change at `INFO`) | **Real-time physical joystick activity indicator** & event logging |
| `27→02 05/06` | ~1.8 Hz (40 B) | Byte `0`: battery `%` (0..100), bytes `16..17`: cell mV (LE uint16), byte `39`: charging flag (`1` = charging) | Gimbal battery indicator in top bar |
| `04→02 04/1C` | ~2.0 Hz (1 B) | Byte `0`: hardware model ID (`0x6A` = OM7, `0x47` = OM6) | Model identification & log diagnostics |
| `04→02 04/66` | ~5.0 Hz | Layout not yet decoded (bytes 3–4 shift on pan) | **Candidate faster feedback source for Re-center**; log changes during bring-up, promote to verified only after decoding |

**Decoding notes:**
* **Quaternion hygiene:** Before Euler conversion on `04/05`, verify all 4 components `(w, x, y, z)` are finite (`!isNaN() && !isInfinite()`) and compute `norm = sqrt(w² + x² + y² + z²)`. If `norm < 1e-4`, drop the frame and log a `WARN`; otherwise normalize `(w/norm, x/norm, y/norm, z/norm)` prior to ZYX Euler extraction.
* ZYX Euler is singular at pitch ±90°: within `±1°` of that, hold the last good yaw/roll and flag "gimbal-lock region" (the quaternion remains the source of truth).
* Quaternion yaw is relative to the power-on heading and drifts; `panMotor (b8)` is relative to the handle. The HUD MUST label which is which.
* Every opcode in these tables carries a verification status (`verified = true/false`) in code comments and `TelemetryDecoder`; unverified decoders log raw bytes.

### 3.5 Coordinate & Sign Conventions
All control math (buttons, virtual joystick, invert toggles, and Re-center) uses a single canonical sign convention in `GimbalController`, calibrated against the OM7 during bring-up (§8):

| Axis | Positive Command (`+°/s` in `04/0C`) | Physical Camera Motion (Rear-Camera View, Facing Away) | Telemetry Field & Expected Direction |
|---|---|---|---|
| **Yaw (Z)** | `+yaw` (wire `-yaw`, `SIGN_YAW = -1f`) | Pan **Right** (from user's camera view) | `panMotor (b8)` increases (`SIGN_PAN_MOTOR = +1f`) |
| **Pitch (Y)** | `+pitch` (wire `-pitch`, `SIGN_PITCH = -1f`) | Tilt **Up** | `pitch°` — verified by user on OM7 `0x6A` |
| **Roll (X)** | `+roll` (wire `-roll`, `SIGN_ROLL = -1f`) | Roll **CW** (top of phone tilts right) | `roll°` — verified by user on OM7 `0x6A` |

* **Portrait & Landscape Roll Targets (`PORTRAIT_ROLL_DEG`, `LANDSCAPE_ROLL_DEG`):** `04/3A` uses `900` (`+90°`) for Portrait and `0` for Landscape, while quaternion ZYX resting roll depends on OM7 mount handedness. Live verification on Pixel 6 Pro + OM7 (`0x6A`) confirmed **Portrait `-90.2°`** (`PORTRAIT_ROLL_DEG = -90.0f`) and **Landscape `+179.8° / -180.0°`** (`LANDSCAPE_ROLL_DEG = -180.0f`); both constants are shared by `GimbalCommands` and Re-center so `targetRoll` never commands a 180° flip.

---

## 4. Detailed Functional Requirements

### 4.1 BLE Connection Management (Connect / Disconnect)
* **Permission Flow:**
  * Android 12+ (API 31+): request `BLUETOOTH_SCAN` (with `neverForLocation`) and `BLUETOOTH_CONNECT`.
  * Android 9–11 (API 28–30): request `ACCESS_FINE_LOCATION` (required by Android BLE scanning).
  * Show a clear rationale banner and "Open App Settings" fallback if permanently denied; handle Bluetooth adapter disabled state gracefully.
* **Scan & Connect Sheet (`ConnectBottomSheet`):**
  * Active low-latency scan (`12 s` timeout, stoppable/restartable).
  * Prioritize and highlight devices advertising service `FFF0` or matching names `OM7*` / `OM*` / `Osmo*` / `DJI*`, sorted by match likelihood then RSSI (`dBm`).
  * Display MAC address, RSSI, `FFF0` badge, and current link state (`Idle`, `Scanning`, `Connecting`, `Setting up`, `Connected`, `Disconnected`, `Error`).
  * **Remembered Gimbal & Auto-Reconnect (Scan-Throttle Safe):** Save last connected OM7 address/name in `AppPreferences`. `MainActivity.onStart()` triggers auto-reconnect on cold launch, warm reopen, and reopening after a background notification `Disconnect` (skipping config-change rotations and honoring the `autoReconnect` toggle). Offer one-tap reconnect as well. Each `connectGatt(autoConnect = false)` attempt enforces a **`CONNECT_TIMEOUT_MS = 15_000 ms`** timeout watchdog so offline gimbals don't stall on Android's ~30 s default. On unexpected link drop or timeout, reconnect using bounded backoff `1 s → 2 s → 3 s → 5 s → 10 s → 30 s → 60 s` (then repeating `60 s` up to `10 min` total):
    * **Android BLE Scan Throttle Guard (5 scans / 30 s limit):** For short backoff steps (`< 10 s`), attempt direct `BluetoothAdapter.getRemoteDevice(savedMac).connectGatt(...)` **without** starting a new BLE scan. Only fall back to a brief BLE scan on intervals `≥ 10 s` (enforcing a strict `≥ 7 s` cooldown between scan starts across all auto-reconnect attempts) so Android never returns `SCAN_FAILED_SCANNING_TOO_FREQUENTLY`.
    * Because OM7 may refuse connections for 1–6 min after an unclean drop, early failures show `"Gimbal may be refusing connections — retrying"`; after the 10 min cap the state becomes `Error` with a visible **Retry** button.
    * Bluetooth turned off mid-session → stop motion, cancel jobs, show `"Bluetooth off"`, resume reconnect when the adapter returns.
  * **Disconnect & Forget:**
    * **Disconnect:** Sends `04/0C` zero-speed stop, cancels auto-reconnect, closes GATT cleanly, keeps saved device for quick reconnect.
    * **Forget:** Disconnects and clears saved gimbal MAC.
  * **Link Health & Conflict Banner:** If bonded in OS settings or another app (`DJI Mimo`) holds a GATT handle, display a clear warning banner with actionable recovery steps.
  * **Ping / Verify Button (Read-Only):** Sends `00/01` version query with ACK (`0x40`) and displays HW ID + RTT ms (e.g., `"GB98W · 32 ms"`).

### 4.2 Real-Time 3-Axis Position Display (App + Physical Joystick)
* **Authoritative 3-Axis Readout (`AttitudeHudCard`):**
  * Continuously displays **Pan**, **Tilt**, and **Roll** in degrees (`±0.1°` precision) decoded from `04/05` quaternion using compact 2-line icon + text chips.
  * Displays compact secondary telemetry: **Handle Pan (`b8`)** angle relative to the handle (`±0.1°`), **Mount Orientation (`Portrait` / `Landscape` / `Standby` from `04/27`)**, **Battery %** (in the top connection button), and **Telemetry Rate (`Hz`)**.
* **Physical Joystick Responsiveness:**
  * Whenever the user moves the OM7's physical thumbstick (`04/57`, 18.4 Hz), the HUD immediately displays an inline **"Handle stick active"** status pill + live mini-reticle / deflection indicator (`X%`, `Y%`) and logs the move summary on release (`HandleWatch` pattern).
  * Because OM7's hardware attitude push (`04/05`) updates at **1.0 Hz**, the 3-axis degree readouts update on every incoming `04/05` packet, normalized to `(-180°, +180°]` (never fabricated drift). `TelemetryDecoder.unwrapAngle()` is also provided for shortest-arc animation if visual needles are used.
  * If `limitFlags & 0x80 != 0` or `04/27` reports standby (`00 00 11 00 01` or OM7 `00 84 00 00 21`), show a prominent **"Gimbal in Standby — press M on OM7 to wake"** warning banner.
  * HUD distinguishes world **Pan** (`yawDeg`, power-on ref) from **Handle Pan** (`panMotorDeg`, handle ref) and shows `"Gimbal-lock region (near ±90° pitch)"` when pitch is within ±1° of ±90°.
  * `ControlViewModel` deduplicates idle `04/57` packets (`joyX/joyY/rawFlags` unchanged) so 18.4 Hz idle telemetry does not trigger recomposition churn, while `GimbalController` consumes the **raw, unconflated** `04/57` stream for immediate physical-stick Recenter cancel and app-input suppression.

### 4.3 3-Axis Button Controls (`AxisButtonsPanel`)
* Provides explicit, ergonomic touch targets for all 3 axes:
  * **Yaw (Pan):** `Yaw Left (◀)` / `Yaw Right (▶)`
  * **Pitch (Tilt):** `Pitch Up (▲)` / `Pitch Down (▼)`
  * **Roll:** `Roll CCW (↺)` / `Roll CW (↻)`
* **Dual Interaction Modes (Hold + Tap):**
  * **Press & Hold:** Streams smoothed `04/0C` speed commands at **25 Hz** (`duration = 0.2 s`) using `MotionShaper` (limited acceleration & jerk) for smooth starts and stops; sends zero-speed stop on finger release (after the 250 ms minimum-nudge window below) and **immediately** on pointer cancel, rotation, or STOP (`pointerInput` cancel-safe; the minimum window never applies to cancel).
  * **Short Tap (Step Nudge) — Minimum Motion & Immediate Cancellation:** Streaming starts immediately on press (no added latency). On release, if the press lasted `< 250 ms`, motion continues until `250 ms` after press, then ramps to zero. Travel is therefore monotonic in press length: any press moves at least one nudge (≈ 3.75° at Slow, 10° at Medium, 20° at Fast, before ramp losses) and longer presses always move more. Any active minimum-nudge continuation is **cancelled immediately** (bypassing the 250 ms minimum) upon: pointer cancel, pressing an opposite-direction button on the same axis, touching the virtual joystick, physical joystick deflection (`04/57`), switching between Buttons/Joystick tabs, navigating away from `ControlScreen`, BLE disconnect, or `STOP`.
* **Speed Preset Selector:** `Slow (15°/s)` | `Medium (40°/s)` | `Fast (80°/s)` (plus optional fine slider `5–120°/s`, persisted in preferences).
* **Experimental-Gated Controls:** Any control whose underlying opcode is still marked `verified = false` (Roll buttons/rocker, Portrait/Landscape button prior to §8 sign-off) is rendered **disabled** while Experimental commands is OFF, with the hint `"Experimental — enable in Settings"` (Portrait/Landscape adds `"or double-press the handle's Switch button"`). Once promoted to `verified = true` in §8, the control is always enabled whenever connected and awake.
* **Axis Invert Toggles (Settings sheet):** Independent `Invert Yaw`, `Invert Pitch`, `Invert Roll` booleans in case user holds gimbal facing themselves vs away.

### 4.4 3-Axis On-Screen Joystick UI (`JoystickPanel`)
* **2-Axis Virtual Thumbstick (Pan & Tilt):**
  * Circular touch pad (`164 dp` portrait / `140 dp` compact landscape) with crosshair guides, deadzone ring (`8%`), and draggable thumb puck.
  * Dragging maps normalized `(x, y) ∈ [-1, 1]` with quadratic response curve (`sign(v) * v²`) to `(yawDps, pitchDps)` up to the selected max speed.
  * Releases cleanly back to `(0, 0)` on `UP` or `CANCEL` pointer events and unconditionally commands zero velocity.
  * **Press & Hold Center to Re-center:** Holding the thumbstick inside its center zone (`radius ≤ 25%`) for `600 ms` shows an animated radial ring (suppressing velocity while inside the center-hold ring), fires haptic confirmation, and triggers closed-loop **Re-center** (dragging outside cancels the hold timer).
  * Displays live commanded output (`Pan +24.5°/s · Tilt -10.0°/s`).
* **Integrated 3rd-Axis Roll Control (Roll Z):**
  * Directly below the circular thumbstick: a horizontal **spring-return Roll slider/rocker** (`↺ CCW ◄───●───► CW ↻`).
  * Dragging left/right commands proportional Roll angular speed (`rollDps`) simultaneously with Yaw/Pitch; releasing snaps back to `0` and halts roll motion.
  * Supports simultaneous multi-touch (e.g., thumb on Yaw/Pitch stick + other thumb on Roll rocker) via independent `pointerInput` scopes.

### 4.5 Re-center, Portrait/Landscape & Emergency STOP
* **Emergency STOP (Always Visible in Top Bar, Enabled Only While Moving):**
  * High-contrast red `STOP` button reachable from the main screen at all times; **enabled only when connected, awake, and moving** (`!commandedSpeed.isZero` or active `Recentering` / `MovingToPose` / `ChangingOrientation` operation), disabled when completely still or disconnected.
  * Immediately cancels active recenter/orientation coroutines, zeroes all speed sources, clears the pending BLE write queue, dispatches `04/0C (0, 0, 0, duration byte 2)` immediately (preempting any stalled write after `200 ms`), and schedules a **second** `04/0C (0, 0, 0, duration byte 2)` **`40 ms` later** (both frames exempt from latest-wins coalescing).
  * Optional **Volume-Down = STOP** binding while foreground — **opt-in, default OFF** (the OM7 phone clamp can press the side keys and cause spurious STOPs).
* **Re-center Button:**
  * **Implementation:** Closed-loop per-axis proportional recenter (up to **6 passes**, overall timeout **20 s** → `Failed: did not converge` status, abortable instantly via `STOP`, manual button/joystick input, or physical joystick deflection). Prefer `04/66` (5 Hz) as feedback once decoded (§8); otherwise `04/05` (1 Hz). The Roll component runs whenever `04/0C` roll is `verified = true` OR Experimental mode is ON (otherwise skipped):
    1. Wait for a fresh `04/05` frame received **`≥ 100 ms` after the previous pass's motion fully stopped** (frames sampled mid-motion are discarded).
    2. Compute shortest-arc signed errors per axis:
       * `e_yaw = wrap180(0° - panMotor)`
       * `e_pitch = wrap180(0° - pitch)`
       * `e_roll = wrap180(targetRoll - roll)` where `targetRoll = PORTRAIT_ROLL_DEG` if mount is Portrait (`04/27`), else `LANDSCAPE_ROLL_DEG` (verified in §8; never hardcode `0°`).
       * If all active axes have `|e| ≤ 2.0°`, report `Centered` and finish.
    3. **Per-Axis Velocity & Independent Stop Times (No Stall, No Cross-Axis Overshoot):** Default `MotionShaper` limits are `a_max = 240 °/s²` and `j_max = 1200 °/s³` (single named constants shared by buttons, joystick, and Re-center). For each active axis independently with `|e| > 2.0°`:
       * Target cruise speed: `v = clamp(|e| × 1.0 /s, 8.0, 40.0)` (°/s).
       * Let `t_ramp = v / a_max` be the first-order symmetric ramp-time estimate, so the trapezoidal/triangular threshold is `d_tri = v × t_ramp`. (Jerk limiting slightly softens actual travel for short pulses, which is conservative and refined by subsequent closed-loop passes without overshoot.)
       * **Trapezoidal case (`|e| ≥ d_tri`):** With symmetric accel/decel ramps, ramp-up deficit and ramp-down travel cancel, so total travel approximates `v × t_cmd`. Set `t_cmd = clamp(|e| / v, 0.08 s, 4.5 s)`.
       * **Triangular / small-error case (`|e| < d_tri`, e.g., `2.1°`..`d_tri`):** Never stalls at `t ≤ 0`; drive a triangular pulse with `t_cmd = clamp(sqrt(|e| / a_max), 0.08 s, t_ramp)` at commanded `v` so the shaper peaks near `a_max × t_cmd` and converges cleanly across passes.
       * During the pass, each axis drives at `sign(e) × v` until its own `t_cmd` elapses, then zeroes independently while slower axes finish their respective `t_cmd` (the pass finishes at `max(t_yaw, t_pitch, t_roll)` plus shaper ramp-down).
    4. Wait for the next settled `04/05` frame and repeat until converged or pass 6 / 20 s limit is reached (including a final post-pass-6 settled convergence check).
    5. Log each pass's starting angles, per-axis velocities, per-axis `t_cmd`, and final residual error.
  * *(Note: Live bring-up confirmed `04/14` angle move is ignored with no ACK on OM7 `GB98W`; closed-loop `04/0C` is the verified path for both Re-center and Go Home.)*
* **Set Home / Go Home (Custom Handle-Relative Pose):**
  * Explicit **Set Home** | **Go Home** row directly beneath `Re-center` / `Orient`.
  * **Set Home** captures the current handle-relative `GimbalPose(panMotorDeg, pitchDeg, rollDeg, mountState)` via `Om7Gimbal.capturePose()` (enabled once `panMotorDeg` is available) and persists it in `AppPreferences` (`DataStore`), confirming via a short `Toast`. Uses `panMotorDeg` rather than drifting power-on `yawDeg`.
  * **Go Home** (disabled when no Home is saved or disconnected/asleep) calls `Om7Gimbal.moveToPose(pose)`, reusing the same closed-loop `04/0C` loop as Re-center (`±2.0°`, 6 passes, `20 s` timeout, `OperationState.MovingToPose` / `AtTargetPose` / `MoveToPoseFailed`). If saved and current mount orientations differ (`PORTRAIT` vs `LANDSCAPE`), it automatically switches orientation via `04/3A` first (within the same Application-scoped cancellable job, surviving phone rotation), waits `400 ms` + a fresh settled `04/05`, and then moves to the target pose; if `04/3A` fails or is ignored, it stops cleanly and surfaces `NoticeKind.ORIENTATION_FALLBACK`.
  * **Re-center** always targets mechanical center `(panMotorDeg = 0°, pitch = 0°, roll = level)`.
* **Portrait / Landscape Button:**
  * Shows current detected mount state (`Portrait` vs `Landscape`) derived from `04/27` byte 2 (`0x10` bit, after Standby check) and `04/05` quaternion roll.
  * Tapping toggles orientation (survives the resulting Android Activity rotation because `GimbalController` is Application-scoped and `onStop` ignores `isChangingConfigurations`):
    1. Sends `04/3A` (`portrait = 900`, `landscape = 0`) with ACK (`flags = 0x40`) and logs the gimbal's raw reply bytes.
    2. Monitors `04/27` and `04/05` roll over `2.0 s` to verify physical rotation.
    3. **Hardware-aware fallback:** On some OM6/OM7 firmwares, `04/3A` may be ignored (the gimbal handles orientation via double-pressing the physical Switch button or via a 90° Roll command). If `04/3A` receives no ACK or roll does not change by `> 45°`, display a clear non-intrusive status message (`"OM7 ignored 04/3A — double-press Switch button or use ±90° Roll"`) and optionally offer a `±90° Roll` software rotation fallback (logged clearly).

### 4.6 Diagnostic Logging, Log Viewer & Email Share
* **File-Backed Rolling Logger (`AppLogger`):**
  * Storage: internal app storage `context.filesDir/logs/om7ctl.log` with rotation `om7ctl.1.log .. om7ctl.5.log` (`4 MB` per file, up to `24 MB` total; zero external storage permissions required).
  * Architecture:
    * Single `BufferedWriter` on `Dispatchers.IO`, bounded `Channel(4096)` (counts dropped entries instead of OOM), batched flush (`32` lines or `1 s` idle).
    * In-memory ring buffer (`1000` entries) preloaded with tail of disk log (and any `crash.log`) on startup so crash logs remain visible after restart.
    * Mandatory session banners (`===== SESSION START ... =====` and `=== SESSION END (<reason>) ===`).
    * **Lock-Free Crash Capture (`UncaughtExceptionHandler`):** Never touches the `Dispatchers.IO` `BufferedWriter` (avoids deadlock/corruption if the IO thread crashes). Instead, appends the crash timestamp, thread name, and full stack trace synchronously via a dedicated `FileOutputStream(File(logsDir, "crash.log"), true)` with `fd.sync()`, then delegates to the previous uncaught exception handler. `crash.log` is capped at **`256 KB`** (on startup preload, if `crash.log` exceeds `256 KB`, retain only its newest `128 KB` tail so a crash loop cannot grow storage unboundedly), merged into the viewer preload, and included in the exported ZIP (cleared with Clear Logs).
  * **Mandatory Logging Coverage (Every Main Function):**
    * `App`: startup, version/build, lifecycle foreground/background transitions, clean shutdown, uncaught crashes.
    * `BLE`: permission checks, scan start/stop/results, connect attempts, bond/shared-app warnings, GATT state changes, MTU, service discovery, CCCD subscribe/unsubscribe, quiet-pause/resume, write failures, disconnect/reconnect backoff.
    * `DUML`: first sighting of each incoming message type (`src→dst cmdSet/cmdId flags len [hex]`), ACK replies, CRC errors, safety-gate blocks (`WARN`).
    * `Control`: every button press/nudge/hold summary (duration, frame count, peak `yaw/pitch/roll °/s`, measured angle delta), joystick session summary (not spamming 25 Hz per-frame lines at `INFO` — per-frame logged only at `DEBUG`), re-center passes, orientation toggle attempts & results, emergency STOP.
    * `Handle`: physical joystick move summaries and physical button/zoom events from `04/57`.
    * `Telemetry`: first attitude lock, mode/sleep-flag (`0x80`) changes, orientation (`04/27`) changes, battery `%` changes (periodic snapshot every 15 s at `DEBUG` so disk isn't flooded).
* **Log Viewer Window (`LogViewerScreen`):**
  * Accessible via top-bar **Logs** icon on `ControlScreen`.
  * Displays auto-scrolling monospace entries (`[yyyy-MM-dd HH:mm:ss.SSS +elapsed] [LEVEL] [Tag] {thread} message`) with color-coded severity (`ERROR` red, `WARN` amber, `INFO` primary, `DEBUG` muted).
  * **Filter Chips (All Subsystems Covered):**
    * Severity row: `ALL`, `INFO`, `WARN`, `ERROR`
    * Subsystem row (horizontally scrollable): `APP`, `BLE`, `DUML`, `CONTROL`, `HANDLE`, `TELEMETRY`
  * **Verbosity Menu (Bug icon):** Toggle between `Standard (INFO)` (**default**, for both file and viewer) and `Verbose (DEBUG)`. Verbose is opt-in, auto-resets to Standard after 30 min / next launch, and is shown with a banner (25 Hz / 18 Hz frames would otherwise fill 4 MB in ~30 min and evict crash context). When Verbose is ON, `DEBUG` lines go to **both** the file and the RAM ring; when OFF, `DEBUG` lines are discarded at the call site (not written anywhere).
  * **Pause Auto-Scroll** when user scrolls up; jump-to-bottom FAB.
  * **Clear Logs** button with confirmation.
* **Share Logs via Email:**
  * Tapping the top-bar **Share via Email** action opens a lightweight **Share Confirmation Dialog** noting that logs contain gimbal name/diagnostics and providing an opt-in checkbox: **`Include full MAC address`** (default **OFF**).
  * On confirm:
    1. Flushes `AppLogger` active writer synchronously on IO.
    2. **Prunes stale exports FIRST:** Deletes any previous files in `files/logs/export/` *before* generating the new ZIP (never after `startActivity`, because the email chooser returns asynchronously before the email client reads the `FileProvider` URI). Also prunes `files/logs/export/` on app startup.
    3. Generates `device_info.txt` containing:
       * App: `Om7Ctl`, `versionName`, `versionCode`, build type (`debug`/`release`).
       * Device: manufacturer, model, product, Android version, API level, supported ABIs, locale.
       * Bluetooth & OM7: adapter enabled state, connected/last device name, BLE link state, MTU, OM7 HW ID (`"GB98W"`), model ID (`0x6A`), battery `%`, rx/tx/CRC/writeFail counters, current attitude.
    4. **Consistent MAC Privacy:** When `Include full MAC address` is OFF, masks MAC addresses (`AA:BB:CC:**:**:**`) consistently across **both** `device_info.txt` **and** the log file copies streamed into the ZIP (local on-device logs stay unmasked for local debugging).
    5. Packs `device_info.txt` + `crash.log` (if present) + `om7ctl.log` + rotated `om7ctl.*.log` into `files/logs/export/om7ctl-logs-<yyyyMMdd-HHmmss>.zip`, capping the ZIP at `20 MB` (newest files first, noting any truncation in `device_info.txt`) to stay under common 25 MB email limits.
    6. Shares via `FileProvider` (`com.a0soft.gphone.om7ctl.fileprovider`) using an email-targeted `Intent(Intent.ACTION_SEND)` with `selector = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))` (so email clients are prioritized while keeping attachment support; if no email client resolves, fall back to `Intent.createChooser` on plain `Intent.ACTION_SEND` with `type = "application/zip"`), pre-filling:
       * `To:` left blank (`EXTRA_EMAIL` omitted) so the user enters the recipient.
       * `EXTRA_SUBJECT`: `[Om7Ctl v<BuildConfig.VERSION_NAME>] Debug Logs - <Manufacturer> <Model> (Android <Release>)`
       * `EXTRA_TEXT`: inline summary of App/Device/OM7 info so diagnostics are readable even before opening the ZIP attachment.
       * `EXTRA_STREAM`: `FileProvider` content URI with `FLAG_GRANT_READ_URI_PERMISSION` **and** `intent.clipData = ClipData.newRawUri("logs", uri)` (required so the grant reaches the target app through a chooser).

---

## 5. UI & Navigation Flow

Single-Activity Compose Material 3 app with clean, high-contrast dark-friendly industrial telemetry styling (supporting system light/dark theme or dark default):

```mermaid
stateDiagram-v2
    [*] --> ControlScreen
    ControlScreen --> ConnectBottomSheet : Tap Connection Pill
    ConnectBottomSheet --> ControlScreen : Connected / Dismiss
    ControlScreen --> SettingsSheet : Tap Settings Icon
    SettingsSheet --> ControlScreen : Dismiss
    SettingsSheet --> BringUpScreen : Hardware Bring-Up (Debug builds only)
    BringUpScreen --> ControlScreen : Back
    ControlScreen --> LogViewerScreen : Tap Log Icon
    LogViewerScreen --> ShareDialog : Tap Share via Email
    ShareDialog --> EmailChooser : Confirm Export
    EmailChooser --> LogViewerScreen : Return
    LogViewerScreen --> ControlScreen : Back
```

### 5.1 Main Control Screen (`ControlScreen`) Layout
1. **Top App Bar:**
   * Left: **Bordered Connection Button (`OutlinedButton`)** with Bluetooth icon + state (`"Connect OM7"` / `"OM7-40TB3T · 65%"`) + dropdown chevron (`ArrowDropDown`), clearly styled as a tappable control → opens `ConnectBottomSheet`. The disconnected banner chip is also tappable.
   * Right: **Logs icon** (`LogViewerScreen`), **Settings icon** (`SettingsSheet`), and red **STOP** pill button (`≥ 48×72 dp`, enabled only while connected, awake, and moving or running an autonomous operation).
2. **Gimbal Position HUD Card (`AttitudeHudCard`):**
   * Consumer-friendly labels (**Pan**, **Tilt**, **Roll** — not raw aerospace Yaw/Pitch jargon) in compact 2-line icon + text chips (`±0.1°`), an inline header status pill (`Centered`, `At home`, `Stopped`, `Re-centering…`, `Moving to home…`, `Handle stick active` — taking zero extra vertical rows), inline **Handle Pan (`b8`)**, mount badge (`Portrait` / `Landscape` / `Standby`), rate (`Hz`), and compact **Handle Stick** reticle/indicator.
   * **Landscape Single-Screen Joystick:** `JoystickPanel` lays out the `140 dp` thumbstick side-by-side with live Pan/Tilt speed + `Roll` spring rocker so every widget in both **Buttons** and **Joystick** tabs fits on one landscape screen without scrolling.
   * **Persistent BLE Status Notification (`Om7BleNotificationManager`):** Ongoing low-priority notification while `CONNECTING`, `SETTING_UP`, or `CONNECTED` showing device name/battery with a quick **Disconnect** action button (no STOP button). Uses a one-shot `POST_NOTIFICATIONS` prompt on first cold launch on API 33+ (never re-prompts on rotation or after denial).
3. **Quick Action Rows:**
   * Row 1: **Re-center** button · **Portrait / Landscape** toggle button.
   * Row 2: **Set Home** button · **Go Home** button.
   * Row 3: **Speed Preset** segmented control (`Slow` / `Med` / `Fast`).
4. **Control Surface (Segmented Toggle, Persisted in `AppPreferences`):**
   * Material 3 `SingleChoiceSegmentedButtonRow` (with `20 dp` top spacing in portrait) switching cleanly between:
     * **Buttons (`AxisButtonsPanel`):** 3-axis directional pad (Pan ◀/▶, Tilt ▲/▼, Roll ↺/↻) supporting both tap-step and press-and-hold.
     * **Joystick (`JoystickPanel`):** 2-axis circular thumbstick (Pan + Tilt) + horizontal spring-return Roll rocker below it.

### 5.2 Adaptive, Edge-to-Edge, Power & Accessibility
* **targetSdk 37:** Enforce edge-to-edge (insets-aware top bar and controls) and support resizable windows / multi-window; no fixed orientation lock.
* **Landscape / Wide Layout:** Provide a two-pane layout (HUD left, control surface right) since the phone is often clamped landscape; `STOP` stays reachable in every layout.
* **Disconnected & Asleep Control States:** When BLE is not `Connected`, or when the gimbal reports `limitFlags & 0x80 != 0` / `04/27` Standby, disable `AxisButtonsPanel`, `JoystickPanel`, `Re-center`, `Set Home`, `Go Home`, `Portrait/Landscape`, and `STOP` with a clear banner (`"Connect to OM7 to enable controls"` or `"Gimbal in Standby — press M on OM7 to wake"`). Keep `Connection Pill`, `Logs`, and `Settings` always interactive.
* **Keep Screen On:** Enable `WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON` on `MainActivity` while connected in the foreground (configurable toggle in `SettingsSheet`, default **ON**) so screen timeout does not trigger `onStop` mid-shot.
* **Accessibility & Haptics:** Hold buttons expose TalkBack semantics (`onClick` nudge + bounded `300 ms` custom action `"Hold to move"`), min touch target `48 dp` (`STOP ≥ 48×72 dp`); haptic tick on `STOP` and center-hold Re-center.
* **Settings Sheet (`SettingsSheet`):** Hosts `Invert Yaw / Pitch / Roll`, `Auto-reconnect`, `Keep screen on while connected` (default ON), fine speed slider (`5–120°/s`), `Experimental commands` toggle (default OFF, resets on launch), `Volume-Down = STOP` toggle (default OFF), and — when `BuildConfig.DEBUG` is true — a **`Hardware Bring-Up`** button opening `BringUpScreen`.

---

## 6. Concurrency, Threading & Lifecycle Rules

1. **Dedicated BLE / Tick Isolation:**
   * `Om7BleClient` serializes all GATT operations on a single dedicated `HandlerThread("om7-ble")` with an explicit write queue and in-flight timeout watchdog (`250 ms`) so BLE writes never overlap or stall Emergency STOP.
   * **Write queue policy:** Android allows only **one in-flight GATT write at a time** regardless of write type. All DUML frames on `FFF5` (`04/0C` as well as ACK-requested `00/01`, `04/3A`, `04/14`) use **`WRITE_TYPE_NO_RESPONSE`** (matching `om7-tracker` and already verified on OM7, relying on DUML's own `flags 0x40` → `0x80` reply on `FFF4` rather than untested ATT Write Requests that could stall). Every chunk write waits for `onCharacteristicWrite` (delivery callback, `250 ms` watchdog) before the next chunk is dispatched. **Whole-frame coalescing:** Latest-wins coalescing operates strictly at the **unstarted whole-frame** level *before* chunking — if `MTU` falls back to `23` (20-byte chunks, splitting a 21-byte `04/0C` frame into 2 chunks), any remaining chunk(s) of the currently in-flight frame MUST finish atomically before a newer coalesced frame starts (preventing torn DUML frames). The DUML ACK (`flags 0x40` → reply `0x80` with matching `seq`) is awaited **separately** by `GimbalController` with a `1 s` timeout (logged as `no-ACK`, never retried in a loop). Emergency `STOP` clears the pending queue, dispatches its first frame immediately (preempting any stalled write after `200 ms`), and schedules its second frame **`40 ms` later** (both exempt from coalescing).
   * `GimbalController` runs its **25 Hz** (`40 ms`) priority arbiter on a dedicated single-thread executor (`"om7-tick"`) and computes commands without blocking the Main thread.
2. **Speed Source Priority Arbitration:**
   * `EmergencyStop` (clears all) > `ManualButtons` / `VirtualJoystick` (`priority = 100`) > `Recenter` (`priority = 50`).
   * **Per-axis merge & invert isolation:** Arbitration is per axis (`yaw`, `pitch`, `roll`) independently — on each axis the highest-priority non-zero source wins; equal-priority sources on the same axis are summed then clamped (`PRIORITY_MANUAL` to user `maxSpeedDps`, autonomous `PRIORITY_RECENTER` to `HARD_MAX_SPEED_DPS` so Slow mode never breaks Re-center / Go Home / Roll-90). User axis-invert toggles apply ONLY to manual inputs (`applyUserInvert = true`), never to closed-loop `SRC_RECENTER`.
   * **App vs physical stick (with Staleness Timeout):** While the physical stick is deflected (`|joyX| > 30 || |joyY| > 30`), app-driven **Yaw and Pitch** are suppressed to `0` (app Roll remains independent since the handle stick is 2-axis) and the UI shows `"Handle stick active"`. Suppression lifts `300 ms` after the stick centers **OR** after a **`500 ms` staleness timeout** if `04/57` packets stop arriving (preventing permanent lockout on dropped packets). The controller reads the raw, unconflated `04/57` flow.
   * If the user touches a manual button, virtual joystick, OR deflects the OM7's physical joystick (`|joyX| > 30 || |joyY| > 30`), any running `Recenter` / `Go Home` coroutine cancels immediately so software never fights the user.
   * `tickLock` synchronizes `MotionShaper` stepping and `04/0C` enqueue against `emergencyStop()`, `onHostBackground()`, `prepareDisconnect()`, and asleep transitions; `operationLock` + monotonic `operationToken` prevent stale coroutine `finally` blocks from wiping a newer operation's speed.
3. **Pointer Safety:**
   * Hold buttons and virtual joysticks use `DisposableEffect` + `pointerInput` `try/finally` blocks so losing focus, screen rotation (which cancels active touch pointers), or gesture cancellation always zeroes **manual** velocity immediately — never leaving a stuck hold. (Autonomous Re-center / Go Home / Orientation jobs and the BLE link are unaffected by rotation per §6.5.)
4. **No Detached Cleanup Races:**
   * `BleSessionGuard` monotonic connection epochs (`epochCounter: AtomicLong`) ensure a late callback from a closed `BluetoothGatt` instance is ignored and can never corrupt a newer connection's state.
5. **Lifecycle & Configuration-Change Cancellation:**
   * `Om7BleClient` and `GimbalController` are **Application-scoped** (owned by `Om7CtlApp`) so Activity recreation on screen rotation does not drop GATT or kill active jobs.
   * `MainActivity.onStop()`: **check `if (isChangingConfigurations) return` first.** Only on a genuine background transition: zero speed immediately, cancel Re-center / Orientation jobs, then start the `5 s` grace timer after which BLE disconnects cleanly (while keeping the saved MAC for auto-reconnect on resume).
   * **Quit teardown:** root `BackHandler` on `ControlScreen` finishes the Activity immediately (`0 s`) after stopping motion, disconnecting BLE, and clearing the persistent notification. `MainActivity.onDestroy()` runs synchronous `Om7Gimbal.disconnectSync(forget = false)` only when `!isChangingConfigurations && isFinishing`. `Om7TaskRemovalService` (`exported="false"`, `stopWithTask="false"`, no foreground-service permission; `startService` always refreshed on foreground focus/resume so Android clearing `startRequested=false` cannot go stale) handles swipe-away from Recents via `onTaskRemoved`.
   * Bluetooth adapter off, permission revoked, or process death/restore: treat as link loss (stop motion, reset to `Idle`, never assume the old link). The gimbal's `0.2 s` watchdog is the last line of defence if the process dies.

---

## 7. Non-Functional Requirements & Verification Strategy

### 7.1 Permissions & Privacy
* Permissions declared in `om7lib/src/main/AndroidManifest.xml` (merged automatically into `:app`):
  * `BLUETOOTH_SCAN` (`usesPermissionFlags="neverForLocation"`)
  * `BLUETOOTH_CONNECT`
  * `BLUETOOTH`, `BLUETOOTH_ADMIN`, `ACCESS_FINE_LOCATION` (all `maxSdkVersion="30"`)
* Additional `:app`-only manifest declarations (`app/src/main/AndroidManifest.xml`):
  * `POST_NOTIFICATIONS` (Android 13+ / API 33+ runtime permission for persistent BLE status notification, requested once on first cold launch)
  * `<queries>` intent for `ACTION_SENDTO` (`scheme="mailto"`) so Email Share resolves mail clients on API 30–37
* **Zero internet permission** (`INTERNET` is NOT needed and MUST NOT be requested).
* **Zero camera/microphone/foreground-service permissions** (`CAMERA`, `RECORD_AUDIO`, `FOREGROUND_SERVICE*` MUST NOT be requested).
* `android:allowBackup="false"` and `data_extraction_rules.xml` prevent local logs from leaking to cloud backup.

### 7.2 Automated Test Plan (Mandatory Per-Function Coverage)
Every functional requirement and core module MUST have dedicated automated test cases verified before release (`100%` pass rate required):

1. **JVM Unit Tests (`.\gradlew.bat :om7lib:testDebugUnitTest :app:testDebugUnitTest` and `.\gradlew.bat -p buildSrc test`):**
   * **Connect / Disconnect & BLE Lifecycle (`BlePermissionHelperTest`, `Om7BleStateMachineTest`, `ScanRankingTest`):**
     * API 28–30 (`ACCESS_FINE_LOCATION`) vs API 31+ (`BLUETOOTH_SCAN` + `BLUETOOTH_CONNECT`) permission matrix.
     * Scan result filtering/ranking (`FFF0` / `OM7*` priority + RSSI sort), `connectEpoch` stale-callback rejection, single `discoverServices()` guard, `2 s` MTU timeout fallback proceeding to `discoverServices()` once without duplicate discovery.
     * Reconnect scan-throttle guard (short backoffs `< 10 s` use direct `connectGatt`; scan starts enforce `≥ 7 s` cooldown).
     * Config-change rotation (`isChangingConfigurations = true`) zeroes active manual touch holds/joystick via pointer cancel / `DisposableEffect` (no stuck hold) while **not** cancelling Re-center/Orientation or entering BLE quiet-pause; genuine background `onStop` stops all motion, cancels jobs, and enters quiet-pause.
     * One-in-flight `WRITE_TYPE_NO_RESPONSE` serialization (`250 ms` watchdog), whole-frame latest-wins coalescing safe under `MTU = 23` multi-chunk splits (never interleaves chunks of two frames), `CONNECT_TIMEOUT_MS` backoff enforcement, disconnect vs forget state cleanup, Mimo/bonded conflict detection.
   * **DUML Framing & Command Builders (`DumlCodecTest`, `GimbalCommandsTest`):**
     * CRC-8 (`0x77`) and CRC-16 (`0x3692`) against reference vectors (`55 15 04 A9 ...`).
     * `DumlParser` handling split BLE chunks, coalesced multi-frame packets, garbage prefixes, corrupted CRCs, and buffer-overflow protection.
     * Exact byte encoding & clamping for `04/0C` 3-axis speed (`yaw`, `roll`, `pitch`, `±120°/s`, watchdog duration), `04/14` 3-axis angle, `04/3A` portrait/landscape (`900` / `0`), and `00/01` version query *(no `04/4C` builder in v1.0.0)*.
   * **Hardware Safety Gate (`GimbalSafetyGateTest`):**
     * Verifies allowed opcodes pass according to `verified` / `Experimental` state, and every forbidden command (`04/08`, `04/11`, `04/13`, `04/0D`, `04/39`, **`04/4C` for ALL modes including 0, 1, 2, ≥3**, unknown command sets, non-empty `00/01`, `04/0C` duration `0` or `> 3`, any axis `|v| > 1200`) is unconditionally rejected.
     * Non-zero roll rejected unless `verified` or Experimental; `04/14` / `04/3A` rejected unless `verified` or Experimental; STOP zero-speed frame passes as an ordinary frame (and no gate-bypass API exists).
   * **3-Axis Telemetry & Physical Joystick Decoding (`TelemetryDecoderTest`, `TelemetryReplayTest`):**
     * Unit quaternion → ZYX Euler `(yaw, pitch, roll)` accuracy (level, portrait `PORTRAIT_ROLL_DEG`, yaw `±180°` wrap-around), quaternion `NaN`/infinite/near-zero norm (`< 1e-4`) drop tests, non-unit quaternion normalization, shortest-arc `±180°` angle-unwrapping for HUD animation, legacy `bytes 0..5` fallback, `b8` pan joint angle, `limitFlags` `0x80` sleep detection.
     * `04/27` portrait/landscape mount state & standby detection (`00 00 11 00 01` decodes as Standby, not Portrait), `04/57` physical stick normalization (`±660`), `05/06` battery % / mV / charging, and `04/1C` model ID (`0x6A`).
     * Replays captured `FFF4` byte streams (including split/coalesced frames) through `DumlParser` + `TelemetryDecoder`.
   * **Motion Shaping & 3-Axis Control Arbitration (`MotionShaperTest`, `GimbalControllerTest`, `FakeGimbal`):**
     * `MotionShaper` acceleration/jerk ceilings, deadband suppression, non-overshooting ramp-to-zero.
     * **3-axis buttons:** hold continuous 25 Hz streaming + tap step nudge monotonicity (presses of 100 / 190 / 260 / 400 ms give non-decreasing travel); `< 250 ms` nudge cancels immediately on opposite-direction press, joystick input, physical stick deflection, tab switch, disconnect, pointer cancel, and STOP; axis inversion.
     * **3-axis joystick:** normalized `(x, y, roll)` response curve, deadzone, multi-axis simultaneous command, release-to-zero; roll zeroed before build when unverified & Experimental OFF (yaw/pitch still sent).
     * **Per-axis Re-center & small-error triangular profile:** multi-axis Recenter stops each axis at its independent `t_cmd` without overshooting smaller-error axes, converges on small errors (`2.5°`..`5°` where `|e| < d_tri`) without zero-duration stall, converges from `180°` pan error within 6 passes / 20 s against `FakeGimbal`, ignores mid-motion `04/05` frames, and aborts immediately on Emergency STOP, manual input, or physical joystick deflection.
     * **Portrait / Landscape:** `04/3A` ACK handling, DUML no-ACK after 1 s logged without retry loop, `04/27`/roll confirmation, and `±90°` roll fallback when `04/3A` is ignored.
     * **Emergency STOP:** cancels all active sources/jobs, clears pending BLE queue, preempts stalled write after `200 ms`, writes first STOP frame immediately and schedules the second STOP frame `40 ms` later (neither coalesced); Volume-Down STOP only fires when toggle is ON.
     * **Physical joystick live tracking & staleness timeout:** incoming `04/57` + `04/05` updates propagate to controller/HUD state flows cleanly; suppression lifts after `500 ms` with no `04/57` packets, and Yaw/Pitch suppression leaves Roll independent.
   * **ViewModel & UI Logic (`ControlViewModelTest`):**
     * End-to-end state transitions with fake `BleTransport`: connect/disconnect/forget, segmented `Buttons`/`Joystick` toggle, speed preset changes, HUD updates from simulated `04/05` & `04/57`, disconnected/asleep disabled control states, Experimental-gated controls disabled in UI state, and all 6 subsystem log filter chips (`APP`, `BLE`, `DUML`, `CONTROL`, `HANDLE`, `TELEMETRY`).
   * **Logging, Diagnostics & Email Export (`AppLoggerTest`, `DeviceInfoCollectorTest`, `LogExportTest`):**
     * Structured log line formatting, `DEBUG`/`INFO` verbosity threshold, mandatory session start/end markers, file rotation boundaries, lock-free `crash.log` capture + `256 KB` cap included in ZIP + viewer preload.
     * `device_info.txt` completeness, ZIP archive contents, 20 MB cap, `mailto:` selector + chooser fallback, ClipData grant present, email subject/body formatting (with blank `To:`).
     * Stale ZIPs are deleted on startup and *before* creating a new ZIP, while the newly created ZIP remains intact after the share intent is built.
     * MAC masking (`AA:BB:CC:**:**:**`) applies to **both** `device_info.txt` and log files inside the ZIP when `Include full MAC` is OFF, and preserves full MACs when ON.
   * **Preferences (`AppPreferencesTest`):**
     * Defaults, DataStore persistence, invert flags, keep-screen-on default ON, Experimental mode reset on launch, and Verbose logging reset both after 30 min and on launch.
   * **Persistent Notification (`Om7BleNotificationTest`):**
     * Notification hidden for `IDLE`/`SCANNING`/`DISCONNECTED`/`ERROR`; Disconnect-only action shown for `CONNECTING`/`SETTING_UP`/`CONNECTED`; blank/null name fallback chain (`name -> address -> "OM7"`); `NotificationSpec` equality ignores `BatteryState.timestampMs` (preventing ~2 Hz notify spam).
   * **Versioning (`VersionCodeTest`):**
     * Validates `0.0.1 → 199`, `0.1.0-beta02 → 100_002`, `1.0.0 → 100_000_099`, and malformed/overflow version rejections (`-beta00`, `-beta99`, `-beta2`, `-rc01`, `v0.0.1`, major 21, minor/patch > 999). Lives in `buildSrc/src/test/kotlin/`; run via `.\gradlew.bat -p buildSrc test`.
2. **Hardware Smoke Verification (Pixel 6 + OM7):**
   * Connect/disconnect/reconnect cycle, `00/01` version ping (`"GB98W"`).
   * Button hold & tap tests on **Yaw, Pitch, and Roll** (specifically verifying Roll `04/0C` response on OM7).
   * Virtual 3-axis joystick test (Yaw + Pitch + Roll).
   * Physical OM7 joystick movement → verify live 3-axis HUD update + handle indicator.
   * Re-center accuracy test and Portrait/Landscape (`04/3A`) hardware behavior check — verifying that Portrait/Landscape rotation while clamped in the OM7 does **not** trigger `onStop` cancellation or drop BLE.
   * Log Viewer filter/verbosity + Email Share ZIP inspection (confirming attachment opens cleanly in email client and MAC masking works).
   * **Bring-up screen (debug builds only, `BringUpScreen`):** probes `04/0C` roll, `04/14`, `04/3A` one at a time at `≤ 10°/s` for `≤ 600 ms` with a confirm dialog per probe, and logs ACK / `04/05` delta results so verification is repeatable. Passing results are copied into §8 and flip the opcode's `verified` flag.
   * Capture raw `FFF4` streams (debug export) to feed `TelemetryReplayTest`.

---

## 8. Known Hardware Unknowns to Validate During Implementation (Pre-v0.0.1 Gate)

Complete all rows on **Pixel 6 + OM7** via `BringUpScreen` before tagging v0.0.1.

| Item | Current Evidence | Live Verification Result (Pixel 6 Pro + OM7 `0x6A` `GB98W`, 2026-12-29) |
|---|---|---|
| **Coordinate & Portrait/Landscape Roll signs (§3.5)** | Canonical camera-view signs: `SIGN_YAW = -1f`, `SIGN_PITCH = -1f`, `SIGN_ROLL = -1f`, `SIGN_PAN_MOTOR = +1f` | **VERIFIED.** Verified by user in rear-camera view on OM7 `0x6A`: wire `-yaw` pans Right (`panMotor` increases, so `SIGN_PAN_MOTOR = +1f`), wire `-pitch` tilts Up (`SIGN_PITCH = -1f`), wire `-roll` rolls CW (`SIGN_ROLL = -1f`). Settled resting roll: **Portrait `-90.2°`** (`PORTRAIT_ROLL_DEG = -90.0f`), **Landscape `+179.8° / -180.0°`** (`LANDSCAPE_ROLL_DEG = -180.0f`). Standby `04/27` signature on OM7 `0x6A`: `[00 84 00 00 21]` (flashing mode icon / motors cut) alongside legacy `[00 00 11 00 01]`. |
| **Roll axis via `04/0C` (bytes 2–3)** | Wire format `yaw, roll, pitch` | **VERIFIED (`rollVerified = true`).** `+10°/s (500 ms)`: `roll 179.87° → -174.93° (delta +5.20°)`; `-10°/s (500 ms)`: `roll -174.93° → +179.83° (delta -5.24°)`. |
| **Portrait/Landscape via `04/3A`** | `900` = Portrait, `0` = Landscape | **VERIFIED (`orientationVerified = true`).** Both directions ACKed (`fl=80 [00]`), `04/27` toggled `[28 00 00 00 00] ↔ [28 00 10 00 00]`, and `MainActivity.onStop` ignored `isChangingConfigurations=true` with zero BLE drop. |
| **Absolute/Relative Angle Move via `04/14`** | Documented on OM2–OM4 | **NOT SUPPORTED / IGNORED (`angleMoveVerified = false`).** Live probe returned `No ACK after 1000ms` and zero movement (`yaw -47.90° → -47.89°`). Closed-loop `04/0C` Re-center is the verified path (converged live in 2 passes / 2.74 s: `panMotor -14.4° → -3.6°`, `errY=0.9°`, `errP=-0.5°`). |
| **High-rate Attitude (>1 Hz)** | `04/05` & `04/71` at `1.0 Hz`; `04/66` (`19 B`) at `5.0 Hz` | **OBSERVED (unverified).** `04/66` bytes `3..4` fluctuate even when idle/rolling (`9E 84`..`03 B3`); keep `04/05` (`1.0 Hz`) as authoritative source. |
| **`04/57` flag bits** | Expected OM7 (`0x6A`) layout from `om7-tracker` (`Om7Handle`) | **PENDING** physical handle button press test (trigger/switch/zoom/record/stick). Idle verified as `[00 00 00 00 01 00 00 00]`. |
| **Lifecycle & Auto-Reconnect** | `5 s` background grace → clean disconnect + saved-MAC auto-reconnect | **VERIFIED.** Swipe-up/Home waits `5 s`, cleanly closes GATT (`GATT_CH_CLOSE`), and clears notification; quick `< 5 s` returns keep the link live; reopen auto-reconnects cleanly in `~180 ms` (6/6 clean closes with zero refusal cooldown on `GB98W`). `00/01` ping: `GB98W · 40 ms`. Zero `[ERROR]`, zero CRC/write errors. |

---

## 9. Legal Notices & Disclaimers

### 9.1 Trademark Disclaimer
**DJI**, **OSMO**, and **OSMO Mobile** are trademarks or registered trademarks of SZ DJI Technology Co., Ltd. and its affiliates. **Om7Ctl** and **om7lib** are independent projects and are not affiliated with, endorsed by, sponsored by, or officially connected with DJI or any of its subsidiaries.

### 9.2 Disclaimer of Liability
This software and library are provided **"AS IS"**, without warranty of any kind, express or implied. Users assume full responsibility for safe mounting, clearance, operation, any damage to hardware or mounted devices, and any voiding of the manufacturer's warranty resulting from use or misuse of this application or library. The authors and contributors accept no liability for any direct, indirect, incidental, or consequential damages arising from its use.