# OpenTreadECG

Offline-first, open-source native Android application (Kotlin + Jetpack Compose Material 3) for recording **130 Hz ECG + HR/RR intervals** from a Polar H10 chest strap and **Bluetooth SIG FTMS treadmill telemetry** (`0x1826` / `0x2ACD`) simultaneously, exporting open, standardized **CSV** and **Garmin Activity `.FIT`** files with zero cloud lock-in or telemetry.

> **Non-Medical Software Notice**
> OpenTreadECG is intended solely for personal workout logging and research. It is **not** a medical device and must never be used for clinical diagnosis, patient monitoring, or life-critical decisions.

---

## Recording Modes

1. **H10 Only (ECG & On-Demand HRV):** Streams 130 Hz ECG (µV → mV) and 1 Hz HR/RR intervals with a live 60 fps sweeping ECG waveform, skin-contact & battery status, and one-tap posture/protocol markers (`Supine`, `Standing`, `Effort Start`, `Effort End`, or custom text). Designed for clean, distraction-free on-demand HRV and ECG capture (analysis is left to your preferred offline tools).
2. **H10 + Treadmill (Dual BLE):** Simultaneously records Polar H10 ECG/HR/RR and read-only FTMS treadmill speed, distance, real incline, elevation gain/loss, and calories — exporting both open ECG/RR CSV and a standard `.FIT` running-treadmill activity file. Polar H10 heart rate is never overwritten by treadmill grip HR.
3. **Treadmill Only (FTMS):** Records treadmill workouts without a chest strap and exports standard `.FIT` files.

---

## Key Features

- **100% Local & Offline-First:** Zero analytics, zero accounts, zero mandatory cloud services, and `android:allowBackup="false"` with full data-extraction exclusions so physiological recordings never leave your control automatically.
- **Easy Cloud & Folder Sync (Google Drive, Dropbox, Local):**
  - Configure two independent Android Storage Access Framework (SAF) folders — one for **ECG CSV** files and one for **`.FIT`** workouts — with optional **Auto-Export on Finish** and post-write SHA-256 + filename verification.
  - Point those folders to any local directory synced by **DriveSync / Autosync / FolderSync / Syncthing** for automatic Google Drive or Dropbox backup, or use **1-tap Share** directly from the Summary and History screens via a restricted `FileProvider`.
- **Full Bluetooth SIG FTMS `0x2ACD` Support & Incline Calibration:**
  - Read-only GATT client decoding flags bits 0–12, multi-packet `More Data` assembly, odometer delta/reset/reconnect protection, and calorie sentinel handling.
  - Saved per-treadmill incline scale profiles: **Standard 1:1** (default), **Matrix / Vision 15% (`× 0.15`)**, and **Custom** scale factor.
- **Resilient Background Recording:**
  - `ForegroundService` (`connectedDevice`) with `PARTIAL_WAKE_LOCK`, single-writer recording actor, periodic `fsync` checkpoints, append-only workout journal, and automatic crash recovery on next app launch.
  - High-contrast dark recording dashboard with `FLAG_KEEP_SCREEN_ON` while visible, tabular numerals (`tnum`), pause/resume, configurable 1 km auto-lap + manual lap (resetting the auto-lap counter), and customizable HR zones (`Z1 < LT1`, `Z2 LT1–LT2`, `Z3 >= LT2`).
- **Internationalization:** Full English (`values/`) and Brazilian Portuguese (`values-pt-rBR/`) UI with native Android 13+ in-app language selection (`LocaleManager`).

---

## Export Formats

### ECG / RR CSV
- **Header:** `UNIX Timestamp,ECG,HR,RR,Marker` (UTF-8, LF line endings, `Locale.US` decimal point `.`)
- **Columns:** strictly increasing `int64` UTC nanoseconds, ECG in `mV`, positive finite HR (`bpm`), positive finite RR (`ms`, derived from raw 1/1024 s ticks with `rrsMs` fallback), and RFC 4180 escaped markers.
- **Safe Rotation:** Automatically rotates numbered parts (`<prefix>-1.csv`, `<prefix>-2.csv`, ...) well below the 128 MB ceiling while preserving `(0, 10]` s inter-part continuity (starting a new continuity group `<prefix>_g2-1.csv` if a > 10 s BLE dropout occurs at a boundary).

### Garmin Activity `.FIT` (Protocol 2.0, Profile 21.126)
- Standard header & file CRC-16 verified binary file with `file_id` (`activity`), chronologically interleaved `event` (`timer`: `start`/`stop`/`stop_all`), 1 Hz `record` (`distance`, `enhanced_speed`, `enhanced_altitude`, `grade` scale 100, `heart_rate` from H10 only), multiple `lap` messages (`manual`, `distance`, `session_end`), `session` (`sport=running`, `sub_sport=treadmill`, `total_ascent`, positive `total_descent`, `total_calories`), and `activity`.

---

## Architecture

```text
opentreadecg-android/
├── core/                 # Pure JVM Kotlin library (no Android dependencies, JUnit 5)
│   ├── ftms/             # FTMS 0x2ACD parser (bits 0–12), More Data assembler, incline profiles
│   ├── workout/          # WorkoutSessionEngine, SessionClock, HR zones, journal replay
│   ├── ecg/              # EcgTimestampAnchorer, streaming EcgCsvWriter, EcgCsvValidator
│   ├── fit/              # FitActivityWriter (FIT 2.0), FitSummaryReader (strict CRC-16)
│   ├── export/           # Durable ExportStateMachine & SHA-256 verification
│   └── cli/              # Synthetic contract fixture generator
├── app/                  # Native Android app (minSdk 33, compileSdk 35, targetSdk 35)
│   ├── ble/              # PolarH10Controller (Polar BLE SDK 9.0.0) & read-only FtmsBleController
│   ├── service/          # RecordingForegroundService (connectedDevice) & RecordingEngineActor
│   ├── data/             # Atomic SessionRepository, crash salvage, SafExporter, FileProvider
│   └── ui/               # Jetpack Compose Material 3 screens & 60 fps zero-alloc ECG Canvas
└── scripts/
    └── verify_contracts.py  # Automated synthetic CSV + FIT (fitdecode) contract verification
```

---

## Building & Verifying

### Requirements
- JDK 21
- Android SDK (`platforms;android-35`, `build-tools;35.0.0`)
- Python 3 + `fitdecode` (for contract verification)

### Commands
```bash
# Run pure JVM :core tests (JUnit 5)
./gradlew :core:test

# Run Android unit tests, Lint, and build Debug APK
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug

# Generate and verify 100% synthetic ECG CSV and FIT contracts
python3 scripts/verify_contracts.py
```

### Optional Local Debug Signing
To keep a stable debug signing certificate across local builds without committing keystores to Git, create an external keystore at `~/.local/share/opentreadecg/debug.jks` (`chmod 600`) or point `OPENTREADECG_SIGNING_PROPS` to an external `signing.properties` file. If absent, Gradle falls back automatically to the default Android debug keystore.

---

## License & Third-Party Notices

- Source code in this repository is licensed under the **Apache License, Version 2.0** — see [LICENSE](LICENSE) and [NOTICE](NOTICE).
- This application depends on the official **Polar BLE SDK for Android** (`com.github.polarofficial:polar-ble-sdk`), Copyright © Polar Electro Oy, governed by Polar Electro's Software Development Kit Limited License Agreement (`Polar_SDK_License.txt`, bundled in `app/src/main/assets/licenses/`). OpenTreadECG is an independent project and is not affiliated with, endorsed by, or sponsored by Polar Electro Oy.
