# DriveTracker

> A real-time vehicle telemetry and trip tracking app for Android, with Android Auto support.

[![Android CI](https://github.com/ankitsny/DriveTracker/actions/workflows/android.yml/badge.svg)](https://github.com/ankitsny/DriveTracker/actions/workflows/android.yml)
[![Release](https://img.shields.io/github/v/release/ankitsny/DriveTracker)](https://github.com/ankitsny/DriveTracker/releases)
[![Downloads](https://img.shields.io/github/downloads/ankitsny/DriveTracker/total?style=flat&color=brightgreen)](https://github.com/ankitsny/DriveTracker/releases)
[![Last Commit](https://img.shields.io/github/last-commit/ankitsny/DriveTracker?style=flat)](https://github.com/ankitsny/DriveTracker/commits/main/README.md)
[![Issues](https://img.shields.io/github/issues/ankitsny/DriveTracker?style=flat)](https://github.com/ankitsny/DriveTracker/issues)

[![License](https://img.shields.io/github/license/ankitsny/DriveTracker?style=flat&v=3)](https://github.com/ankitsny/DriveTracker/blob/main/LICENSE)
[![Android Auto](https://img.shields.io/badge/Android%20Auto-Supported-3DDC84?style=flat&logo=androidauto&logoColor=white)](#android-auto)
[![Target SDK](https://img.shields.io/badge/Target%20SDK-35-blue?style=flat)](https://developer.android.com/tools/releases/platforms)
[![Min SDK](https://img.shields.io/badge/Min%20SDK-26-brightgreen)](https://developer.android.com/about/versions/oreo)
[![Kotlin](https://img.shields.io/badge/Kotlin-100%25-7F52FF)](https://kotlinlang.org)
---

## Features

### Live Drive Tracking
- **Real-time speed** displayed large and clearly during an active trip
- **Foreground service** keeps tracking running reliably with the screen off
- **Pause / Resume** support — paused time is excluded from duration and stats
- **Stop detection** — automatically counts stops and measures idle time

### Telemetry & Maneuver Detection
Detection lives in `sensors/DrivingEventDetector.kt` (pure Kotlin, unit-tested). It works in any phone
orientation: gravity is tracked and removed, and turn rate is measured about the gravity axis.

- **Hard brakes** — GPS speed falling ≥ 2.7 m/s² **and** the accelerometer seeing ≥ 0.35 g held for ≥ 400 ms, above 15 km/h. One event per stop.
- **Hard accelerations** — GPS speed rising ≥ 2.5 m/s² with ≥ 0.3 g sustained.
- **Turns** — a heading change of ≥ 50° counts as a left/right turn (lane changes and road curves are ignored).
- **Sharp turns** — lateral force ≥ 0.4 g held for ≥ 600 ms at ≥ 20 km/h. Each corner counts once.
- **Ignored**: potholes and bumps (too short), handling the phone (detected from off-axis rotation), stationary jolts.
- **Peak G-force** — highest *horizontal* (gravity-removed) force across the trip
- **0–100 km/h sprint timer** — best time from standstill to 100 km/h
- **Top speed & top corner speed** — highest speed and highest speed recorded mid-corner

### Safety Score
Each trip is graded **A–F** based on driving behaviour:

| Factor | Penalty |
|--------|---------|
| Each hard brake | −5 pts (max −25) |
| Each sharp turn | −4 pts (max −20) |
| Each hard acceleration | −3 pts (max −15) |
| Peak horizontal G > 0.45g | −3 pts |
| Peak horizontal G > 0.6g | −8 pts |
| Peak horizontal G > 0.8g | −15 pts |

A smooth, everyday drive comfortably scores an **A (90+)**.

### Trip History & Maps
- Full trip list sorted by date with grade badge, distance, duration and top speed
- Interactive **OSMDroid (OpenStreetMap)** route map with start/end markers and pins for every hard-brake and sharp-turn event
- Three **time-series charts** (Speed, G-Force, Elevation) with actual clock time on the X-axis

### Tyre Pressure (TPMS)
- Reads your own Treel / Smart Tyre sensors over Bluetooth — live pressure, temperature, battery — with **no login or cloud**

### Android Auto
On the car screen DriveTracker shows a live **speed gauge**, the trip (distance, duration, average
speed, stops), harsh events and the safety score. **Pause / Resume** and **Stop** are compact buttons
in the top-right corner. Trips start, resume and stop by themselves (below), so you rarely need them.

#### Enable DriveTracker in Android Auto (one-time)
Android Auto hides apps that weren't installed from the Play Store. DriveTracker is installed from
GitHub, so turn on *Unknown sources* once:

1. Open the **Android Auto** settings on your phone
   (Settings → Connected devices → Connection preferences → Android Auto, or the Android Auto app).
2. Scroll to the bottom and tap **Version** about 10 times until *"Developer settings enabled"* appears. Confirm with OK.
3. Tap **⋮** (top right) → **Developer settings** → turn on **Unknown sources**.
4. Connect to the car (or unplug and reconnect). DriveTracker shows up in the Android Auto
   app grid (⠿ icon). To pin it to the dock: phone → Android Auto settings → **Customise launcher**.

> Didn't appear? Force-stop Android Auto (phone Settings → Apps → Android Auto → Force stop) and reconnect.

#### Use it
1. **Once, on the phone:** open DriveTracker and allow location and notifications.
2. **Hands-free start (recommended):** on the home screen, turn on **Auto-start with Android Auto**, then tap
   the two buttons it shows:
   - **Location → "Allow all the time"**
   - **Battery → "Unrestricted"**

   Android 14 only lets an app start GPS tracking with nothing on screen when both are set.
   Without them, a one-tap **Start trip** prompt appears on the car screen and the phone instead.
3. **Drive.** What happens automatically:

   | Event | No trip | Trip paused | Trip running |
   |---|---|---|---|
   | Android Auto **connects** | **start** a trip | **resume** it | nothing |
   | Android Auto **disconnects** | — | ask | ask *"Stop & save / Keep tracking"* |

   Trips are never stopped silently. The stop question appears as a notification and, if the app is open, as a dialog.
4. **After the drive:** History → tap a trip for the route map, the speed, G-force and elevation charts, and the events.
   On the map, **Show markers** hides all pins, and the checkboxes hide pin types one by one
   (start/end, hard brakes, sharp turns, hard accelerations).

Opening DriveTracker on the car screen always starts or resumes tracking, even without the hands-free permissions.

#### Testing Android Auto without a car

**1. Logic only (any phone or emulator, debug build):** simulate connect and disconnect:
```bash
adb shell am broadcast -p com.drivetracker -a com.drivetracker.debug.CAR --ez connected true   # plug in
adb shell am broadcast -p com.drivetracker -a com.drivetracker.debug.CAR --ez connected false  # unplug
```

**2. Real Android Auto on your desk (Desktop Head Unit):**
1. `sdkmanager "extras;google;auto"` installs the DHU into `$ANDROID_HOME/extras/google/auto/`.
2. On the phone, open **Android Auto settings** and tap **Version** 10× to enable developer mode. Then use ⋮ → **Developer settings**:
   - enable **Unknown sources**. *Sideloaded apps (GitHub APKs) are hidden from Android Auto without this.*
   - ⋮ → **Start head unit server**
3. `adb forward tcp:5277 tcp:5277 && $ANDROID_HOME/extras/google/auto/desktop-head-unit`
4. A car screen opens on your Mac. DriveTracker appears in the launcher, and connecting fires the auto-start exactly as in a car.

**Test without touching your real trips:** `./gradlew assembleDebug -PsideBySide` builds `com.drivetracker.dev`,
which installs next to the real app with its own data.

The DHU takes commands on stdin, which is handy for scripting: `tap x y`, `dpad down`, `keycode home`, `screenshot file.png`.

### Tyre Pressure (TPMS)
DriveTracker reads **Treel / Smart Tyre** TPMS sensors straight off the air — no account, no server.

- **How a sensor is recognised:** by its own BLE advertisement, not any server list. A Treel advert
  carries the 16-bit service UUID `0xFFE0` plus a 16-byte block that decrypts with the sensor's fixed
  key (legacy units advertise a fixed Treel iBeacon UUID instead). The **sensor's Bluetooth MAC is its
  ID**. Pressure (PSI), surface temperature (°C) and battery are decoded on-device.
- **Assign wheels once:** each detected MAC is tapped and mapped to a wheel (front-left, …). The app
  remembers the mapping locally. Server login in the vendor app only stored this same mapping plus
  alert thresholds — none of it is needed to read pressure.
- **Waking sensors:** TPMS sensors sleep when parked and broadcast once the wheel turns or the valve is
  pressed. Open the screen while driving (or press a tyre) to see live values.

Decoding is reverse-engineered for **interoperability with hardware you own**; see
`tpms/TpmsParser.kt` (unit-tested in `TpmsParserTest.kt`).

### Privacy First
All data is stored locally in a **Room database** on the device. No cloud accounts, no API keys, no analytics.

The **TPMS** feature reads your own Treel / *Smart Tyre Car & Bike* sensors directly over Bluetooth, with
no login and no server call — unlike the vendor app, which demands an account and broad permissions.

---

## Screenshots

| Ongoing Trip | Trip Detail | History | Profile |
|---|---|---|---|
| *(speed, stats, safety grade)* | *(map + charts)* | *(trip list)* | *(lifetime stats)* |

---

## Tech Stack

| Layer | Technology |
|-------|-----------|
| Language | Kotlin |
| UI | Jetpack Compose + Material 3 |
| DI | Hilt |
| Persistence | Room + Flow |
| Location | Google Play Services — FusedLocationProvider |
| Sensors | Android `SensorManager` (accelerometer, gyroscope) |
| Maps | OSMDroid (OpenStreetMap, no API key) |
| Android Auto | AndroidX Car App Library |
| Async | Kotlin Coroutines + StateFlow |

---

## Architecture

```
DriveTrackingService (Foreground Service)
  ├── FusedLocationProviderClient  → speed, distance, GPS points
  ├── SensorManager (Accelerometer) → G-force, hard brakes
  └── SensorManager (Gyroscope)    → turn detection

DriveRepository
  └── Room DAO → DriveSession + DriveDataPoint

UI (Jetpack Compose)
  ├── OngoingTripScreen  ← LiveDriveData (StateFlow)
  ├── HistoryScreen      ← Flow<List<DriveSession>>
  ├── TripDetailScreen   ← Flow<DriveSession> + Flow<List<DriveDataPoint>>
  └── ProfileScreen      ← Flow<DriveStats> (aggregated)
```

---

## Getting Started

### Prerequisites
- Android Studio Hedgehog or newer
- Android device or emulator running API 26+
- For Android Auto: a head unit or the **Desktop Head Unit (DHU)** emulator

### Build & Run

**Using Android Studio**

1. Clone the repo:
   ```bash
   git clone https://github.com/YOUR_USERNAME/DriveTracker.git
   cd DriveTracker
   ```
2. Open the project in Android Studio.
3. Click **Run** — the app will request Location and Notification permissions on first launch.

**Using the Makefile**

```bash
make build      # compile debug APK
make install    # build + adb install on connected device
make release    # compile signed release APK (requires signing env vars)
make bundle     # build release AAB for Play Store upload
make clean      # wipe build outputs
make lint       # run Android lint
make test       # run unit tests
make check      # lint + tests together
make help       # list all targets
```

### Required Permissions

| Permission | Why |
|---|---|
| `ACCESS_FINE_LOCATION` | GPS tracking |
| `ACCESS_COARSE_LOCATION` | Fallback location |
| `FOREGROUND_SERVICE` | Background trip tracking |
| `FOREGROUND_SERVICE_LOCATION` | Android 14+ foreground location |
| `POST_NOTIFICATIONS` | Persistent tracking notification |
| `ACCESS_BACKGROUND_LOCATION` | *Optional.* Hands-free Android Auto auto-start |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | *Optional.* Hands-free Android Auto auto-start |
| `RECEIVE_BOOT_COMPLETED` | Re-arm the Android Auto listener after reboot |
| `BLUETOOTH_SCAN` (`neverForLocation`) | Read TPMS tyre sensors over BLE (scan only, no pairing) |

---

## CI / CD

### Continuous Integration

Every push and pull request to `main` runs a full build via **GitHub Actions**:

```
.github/workflows/android.yml  →  ./gradlew build
```

### Release Workflow

#### Release signing (one-time setup — required)

Android only installs an update over an existing app when **both are signed with the same key**.
Without a fixed key every release would need an uninstall, which deletes all trips. Create a key once
and keep a backup of it:

```bash
keytool -genkeypair -v -keystore drivetracker-release.jks -alias drivetracker \
  -keyalg RSA -keysize 4096 -validity 36500
base64 -i drivetracker-release.jks | pbcopy   # paste as the KEYSTORE_BASE64 secret
```
Add repo secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` (`drivetracker`) and `KEY_PASSWORD`.
The release workflow refuses to publish without them. Exporting the same `KEYSTORE_PATH` / passwords
locally signs debug builds with this key too, so they update in place as well.

Then push a version tag:

```bash
git tag v1.2.3
git push origin v1.2.3
```

The workflow (`.github/workflows/release.yml`) will:
1. Derive `versionCode` / `versionName` from the tag (`v1.2.3` → code `10203`, name `1.2.3`)
2. Build a release APK signed with your release key
3. Create a **GitHub Release** with auto-generated notes and the APK attached as `DriveTracker-v1.2.3.apk`
4. Mark as pre-release automatically if the tag contains `-` (e.g. `v1.0.0-beta`)

> **No secrets needed.** The APK is signed with the Android debug keystore so it can be installed on any device directly from the GitHub Releases page.

---

## License

MIT — see [LICENSE](LICENSE).
