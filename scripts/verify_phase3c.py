#!/usr/bin/env python3
"""
Phase 3 Stage 3C automated telemetry & server-log verifier for Create : Bullet Train.

Verifies all Stage 3C gates defined in docs/phase3c_instructions.md:
  - HEADER-SYNC : Exact column parity between Java loggers and Python verifier
  - 3C-T1       : External rolling_stock_profiles /reload dynamic reflection x3 + C_aero motion recalc == 0
  - 3C-T2       : Malformed & out-of-range datapack + VVVF JSON resilience x3 (zero crash, safety invariants intact)
  - 3C-T3       : VVVF default_vvvf_profile + custom external VVVF profile (M-car only, OpenAL pitch clamp, 0 ms server)
  - 3C-T4       : Path A experimental physical roll vs visual roll comparison (cant + tilting x3 each = 12 runs)
  - 3C-REG      : Stage 3A & 3B regression guard (6-car unmanned ATO <= 0.20 b, NON_ELECTRIFIED CEE=0, Stringer+Undo 0/0)
  - SERVER-LOG  : Zero unexpected exceptions / errors / deadlocks / Watchdog warnings in run/logs/latest.log

Usage:
  python scripts/verify_phase3c.py                  # Verify live logs in run/logs/bullet_train/phase3c/
  python scripts/verify_phase3c.py --self-test      # Run built-in synthetic pass/fail unit test suite
"""

from __future__ import annotations

import argparse
import csv
import math
import re
import sys
import tempfile
from dataclasses import dataclass, field
from pathlib import Path
from typing import Dict, List, Optional, Tuple

REPO_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_LOG_DIR = REPO_ROOT / "run" / "logs" / "bullet_train" / "phase3c"
DEFAULT_SERVER_LOG = REPO_ROOT / "run" / "logs" / "latest.log"

DRIVE_HEADER = [
    "obs_tick", "apply_tick", "substep_count", "substeps_applied", "duplicate_substep_count",
    "consist_cars", "players_online", "propulsion_mode", "total_traction_motors", "total_pantographs", "virtual_equipment_active",
    "profile_id", "profile_reload_gen", "profile_motor_power_w", "profile_max_consist_power_w", "profile_op_max_speed_bps",
    "profile_max_tilt_deg", "profile_c_aero_mult", "profile_vvvf_id",
    "c_aero_cached", "c_aero_recalc_motion", "c_aero_recalc_reload",
    "speed_bps", "drawn_power_w", "wire_voltage_v", "applied_traction", "applied_brake",
    "panto_connected", "bridging_detected", "solver_latency_ticks", "main_thread_wait_ns", "injected_virtual_nodes",
    "experimental_physical_roll", "target_roll_deg", "actual_physical_roll_deg", "roll_error_deg", "roll_delta_step_deg",
    "max_coupling_stress", "any_derailed", "glue_frame_aligned", "cant_deg", "tilt_deg",
    "ato_stopped_at_target", "station_stop_error_b", "all_cars_tier1_covered", "tick_ms",
]

EVENT_HEADER = [
    "tick", "test_id", "check_type", "target_id", "reload_gen", "total_profiles", "loaded_count", "skipped_malformed",
    "clamped_fields", "crashed", "b_min_bps2", "overvoltage_cutoff_v", "priority_invariant_ok",
    "effective_motor_power_w", "effective_op_max_speed_bps", "effective_vvvf_pitch_ok",
    "fallback_profile_active", "passed", "notes", "tick_ms",
]

VVVF_HEADER = [
    "client_tick", "sublevel_id", "car_role", "propulsion_mode", "has_traction_motor", "unit_energized",
    "sound_profile", "speed_bps", "traction_ratio", "regen_ratio", "in_tunnel", "phase_tag",
    "motor_layers_instantiated", "motor_offset_x", "motor_offset_y", "motor_offset_z",
    "sound_pos_x", "sound_pos_y", "sound_pos_z",
    "inverter_mode", "inverter_vol", "inverter_pitch", "gear_vol", "gear_pitch",
    "blower_vol", "aero_vol", "tunnel_vol", "disconnect_transient", "re_energize_ramp", "server_overhead_ms",
]

STRINGER_OPS_HEADER = [
    "tick", "test_id", "op_type", "status_code", "success", "connection_mode", "support_mode",
    "wire_height_offset", "route_length_blocks", "max_allowed_distance", "min_curvature_radius",
    "min_span_blocks", "max_span_blocks", "max_chord_horiz_err", "max_chord_vert_err",
    "tunnel_holders_count", "outdoor_holders_count", "holders_placed", "spans_connected",
    "support_blocks_placed", "air_section_inserted", "distinct_feeders_count", "survival_mode",
    "materials_sufficient", "exec_time_ms", "tick_ms", "undo_spans_removed",
    "undo_holders_removed", "undo_supports_removed", "undo_leftover_blocks",
    "undo_leftover_wires", "undo_refund_exact",
]

LOG_ANOMALY_PATTERNS = [
    re.compile(r"Exception\b"),
    re.compile(r"\bError\b"),
    re.compile(r"/ERROR\]"),
    re.compile(r"Deadlock", re.IGNORECASE),
    re.compile(r"Watchdog", re.IGNORECASE),
    re.compile(r"Can't keep up!.*running \d{4,}ms"),
    re.compile(r"ConcurrentModification"),
    re.compile(r"FATAL"),
]

LOG_ALLOWLIST_PATTERNS = [
    re.compile(r"\[main/WARN\] \[mixin/\]: Error loading class:"),
    re.compile(r"Error loading class:.*optional", re.IGNORECASE),
    re.compile(r"Failed to load sound", re.IGNORECASE),
    re.compile(r"\[net\.neoforged\.neoforge\.registries\.DataMapLoader/\]: Object with ID (railways|create_bb):"),
    re.compile(r"\[Server thread/INFO\].*\[tickmeter\]"),
    re.compile(r"\[Phase3C\] Skipping malformed"),
    re.compile(r"\[Phase3C\] Verified malformed"),
    re.compile(r"\[Phase3C\] Sanitized"),
]


@dataclass
class GateResult:
    gate: str
    passed: bool
    summary: str
    errors: List[str] = field(default_factory=list)


def to_bool(v: str) -> bool:
    return str(v).strip().lower() in ("true", "1", "yes")


def to_float(v: str, default: float = 0.0) -> float:
    try:
        x = float(v)
        return x if math.isfinite(x) else default
    except (ValueError, TypeError):
        return default


def to_int(v: str, default: int = 0) -> int:
    try:
        return int(float(v))
    except (ValueError, TypeError):
        return default


def load_csv(path: Path, expected_header: List[str]) -> Tuple[List[Dict[str, str]], List[str]]:
    errors: List[str] = []
    rows: List[Dict[str, str]] = []
    if not path.exists():
        return rows, [f"Missing file: {path}"]
    with path.open("r", encoding="utf-8", newline="") as f:
        reader = csv.reader(f)
        try:
            header = next(reader)
        except StopIteration:
            return rows, [f"Empty CSV: {path.name}"]
        if header != expected_header:
            return rows, [
                f"Header mismatch in {path.name}: got {len(header)} cols, expected {len(expected_header)} cols"
            ]
        for idx, raw in enumerate(reader, start=2):
            if not raw or all(not cell.strip() for cell in raw):
                continue
            if len(raw) != len(expected_header):
                errors.append(f"{path.name}:L{idx} column count {len(raw)} != {len(expected_header)}")
                continue
            rows.append(dict(zip(expected_header, raw)))
    if not rows:
        errors.append(f"No data rows in {path.name}")
    return rows, errors


def extract_java_string_constant(java_file: Path, const_name: str) -> Optional[str]:
    if not java_file.exists():
        return None
    text = java_file.read_text(encoding="utf-8")
    pattern = re.compile(
        r"public\s+static\s+final\s+String\s+" + re.escape(const_name) + r"\s*=\s*(.*?);",
        re.DOTALL,
    )
    m = pattern.search(text)
    if not m:
        return None
    parts = re.findall(r'"([^"]*)"', m.group(1))
    return "".join(parts) if parts else None


def check_header_sync(repo_root: Path) -> GateResult:
    checks = [
        (
            repo_root / "src/main/java/com/example/bullettrain/debug/Phase3cTelemetryLogger.java",
            "DRIVE_CSV_HEADER",
            DRIVE_HEADER,
        ),
        (
            repo_root / "src/main/java/com/example/bullettrain/debug/Phase3cTelemetryLogger.java",
            "EVENT_CSV_HEADER",
            EVENT_HEADER,
        ),
        (
            repo_root / "src/main/java/com/example/bullettrain/client/sound/ClientVvvfSoundManager.java",
            "STAGE3A_CSV_HEADER",
            VVVF_HEADER,
        ),
        (
            repo_root / "src/main/java/com/example/bullettrain/debug/Phase3bTelemetryLogger.java",
            "OPS_HEADER",
            STRINGER_OPS_HEADER,
        ),
    ]
    errors: List[str] = []
    for path, const_name, py_cols in checks:
        java_hdr = extract_java_string_constant(path, const_name)
        if java_hdr is None:
            errors.append(f"Could not extract {const_name} from {path.name}")
            continue
        java_cols = java_hdr.split(",")
        if java_cols != py_cols:
            errors.append(
                f"{path.name}.{const_name} mismatch: Java has {len(java_cols)} cols vs Python {len(py_cols)} cols"
            )
    if errors:
        return GateResult("HEADER-SYNC", False, f"{len(errors)} header mismatch(es)", errors)
    return GateResult(
        "HEADER-SYNC",
        True,
        f"DRIVE({len(DRIVE_HEADER)}) + EVENT({len(EVENT_HEADER)}) + VVVF({len(VVVF_HEADER)}) + STRINGER({len(STRINGER_OPS_HEADER)}) match Java exactly",
    )


def validate_drive_invariants(
    path: Path,
    rows: List[Dict[str, str]],
    require_six_cars: bool = True,
    require_no_panto_dropout: bool = False,
    expected_phys_roll: Optional[bool] = None,
) -> List[str]:
    errs: List[str] = []
    for i, r in enumerate(rows, start=1):
        sub_c = to_int(r["substep_count"])
        sub_a = to_int(r["substeps_applied"])
        dup = to_int(r["duplicate_substep_count"])
        if sub_c != 3 or sub_a != 3 or dup != 0:
            errs.append(f"{path.name}:row{i} bad substeps ({sub_c}/{sub_a}/dup={dup})")
            break
    for i, r in enumerate(rows, start=1):
        if require_six_cars and to_int(r["consist_cars"]) < 6:
            errs.append(f"{path.name}:row{i} consist_cars={r['consist_cars']} < 6")
            break
    if any(to_bool(r["bridging_detected"]) for r in rows):
        errs.append(f"{path.name}: bridging_detected=true")
    max_wait = max((to_int(r["main_thread_wait_ns"]) for r in rows), default=0)
    if max_wait > 1_000_000:
        errs.append(f"{path.name}: main_thread_wait_ns={max_wait} > 1,000,000")
    if any(to_int(r["c_aero_recalc_motion"]) > 0 for r in rows):
        errs.append(f"{path.name}: c_aero_recalc_motion > 0 during motion")
    if require_no_panto_dropout and any(not to_bool(r["panto_connected"]) for r in rows):
        errs.append(f"{path.name}: pantograph dropout detected (panto_connected=false)")
    if expected_phys_roll is not None:
        if any(to_bool(r["experimental_physical_roll"]) != expected_phys_roll for r in rows):
            errs.append(f"{path.name}: experimental_physical_roll did not match expected={expected_phys_roll}")
    return errs


def check_3c_t1(log_dir: Path) -> GateResult:
    """3C-T1: External datapack /reload dynamic reflection x3."""
    before_files = sorted(log_dir.glob("3c_t1_before_run*.csv"))
    after_files = sorted(log_dir.glob("3c_t1_after_run*.csv"))
    errors: List[str] = []

    if len(before_files) < 3 or len(after_files) < 3:
        return GateResult(
            "3C-T1",
            False,
            f"Need >=3 before & >=3 after CSVs (found before={len(before_files)}, after={len(after_files)})",
            [f"Missing 3c_t1_before_run1..3.csv or 3c_t1_after_run1..3.csv in {log_dir}"],
        )

    before_gens: List[int] = []
    after_gens: List[int] = []
    before_powers: List[float] = []
    after_powers: List[float] = []
    before_vmax: List[float] = []
    after_vmax: List[float] = []
    before_caero: List[float] = []
    after_caero: List[float] = []
    after_reload_recalcs = 0

    for idx in range(3):
        bf = before_files[idx]
        af = after_files[idx]
        b_rows, b_err = load_csv(bf, DRIVE_HEADER)
        a_rows, a_err = load_csv(af, DRIVE_HEADER)
        errors.extend(b_err)
        errors.extend(a_err)
        if not b_rows or not a_rows:
            continue

        errors.extend(validate_drive_invariants(bf, b_rows, require_six_cars=True, expected_phys_roll=False))
        errors.extend(validate_drive_invariants(af, a_rows, require_six_cars=True, expected_phys_roll=False))

        bg = max(to_int(r["profile_reload_gen"]) for r in b_rows)
        ag = max(to_int(r["profile_reload_gen"]) for r in a_rows)
        before_gens.append(bg)
        after_gens.append(ag)
        if ag <= bg:
            errors.append(f"Pair {idx+1}: profile_reload_gen did not advance ({bg} -> {ag})")

        bp = to_float(b_rows[-1]["profile_motor_power_w"])
        ap = to_float(a_rows[-1]["profile_motor_power_w"])
        bv = to_float(b_rows[-1]["profile_op_max_speed_bps"])
        av = to_float(a_rows[-1]["profile_op_max_speed_bps"])
        bc = to_float(b_rows[-1]["c_aero_cached"])
        ac = to_float(a_rows[-1]["c_aero_cached"])
        before_powers.append(bp)
        after_powers.append(ap)
        before_vmax.append(bv)
        after_vmax.append(av)
        before_caero.append(bc)
        after_caero.append(ac)

        param_changed = (abs(ap - bp) > 1.0) or (abs(av - bv) > 0.5) or (abs(ac - bc) > 1e-4)
        if not param_changed:
            errors.append(f"Pair {idx+1}: no measurable profile parameter change across /reload")

        b_speed_peak = max(to_float(r["speed_bps"]) for r in b_rows)
        a_speed_peak = max(to_float(r["speed_bps"]) for r in a_rows)
        b_drawn_peak = max(to_float(r["drawn_power_w"]) for r in b_rows)
        a_drawn_peak = max(to_float(r["drawn_power_w"]) for r in a_rows)
        if b_speed_peak < 10.0 or a_speed_peak < 10.0:
            errors.append(f"Pair {idx+1}: train did not reach running speed (before={b_speed_peak:.1f}, after={a_speed_peak:.1f})")
        if abs(a_speed_peak - b_speed_peak) < 1.0 and abs(a_drawn_peak - b_drawn_peak) < 5000.0 and abs(ac - bc) < 1e-4:
            errors.append(f"Pair {idx+1}: no measurable dynamic change after /reload")

        after_reload_recalcs = max(after_reload_recalcs, max(to_int(r["c_aero_recalc_reload"]) for r in a_rows))

    if after_reload_recalcs < 1:
        errors.append("c_aero_recalc_reload never reached >= 1 after /reload (cache did not refresh on reload)")

    passed = not errors
    summary = (
        f"3/3 reload pairs verified; gen {min(before_gens) if before_gens else 0}->{max(after_gens) if after_gens else 0}, "
        f"motor {before_powers[0]/1000:.0f}->{after_powers[0]/1000:.0f}kW, "
        f"vMax {before_vmax[0]:.1f}->{after_vmax[0]:.1f}b/s, C_aero_motion_recalc=0, reload_recalc={after_reload_recalcs}"
        if before_powers and after_powers
        else "Insufficient valid data"
    )
    return GateResult("3C-T1", passed, summary, errors)


def check_3c_t2(log_dir: Path) -> GateResult:
    """3C-T2: Malformed & out-of-range datapack + VVVF JSON resilience x3."""
    files = sorted(log_dir.glob("3c_t2_malformed_run*.csv"))
    errors: List[str] = []
    if len(files) < 3:
        return GateResult(
            "3C-T2",
            False,
            f"Need >=3 malformed-pack validation CSVs (found {len(files)})",
            [f"Missing 3c_t2_malformed_run1..3.csv in {log_dir}"],
        )

    total_skipped = 0
    total_clamped = 0
    min_bmin = 999.0
    max_ov = 0.0

    for f in files[:3]:
        rows, errs = load_csv(f, EVENT_HEADER)
        errors.extend(errs)
        if not rows:
            continue
        r = rows[-1]
        crashed = to_bool(r["crashed"])
        skipped = to_int(r["skipped_malformed"])
        clamped = to_int(r["clamped_fields"])
        bmin = to_float(r["b_min_bps2"])
        ov = to_float(r["overvoltage_cutoff_v"])
        prio = to_bool(r["priority_invariant_ok"])
        vvvf_ok = to_bool(r["effective_vvvf_pitch_ok"])
        fb_ok = to_bool(r["fallback_profile_active"])
        row_pass = to_bool(r["passed"])

        total_skipped += skipped
        total_clamped += clamped
        min_bmin = min(min_bmin, bmin)
        max_ov = max(max_ov, ov)

        if crashed:
            errors.append(f"{f.name}: crashed=true")
        if skipped < 1:
            errors.append(f"{f.name}: skipped_malformed={skipped} < 1")
        if clamped < 1:
            errors.append(f"{f.name}: clamped_fields={clamped} < 1")
        if bmin < 6.0:
            errors.append(f"{f.name}: b_min_bps2={bmin:.3f} < 6.0 (safety invariant weakened!)")
        if ov > 20000.0:
            errors.append(f"{f.name}: overvoltage_cutoff_v={ov:.1f} > 20000.0 (safety invariant weakened!)")
        if not prio:
            errors.append(f"{f.name}: priority_invariant_ok=false")
        if not vvvf_ok:
            errors.append(f"{f.name}: effective_vvvf_pitch_ok=false")
        if not fb_ok:
            errors.append(f"{f.name}: fallback_profile_active=false")
        if not row_pass:
            errors.append(f"{f.name}: passed=false")

    passed = not errors
    summary = (
        f"3/3 malformed suites passed (crashed=0, skipped={total_skipped}, clamped={total_clamped}, "
        f"b_min={min_bmin:.2f}>=6.0, ov={max_ov:.0f}<=20000V)"
    )
    return GateResult("3C-T2", passed, summary, errors)


def check_3c_t3(log_dir: Path) -> GateResult:
    """3C-T3: VVVF default_vvvf_profile + custom external VVVF profile verification."""
    files = sorted(log_dir.glob("3c_t3_vvvf_run*.csv"))
    errors: List[str] = []
    if not files:
        return GateResult(
            "3C-T3",
            False,
            "Missing 3c_t3_vvvf_run1.csv",
            [f"No 3c_t3_vvvf_run*.csv found in {log_dir}"],
        )

    f = files[0]
    rows, errs = load_csv(f, VVVF_HEADER)
    errors.extend(errs)
    if not rows:
        return GateResult("3C-T3", False, "Empty VVVF CSV", errors)

    m_rows = [r for r in rows if r["car_role"] == "M_CAR"]
    t_rows = [r for r in rows if r["car_role"] == "T_CAR"]
    ne_rows = [r for r in rows if r["car_role"] == "NON_ELECTRIFIED"]

    if not m_rows or not t_rows or not ne_rows:
        errors.append(f"{f.name}: missing role rows (M={len(m_rows)}, T={len(t_rows)}, NE={len(ne_rows)})")

    if any(to_float(r["server_overhead_ms"]) > 0.0001 for r in rows):
        errors.append(f"{f.name}: server_overhead_ms > 0.0")

    m_profiles = {r["sound_profile"] for r in m_rows}
    has_external = any(not p.startswith("bullet_train:") and ":" in p for p in m_profiles)
    if len(m_profiles) < 2 or not has_external:
        errors.append(f"{f.name}: expected default + external custom VVVF profile, saw {sorted(m_profiles)}")

    # OpenAL pitch clamping & M-car instantiation check
    for i, r in enumerate(m_rows, start=1):
        if not to_bool(r["motor_layers_instantiated"]):
            errors.append(f"{f.name}: M_CAR row {i} motor_layers_instantiated=false")
            break
        inv_p = to_float(r["inverter_pitch"])
        gear_p = to_float(r["gear_pitch"])
        if inv_p < 0.50 or inv_p > 2.00 or gear_p < 0.50 or gear_p > 2.00:
            errors.append(f"{f.name}: M_CAR row {i} pitch out of OpenAL [0.50, 2.00] (inv={inv_p}, gear={gear_p})")
            break

    m_max_inv = max((to_float(r["inverter_vol"]) for r in m_rows), default=0.0)
    if m_max_inv <= 0.05:
        errors.append(f"{f.name}: M_CAR inverter_vol never activated (max={m_max_inv:.4f})")

    disc_rows = [r for r in m_rows if r["phase_tag"] == "disconnected"]
    if not disc_rows or any(to_float(r["inverter_vol"]) > 0.001 for r in disc_rows):
        errors.append(f"{f.name}: M_CAR disconnect 1-tick cutout failed")

    # T-car & NON_ELECTRIFIED strict silence on motor/gear/blower
    for role_name, subset in (("T_CAR", t_rows), ("NON_ELECTRIFIED", ne_rows)):
        if any(to_bool(r["motor_layers_instantiated"]) for r in subset):
            errors.append(f"{f.name}: {role_name} instantiated motor layers!")
        if any(
            to_float(r["inverter_vol"]) > 0.0
            or to_float(r["gear_vol"]) > 0.0
            or to_float(r["blower_vol"]) > 0.0
            for r in subset
        ):
            errors.append(f"{f.name}: {role_name} emitted non-zero inverter/gear/blower volume!")
        tun_max = max((to_float(r["tunnel_vol"]) for r in subset if to_bool(r["in_tunnel"])), default=0.0)
        if tun_max <= 0.01:
            errors.append(f"{f.name}: {role_name} missing tunnel ambient audio")

    passed = not errors
    summary = f"profiles={sorted(m_profiles)}, M_max_inv={m_max_inv:.3f}, T/NE motor_layers=0, pitch in [0.50,2.00], server=0.0ms"
    return GateResult("3C-T3", passed, summary, errors)


def check_3c_t4(log_dir: Path) -> GateResult:
    """3C-T4: Path A experimental physical roll vs visual roll comparison (4 groups x 3 runs)."""
    groups = [
        ("visual_cant", "3c_t4_visual_cant_run*.csv", False, True),
        ("phys_cant", "3c_t4_phys_cant_run*.csv", True, True),
        ("visual_tilt", "3c_t4_visual_tilt_run*.csv", False, False),
        ("phys_tilt", "3c_t4_phys_tilt_run*.csv", True, False),
    ]
    errors: List[str] = []
    phys_issues: List[str] = []

    vis_max_stress = 0.0
    phys_max_stress = 0.0
    phys_max_err = 0.0
    phys_max_delta = 0.0
    phys_derails = 0
    phys_panto_drops = 0
    phys_glue_aligned_ratio = 0.0
    phys_total_rows = 0
    phys_glue_aligned_rows = 0

    for label, pattern, is_phys, is_electrified in groups:
        files = sorted(log_dir.glob(pattern))
        if len(files) < 3:
            errors.append(f"{label}: need >=3 CSVs matching {pattern} (found {len(files)})")
            continue
        for f in files[:3]:
            rows, errs = load_csv(f, DRIVE_HEADER)
            errors.extend(errs)
            if not rows:
                continue
            if len(rows) < 10:
                errors.append(f"{f.name}: too few rows ({len(rows)} < 10)")
                continue

            # Baseline visual runs MUST pass strict safety gates unconditionally
            if not is_phys:
                errors.extend(
                    validate_drive_invariants(
                        f,
                        rows,
                        require_six_cars=False,
                        require_no_panto_dropout=is_electrified,
                        expected_phys_roll=False,
                    )
                )
                if any(to_bool(r["any_derailed"]) for r in rows):
                    errors.append(f"{f.name}: baseline visual run derailed!")
                st_max = max(to_float(r["max_coupling_stress"]) for r in rows)
                vis_max_stress = max(vis_max_stress, st_max)
                if st_max > 1.5:
                    errors.append(f"{f.name}: baseline visual coupling stress {st_max:.3f} > 1.5")
            else:
                # Physical runs: check basic telemetry integrity & flag alignment (>=90% active rows)
                phys_active_rows = [r for r in rows if to_bool(r["experimental_physical_roll"])]
                if len(phys_active_rows) < max(10, int(0.90 * len(rows))):
                    errors.append(
                        f"{f.name}: experimental_physical_roll active on only {len(phys_active_rows)}/{len(rows)} rows"
                    )
                max_tgt = max(abs(to_float(r["target_roll_deg"])) for r in rows)
                if max_tgt < 0.5:
                    errors.append(f"{f.name}: target_roll_deg never exceeded 0.5 deg (curve/tilt not exercised)")

                derailed = any(to_bool(r["any_derailed"]) for r in rows)
                if derailed:
                    phys_derails += 1
                    phys_issues.append(f"{f.name}: derailed")
                if is_electrified and any(not to_bool(r["panto_connected"]) for r in rows):
                    phys_panto_drops += 1
                    phys_issues.append(f"{f.name}: panto_dropout")
                if any(to_bool(r["bridging_detected"]) for r in rows):
                    phys_issues.append(f"{f.name}: bridging")

                st_max = max(to_float(r["max_coupling_stress"]) for r in rows)
                err_max = max(to_float(r["roll_error_deg"]) for r in rows)
                delta_max = max(to_float(r["roll_delta_step_deg"]) for r in rows)
                phys_max_stress = max(phys_max_stress, st_max)
                phys_max_err = max(phys_max_err, err_max)
                phys_max_delta = max(phys_max_delta, delta_max)

                if st_max > 1.2:
                    phys_issues.append(f"{f.name}: coupling_stress={st_max:.3f}>1.2")
                if delta_max > 2.0:
                    phys_issues.append(f"{f.name}: roll_delta_step={delta_max:.3f}>2.0deg")

                phys_total_rows += len(rows)
                phys_glue_aligned_rows += sum(1 for r in rows if to_bool(r["glue_frame_aligned"]))

    if phys_total_rows > 0:
        phys_glue_aligned_ratio = phys_glue_aligned_rows / phys_total_rows

    verdict = "EXPERIMENTAL_SAFE" if not phys_issues else "ADOPT_VISUAL_ONLY"
    passed = not errors
    summary = (
        f"12/12 runs verified; baseline_vis_stress={vis_max_stress:.3f}; "
        f"phys(derails={phys_derails}, panto_drop={phys_panto_drops}, max_stress={phys_max_stress:.3f}, "
        f"max_err={phys_max_err:.2f}deg, max_step={phys_max_delta:.2f}deg, glue={phys_glue_aligned_ratio*100:.0f}%) "
        f"-> VERDICT={verdict}"
    )
    return GateResult("3C-T4", passed, summary, errors)


def check_3c_reg(log_dir: Path) -> GateResult:
    """3C-REG: Stage 3A & 3B regression guard."""
    errors: List[str] = []

    # 1. Unmanned 6-car EMU ATO stop <= 0.20 b
    ato_files = sorted(log_dir.glob("3c_reg_ato_run*.csv"))
    ato_err_val = float("nan")
    if not ato_files:
        errors.append("Missing 3c_reg_ato_run1.csv")
    else:
        rows, errs = load_csv(ato_files[0], DRIVE_HEADER)
        errors.extend(errs)
        if rows:
            errors.extend(
                validate_drive_invariants(
                    ato_files[0],
                    rows,
                    require_six_cars=True,
                    require_no_panto_dropout=True,
                    expected_phys_roll=False,
                )
            )
            if any(to_int(r["players_online"]) > 0 for r in rows):
                errors.append(f"{ato_files[0].name}: players_online > 0 (must be unmanned run)")
            if any(not to_bool(r["all_cars_tier1_covered"]) for r in rows):
                errors.append(f"{ato_files[0].name}: all_cars_tier1_covered=false")
            stopped_rows = [r for r in rows if to_bool(r["ato_stopped_at_target"])]
            if not stopped_rows:
                errors.append(f"{ato_files[0].name}: ato_stopped_at_target never true")
            else:
                ato_err_val = abs(to_float(stopped_rows[-1]["station_stop_error_b"]))
                if ato_err_val > 0.20:
                    errors.append(f"{ato_files[0].name}: station_stop_error_b={ato_err_val:.4f} > 0.20")

    # 2. NON_ELECTRIFIED CEE bypass == 0 W / 0 virtual nodes
    ne_files = sorted(log_dir.glob("3c_reg_non_elec_run*.csv"))
    if not ne_files:
        errors.append("Missing 3c_reg_non_elec_run1.csv")
    else:
        rows, errs = load_csv(ne_files[0], DRIVE_HEADER)
        errors.extend(errs)
        if rows:
            errors.extend(
                validate_drive_invariants(
                    ne_files[0],
                    rows,
                    require_six_cars=False,
                    require_no_panto_dropout=False,
                    expected_phys_roll=False,
                )
            )
            ne_rows = [r for r in rows if r["propulsion_mode"] == "NON_ELECTRIFIED"]
            if len(ne_rows) < max(1, int(0.95 * len(rows))):
                errors.append(f"{ne_files[0].name}: propulsion_mode != NON_ELECTRIFIED ({len(ne_rows)}/{len(rows)})")
            if any(to_float(r["speed_bps"]) > 0.1 and r["propulsion_mode"] != "NON_ELECTRIFIED" for r in rows):
                errors.append(f"{ne_files[0].name}: moving row had propulsion_mode != NON_ELECTRIFIED")
            if any(abs(to_float(r["drawn_power_w"])) > 1e-3 for r in rows):
                errors.append(f"{ne_files[0].name}: NON_ELECTRIFIED drew CEE power > 0")
            if any(to_int(r["injected_virtual_nodes"]) > 0 for r in rows):
                errors.append(f"{ne_files[0].name}: NON_ELECTRIFIED injected virtual CEE nodes > 0")

    # 3. Stage 3B Catenary Stringer deploy + Undo 0/0 leftovers
    str_files = sorted(log_dir.glob("3c_reg_stringer_run*.csv"))
    if not str_files:
        errors.append("Missing 3c_reg_stringer_run1.csv")
    else:
        rows, errs = load_csv(str_files[0], STRINGER_OPS_HEADER)
        errors.extend(errs)
        if rows:
            deploy_ok = any(r["op_type"] == "DEPLOY" and to_bool(r["success"]) and to_int(r["spans_connected"]) >= 1 for r in rows)
            undo_rows = [r for r in rows if r["op_type"] == "UNDO" and to_bool(r["success"])]
            if not deploy_ok:
                errors.append(f"{str_files[0].name}: no successful DEPLOY row")
            if not undo_rows:
                errors.append(f"{str_files[0].name}: no successful UNDO row")
            else:
                u = undo_rows[-1]
                if to_int(u["undo_leftover_blocks"]) != 0 or to_int(u["undo_leftover_wires"]) != 0 or not to_bool(u["undo_refund_exact"]):
                    errors.append(
                        f"{str_files[0].name}: UNDO leftovers/refund failed "
                        f"(blocks={u['undo_leftover_blocks']}, wires={u['undo_leftover_wires']}, refund={u['undo_refund_exact']})"
                    )

    passed = not errors
    summary = (
        f"ATO unmanned 6-car err={ato_err_val:.4f}b<=0.20b, NON_ELECTRIFIED=0W/0vnodes, Stringer deploy+Undo=0/0"
        if passed
        else f"{len(errors)} regression issue(s)"
    )
    return GateResult("3C-REG", passed, summary, errors)


def check_server_log(server_log: Path) -> GateResult:
    if not server_log.exists():
        return GateResult("SERVER-LOG", False, f"Missing server log: {server_log}", [f"File not found: {server_log}"])
    anomalies: List[str] = []
    lines = server_log.read_text(encoding="utf-8", errors="replace").splitlines()
    for idx, line in enumerate(lines, start=1):
        if any(p.search(line) for p in LOG_ALLOWLIST_PATTERNS):
            continue
        if any(p.search(line) for p in LOG_ANOMALY_PATTERNS):
            anomalies.append(f"L{idx}: {line[:180]}")
            if len(anomalies) >= 15:
                break
    if anomalies:
        return GateResult("SERVER-LOG", False, f"{len(anomalies)} anomaly line(s) in {server_log.name}", anomalies)
    return GateResult("SERVER-LOG", True, f"0 anomalies across {len(lines)} lines in {server_log.name}")


# =============================================================================
# Synthetic Self-Test Suite (--self-test)
# =============================================================================

def _make_drive_row(**overrides) -> Dict[str, str]:
    base = {
        "obs_tick": "100", "apply_tick": "101", "substep_count": "3", "substeps_applied": "3", "duplicate_substep_count": "0",
        "consist_cars": "6", "players_online": "0", "propulsion_mode": "ELECTRIFIED_EMU", "total_traction_motors": "4",
        "total_pantographs": "2", "virtual_equipment_active": "false",
        "profile_id": "bullet_train:hsr_emu_default", "profile_reload_gen": "1", "profile_motor_power_w": "275000.0",
        "profile_max_consist_power_w": "1100000.0", "profile_op_max_speed_bps": "80.00", "profile_max_tilt_deg": "0.000",
        "profile_c_aero_mult": "1.0000", "profile_vvvf_id": "bullet_train:vvvf_sic_hsr",
        "c_aero_cached": "0.01200", "c_aero_recalc_motion": "0", "c_aero_recalc_reload": "0",
        "speed_bps": "75.0000", "drawn_power_w": "820000.0", "wire_voltage_v": "11850.0", "applied_traction": "1.2000",
        "applied_brake": "0.0000", "panto_connected": "true", "bridging_detected": "false", "solver_latency_ticks": "1",
        "main_thread_wait_ns": "120", "injected_virtual_nodes": "4",
        "experimental_physical_roll": "false", "target_roll_deg": "0.0000", "actual_physical_roll_deg": "0.0000",
        "roll_error_deg": "0.0000", "roll_delta_step_deg": "0.0000", "max_coupling_stress": "0.18000",
        "any_derailed": "false", "glue_frame_aligned": "false", "cant_deg": "0.0000", "tilt_deg": "0.0000",
        "ato_stopped_at_target": "false", "station_stop_error_b": "0.0000", "all_cars_tier1_covered": "true", "tick_ms": "3.200",
    }
    base.update({k: str(v) for k, v in overrides.items()})
    return base


def _write_csv(path: Path, header: List[str], rows: List[Dict[str, str]]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8", newline="") as f:
        w = csv.writer(f)
        w.writerow(header)
        for r in rows:
            w.writerow([r[col] for col in header])


def _populate_clean_fixture(base_dir: Path, server_log: Path) -> None:
    # 3C-T1 before & after x3
    for run in (1, 2, 3):
        _write_csv(
            base_dir / f"3c_t1_before_run{run}.csv",
            DRIVE_HEADER,
            [_make_drive_row(obs_tick=100 + i, apply_tick=101 + i, profile_reload_gen=1, profile_motor_power_w="275000.0",
                             profile_op_max_speed_bps="80.00", c_aero_cached="0.01200", speed_bps="78.0", drawn_power_w="850000.0")
             for i in range(12)],
        )
        _write_csv(
            base_dir / f"3c_t1_after_run{run}.csv",
            DRIVE_HEADER,
            [_make_drive_row(obs_tick=200 + i, apply_tick=201 + i, profile_id="custom_pack:shinkansen_n700s",
                             profile_reload_gen=2, profile_motor_power_w="320000.0", profile_op_max_speed_bps="60.00",
                             profile_c_aero_mult="0.8500", c_aero_cached="0.01020", c_aero_recalc_reload="1",
                             speed_bps="59.8", drawn_power_w="620000.0")
             for i in range(12)],
        )

    # 3C-T2 malformed x3
    for run in (1, 2, 3):
        _write_csv(
            base_dir / f"3c_t2_malformed_run{run}.csv",
            EVENT_HEADER,
            [{
                "tick": "500", "test_id": "3c_t2_malformed", "check_type": "malformed_and_clamps",
                "target_id": "test_malformed:suite", "reload_gen": "3", "total_profiles": "4",
                "loaded_count": "3", "skipped_malformed": "2", "clamped_fields": "14", "crashed": "false",
                "b_min_bps2": "6.000", "overvoltage_cutoff_v": "20000.0", "priority_invariant_ok": "true",
                "effective_motor_power_w": "2000000.0", "effective_op_max_speed_bps": "90.00",
                "effective_vvvf_pitch_ok": "true", "fallback_profile_active": "true", "passed": "true",
                "notes": "syntax_skipped;extreme_clamped(14)", "tick_ms": "2.400",
            }],
        )

    # 3C-T3 VVVF cycle
    vvvf_rows: List[Dict[str, str]] = []
    for i in range(6):
        prof = "bullet_train:vvvf_sic_hsr" if i < 3 else "custom_pack:vvvf_custom_igbt"
        tag = "disconnected" if i == 1 else ("tunnel" if i == 2 else "traction")
        in_tun = "true" if i == 2 else "false"
        m_inv = "0.0000" if i == 1 else "0.7500"
        tun_v = "0.5500" if i == 2 else "0.0000"
        vvvf_rows.append({
            "client_tick": str(i + 1), "sublevel_id": "m_car_01", "car_role": "M_CAR", "propulsion_mode": "ELECTRIFIED_EMU",
            "has_traction_motor": "true", "unit_energized": "false" if i == 1 else "true", "sound_profile": prof,
            "speed_bps": "65.0", "traction_ratio": "0.8", "regen_ratio": "0.0", "in_tunnel": in_tun, "phase_tag": tag,
            "motor_layers_instantiated": "true", "motor_offset_x": "1.0", "motor_offset_y": "-0.5", "motor_offset_z": "0.25",
            "sound_pos_x": "10.0", "sound_pos_y": "-58.5", "sound_pos_z": "-9.7", "inverter_mode": "one_pulse",
            "inverter_vol": m_inv, "inverter_pitch": "1.2500", "gear_vol": "0.6000", "gear_pitch": "1.3000",
            "blower_vol": "0.0000" if i == 1 else "0.4500", "aero_vol": "0.4000", "tunnel_vol": tun_v,
            "disconnect_transient": "true" if i == 1 else "false", "re_energize_ramp": "1.0000", "server_overhead_ms": "0.0000",
        })
        for role, pmode in (("T_CAR", "ELECTRIFIED_EMU"), ("NON_ELECTRIFIED", "NON_ELECTRIFIED")):
            vvvf_rows.append({
                "client_tick": str(i + 1), "sublevel_id": role.lower(), "car_role": role, "propulsion_mode": pmode,
                "has_traction_motor": "false", "unit_energized": "false", "sound_profile": prof,
                "speed_bps": "65.0", "traction_ratio": "0.0", "regen_ratio": "0.0", "in_tunnel": in_tun, "phase_tag": tag,
                "motor_layers_instantiated": "false", "motor_offset_x": "0.0", "motor_offset_y": "0.0", "motor_offset_z": "0.0",
                "sound_pos_x": "10.0", "sound_pos_y": "-58.0", "sound_pos_z": "-10.0", "inverter_mode": "off",
                "inverter_vol": "0.0000", "inverter_pitch": "1.0000", "gear_vol": "0.0000", "gear_pitch": "1.0000",
                "blower_vol": "0.0000", "aero_vol": "0.4000", "tunnel_vol": tun_v,
                "disconnect_transient": "false", "re_energize_ramp": "0.0000", "server_overhead_ms": "0.0000",
            })
    _write_csv(base_dir / "3c_t3_vvvf_run1.csv", VVVF_HEADER, vvvf_rows)

    # 3C-T4 visual & physical cant + tilt x3 each
    for run in (1, 2, 3):
        for prefix, is_phys, is_elec in (
            ("3c_t4_visual_cant", False, True),
            ("3c_t4_phys_cant", True, True),
            ("3c_t4_visual_tilt", False, False),
            ("3c_t4_phys_tilt", True, False),
        ):
            rows = [
                _make_drive_row(
                    obs_tick=300 + i, apply_tick=301 + i,
                    propulsion_mode="ELECTRIFIED_EMU" if is_elec else "NON_ELECTRIFIED",
                    panto_connected="true" if is_elec else "false",
                    drawn_power_w="500000.0" if is_elec else "0.0",
                    injected_virtual_nodes="4" if is_elec else "0",
                    experimental_physical_roll="true" if is_phys else "false",
                    target_roll_deg="10.0000" if is_elec else "6.0000",
                    actual_physical_roll_deg=("9.8000" if is_elec else "5.9000") if is_phys else "0.0000",
                    roll_error_deg="0.2000" if is_phys else "0.0000",
                    roll_delta_step_deg="0.1500" if is_phys else "0.0000",
                    max_coupling_stress="0.32000" if is_phys else "0.21000",
                    any_derailed="false",
                    glue_frame_aligned="true" if is_phys else "false",
                    cant_deg="10.0000" if is_elec else "0.0000",
                    tilt_deg="0.0000" if is_elec else "6.0000",
                )
                for i in range(15)
            ]
            _write_csv(base_dir / f"{prefix}_run{run}.csv", DRIVE_HEADER, rows)

    # 3C-REG
    _write_csv(
        base_dir / "3c_reg_ato_run1.csv",
        DRIVE_HEADER,
        [
            _make_drive_row(obs_tick=400 + i, apply_tick=401 + i, speed_bps=str(max(0.0, 20.0 - i * 2.0)),
                            ato_stopped_at_target="true" if i == 11 else "false",
                            station_stop_error_b="0.0620" if i == 11 else "5.0000")
            for i in range(12)
        ],
    )
    _write_csv(
        base_dir / "3c_reg_non_elec_run1.csv",
        DRIVE_HEADER,
        [
            _make_drive_row(obs_tick=450 + i, apply_tick=451 + i, consist_cars="1",
                            propulsion_mode="NON_ELECTRIFIED", total_traction_motors="0", total_pantographs="0",
                            drawn_power_w="0.0", panto_connected="false", injected_virtual_nodes="0", speed_bps="48.0")
            for i in range(10)
        ],
    )
    _write_csv(
        base_dir / "3c_reg_stringer_run1.csv",
        STRINGER_OPS_HEADER,
        [
            {
                "tick": "600", "test_id": "3c_reg_stringer", "op_type": "DEPLOY", "status_code": "OK", "success": "true",
                "connection_mode": "NORMAL", "support_mode": "HOLDER_ONLY", "wire_height_offset": "6",
                "route_length_blocks": "64.0", "max_allowed_distance": "256.0", "min_curvature_radius": "9999.0",
                "min_span_blocks": "32.0", "max_span_blocks": "32.0", "max_chord_horiz_err": "0.000", "max_chord_vert_err": "0.000",
                "tunnel_holders_count": "0", "outdoor_holders_count": "3", "holders_placed": "3", "spans_connected": "2",
                "support_blocks_placed": "0", "air_section_inserted": "false", "distinct_feeders_count": "1",
                "survival_mode": "false", "materials_sufficient": "true", "exec_time_ms": "1.2", "tick_ms": "2.8",
                "undo_spans_removed": "0", "undo_holders_removed": "0", "undo_supports_removed": "0",
                "undo_leftover_blocks": "0", "undo_leftover_wires": "0", "undo_refund_exact": "true",
            },
            {
                "tick": "610", "test_id": "3c_reg_stringer", "op_type": "UNDO", "status_code": "OK", "success": "true",
                "connection_mode": "NORMAL", "support_mode": "HOLDER_ONLY", "wire_height_offset": "6",
                "route_length_blocks": "64.0", "max_allowed_distance": "256.0", "min_curvature_radius": "9999.0",
                "min_span_blocks": "32.0", "max_span_blocks": "32.0", "max_chord_horiz_err": "0.000", "max_chord_vert_err": "0.000",
                "tunnel_holders_count": "0", "outdoor_holders_count": "0", "holders_placed": "0", "spans_connected": "0",
                "support_blocks_placed": "0", "air_section_inserted": "false", "distinct_feeders_count": "0",
                "survival_mode": "false", "materials_sufficient": "true", "exec_time_ms": "0.8", "tick_ms": "2.5",
                "undo_spans_removed": "2", "undo_holders_removed": "3", "undo_supports_removed": "0",
                "undo_leftover_blocks": "0", "undo_leftover_wires": "0", "undo_refund_exact": "true",
            },
        ],
    )

    server_log.write_text(
        "[23:00:00] [Server thread/INFO] [bullet_train/]: [Phase3C] Initialized Create : Bullet Train (bullet_train)\n"
        "[23:00:05] [Server thread/WARN] [bullet_train/]: [Phase3C] Skipping malformed rolling_stock_profile test:broken: syntax error\n"
        "[23:00:06] [Server thread/INFO] [bullet_train/]: [Phase3C] Reloaded rolling_stock_profiles (gen=2, total=4, loaded=3, skipped=1, clamped=4)\n",
        encoding="utf-8",
    )


def run_self_test() -> int:
    tests_run = 0
    tests_failed = 0

    def assert_case(name: str, condition: bool, detail: str = "") -> None:
        nonlocal tests_run, tests_failed
        tests_run += 1
        if condition:
            print(f"  [PASS] {name}")
        else:
            tests_failed += 1
            print(f"  [FAIL] {name}: {detail}")

    print("=== verify_phase3c.py --self-test ===")

    # 1. Java <-> Python header sync
    hs = check_header_sync(REPO_ROOT)
    assert_case("1. HEADER-SYNC matches live Java loggers", hs.passed, "; ".join(hs.errors))

    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)

        # 2. Clean all-PASS suite
        clean_dir = root / "clean"
        clean_log = root / "clean_latest.log"
        _populate_clean_fixture(clean_dir, clean_log)
        for idx, (label, fn) in enumerate(
            [
                ("2. Clean 3C-T1 PASS", lambda: check_3c_t1(clean_dir)),
                ("3. Clean 3C-T2 PASS", lambda: check_3c_t2(clean_dir)),
                ("4. Clean 3C-T3 PASS", lambda: check_3c_t3(clean_dir)),
                ("5. Clean 3C-T4 PASS (EXPERIMENTAL_SAFE)", lambda: check_3c_t4(clean_dir)),
                ("6. Clean 3C-REG PASS", lambda: check_3c_reg(clean_dir)),
                ("7. Clean SERVER-LOG PASS (1-line WARN allowed)", lambda: check_server_log(clean_log)),
            ]
        ):
            res = fn()
            ok = res.passed and ("EXPERIMENTAL_SAFE" in res.summary if "EXPERIMENTAL_SAFE" in label else True)
            assert_case(label, ok, f"{res.summary} | {res.errors}")

        # 8. 3C-T1 rejects motion C_aero recalculation > 0
        t1_bad = root / "t1_bad"
        _populate_clean_fixture(t1_bad, root / "l1.log")
        _write_csv(
            t1_bad / "3c_t1_after_run1.csv",
            DRIVE_HEADER,
            [_make_drive_row(profile_reload_gen=2, profile_motor_power_w="320000.0", c_aero_recalc_motion="1", c_aero_recalc_reload="1")
             for _ in range(12)],
        )
        res = check_3c_t1(t1_bad)
        assert_case("8. 3C-T1 detects c_aero_recalc_motion > 0", not res.passed, res.summary)

        # 9. 3C-T1 rejects missing reload_gen increment
        t1_nogen = root / "t1_nogen"
        _populate_clean_fixture(t1_nogen, root / "l2.log")
        _write_csv(
            t1_nogen / "3c_t1_after_run2.csv",
            DRIVE_HEADER,
            [_make_drive_row(profile_reload_gen=1, profile_motor_power_w="320000.0", c_aero_recalc_reload="1")
             for _ in range(12)],
        )
        res = check_3c_t1(t1_nogen)
        assert_case("9. 3C-T1 detects static reload_gen", not res.passed, res.summary)

        # 10. 3C-T2 rejects weakened b_min (< 6.0)
        t2_bmin = root / "t2_bmin"
        _populate_clean_fixture(t2_bmin, root / "l3.log")
        _write_csv(
            t2_bmin / "3c_t2_malformed_run1.csv",
            EVENT_HEADER,
            [{
                "tick": "500", "test_id": "3c_t2_malformed", "check_type": "malformed_and_clamps",
                "target_id": "test", "reload_gen": "3", "total_profiles": "4", "loaded_count": "3",
                "skipped_malformed": "2", "clamped_fields": "10", "crashed": "false",
                "b_min_bps2": "5.500", "overvoltage_cutoff_v": "20000.0", "priority_invariant_ok": "true",
                "effective_motor_power_w": "2000000.0", "effective_op_max_speed_bps": "90.00",
                "effective_vvvf_pitch_ok": "true", "fallback_profile_active": "true", "passed": "true",
                "notes": "weak_bmin", "tick_ms": "2.4",
            }],
        )
        res = check_3c_t2(t2_bmin)
        assert_case("10. 3C-T2 detects weakened b_min < 6.0", not res.passed, res.summary)

        # 11. 3C-T2 rejects weakened overvoltage (> 20,000 V)
        t2_ov = root / "t2_ov"
        _populate_clean_fixture(t2_ov, root / "l4.log")
        _write_csv(
            t2_ov / "3c_t2_malformed_run2.csv",
            EVENT_HEADER,
            [{
                "tick": "500", "test_id": "3c_t2_malformed", "check_type": "malformed_and_clamps",
                "target_id": "test", "reload_gen": "3", "total_profiles": "4", "loaded_count": "3",
                "skipped_malformed": "2", "clamped_fields": "10", "crashed": "false",
                "b_min_bps2": "6.000", "overvoltage_cutoff_v": "25000.0", "priority_invariant_ok": "true",
                "effective_motor_power_w": "2000000.0", "effective_op_max_speed_bps": "90.00",
                "effective_vvvf_pitch_ok": "true", "fallback_profile_active": "true", "passed": "true",
                "notes": "weak_ov", "tick_ms": "2.4",
            }],
        )
        res = check_3c_t2(t2_ov)
        assert_case("11. 3C-T2 detects weakened overvoltage > 20000 V", not res.passed, res.summary)

        # 12. 3C-T3 rejects T-car VVVF leakage
        t3_leak = root / "t3_leak"
        _populate_clean_fixture(t3_leak, root / "l5.log")
        rows, _ = load_csv(t3_leak / "3c_t3_vvvf_run1.csv", VVVF_HEADER)
        for r in rows:
            if r["car_role"] == "T_CAR":
                r["inverter_vol"] = "0.2500"
                break
        _write_csv(t3_leak / "3c_t3_vvvf_run1.csv", VVVF_HEADER, rows)
        res = check_3c_t3(t3_leak)
        assert_case("12. 3C-T3 detects T-car inverter audio leak", not res.passed, res.summary)

        # 13. 3C-T4 reports ADOPT_VISUAL_ONLY when physical roll suffers panto dropout
        t4_visonly = root / "t4_visonly"
        _populate_clean_fixture(t4_visonly, root / "l6.log")
        rows, _ = load_csv(t4_visonly / "3c_t4_phys_cant_run1.csv", DRIVE_HEADER)
        rows[5]["panto_connected"] = "false"
        _write_csv(t4_visonly / "3c_t4_phys_cant_run1.csv", DRIVE_HEADER, rows)
        res = check_3c_t4(t4_visonly)
        assert_case(
            "13. 3C-T4 outputs VERDICT=ADOPT_VISUAL_ONLY on physical panto dropout",
            res.passed and "VERDICT=ADOPT_VISUAL_ONLY" in res.summary,
            res.summary,
        )

        # 14. 3C-T4 FAILS if baseline visual run derails
        t4_visfail = root / "t4_visfail"
        _populate_clean_fixture(t4_visfail, root / "l7.log")
        rows, _ = load_csv(t4_visfail / "3c_t4_visual_cant_run1.csv", DRIVE_HEADER)
        rows[3]["any_derailed"] = "true"
        _write_csv(t4_visfail / "3c_t4_visual_cant_run1.csv", DRIVE_HEADER, rows)
        res = check_3c_t4(t4_visfail)
        assert_case("14. 3C-T4 fails on baseline visual derailment", not res.passed, res.summary)

        # 15. 3C-REG rejects ATO error > 0.20 b
        reg_ato = root / "reg_ato"
        _populate_clean_fixture(reg_ato, root / "l8.log")
        rows, _ = load_csv(reg_ato / "3c_reg_ato_run1.csv", DRIVE_HEADER)
        rows[-1]["station_stop_error_b"] = "0.2500"
        _write_csv(reg_ato / "3c_reg_ato_run1.csv", DRIVE_HEADER, rows)
        res = check_3c_reg(reg_ato)
        assert_case("15. 3C-REG detects ATO error > 0.20 b", not res.passed, res.summary)

        # 16. SERVER-LOG detects unhandled ERROR / Exception
        bad_log = root / "bad_latest.log"
        bad_log.write_text(
            "[23:00:00] [Server thread/ERROR] [net.minecraft/]: java.lang.NullPointerException: boom\n",
            encoding="utf-8",
        )
        res = check_server_log(bad_log)
        assert_case("16. SERVER-LOG detects ERROR/Exception", not res.passed, res.summary)

    print(f"=== Self-test complete: {tests_run - tests_failed}/{tests_run} PASS ===")
    return 0 if tests_failed == 0 else 1


def main() -> int:
    parser = argparse.ArgumentParser(description="Verify Phase 3 Stage 3C telemetry and server logs.")
    parser.add_argument("--log-dir", type=Path, default=DEFAULT_LOG_DIR)
    parser.add_argument("--server-log", type=Path, default=DEFAULT_SERVER_LOG)
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()

    if args.self_test:
        return run_self_test()

    results = [
        check_header_sync(REPO_ROOT),
        check_3c_t1(args.log_dir),
        check_3c_t2(args.log_dir),
        check_3c_t3(args.log_dir),
        check_3c_t4(args.log_dir),
        check_3c_reg(args.log_dir),
        check_server_log(args.server_log),
    ]

    all_pass = True
    print("=== Phase 3 Stage 3C Verification Report ===")
    for res in results:
        status = "PASS" if res.passed else "FAIL"
        print(f"[{status}] {res.gate:12s} | {res.summary}")
        if not res.passed:
            all_pass = False
            for err in res.errors[:10]:
                print(f"         - {err}")
    print(f"=== Overall: {'ALL PASS' if all_pass else 'FAILED'} ===")
    return 0 if all_pass else 1


if __name__ == "__main__":
    sys.exit(main())
