# Project log

A dated record of the major changes to the Algorithmic Glycogen Governor, so any point can be traced back.
Oldest entry first; new dates go at the bottom. Each day has a short summary, then the technical detail:
dependencies installed, and what changed on the build machine, the phone and in this repo.

Personal context (health, training goals, raw session logs) is deliberately kept out of this repo.

---

## 2026-12-02 (Wed): Requirements refined

**Summary.** I rewrote the product requirements around a fixed kit: Garmin HRM 600 chest strap, Google Pixel 8 and
Sony ULT Wear headphones.

- Glycogen estimation stays in scope, modelled as a running energy budget: a starting store from body composition and
  recent carbohydrate intake, minus burn from speed, grade and body mass, plus logged carbs. It is corrected with an
  open weather API and barometer/route terrain, and shown as a range with its uncertainty, never a single number.
- Feedback loop: strap data plus voice input during the run (gels taken, perceived effort, gut).
- A pre-run glucose reading is a readiness and safety check only, not a measure of the glycogen store.
- A knee-load safety interlock wins any conflict with fuelling or pacing advice.
- Target: predict time to glycogen depletion within about 15 minutes.
- A reusable SDK on top of OpenRD is deferred.
- Phone checks: no account or carrier lock, GPS working.

---

## 2026-12-03 (Thu): Toolchain, phone connected, Day 0 spike app

**Summary.** I connected the Pixel 8 over USB with adb, confirmed the barometer, set up a full Android build toolchain
on Windows without admin rights, and built the first app, a Day 0 feasibility spike that passes its unit tests and runs
on the phone.

### Phone (Pixel 8)

| Fact | Value |
| --- | --- |
| Model / codename | Pixel 8 / `shiba` |
| Android | 17 (SDK 37), security patch 2026-09-05 |
| Locale | a decimal-comma locale, so numbers in logs are formatted with `Locale.US` |
| Barometer | InvenSense ICP20100, `android.sensor.pressure` (type 6), min delay 25 ms. **Day 0 barometer check: passed** |

Changes on the phone:

- USB debugging authorised for the build machine.
- Installed debug app `xyz.haribuilds.governor` ("Governor Day 0", versionName `0.1.0-day0`).
- Granted `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, `POST_NOTIFICATIONS` via `adb shell pm grant`.
- Battery set to unrestricted: `cmd appops set xyz.haribuilds.governor RUN_ANY_IN_BACKGROUND allow` and
  `dumpsys deviceidle whitelist +xyz.haribuilds.governor`.
- To undo everything: `adb uninstall xyz.haribuilds.governor` (also removes its logs).

### Build machine (Windows 11, no admin rights)

Everything except platform-tools is a portable install under `%USERPROFILE%\dev-tools`
(no admin prompts, no system PATH or environment changes; delete the folder to remove it).

| Dependency | Version | Where | How |
| --- | --- | --- | --- |
| Android platform-tools (adb) | 37.0.3 | `%LOCALAPPDATA%\Microsoft\WinGet\Packages\Google.PlatformTools_…\platform-tools` | `winget install Google.PlatformTools` (adds `adb` to user PATH; needs a new terminal) |
| Eclipse Temurin JDK | 21.0.13.1+2 | `dev-tools\jdk21` | zip from api.adoptium.net (the winget MSI needs an admin prompt) |
| Git for Windows (MinGit) | 2.56.1.2 | `dev-tools\git` | zip from github.com/git-for-windows |
| Android command-line tools | 24.0.0 (`commandlinetools-win-17093898`) | `dev-tools\android-sdk\cmdline-tools\latest` | zip from dl.google.com |
| Android SDK Platform | android-37.0 | `dev-tools\android-sdk\platforms` | `android sdk install` |
| Android SDK Build-Tools | 37.0.0 (+ 36.0.0 pulled in by AGP) | `dev-tools\android-sdk\build-tools` | `android sdk install` / AGP auto-download |
| Android SDK platform-tools | latest | `dev-tools\android-sdk\platform-tools` | `android sdk install` |
| Gradle | 9.9.3 | `dev-tools\gradle-9.9.3` (only used to generate the wrapper) | zip from services.gradle.org |
| Android Gradle Plugin | 9.5.3 (built-in Kotlin) | Gradle cache | `build.gradle.kts` |

Also written: `dev-tools\accept-android-licences.bat`.

Notes and gotchas:

- `sdkmanager` is deprecated. The new **Android CLI** (`cmdline-tools\latest\bin\android.exe`, subcommand `android sdk`)
  replaces it and says `--licenses` is no longer needed. Its Terms of Service and metrics notice are shown on first run;
  use `--no-metrics` to turn metrics off.
- In a sandboxed shell, Java's networking failed with `Unable to establish loopback connection`. Fix: set
  `JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=<a short path without spaces>` (for example an 8.3 short path under
  `%USERPROFILE%\dev-tools\tmp`). Not needed in a normal terminal.
- Build environment for a terminal session:
  ```powershell
  $env:JAVA_HOME="$env:USERPROFILE\dev-tools\jdk21"; $env:ANDROID_HOME="$env:USERPROFILE\dev-tools\android-sdk"
  ```

### Repo

- Commit author is set in repo config only, using the GitHub noreply address.
- The GitHub repo uses **SHA-256** object hashes, so a locally `git init`-ed (SHA-1) repo can't push to it
  ("the receiving end does not support this repository's hash algorithm"). I replaced the local repo with a clone of
  GitHub's and recommitted on top of its "Initial commit". Always clone, never `git init`, for this repo.
- GitHub auth goes through Git Credential Manager (bundled with MinGit).
- Gradle project: single module `:app`, package `xyz.haribuilds.governor`, `compileSdk`/`targetSdk` 37, `minSdk` 34,
  Java 21, no AndroidX or other runtime dependencies; JUnit 4.13.2 for tests. Gradle wrapper 9.9.3 committed.
- App (Day 0 spike):
  - `SpikeService`: foreground service (type `connectedDevice`) with a partial wake lock and a 10 s heartbeat
    (battery, current, thermal, screen, doze, HR, pressure, strap state). Startable from adb, see README.
  - `BaroLogger`: ICP20100 pressure at ~1 Hz, hardware-batched so the phone can sleep.
  - `StrapLink`: finds the HRM 600, connects over BLE (MTU 517, LE 2M PHY), subscribes to standard heart rate
    (0x2A37), opens Garmin Multi-Link and registers GFDI, and logs every raw byte as hex for the decoder work.
    The full GFDI handshake (0x8132 preamble, capabilities, type 20/21) is **not** built yet.
  - `StrapProtocol`: pure Kotlin helpers (HR parsing, Multi-Link messages) with 5 unit tests.
  - `RunLog`: per-session CSV files in `/sdcard/Android/data/xyz.haribuilds.governor/files/sessions/<timestamp>/`.
- Results: unit tests 5/5 pass. A 40 s smoke test with the screen off ran the service, logged pressure at 1 Hz
  and scanned for the strap. Fixed one bug found there: altitude was written with a decimal comma (phone locale).

### Afternoon: strap protocol (build days 1–2 brought forward)

Source: OpenRD by Sam Dumont, https://codeberg.org/samdumont/openrd-ble-running-dynamics (MIT, (c) 2026), read from
`README.md`, `protocol.md` (dated 2026-06-06) and `scripts/hrm600_client.py`. Its Python client is the phone-side
(central) reference that reads a real HRM 600. Credit and licence noted in `gfdi/Hrm600.kt`.

New package `xyz.haribuilds.governor.gfdi` (pure Kotlin, no Android, unit tested):

- `Cobs`: COBS with leading and trailing 0x00, plus a reassembler for frames split across BLE notifications.
- `Gfdi`: envelope `[len u16][type u16][body][crc u16]` (len counts everything), Garmin nibble-table CRC-16
  (= CRC-16/ARC; check value 0xBB3D confirmed), compact frames `0x8000 | seq<<8 | kind` with a 2-byte counter.
- `Pb`: minimal protobuf reader/writer (no codegen dependency).
- `Hrm600`: captured frames replayed byte for byte (DEVICE_INFORMATION ACK with a fenix 8 identity, post-preamble frames,
  post-capabilities ACK and core-ready trigger, activity start); builders for subscribe 20+21, SUCCESS responses and the
  type 23 algorithm input (speed 1/256 m/s, grade 1/100 % as fixed32, GPS speed mm/s); type 21 decoder.
- `Hrm600Session`: handshake state machine
  WAIT_DEVICE_INFO → WAIT_PREAMBLE → WAIT_CAPABILITIES → WAIT_STRAP_SUBSCRIBE → WAIT_SUBSCRIBE_ACK → STREAMING,
  with the strap's 22/23 subscribe answered as a RESPONSE (0x3A), a 3 s fallback if it never asks, up to 3 resubscribes,
  and type 23 sent every second once streaming.

Tests: 21 total (12 GFDI/COBS/protobuf, 4 handshake replays, 5 earlier), all passing. Every captured OpenRD frame
passes the CRC and the builders reproduce the captured subscribe and type 23 payloads exactly.

App changes:

- `StrapLink` now bonds if needed (`createBond`; Android may show a pairing prompt), registers Multi-Link REALTIME_HR (6)
  then GFDI (1) with client id 2 like OpenRD, runs the handshake and writes `gfdi_rx.csv`, `gfdi_tx.csv` and
  `dynamics.csv` (VO, GCT, stance, left balance, VR, step length, cadence, steps, walking, speed, distance).
  Outbound frames go as COBS chunks of 19 bytes behind the handle byte, as OpenRD does.
- `GpsLogger`: 1 Hz GPS speed into the strap's type 23 input (`gps.csv`). Raw lat/lon is logged on the phone only;
  `logs/` is git-ignored, so routes never reach GitHub. `--es speed 3.0` pins the speed (treadmill).
- New permissions: `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `FOREGROUND_SERVICE_LOCATION`; the service
  type is now `connectedDevice|location`.
- The exported service now requires `android.permission.DUMP`, so only adb (and the app itself) can start or stop it.
- Lint clean of errors: GATT write results compared with `BluetoothStatusCodes.SUCCESS`; `local.properties` escaped.

Open until a real strap is connected: whether current HRM 600 firmware still matches OpenRD's captures, whether it
accepts this client id and a non-reliable registration, and what step speed loss (tag 11) looks like.

### Day 0 check: 30 min screen-off survival under forced Doze: passed

- Screen off, charging simulated off (`dumpsys battery unplug`), deep Doze forced
  (`dumpsys deviceidle force-idle deep`), BLE scanning for the strap throughout. Phone state reset afterwards
  (`deviceidle unforce`, `battery reset`).
- 180 heartbeats in 30 min, longest gap 10.1 s (target 10 s), `device_idle=true` on every row: the service was never frozen.
- Barometer: 1,870 samples, longest gap 1.0 s, range 0.23 hPa on a desk.
- Not covered: the phone was still physically on USB, so battery drain is meaningless here, and there was no strap,
  music or real motion. The 1 h battery run stays open.

Added `tools/session.ps1` (`install`, `start [-Speed 3.0]`, `watch`, `stop`, `pull`) so test runs are one command
each. Logs are pulled to `logs/` (git-ignored).

Found while testing: with Location off on the phone (`gps: GPS provider off`), GPS speed is unavailable.

### New feature: live DFA alpha1 (aerobic-threshold signal)

DFA alpha1 from the HRM 600's RR intervals becomes the live aerobic-threshold / fat-to-carb signal. It will drive
pacing (a budget of minutes above threshold), fuelling (carb burn rises above threshold), terrain (a short crossover on
a climb is expected), fatigue drift (crossing at a pace that was easy an hour earlier) and the weekly debrief
(threshold pace over time).

Built (`physio/DfaAlpha1.kt`, pure Kotlin):

- `DfaAlpha1.alpha1`: DFA with linear detrending in non-overlapping boxes of 4–16 beats, slope of log F(n) on log n.
- `DfaAlpha1.correct`: flags beats more than 20 % from the median of the 10 neighbouring beats, or outside 250–2000 ms,
  and replaces them with that median (a simple stand-in for Kubios-style correction).
- `DfaTracker`: rolling 120 s window, recomputed every 5 s; withholds the value (`reliable=false`) when artifacts
  exceed 5 % or the window is not yet full, so bad data means silence. Cut-offs are configurable, defaulting to
  0.75 (aerobic threshold) and 0.50 (anaerobic threshold), and give a zone: below AeT, between, above AnT.
- Wired into `StrapLink`: every RR interval from the standard heart-rate characteristic feeds the tracker; results
  go to `dfa.csv` (alpha1, reliable, zone, beats, artifact %, mean RR, bpm), the heartbeat log and the notification.
  The window resets after a strap dropout.
- Tests (7): white noise ≈ 0.57 (0.5 asymptotically; small boxes read high, a known bias shared with Kubios and the
  threshold literature), Brownian ≈ 1.5, null on short or flat series, missed/ectopic/implausible beats corrected,
  tracker timing, withholding at 10 % artifacts, configurable zones. 28 tests in total, all passing.

Open: whether the HRM 600 sends RR intervals on 0x2A37, the real artifact rate while running, and validating the
0.75 cut-off per runner (field data or a lab test).

### Open at end of day (3 Dec)

- First strap test: bond, handshake, type 21 streaming.
- Remaining Day 0 checks: screen-off survival with music and ducking, 1 h battery-drain run off USB, barometer reading
  a bridge, voice trigger, on-device speech, Spotify control, TFLite on CPU.

---

## 2026-12-04 (Fri): First live strap test, running dynamics streaming

**Summary.** With the HRM 600 worn and the Pixel on USB, the app bonded to the strap, completed the full Garmin GFDI
handshake and streamed type 21 running dynamics during a short jog on the spot. I found and fixed two protocol
differences from OpenRD's recordings. DFA alpha1 ran and correctly stayed silent, because the RR signal while jogging
on the spot was too noisy (about 20 % artifacts).

### Setup

- The HRM 600 was already bonded to the Pixel at OS level (LE Secure Connections, 16-byte key). No Garmin Connect
  app is installed on the phone, so nothing else competes for the strap.
- Location on (GPS requested at 1 Hz; indoors, so no speed fix).

### Protocol findings (retail HRM 600, firmware as of 2026-12-04)

1. **Chunked compact frames.** The strap sends requests and responses as compact kinds **0x2B / 0x2C** whose body is
   `[counter u16][data_offset u32][total_len u32][chunk_len u32][protobuf]`, not the plain 0x39 / 0x3A in OpenRD's
   capture. The app now strips the 12-byte chunk header and treats them as request / response.
2. **Status ACKs are required.** The strap resends every request and response (about every 5 s, and every running
   or HR notification) until it gets a status ACK: compact kind **0x00**, counter field **0x13C1** for a request or
   **0x13C2** for a response, payload `[00][acked counter u16 LE][00 00]`, the same format the strap uses to ACK us.
   After the fix: 80 frames in 30 s with no resends.
3. The strap's own subscribe for types 22 + 23 arrives as 0x2B; the 0x3A SUCCESS reply is accepted (strap ACKs it
   with 0x13C2).
4. **Type 20 decoded.** `HEART_RATE_MEASUREMENT` (field 1013) arrives once per beat with field 1 = bpm,
   field 3 = that beat's RR interval in ms (field 2 = 1, meaning unknown).
5. **0x2A37 repeats RR.** Standard heart-rate notifications come every ~0.5 s and repeat each RR value twice, so
   feeding them straight into DFA double-counted beats.

Handshake as it actually runs: register REALTIME_HR (handle 0x07/0x09) and GFDI (0x08/0x0A) → DEVICE_INFORMATION
(device name "HRM 600") → ACK → preamble 0x8132 → 3 captured frames → status ACKs → capabilities response (0x2C,
"Running supported") → ACK + core ready → strap subscribe 22/23 (0x2B) → SUCCESS → our subscribe 20/21 → SUCCESS
(0x2C) → activity start → type 23 at 1 Hz → type 20 per beat and type 21 at ~1 Hz.

### First running dynamics (about 2 min jogging on the spot)

185 type 21 messages, 157 while moving. Cadence, ground contact time, vertical oscillation, GCT balance and stance
all decoded with plausible values. Vertical ratio and step length read 0, most likely because the strap had no real
speed input (no GPS fix indoors, type 23 sent 0 m/s); to check outdoors. Step speed loss (tag 11) did not appear.

### DFA alpha1 on real data

- RR from type 20 (one per beat) is now the DFA source; 0x2A37 is used only, de-duplicated (`RrDedup`), when type 20
  is not flowing.
- Replaying the session through the tracker: 150 beats in the window, **20 % artifacts**, so alpha1 was withheld
  as designed. The artifacts look like contact noise from jogging on the spot (dropped and split beats). Expect fewer
  on a real run with wet contacts; if not, strap position or the correction method needs work before alpha1 can
  drive cues.
- `RrDedupAndReplayTest` replays the newest local session (skipped when `logs/` is absent).

Tests: 34, all passing.

### Next

- Outdoor run of 20–30 min with GPS: real speed input, vertical ratio and step length, artifact rate at steady
  running, a first reliable alpha1.
- 1 h battery-drain run off USB.

---

## 2026-12-04 (Fri): Fresh public repository

**Summary.** I moved the project to a new public repository, `bhagaira`, starting from one clean commit, and set
ground rules so it stays publishable.

- Imported the code and this log from the earlier private repository as a single commit; earlier history was not
  carried over. This repository also uses SHA-256 objects, so the "always clone, never `git init`" note above still applies.
- Rewrote the README as a project overview: motivation, status table, architecture diagram, build steps, roadmap and
  a responsible-use note.
- Added `LICENSE` (MIT), `THIRD_PARTY_NOTICES.md` (OpenRD's MIT notice, trademarks, build dependencies),
  `CONTRIBUTING.md` (repository rules), a pull request template and `.gitattributes`.
- Added `tools/privacy-scan.sh` and a CI workflow (`.github/workflows/ci.yml`) with two jobs: `privacy-scan`
  (tracked files, commit messages and PR text against generic patterns plus a private deny-list held in a repository
  secret; hits are reported by location only) and `unit-tests` (JDK 21, Android SDK, `testDebugUnitTest` and
  `assembleDebug`).
- `rootProject.name` is now `bhagaira`; the Android package stays `xyz.haribuilds.governor`.
- `.gitignore`: `/private/` for personal notes and the local deny-list.
- CI fix: `actions/checkout` cannot fetch SHA-256 repositories ("mismatched algorithms: client sha1; server sha256"),
  so both jobs now check out with a plain `git init --object-format=sha256` and fetch by commit.

---

## 2026-12-11 (Fri): Type 20 RR is in 1/1024 s

**Summary.** The RR interval in the strap's type 20 heart-rate message is in 1/1024 s, not milliseconds. I now
convert it in the parser, the same way the 0x2A37 parser already did, and keep the raw value in the log.

- How I found it: in a 30-minute session the summed type 20 RR ran about 2.4 % longer than the session's wall-clock
  span, which is 1024/1000. Converted, the two agree to under a second, which also shows no beats were dropped.
- Effect before the fix: `rr_ms` in `gfdi_hr.csv` and `mean_rr_ms` in `dfa.csv` read 2.4 % high, and the DFA
  tracker's 120 s window (it advances its clock by summed RR) covered about 117 s of real time. alpha1 itself is
  scale-invariant, so zone decisions were unaffected. Sessions logged before this change keep the unconverted values.
- `Hrm600.Beat` gains `rrRaw`; `rrMs` is now converted (`Hrm600.rrRawToMs`, truncating like the 0x2A37 parser).
- `gfdi_hr.csv` gains an `rr_raw` column: `bpm,rr_ms,rr_raw,f2,hex`.
- New `Hrm600HeartRateTest` with synthetic frames. `RrDedupAndReplayTest` now decodes RR from the logged hex (so old
  sessions replay correctly) and fails if summed RR exceeds the session span, the signature of a unit error.
- No dependency changes.
