# Bhagaira: Algorithmic Glycogen Governor

[![CI](https://github.com/hari-builds-xyz/bhagaira/actions/workflows/ci.yml/badge.svg)](https://github.com/hari-builds-xyz/bhagaira/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

A screenless Android running coach. It reads a Garmin HRM 600 chest strap directly over Bluetooth, models the run as
an energy budget, and talks to the runner through headphones. No watch, no screen, no vendor app in the loop.

> **Status:** Day 0 feasibility spike. The strap protocol, sensor logging and a live aerobic-threshold signal work on a
> real phone and strap. Coaching, voice and the glycogen model are next. See the [roadmap](#roadmap) and the
> [project log](docs/LOG.md).

## Why

Most marathon fuelling and pacing advice is a static plan: "a gel every 45 minutes, hold this pace". A run is not
static. Heat, hills, wind and fatigue change how fast carbohydrate is burnt, and the moment you notice you have run
out is usually too late to fix it.

I wanted a coach that keeps a running estimate of the energy left, updates it from what the body and the terrain are
actually doing, and says the right thing at the right moment: slow down on this climb, take a gel now, you have spent
your hard minutes, save the rest for the last 10 km. Every run also feeds the model for the next one.

This is a portfolio project. The aim is to show the whole problem thought through end to end, including the awkward
parts: a closed vendor protocol, Android killing background work, noisy biosignals and honest uncertainty.

## What it does (and will do)

| Area | Status |
| --- | --- |
| Direct HRM 600 link: Garmin Multi-Link, COBS, GFDI, protobuf, full handshake | ✅ working on a real strap |
| Running dynamics: cadence, ground contact time and balance, vertical oscillation, stance | ✅ streaming at ~1 Hz |
| Per-beat RR intervals, de-duplicated standard heart rate | ✅ |
| Live DFA alpha1 (aerobic-threshold marker) with artifact correction and withholding | ✅ built and unit tested; field validation open |
| Barometer altitude and GPS speed (also fed back to the strap as its speed input) | ✅ |
| Survives 30 min screen-off under forced Doze | ✅ |
| Energy-budget (glycogen) model: burn from speed, grade, body mass and weather; shown as a range | 🔜 |
| Voice coaching, metronome cadence cues, voice input ("gel taken", effort) | 🔜 |
| Safety interlock that overrides fuel and pace advice | 🔜 |
| Post-run refit so each run primes the next | 🔜 |

## Architecture

```mermaid
flowchart LR
    subgraph Strap["Garmin HRM 600"]
        HR["0x2A37 heart rate"]
        ML["Multi-Link / GFDI"]
    end
    subgraph Phone["Android app (Kotlin, foreground service)"]
        SL["StrapLink\nBLE GATT queue"]
        SES["Hrm600Session\nhandshake state machine"]
        GF["gfdi/\nCOBS · GFDI · protobuf"]
        DFA["physio/DfaTracker\nrolling DFA alpha1"]
        GPS["GpsLogger"]
        BARO["BaroLogger"]
        LOG["RunLog\nper-session CSV"]
        MODEL["Energy model\n(planned)"]
        COACH["Voice coach\n(planned)"]
    end
    HR --> SL
    ML <--> SL
    SL <--> GF <--> SES
    SES -- "type 20 RR" --> DFA
    SES -- "type 21 dynamics" --> LOG
    GPS -- "speed (type 23)" --> SES
    GPS --> LOG
    BARO --> LOG
    DFA --> LOG
    DFA -.-> MODEL
    BARO -.-> MODEL
    GPS -.-> MODEL
    MODEL -.-> COACH
```

| Path | What |
| --- | --- |
| `app/src/main/java/xyz/haribuilds/governor/gfdi/` | HRM 600 protocol: `Cobs`, `Gfdi` (envelope, CRC-16, compact and chunked frames), `Pb` (minimal protobuf), `Hrm600` (frames and decoders), `Hrm600Session` (handshake) |
| `app/src/main/java/xyz/haribuilds/governor/physio/` | `DfaAlpha1` / `DfaTracker` (aerobic-threshold signal), `RrDedup` |
| `app/src/main/java/xyz/haribuilds/governor/` | `SpikeService`, `StrapLink`, `GpsLogger`, `BaroLogger`, `RunLog`, `MainActivity` |
| `app/src/test/` | 34 JVM unit tests, including byte-for-byte replays of real strap frames |
| `tools/session.ps1` | build, install, start, watch, stop and pull a session over adb |
| `docs/LOG.md` | dated engineering log: what changed, which dependencies, what was learnt |

### Design choices worth a look

- **Pure Kotlin protocol core.** Everything under `gfdi/` and `physio/` has no Android dependency, so it is unit tested
  on the JVM against captured frames.
- **Silence over bad data.** DFA alpha1 is withheld when artifacts exceed 5 % of the window; a coach that says nothing
  is better than one that is confidently wrong.
- **No AndroidX, no runtime dependencies.** One phone, one OS version, a small surface to keep alive in the background.
- **Every session is a folder of CSVs.** Easy to replay through the same code in tests (`RrDedupAndReplayTest`).

## Hardware

- Garmin HRM 600 chest strap
- Google Pixel 8 (Android 17); `minSdk` 34, so other recent Android phones with a barometer should work
- Any Bluetooth headphones (developed with Sony ULT Wear)

## Build and run

Requirements: JDK 21 and the Android SDK (platform 37). On Windows:

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\dev-tools\jdk21"; $env:ANDROID_HOME = "$env:USERPROFILE\dev-tools\android-sdk"
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
.\tools\session.ps1 install      # build, test, install, grant permissions, battery unrestricted
.\tools\session.ps1 start        # start a session (GPS speed), or: start -Speed 3.0 for a treadmill
.\tools\session.ps1 watch        # follow events live
.\tools\session.ps1 stop         # stop and pull logs into .\logs\ (git-ignored)
```

On macOS or Linux: `./gradlew :app:testDebugUnitTest :app:assembleDebug`, then the adb commands below.

<details>
<summary>Raw adb control</summary>

```sh
adb shell pm grant xyz.haribuilds.governor android.permission.ACCESS_FINE_LOCATION
adb shell am start-foreground-service -n xyz.haribuilds.governor/.SpikeService -a xyz.haribuilds.governor.START
adb shell am start-foreground-service -n xyz.haribuilds.governor/.SpikeService -a xyz.haribuilds.governor.STOP
adb pull /sdcard/Android/data/xyz.haribuilds.governor/files/sessions logs
adb shell cmd appops set xyz.haribuilds.governor RUN_ANY_IN_BACKGROUND allow
adb shell dumpsys deviceidle whitelist +xyz.haribuilds.governor
```

</details>

Each session writes `heartbeat.csv`, `baro.csv`, `hr.csv`, `gps.csv`, `dynamics.csv`, `dfa.csv`, raw `ml_*`/`gfdi_*`
captures and `events.csv` under the app's external files folder. Session logs contain location and heart data, so
they stay on the phone or in the git-ignored `logs/` folder.

## Roadmap

1. **Day 0 feasibility** (in progress): outdoor run with GPS speed input, 1 h battery-drain run, screen-off survival
   with music, voice trigger and on-device speech.
2. **Energy model**: glycogen budget with weather and terrain correction, shown as a range with its uncertainty.
3. **Coach**: voice cues, cadence metronome, voice input, threshold-minutes budget, safety interlock.
4. **Learning loop**: post-run refit, weekly threshold-pace trend, gait efficiency tracking.

## Responsible use

- Not affiliated with or endorsed by Garmin. The HRM 600 protocol work builds on
  [OpenRD](https://codeberg.org/samdumont/openrd-ble-running-dynamics) by Sam Dumont (MIT), which documented it for
  interoperability with hardware you own. See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
- Not a medical device. Estimates such as glycogen or thresholds are modelled guesses with stated uncertainty, not
  diagnoses, and must never replace how the runner feels.

## Contributing

This is a personal portfolio project, but issues and suggestions are welcome. The repository rules (privacy,
branches, commit style) are in [CONTRIBUTING.md](CONTRIBUTING.md).

## License

[MIT](LICENSE). Third-party notices in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
