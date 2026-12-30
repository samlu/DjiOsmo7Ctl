# Om7Ctl

Lightweight Android controller for the **DJI Osmo Mobile 7 (OM7)** gimbal over BLE (DUML v1) — no DJI Mimo app, no camera preview, no AI tracking, no `INTERNET` permission.

## Screenshots & Demo

| Portrait | Landscape |
| :---: | :---: |
| <img src="docs/media/Screenshot_port.png" alt="Om7Ctl Portrait" width="260" /> | <img src="docs/media/Screenshot_land.png" alt="Om7Ctl Landscape" width="520" /> |

### Live Demo Video

<p align="center">
  <video src="https://github.com/user-attachments/assets/b18b5d93-e2d8-45ca-82b6-3a5203377c47" width="360" controls></video>
</p>

## Highlights
- **Standalone Library Module (`:om7lib`)**: All UI-independent BLE, DUML protocol, safety-gate, telemetry, and 3-axis control APIs live in the `:om7lib` Gradle library module (`io.github.samlu:om7lib:1.0.0`) behind the single public facade class `Om7Gimbal`, ready for direct AAR/Maven reuse (including `testFixtures` with `FakeGimbal`).
- **3-Axis Controls**: Compact single-screen layout with press-and-hold + tap-nudge buttons, multi-touch 2D Pan/Tilt thumbstick (hold center `600 ms` to Re-center) + spring-return Roll rocker (selected Buttons/Joystick tab persisted), **Re-center**, **Portrait/Landscape**, and persistent **Set Home / Go Home** (handle-relative pose saved in DataStore).
- **Live Telemetry HUD**: Compact icon + text 3-axis readout (**Pan / Tilt / Roll**) from `04/05` (`1 Hz`), **Handle Pan (`b8`)**, mount/standby state (`04/27`), battery (`05/06`), and real-time physical handle joystick indicator (`04/57`).
- **Persistent BLE Status Notification**: Ongoing notification while connecting/connected with a quick **Disconnect** action button.
- **Quit & Rotation Lifecycle**: Quitting (Back on the main screen or swiping away from Recents) disconnects BLE immediately and clears the notification; swipe-up/Home/app-switch stops motion immediately and cleanly disconnects BLE after a `5 s` grace delay (so quick switches stay connected); device rotation keeps BLE alive. Reopening auto-reconnects to your saved OM7.
- **Safety First**: Every outgoing frame passes `GimbalSafetyGate` (no bypass path). Dangerous opcodes (`04/08`, `04/11`, `04/13`, `04/0D`, `04/39`, `04/4C`) are unconditionally blocked. Emergency STOP clears the queue and dispatches two zero-speed watchdog frames `40 ms` apart.
- **Diagnostics**: Rolling file logger (`filesDir/logs/om7ctl.log`), lock-free `crash.log`, in-app Log Viewer with severity/subsystem filters and Verbose toggle, and Email Share ZIP bundle with `device_info.txt` and optional MAC masking.

## Reusing `Om7Gimbal` (`:om7lib` from Maven Central)
Add the dependency from Maven Central (`mavenCentral()` is enabled by default in Android Studio projects):

```kotlin
// In your consumer app's build.gradle.kts:
dependencies {
    implementation("io.github.samlu:om7lib:1.0.0")
    // Optional deterministic JVM test fake:
    testImplementation(testFixtures("io.github.samlu:om7lib:1.0.0"))
}
```

`:om7lib` depends only on Android SDK + `androidx.core:core-ktx` + `kotlinx-coroutines-core`, ships consumer ProGuard/R8 rules (`om7lib/consumer-rules.pro`), and automatically merges the required BLE permissions from `om7lib/src/main/AndroidManifest.xml` (zero `INTERNET`, `CAMERA`, or `RECORD_AUDIO`).

```kotlin
// 1. Create once in Application.onCreate() so screen rotation never drops BLE
val om7 = Om7Gimbal.create(applicationContext, logger = myOm7Logger)

// 2. Scan & connect (after runtime BLE permissions are granted)
if (Om7Gimbal.hasRequiredPermissions(context)) {
    om7.startScan() // auto-stops after 12 s
}
// Pick an OM7 from om7.scannedDevices, then connect:
om7.stopScan()
om7.connect("AA:BB:CC:11:22:33", name = "OM7")

// 3. Observe connection & live 3-axis position (04/05 @ 1 Hz)
lifecycleScope.launch {
    om7.attitude.collect { att ->
        att?.let {
            // it.panMotorDeg: handle-relative pan (0° = straight ahead)
            // it.yawDeg:      power-on heading reference (may drift)
            // it.pitchDeg:    tilt angle (0° = level)
            // it.rollDeg:     roll angle (Landscape ≈ -180°, Portrait ≈ -90°)
        }
    }
}

// 4. Pan +10° relative (closed-loop via 04/0C; OM7 ignores 04/14 angle move)
val currentPose = om7.capturePose()
if (currentPose != null) {
    om7.moveToPose(currentPose.copy(panMotorDeg = currentPose.panMotorDeg + 10f))
}

// 5. Continuous manual control (button hold or virtual joystick)
om7.pressAxisButton(GimbalAxis.YAW, +1)   // Pan right on DOWN (PITCH +1 = up, ROLL +1 = CW)
om7.releaseAxisButton(GimbalAxis.YAW, +1) // Stop on UP (250 ms minimum nudge on short tap)
om7.cancelAxisButton(GimbalAxis.YAW)      // Stop immediately on CANCEL / view dispose

om7.setJoystickYawPitch(yawNorm = 0.5f, pitchNorm = -0.2f)
om7.releaseJoystickYawPitch()             // Always release on UP / CANCEL / dispose

// 6. One-shot moves, orientation & Emergency STOP
om7.recenter()          // Closed-loop to Handle Pan 0°, Tilt 0°, Roll level
om7.toggleOrientation() // Switch Portrait <-> Landscape via 04/3A
om7.emergencyStop()     // Clears queue + sends 2x zero-speed watchdog frames 40 ms apart

// 7. Save & recall a custom Home pose
val savedHome = om7.capturePose()   // Save to DataStore / SharedPreferences
savedHome?.let { om7.moveToPose(it) } // Auto-switches orientation via 04/3A if needed

// 8. Forward Activity lifecycle (NEVER call onHostBackground on screen rotation)
// override fun onStart() { super.onStart(); om7.onHostForeground() }
// override fun onStop() {
//     if (!isChangingConfigurations) om7.onHostBackground() // stops & disconnects after 5 s
//     super.onStop()
// }

// 9. Disconnect cleanly
om7.disconnect(forget = false)      // User Disconnect button (async; keeps saved MAC)
om7.disconnectSync(forget = false)  // Finishing onDestroy() / onTaskRemoved() (blocks until closed)
```

## Build & Test
### Linux / macOS
```bash
./gradlew -p buildSrc test
./gradlew :om7lib:testDebugUnitTest :app:testDebugUnitTest
./gradlew :app:assembleDebug :app:assembleRelease
```

### Windows (PowerShell 5.1)
```powershell
$env:ANDROID_HOME = "<PATH_TO_ANDROID_SDK>"
$env:JAVA_HOME = "<PATH_TO_JDK_17>"

# Unit tests (:buildSrc, :om7lib, :app)
.\gradlew.bat -p buildSrc test
.\gradlew.bat :om7lib:testDebugUnitTest :app:testDebugUnitTest

# Build :om7lib AAR & upload to Maven Central
.\gradlew.bat :om7lib:assembleRelease :om7lib:publishToMavenCentral

# Build APKs
.\gradlew.bat :app:assembleDebug :app:assembleRelease
```

## Known Bluetooth (BLE / DUML) Commands

> **Maintenance rule:** Whenever any BLE/DUML command is added, changed, verified/re-classified, or removed in code (`GimbalCommands.kt`, `GimbalSafetyGate.kt`, `TelemetryDecoder.kt`, `DumlCodec.kt`), **this section and [`Specification.md`](Specification.md) (§3.3, §3.4, §8) MUST be updated in the same change.**

### BLE GATT Profile
| Attribute | UUID | Properties / Direction | Purpose |
|---|---|---|---|
| Vendor Service | `0000FFF0-0000-1000-8000-00805F9B34FB` | Primary Service | DJI DUML transport |
| Notify Char | `0000FFF4-0000-1000-8000-00805F9B34FB` | `NOTIFY` (CCCD `0x2902`) | Gimbal / Handle → App DUML stream |
| Write Char | `0000FFF5-0000-1000-8000-00805F9B34FB` | `WRITE`, `WRITE_NO_RESPONSE` | App → Gimbal DUML commands (sent as `WRITE_TYPE_NO_RESPONSE`) |
| Auxiliary Char | `0000FFF3-0000-1000-8000-00805F9B34FB` | `WRITE`, `NOTIFY` | Unused (silent on OM6/OM7) |

### DUML v1 Framing
`SOF(0x55)` · `Len+Ver(LE16, ver=1)` · `CRC8(init=0x77, poly=0x8C)` · `Sender` · `Receiver` · `Seq(LE16)` · `Flags` · `cmdSet` · `cmdId` · `Payload` · `CRC16(LE16, init=0x3692, poly=0x8408)`
- **Addresses:** App = `0x02`, Gimbal = `0x04`, Handle = `0x27`
- **Flags:** `0x00` = no ACK, `0x40` = ACK requested, `0x80` = reply

### Outgoing Commands (App → Gimbal on `FFF5`)
Every outgoing frame passes `GimbalSafetyGate.check(cmdSet, cmdId, payload)` (no bypass path).

| `cmdSet/cmdId` | Name | Payload Format | Status (OM7 `0x6A`, `GB98W`) |
|---|---|---|---|
| `00/01` | Version Query | Empty (`0 B`) | **Allowed (`verified`)** — read-only ping with ACK (`0x40`); returns HW ID (e.g., `"GB98W"`) |
| `04/0C` | 3-Axis Speed Control / STOP | `8 B`: `int16 yaw, int16 roll, int16 pitch` (`0.1 °/s` LE, hard limit `±1200` = `±120°/s`) + `0x80` + `uint8 duration` (`0.1 s`; gate accepts `1..3`, app sends `2` = `0.2 s` watchdog) | **Allowed (`verified`, all 3 axes)** — primary motion command. Canonical camera-view signs: `SIGN_YAW = -1`, `SIGN_PITCH = -1`, `SIGN_ROLL = -1`. Emergency STOP is two ordinary zero-speed `04/0C` frames `40 ms` apart. |
| `04/3A` | Orientation | `2 B`: `int16 angle` LE (`900` = Portrait, `0` = Landscape) | **Allowed (`verified`)** — ACKed `[00]` both directions; flips `04/27` mount bit (`0x10`). |
| `04/14` | 3-Axis Angle Move | `8 B`: `int16 yaw, int16 roll, int16 pitch` (`0.1°` LE, `±1800`) + `mode` (`0x04` relative / `0x05` absolute) + `uint8 duration` (`0.1 s`, `1..255`) | **Experimental (`unverified`)** — gated behind **Experimental commands** toggle (default OFF). Live OM7 probe returned no ACK and zero movement; closed-loop `04/0C` is used for Re-center and Go Home. |

### Explicitly Blocked Commands (Unconditionally Rejected)
`GimbalSafetyGate` always rejects these regardless of Experimental mode (no builders shipped):

| `cmdSet/cmdId` | Name | Policy |
|---|---|---|
| `04/08` | Auto-calibration | **Blocked** |
| `04/0D` | Suspend | **Blocked** |
| `04/11` | Save parameters | **Blocked** |
| `04/13` | Reset parameters | **Blocked** |
| `04/39` | Lock | **Blocked** |
| `04/4C` | Follow mode (all modes) | **Blocked** |
| `00/*` (except empty `00/01`) | Other general / firmware commands | **Blocked** |
| Any other `cmdSet` / `cmdId` | Unknown / unallow-listed opcodes | **Blocked** |

### Incoming Telemetry (Gimbal / Handle → App on `FFF4`)

| Route & `cmdSet/cmdId` | Name | Rate | Payload Summary | Status |
|---|---|---|---|---|
| `04→02 04/05` | Attitude | ~1.0 Hz (`49 B`) | Bytes `24..39`: float32 LE quaternion `(w,x,y,z)` → ZYX Euler `(yaw, pitch, roll)` (legacy fallback `0..5`: `pitch, roll, yaw` int16 `0.1°`). Byte `6`: mode (`0x86`). Bytes `8..9`: `panMotor` int16 `0.1°` (`SIGN_PAN_MOTOR = +1`). Byte `10`: `limitFlags` (`0x80` = asleep/folded). Bytes `20..21`: `tiltMotor` int16 `0.1°`. Resting roll: Portrait `-90°`, Landscape `-180°`. | **Verified** |
| `04→02 04/27` | Mount State | ~10.0 Hz (`5 B`) | Check exact standby signatures `00 00 11 00 01` (legacy) and `00 84 00 00 21` (OM7 `0x6A` standby/flashing mode icon) **first**; otherwise byte `2` bit `0x10` (`1` = Portrait, `0` = Landscape). Byte `3 = 0x02` toggles during normal motion. | **Verified** |
| `27→02 04/57` | Physical Handle State | ~18.4 Hz (`8 B`) | Bytes `0..1`: `joyX` int16 LE (`±660`), bytes `2..3`: `joyY` int16 LE (`±660`). Expected OM7 flags: byte `4` (`0x01` idle, `0x10` trigger 1×, `0x20`/`0x40` trigger 2×/hold, `0x80` zoom-up click); byte `5` (`0x20` switch, `0x03` zoom-up hold, `0x18` zoom-down hold, `0x04` zoom-down click); byte `6` (`0x08` record). | **X/Y Verified** (flags pending manual check) |
| `27→02 05/06` | Battery | ~1.8 Hz (`40 B`) | Byte `0`: percent (`0..100`), bytes `16..17`: cell mV (uint16 LE), byte `39`: charging (`1` = charging). | **Verified** |
| `04→02 04/1C` | Model ID | ~2.0 Hz (`1 B`) | Byte `0`: hardware model ID (`0x6A` = OM7, `0x47` = OM6). | **Verified** |
| `04→02 04/71` | Secondary Attitude | ~1.0 Hz (`35 B`) | Bytes `0..15`: float32 LE quaternion `(w,x,y,z)` cross-check + 3 floats. | **Unverified** (diagnostic) |
| `04→02 04/66` | High-Rate Candidate | ~5.0 Hz (`19 B`) | Undecoded; bytes `3..4` fluctuate even when idle/rolling. | **Unverified** (logged on change) |

#### Observed Undecoded Streams (OM7 `GB98W`, logged on first sighting only)
`04→02 04/6F` (`21 B`, `fl=00`), `04→02 04/38` (`5 B`, `fl=00`, `[00 00 64 64 00]`), `04→02 04/77` (`11 B`, `fl=40`), `04→02 00/00` (`1 B`, `fl=20`, `[11]`), `04→02 00/F1` (`8 B`, `fl=00`).

## Permissions
- Android 12+ (API 31+): `BLUETOOTH_SCAN` (`neverForLocation`), `BLUETOOTH_CONNECT` (merged from `:om7lib`)
- Android 9–11 (API 28–30): `BLUETOOTH`, `BLUETOOTH_ADMIN`, `ACCESS_FINE_LOCATION` (`maxSdkVersion="30"`, merged from `:om7lib`)
- Android 13+ (API 33+, `:app` only): `POST_NOTIFICATIONS` (requested once on first cold launch for the persistent BLE status notification)
- Strictly **no** `INTERNET`, `CAMERA`, `RECORD_AUDIO`, or `FOREGROUND_SERVICE*`.

See [`Specification.md`](Specification.md) for full protocol and safety details.

## Legal Notices & Disclaimers

### Trademark Disclaimer
**DJI**, **OSMO**, and **OSMO Mobile** are trademarks or registered trademarks of SZ DJI Technology Co., Ltd. and its affiliates. **Om7Ctl** and **om7lib** are independent, community-developed projects and are **not affiliated with, endorsed by, sponsored by, or officially connected with DJI** or any of its subsidiaries.

### Disclaimer of Liability
This software and library are provided **"AS IS"**, without warranty of any kind, express or implied, including but not limited to the warranties of merchantability, fitness for a particular purpose, and non-infringement.

**By using this software or library, you acknowledge and agree that:**
- You assume full responsibility for verifying that your device is securely mounted, balanced, and unobstructed prior to issuing any motor commands.
- You use this software entirely at your own risk, and the authors and contributors accept **no liability** for any hardware damage, physical injury, data loss, gimbal malfunction, or voiding of the manufacturer's warranty resulting from the use or misuse of this application or library.
- Unofficial Bluetooth LE / DUML protocol interoperability may change or break without notice following DJI firmware updates.

## License
Licensed under the [Apache License, Version 2.0](LICENSE).
