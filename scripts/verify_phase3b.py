#!/usr/bin/env python3
"""
Phase 3 Stage 3B automated telemetry & server-log verifier for Create : Bullet Train.

Verifies all Stage 3B gates defined in docs/phase3b_instructions.md:
  - HEADER-SYNC : Exact column parity between Java loggers and Python verifier
  - 3B-T1       : Straight & curved/canted adaptive deployment + 6-car EMU zero-dropout runs
  - 3B-T2       : Air-section automatic galvanic separation + 2-stage BBM zero-bridging runs
  - 3B-T3       : 3 support modes (HOLDER_ONLY / SINGLE_MAST / AUTO_TUNNEL), survival refusal & Undo
  - 3B-T4       : Max deploy distance (256 b) load spike & over-limit (>256 b) safe refusal
  - 3B-REG      : Stage 3A regression guard (6-car EMU, NON_ELECTRIFIED CEE=0, ATO <= 0.20 b)
  - SERVER-LOG  : Zero unexpected exceptions / deadlocks / Watchdog warnings in run/logs/latest.log

Usage:
  python scripts/verify_phase3b.py                  # Verify live logs in run/logs/bullet_train/phase3b/
  python scripts/verify_phase3b.py --self-test      # Run built-in synthetic pass/fail unit test suite
"""

from __future__ import annotations

import argparse
import csv
import glob
import os
import re
import sys
import tempfile
from dataclasses import dataclass, field
from pathlib import Path
from typing import Dict, List, Optional, Tuple

REPO_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_LOG_DIR = REPO_ROOT / "run" / "logs" / "bullet_train" / "phase3b"
DEFAULT_SERVER_LOG = REPO_ROOT / "run" / "logs" / "latest.log"

OPS_HEADER = [
    "tick", "test_id", "op_type", "status_code", "success", "connection_mode", "support_mode",
    "wire_height_offset", "route_length_blocks", "max_allowed_distance", "min_curvature_radius",
    "min_span_blocks", "max_span_blocks", "max_chord_horiz_err", "max_chord_vert_err",
    "tunnel_holders_count", "outdoor_holders_count", "holders_placed", "spans_connected",
    "support_blocks_placed", "air_section_inserted", "distinct_feeders_count", "survival_mode",
    "materials_sufficient", "exec_time_ms", "tick_ms", "undo_spans_removed",
    "undo_holders_removed", "undo_supports_removed", "undo_leftover_blocks",
    "undo_leftover_wires", "undo_refund_exact",
]

DRIVE_HEADER = [
    "obs_tick", "apply_tick", "cmd_id", "cmd_gen", "cmd_status", "substep_count",
    "substeps_applied", "duplicate_substep_count", "consist_cars", "players_online",
    "unmanned_run", "speed_bps", "tip_s", "tail_s", "permit_end_s", "d_ready", "env_v",
    "all_cars_tier1_covered", "sticky_permit_revoked", "active_control_layer",
    "applied_traction", "applied_brake", "effective_decel_bps2", "propulsion_mode",
    "total_traction_motors", "active_energized_motors", "motor_cars", "trailer_cars",
    "total_pantographs", "virtual_equipment_active", "equipment_scan_count",
    "high_bypass_active", "external_drive_powered", "non_electrified_clamped",
    "circuit_gen", "result_gen", "result_age_ticks", "result_valid", "bridging_detected",
    "panto_connected", "tie_breaker_closed", "hv_energized_units", "injected_virtual_nodes",
    "panto1_feeder", "panto1_state", "panto2_feeder", "panto2_state", "wire_voltage_v",
    "drawn_power_w", "regen_brake_bps2", "regen_injected_w", "regen_accepted_w",
    "cee_solve_ms", "main_thread_wait_ns", "solver_latency_ticks", "bogey_tier",
    "curve_speed_limit_bps", "hunting_speed_cap_bps", "effective_speed_limit_bps",
    "tilt_actual_rad", "hunting_warning", "ato_phase", "station_stop_error_b",
    "ato_stopped_at_target", "active_consist_count", "effective_loaded_chunks", "tick_ms",
    "bench_tag",
]

LOG_ANOMALY_PATTERNS = [
    re.compile(r"Exception\b"),
    re.compile(r"\bError\b"),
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
    re.compile(r"ERROR.*Unrecognized", re.IGNORECASE),
    re.compile(r"\[Phase3B\].*Deploy rejected"),
    re.compile(r"\[Phase3B\].*Survival SHORT test"),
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
        return float(v)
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
                f"{path.name}: header mismatch (got {len(header)} cols, expected {len(expected_header)})"
            ]
        for lineno, raw in enumerate(reader, start=2):
            if not raw:
                continue
            if len(raw) != len(expected_header):
                errors.append(f"{path.name}:{lineno}: col count {len(raw)} != {len(expected_header)}")
                continue
            rows.append(dict(zip(expected_header, raw)))
    if not rows:
        errors.append(f"{path.name}: no data rows")
    return rows, errors


def extract_java_header(java_path: Path, field_name: str) -> Optional[List[str]]:
    if not java_path.exists():
        return None
    text = java_path.read_text(encoding="utf-8")
    m = re.search(
        rf"public\s+static\s+final\s+String\s+{re.escape(field_name)}\s*=\s*(.*?);",
        text,
        re.DOTALL,
    )
    if not m:
        return None
    literals = re.findall(r'"([^"]*)"', m.group(1))
    joined = "".join(literals)
    return [c.strip() for c in joined.split(",") if c.strip()]


def verify_header_sync() -> GateResult:
    errors: List[str] = []
    ops_java = extract_java_header(
        REPO_ROOT / "src/main/java/com/example/bullettrain/debug/Phase3bTelemetryLogger.java",
        "OPS_HEADER",
    )
    drive_java = extract_java_header(
        REPO_ROOT / "src/main/java/com/example/bullettrain/debug/Phase3aTelemetryLogger.java",
        "HEADER",
    )
    if ops_java is None:
        errors.append("Could not parse Phase3bTelemetryLogger.OPS_HEADER")
    elif ops_java != OPS_HEADER:
        errors.append(f"OPS_HEADER drift: Java({len(ops_java)}) != Python({len(OPS_HEADER)})")

    if drive_java is None:
        errors.append("Could not parse Phase3aTelemetryLogger.HEADER")
    elif drive_java != DRIVE_HEADER:
        errors.append(f"DRIVE_HEADER drift: Java({len(drive_java)}) != Python({len(DRIVE_HEADER)})")

    return GateResult(
        "HEADER-SYNC",
        not errors,
        f"OPS({len(OPS_HEADER)} cols) + DRIVE({len(DRIVE_HEADER)} cols) exact parity"
        if not errors
        else "; ".join(errors),
        errors,
    )


def check_drive_invariants(name: str, rows: List[Dict[str, str]], errors: List[str]) -> None:
    for i, r in enumerate(rows):
        if to_int(r["substep_count"]) != 3 or to_int(r["substeps_applied"]) != 3 or to_int(r["duplicate_substep_count"]) != 0:
            errors.append(f"{name}[{i}]: substep invariant violated ({r['substep_count']}/{r['substeps_applied']}/{r['duplicate_substep_count']})")
            break
    for i, r in enumerate(rows):
        if to_bool(r["bridging_detected"]):
            errors.append(f"{name}[{i}]: cross-feeder bridging_detected=true")
            break
    for i, r in enumerate(rows):
        if to_float(r["tip_s"]) > to_float(r["permit_end_s"]) + 0.05:
            errors.append(f"{name}[{i}]: tip_s ({r['tip_s']}) > permit_end_s ({r['permit_end_s']})")
            break
    for i, r in enumerate(rows):
        if to_float(r["wire_voltage_v"]) > 20000.0:
            errors.append(f"{name}[{i}]: wire_voltage_v ({r['wire_voltage_v']}) > 20000 V")
            break
    for i, r in enumerate(rows):
        if to_int(r["main_thread_wait_ns"]) > 200_000:
            errors.append(f"{name}[{i}]: main_thread_wait_ns ({r['main_thread_wait_ns']}) > 200us")
            break


def verify_3b_t1(log_dir: Path) -> GateResult:
    errors: List[str] = []
    straight_deploys = sorted(log_dir.glob("3b_t1_straight_deploy_run*.csv"))
    curve_deploys = sorted(log_dir.glob("3b_t1_curve_deploy_run*.csv"))
    straight_runs = sorted(log_dir.glob("3b_t1_straight_run*.csv"))
    curve_runs = sorted(log_dir.glob("3b_t1_curve_run*.csv"))

    if not straight_deploys:
        errors.append("Missing 3b_t1_straight_deploy_run*.csv")
    if not curve_deploys:
        errors.append("Missing 3b_t1_curve_deploy_run*.csv")
    if len(straight_runs) < 3:
        errors.append(f"Expected >= 3 straight drive runs (3b_t1_straight_run*.csv), got {len(straight_runs)}")
    if len(curve_runs) < 3:
        errors.append(f"Expected >= 3 curve drive runs (3b_t1_curve_run*.csv), got {len(curve_runs)}")

    max_curve_err = 0.0
    min_curve_span = 999.0
    max_straight_span = 0.0

    for p in straight_deploys:
        rows, errs = load_csv(p, OPS_HEADER)
        errors.extend(errs)
        for r in rows:
            if not to_bool(r["success"]):
                errors.append(f"{p.name}: straight deploy failed ({r['status_code']})")
            if to_float(r["max_span_blocks"]) > 63.0:
                errors.append(f"{p.name}: span exceeds CEE max 63 b ({r['max_span_blocks']})")
            if to_float(r["max_chord_horiz_err"]) > 0.95:
                errors.append(f"{p.name}: straight horiz error > 0.95 b ({r['max_chord_horiz_err']})")
            if to_int(r["distinct_feeders_count"]) < 1:
                errors.append(f"{p.name}: distinct_feeders_count < 1")
            max_straight_span = max(max_straight_span, to_float(r["max_span_blocks"]))

    for p in curve_deploys:
        rows, errs = load_csv(p, OPS_HEADER)
        errors.extend(errs)
        for r in rows:
            if not to_bool(r["success"]):
                errors.append(f"{p.name}: curve deploy failed ({r['status_code']})")
            if to_float(r["min_curvature_radius"]) >= 250.0:
                errors.append(f"{p.name}: curve radius not detected ({r['min_curvature_radius']})")
            span_min = to_float(r["min_span_blocks"])
            min_curve_span = min(min_curve_span, span_min)
            if span_min <= 0.0 or span_min > 18.0:
                errors.append(f"{p.name}: curve adaptive span not shortened (min_span={span_min})")
            h_err = to_float(r["max_chord_horiz_err"])
            v_err = to_float(r["max_chord_vert_err"])
            max_curve_err = max(max_curve_err, h_err)
            if h_err > 0.95:
                errors.append(f"{p.name}: curve max_chord_horiz_err > 0.95 b ({h_err})")
            if v_err > 1.90:
                errors.append(f"{p.name}: curve max_chord_vert_err > 1.90 b ({v_err}, pantograph vertical reach 2.0 b)")
            if to_int(r["distinct_feeders_count"]) < 1:
                errors.append(f"{p.name}: curve distinct_feeders_count < 1")

    total_dropouts = 0
    max_latency = 0
    for label, paths in (("straight", straight_runs), ("curve", curve_runs)):
        for p in paths:
            rows, errs = load_csv(p, DRIVE_HEADER)
            errors.extend(errs)
            if not rows:
                continue
            check_drive_invariants(p.name, rows, errors)
            cars = min(to_int(r["consist_cars"]) for r in rows)
            motors = max(to_int(r["total_traction_motors"]) for r in rows)
            pantos = max(to_int(r["total_pantographs"]) for r in rows)
            virt = any(to_bool(r["virtual_equipment_active"]) for r in rows)
            if cars < 6:
                errors.append(f"{p.name}: consist_cars={cars} < 6")
            if motors < 2 or pantos < 1 or virt:
                errors.append(f"{p.name}: expected real EMU (motors={motors}, pantos={pantos}, virtual={virt})")

            seen_energized = False
            max_v = 0.0
            for r in rows:
                v = to_float(r["speed_bps"])
                max_v = max(max_v, v)
                lat = to_int(r["solver_latency_ticks"])
                max_latency = max(max_latency, lat)
                if lat > 1:
                    errors.append(f"{p.name}: solver_latency_ticks={lat} > 1")
                    break
                conn = to_bool(r["panto_connected"])
                valid = to_bool(r["result_valid"])
                if conn and valid and to_float(r["wire_voltage_v"]) >= 1500.0:
                    seen_energized = True
                elif seen_energized and v >= 3.0 and not conn:
                    total_dropouts += 1
                    errors.append(f"{p.name}: pantograph dropout at obs_tick={r['obs_tick']} speed={v:.2f}")
                    break
            if not seen_energized:
                errors.append(f"{p.name}: never observed energized catenary contact")
            if max_v < 10.0:
                errors.append(f"{p.name}: insufficient test speed ({max_v:.2f} b/s)")

    return GateResult(
        "3B-T1",
        not errors,
        f"straight({len(straight_runs)}) + curve({len(curve_runs)}) runs, minCurveSpan={min_curve_span:.1f}b, maxCurveErr={max_curve_err:.3f}b, dropouts={total_dropouts}, maxLat={max_latency}t"
        if not errors
        else "; ".join(errors[:5]),
        errors,
    )


def verify_3b_t2(log_dir: Path) -> GateResult:
    errors: List[str] = []
    deploys = sorted(log_dir.glob("3b_t2_airsection_deploy_run*.csv"))
    runs = sorted(log_dir.glob("3b_t2_airsection_run*.csv"))

    if not deploys:
        errors.append("Missing 3b_t2_airsection_deploy_run*.csv")
    if len(runs) < 3:
        errors.append(f"Expected >= 3 air-section drive runs (3b_t2_airsection_run*.csv), got {len(runs)}")

    for p in deploys:
        rows, errs = load_csv(p, OPS_HEADER)
        errors.extend(errs)
        for r in rows:
            if not to_bool(r["success"]):
                errors.append(f"{p.name}: air-section deploy failed")
            if r["connection_mode"] != "air_section" or not to_bool(r["air_section_inserted"]):
                errors.append(f"{p.name}: air_section not inserted")
            if to_int(r["distinct_feeders_count"]) < 2:
                errors.append(f"{p.name}: expected >= 2 distinct galvanic feeders, got {r['distinct_feeders_count']}")

    bbm_runs = 0
    for p in runs:
        rows, errs = load_csv(p, DRIVE_HEADER)
        errors.extend(errs)
        if not rows:
            continue
        check_drive_invariants(p.name, rows, errors)
        cars = min(to_int(r["consist_cars"]) for r in rows)
        pantos = max(to_int(r["total_pantographs"]) for r in rows)
        if cars < 6 or pantos < 2:
            errors.append(f"{p.name}: expected 6-car 2-panto EMU (cars={cars}, pantos={pantos})")

        feeders = set()
        saw_bbm = False
        for r in rows:
            for col in ("panto1_feeder", "panto2_feeder"):
                fid = r[col].strip()
                if fid and fid != "NONE":
                    feeders.add(fid)
            if (
                r["panto1_state"] == "SWITCHING_BREAK"
                or r["panto2_state"] == "SWITCHING_BREAK"
                or not to_bool(r["tie_breaker_closed"])
            ):
                saw_bbm = True
        if len(feeders) < 2:
            errors.append(f"{p.name}: observed only {len(feeders)} distinct feeder(s) ({sorted(feeders)})")
        if not saw_bbm:
            errors.append(f"{p.name}: no 2-stage BBM (SWITCHING_BREAK or tie-breaker auto-open) observed")
        else:
            bbm_runs += 1

    return GateResult(
        "3B-T2",
        not errors,
        f"{len(runs)} runs traversed stringer AIR_SECTION (2 feeders, 0 bridging, BBM confirmed on {bbm_runs}/{len(runs)})"
        if not errors
        else "; ".join(errors[:5]),
        errors,
    )


def verify_3b_t3(log_dir: Path) -> GateResult:
    errors: List[str] = []
    groups = [
        ("holder_only", sorted(log_dir.glob("3b_t3_holder_only_run*.csv"))),
        ("single_mast", sorted(log_dir.glob("3b_t3_single_mast_run*.csv"))),
        ("auto_tunnel", sorted(log_dir.glob("3b_t3_auto_tunnel_run*.csv"))),
        ("survival_short", sorted(log_dir.glob("3b_t3_survival_short_run*.csv"))),
    ]

    for label, paths in groups:
        if len(paths) < 3:
            errors.append(f"3B-T3 {label}: expected >= 3 runs, got {len(paths)}")

    for p in groups[0][1]:  # holder_only
        rows, errs = load_csv(p, OPS_HEADER)
        errors.extend(errs)
        for r in rows:
            if not to_bool(r["success"]) or r["support_mode"] != "holder_only":
                errors.append(f"{p.name}: holder_only failed")
            if to_int(r["support_blocks_placed"]) != 0:
                errors.append(f"{p.name}: holder_only placed {r['support_blocks_placed']} support blocks")
            if to_int(r["holders_placed"]) < 2 or to_int(r["spans_connected"]) < 1:
                errors.append(f"{p.name}: holder_only placed insufficient holders/spans")
            if to_int(r["undo_leftover_blocks"]) != 0 or to_int(r["undo_leftover_wires"]) != 0 or not to_bool(r["undo_refund_exact"]):
                errors.append(f"{p.name}: undo not clean (blocks={r['undo_leftover_blocks']}, wires={r['undo_leftover_wires']}, refund={r['undo_refund_exact']})")

    for p in groups[1][1]:  # single_mast
        rows, errs = load_csv(p, OPS_HEADER)
        errors.extend(errs)
        for r in rows:
            if not to_bool(r["success"]) or r["support_mode"] != "single_mast":
                errors.append(f"{p.name}: single_mast failed")
            if to_int(r["support_blocks_placed"]) <= 0:
                errors.append(f"{p.name}: single_mast placed 0 support blocks")
            if to_int(r["undo_leftover_blocks"]) != 0 or to_int(r["undo_leftover_wires"]) != 0 or not to_bool(r["undo_refund_exact"]):
                errors.append(f"{p.name}: single_mast undo not clean")

    for p in groups[2][1]:  # auto_tunnel
        rows, errs = load_csv(p, OPS_HEADER)
        errors.extend(errs)
        for r in rows:
            if not to_bool(r["success"]) or r["support_mode"] != "auto_tunnel":
                errors.append(f"{p.name}: auto_tunnel failed")
            if to_int(r["tunnel_holders_count"]) <= 0 or to_int(r["outdoor_holders_count"]) <= 0:
                errors.append(f"{p.name}: auto_tunnel did not split tunnel({r['tunnel_holders_count']}) & outdoor({r['outdoor_holders_count']})")
            if to_int(r["support_blocks_placed"]) <= 0:
                errors.append(f"{p.name}: auto_tunnel placed 0 outdoor support blocks")
            if to_int(r["undo_leftover_blocks"]) != 0 or to_int(r["undo_leftover_wires"]) != 0 or not to_bool(r["undo_refund_exact"]):
                errors.append(f"{p.name}: auto_tunnel undo not clean")

    for p in groups[3][1]:  # survival_short
        rows, errs = load_csv(p, OPS_HEADER)
        errors.extend(errs)
        for r in rows:
            if to_bool(r["success"]) or r["status_code"] != "INSUFFICIENT_MATERIALS":
                errors.append(f"{p.name}: survival_short was not rejected with INSUFFICIENT_MATERIALS")
            if to_int(r["holders_placed"]) != 0 or to_int(r["spans_connected"]) != 0 or to_int(r["support_blocks_placed"]) != 0:
                errors.append(f"{p.name}: survival_short placed blocks/spans despite insufficient materials")
            if not to_bool(r["undo_refund_exact"]):
                errors.append(f"{p.name}: survival_short modified inventory on failed deploy")

    return GateResult(
        "3B-T3",
        not errors,
        "3 support modes + AUTO_TUNNEL split + survival short refusal (0 placed) + Undo (0 leftovers, 100% refund) x3"
        if not errors
        else "; ".join(errors[:5]),
        errors,
    )


def verify_3b_t4(log_dir: Path) -> GateResult:
    errors: List[str] = []
    max_runs = sorted(log_dir.glob("3b_t4_max_dist_run*.csv"))
    over_runs = sorted(log_dir.glob("3b_t4_over_dist_run*.csv"))

    if len(max_runs) < 3:
        errors.append(f"Expected >= 3 max-distance runs (3b_t4_max_dist_run*.csv), got {len(max_runs)}")
    if len(over_runs) < 3:
        errors.append(f"Expected >= 3 over-distance runs (3b_t4_over_dist_run*.csv), got {len(over_runs)}")

    max_exec_ms = 0.0
    for p in max_runs:
        rows, errs = load_csv(p, OPS_HEADER)
        errors.extend(errs)
        deploy_rows = [r for r in rows if r["op_type"] == "DEPLOY"]
        undo_rows = [r for r in rows if r["op_type"] == "UNDO"]
        if not deploy_rows:
            errors.append(f"{p.name}: missing DEPLOY row")
            continue
        r = deploy_rows[0]
        if not to_bool(r["success"]):
            errors.append(f"{p.name}: max-distance deploy failed ({r['status_code']})")
        dist = to_float(r["route_length_blocks"])
        limit = to_int(r["max_allowed_distance"])
        if dist < 200.0 or dist > limit + 0.5:
            errors.append(f"{p.name}: route_length_blocks={dist:.1f} out of expected [200, {limit}]")
        exec_ms = to_float(r["exec_time_ms"])
        max_exec_ms = max(max_exec_ms, exec_ms)
        if exec_ms > 500.0:
            errors.append(f"{p.name}: exec_time_ms={exec_ms:.1f}ms exceeds 500ms spike ceiling")
        for u in undo_rows:
            if to_int(u["undo_leftover_blocks"]) != 0 or to_int(u["undo_leftover_wires"]) != 0:
                errors.append(f"{p.name}: undo after 256b deploy left residuals")

    for p in over_runs:
        rows, errs = load_csv(p, OPS_HEADER)
        errors.extend(errs)
        for r in rows:
            if to_bool(r["success"]) or r["status_code"] != "EXCEEDS_MAX_DISTANCE":
                errors.append(f"{p.name}: over-distance was not rejected with EXCEEDS_MAX_DISTANCE")
            if to_int(r["holders_placed"]) != 0 or to_int(r["spans_connected"]) != 0 or to_int(r["support_blocks_placed"]) != 0:
                errors.append(f"{p.name}: over-distance placed blocks/spans")

    return GateResult(
        "3B-T4",
        not errors,
        f"256b max deploy x{len(max_runs)} (maxExec={max_exec_ms:.2f}ms) + >256b refusal x{len(over_runs)} (0 placed)"
        if not errors
        else "; ".join(errors[:5]),
        errors,
    )


def verify_3b_reg(log_dir: Path) -> GateResult:
    errors: List[str] = []
    emu_runs = sorted(log_dir.glob("3b_reg_emu_run*.csv"))
    non_elec_runs = sorted(log_dir.glob("3b_reg_non_elec_run*.csv"))
    ato_runs = sorted(log_dir.glob("3b_reg_ato_run*.csv"))

    if not emu_runs:
        errors.append("Missing 3b_reg_emu_run*.csv")
    if not non_elec_runs:
        errors.append("Missing 3b_reg_non_elec_run*.csv")
    if not ato_runs:
        errors.append("Missing 3b_reg_ato_run*.csv")

    for p in emu_runs:
        rows, errs = load_csv(p, DRIVE_HEADER)
        errors.extend(errs)
        if not rows:
            continue
        check_drive_invariants(p.name, rows, errors)
        if min(to_int(r["consist_cars"]) for r in rows) < 6:
            errors.append(f"{p.name}: consist_cars < 6")
        if max(to_float(r["drawn_power_w"]) for r in rows) <= 0.0:
            errors.append(f"{p.name}: EMU drew 0 W")

    for p in non_elec_runs:
        rows, errs = load_csv(p, DRIVE_HEADER)
        errors.extend(errs)
        if not rows:
            continue
        check_drive_invariants(p.name, rows, errors)
        for r in rows:
            if r["propulsion_mode"] != "NON_ELECTRIFIED":
                errors.append(f"{p.name}: expected NON_ELECTRIFIED, got {r['propulsion_mode']}")
                break
            if to_float(r["drawn_power_w"]) > 0.0 or to_int(r["injected_virtual_nodes"]) > 0 or to_float(r["regen_injected_w"]) > 0.0:
                errors.append(f"{p.name}: NON_ELECTRIFIED leaked CEE load/nodes")
                break

    max_ato_err = 0.0
    for p in ato_runs:
        rows, errs = load_csv(p, DRIVE_HEADER)
        errors.extend(errs)
        if not rows:
            continue
        check_drive_invariants(p.name, rows, errors)
        if min(to_int(r["consist_cars"]) for r in rows) < 6:
            errors.append(f"{p.name}: ATO consist_cars < 6")
        stopped = [r for r in rows if to_bool(r["ato_stopped_at_target"])]
        if not stopped:
            errors.append(f"{p.name}: ATO never reached ato_stopped_at_target=true")
        else:
            err_b = abs(to_float(stopped[-1]["station_stop_error_b"]))
            max_ato_err = max(max_ato_err, err_b)
            if err_b > 0.20:
                errors.append(f"{p.name}: ATO stop error {err_b:.4f} b > 0.20 b")
            if not to_bool(stopped[-1]["all_cars_tier1_covered"]):
                errors.append(f"{p.name}: post-stop all_cars_tier1_covered=false")

    return GateResult(
        "3B-REG",
        not errors,
        f"EMU({len(emu_runs)}) + NON_ELECTRIFIED({len(non_elec_runs)}, CEE=0W) + ATO({len(ato_runs)}, maxErr={max_ato_err:.4f}b <= 0.20b)"
        if not errors
        else "; ".join(errors[:5]),
        errors,
    )


def verify_server_log(log_path: Path) -> GateResult:
    if not log_path.exists():
        return GateResult("SERVER-LOG", False, f"Missing server log: {log_path}", [f"Missing {log_path}"])
    anomalies: List[str] = []
    lines_scanned = 0
    with log_path.open("r", encoding="utf-8", errors="replace") as f:
        for lineno, line in enumerate(f, start=1):
            lines_scanned += 1
            if any(allow.search(line) for allow in LOG_ALLOWLIST_PATTERNS):
                continue
            if any(pat.search(line) for pat in LOG_ANOMALY_PATTERNS):
                anomalies.append(f"L{lineno}: {line.strip()[:140]}")
                if len(anomalies) >= 20:
                    break
    return GateResult(
        "SERVER-LOG",
        not anomalies,
        f"Scanned {lines_scanned} lines in {log_path.name}, 0 anomalies"
        if not anomalies
        else f"{len(anomalies)} anomalies (first: {anomalies[0]})",
        anomalies,
    )


def run_all(log_dir: Path, server_log: Path) -> Tuple[bool, List[GateResult]]:
    results = [
        verify_header_sync(),
        verify_3b_t1(log_dir),
        verify_3b_t2(log_dir),
        verify_3b_t3(log_dir),
        verify_3b_t4(log_dir),
        verify_3b_reg(log_dir),
        verify_server_log(server_log),
    ]
    return all(r.passed for r in results), results


# -----------------------------------------------------------------------------
# Built-in Synthetic Self-Test Suite (--self-test)
# -----------------------------------------------------------------------------

def _make_ops_row(**overrides) -> Dict[str, str]:
    base = {
        "tick": "100", "test_id": "test", "op_type": "DEPLOY", "status_code": "OK",
        "success": "true", "connection_mode": "normal", "support_mode": "auto_tunnel",
        "wire_height_offset": "6", "route_length_blocks": "120.0", "max_allowed_distance": "256",
        "min_curvature_radius": "999999.0", "min_span_blocks": "28.0", "max_span_blocks": "28.0",
        "max_chord_horiz_err": "0.12", "max_chord_vert_err": "0.35",
        "tunnel_holders_count": "0", "outdoor_holders_count": "6",
        "holders_placed": "6", "spans_connected": "5", "support_blocks_placed": "36",
        "air_section_inserted": "false", "distinct_feeders_count": "1",
        "survival_mode": "false", "materials_sufficient": "true",
        "exec_time_ms": "4.2", "tick_ms": "8.5",
        "undo_spans_removed": "5", "undo_holders_removed": "6", "undo_supports_removed": "36",
        "undo_leftover_blocks": "0", "undo_leftover_wires": "0", "undo_refund_exact": "true",
    }
    for k, v in overrides.items():
        base[k] = str(v)
    return base


def _make_drive_row(**overrides) -> Dict[str, str]:
    base = {
        "obs_tick": "100", "apply_tick": "101", "cmd_id": "10", "cmd_gen": "1", "cmd_status": "APPLIED",
        "substep_count": "3", "substeps_applied": "3", "duplicate_substep_count": "0",
        "consist_cars": "6", "players_online": "0", "unmanned_run": "true",
        "speed_bps": "45.0", "tip_s": "100.0", "tail_s": "44.0", "permit_end_s": "350.0",
        "d_ready": "250.0", "env_v": "80.0", "all_cars_tier1_covered": "true",
        "sticky_permit_revoked": "false", "active_control_layer": "ATO",
        "applied_traction": "4.5", "applied_brake": "0.0", "effective_decel_bps2": "0.0",
        "propulsion_mode": "ELECTRIFIED_EMU", "total_traction_motors": "4",
        "active_energized_motors": "4", "motor_cars": "4", "trailer_cars": "2",
        "total_pantographs": "2", "virtual_equipment_active": "false", "equipment_scan_count": "6",
        "high_bypass_active": "true", "external_drive_powered": "false", "non_electrified_clamped": "false",
        "circuit_gen": "5", "result_gen": "5", "result_age_ticks": "1", "result_valid": "true",
        "bridging_detected": "false", "panto_connected": "true", "tie_breaker_closed": "true",
        "hv_energized_units": "2", "injected_virtual_nodes": "12",
        "panto1_feeder": "F_A_0", "panto1_state": "ENERGIZED",
        "panto2_feeder": "F_A_0", "panto2_state": "ENERGIZED",
        "wire_voltage_v": "11800.0", "drawn_power_w": "650000.0",
        "regen_brake_bps2": "0.0", "regen_injected_w": "0.0", "regen_accepted_w": "0.0",
        "cee_solve_ms": "0.25", "main_thread_wait_ns": "120", "solver_latency_ticks": "1",
        "bogey_tier": "ACTIVE_TILTING", "curve_speed_limit_bps": "80.0",
        "hunting_speed_cap_bps": "80.0", "effective_speed_limit_bps": "80.0",
        "tilt_actual_rad": "0.0", "hunting_warning": "false",
        "ato_phase": "CRUISE", "station_stop_error_b": "0.0", "ato_stopped_at_target": "false",
        "active_consist_count": "1", "effective_loaded_chunks": "950", "tick_ms": "7.5", "bench_tag": "3b",
    }
    for k, v in overrides.items():
        base[k] = str(v)
    return base


def _write_csv(path: Path, header: List[str], rows: List[Dict[str, str]]) -> None:
    with path.open("w", encoding="utf-8", newline="") as f:
        w = csv.writer(f)
        w.writerow(header)
        for r in rows:
            w.writerow([r[c] for c in header])


def _populate_passing_fixture(d: Path, server_log: Path) -> None:
    _write_csv(d / "3b_t1_straight_deploy_run1.csv", OPS_HEADER, [_make_ops_row(test_id="3b_t1_straight")])
    _write_csv(d / "3b_t1_curve_deploy_run1.csv", OPS_HEADER, [
        _make_ops_row(test_id="3b_t1_curve", min_curvature_radius="56.0", min_span_blocks="12.1", max_span_blocks="14.5", max_chord_horiz_err="0.48", max_chord_vert_err="0.40")
    ])
    for i in (1, 2, 3):
        _write_csv(d / f"3b_t1_straight_run{i}.csv", DRIVE_HEADER, [_make_drive_row(obs_tick=t) for t in range(10, 40)])
        _write_csv(d / f"3b_t1_curve_run{i}.csv", DRIVE_HEADER, [_make_drive_row(obs_tick=t, speed_bps="30.0") for t in range(10, 40)])

    _write_csv(d / "3b_t2_airsection_deploy_run1.csv", OPS_HEADER, [
        _make_ops_row(test_id="3b_t2_airsection", connection_mode="air_section", air_section_inserted="true", distinct_feeders_count="2")
    ])
    for i in (1, 2, 3):
        rows = [
            _make_drive_row(obs_tick=10, panto1_feeder="F_A_0", panto2_feeder="F_A_0"),
            _make_drive_row(obs_tick=11, panto1_feeder="F_B_0", panto1_state="SWITCHING_BREAK", tie_breaker_closed="false", panto2_feeder="F_A_0"),
            _make_drive_row(obs_tick=12, panto1_feeder="F_B_0", panto2_feeder="F_B_0"),
        ]
        _write_csv(d / f"3b_t2_airsection_run{i}.csv", DRIVE_HEADER, rows)

    for i in (1, 2, 3):
        _write_csv(d / f"3b_t3_holder_only_run{i}.csv", OPS_HEADER, [
            _make_ops_row(op_type="SURVIVAL_DEPLOY_UNDO", support_mode="holder_only", support_blocks_placed="0", undo_supports_removed="0", survival_mode="true")
        ])
        _write_csv(d / f"3b_t3_single_mast_run{i}.csv", OPS_HEADER, [
            _make_ops_row(op_type="SURVIVAL_DEPLOY_UNDO", support_mode="single_mast", support_blocks_placed="42", undo_supports_removed="42", survival_mode="true")
        ])
        _write_csv(d / f"3b_t3_auto_tunnel_run{i}.csv", OPS_HEADER, [
            _make_ops_row(op_type="SURVIVAL_DEPLOY_UNDO", support_mode="auto_tunnel", tunnel_holders_count="3", outdoor_holders_count="4", support_blocks_placed="24", undo_supports_removed="24", survival_mode="true")
        ])
        _write_csv(d / f"3b_t3_survival_short_run{i}.csv", OPS_HEADER, [
            _make_ops_row(op_type="SURVIVAL_SHORT", status_code="INSUFFICIENT_MATERIALS", success="false", holders_placed="0", spans_connected="0", support_blocks_placed="0", survival_mode="true", materials_sufficient="false", undo_refund_exact="true")
        ])

    for i in (1, 2, 3):
        _write_csv(d / f"3b_t4_max_dist_run{i}.csv", OPS_HEADER, [
            _make_ops_row(op_type="DEPLOY", route_length_blocks="256.0", holders_placed="11", spans_connected="10", exec_time_ms="12.4"),
            _make_ops_row(op_type="UNDO", undo_spans_removed="10", undo_holders_removed="11", undo_leftover_blocks="0", undo_leftover_wires="0"),
        ])
        _write_csv(d / f"3b_t4_over_dist_run{i}.csv", OPS_HEADER, [
            _make_ops_row(op_type="DEPLOY_REJECTED", status_code="EXCEEDS_MAX_DISTANCE", success="false", route_length_blocks="300.0", holders_placed="0", spans_connected="0", support_blocks_placed="0")
        ])

    _write_csv(d / "3b_reg_emu_run1.csv", DRIVE_HEADER, [_make_drive_row(obs_tick=t) for t in range(10, 25)])
    _write_csv(d / "3b_reg_non_elec_run1.csv", DRIVE_HEADER, [
        _make_drive_row(obs_tick=t, propulsion_mode="NON_ELECTRIFIED", total_traction_motors="0", total_pantographs="0", drawn_power_w="0.0", injected_virtual_nodes="0", panto_connected="false", wire_voltage_v="0.0")
        for t in range(10, 25)
    ])
    _write_csv(d / "3b_reg_ato_run1.csv", DRIVE_HEADER, [
        _make_drive_row(obs_tick=10, speed_bps="40.0"),
        _make_drive_row(obs_tick=11, speed_bps="0.0", ato_phase="STOPPED", station_stop_error_b="0.081", ato_stopped_at_target="true", all_cars_tier1_covered="true"),
    ])

    server_log.write_text("[12:00:00] [Server thread/INFO]: Done! [Phase3B] Ready\n", encoding="utf-8")


def run_self_test() -> int:
    tests: List[Tuple[str, bool, str]] = []

    def check(name: str, cond: bool, detail: str) -> None:
        tests.append((name, cond, detail))

    # 1. Java <-> Python header sync
    hs = verify_header_sync()
    check("header_sync", hs.passed, hs.summary)

    # 2. Full passing fixture
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp) / "phase3b"
        d.mkdir()
        srv = Path(tmp) / "latest.log"
        _populate_passing_fixture(d, srv)
        ok, res = run_all(d, srv)
        check("all_pass_fixture", ok, "; ".join(f"{r.gate}={'PASS' if r.passed else 'FAIL'}" for r in res))

    # 3. 3B-T1: detect pantograph dropout on curve
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp) / "phase3b"
        d.mkdir()
        srv = Path(tmp) / "latest.log"
        _populate_passing_fixture(d, srv)
        rows = [_make_drive_row(obs_tick=10), _make_drive_row(obs_tick=11, panto_connected="false", speed_bps="30.0")]
        _write_csv(d / "3b_t1_curve_run2.csv", DRIVE_HEADER, rows)
        r = verify_3b_t1(d)
        check("3b_t1_detect_dropout", not r.passed and "dropout" in r.summary, r.summary)

    # 4. 3B-T1: detect curve chord horiz error > 0.95 b
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp) / "phase3b"
        d.mkdir()
        srv = Path(tmp) / "latest.log"
        _populate_passing_fixture(d, srv)
        _write_csv(d / "3b_t1_curve_deploy_run1.csv", OPS_HEADER, [
            _make_ops_row(min_curvature_radius="56.0", min_span_blocks="12.0", max_chord_horiz_err="1.15")
        ])
        r = verify_3b_t1(d)
        check("3b_t1_detect_chord_err", not r.passed and "max_chord_horiz_err" in r.summary, r.summary)

    # 5. 3B-T1: detect CEE latency > 1 tick
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp) / "phase3b"
        d.mkdir()
        srv = Path(tmp) / "latest.log"
        _populate_passing_fixture(d, srv)
        _write_csv(d / "3b_t1_straight_run1.csv", DRIVE_HEADER, [_make_drive_row(solver_latency_ticks="2")])
        r = verify_3b_t1(d)
        check("3b_t1_detect_latency", not r.passed and "solver_latency_ticks" in r.summary, r.summary)

    # 6. 3B-T2: detect cross-feeder bridging
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp) / "phase3b"
        d.mkdir()
        srv = Path(tmp) / "latest.log"
        _populate_passing_fixture(d, srv)
        _write_csv(d / "3b_t2_airsection_run1.csv", DRIVE_HEADER, [
            _make_drive_row(panto1_feeder="F_A_0", panto2_feeder="F_B_0", bridging_detected="true", panto1_state="SWITCHING_BREAK")
        ])
        r = verify_3b_t2(d)
        check("3b_t2_detect_bridging", not r.passed and "bridging" in r.summary, r.summary)

    # 7. 3B-T2: detect single feeder (air section failed galvanic split)
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp) / "phase3b"
        d.mkdir()
        srv = Path(tmp) / "latest.log"
        _populate_passing_fixture(d, srv)
        _write_csv(d / "3b_t2_airsection_deploy_run1.csv", OPS_HEADER, [
            _make_ops_row(connection_mode="air_section", air_section_inserted="true", distinct_feeders_count="1")
        ])
        r = verify_3b_t2(d)
        check("3b_t2_detect_single_feeder", not r.passed and "distinct galvanic feeders" in r.summary, r.summary)

    # 8. 3B-T3: detect Undo leftover wires
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp) / "phase3b"
        d.mkdir()
        srv = Path(tmp) / "latest.log"
        _populate_passing_fixture(d, srv)
        _write_csv(d / "3b_t3_holder_only_run1.csv", OPS_HEADER, [
            _make_ops_row(support_mode="holder_only", support_blocks_placed="0", undo_leftover_wires="2")
        ])
        r = verify_3b_t3(d)
        check("3b_t3_detect_undo_leftover", not r.passed and "undo not clean" in r.summary, r.summary)

    # 9. 3B-T3: detect survival short placing blocks
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp) / "phase3b"
        d.mkdir()
        srv = Path(tmp) / "latest.log"
        _populate_passing_fixture(d, srv)
        _write_csv(d / "3b_t3_survival_short_run1.csv", OPS_HEADER, [
            _make_ops_row(op_type="SURVIVAL_SHORT", status_code="INSUFFICIENT_MATERIALS", success="false", holders_placed="2", spans_connected="0", support_blocks_placed="0")
        ])
        r = verify_3b_t3(d)
        check("3b_t3_detect_short_placed", not r.passed and "placed blocks/spans" in r.summary, r.summary)

    # 10. 3B-T3: detect AUTO_TUNNEL missing tunnel split
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp) / "phase3b"
        d.mkdir()
        srv = Path(tmp) / "latest.log"
        _populate_passing_fixture(d, srv)
        _write_csv(d / "3b_t3_auto_tunnel_run1.csv", OPS_HEADER, [
            _make_ops_row(support_mode="auto_tunnel", tunnel_holders_count="0", outdoor_holders_count="6", support_blocks_placed="24")
        ])
        r = verify_3b_t3(d)
        check("3b_t3_detect_no_tunnel_split", not r.passed and "did not split" in r.summary, r.summary)

    # 11. 3B-T4: detect over-distance allowed
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp) / "phase3b"
        d.mkdir()
        srv = Path(tmp) / "latest.log"
        _populate_passing_fixture(d, srv)
        _write_csv(d / "3b_t4_over_dist_run1.csv", OPS_HEADER, [
            _make_ops_row(op_type="DEPLOY", status_code="OK", success="true", route_length_blocks="300.0")
        ])
        r = verify_3b_t4(d)
        check("3b_t4_detect_over_allowed", not r.passed and "EXCEEDS_MAX_DISTANCE" in r.summary, r.summary)

    # 12. 3B-REG: detect ATO stop error > 0.20 b
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp) / "phase3b"
        d.mkdir()
        srv = Path(tmp) / "latest.log"
        _populate_passing_fixture(d, srv)
        _write_csv(d / "3b_reg_ato_run1.csv", DRIVE_HEADER, [
            _make_drive_row(ato_stopped_at_target="true", station_stop_error_b="0.25")
        ])
        r = verify_3b_reg(d)
        check("3b_reg_detect_ato_err", not r.passed and "0.20" in r.summary, r.summary)

    # 13. 3B-REG: detect NON_ELECTRIFIED CEE power leak
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp) / "phase3b"
        d.mkdir()
        srv = Path(tmp) / "latest.log"
        _populate_passing_fixture(d, srv)
        _write_csv(d / "3b_reg_non_elec_run1.csv", DRIVE_HEADER, [
            _make_drive_row(propulsion_mode="NON_ELECTRIFIED", drawn_power_w="500.0", injected_virtual_nodes="0")
        ])
        r = verify_3b_reg(d)
        check("3b_reg_detect_non_elec_leak", not r.passed and "leaked CEE" in r.summary, r.summary)

    # 14. SERVER-LOG: detect NullPointerException
    with tempfile.TemporaryDirectory() as tmp:
        srv = Path(tmp) / "latest.log"
        srv.write_text("[12:00:00] [Server thread/ERROR]: java.lang.NullPointerException: boom\n", encoding="utf-8")
        r = verify_server_log(srv)
        check("server_log_detect_npe", not r.passed and "NullPointerException" in r.summary, r.summary)

    passed_count = sum(1 for _, ok, _ in tests if ok)
    for name, ok, detail in tests:
        print(f"[{'PASS' if ok else 'FAIL'}] {name}: {detail}")
    print(f"\nSelf-test summary: {passed_count}/{len(tests)} PASS")
    return 0 if passed_count == len(tests) else 1


def main() -> int:
    parser = argparse.ArgumentParser(description="Verify Phase 3 Stage 3B telemetry & server logs.")
    parser.add_argument("--log-dir", type=Path, default=DEFAULT_LOG_DIR)
    parser.add_argument("--server-log", type=Path, default=DEFAULT_SERVER_LOG)
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()

    if args.self_test:
        return run_self_test()

    overall, results = run_all(args.log_dir, args.server_log)
    print("=== Phase 3 Stage 3B Verification Report ===")
    for r in results:
        print(f"  {r.gate:<12s}: {'PASS' if r.passed else 'FAIL'} — {r.summary}")
    print(f"Overall : {'PASS' if overall else 'FAIL'}")
    return 0 if overall else 1


if __name__ == "__main__":
    sys.exit(main())
