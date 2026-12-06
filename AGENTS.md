# OpenTreadECG — Project Guide (`AGENTS.md`)

## Mission
OpenTreadECG (`org.opentreadecg.app`) is an offline-first, open-source native Android application (Kotlin + Jetpack Compose Material 3) for recording:
1. **Polar H10 Only:** 130 Hz ECG + 1 Hz HR/RR intervals with timestamped protocol markers, exported as open CSV (`UNIX Timestamp,ECG,HR,RR,Marker`).
2. **Polar H10 + FTMS Treadmill:** Dual simultaneous BLE recording combining H10 ECG/HR/RR with read-only Bluetooth SIG FTMS (`0x1826` / `0x2ACD`) treadmill telemetry, exporting both ECG/RR CSV and standard Garmin Activity `.FIT` files.
3. **FTMS Treadmill Only:** Treadmill workout recording exported as `.FIT`.

> **Non-Medical Software Notice:** OpenTreadECG is intended solely for personal workout logging and research. It is **not** a medical device and must never be presented as a clinical diagnostic tool.

## Repository Hygiene & Open-Source Rules
- **No personal data or private paths:** Never commit personal names, private filesystem paths, real physiological recordings, tokens, or keystores. All test fixtures must be 100% synthetic.
- **Signing keystores stay outside Git:** Local debug/release keystores live outside the repository (e.g., `~/.local/share/opentreadecg/debug.jks`, permissions `0600`). Never commit `.jks`, `.keystore`, or `keystore.properties`.
- **Zero telemetry / zero cloud lock-in:** All recording, storage, and export operations are 100% local and offline-first. No analytics SDKs, no Health Connect / Samsung Health writes in v1.
- **License & Polar SDK Compliance:**
  - Repository source code is licensed under **Apache-2.0** (`LICENSE` + `NOTICE`).
  - `com.github.polarofficial:polar-ble-sdk` is a separate third-party dependency governed by Polar Electro's `Polar_SDK_License.txt`. Preserve copyright notices in `NOTICE` and the in-app Licenses screen, and never use "Polar" or Polar product names as the app's brand or trademark.
- **Internationalization from day one:** Every user-visible string must live in `res/values/strings.xml` (English default) and `res/values-pt-rBR/strings.xml` (Brazilian Portuguese). Never hardcode UI text.

## Module Boundaries
- `:core` — Pure JVM Kotlin library (no Android SDK imports). Contains:
  - FTMS `0x2ACD` binary parser (bits 0–12, multi-packet `More Data` assembly, incline scale profiles).
  - Workout session integrator (distance delta/baseline/reset, elevation, energy, pauses, auto/manual laps, HR zones).
  - ECG timestamp anchorer & streaming CSV writer/validator (strictly increasing int64 UTC ns, mV, positive finite HR/RR, RFC 4180 markers, safe multi-part rotation `<= 128 MB`, `(0, 10]` s continuity).
  - Standard FIT Activity binary writer (`file_id`, `event`, `record` 1 Hz with `grade` scale 100, multiple `lap`, `session`, `activity`) and `FitSummaryReader` with strict CRC-16 verification.
  - Durable export state machine and synthetic fixture CLI for contract verification.
- `:app` — Android app (`minSdk 33`, `compileSdk 35`, `targetSdk 35`, JDK 21). Contains:
  - `RecordingForegroundService` (`connectedDevice`) owning BLE controllers, engines, and atomic file persistence.
  - Dual-BLE controllers (`PolarH10Controller` via Polar BLE SDK 9.0.0; `FtmsBleController` read-only GATT).
  - Atomic private storage (`filesDir/sessions/` internal journals, `filesDir/artifacts/` finalized shareable files), `allowBackup="false"` + data extraction exclusions, two independent SAF export folders (CSV vs `.FIT`) with SHA-256 verification, restricted `FileProvider`, and private optional `.jsonl` diagnostic logs (never written into SAF folders).
  - Jetpack Compose Material 3 UI with zero-allocation 60 fps `Canvas` ECG waveform renderer (`withFrameNanos` + lock-copied preallocated `FloatArray`) and high-contrast dark mode on the active recording screen.

## Quality & Verification Standards
- Format all numeric CSV/FIT text fields using `Locale.US` so decimal separators are always `.`.
- Never allow treadmill grip HR (FTMS bit 8) to overwrite Polar H10 heart rate in workouts or `.FIT` files.
- Never allocate per-frame objects inside the 60 fps Compose ECG `Canvas` draw path; use a primitive `FloatArray` ring buffer.
- Every change must pass:
  - `./gradlew :core:test` (JUnit 5)
  - `./gradlew :app:testDebugUnitTest :app:assembleDebug`
  - `python3 scripts/verify_contracts.py` (validates synthetic CSV + `.FIT` output via `fitdecode` and schema checks)
- Keep commits atomic, focused, and written in clean English or conventional commit style without personal identifiers.
