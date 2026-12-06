#!/usr/bin/env python3
"""Contract verification for synthetic OpenTreadECG ECG CSV and Garmin FIT outputs.

Generates 100% synthetic fixtures via `:core:generateContractFixtures` and verifies:
1. ECG CSV multi-part files (`UNIX Timestamp,ECG,HR,RR,Marker`, strictly increasing int64 UTC ns,
   finite mV, positive finite HR/RR, RFC 4180 markers, <= 128 MB per part, (0, 10] s continuity).
2. Garmin FIT 2.0 Activity file via `fitdecode` with strict CRC and error checking
   (`sport=running`, `sub_sport=treadmill`, `grade` scale 100, timer stop/start pauses,
   multi-lap triggers, positive ascent & descent, Polar HR, calories, and valid UTC timestamps).
"""

import csv
import math
import re
import subprocess
import sys
import tempfile
from datetime import datetime, timezone
from pathlib import Path

try:
    import fitdecode
except ImportError:
    print("ERROR: fitdecode is required (`pip install fitdecode`).", file=sys.stderr)
    sys.exit(1)

REPO_ROOT = Path(__file__).resolve().parent.parent
EXPECTED_HEADER = "UNIX Timestamp,ECG,HR,RR,Marker"
MAX_PART_BYTES = 128_000_000
NS_PER_SEC = 1_000_000_000
PART_RE = re.compile(r"^(.*)-([0-9]+)\.csv$")


def verify_ecg_csv_parts(part_files: list[Path]) -> None:
    if len(part_files) < 2:
        raise AssertionError(f"Expected >= 2 ECG CSV parts, found {len(part_files)}")

    ordered = sorted(part_files, key=lambda p: int(PART_RE.match(p.name).group(2)))
    prev_part_last_ns = None
    total_samples = 0
    rr_count = 0
    markers = []

    for idx, path in enumerate(ordered, start=1):
        match = PART_RE.match(path.name)
        if not match or int(match.group(2)) != idx:
            raise AssertionError(f"Unexpected part sequence: {path.name}")
        size = path.stat().st_size
        if size <= 0 or size > MAX_PART_BYTES:
            raise AssertionError(f"Part {path.name} size out of range: {size}")
        raw = path.read_bytes()
        if raw.startswith(b"\xef\xbb\xbf"):
            raise AssertionError(f"Unexpected UTF-8 BOM in {path.name}")
        if not raw.endswith(b"\n"):
            raise AssertionError(f"Missing trailing LF in {path.name}")

        lines = raw.decode("utf-8").splitlines()
        if not lines or lines[0] != EXPECTED_HEADER:
            raise AssertionError(f"Invalid header in {path.name}: {lines[:1]}")

        first_ns = None
        last_ns = None
        for row_idx, fields in enumerate(csv.reader(lines[1:], strict=True), start=2):
            if len(fields) != 5:
                raise AssertionError(f"{path.name}:{row_idx}: expected 5 columns, got {len(fields)}")
            ts = int(fields[0])
            if not (-(1 << 63) <= ts < (1 << 63)):
                raise AssertionError(f"{path.name}:{row_idx}: timestamp out of int64 range")
            if last_ns is not None and ts <= last_ns:
                raise AssertionError(f"{path.name}:{row_idx}: non-increasing timestamp {ts} <= {last_ns}")
            ecg = float(fields[1])
            if not math.isfinite(ecg):
                raise AssertionError(f"{path.name}:{row_idx}: non-finite ECG {ecg}")
            if fields[2]:
                hr = float(fields[2])
                if not math.isfinite(hr) or hr <= 0:
                    raise AssertionError(f"{path.name}:{row_idx}: invalid HR {fields[2]}")
            if fields[3]:
                rr = float(fields[3])
                if not math.isfinite(rr) or rr <= 0:
                    raise AssertionError(f"{path.name}:{row_idx}: invalid RR {fields[3]}")
                rr_count += 1
            if fields[4]:
                markers.append(fields[4])
            if first_ns is None:
                first_ns = ts
            last_ns = ts
            total_samples += 1

        if first_ns is None or last_ns is None:
            raise AssertionError(f"Empty data in {path.name}")
        if prev_part_last_ns is not None:
            gap_ns = first_ns - prev_part_last_ns
            if not (0 < gap_ns <= 10 * NS_PER_SEC):
                raise AssertionError(f"Continuity gap violation before {path.name}: {gap_ns} ns")
        prev_part_last_ns = last_ns

    if total_samples < 3900:
        raise AssertionError(f"Expected >= 30 s of 130 Hz ECG samples, got {total_samples}")
    if rr_count < 20:
        raise AssertionError(f"Expected >= 20 RR intervals, got {rr_count}")
    for expected_marker in ("supine", "standing", "effort_start", "effort_end", "rest, seated"):
        if expected_marker not in markers:
            raise AssertionError(f"Missing expected marker {expected_marker!r} in {markers}")

    print(
        f"ECG CSV OK: {len(ordered)} parts, {total_samples} samples, "
        f"{rr_count} RR intervals, {len(markers)} markers"
    )


def verify_fit_activity(fit_path: Path) -> None:
    if not fit_path.is_file():
        raise AssertionError(f"Missing FIT fixture: {fit_path}")

    file_types = []
    timer_events = []
    records = []
    laps = []
    sessions = []
    activities = []

    with fitdecode.FitReader(
        fit_path,
        check_crc=fitdecode.CrcCheck.RAISE,
        error_handling=fitdecode.ErrorHandling.RAISE,
    ) as reader:
        for frame in reader:
            if frame.frame_type != fitdecode.FIT_FRAME_DATA:
                continue
            if frame.name == "file_id":
                file_types.append(frame.get_value("type"))
            elif frame.name == "event":
                timer_events.append((frame.get_value("event"), frame.get_value("event_type"), frame.get_value("timestamp")))
            elif frame.name == "record":
                records.append(frame)
            elif frame.name == "lap":
                laps.append(frame)
            elif frame.name == "session":
                sessions.append(frame)
            elif frame.name == "activity":
                activities.append(frame)

    assert file_types == ["activity"], f"Unexpected file_id type: {file_types}"
    assert len(sessions) == 1, f"Expected 1 session, got {len(sessions)}"
    assert len(activities) == 1, f"Expected 1 activity, got {len(activities)}"
    assert len(laps) >= 3, f"Expected >= 3 laps (auto + manual + end), got {len(laps)}"
    assert len(records) >= 100, f"Expected >= 100 1 Hz records, got {len(records)}"

    session = sessions[0]
    assert session.get_value("sport") == "running"
    assert session.get_value("sub_sport") == "treadmill"
    assert session.get_value("first_lap_index") == 0
    assert session.get_value("num_laps") == len(laps)

    start_time = session.get_value("start_time")
    assert isinstance(start_time, datetime), f"Invalid start_time: {start_time!r}"
    assert start_time.astimezone(timezone.utc).year == 2026, f"Unexpected year: {start_time}"
    assert session.get_value("total_distance") >= 2000.0
    assert session.get_value("total_ascent") > 0
    assert session.get_value("total_descent") > 0
    assert session.get_value("total_calories") > 0
    assert session.get_value("avg_heart_rate") is not None

    event_types = [ev_type for ev, ev_type, _ in timer_events if ev == "timer"]
    assert "start" in event_types and "stop" in event_types and "stop_all" in event_types, event_types

    grades = [r.get_value("grade") for r in records if r.has_field("grade") and r.get_value("grade") is not None]
    assert any(g > 0 for g in grades) and any(g < 0 for g in grades), "Expected positive and negative grades"

    prev_ts = None
    for r in records:
        ts = r.get_value("timestamp")
        if prev_ts is not None and ts < prev_ts:
            raise AssertionError(f"Regressive FIT record timestamp: {ts} < {prev_ts}")
        prev_ts = ts

    print(
        f"FIT OK: {len(records)} records, {len(laps)} laps, "
        f"distance={session.get_value('total_distance'):.1f} m, "
        f"ascent={session.get_value('total_ascent')} m, descent={session.get_value('total_descent')} m, "
        f"calories={session.get_value('total_calories')} kcal"
    )


def main() -> None:
    with tempfile.TemporaryDirectory(prefix="opentreadecg-contracts-") as tmp:
        cmd = [
            str(REPO_ROOT / "gradlew"),
            ":core:generateContractFixtures",
            f"-PfixtureOutDir={tmp}",
            "--quiet",
        ]
        subprocess.run(cmd, cwd=REPO_ROOT, check=True)
        out_dir = Path(tmp)
        verify_ecg_csv_parts(list(out_dir.glob("synthetic_ecg-*.csv")))
        verify_fit_activity(out_dir / "synthetic_workout.fit")
        print("All synthetic contracts verified successfully.")


if __name__ == "__main__":
    main()
