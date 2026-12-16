#!/usr/bin/env python3
"""
Phase 3 Stage 3A Automated Log Verifier for Create : Bullet Train (`bullet_train`).

Validates:
  - Java <-> Python CSV header exact sync against `Phase3aTelemetryLogger.java` and `ClientVvvfSoundManager.java`
  - Stage 3A physics CSV logs (`run/logs/bullet_train/phase3a/*.csv`, 68 columns):
      `3A-T1` (4M2T vs 2M4T auto-detection, HV bus distribution, 2-feeder BBM 0 bridging, tie-open unit isolation)
      `3A-T2` (`NON_ELECTRIFIED` external-drive coexistence + tilting bogey + 56 b/s hunting & permit override)
      `3A-T4` (`ELECTRIFIED_EMU` with `pantograph == 0` fail-safe: 0 traction, 0 regen, protection/EB active)
      `3A-REG` (real-block 6-car EMU ATO stop error <= 0.20 b + 3-consist pregen 60s p99 MSPT check)
  - Stage 3A VVVF 3D audio CSV logs (`3a_t3_vvvf_run*.csv`, 30 columns):
      `3A-T3` (M-car 3D VVVF/gear/blower vs T-car & NON_ELECTRIFIED strict 0.0 motor/gear/blower, 0.000 ms server overhead)
  - Dedicated Server `latest.log` zero-anomaly verification (`SERVER-LOG`)

Exit codes:
  0 -> PASS
  1 -> FAIL
  2 -> INCONCLUSIVE
"""

from __future__ import annotations

import argparse
import csv
import json
import math
import re
import shutil
import statistics
import sys
import tempfile
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

EXPECTED_STAGE3A_COLUMNS = [
    "obs_tick",
    "apply_tick",
    "cmd_id",
    "cmd_gen",
    "cmd_status",
    "substep_count",
    "substeps_applied",
    "duplicate_substep_count",
    "consist_cars",
    "players_online",
    "unmanned_run",
    "speed_bps",
    "tip_s",
    "tail_s",
    "permit_end_s",
    "d_ready",
    "env_v",
    "all_cars_tier1_covered",
    "sticky_permit_revoked",
    "active_control_layer",
    "applied_traction",
    "applied_brake",
    "effective_decel_bps2",
    "propulsion_mode",
    "total_traction_motors",
    "active_energized_motors",
    "motor_cars",
    "trailer_cars",
    "total_pantographs",
    "virtual_equipment_active",
    "equipment_scan_count",
    "high_bypass_active",
    "external_drive_powered",
    "non_electrified_clamped",
    "circuit_gen",
    "result_gen",
    "result_age_ticks",
    "result_valid",
    "bridging_detected",
    "panto_connected",
    "tie_breaker_closed",
    "hv_energized_units",
    "injected_virtual_nodes",
    "panto1_feeder",
    "panto1_state",
    "panto2_feeder",
    "panto2_state",
    "wire_voltage_v",
    "drawn_power_w",
    "regen_brake_bps2",
    "regen_injected_w",
    "regen_accepted_w",
    "cee_solve_ms",
    "main_thread_wait_ns",
    "solver_latency_ticks",
    "bogey_tier",
    "curve_speed_limit_bps",
    "hunting_speed_cap_bps",
    "effective_speed_limit_bps",
    "tilt_actual_rad",
    "hunting_warning",
    "ato_phase",
    "station_stop_error_b",
    "ato_stopped_at_target",
    "active_consist_count",
    "effective_loaded_chunks",
    "tick_ms",
    "bench_tag",
]

EXPECTED_STAGE3A_VVVF_COLUMNS = [
    "client_tick",
    "sublevel_id",
    "car_role",
    "propulsion_mode",
    "has_traction_motor",
    "unit_energized",
    "sound_profile",
    "speed_bps",
    "traction_ratio",
    "regen_ratio",
    "in_tunnel",
    "phase_tag",
    "motor_layers_instantiated",
    "motor_offset_x",
    "motor_offset_y",
    "motor_offset_z",
    "sound_pos_x",
    "sound_pos_y",
    "sound_pos_z",
    "inverter_mode",
    "inverter_vol",
    "inverter_pitch",
    "gear_vol",
    "gear_pitch",
    "blower_vol",
    "aero_vol",
    "tunnel_vol",
    "disconnect_transient",
    "re_energize_ramp",
    "server_overhead_ms",
]

LOG_ANOMALY_PATTERNS = [
    re.compile(r"Exception\b"),
    re.compile(r"(?:[A-Za-z0-9_]+Error|\bError)\b(?![A-Za-z0-9_]*[=:])"),
    re.compile(r"Caused by:"),
    re.compile(r"FATAL"),
    re.compile(r"Watchdog|ServerHangWatchdog"),
    re.compile(r"Deadlock"),
    re.compile(r"EMERGENCY: Cross-feeder bridging"),
    re.compile(r"\[bullet_train/.*ERROR\]"),
]

LOG_ALLOWLIST_PATTERNS = [
    re.compile(r"Mixin apply failed.*optional", re.IGNORECASE),
    re.compile(r"\[main/WARN\]\s+\[mixin/\]:\s+Error loading class:", re.IGNORECASE),
    re.compile(r"SoundSystem.*OpenAL", re.IGNORECASE),
    re.compile(r"Can't keep up!"),
    re.compile(r"AuthServer|Failed to verify username"),
    re.compile(r"Error executing task on Server.*disconnect", re.IGNORECASE),
]


@dataclass
class GateResult:
    gate: str
    status: str  # PASS, FAIL, INCONCLUSIVE
    reasons: list[str] = field(default_factory=list)
    metrics: dict[str, Any] = field(default_factory=dict)


def parse_bool(val: str) -> bool:
    return val.strip().lower() in ("true", "1", "yes")


def parse_float(val: str, default: float = 0.0) -> float:
    try:
        v = float(val)
        return v if math.isfinite(v) else default
    except (ValueError, TypeError):
        return default


def parse_int(val: str, default: int = 0) -> int:
    try:
        return int(float(val))
    except (ValueError, TypeError):
        return default


def percentile(values: list[float], p: float) -> float:
    if not values:
        return 0.0
    ordered = sorted(values)
    k = (len(ordered) - 1) * (p / 100.0)
    lo = math.floor(k)
    hi = math.ceil(k)
    if lo == hi:
        return ordered[lo]
    return ordered[lo] + (ordered[hi] - ordered[lo]) * (k - lo)


def extract_java_string_constant(java_path: Path, const_name: str) -> list[str]:
    text = java_path.read_text(encoding="utf-8")
    m = re.search(rf"public\s+static\s+final\s+String\s+{re.escape(const_name)}\s*=\s*(.*?);", text, re.DOTALL)
    if not m:
        raise ValueError(f"Constant {const_name} not found in {java_path}")
    literals = re.findall(r'"([^"]*)"', m.group(1))
    joined = "".join(literals)
    return [col.strip() for col in joined.split(",") if col.strip()]


def verify_java_header_sync(repo_root: Path) -> GateResult:
    logger_java = repo_root / "src/main/java/com/example/bullettrain/debug/Phase3aTelemetryLogger.java"
    vvvf_java = repo_root / "src/main/java/com/example/bullettrain/client/sound/ClientVvvfSoundManager.java"
    reasons: list[str] = []
    if not logger_java.exists() or not vvvf_java.exists():
        return GateResult("HEADER-SYNC", "INCONCLUSIVE", ["Java source files not found for header sync check"])
    try:
        java_p3a = extract_java_string_constant(logger_java, "HEADER")
        if java_p3a != EXPECTED_STAGE3A_COLUMNS:
            reasons.append(
                f"Phase3aTelemetryLogger.HEADER mismatch: java={len(java_p3a)} cols vs py={len(EXPECTED_STAGE3A_COLUMNS)} cols"
            )
        java_vvvf = extract_java_string_constant(vvvf_java, "STAGE3A_CSV_HEADER")
        if java_vvvf != EXPECTED_STAGE3A_VVVF_COLUMNS:
            reasons.append(
                f"ClientVvvfSoundManager.STAGE3A_CSV_HEADER mismatch: java={len(java_vvvf)} cols vs py={len(EXPECTED_STAGE3A_VVVF_COLUMNS)} cols"
            )
    except Exception as exc:
        reasons.append(f"Header sync parse error: {exc}")
    status = "PASS" if not reasons else "FAIL"
    return GateResult(
        "HEADER-SYNC",
        status,
        reasons,
        {
            "stage3a_cols": len(EXPECTED_STAGE3A_COLUMNS),
            "vvvf_cols": len(EXPECTED_STAGE3A_VVVF_COLUMNS),
        },
    )


def load_csv_rows(path: Path, expected_cols: list[str]) -> tuple[list[dict[str, str]], list[str]]:
    errors: list[str] = []
    rows: list[dict[str, str]] = []
    with path.open("r", encoding="utf-8", newline="") as f:
        reader = csv.DictReader(f)
        if reader.fieldnames != expected_cols:
            errors.append(
                f"{path.name}: header mismatch (got {len(reader.fieldnames or [])} cols, expected {len(expected_cols)})"
            )
            return rows, errors
        for row in reader:
            rows.append(row)
    if not rows:
        errors.append(f"{path.name}: CSV has 0 data rows")
    return rows, errors


def check_universal_physics_invariants(
    path: Path,
    rows: list[dict[str, str]],
    require_6_cars: bool = False,
    allow_virtual: bool = False,
) -> list[str]:
    errs: list[str] = []
    min_cars = 999
    substep_bad = 0
    dup_substeps = 0
    permit_violations = 0
    sticky_revoked = 0
    bridging_rows = 0
    overvoltage_rows = 0
    wait_violations = 0
    virtual_rows = 0
    moving_scan_increments = 0
    prev_moving_scans: int | None = None

    for r in rows:
        cars = parse_int(r["consist_cars"])
        min_cars = min(min_cars, cars)
        if parse_int(r["substep_count"]) != 3 or parse_int(r["substeps_applied"]) != 3:
            substep_bad += 1
        if parse_int(r["duplicate_substep_count"]) != 0:
            dup_substeps += 1
        if parse_float(r["tip_s"]) > parse_float(r["permit_end_s"]) + 0.001:
            permit_violations += 1
        if parse_int(r["sticky_permit_revoked"]) != 0:
            sticky_revoked += 1
        if parse_bool(r["bridging_detected"]):
            bridging_rows += 1
        if parse_float(r["wire_voltage_v"]) > 20000.0:
            overvoltage_rows += 1
        if parse_int(r["main_thread_wait_ns"]) > 500_000:
            wait_violations += 1
        if not allow_virtual and parse_bool(r["virtual_equipment_active"]):
            virtual_rows += 1
        spd = parse_float(r["speed_bps"])
        scans = parse_int(r["equipment_scan_count"])
        if spd > 1.0:
            if prev_moving_scans is not None and scans > prev_moving_scans:
                moving_scan_increments += (scans - prev_moving_scans)
            prev_moving_scans = scans

    if require_6_cars and min_cars < 6:
        errs.append(f"{path.name}: consist_cars={min_cars} < 6")
    if substep_bad > 0:
        errs.append(f"{path.name}: substep_count/applied != 3 on {substep_bad} rows")
    if dup_substeps > 0:
        errs.append(f"{path.name}: duplicate_substep_count != 0 on {dup_substeps} rows")
    if permit_violations > 0:
        errs.append(f"{path.name}: tip_s > permit_end_s on {permit_violations} rows")
    if sticky_revoked > 0:
        errs.append(f"{path.name}: sticky_permit_revoked != 0 on {sticky_revoked} rows")
    if bridging_rows > 0:
        errs.append(f"{path.name}: bridging_detected=true on {bridging_rows} rows")
    if overvoltage_rows > 0:
        errs.append(f"{path.name}: wire_voltage_v > 20000V on {overvoltage_rows} rows")
    if wait_violations > 0:
        errs.append(f"{path.name}: main_thread_wait_ns > 500000 on {wait_violations} rows")
    if virtual_rows > 0:
        errs.append(f"{path.name}: virtual_equipment_active=true on {virtual_rows} rows (physical blocks required)")
    if moving_scan_increments > 0:
        errs.append(f"{path.name}: equipment_scan_count increased by {moving_scan_increments} while moving (zero motion scans required)")
    return errs


def verify_3a_t1(log_dir: Path) -> GateResult:
    files_4m = sorted(log_dir.glob("3a_t1_4m2t_run*.csv"))
    files_2m = sorted(log_dir.glob("3a_t1_2m4t_run*.csv"))
    files_split = sorted(log_dir.glob("3a_t1_split_run*.csv"))

    if len(files_4m) < 3 or len(files_2m) < 3:
        return GateResult(
            "3A-T1",
            "INCONCLUSIVE",
            [f"Need >=3 3a_t1_4m2t_run*.csv and >=3 3a_t1_2m4t_run*.csv (found 4m2t={len(files_4m)}, 2m4t={len(files_2m)})"],
        )

    reasons: list[str] = []
    peak_p_4m: list[float] = []
    peak_a_4m: list[float] = []
    peak_p_2m: list[float] = []
    peak_a_2m: list[float] = []
    split_isolated_observed = False

    for f in files_4m:
        rows, errs = load_csv_rows(f, EXPECTED_STAGE3A_COLUMNS)
        reasons.extend(errs)
        if not rows:
            continue
        reasons.extend(check_universal_physics_invariants(f, rows, require_6_cars=True))
        feeders: set[str] = set()
        max_p = 0.0
        hs_accels: list[float] = []
        all_accels: list[float] = []
        for r in rows:
            if r["propulsion_mode"] != "ELECTRIFIED_EMU":
                reasons.append(f"{f.name}: expected ELECTRIFIED_EMU, got {r['propulsion_mode']}")
                break
            if parse_int(r["total_traction_motors"]) < 4 or parse_int(r["total_pantographs"]) < 2:
                reasons.append(f"{f.name}: 4M2T requires >=4 motors and >=2 pantos")
                break
            for fk in ("panto1_feeder", "panto2_feeder"):
                fv = r[fk].strip()
                if fv and fv != "NONE":
                    feeders.add(fv)
            max_p = max(max_p, parse_float(r["drawn_power_w"]))
            at = parse_float(r["applied_traction"])
            if at > 0.1:
                all_accels.append(at)
                if parse_float(r["speed_bps"]) >= 20.0:
                    hs_accels.append(at)
            if (
                not parse_bool(r["tie_breaker_closed"])
                and parse_int(r["hv_energized_units"]) == 1
                and 0 < parse_int(r["active_energized_motors"]) < parse_int(r["total_traction_motors"])
            ):
                split_isolated_observed = True
        eff_a = statistics.mean(hs_accels) if hs_accels else (statistics.mean(all_accels) if all_accels else 0.0)
        if len(feeders) < 2:
            reasons.append(f"{f.name}: 2-feeder traversal not observed (distinct feeders={sorted(feeders)})")
        if max_p <= 10000.0 or eff_a <= 0.1:
            reasons.append(f"{f.name}: insufficient 4M2T traction/power (max_p={max_p:.1f}W, eff_a={eff_a:.3f})")
        peak_p_4m.append(max_p)
        peak_a_4m.append(eff_a)

    for f in files_2m:
        rows, errs = load_csv_rows(f, EXPECTED_STAGE3A_COLUMNS)
        reasons.extend(errs)
        if not rows:
            continue
        reasons.extend(check_universal_physics_invariants(f, rows, require_6_cars=True))
        max_p = 0.0
        hs_accels = []
        all_accels = []
        for r in rows:
            if r["propulsion_mode"] != "ELECTRIFIED_EMU":
                reasons.append(f"{f.name}: expected ELECTRIFIED_EMU, got {r['propulsion_mode']}")
                break
            if parse_int(r["total_traction_motors"]) != 2 or parse_int(r["total_pantographs"]) < 2:
                reasons.append(f"{f.name}: 2M4T requires 2 motors and >=2 pantos")
                break
            max_p = max(max_p, parse_float(r["drawn_power_w"]))
            at = parse_float(r["applied_traction"])
            if at > 0.1:
                all_accels.append(at)
                if parse_float(r["speed_bps"]) >= 20.0:
                    hs_accels.append(at)
        eff_a = statistics.mean(hs_accels) if hs_accels else (statistics.mean(all_accels) if all_accels else 0.0)
        if max_p <= 10000.0 or eff_a <= 0.1:
            reasons.append(f"{f.name}: insufficient 2M4T traction/power (max_p={max_p:.1f}W, eff_a={eff_a:.3f})")
        peak_p_2m.append(max_p)
        peak_a_2m.append(eff_a)

    for f in files_split:
        rows, errs = load_csv_rows(f, EXPECTED_STAGE3A_COLUMNS)
        reasons.extend(errs)
        if not rows:
            continue
        reasons.extend(check_universal_physics_invariants(f, rows, require_6_cars=True))
        for r in rows:
            if (
                not parse_bool(r["tie_breaker_closed"])
                and parse_int(r["hv_energized_units"]) == 1
                and 0 < parse_int(r["active_energized_motors"]) < parse_int(r["total_traction_motors"])
            ):
                split_isolated_observed = True

    mean_p_4m = statistics.mean(peak_p_4m) if peak_p_4m else 0.0
    mean_p_2m = statistics.mean(peak_p_2m) if peak_p_2m else 0.0
    mean_a_4m = statistics.mean(peak_a_4m) if peak_a_4m else 0.0
    mean_a_2m = statistics.mean(peak_a_2m) if peak_a_2m else 0.0

    if peak_p_4m and peak_p_2m:
        if mean_p_4m <= mean_p_2m * 1.15:
            reasons.append(f"4M2T power ({mean_p_4m/1000:.1f} kW) did not clearly exceed 2M4T ({mean_p_2m/1000:.1f} kW)")
        if mean_a_4m <= mean_a_2m * 1.10:
            reasons.append(f"4M2T accel ({mean_a_4m:.3f} b/s^2) did not clearly exceed 2M4T ({mean_a_2m:.3f} b/s^2)")
    if not split_isolated_observed:
        reasons.append("Tie-breaker OPEN single-unit M-car isolation (active_energized_motors < total_traction_motors) not observed")

    return GateResult(
        "3A-T1",
        "PASS" if not reasons else "FAIL",
        reasons,
        {
            "runs_4m2t": len(files_4m),
            "runs_2m4t": len(files_2m),
            "runs_split": len(files_split),
            "mean_peak_kw_4m2t": round(mean_p_4m / 1000.0, 1),
            "mean_peak_kw_2m4t": round(mean_p_2m / 1000.0, 1),
            "mean_peak_accel_4m2t": round(mean_a_4m, 3),
            "mean_peak_accel_2m4t": round(mean_a_2m, 3),
            "split_unit_isolation": split_isolated_observed,
        },
    )


def verify_3a_t2(log_dir: Path) -> GateResult:
    files_curve = sorted(log_dir.glob("3a_t2_curve_run*.csv"))
    files_straight = sorted(log_dir.glob("3a_t2_straight_run*.csv"))

    if len(files_curve) < 3 or len(files_straight) < 3:
        return GateResult(
            "3A-T2",
            "INCONCLUSIVE",
            [f"Need >=3 3a_t2_curve_run*.csv and >=3 3a_t2_straight_run*.csv (found curve={len(files_curve)}, straight={len(files_straight)})"],
        )

    reasons: list[str] = []
    max_curve_tilt_deg = 0.0
    max_straight_speed = 0.0
    override_brake_seen = False

    def check_non_elec_common(f: Path, rows: list[dict[str, str]]) -> tuple[bool, float]:
        unbypassed_accel_seen = False
        min_spd = 999.0
        max_spd = 0.0
        for r in rows:
            if r["propulsion_mode"] != "NON_ELECTRIFIED":
                reasons.append(f"{f.name}: expected NON_ELECTRIFIED, got {r['propulsion_mode']}")
                break
            if parse_int(r["total_traction_motors"]) != 0 or parse_int(r["total_pantographs"]) != 0:
                reasons.append(f"{f.name}: NON_ELECTRIFIED must have 0 motors and 0 pantos")
                break
            if parse_float(r["drawn_power_w"]) > 1.0e-3:
                reasons.append(f"{f.name}: NON_ELECTRIFIED drew CEE power {r['drawn_power_w']} W != 0")
                break
            if parse_int(r["injected_virtual_nodes"]) != 0:
                reasons.append(f"{f.name}: NON_ELECTRIFIED injected {r['injected_virtual_nodes']} virtual CEE nodes != 0")
                break
            if parse_float(r["regen_brake_bps2"]) > 1.0e-4 or parse_float(r["regen_injected_w"]) > 1.0e-3:
                reasons.append(f"{f.name}: NON_ELECTRIFIED performed regen braking")
                break
            spd = parse_float(r["speed_bps"])
            min_spd = min(min_spd, spd)
            max_spd = max(max_spd, spd)
            if parse_bool(r["external_drive_powered"]) and not parse_bool(r["high_bypass_active"]) and spd > 1.0:
                unbypassed_accel_seen = True
        if not unbypassed_accel_seen or (max_spd - min_spd) < 5.0:
            reasons.append(f"{f.name}: external drive un-bypassed acceleration not observed (unbypassed={unbypassed_accel_seen}, delta_v={max_spd-min_spd:.2f})")
        return unbypassed_accel_seen, max_spd

    for f in files_curve:
        rows, errs = load_csv_rows(f, EXPECTED_STAGE3A_COLUMNS)
        reasons.extend(errs)
        if not rows:
            continue
        reasons.extend(check_universal_physics_invariants(f, rows, require_6_cars=False))
        check_non_elec_common(f, rows)
        tilting_seen = False
        max_tilt = 0.0
        for r in rows:
            if r["bogey_tier"] in ("PASSIVE_TILTING", "ACTIVE_TILTING"):
                tilting_seen = True
            max_tilt = max(max_tilt, abs(parse_float(r["tilt_actual_rad"])))
        max_curve_tilt_deg = max(max_curve_tilt_deg, math.degrees(max_tilt))
        if not tilting_seen:
            reasons.append(f"{f.name}: tilting bogey not active on curve run")
        if max_tilt < 0.01:
            reasons.append(f"{f.name}: tilting roll not observed on curve (max |tilt|={math.degrees(max_tilt):.2f} deg)")

    for f in files_straight:
        rows, errs = load_csv_rows(f, EXPECTED_STAGE3A_COLUMNS)
        reasons.extend(errs)
        if not rows:
            continue
        reasons.extend(check_universal_physics_invariants(f, rows, require_6_cars=False))
        _, max_spd = check_non_elec_common(f, rows)
        max_straight_speed = max(max_straight_speed, max_spd)
        hunting_or_clamp_seen = False
        run_override_brake = False
        for r in rows:
            if parse_bool(r["hunting_warning"]) or parse_bool(r["non_electrified_clamped"]):
                hunting_or_clamp_seen = True
            if parse_bool(r["high_bypass_active"]) and parse_float(r["applied_brake"]) >= 5.95:
                run_override_brake = True
                override_brake_seen = True
        if not hunting_or_clamp_seen:
            reasons.append(f"{f.name}: 56 b/s tilting hunting limit / smooth clamp never engaged")
        if not run_override_brake:
            reasons.append(f"{f.name}: Stage-2 safety override braking (high_bypass_active + applied_brake >= 6.0) not observed")
        if max_spd > 59.5:
            reasons.append(f"{f.name}: peak speed {max_spd:.2f} b/s exceeded safe tilting hunting envelope")

    return GateResult(
        "3A-T2",
        "PASS" if not reasons else "FAIL",
        reasons,
        {
            "curve_runs": len(files_curve),
            "straight_runs": len(files_straight),
            "max_tilt_deg": round(max_curve_tilt_deg, 2),
            "max_straight_speed_bps": round(max_straight_speed, 2),
            "override_brake_seen": override_brake_seen,
        },
    )


def verify_3a_t3(log_dir: Path) -> GateResult:
    files = sorted(log_dir.glob("3a_t3_vvvf_run*.csv"))
    if not files:
        return GateResult("3A-T3", "INCONCLUSIVE", ["No 3a_t3_vvvf_run*.csv found"])

    reasons: list[str] = []
    m_rows = 0
    t_rows = 0
    ne_rows = 0
    m_modes: set[str] = set()
    m_profiles: set[str] = set()

    for f in files:
        rows, errs = load_csv_rows(f, EXPECTED_STAGE3A_VVVF_COLUMNS)
        reasons.extend(errs)
        if not rows:
            continue
        m_traction_ok = False
        m_coast_ok = False
        m_regen_ok = False
        m_disc_ok = False
        m_re_ok = False
        m_tunnel_ok = False
        m_offset_ok = False
        t_aero_ok = False
        t_tunnel_ok = False
        ne_aero_ok = False
        ne_tunnel_ok = False

        for r in rows:
            role = r["car_role"].strip()
            has_motor = parse_bool(r["has_traction_motor"])
            inst = parse_bool(r["motor_layers_instantiated"])
            inv_v = parse_float(r["inverter_vol"])
            inv_p = parse_float(r["inverter_pitch"])
            gear_v = parse_float(r["gear_vol"])
            gear_p = parse_float(r["gear_pitch"])
            blower_v = parse_float(r["blower_vol"])
            aero_v = parse_float(r["aero_vol"])
            tun_v = parse_float(r["tunnel_vol"])
            srv_ms = parse_float(r["server_overhead_ms"])
            phase = r["phase_tag"].strip()

            if abs(srv_ms) > 1.0e-6:
                reasons.append(f"{f.name}: server_overhead_ms={srv_ms} != 0.0")
                break
            if not (0.55 <= inv_p <= 1.95 and 0.55 <= gear_p <= 1.95):
                reasons.append(f"{f.name}: pitch out of OpenAL safe bounds [0.55, 1.95] (inv={inv_p}, gear={gear_p})")
                break

            if role == "M_CAR":
                m_rows += 1
                if not has_motor or not inst:
                    reasons.append(f"{f.name}: M_CAR must have has_traction_motor=true & motor_layers_instantiated=true")
                    break
                off_sum = abs(parse_float(r["motor_offset_x"])) + abs(parse_float(r["motor_offset_y"])) + abs(parse_float(r["motor_offset_z"]))
                if off_sum > 0.01:
                    m_offset_ok = True
                m_modes.add(r["inverter_mode"].strip())
                m_profiles.add(r["sound_profile"].strip())
                if phase == "traction" and inv_v > 0.05 and gear_v > 0.05 and blower_v > 0.05:
                    m_traction_ok = True
                if phase == "coast" and inv_v == 0.0 and gear_v > 0.05:
                    m_coast_ok = True
                if phase == "regen" and inv_v > 0.05:
                    m_regen_ok = True
                if phase == "disconnected":
                    if inv_v != 0.0 or blower_v != 0.0:
                        reasons.append(f"{f.name}: M_CAR disconnect did not cut inverter/blower to 0.0 (inv={inv_v}, blower={blower_v})")
                        break
                    if parse_bool(r["disconnect_transient"]):
                        m_disc_ok = True
                if phase == "re_energize" and parse_float(r["re_energize_ramp"]) < 0.99 and inv_v > 0.01:
                    m_re_ok = True
                if phase == "tunnel" and tun_v > 0.1:
                    m_tunnel_ok = True
            elif role == "T_CAR":
                t_rows += 1
                if has_motor or inst:
                    reasons.append(f"{f.name}: T_CAR must NEVER instantiate motor layers")
                    break
                if inv_v != 0.0 or gear_v != 0.0 or blower_v != 0.0 or r["inverter_mode"].strip() != "OFF":
                    reasons.append(f"{f.name}: T_CAR emitted forbidden motor audio (inv={inv_v}, gear={gear_v}, blower={blower_v})")
                    break
                if aero_v > 0.05:
                    t_aero_ok = True
                if phase == "tunnel" and tun_v > 0.1:
                    t_tunnel_ok = True
            elif role == "NON_ELECTRIFIED":
                ne_rows += 1
                if has_motor or inst:
                    reasons.append(f"{f.name}: NON_ELECTRIFIED must NEVER instantiate motor layers")
                    break
                if inv_v != 0.0 or gear_v != 0.0 or blower_v != 0.0 or r["inverter_mode"].strip() != "OFF":
                    reasons.append(f"{f.name}: NON_ELECTRIFIED emitted forbidden motor audio (inv={inv_v}, gear={gear_v}, blower={blower_v})")
                    break
                if aero_v > 0.05:
                    ne_aero_ok = True
                if phase == "tunnel" and tun_v > 0.1:
                    ne_tunnel_ok = True

        if not (m_traction_ok and m_coast_ok and m_regen_ok and m_disc_ok and m_re_ok and m_tunnel_ok and m_offset_ok):
            reasons.append(
                f"{f.name}: incomplete M_CAR cycle (tract={m_traction_ok}, coast={m_coast_ok}, regen={m_regen_ok}, "
                f"disc={m_disc_ok}, re={m_re_ok}, tun={m_tunnel_ok}, offset={m_offset_ok})"
            )
        if not {"ASYNC", "SYNC_MULTI", "ONE_PULSE"}.issubset(m_modes):
            reasons.append(f"{f.name}: missing M_CAR inverter modes (seen={sorted(m_modes)})")
        if not (t_aero_ok and t_tunnel_ok):
            reasons.append(f"{f.name}: T_CAR missing aero/tunnel ambient audio (aero={t_aero_ok}, tun={t_tunnel_ok})")
        if not (ne_aero_ok and ne_tunnel_ok):
            reasons.append(f"{f.name}: NON_ELECTRIFIED missing aero/tunnel ambient audio (aero={ne_aero_ok}, tun={ne_tunnel_ok})")

    if m_rows == 0 or t_rows == 0 or ne_rows == 0:
        reasons.append(f"All 3 car roles required (M={m_rows}, T={t_rows}, NON_ELECTRIFIED={ne_rows})")

    return GateResult(
        "3A-T3",
        "PASS" if not reasons else "FAIL",
        reasons,
        {
            "files": len(files),
            "m_rows": m_rows,
            "t_rows": t_rows,
            "ne_rows": ne_rows,
            "m_modes": sorted(m_modes),
            "profiles": sorted(m_profiles),
        },
    )


def verify_3a_t4(log_dir: Path) -> GateResult:
    files = sorted(log_dir.glob("3a_t4_no_panto_run*.csv"))
    if len(files) < 3:
        return GateResult("3A-T4", "INCONCLUSIVE", [f"Need >=3 3a_t4_no_panto_run*.csv (found {len(files)})"])

    reasons: list[str] = []
    max_brake_all = 0.0
    for f in files:
        rows, errs = load_csv_rows(f, EXPECTED_STAGE3A_COLUMNS)
        reasons.extend(errs)
        if not rows:
            continue
        reasons.extend(check_universal_physics_invariants(f, rows, require_6_cars=False))
        run_max_brake = 0.0
        for r in rows:
            if r["propulsion_mode"] != "ELECTRIFIED_EMU":
                reasons.append(f"{f.name}: expected ELECTRIFIED_EMU, got {r['propulsion_mode']}")
                break
            if parse_int(r["total_traction_motors"]) < 1 or parse_int(r["total_pantographs"]) != 0:
                reasons.append(f"{f.name}: 3A-T4 requires motors>=1 and pantographs==0")
                break
            if parse_int(r["active_energized_motors"]) != 0 or parse_bool(r["panto_connected"]) or parse_int(r["injected_virtual_nodes"]) != 0:
                reasons.append(f"{f.name}: no-panto EMU unexpectedly energized/connected")
                break
            if parse_float(r["applied_traction"]) > 1.0e-5 or parse_float(r["drawn_power_w"]) > 1.0e-3:
                reasons.append(f"{f.name}: no-panto EMU applied traction or drew power")
                break
            if parse_float(r["regen_brake_bps2"]) > 1.0e-5 or parse_float(r["regen_injected_w"]) > 1.0e-3:
                reasons.append(f"{f.name}: no-panto EMU applied regen braking")
                break
            run_max_brake = max(run_max_brake, parse_float(r["applied_brake"]))
        max_brake_all = max(max_brake_all, run_max_brake)
        if run_max_brake < 5.95:
            reasons.append(f"{f.name}: protection/EB braking (>=6.0 b/s^2) not verified (max_brake={run_max_brake:.2f})")

    return GateResult(
        "3A-T4",
        "PASS" if not reasons else "FAIL",
        reasons,
        {"runs": len(files), "max_protection_brake_bps2": round(max_brake_all, 3)},
    )


def verify_3a_reg(log_dir: Path, baseline_path: Path | None, budget_path: Path | None) -> GateResult:
    files_ato = sorted(log_dir.glob("3a_reg_ato_run*.csv"))
    files_pregen = sorted(log_dir.glob("3a_reg_3c_pregen_run*.csv"))

    if len(files_ato) < 3 or len(files_pregen) < 1:
        return GateResult(
            "3A-REG",
            "INCONCLUSIVE",
            [f"Need >=3 3a_reg_ato_run*.csv and >=1 3a_reg_3c_pregen_run*.csv (found ato={len(files_ato)}, 3c_pregen={len(files_pregen)})"],
        )

    reasons: list[str] = []
    unmanned_ato = 0
    max_stop_err = 0.0

    for f in files_ato:
        rows, errs = load_csv_rows(f, EXPECTED_STAGE3A_COLUMNS)
        reasons.extend(errs)
        if not rows:
            continue
        reasons.extend(check_universal_physics_invariants(f, rows, require_6_cars=True))
        if all(parse_bool(r["unmanned_run"]) for r in rows):
            unmanned_ato += 1
        stopped_rows = [r for r in rows if parse_bool(r["ato_stopped_at_target"])]
        if not stopped_rows:
            reasons.append(f"{f.name}: ato_stopped_at_target=true never reached")
            continue
        err_b = abs(parse_float(stopped_rows[-1]["station_stop_error_b"]))
        max_stop_err = max(max_stop_err, err_b)
        if err_b > 0.20:
            reasons.append(f"{f.name}: ATO stop error {err_b:.4f} b > 0.20 b")
        if not all(parse_bool(r["all_cars_tier1_covered"]) for r in stopped_rows):
            reasons.append(f"{f.name}: post-stop Tier 1 coverage < 100%")
        if any(r["propulsion_mode"] != "ELECTRIFIED_EMU" for r in rows):
            reasons.append(f"{f.name}: expected ELECTRIFIED_EMU on ATO regression")

    if unmanned_ato < 1:
        reasons.append(f"3A-REG ATO requires >=1 unmanned run (found {unmanned_ato})")

    # 3-consist pregen 60s sampling check (commit 6578d5a p99 confirmation)
    pregen_ticks: list[float] = []
    max_chunks = 0
    max_lat = 0
    max_tick_ms = 0.0
    max_consists = 0
    for f in files_pregen:
        rows, errs = load_csv_rows(f, EXPECTED_STAGE3A_COLUMNS)
        reasons.extend(errs)
        if not rows:
            continue
        reasons.extend(check_universal_physics_invariants(f, rows, require_6_cars=True))
        if len(rows) < 1000:
            reasons.append(f"{f.name}: 60s pregen sample too short ({len(rows)} rows < 1000)")
        for r in rows:
            tms = parse_float(r["tick_ms"])
            pregen_ticks.append(tms)
            max_tick_ms = max(max_tick_ms, tms)
            max_chunks = max(max_chunks, parse_int(r["effective_loaded_chunks"]))
            max_lat = max(max_lat, parse_int(r["solver_latency_ticks"]))
            max_consists = max(max_consists, parse_int(r["active_consist_count"]))
        if max_consists < 3:
            reasons.append(f"{f.name}: active_consist_count={max_consists} < 3")
        if max_tick_ms >= 5000.0:
            reasons.append(f"{f.name}: server hang detected (max tick_ms={max_tick_ms:.1f})")
        if max_chunks > 5600:
            reasons.append(f"{f.name}: effective_loaded_chunks={max_chunks} > 5600")
        if max_lat > 2:
            reasons.append(f"{f.name}: solver_latency_ticks={max_lat} > 2")

    mean_ms = statistics.mean(pregen_ticks) if pregen_ticks else 0.0
    p95_ms = percentile(pregen_ticks, 95.0)
    p99_ms = percentile(pregen_ticks, 99.0)

    metrics: dict[str, Any] = {
        "ato_runs": len(files_ato),
        "ato_unmanned_runs": unmanned_ato,
        "max_ato_stop_error_b": round(max_stop_err, 4),
        "pregen_rows": len(pregen_ticks),
        "pregen_mean_ms": round(mean_ms, 3),
        "pregen_p95_ms": round(p95_ms, 3),
        "pregen_p99_ms": round(p99_ms, 3),
        "pregen_max_chunks": max_chunks,
        "pregen_max_latency": max_lat,
    }

    if baseline_path and baseline_path.exists():
        try:
            base = json.loads(baseline_path.read_text(encoding="utf-8"))
            b_p99 = float(base.get("p99_ms", 0.0))
            metrics["baseline_p99_ms"] = round(b_p99, 3)
            metrics["delta_p99_ms"] = round(p99_ms - b_p99, 3)
            if budget_path and budget_path.exists():
                budget = json.loads(budget_path.read_text(encoding="utf-8"))
                lim = budget.get("profiles", {}).get("three_consist_pregen", {})
                max_dp99 = float(lim.get("max_delta_p99_mspt", 40.0))
                if (p99_ms - b_p99) > max_dp99:
                    reasons.append(f"3-consist pregen delta_p99={p99_ms - b_p99:.2f} ms > {max_dp99:.1f} ms")
        except Exception as exc:
            reasons.append(f"Failed parsing baseline/budget JSON: {exc}")

    return GateResult("3A-REG", "PASS" if not reasons else "FAIL", reasons, metrics)


def verify_server_log(server_log: Path) -> GateResult:
    if not server_log.exists():
        return GateResult("SERVER-LOG", "INCONCLUSIVE", [f"Server log not found: {server_log}"])
    anomalies: list[str] = []
    lines = server_log.read_text(encoding="utf-8", errors="replace").splitlines()
    for idx, line in enumerate(lines, start=1):
        if any(ap.search(line) for ap in LOG_ALLOWLIST_PATTERNS):
            continue
        if any(pat.search(line) for pat in LOG_ANOMALY_PATTERNS):
            anomalies.append(f"L{idx}: {line[:180]}")
            if len(anomalies) >= 20:
                break
    return GateResult(
        "SERVER-LOG",
        "PASS" if not anomalies else "FAIL",
        anomalies,
        {"lines_scanned": len(lines), "anomaly_count": len(anomalies)},
    )


def run_all(
    log_dir: Path,
    server_log: Path | None,
    repo_root: Path,
    baseline_path: Path | None,
    budget_path: Path | None,
    check_header_sync: bool = True,
) -> list[GateResult]:
    results: list[GateResult] = []
    if check_header_sync:
        results.append(verify_java_header_sync(repo_root))
    results.append(verify_3a_t1(log_dir))
    results.append(verify_3a_t2(log_dir))
    results.append(verify_3a_t3(log_dir))
    results.append(verify_3a_t4(log_dir))
    results.append(verify_3a_reg(log_dir, baseline_path, budget_path))
    if server_log is not None:
        results.append(verify_server_log(server_log))
    return results


# -----------------------------------------------------------------------------
# Built-in Self-Test Suite (Positive + Negative Anomaly Detection)
# -----------------------------------------------------------------------------

def _base_p3a_row(**overrides: Any) -> dict[str, Any]:
    row: dict[str, Any] = {
        "obs_tick": 100,
        "apply_tick": 101,
        "cmd_id": 10,
        "cmd_gen": 1,
        "cmd_status": "OK",
        "substep_count": 3,
        "substeps_applied": 3,
        "duplicate_substep_count": 0,
        "consist_cars": 6,
        "players_online": 0,
        "unmanned_run": "true",
        "speed_bps": 40.0,
        "tip_s": 500.0,
        "tail_s": 444.0,
        "permit_end_s": 900.0,
        "d_ready": 400.0,
        "env_v": 80.0,
        "all_cars_tier1_covered": "true",
        "sticky_permit_revoked": 0,
        "active_control_layer": "manual",
        "applied_traction": 1.2,
        "applied_brake": 0.0,
        "effective_decel_bps2": 0.0,
        "propulsion_mode": "ELECTRIFIED_EMU",
        "total_traction_motors": 4,
        "active_energized_motors": 4,
        "motor_cars": 4,
        "trailer_cars": 2,
        "total_pantographs": 2,
        "virtual_equipment_active": "false",
        "equipment_scan_count": 6,
        "high_bypass_active": "true",
        "external_drive_powered": "false",
        "non_electrified_clamped": "false",
        "circuit_gen": 2,
        "result_gen": 2,
        "result_age_ticks": 1,
        "result_valid": "true",
        "bridging_detected": "false",
        "panto_connected": "true",
        "tie_breaker_closed": "true",
        "hv_energized_units": 2,
        "injected_virtual_nodes": 12,
        "panto1_feeder": "F_1",
        "panto1_state": "ENERGIZED",
        "panto2_feeder": "F_1",
        "panto2_state": "ENERGIZED",
        "wire_voltage_v": 11850.0,
        "drawn_power_w": 950000.0,
        "regen_brake_bps2": 0.0,
        "regen_injected_w": 0.0,
        "regen_accepted_w": 0.0,
        "cee_solve_ms": 0.25,
        "main_thread_wait_ns": 200,
        "solver_latency_ticks": 1,
        "bogey_tier": "HIGH_SPEED",
        "curve_speed_limit_bps": 9999.0,
        "hunting_speed_cap_bps": 100.0,
        "effective_speed_limit_bps": 80.0,
        "tilt_actual_rad": 0.0,
        "hunting_warning": "false",
        "ato_phase": "off",
        "station_stop_error_b": 0.0,
        "ato_stopped_at_target": "false",
        "active_consist_count": 1,
        "effective_loaded_chunks": 1200,
        "tick_ms": 8.5,
        "bench_tag": "test",
    }
    row.update(overrides)
    return row


def _write_csv(path: Path, cols: list[str], rows: list[dict[str, Any]]) -> None:
    with path.open("w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=cols)
        w.writeheader()
        for r in rows:
            w.writerow({c: r[c] for c in cols})


def _make_vvvf_rows(
    corrupt_t_car: bool = False,
    corrupt_ne_car: bool = False,
    corrupt_server_ms: bool = False,
) -> list[dict[str, Any]]:
    rows: list[dict[str, Any]] = []
    specs = [
        ("traction", 10.0, 0.8, 0.0, True, False, "ASYNC", 0.6, 0.9, 0.3, 0.8, 0.14, 0.0, 0.0, False, 1.0, "vvvf_sic_hsr"),
        ("traction", 30.0, 0.8, 0.0, True, False, "SYNC_MULTI", 0.6, 1.1, 0.5, 1.1, 0.14, 0.0, 0.0, False, 1.0, "vvvf_sic_hsr"),
        ("traction", 75.0, 0.8, 0.0, True, False, "ONE_PULSE", 0.6, 1.4, 0.6, 1.7, 0.14, 0.45, 0.0, False, 1.0, "vvvf_sic_hsr"),
        ("coast", 70.0, 0.0, 0.0, True, False, "OFF", 0.0, 1.0, 0.55, 1.6, 0.14, 0.35, 0.0, False, 1.0, "vvvf_sic_hsr"),
        ("regen", 55.0, 0.0, 0.7, True, False, "ONE_PULSE", 0.5, 1.3, 0.5, 1.3, 0.14, 0.0, 0.0, False, 1.0, "vvvf_sic_hsr"),
        ("disconnected", 55.0, 0.7, 0.0, False, False, "OFF", 0.0, 1.0, 0.5, 1.3, 0.0, 0.0, 0.0, True, 1.0, "vvvf_sic_hsr"),
        ("re_energize", 65.0, 0.7, 0.0, True, False, "ONE_PULSE", 0.35, 1.35, 0.55, 1.5, 0.14, 0.25, 0.0, False, 0.5, "vvvf_sic_hsr"),
        ("tunnel", 75.0, 0.5, 0.0, True, True, "ONE_PULSE", 0.45, 1.4, 0.6, 1.7, 0.14, 0.45, 0.75, False, 1.0, "vvvf_sic_hsr"),
        ("profile_gto", 25.0, 0.8, 0.0, True, False, "SYNC_MULTI", 0.55, 1.15, 0.45, 1.05, 0.14, 0.0, 0.0, False, 1.0, "vvvf_gto_tilting"),
    ]
    for idx, (ph, spd, tr, rg, en, tun, mode, iv, ip, gv, gp, bv, av, tv, dt, rr, prof) in enumerate(specs, start=1):
        srv = 0.015 if corrupt_server_ms else 0.0
        rows.append({
            "client_tick": idx, "sublevel_id": "m_car_01", "car_role": "M_CAR", "propulsion_mode": "ELECTRIFIED_EMU",
            "has_traction_motor": "true", "unit_energized": str(en).lower(), "sound_profile": prof,
            "speed_bps": spd, "traction_ratio": tr, "regen_ratio": rg, "in_tunnel": str(tun).lower(), "phase_tag": ph,
            "motor_layers_instantiated": "true", "motor_offset_x": 1.0, "motor_offset_y": -0.5, "motor_offset_z": 0.25,
            "sound_pos_x": idx * 2.5 + 0.74, "sound_pos_y": -58.5, "sound_pos_z": -9.28,
            "inverter_mode": mode, "inverter_vol": iv, "inverter_pitch": ip, "gear_vol": gv, "gear_pitch": gp,
            "blower_vol": bv, "aero_vol": av, "tunnel_vol": tv, "disconnect_transient": str(dt).lower(),
            "re_energize_ramp": rr, "server_overhead_ms": srv,
        })
        rows.append({
            "client_tick": idx, "sublevel_id": "t_car_01", "car_role": "T_CAR", "propulsion_mode": "ELECTRIFIED_EMU",
            "has_traction_motor": "false", "unit_energized": str(en).lower(), "sound_profile": prof,
            "speed_bps": spd, "traction_ratio": tr, "regen_ratio": rg, "in_tunnel": str(tun).lower(), "phase_tag": ph,
            "motor_layers_instantiated": "false", "motor_offset_x": 0.0, "motor_offset_y": 0.0, "motor_offset_z": 0.0,
            "sound_pos_x": idx * 2.5, "sound_pos_y": -58.0, "sound_pos_z": -10.0,
            "inverter_mode": "ASYNC" if corrupt_t_car else "OFF",
            "inverter_vol": 0.2 if corrupt_t_car else 0.0, "inverter_pitch": 1.0,
            "gear_vol": 0.0, "gear_pitch": 1.0, "blower_vol": 0.0,
            "aero_vol": av, "tunnel_vol": tv, "disconnect_transient": "false",
            "re_energize_ramp": 1.0, "server_overhead_ms": srv,
        })
        rows.append({
            "client_tick": idx, "sublevel_id": "ne_car01", "car_role": "NON_ELECTRIFIED", "propulsion_mode": "NON_ELECTRIFIED",
            "has_traction_motor": "false", "unit_energized": "false", "sound_profile": prof,
            "speed_bps": spd, "traction_ratio": 0.0, "regen_ratio": 0.0, "in_tunnel": str(tun).lower(), "phase_tag": ph,
            "motor_layers_instantiated": "false", "motor_offset_x": 0.0, "motor_offset_y": 0.0, "motor_offset_z": 0.0,
            "sound_pos_x": idx * 2.5, "sound_pos_y": -58.0, "sound_pos_z": -10.0,
            "inverter_mode": "OFF", "inverter_vol": 0.0, "inverter_pitch": 1.0,
            "gear_vol": 0.1 if corrupt_ne_car else 0.0, "gear_pitch": 1.0, "blower_vol": 0.0,
            "aero_vol": av, "tunnel_vol": tv, "disconnect_transient": "false",
            "re_energize_ramp": 1.0, "server_overhead_ms": srv,
        })
    return rows


def _populate_valid_suite(tmp: Path) -> tuple[Path, Path, Path]:
    log_dir = tmp / "phase3a"
    log_dir.mkdir(parents=True, exist_ok=True)
    server_log = tmp / "latest.log"
    server_log.write_text("[12:00:00] [Server thread/INFO]: [Phase3A] Initialized Create : Bullet Train (bullet_train)\n", encoding="utf-8")
    baseline = tmp / "baseline.json"
    baseline.write_text(json.dumps({"mean_ms": 6.155, "p95_ms": 6.849, "p99_ms": 9.656}), encoding="utf-8")

    # 3A-T1 (4M2T x3, 2M4T x3, split x1)
    for n in (1, 2, 3):
        _write_csv(log_dir / f"3a_t1_4m2t_run{n}.csv", EXPECTED_STAGE3A_COLUMNS, [
            _base_p3a_row(obs_tick=1, apply_tick=2, panto1_feeder="F_1", panto2_feeder="F_1", drawn_power_w=1050000.0, applied_traction=1.85),
            _base_p3a_row(obs_tick=2, apply_tick=3, panto1_feeder="F_2", panto2_feeder="F_1", tie_breaker_closed="false", hv_energized_units=2, drawn_power_w=980000.0, applied_traction=1.70),
            _base_p3a_row(obs_tick=3, apply_tick=4, panto1_feeder="F_2", panto2_feeder="F_2", drawn_power_w=1020000.0, applied_traction=1.75),
        ])
        _write_csv(log_dir / f"3a_t1_2m4t_run{n}.csv", EXPECTED_STAGE3A_COLUMNS, [
            _base_p3a_row(obs_tick=1, apply_tick=2, total_traction_motors=2, active_energized_motors=2, motor_cars=2, trailer_cars=4, drawn_power_w=540000.0, applied_traction=0.92),
            _base_p3a_row(obs_tick=2, apply_tick=3, total_traction_motors=2, active_energized_motors=2, motor_cars=2, trailer_cars=4, drawn_power_w=535000.0, applied_traction=0.90),
        ])
    _write_csv(log_dir / "3a_t1_split_run1.csv", EXPECTED_STAGE3A_COLUMNS, [
        _base_p3a_row(obs_tick=1, apply_tick=2, tie_breaker_closed="false", hv_energized_units=1, active_energized_motors=2, total_traction_motors=4, panto2_state="DISCONNECTED", drawn_power_w=520000.0, applied_traction=0.88),
    ])

    # 3A-T2 (curve x3, straight x3)
    for n in (1, 2, 3):
        _write_csv(log_dir / f"3a_t2_curve_run{n}.csv", EXPECTED_STAGE3A_COLUMNS, [
            _base_p3a_row(obs_tick=1, apply_tick=2, consist_cars=1, propulsion_mode="NON_ELECTRIFIED", total_traction_motors=0, active_energized_motors=0, motor_cars=0, trailer_cars=1, total_pantographs=0, high_bypass_active="false", external_drive_powered="true", drawn_power_w=0.0, wire_voltage_v=0.0, injected_virtual_nodes=0, panto_connected="false", result_valid="false", hv_energized_units=0, speed_bps=12.0, bogey_tier="ACTIVE_TILTING", tilt_actual_rad=0.05),
            _base_p3a_row(obs_tick=2, apply_tick=3, consist_cars=1, propulsion_mode="NON_ELECTRIFIED", total_traction_motors=0, active_energized_motors=0, motor_cars=0, trailer_cars=1, total_pantographs=0, high_bypass_active="false", external_drive_powered="true", drawn_power_w=0.0, wire_voltage_v=0.0, injected_virtual_nodes=0, panto_connected="false", result_valid="false", hv_energized_units=0, speed_bps=32.0, bogey_tier="ACTIVE_TILTING", tilt_actual_rad=0.14),
        ])
        _write_csv(log_dir / f"3a_t2_straight_run{n}.csv", EXPECTED_STAGE3A_COLUMNS, [
            _base_p3a_row(obs_tick=1, apply_tick=2, consist_cars=1, propulsion_mode="NON_ELECTRIFIED", total_traction_motors=0, active_energized_motors=0, motor_cars=0, trailer_cars=1, total_pantographs=0, high_bypass_active="false", external_drive_powered="true", drawn_power_w=0.0, wire_voltage_v=0.0, injected_virtual_nodes=0, panto_connected="false", result_valid="false", hv_energized_units=0, speed_bps=25.0, bogey_tier="ACTIVE_TILTING", hunting_speed_cap_bps=56.0),
            _base_p3a_row(obs_tick=2, apply_tick=3, consist_cars=1, propulsion_mode="NON_ELECTRIFIED", total_traction_motors=0, active_energized_motors=0, motor_cars=0, trailer_cars=1, total_pantographs=0, high_bypass_active="false", external_drive_powered="true", non_electrified_clamped="true", drawn_power_w=0.0, wire_voltage_v=0.0, injected_virtual_nodes=0, panto_connected="false", result_valid="false", hv_energized_units=0, speed_bps=55.8, bogey_tier="ACTIVE_TILTING", hunting_warning="true", hunting_speed_cap_bps=56.0),
            _base_p3a_row(obs_tick=3, apply_tick=4, consist_cars=1, propulsion_mode="NON_ELECTRIFIED", total_traction_motors=0, active_energized_motors=0, motor_cars=0, trailer_cars=1, total_pantographs=0, high_bypass_active="true", external_drive_powered="true", applied_traction=0.0, applied_brake=6.0, drawn_power_w=0.0, wire_voltage_v=0.0, injected_virtual_nodes=0, panto_connected="false", result_valid="false", hv_energized_units=0, speed_bps=56.4, bogey_tier="ACTIVE_TILTING", hunting_warning="true", hunting_speed_cap_bps=56.0),
        ])

    # 3A-T3
    _write_csv(log_dir / "3a_t3_vvvf_run1.csv", EXPECTED_STAGE3A_VVVF_COLUMNS, _make_vvvf_rows())

    # 3A-T4 (x3)
    for n in (1, 2, 3):
        _write_csv(log_dir / f"3a_t4_no_panto_run{n}.csv", EXPECTED_STAGE3A_COLUMNS, [
            _base_p3a_row(obs_tick=1, apply_tick=2, total_traction_motors=4, active_energized_motors=0, total_pantographs=0, panto_connected="false", result_valid="false", hv_energized_units=0, injected_virtual_nodes=0, drawn_power_w=0.0, wire_voltage_v=0.0, applied_traction=0.0, applied_brake=0.0),
            _base_p3a_row(obs_tick=2, apply_tick=3, total_traction_motors=4, active_energized_motors=0, total_pantographs=0, panto_connected="false", result_valid="false", hv_energized_units=0, injected_virtual_nodes=0, drawn_power_w=0.0, wire_voltage_v=0.0, applied_traction=0.0, applied_brake=6.0),
        ])

    # 3A-REG (ATO x3 + 3-consist pregen 60s)
    for n in (1, 2, 3):
        _write_csv(log_dir / f"3a_reg_ato_run{n}.csv", EXPECTED_STAGE3A_COLUMNS, [
            _base_p3a_row(obs_tick=1, apply_tick=2, players_online=0 if n <= 2 else 1, unmanned_run="true" if n <= 2 else "false", speed_bps=80.0, ato_phase="cruise"),
            _base_p3a_row(obs_tick=2, apply_tick=3, players_online=0 if n <= 2 else 1, unmanned_run="true" if n <= 2 else "false", speed_bps=0.0, applied_traction=0.0, ato_phase="stopped", station_stop_error_b=0.08, ato_stopped_at_target="true", all_cars_tier1_covered="true"),
        ])
    pregen_rows = [
        _base_p3a_row(obs_tick=i, apply_tick=i + 1, active_consist_count=3, effective_loaded_chunks=3200, tick_ms=14.5 + (i % 10) * 0.4)
        for i in range(1, 1205)
    ]
    _write_csv(log_dir / "3a_reg_3c_pregen_run1.csv", EXPECTED_STAGE3A_COLUMNS, pregen_rows)
    return log_dir, server_log, baseline


def run_self_test(repo_root: Path) -> int:
    tests_run = 0
    tests_passed = 0

    def assert_case(name: str, condition: bool, detail: str = "") -> None:
        nonlocal tests_run, tests_passed
        tests_run += 1
        if condition:
            tests_passed += 1
            print(f"  [PASS] {name}")
        else:
            print(f"  [FAIL] {name} {detail}")

    print("=== verify_phase3a.py --self-test ===")

    # 1. Java <-> Python exact CSV header sync
    hdr = verify_java_header_sync(repo_root)
    assert_case("1. Java<->Python CSV header sync (68 + 30 cols)", hdr.status == "PASS", str(hdr.reasons))

    tmp = Path(tempfile.mkdtemp(prefix="verify_p3a_"))
    try:
        log_dir, srv_log, base_json = _populate_valid_suite(tmp)
        budget_json = repo_root / "config/bullet_train-phase2-perf-budget.json"

        # 2. Full valid suite -> ALL PASS
        res = run_all(log_dir, srv_log, repo_root, base_json, budget_json)
        assert_case("2. Valid full Stage 3A suite -> ALL PASS", all(r.status == "PASS" for r in res), str([(r.gate, r.status, r.reasons) for r in res]))

        # 3. 3A-T1 detects 4M2T not exceeding 2M4T power
        d3 = Path(tempfile.mkdtemp(prefix="p3a_t3_"))
        shutil.copytree(log_dir, d3 / "p")
        for n in (1, 2, 3):
            _write_csv(d3 / "p" / f"3a_t1_2m4t_run{n}.csv", EXPECTED_STAGE3A_COLUMNS, [
                _base_p3a_row(obs_tick=1, apply_tick=2, total_traction_motors=2, active_energized_motors=2, motor_cars=2, trailer_cars=4, drawn_power_w=1040000.0, applied_traction=1.80),
            ])
        r3 = verify_3a_t1(d3 / "p")
        assert_case("3. 3A-T1 catches 4M2T <= 2M4T power/accel", r3.status == "FAIL")
        shutil.rmtree(d3, ignore_errors=True)

        # 4. 3A-T1 catches cross-feeder bridging
        d4 = Path(tempfile.mkdtemp(prefix="p3a_t4_"))
        shutil.copytree(log_dir, d4 / "p")
        _write_csv(d4 / "p" / "3a_t1_4m2t_run1.csv", EXPECTED_STAGE3A_COLUMNS, [
            _base_p3a_row(obs_tick=1, apply_tick=2, panto1_feeder="F_1", panto2_feeder="F_2", bridging_detected="true"),
        ])
        r4 = verify_3a_t1(d4 / "p")
        assert_case("4. 3A-T1 catches cross-feeder bridging_detected=true", r4.status == "FAIL")
        shutil.rmtree(d4, ignore_errors=True)

        # 5. 3A-T2 catches NON_ELECTRIFIED drawing CEE power or injecting virtual nodes
        d5 = Path(tempfile.mkdtemp(prefix="p3a_t5_"))
        shutil.copytree(log_dir, d5 / "p")
        _write_csv(d5 / "p" / "3a_t2_curve_run1.csv", EXPECTED_STAGE3A_COLUMNS, [
            _base_p3a_row(obs_tick=1, apply_tick=2, consist_cars=1, propulsion_mode="NON_ELECTRIFIED", total_traction_motors=0, active_energized_motors=0, total_pantographs=0, high_bypass_active="false", external_drive_powered="true", drawn_power_w=150.0, injected_virtual_nodes=2, bogey_tier="ACTIVE_TILTING", tilt_actual_rad=0.1, speed_bps=25.0),
        ])
        r5 = verify_3a_t2(d5 / "p")
        assert_case("5. 3A-T2 catches NON_ELECTRIFIED CEE power/virtual node leak", r5.status == "FAIL")
        shutil.rmtree(d5, ignore_errors=True)

        # 6. 3A-T2 catches NON_ELECTRIFIED permit_end_s overrun
        d6 = Path(tempfile.mkdtemp(prefix="p3a_t6_"))
        shutil.copytree(log_dir, d6 / "p")
        _write_csv(d6 / "p" / "3a_t2_straight_run1.csv", EXPECTED_STAGE3A_COLUMNS, [
            _base_p3a_row(obs_tick=1, apply_tick=2, consist_cars=1, propulsion_mode="NON_ELECTRIFIED", total_traction_motors=0, active_energized_motors=0, total_pantographs=0, high_bypass_active="true", applied_brake=6.0, drawn_power_w=0.0, injected_virtual_nodes=0, tip_s=905.0, permit_end_s=900.0, bogey_tier="ACTIVE_TILTING", hunting_warning="true", speed_bps=50.0),
        ])
        r6 = verify_3a_t2(d6 / "p")
        assert_case("6. 3A-T2 catches tip_s > permit_end_s violation", r6.status == "FAIL")
        shutil.rmtree(d6, ignore_errors=True)

        # 7. 3A-T3 catches T-car emitting VVVF audio
        d7 = Path(tempfile.mkdtemp(prefix="p3a_t7_"))
        d7.mkdir(exist_ok=True)
        _write_csv(d7 / "3a_t3_vvvf_run1.csv", EXPECTED_STAGE3A_VVVF_COLUMNS, _make_vvvf_rows(corrupt_t_car=True))
        assert_case("7. 3A-T3 catches T-car emitting non-zero VVVF audio", verify_3a_t3(d7).status == "FAIL")
        shutil.rmtree(d7, ignore_errors=True)

        # 8. 3A-T3 catches NON_ELECTRIFIED emitting gear audio
        d8 = Path(tempfile.mkdtemp(prefix="p3a_t8_"))
        d8.mkdir(exist_ok=True)
        _write_csv(d8 / "3a_t3_vvvf_run1.csv", EXPECTED_STAGE3A_VVVF_COLUMNS, _make_vvvf_rows(corrupt_ne_car=True))
        assert_case("8. 3A-T3 catches NON_ELECTRIFIED emitting gear audio", verify_3a_t3(d8).status == "FAIL")
        shutil.rmtree(d8, ignore_errors=True)

        # 9. 3A-T3 catches non-zero server audio overhead
        d9 = Path(tempfile.mkdtemp(prefix="p3a_t9_"))
        d9.mkdir(exist_ok=True)
        _write_csv(d9 / "3a_t3_vvvf_run1.csv", EXPECTED_STAGE3A_VVVF_COLUMNS, _make_vvvf_rows(corrupt_server_ms=True))
        assert_case("9. 3A-T3 catches server_overhead_ms > 0.0", verify_3a_t3(d9).status == "FAIL")
        shutil.rmtree(d9, ignore_errors=True)

        # 10. 3A-T4 catches no-panto EMU applying non-zero traction
        d10 = Path(tempfile.mkdtemp(prefix="p3a_t10_"))
        shutil.copytree(log_dir, d10 / "p")
        _write_csv(d10 / "p" / "3a_t4_no_panto_run1.csv", EXPECTED_STAGE3A_COLUMNS, [
            _base_p3a_row(obs_tick=1, apply_tick=2, total_traction_motors=4, active_energized_motors=0, total_pantographs=0, panto_connected="false", injected_virtual_nodes=0, drawn_power_w=0.0, applied_traction=0.5, applied_brake=6.0),
        ])
        assert_case("10. 3A-T4 catches no-panto EMU applying traction > 0", verify_3a_t4(d10 / "p").status == "FAIL")
        shutil.rmtree(d10, ignore_errors=True)

        # 11. 3A-REG catches ATO stop error 0.25 b > 0.20 b
        d11 = Path(tempfile.mkdtemp(prefix="p3a_t11_"))
        shutil.copytree(log_dir, d11 / "p")
        _write_csv(d11 / "p" / "3a_reg_ato_run1.csv", EXPECTED_STAGE3A_COLUMNS, [
            _base_p3a_row(obs_tick=1, apply_tick=2, speed_bps=0.0, ato_phase="stopped", station_stop_error_b=0.25, ato_stopped_at_target="true"),
        ])
        assert_case("11. 3A-REG catches ATO stop error 0.25 b > 0.20 b", verify_3a_reg(d11 / "p", base_json, budget_json).status == "FAIL")
        shutil.rmtree(d11, ignore_errors=True)

        # 12. Universal invariant catches motion equipment rescan & virtual fallback
        d12 = Path(tempfile.mkdtemp(prefix="p3a_t12_"))
        shutil.copytree(log_dir, d12 / "p")
        _write_csv(d12 / "p" / "3a_t1_4m2t_run1.csv", EXPECTED_STAGE3A_COLUMNS, [
            _base_p3a_row(obs_tick=1, apply_tick=2, speed_bps=20.0, equipment_scan_count=6, panto1_feeder="F_1", panto2_feeder="F_2"),
            _base_p3a_row(obs_tick=2, apply_tick=3, speed_bps=25.0, equipment_scan_count=7, panto1_feeder="F_1", panto2_feeder="F_2"),
        ])
        assert_case("12. Universal invariant catches equipment_scan_count increment during motion", verify_3a_t1(d12 / "p").status == "FAIL")
        shutil.rmtree(d12, ignore_errors=True)

        # 13. Universal invariant catches virtual_equipment_active=true
        d13 = Path(tempfile.mkdtemp(prefix="p3a_t13_"))
        shutil.copytree(log_dir, d13 / "p")
        _write_csv(d13 / "p" / "3a_t1_4m2t_run1.csv", EXPECTED_STAGE3A_COLUMNS, [
            _base_p3a_row(obs_tick=1, apply_tick=2, virtual_equipment_active="true", panto1_feeder="F_1", panto2_feeder="F_2"),
        ])
        assert_case("13. Universal invariant catches virtual_equipment_active=true", verify_3a_t1(d13 / "p").status == "FAIL")
        shutil.rmtree(d13, ignore_errors=True)

        # 14. SERVER-LOG catches unhandled Exception
        bad_log = tmp / "bad.log"
        bad_log.write_text("[12:00:01] [Server thread/ERROR]: java.lang.NullPointerException: boom\n", encoding="utf-8")
        assert_case("14. SERVER-LOG catches Java Exception in latest.log", verify_server_log(bad_log).status == "FAIL")

    finally:
        shutil.rmtree(tmp, ignore_errors=True)

    print(f"\nSelf-test summary: {tests_passed}/{tests_run} PASS")
    return 0 if tests_passed == tests_run else 1


def main() -> int:
    parser = argparse.ArgumentParser(description="Verify Phase 3 Stage 3A CSV & server logs.")
    parser.add_argument("--log-dir", type=Path, default=Path("run/logs/bullet_train/phase3a"))
    parser.add_argument("--server-log", type=Path, default=Path("run/logs/latest.log"))
    parser.add_argument("--baseline", type=Path, default=Path("run/logs/bullet_train/phase2b/2b_t4_baseline_mspt.json"))
    parser.add_argument("--budget", type=Path, default=Path("config/bullet_train-phase2-perf-budget.json"))
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()

    repo_root = Path(__file__).resolve().parent.parent
    if args.self_test:
        return run_self_test(repo_root)

    results = run_all(args.log_dir, args.server_log, repo_root, args.baseline, args.budget)
    print("=== Phase 3 Stage 3A Verification Report ===")
    for r in results:
        print(f"[{r.status:12s}] {r.gate:12s} metrics={json.dumps(r.metrics, ensure_ascii=False)}")
        for reason in r.reasons:
            print(f"    - {reason}")

    if any(r.status == "FAIL" for r in results):
        print("Overall : FAIL")
        return 1
    if any(r.status == "INCONCLUSIVE" for r in results):
        print("Overall : INCONCLUSIVE")
        return 2
    print("Overall : PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())
