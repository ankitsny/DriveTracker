# DriveTracker

> Real-time vehicle telemetry, trip history and tyre-pressure monitoring for Android — with full Android Auto support. **Private by design, light on your battery.**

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

## What it does

- 🚗 **Tracks every drive** — live speed, distance, duration, stops, and a route map.
- 📊 **Scores your driving** — detects hard brakes, hard launches, sharp turns and peak G, then grades each trip A–F.
- 🛞 **Reads your tyre pressure** — live PSI, temperature and battery from your own Treel / *Smart Tyre* sensors over Bluetooth, **with no login and no cloud**.
- 📱 **Works on the car screen** — a live gauge and auto start/stop over Android Auto.
- 🔒 **Keeps your data on your phone** — no accounts, no analytics, no servers.

**[⬇ Download the latest APK](https://github.com/ankitsny/DriveTracker/releases/latest)** — installs over any previous version without losing your trips.

---

## Contents

- [Privacy first](#-privacy-first) · [Built to be light](#-built-to-be-light)
- [Features](#features) · [Android Auto](#android-auto) · [Tyre Pressure (TPMS)](#tyre-pressure-tpms-1)
- [Tech stack](#tech-stack) · [Architecture](#architecture) · [Getting started](#getting-started)
- [Permissions](#required-permissions) · [CI / CD & release signing](#cicd) · [License](#license)

---

## 🔒 Privacy first

DriveTracker is built so your driving data never leaves your phone.

- **Everything is local.** Trips, route points, stats and tyre-sensor assignments all live in an on-device **Room (SQLite) database**. There is no DriveTracker account, no backend, no API key, and **no analytics or tracking SDKs** of any kind.
- **Nothing is uploaded.** The app never sends your location, trips or tyre data anywhere.
- **The only network use is map tiles.** When you open a saved route, map imagery is fetched from **OpenStreetMap**. That request contains only the map area, never your trip data — and if you never open a map, the app makes no network calls at all.
- **TPMS with no strings.** DriveTracker reads your own tyre sensors by **listening to their Bluetooth broadcasts** — no pairing, no login, no server. The vendor's *Smart Tyre Car & Bike* app demands an account and a long list of permissions just to show the same numbers; DriveTracker needs none of that. Bluetooth scanning is declared `neverForLocation`, so it can't be used to infer your whereabouts.
- **Other people's sensors are ignored.** If a neighbour's car has the same brand of sensor, DriveTracker lists it separately and never mixes it into your readings or alerts.

> In short: DriveTracker treats your car data as yours. It is designed to be useful offline and to phone home for nothing.

---

## ⚡ Built to be light

Battery and CPU were a design constraint, not an afterthought.

- **Sensors run only while you drive.** GPS and motion sensors are active only during an active trip, inside a single foreground service. Stop the trip and they stop.
- **Right-sized sampling.** Motion sensors run at **50 Hz** — plenty for vehicle dynamics, and a fraction of the cost of Android's `SENSOR_DELAY_GAME`. GPS updates once a second.
- **Charge-aware tyre scanning.** Bluetooth is the most power-hungry part of any TPMS feature, so you control it. The **Scanning** settings let you pick the scan power separately for *charging / Android Auto* and *on battery*:

  | Scan power | Radio duty | Use for |
  |---|---|---|
  | **Real-time** (`LOW_LATENCY`) | continuous | wired Android Auto / plugged in |
  | **Balanced** (`BALANCED`) | ~40% | the everyday default on battery |
  | **Battery saver** (`LOW_POWER`) | ~10% | lowest drain, slightly slower first reading |

  Defaults: **Real-time** on car power, **Balanced** on battery. A manual off-car scan always uses the battery level **and auto-stops after 3 minutes** so the radio can never run flat-out if you walk away with the screen open.
- **No polling anywhere.** Android Auto connect/disconnect is event-driven through a broadcast receiver — the app isn't waking up to check. Tyre readings are pushed from BLE advertisements as they arrive.
- **Database work stays off the main thread**, so the UI never blocks on I/O.

---

## Features

### Live drive tracking
- **Real-time speed** shown large and clear during a trip.
- A **foreground service** keeps tracking reliable with the screen off.
- **Pause / Resume** — paused time is excluded from duration and stats.
- **Stop detection** — automatically counts stops and measures idle time.

### Telemetry & maneuver detection
Detection lives in `sensors/DrivingEventDetector.kt` (pure Kotlin, unit-tested). It works in **any phone orientation**: gravity is tracked and removed, and turn rate is measured about the gravity axis.

- **Hard brakes** — GPS speed falling ≥ 2.7 m/s² **and** the accelerometer seeing ≥ 0.35 g held for ≥ 400 ms, above 15 km/h. One event per stop.
- **Hard accelerations** — GPS speed rising ≥ 2.5 m/s² with ≥ 0.3 g sustained.
- **Turns** — a heading change of ≥ 50° counts as a left/right turn (lane changes and road curves are ignored).
- **Sharp turns** — lateral force ≥ 0.4 g held for ≥ 600 ms at ≥ 20 km/h. Each corner counts once.
- **Ignored**: potholes and bumps (too short), handling the phone (detected from off-axis rotation), stationary jolts.
- **Peak G-force** — highest *horizontal* (gravity-removed) force across the trip.
- **0–100 km/h sprint timer** — best time from standstill to 100 km/h.
- **Top speed & top corner speed** — highest speed, and highest speed held mid-corner.

### Safety score
Each trip is graded **A–F** from how it was driven:

| Factor | Penalty |
|--------|---------|
| Each hard brake | −5 pts (max −25) |
| Each sharp turn | −4 pts (max −20) |
| Each hard acceleration | −3 pts (max −15) |
| Peak horizontal G > 0.45 g | −3 pts |
| Peak horizontal G > 0.6 g | −8 pts |
| Peak horizontal G > 0.8 g | −15 pts |

A smooth, everyday drive comfortably scores an **A (90+)**.

### Trip history & maps
- Full trip list with grade badge, distance, duration and top speed, newest first.
- **Multi-select & delete** — long-press any trip to enter selection mode, tap to add more, use **Select all**, then delete in one go (a trip's route points are removed with it).
- Interactive **OpenStreetMap** route map with start/end markers and pins for every hard-brake and sharp-turn event; toggle all markers, or each pin type, on and off.
- Three **time-series charts** — Speed, G-force and Elevation — with real clock time on the X-axis.

### Tyre pressure (TPMS)
- Live **pressure, temperature and battery** for up to **5 sensors** — four wheels plus the spare — on a top-down car diagram.
- Each wheel shows its **sensor ID** and a live **"updated N seconds ago"** age, so a stale reading is obvious.
- **Smart alerts** you control: set a target PSI, a low-pressure warning, and a **separate high-pressure warning** (on by default, with a tolerance tuned for hot Indian road conditions so normal warm-up doesn't nag you). Alerts can be **On**, **Off**, or **Off until the next Android Auto connection**, and a firing alert can be snoozed for an hour or until the next trip.
- **Assignments survive app updates.** Which sensor is on which wheel is stored in the same database as your trips, so a GitHub update never loses it. (See [below](#tyre-pressure-tpms-1) for how it works.)

---

## Android Auto

On the car screen DriveTracker shows a live **speed gauge**, the trip (distance, duration, average speed, stops), harsh events and the safety score, plus a **graphical tyre page**. **Pause / Resume** and **Stop** are compact buttons in the top-right. Trips start, resume and stop by themselves (below), so you rarely need them.

### Enable DriveTracker in Android Auto (one-time)
Android Auto hides apps that weren't installed from the Play Store. DriveTracker is installed from GitHub, so turn on *Unknown sources* once:

1. Open the **Android Auto** settings on your phone (Settings → Connected devices → Connection preferences → Android Auto, or the Android Auto app).
2. Scroll to the bottom and tap **Version** about 10 times until *"Developer settings enabled"* appears. Confirm with OK.
3. Tap **⋮** (top right) → **Developer settings** → turn on **Unknown sources**.
4. Connect to the car (or unplug and reconnect). DriveTracker shows up in the Android Auto app grid (⠿ icon). To pin it to the dock: phone → Android Auto settings → **Customise launcher**.

> **Didn't appear?** Force-stop Android Auto (phone Settings → Apps → Android Auto → Force stop) and reconnect.

### Use it
1. **Once, on the phone:** open DriveTracker and allow location and notifications.
2. **Hands-free start (recommended):** on the home screen, turn on **Auto-start with Android Auto**, then tap the two buttons it shows:
   - **Location → "Allow all the time"**
   - **Battery → "Unrestricted"**

   Android 14 only lets an app start GPS tracking with nothing on screen when both are set. Without them, a one-tap **Start trip** prompt appears on the car screen and the phone instead.
3. **Drive.** What happens automatically:

   | Event | No trip | Trip paused | Trip running |
   |---|---|---|---|
   | Android Auto **connects** | **start** a trip | **resume** it | nothing |
   | Android Auto **disconnects** | — | ask | ask *"Stop & save / Keep tracking"* |

   Trips are never stopped silently. The stop question appears as a notification and, if the app is open, as a dialog.
4. **After the drive:** History → tap a trip for the route map, the speed, G-force and elevation charts, and the events.

Opening DriveTracker on the car screen always starts or resumes tracking, even without the hands-free permissions.

### Testing Android Auto without a car

**1. Logic only (any phone or emulator, debug build)** — simulate connect and disconnect:
```bash
adb shell am broadcast -p com.drivetracker -a com.drivetracker.debug.CAR --ez connected true   # plug in
adb shell am broadcast -p com.drivetracker -a com.drivetracker.debug.CAR --ez connected false  # unplug
```

**2. Real Android Auto on your desk (Desktop Head Unit)**:
1. `sdkmanager "extras;google;auto"` installs the DHU into `$ANDROID_HOME/extras/google/auto/`.
2. On the phone, open **Android Auto settings**, tap **Version** 10× to enable developer mode, then ⋮ → **Developer settings**:
   - enable **Unknown sources** *(sideloaded GitHub APKs are hidden from Android Auto without this)*,
   - ⋮ → **Start head unit server**.
3. `adb forward tcp:5277 tcp:5277 && $ANDROID_HOME/extras/google/auto/desktop-head-unit`
4. A car screen opens on your computer. The DHU takes commands on stdin — handy for scripting: `tap x y`, `dpad down`, `keycode home`, `screenshot file.png`.

> **Note:** the DHU is permissive about which apps it lists; a real car filters by app category, so final Android Auto visibility can only be confirmed on an actual head unit.

**Test without touching your real trips:** `./gradlew assembleDebug -PsideBySide` builds `com.drivetracker.dev`, which installs next to the real app with its own data.

---

## Tyre Pressure (TPMS)

DriveTracker reads **Treel / Smart Tyre** TPMS sensors straight off the air — no account, no server.

- **How a sensor is recognised:** by its own BLE advertisement, not any server list. A Treel advert carries the 16-bit service UUID `0xFFE0` plus a 16-byte block that decrypts with the sensor's fixed key (legacy units advertise a fixed Treel iBeacon UUID instead). The **sensor's Bluetooth MAC is its ID**. Pressure (PSI), surface temperature (°C) and battery are decoded on-device, matching the vendor app's own decode exactly.
- **Assign wheels once:** tap a detected sensor and map it to a wheel (front-left, …, spare). The mapping is stored in the app's database, so it **survives app updates** right alongside your trips. The vendor's server login only ever stored this same mapping plus alert thresholds — none of it is needed to read pressure.
- **Waking sensors:** TPMS sensors sleep when parked and broadcast once the wheel turns or the valve is pressed. Open the screen while driving (or press a tyre) to see live values; readings update as each broadcast arrives.
- **Neighbours' sensors** of the same brand are listed separately and never trigger your alerts.

Decoding is reverse-engineered for **interoperability with hardware you own**; see `tpms/TpmsParser.kt` (unit-tested in `TpmsParserTest.kt`).

---

## Tech stack

| Layer | Technology |
|-------|-----------|
| Language | Kotlin (100%) |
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
DriveTrackingService (Foreground Service — runs only during a trip)
  ├── FusedLocationProviderClient   → speed, distance, GPS points
  ├── SensorManager (accelerometer) → G-force, hard brakes/accels
  └── SensorManager (gyroscope)     → turn detection

TpmsScanner (BLE, charge-aware scan power)
  └── TpmsParser → live readings; wheel map in Room (survives updates)

DriveRepository
  └── Room DAO → DriveSession + DriveDataPoint + WheelAssignment

UI (Jetpack Compose)                 Android Auto (Car App Library)
  ├── OngoingTripScreen               └── DriveCarAppService
  ├── HistoryScreen                        ├── DriveCarScreen (gauge, trip, safety)
  ├── TripDetailScreen                     └── DriveCarTyreScreen (top-down diagram)
  └── ProfileScreen
```

---

## Getting started

### Prerequisites
- Android Studio Hedgehog or newer
- An Android device or emulator on API 26+
- JDK 17 and the Android SDK (platform 34/35, build-tools 34)
- For Android Auto: a head unit or the **Desktop Head Unit (DHU)** emulator

### Build & run

**Android Studio**

1. Clone and open:
   ```bash
   git clone https://github.com/ankitsny/DriveTracker.git
   cd DriveTracker
   ```
2. Open the project in Android Studio and click **Run** — the app requests Location and Notification permissions on first launch.

**Makefile**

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

### Required permissions

| Permission | Why |
|---|---|
| `ACCESS_FINE_LOCATION` | GPS tracking |
| `ACCESS_COARSE_LOCATION` | Fallback location |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_LOCATION` | Trip tracking with the screen off (Android 14+) |
| `POST_NOTIFICATIONS` | Tracking notification and tyre alerts |
| `BLUETOOTH_SCAN` (`neverForLocation`) | Read TPMS sensors over BLE (scan only, no pairing) |
| `INTERNET` / `ACCESS_NETWORK_STATE` | Fetch OpenStreetMap tiles for the route map — **nothing else** |
| `ACCESS_BACKGROUND_LOCATION` | *Optional.* Hands-free Android Auto auto-start |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | *Optional.* Hands-free Android Auto auto-start |
| `RECEIVE_BOOT_COMPLETED` | Re-arm the Android Auto listener after a reboot |

---

## CI / CD

### Continuous integration
Every push and pull request to `main` runs a full build via **GitHub Actions** (`.github/workflows/android.yml` → `./gradlew build`).

### Release signing (one-time setup)

Android installs an update over an existing app only when **both are signed with the same key**. Without a fixed key, every release would need an uninstall — which deletes all your trips. Create a long-lived key once and keep a backup:

```bash
keytool -genkeypair -v -keystore drivetracker-release.jks -alias drivetracker \
  -keyalg RSA -keysize 4096 -validity 36500
base64 -i drivetracker-release.jks | pbcopy   # paste as the KEYSTORE_BASE64 secret
```

Add the repo secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` (`drivetracker`) and `KEY_PASSWORD`. The release workflow refuses to publish without them. Exporting the same `KEYSTORE_PATH` / passwords locally signs your debug builds with this key too, so they update in place as well.

### Cutting a release
Push a version tag:

```bash
git tag v1.2.3
git push origin v1.2.3
```

The workflow (`.github/workflows/release.yml`) then:
1. Derives `versionCode` / `versionName` from the tag (`v1.2.3` → code `10203`, name `1.2.3`).
2. Builds a release APK signed with your release key.
3. Creates a **GitHub Release** with auto-generated notes and the APK attached as `DriveTracker-v1.2.3.apk`.
4. Marks it a pre-release automatically if the tag contains `-` (e.g. `v1.0.0-beta`).

Because every release is signed with the same key, users install the new APK straight over the old one and **keep all their trips and tyre assignments**.

---

## License

MIT — see [LICENSE](LICENSE).
