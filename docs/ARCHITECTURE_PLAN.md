# OpenTreadECG — Architecture & Implementation Plan (Rev 2 — Post-Review)

> Incorporated all findings from independent cross-model technical review (Codex `gpt-6.2-astra`, high reasoning).

## 1. Identity, Licensing & Privacy Controls
- **App Name:** `OpenTreadECG`
- **Package / Application ID:** `org.opentreadecg.app`
- **Repository Root:** `opentreadecg-android` (repo-relative; zero personal paths or identifiers committed)
- **License:** **Apache-2.0** (`LICENSE` + `NOTICE`).
  - Third-party Polar BLE SDK (`com.github.polarofficial:polar-ble-sdk:9.0.0`) is governed by Polar Electro's `Polar_SDK_License.txt` (clauses 3.2 non-medical, 4.3 copyright notice, 4.4 no Polar trademarks/implied affiliation).
  - Full texts of Apache-2.0, `NOTICE`, and `Polar_SDK_License.txt` are bundled in `app/src/main/assets/licenses/` and viewable in the in-app *About & Licenses* screen.
  - Permissive Apache-2.0 + Polar SDK limited license is compatible with both open-source distribution and future paid Google Play publication.
- **Non-Medical Disclaimer:** Displayed in `README.md`, on first-launch acknowledgment, and in *About & Licenses*.
- **Localization:** English default (`app/src/main/res/values/strings.xml`) + Brazilian Portuguese (`app/src/main/res/values-pt-rBR/strings.xml`), following system locale by default with an in-app Android 13+ native language picker using `LocaleManager.applicationLocales` on `ComponentActivity` + `android:localeConfig="@xml/locales_config"` (`en`, `pt-BR`).
- **Offline-First & Backup Exclusion:**
  - Zero telemetry, zero cloud accounts, zero Health Connect / Samsung Health writes in v1, zero secrets/keystores in Git.
  - `android:allowBackup="false"` plus explicit `android:dataExtractionRules` (`@xml/data_extraction_rules`) excluding `filesDir` recordings, recovery journals, diagnostics, and paired-device DataStore preferences from Android Auto Backup and device-to-device transfer.

---

## 2. Toolchain & Dependencies
- **JDK:** OpenJDK 21
- **Gradle Wrapper:** `8.9` (`gradle-8.9-bin.zip` with SHA-256 verification)
- **Android SDK:** `compileSdk = 35`, `minSdk = 33`, `targetSdk = 35`
  - Bootstrap installs `platforms;android-35` and `build-tools;35.0.0` via `sdkmanager`.
- **Kotlin / AGP:** Kotlin **`2.2.20`** (verified against published `polar-ble-sdk:9.0.0` AAR Kotlin metadata `2.2.0` and upstream tagged build), compatible AGP `8.7.x`/`8.8.x` (verified during bootstrap), Compose Compiler Gradle plugin.
- **Key Dependencies:**
  - `:core`: `kotlin-stdlib`, JUnit 5 (`junit-jupiter`). Zero Android dependencies.
  - `:app`:
    - Jetpack Compose BOM (Material 3, `material-icons-extended`, `activity-compose`, `navigation-compose`, `lifecycle-runtime-compose`)
    - `com.github.polarofficial:polar-ble-sdk:9.0.0` (via JitPack) — native Coroutines `Flow` streaming (`PolarOnlineStreamingApi`), no app-side Rx bridge unless required by a specific SDK method
    - `androidx.datastore:datastore-preferences`
    - `androidx.documentfile:documentfile`
    - `org.jetbrains.kotlinx:kotlinx-serialization-json`
- **Debug Signing:** Optional local stable keystore outside the repository (`~/.local/share/opentreadecg/debug.jks`, mode `0600`) loaded via env var or external properties file, falling back cleanly to the default debug keystore in CI.

---

## 3. Module Architecture

### 3.1 `:core` (Pure JVM Kotlin — `org.opentreadecg.core`)

#### A. `ftms/` — Complete Bluetooth SIG FTMS Treadmill Data (`0x2ACD`)
- **`InclineScaleProfile`** (sealed class / serializable):
  - `Standard` (`factor = 1.0`) — neutral open-source default for newly paired treadmills
  - `MatrixVision15Pct` (`factor = 0.15`) — 1-tap preset for Matrix/Vision consoles (`incline_real = raw_incline * 0.15`)
  - `Custom(val factor: Double)` — validated positive factor (`0.01..5.0`)
  - `suggestProfileForDeviceName(name: String?): InclineScaleProfile?` offers a non-intrusive UI chip when name matches Matrix/Vision/JHT without silently overriding user selection.
- **`FtmsTreadmillParser`**:
  - Strictly decodes **all 13 defined FTMS 1.0.1 §4.4 flags (bits 0–12)** in exact little-endian wire order:
    - Bit 0 clear (`More Data == 0`): Instantaneous Speed — `uint16` × `0.01 km/h` (omitted when bit 0 is set)
    - Bit 1 (`Average Speed`): `uint16` × `0.01 km/h`
    - Bit 2 (`Total Distance`): `uint24` × `1 m`
    - Bit 3 (`Inclination & Ramp Angle`): `sint16` × `0.1%` (`0x7FFF` = unavailable, scaled by `InclineScaleProfile.factor` while keeping `rawInclinePct`), then `sint16` × `0.1°` (`0x7FFF` = unavailable)
    - Bit 4 (`Elevation Gain`): Positive `uint16` × `0.1 m`, then Negative `uint16` × `0.1 m`
    - Bit 5 (`Instantaneous Pace`): **`uint16` (2 bytes)** in whole seconds per 500 m
    - Bit 6 (`Average Pace`): **`uint16` (2 bytes)** in whole seconds per 500 m
    - Bit 7 (`Expended Energy`): Total `uint16` kcal (`0xFFFF` unavailable), Energy/hour `uint16` kcal/h (`0xFFFF` unavailable), Energy/min `uint8` kcal/min (`0xFF` unavailable) — checked independently
    - Bit 8 (`Heart Rate`): `uint8` bpm — filtered as app policy (`1..254`, ignoring `0`/`255`) and exposed strictly as `treadmillGripHrBpm` (diagnostic only, NEVER used as workout/FIT HR)
    - Bit 9 (`Metabolic Equivalent`): **`uint8`** whole METs (no decimal scale in FTMS §4.4)
    - Bit 10 (`Elapsed Time`): `uint16` seconds
    - Bit 11 (`Remaining Time`): `uint16` seconds
    - Bit 12 (`Force on Belt & Power Output`): `sint16` N (`0x7FFF` unavailable), then `sint16` W (`0x7FFF` unavailable)
  - Rejects truncated payloads cleanly (`null`, never throws).
- **`FtmsPacketAssembler`**:
  - Follows FTMS §§4.18–4.19 strictly:
    - While `More Data == 1`: accumulates fragment fields into a pending builder and updates fragment timestamp.
    - When `More Data == 0`: merges any valid pending fragment with the completing packet (which carries Instantaneous Speed) and immediately emits a single `FtmsTreadmillReading`, then resets the builder. Standalone `More Data == 0` packets emit immediately without delay.
    - Stale timeout (e.g. `500 ms`) is used **only** to discard an unfinished `More Data == 1` fragment — never to merge two distinct `More Data == 0` readings.
    - Clears pending state on BLE disconnect or malformed packet.

#### B. `workout/` — Workout Session Integrator
- **`HrZoneConfig`** & **`HrZone`**:
  - Configurable `lt1Bpm` (default `140`) and `lt2Bpm` (default `165`), validated `30 <= lt1Bpm < lt2Bpm <= 230`.
  - `Z1 (< lt1Bpm)`, `Z2 (lt1Bpm until lt2Bpm)`, `Z3 (>= lt2Bpm)`.
- **`WorkoutSessionEngine`**:
  - Explicit state machine: `IDLE -> RECORDING <-> PAUSED -> FINISHED`.
  - **Pause / Resume:**
    - `pause(nowEpochMs)`: emits `TimerEvent(timestampEpochSec, STOP)` positioned after the last active record, freezes timer/distance/elevation/energy integration.
    - `resume(nowEpochMs)`: emits `TimerEvent(timestampEpochSec, START)` before the next active record, resets odometer & energy baselines so belt movement while paused never fabricates workout distance or calories.
  - **Distance & Elevation:**
    - Integrates FTMS `totalDistanceM` via deltas with baseline-on-first-packet, counter-reset detection (`rawDist < prev`), reconnect re-baselining, and jump guard (`<= 50 m/packet`); falls back to `speedMs * dtSec` only if bit 2 is absent.
    - Computes `deltaElev = deltaDistM * (effectiveInclinePct / 100.0)`, updating `currentAltitudeM`, positive `totalAscentM += deltaElev` (when `> 0`), and **positive magnitude** `totalDescentM += -deltaElev` (when `< 0`).
  - **Expended Energy:**
    - Integrates bit 7 `totalEnergyKcal` ignoring `0xFFFF`, with baseline/delta/reset/reconnect protection; falls back to `energyPerMinKcal` (`!= 0xFF`) integration if total energy is absent.
  - **Heart Rate:**
    - Accepts ONLY `onPolarHeartRate(bpm, nowEpochMs)` (`30..240`, 10 s staleness window). Treadmill grip HR never feeds `WorkoutSample.heartRateBpm`.
  - **Laps:**
    - Configurable `autoLapDistanceM: Double?` (default `1000.0`, `null` when off).
    - Auto-lap closes lap with `LapTrigger.DISTANCE` when `lapDistanceM >= autoLapDistanceM`.
    - `triggerManualLap(nowEpochMs)` closes current lap with `LapTrigger.MANUAL` and **resets the 1 km auto-lap distance counter to 0**.
    - `finish(nowEpochMs)` closes the final lap (`LapTrigger.SESSION_END`), ensuring at least 1 valid lap, and emits `TimerEvent(STOP_ALL)`.
  - **v2 Cadence Hook:** `WorkoutSample.cadenceSpm: Double? = null` (half-cadence strides/min written to FIT when present, `0xFF` otherwise).

#### C. `ecg/` — ECG 130 Hz Timestamping, CSV Writer & Validator
- **`EcgTimestampAnchorer`**:
  - Maintains separate `anchorSensorNs` (H10 crystal ns since 2000-01-01) and `anchorUtcNs` (UTC Unix epoch ns) paired with `anchorMonotonicNs` (`elapsedRealtimeNanos`).
  - Because Polar SDK interpolates per-sample timestamps inside a frame relative to the frame's last sample, initial anchoring pairs the **last sample** of the first valid batch against `(wallClockUtcNs, monotonicNs)` and computes every sample in the batch as `anchorUtcNs + (sampleSensorNs - anchorSensorNs)`.
  - On subsequent batches, compares sensor elapsed time against monotonic elapsed time to detect sensor clock resets, reconnects, or significant drift (> 2 s), re-anchoring cleanly while **preserving real physical dropout gaps** and enforcing strict monotonicity (`unixNs >= lastEmittedUnixNs + 1L`).
  - Exposes `lastGapNs` and `clockResetCount` for session metadata and rotation continuity checks.
- **`EcgCsvWriter`** (streaming, crash-resilient, continuity-safe):
  - Exact header: `UNIX Timestamp,ECG,HR,RR,Marker\n` (UTF-8, no BOM, LF `\n`).
  - Formatting strictly in `Locale.US`:
    - `ECG`: `voltageUv / 1000.0` in mV (finite decimal).
    - `HR`: integer bpm when `> 0` on the first ECG sample after an HR packet.
    - `RR`: finite positive ms (`> 0`). Converts `PolarHrSample.rrs` raw 1/1024 s ticks once (`rr * 1000.0 / 1024.0`, formatted `%.2f`), falling back to `rrsMs` only if `rrs` is empty. Multiple RRs in one 1 Hz packet drain sequentially onto adjacent ECG placement rows (preserving exact ordering; documented as placement rows).
    - `Marker`: RFC 4180 escaped (CR/LF normalized to spaces, embedded `"` doubled, quoted when containing `,` or `"`); marker's exact tap UTC timestamp is also recorded in private `session.json`. Any trailing unmatched RR or marker events when ECG stops before draining are preserved in private `session.json`.
  - **Continuity-Safe Multi-Part Rotation:**
    - Naming: `<sessionPrefix>-1.csv`, `<sessionPrefix>-2.csv`, ... (tested through `-10.csv` numeric ordering).
    - Checks exact UTF-8 encoded byte length (including header and next row) **before** writing; rotates before reaching `maxPartBytes` (default `64_000_000`, well under `128_000_000` bytes).
    - If a real BLE dropout gap `> 10 s` occurs right at a rotation boundary, starts a **new continuity group** (`<sessionPrefix>_g2-1.csv`) so consecutively numbered parts within any group always satisfy `(0, 10]` s continuity!
    - Tracks session bounds (`<= 7_000_000` samples, `<= 14 h`).
- **`EcgCsvValidator`**:
  - Validates UTF-8, exact header, strictly increasing `int64` timestamps, finite ECG mV, positive finite HR/RR, RFC 4180 markers, part size `<= 128 MB`, and `(0, 10]` s continuity across numbered parts.

#### D. `fit/` — Standard Garmin FIT 2.0 Activity Writer & Reader
- **`FitActivityWriter`**:
  - Protocol `2.0`, Profile `21.126`, 14-byte header (`headerCrc` over bytes `0..11`, little-endian) + payload + trailing 2-byte file CRC-16 (computed over complete 14-byte header + payload, seeded with `0`).
  - Explicit epoch conversion: `fitDateTime = max(0L, unixSeconds - 631065600L)`.
  - Exact FIT base types & invalid sentinels: `ENUM (0x00, 0xFF)`, `UINT8 (0x02, 0xFF)`, `SINT16 (0x83, 0x7FFF)`, `UINT16 (0x84, 0xFFFF)`, `UINT32 (0x86, 0xFFFFFFFF)`, `UINT32Z (0x8C, 0x00000000)`.
  - Messages in standard chronological order:
    1. `file_id` (global `0`): `type=4`, `manufacturer=255`, `product=1`, `serial_number=1` (`UINT32Z`), `time_created`.
    2. Interleaved `event` (global `21`, `event=0` timer: `0=start` before first active record, `1=stop` after last record before pause, `0=start` before resumed record, `4=stop_all` at end) and `record` (global `20`, 1 Hz, non-decreasing timestamps):
       - `timestamp (253)`, `distance (5, m×100)`, `enhanced_speed (73, m/s×1000)`, `enhanced_altitude (78, round((m+500)×5))`, `grade (9, SINT16 0x83, scale 100, clamped -32768..32766)`, `heart_rate (3, UINT8, H10 only)`, `cadence (4, UINT8, strides/min half-cadence or 0xFF)`.
    3. `lap` (global `19`, 0-based `message_index`): `message_index (254)`, `timestamp (253)`, `start_time (2)`, `total_elapsed_time (7, ms)`, `total_timer_time (8, ms)`, `total_distance (9, cm)`, `total_calories (11, UINT16 kcal)`, `avg_heart_rate (15)`, `max_heart_rate (16)`, `total_ascent (21, UINT16 m)`, `total_descent (22, UINT16 positive m)`, `lap_trigger (24: 0=manual, 2=distance, 7=session_end)`, `sport (25=1)`, `sub_sport (39=1)`, `enhanced_avg_speed (110)`, `enhanced_max_speed (111)`.
    4. `session` (global `18`): `timestamp`, `start_time`, `sport=1 (running)`, `sub_sport=1 (treadmill)`, `total_elapsed_time`, `total_timer_time`, `total_distance`, `total_calories (11)`, `avg_heart_rate (16)`, `max_heart_rate (17)`, `total_ascent (22)`, `total_descent (23, positive m)`, `first_lap_index (25=0)`, `num_laps (26=laps.size)`, `enhanced_avg_speed (124)`, `enhanced_max_speed (125)`.
    5. `activity` (global `34`): `timestamp`, `total_timer_time`, `num_sessions=1`, `type=0`, `event=26`, `event_type=1`.
- **`FitSummaryReader`**:
  - Independently validates header CRC-16 and file CRC-16, decodes definitions/messages, and returns structured `ParsedFitSummary` for unit tests and local history verification.

#### E. `export/` — Durable Export State Machine
- Tracks `ECG_CSV` and `WORKOUT_FIT` artifacts independently (`LOCAL_ONLY -> EXPORTING -> EXPORTED | FAILED`), persisting `destinationTreeUri`, `exportedDocumentUri`, `expectedFileName`, `sha256Hex`, `attempts`, and `lastError`.
- Deterministic crash-recovery transition (`EXPORTING -> FAILED` with preserved `exportedDocumentUri` so retry reconciles/overwrites the existing document instead of creating duplicates).

---

### 3.2 `:app` (Android — `org.opentreadecg.app`)

#### A. Dual-BLE, Service Lifecycle & Single-Writer Concurrency (`service/`, `ble/`)
- **`RecordingForegroundService`**:
  - Started from visible Activity after verifying required BLE permissions (`BLUETOOTH_SCAN` `neverForLocation`, `BLUETOOTH_CONNECT`); `POST_NOTIFICATIONS` requested gracefully (denial still permits recording while posting the mandatory foreground-service notification).
  - Declares `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `WAKE_LOCK`; promotes immediately with `ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE` before BLE discovery/streaming; acquires `PARTIAL_WAKE_LOCK` and releases it on every exit (`onDestroy` / error path).
  - **Single-Writer Recording Actor:** All mutating inputs (`EcgBatch`, `HrPacket`, `FtmsReading`, `Tick1Hz`, `AddMarker`, `Pause`, `Resume`, `ManualLap`, `Finish`) flow through a single serialized coroutine channel (`Channel.UNLIMITED` processed sequentially on a dedicated IO/default actor) so no late BLE callback can interleave or append after finalization!
  - **`PolarH10Controller`** (Polar BLE SDK `9.0.0`):
    - Initializes `PolarBleApiDefaultImpl` with `FEATURE_HR`, `FEATURE_POLAR_ONLINE_STREAMING`, `FEATURE_BATTERY_INFO`, `FEATURE_DEVICE_INFO`.
    - Awaits feature readiness (`bleSdkFeatureReady`) per connection, calls `requestStreamSettings(deviceId, PolarDeviceDataType.ECG)`, and collects ECG (`startEcgStreaming`) and HR (`startHrStreaming`) `Flow`s concurrently in connection-scoped coroutines (automatically cancelled & re-collected on reconnect).
    - Tracks battery %, skin contact status (`contactStatus` / `contactStatusSupported`), stream freshness watchdog, and feeds the synchronized `EcgRingBuffer`.
    - Includes an explicit `H10AccStreamPort` interface (disabled in v1) for future v2 cadence/posture support.
  - **`FtmsBleController`** (read-only GATT `0x1826` / `0x2ACD`):
    - Serializes GATT operations per connection (`discoverServices` -> `setCharacteristicNotification` -> `writeDescriptor(CCCD)` -> await `onDescriptorWrite`).
    - Tags every GATT session with a monotonic `connectionGeneration` so late callbacks from closed/obsolete `BluetoothGatt` instances are ignored; closes obsolete instances deterministically; bounded exponential backoff on disconnect / GATT 133.
    - Passes raw payloads into `FtmsPacketAssembler` + `FtmsTreadmillParser` with the treadmill's saved `InclineScaleProfile`.

#### B. Crash-Resilient Storage, SAF Export & Strict `FileProvider` (`data/`)
- **Directory Isolation (Defense-in-Depth):**
  - `filesDir/artifacts/<sessionId>/` — **only finalized, shareable `.csv` and `.fit` files** (exposed via `FileProvider`).
  - `filesDir/sessions/<sessionId>/` — private internal `session.json`, active in-progress CSV/FIT `.tmp` files, and `workout_journal.jsonl` (NOT exposed via `FileProvider`).
  - `filesDir/diagnostics/` — optional private `.jsonl` diagnostic logs (off by default, NEVER written to SAF folders, shared only via explicit Settings action with MIME `application/octet-stream`).
- **Crash Durability & Recovery:**
  - Active ECG CSV flushes buffered lines regularly and runs `fd.sync()` every 10 s (and on rotation/marker/finish), persisting the last complete CSV byte offset in `session.json`; startup recovery truncates any torn trailing line beyond the last complete newline and finalizes clean artifacts into `filesDir/artifacts/<sessionId>/`.
  - Workout journal (`workout_journal.jsonl`) appends every 1 Hz sample AND every state transition (`START`, `PAUSE`, `RESUME`, `LAP`, `MARKER`) with `fd.sync()` on every state transition (and every 10 s for ticks) so crash recovery rebuilds the exact `.FIT` file without losing pauses or laps.
  - Finalization writes `.tmp` -> `fd.sync()` -> atomic `Files.move(..., ATOMIC_MOVE, REPLACE_EXISTING)` (checked for success) -> `fsync` on parent directory before updating `session.json` and advertising the artifact.
- **Idempotent Dual-Folder SAF Export (`SafExporter`):**
  - Two independent persisted SAF tree URIs: `ecgSafTreeUri` (`.csv` only, `text/csv`) and `fitSafTreeUri` (`.fit` only, `application/octet-stream`).
  - Serialized per `(artifactId, destinationTreeUri)`.
  - Before creating a new document, checks persisted `exportedDocumentUri` or searches the tree for an exact `fileName` match to avoid duplicate `prefix-1 (1).csv` suffixes on retry.
  - Persists newly created `documentUri` immediately before writing bytes.
  - Writes with `"wt"` mode, closes, then **reopens the destination URI** to verify **SHA-256 == local artifact SHA-256** and **actual `DISPLAY_NAME == expectedFileName`** before marking `EXPORTED`. Revoked grants or name conflicts transition cleanly to `FAILED` with clear UI messaging while preserving the local private file.
- **Restricted `FileProvider` Sharing:**
  - Only `filesDir/artifacts/` (for finalized `.csv`/`.fit` allowlisted per session) and explicit diagnostic export action grant single-URI `FLAG_GRANT_READ_URI_PERMISSION`.

#### C. Jetpack Compose Material 3 UI (`ui/`)
- **Zero-Allocation 60 fps ECG Canvas (`EcgWaveformCanvas`):**
  - `EcgRingBuffer` (`FloatArray`, 780 samples = 6 s at 130 Hz) guarded by a short lock; UI copies the visible window into a **preallocated UI `FloatArray`** (< 1 µs), releases the lock, and draws using a reused `Path` / direct segments with zero per-frame allocations.
  - Driven by Compose's `withFrameNanos` frame clock while visible & recording (decoupled from 1 Hz workout metrics updates).
- **Theme & Keep-Screen-On:**
  - High-contrast Dark ColorScheme enforced on Active Recording screen; System Light/Dark on Home, History, Summary, Settings.
  - `FLAG_KEEP_SCREEN_ON` active only while `RecordingScreen` is composed and recording is running; clears when user leaves/minimizes while `RecordingForegroundService` continues recording.
- **Screens:** Home/Mode & Device Setup (clean, professional Material 3 layout, tabular numerals `tnum` on all live metrics, zero jargon), BLE Scan Sheet (Polar + FTMS with incline profile badge/suggestion), Active Recording Dashboard (treadmill metrics + swipeable/expandable ECG + HR Zones + Laps + Quick Markers + Pause/Resume + Confirmed Finish; H10-Only mode optimized for calm on-demand HRV & ECG recording with HR, RR, contact status, timer, and quick posture markers — **no built-in HRV analyzer in v1**), Post-Session Summary & Local History (guided Auto-Export status/retry + prominent 1-tap Share to Google Drive / Dropbox via `FileProvider`), Settings & About (LT1/LT2, Auto-Lap 1 km, per-treadmill incline profiles, Export & Cloud Sync card with dual SAF pickers + Auto-Export on finish + Drive/Dropbox sync guidance, native Android 13+ language switcher, private `.jsonl` diagnostics toggle, non-medical disclaimer & full bundled Apache-2.0 / `NOTICE` / `Polar_SDK_License.txt` viewer).

---

## 4. Phased Delivery & Multi-Model Verification

| Phase | Scope | Owner / Delegate | Independent Review |
|---|---|---|---|
| **Phase 0 (Done)** | Workspace renamed to `opentreadecg-android`, Git init, `AGENTS.md`, Architecture Plan | Orchestrator (`Gemini 4 Neon High`) | Reviewed by Codex (`gpt-6.2-astra`, high) — all 8 blockers & 4 improvements integrated |
| **Phase 1: Bootstrap & Toolchain** | Install `platforms;android-35` & `build-tools;35.0.0`, Gradle 8.9 wrapper, root/module build files (Kotlin `2.2.20`, verified AGP + Polar SDK `9.0.0` resolution), `LICENSE`, `NOTICE`, `.gitignore`, GitHub Actions CI | Orchestrator | — |
| **Phase 2: Pure JVM `:core`** | FTMS parser (bits 0–12) & `More Data` assembler, `WorkoutSessionEngine`, `EcgTimestampAnchorer` + `EcgCsvWriter` + `EcgCsvValidator`, `FitActivityWriter` + `FitSummaryReader`, `ExportStateMachine`, `ContractFixtureCli`, comprehensive JUnit 5 suite | `codex` (`gpt-6.2-astra`, `reasoningEffort: "high"`) in worktree | Orchestrator runs `:core:test`; `claudeAgent` (`claude-opus-5-5`) independently reviews `:core` protocol/CSV/FIT diffs |
| **Phase 3: Android BLE, Service & Storage** | `PolarH10Controller` (SDK 9.0.0 Flow), `FtmsBleController` (serialized read-only GATT), `RecordingForegroundService` (single-writer actor), durable journal/recovery, idempotent dual-SAF exporter with SHA-256 verification, strict `FileProvider`, private `.jsonl` logger, unit tests | `claudeAgent` (`claude-opus-5-5`) in worktree | `codex` (`gpt-6.2-astra`, `reasoningEffort: "high"`) independently reviews BLE concurrency, service lifecycle & file durability |
| **Phase 4: Jetpack Compose Material 3 UI & i18n** | High-contrast dark Recording dashboard, 60 fps `withFrameNanos` `EcgWaveformCanvas`, Home/Scan/Summary/History/Settings/Licenses screens, full EN + PT-BR strings, `LocaleManager` switcher, `allowBackup="false"` & data extraction rules, adaptive icon | `claudeAgent` (`claude-sonnet-5-5` / `claude-opus-5-5`) in worktree | Orchestrator builds & verifies; `codex` (`gpt-6.2-sol`, `reasoningEffort: "high"`) reviews UI wiring, Canvas lock/allocation safety & i18n |
| **Phase 5: Contracts, Cross-Validation & APK** | `scripts/verify_contracts.py` (`fitdecode` + CSV checks), CI check, read-only local cross-validation in `/tmp` against downstream ECG & FIT normalizers, hygiene grep audit, debug APK build signed with external `~/.local/share/opentreadecg/debug.jks` (`0600`), polished `README.md` | Orchestrator | Final cross-model hygiene & diff check before handing APK path and offering Drive upload |
