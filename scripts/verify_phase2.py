#!/usr/bin/env python3
"""
Phase 2 Automated Log Verifier for Create : Bullet Train (`bullet_train`).

Validates:
  - Stage 2A (57-column CSV logs under `run/logs/bullet_train/phase2a/`):
      `2A-T1`, `2A-T2`, `2A-T3`, `2A-REG`
  - Stage 2B (69-column CSV logs & 19-column VVVF logs under `run/logs/bullet_train/phase2b/`):
      `2B-T1` (3-stage blended brake, real CEE regen & OV fade, `regen_absorber`, <=1 tick handoff, Layer 4 b_min)
      `2B-T2` (Davis aero `C_aero` zero-recalc cache, tunnel `rho_eff` rise, portal hood peak reduction)
      `2B-T3` (4-layer client VVVF audio state transitions, pitch bounds, zero server overhead)
      `2B-T4` (1-consist & 3-consist pre-gen/un-gen endurance vs pre-committed `config/bullet_train-phase2-perf-budget.json`)
  - Dedicated Server `latest.log` zero-anomaly verification (`SERVER-LOG`)

Enforces Phase 1/2 review strictness on EVERY scenario:
  - `consist_cars >= 6` on all rows
  - `substep_count == 3`, `substeps_applied == 3`, `duplicate_substep_count == 0`
  - `tip_s <= permit_end_s`, `sticky_permit_revoked == 0`, `bridging_detected == false`
  - `wire_voltage_v <= 20000.0`, `main_thread_wait_ns <= 500000`
  - Required unmanned run counts (`2A-T1` >= 2, `2A-REG` >= 1)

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

EXPECTED_STAGE2A_COLUMNS = [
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
    "engine_limit_bps",
    "atc_limit_bps",
    "ato_target_bps",
    "effective_limit_bps",
    "applied_traction",
    "applied_brake",
    "effective_decel_bps2",
    "has_computer",
    "computer_rpm",
    "computer_su_ok",
    "backup_source",
    "backup_remaining_s",
    "su_lost",
    "comm_lost",
    "eb_latched",
    "eb_latch_reason",
    "eb_stable_recovery_ticks",
    "eb_reset_count",
    "atc_operational",
    "ato_operational",
    "ato_enabled",
    "ato_phase",
    "station_target_s",
    "station_distance_b",
    "station_stop_error_b",
    "ato_stopped_at_target",
    "lead_train_dist_b",
    "active_tsr_bps",
    "dead_section_notice",
    "ato_pass_mode",
    "grade_warning_pct",
    "transponder_pass_count",
    "last_transponder_mode",
    "last_transponder_redstone",
    "effective_loaded_chunks",
    "tick_ms",
    "bench_tag",
]

EXPECTED_STAGE2B_COLUMNS = [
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
    "brake_demand_bps2",
    "regen_brake_bps2",
    "eddy_brake_bps2",
    "air_brake_bps2",
    "emergency_brake_bps2",
    "eddy_temp_c",
    "eddy_overheated",
    "air_temp_c",
    "air_efficiency",
    "regen_fade_factor",
    "regen_failed_handoff",
    "handoff_latency_ticks",
    "circuit_gen",
    "result_gen",
    "result_age_ticks",
    "result_valid",
    "bridging_detected",
    "panto_connected",
    "wire_voltage_v",
    "drawn_power_w",
    "regen_injected_w",
    "regen_accepted_w",
    "absorber_power_w",
    "absorber_voltage_v",
    "cee_solve_ms",
    "main_thread_wait_ns",
    "solver_latency_ticks",
    "c_aero_cached",
    "c_aero_recalc_count",
    "rho_eff",
    "davis_resist_accel_bps2",
    "aero_drag_accel_bps2",
    "in_tunnel",
    "tunnel_blockage_ratio",
    "tunnel_hood_detected",
    "tunnel_pressure_peak_pa",
    "active_consist_count",
    "effective_loaded_chunks",
    "baseline_loaded_chunks",
    "hsr_added_chunks",
    "tier1_effective_chunks",
    "tier2_effective_chunks",
    "pending_new_gen_chunks",
    "new_gen_requests_this_tick",
    "tick_ms",
    "bench_tag",
]

EXPECTED_VVVF_COLUMNS = [
    "client_tick",
    "sublevel_id",
    "sound_profile",
    "speed_bps",
    "traction_ratio",
    "regen_ratio",
    "hv_energized",
    "in_tunnel",
    "phase_tag",
    "inverter_mode",
    "inverter_vol",
    "inverter_pitch",
    "gear_vol",
    "gear_pitch",
    "blower_aero_vol",
    "tunnel_vol",
    "disconnect_transient",
    "re_energize_ramp",
    "server_overhead_ms",
]

EPS = 1e-3
MIN_CONSIST_CARS = 6
EXPECTED_SUBSTEPS = 3
ATO_STOP_TOLERANCE_B = 0.20
ATO_MIN_INITIAL_SPEED_BPS = 78.0
EB_MIN_INITIAL_SPEED_BPS = 73.0
REG_MIN_INITIAL_SPEED_BPS = 78.0
STOP_SPEED_THRESHOLD_BPS = 0.05
TSR_SPEED_TOLERANCE_BPS = 1.5
BLOCK_MIN_CLEARANCE_B = 15.0
B_MIN_EXPECTED = 5.95
EB_STABLE_RECOVERY_REQUIRED_TICKS = 40
DEFAULT_MAX_WIRE_VOLTAGE_V = 20000.0
DEFAULT_MAX_MAIN_THREAD_WAIT_NS = 500_000
HANG_TICK_THRESHOLD_MS = 5000.0
MAX_ALLOWED_TICK_GAP = 20

SERVER_LOG_ERROR_PATTERNS = [
    re.compile(r"Watching Server|Server Watchdog|A single server tick took", re.IGNORECASE),
    re.compile(r"EMERGENCY:\s*Cross-feeder bridging", re.IGNORECASE),
    re.compile(r"Exception ticking world|Encountered an unexpected exception", re.IGNORECASE),
    re.compile(
        r"java\.lang\.(NullPointerException|IllegalStateException|ConcurrentModificationException|IndexOutOfBoundsException|ClassCastException)",
        re.IGNORECASE,
    ),
    re.compile(r"MixinApplyError|InvalidMixinException", re.IGNORECASE),
    re.compile(r"Rapier.*panic|sable.*deadlock|Physics.*crash", re.IGNORECASE),
]


@dataclass
class GateResult:
    gate_id: str
    status: str  # PASS, FAIL, INCONCLUSIVE
    summary: str
    details: list[str] = field(default_factory=list)


def parse_bool(raw: str) -> bool:
    return raw.strip().lower() in ("true", "1", "yes")


def parse_float(raw: str) -> float:
    return float(raw.strip())


def parse_int(raw: str) -> int:
    return int(raw.strip())


def percentile(sorted_vals: list[float], pct: float) -> float:
    if not sorted_vals:
        return 0.0
    if len(sorted_vals) == 1:
        return sorted_vals[0]
    k = (len(sorted_vals) - 1) * (pct / 100.0)
    f = math.floor(k)
    c = math.ceil(k)
    if f == c:
        return sorted_vals[int(k)]
    return sorted_vals[f] + (sorted_vals[c] - sorted_vals[f]) * (k - f)


def load_csv_rows(path: Path, expected_cols: list[str]) -> tuple[list[dict[str, str]], list[str]]:
    errors: list[str] = []
    if not path.exists():
        return [], [f"Missing file: {path}"]
    with path.open("r", encoding="utf-8", newline="") as f:
        reader = csv.DictReader(f)
        if reader.fieldnames is None:
            return [], [f"{path.name}: empty CSV (no header)"]
        if list(reader.fieldnames) != expected_cols:
            return [], [
                f"{path.name}: header mismatch (got {len(reader.fieldnames)} cols, expected {len(expected_cols)} cols)"
            ]
        rows = list(reader)
    if not rows:
        errors.append(f"{path.name}: 0 data rows")
    return rows, errors


def load_csv_fast(path: Path, expected_cols: list[str]) -> tuple[list[list[str]], dict[str, int], list[str]]:
    """Fast list-based CSV loader for large 12,000+ row endurance logs."""
    if not path.exists():
        return [], {}, [f"Missing file: {path}"]
    with path.open("r", encoding="utf-8", newline="") as f:
        reader = csv.reader(f)
        try:
            header = next(reader)
        except StopIteration:
            return [], {}, [f"{path.name}: empty CSV (no header)"]
        if header != expected_cols:
            return [], {}, [
                f"{path.name}: header mismatch (got {len(header)} cols, expected {len(expected_cols)} cols)"
            ]
        rows = [r for r in reader if r]
    if not rows:
        return [], {}, [f"{path.name}: 0 data rows"]
    idx = {col: i for i, col in enumerate(header)}
    return rows, idx, []


# =============================================================================
# Stage 2A Verification
# =============================================================================

def check_universal_stage2a_invariants(path: Path, rows: list[dict[str, str]]) -> tuple[list[str], bool]:
    errors: list[str] = []
    min_cars = min(parse_int(r["consist_cars"]) for r in rows)
    if min_cars < MIN_CONSIST_CARS:
        errors.append(f"{path.name}: consist_cars={min_cars} < {MIN_CONSIST_CARS}")

    bad_substep = [
        r["apply_tick"]
        for r in rows
        if parse_int(r["substep_count"]) != EXPECTED_SUBSTEPS
        or parse_int(r["substeps_applied"]) != EXPECTED_SUBSTEPS
    ]
    if bad_substep:
        errors.append(
            f"{path.name}: substep_count/substeps_applied != {EXPECTED_SUBSTEPS} on {len(bad_substep)} tick(s) (first={bad_substep[0]})"
        )

    dup_ticks = [r["apply_tick"] for r in rows if parse_int(r["duplicate_substep_count"]) > 0]
    if dup_ticks:
        errors.append(
            f"{path.name}: duplicate_substep_count > 0 on {len(dup_ticks)} tick(s) (first={dup_ticks[0]})"
        )

    overruns = [
        (r["apply_tick"], parse_float(r["tip_s"]) - parse_float(r["permit_end_s"]))
        for r in rows
        if parse_float(r["tip_s"]) > parse_float(r["permit_end_s"]) + EPS
    ]
    if overruns:
        worst = max(overruns, key=lambda x: x[1])
        errors.append(
            f"{path.name}: permit overrun on {len(overruns)} tick(s) (worst={worst[1]:+.4f}b at tick {worst[0]})"
        )

    revoked = sum(parse_int(r["sticky_permit_revoked"]) for r in rows)
    if revoked > 0:
        errors.append(f"{path.name}: sticky_permit_revoked={revoked} > 0")

    priority_inversions = [
        r["apply_tick"]
        for r in rows
        if r["active_control_layer"] in ("engine_protection", "engine_eb_latch")
        and parse_float(r["applied_traction"]) > 1e-4
    ]
    if priority_inversions:
        errors.append(
            f"{path.name}: control priority inversion (traction > 0 under engine protection/EB) on {len(priority_inversions)} tick(s)"
        )

    is_unmanned = all(
        parse_bool(r["unmanned_run"]) and parse_int(r["players_online"]) == 0 for r in rows
    )
    return errors, is_unmanned


def verify_2a_t1_ato(phase2a_dir: Path) -> GateResult:
    files = sorted(phase2a_dir.glob("2a_t1*_run*.csv"))
    if len(files) < 10:
        return GateResult(
            "2A-T1",
            "INCONCLUSIVE",
            f"Found {len(files)}/10 required ATO stopping runs (2a_t1*_run*.csv)",
        )

    failures: list[str] = []
    details: list[str] = []
    unmanned_count = 0
    stop_errors: list[float] = []

    for f in files:
        rows, errs = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
        if errs:
            failures.extend(errs)
            continue
        inv_errs, is_unmanned = check_universal_stage2a_invariants(f, rows)
        failures.extend(inv_errs)
        if is_unmanned:
            unmanned_count += 1

        max_speed = max(parse_float(r["speed_bps"]) for r in rows)
        if max_speed < ATO_MIN_INITIAL_SPEED_BPS:
            failures.append(f"{f.name}: peak speed {max_speed:.2f} b/s < {ATO_MIN_INITIAL_SPEED_BPS:.1f} b/s")

        if not any(parse_bool(r["ato_enabled"]) for r in rows):
            failures.append(f"{f.name}: ato_enabled never true")

        prot_interventions = [
            r["apply_tick"]
            for r in rows
            if r["active_control_layer"] in ("engine_protection", "engine_eb_latch")
        ]
        if prot_interventions:
            failures.append(
                f"{f.name}: spurious protection intervention ({len(prot_interventions)} ticks, first={prot_interventions[0]})"
            )

        last = rows[-1]
        final_speed = parse_float(last["speed_bps"])
        stopped_flag = parse_bool(last["ato_stopped_at_target"])
        stop_err = parse_float(last["station_stop_error_b"])
        stop_errors.append(stop_err)

        if final_speed > STOP_SPEED_THRESHOLD_BPS:
            failures.append(f"{f.name}: did not reach standstill (final speed={final_speed:.3f} b/s)")
        if not stopped_flag:
            failures.append(f"{f.name}: ato_stopped_at_target is false at end of run")
        if abs(stop_err) > ATO_STOP_TOLERANCE_B:
            failures.append(
                f"{f.name}: stop error {stop_err:+.4f} b exceeds +/-{ATO_STOP_TOLERANCE_B:.2f} b gate"
            )

        details.append(f"{f.name}: peak={max_speed:.2f}b/s err={stop_err:+.4f}b unmanned={is_unmanned}")

    if unmanned_count < 2:
        failures.append(f"2A-T1 requires >= 2 unmanned runs (players_online==0), found {unmanned_count}")

    if failures:
        return GateResult("2A-T1", "FAIL", f"{len(failures)} failure(s) across {len(files)} runs", failures + details)

    max_abs_err = max(abs(e) for e in stop_errors) if stop_errors else 0.0
    mean_abs_err = statistics.mean(abs(e) for e in stop_errors) if stop_errors else 0.0
    return GateResult(
        "2A-T1",
        "PASS",
        f"{len(files)}/{len(files)} runs PASS (unmanned={unmanned_count}, max|err|={max_abs_err:.4f}b <= {ATO_STOP_TOLERANCE_B:.2f}b, mean|err|={mean_abs_err:.4f}b)",
        details,
    )


def verify_2a_t2_eb_latch(phase2a_dir: Path) -> GateResult:
    su_files = sorted(phase2a_dir.glob("2a_t2_su*_run*.csv"))
    blip_files = sorted(phase2a_dir.glob("2a_t2_blip*_run*.csv"))
    comm_files = sorted(phase2a_dir.glob("2a_t2_comm*_run*.csv"))

    if len(su_files) < 3 or len(blip_files) < 3 or len(comm_files) < 3:
        return GateResult(
            "2A-T2",
            "INCONCLUSIVE",
            f"Need >=3 runs each: su={len(su_files)}/3, blip={len(blip_files)}/3, comm={len(comm_files)}/3",
        )

    failures: list[str] = []
    details: list[str] = []

    for f in su_files:
        rows, errs = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
        if errs:
            failures.extend(errs)
            continue
        inv_errs, _ = check_universal_stage2a_invariants(f, rows)
        failures.extend(inv_errs)

        peak_v = max(parse_float(r["speed_bps"]) for r in rows)
        if peak_v < EB_MIN_INITIAL_SPEED_BPS:
            failures.append(f"{f.name}: peak speed {peak_v:.2f} b/s < {EB_MIN_INITIAL_SPEED_BPS:.1f} b/s")

        su_loss_rows = [r for r in rows if parse_bool(r["su_lost"])]
        if not su_loss_rows:
            failures.append(f"{f.name}: su_lost never triggered")
        else:
            unlatched = [r["apply_tick"] for r in su_loss_rows if not parse_bool(r["eb_latched"])]
            if unlatched:
                failures.append(f"{f.name}: su_lost without eb_latched on {len(unlatched)} tick(s)")

        latched_moving = [
            r for r in rows if parse_bool(r["eb_latched"]) and parse_float(r["speed_bps"]) > STOP_SPEED_THRESHOLD_BPS
        ]
        if not latched_moving:
            failures.append(f"{f.name}: never observed EB latch while moving")
        else:
            weak_brake = [r["apply_tick"] for r in latched_moving if parse_float(r["applied_brake"]) < B_MIN_EXPECTED]
            if weak_brake:
                failures.append(f"{f.name}: applied_brake < {B_MIN_EXPECTED} during EB latch ({len(weak_brake)} ticks)")

        stopped_under_eb = any(
            parse_bool(r["eb_latched"]) and parse_float(r["speed_bps"]) <= STOP_SPEED_THRESHOLD_BPS for r in rows
        )
        if not stopped_under_eb:
            failures.append(f"{f.name}: never reached full standstill under EB latch")

        max_resets = max(parse_int(r["eb_reset_count"]) for r in rows)
        released_at_end = max_resets >= 1 and not parse_bool(rows[-1]["eb_latched"])
        if not released_at_end:
            failures.append(f"{f.name}: EB latch was not cleanly released after stop/recovery (resets={max_resets})")

        details.append(f"{f.name}: peak={peak_v:.2f}b/s suLossTicks={len(su_loss_rows)} resets={max_resets}")

    blip_false_releases = 0
    for f in blip_files:
        rows, errs = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
        if errs:
            failures.extend(errs)
            continue
        inv_errs, _ = check_universal_stage2a_invariants(f, rows)
        failures.extend(inv_errs)

        latched_seen = False
        blip_ticks_observed = 0
        for r in rows:
            eb = parse_bool(r["eb_latched"])
            su_lost = parse_bool(r["su_lost"])
            comm_lost = parse_bool(r["comm_lost"])
            rec_ticks = parse_int(r["eb_stable_recovery_ticks"])
            resets = parse_int(r["eb_reset_count"])
            v = parse_float(r["speed_bps"])

            if eb:
                latched_seen = True
                if not su_lost and not comm_lost and v > STOP_SPEED_THRESHOLD_BPS and 0 < rec_ticks < EB_STABLE_RECOVERY_REQUIRED_TICKS:
                    blip_ticks_observed += 1
            elif latched_seen and resets == 0:
                blip_false_releases += 1
                failures.append(f"{f.name}: SPURIOUS EB release at tick {r['apply_tick']} without valid reset")
                break

        if not latched_seen:
            failures.append(f"{f.name}: eb_latched never engaged")
        if blip_ticks_observed == 0:
            failures.append(f"{f.name}: no momentary RPM recovery blip ticks observed while moving under EB latch")

        final_v = parse_float(rows[-1]["speed_bps"])
        if final_v > STOP_SPEED_THRESHOLD_BPS:
            failures.append(f"{f.name}: did not reach full stop after blip (final speed={final_v:.3f} b/s)")

        details.append(f"{f.name}: blipTicksHeld={blip_ticks_observed} finalV={final_v:.3f}b/s")

    for f in comm_files:
        rows, errs = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
        if errs:
            failures.extend(errs)
            continue
        inv_errs, _ = check_universal_stage2a_invariants(f, rows)
        failures.extend(inv_errs)

        comm_loss_rows = [r for r in rows if parse_bool(r["comm_lost"])]
        if not comm_loss_rows:
            failures.append(f"{f.name}: comm_lost never triggered")
        else:
            unlatched = [r["apply_tick"] for r in comm_loss_rows if not parse_bool(r["eb_latched"])]
            if unlatched:
                failures.append(f"{f.name}: comm_lost without eb_latched on {len(unlatched)} tick(s)")

        stopped_under_eb = any(
            parse_bool(r["eb_latched"]) and parse_float(r["speed_bps"]) <= STOP_SPEED_THRESHOLD_BPS for r in rows
        )
        if not stopped_under_eb:
            failures.append(f"{f.name}: never reached full standstill under comm-loss EB latch")

        max_resets = max(parse_int(r["eb_reset_count"]) for r in rows)
        if max_resets < 1 or parse_bool(rows[-1]["eb_latched"]):
            failures.append(f"{f.name}: comm-loss EB latch was not released after recovery/reset")

        details.append(f"{f.name}: commLossTicks={len(comm_loss_rows)} resets={max_resets}")

    if failures:
        return GateResult("2A-T2", "FAIL", f"{len(failures)} failure(s) (blipFalseReleases={blip_false_releases})", failures + details)

    return GateResult(
        "2A-T2",
        "PASS",
        f"su={len(su_files)}, blip={len(blip_files)} (0% spurious release), comm={len(comm_files)} all PASS",
        details,
    )


def verify_2a_t3_atc_transponders(phase2a_dir: Path) -> GateResult:
    block_files = sorted(phase2a_dir.glob("2a_t3_block*_run*.csv"))
    tsr_files = sorted(phase2a_dir.glob("2a_t3_tsr*_run*.csv"))
    pass_files = sorted(phase2a_dir.glob("2a_t3_stop_pass*_run*.csv"))
    dead_files = sorted(phase2a_dir.glob("2a_t3_dead_section*_run*.csv"))

    if len(block_files) < 3 or len(tsr_files) < 3 or len(pass_files) < 3 or len(dead_files) < 3:
        return GateResult(
            "2A-T3",
            "INCONCLUSIVE",
            f"Need >=3 runs each: block={len(block_files)}/3, tsr={len(tsr_files)}/3, stop_pass={len(pass_files)}/3, dead_section={len(dead_files)}/3",
        )

    failures: list[str] = []
    details: list[str] = []

    for f in block_files:
        rows, errs = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
        if errs:
            failures.extend(errs)
            continue
        inv_errs, _ = check_universal_stage2a_invariants(f, rows)
        failures.extend(inv_errs)

        lead_dists = [parse_float(r["lead_train_dist_b"]) for r in rows if parse_float(r["lead_train_dist_b"]) < 5000.0]
        if not lead_dists:
            failures.append(f"{f.name}: no leading train occupancy detected (lead_train_dist_b always >= 5000)")
        else:
            min_dist = min(lead_dists)
            if min_dist < BLOCK_MIN_CLEARANCE_B:
                failures.append(f"{f.name}: encroached too close to leading train (min_dist={min_dist:.2f}b < {BLOCK_MIN_CLEARANCE_B:.1f}b)")
        final_v = parse_float(rows[-1]["speed_bps"])
        if final_v > STOP_SPEED_THRESHOLD_BPS:
            failures.append(f"{f.name}: did not stop behind leading block (finalV={final_v:.3f}b/s)")
        details.append(f"{f.name}: minLeadDist={min(lead_dists) if lead_dists else 9999.0:.2f}b finalV={final_v:.3f}b/s")

    for f in tsr_files:
        rows, errs = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
        if errs:
            failures.extend(errs)
            continue
        inv_errs, _ = check_universal_stage2a_invariants(f, rows)
        failures.extend(inv_errs)

        start_cnt = parse_int(rows[0]["transponder_pass_count"])
        end_cnt = parse_int(rows[-1]["transponder_pass_count"])
        tsr_crossed = any(r["last_transponder_mode"] == "tsr" for r in rows)
        if end_cnt <= start_cnt or not tsr_crossed:
            failures.append(f"{f.name}: TSR transponder missed (pass_count {start_cnt}->{end_cnt}, tsr_crossed={tsr_crossed})")

        tsr_active_rows = [r for r in rows if parse_float(r["active_tsr_bps"]) < 9000.0]
        if not tsr_active_rows:
            failures.append(f"{f.name}: active_tsr_bps never engaged")
        else:
            overspeeds = [
                (r["apply_tick"], parse_float(r["speed_bps"]) - parse_float(r["active_tsr_bps"]))
                for r in tsr_active_rows
                if parse_float(r["speed_bps"]) > parse_float(r["active_tsr_bps"]) + TSR_SPEED_TOLERANCE_BPS
            ]
            if overspeeds:
                worst = max(overspeeds, key=lambda x: x[1])
                failures.append(f"{f.name}: TSR overspeed +{worst[1]:.2f}b/s at tick {worst[0]}")
        details.append(f"{f.name}: xpPasses={end_cnt - start_cnt} activeTsrTicks={len(tsr_active_rows)}")

    saw_pass_on = False
    for f in pass_files:
        rows, errs = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
        if errs:
            failures.extend(errs)
            continue
        inv_errs, _ = check_universal_stage2a_invariants(f, rows)
        failures.extend(inv_errs)

        start_cnt = parse_int(rows[0]["transponder_pass_count"])
        end_cnt = parse_int(rows[-1]["transponder_pass_count"])
        mode_seen = any(r["last_transponder_mode"] == "ato_stop_pass" for r in rows)
        if end_cnt <= start_cnt or not mode_seen:
            failures.append(f"{f.name}: ato_stop_pass transponder missed (pass_count {start_cnt}->{end_cnt})")

        rs_on_pass = any(
            r["last_transponder_mode"] == "ato_stop_pass"
            and parse_int(r["last_transponder_redstone"]) > 0
            and parse_bool(r["ato_pass_mode"])
            for r in rows
        )
        if rs_on_pass:
            saw_pass_on = True
        details.append(f"{f.name}: xpPasses={end_cnt - start_cnt} rsPassTriggered={rs_on_pass}")

    if not saw_pass_on:
        failures.append("2A-T3 stop_pass: never verified Redstone>0 switching ato_pass_mode=true")

    for f in dead_files:
        rows, errs = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
        if errs:
            failures.extend(errs)
            continue
        inv_errs, _ = check_universal_stage2a_invariants(f, rows)
        failures.extend(inv_errs)

        start_cnt = parse_int(rows[0]["transponder_pass_count"])
        end_cnt = parse_int(rows[-1]["transponder_pass_count"])
        dead_rows = [r for r in rows if parse_bool(r["dead_section_notice"])]
        if end_cnt <= start_cnt or not dead_rows:
            failures.append(f"{f.name}: dead_section transponder missed or notice inactive")
        else:
            tract_during_notice = [r["apply_tick"] for r in dead_rows if parse_float(r["applied_traction"]) > 1e-4]
            if tract_during_notice:
                failures.append(
                    f"{f.name}: traction > 0 during dead_section_notice ({len(tract_during_notice)} ticks)"
                )
        details.append(f"{f.name}: xpPasses={end_cnt - start_cnt} noticeTicks={len(dead_rows)}")

    if failures:
        return GateResult("2A-T3", "FAIL", f"{len(failures)} failure(s)", failures + details)

    return GateResult(
        "2A-T3",
        "PASS",
        f"block={len(block_files)}, tsr={len(tsr_files)}, stop_pass={len(pass_files)}, dead_section={len(dead_files)} all PASS (0 missed transponders)",
        details,
    )


def verify_2a_reg_substeps3(phase2a_dir: Path) -> GateResult:
    files = sorted(phase2a_dir.glob("2a_reg*_run*.csv"))
    if len(files) < 3:
        return GateResult(
            "2A-REG",
            "INCONCLUSIVE",
            f"Found {len(files)}/3 required substeps=3 protection regression runs (2a_reg*_run*.csv)",
        )

    failures: list[str] = []
    details: list[str] = []
    unmanned_count = 0

    for f in files:
        rows, errs = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
        if errs:
            failures.extend(errs)
            continue
        inv_errs, is_unmanned = check_universal_stage2a_invariants(f, rows)
        failures.extend(inv_errs)
        if is_unmanned:
            unmanned_count += 1

        peak_v = max(parse_float(r["speed_bps"]) for r in rows)
        if peak_v < REG_MIN_INITIAL_SPEED_BPS:
            failures.append(f"{f.name}: peak speed {peak_v:.2f} b/s < {REG_MIN_INITIAL_SPEED_BPS:.1f} b/s")

        final_v = parse_float(rows[-1]["speed_bps"])
        if final_v > STOP_SPEED_THRESHOLD_BPS:
            failures.append(f"{f.name}: did not stop cleanly (final speed={final_v:.3f} b/s)")

        stopped_rows = [r for r in rows if parse_float(r["speed_bps"]) <= STOP_SPEED_THRESHOLD_BPS]
        if not stopped_rows:
            failures.append(f"{f.name}: no stopped rows recorded")
        else:
            uncovered = [r["apply_tick"] for r in stopped_rows if not parse_bool(r["all_cars_tier1_covered"])]
            if uncovered:
                failures.append(
                    f"{f.name}: 6-car Tier 1 coverage lost after stop on {len(uncovered)}/{len(stopped_rows)} tick(s)"
                )

        min_margin = min(parse_float(r["permit_end_s"]) - parse_float(r["tip_s"]) for r in rows)
        details.append(f"{f.name}: peak={peak_v:.2f}b/s minMargin={min_margin:.2f}b unmanned={is_unmanned} stoppedT1=100%")

    if unmanned_count < 1:
        failures.append(f"2A-REG requires >= 1 unmanned run (players_online==0), found {unmanned_count}")

    if failures:
        return GateResult("2A-REG", "FAIL", f"{len(failures)} failure(s)", failures + details)

    return GateResult(
        "2A-REG",
        "PASS",
        f"{len(files)}/{len(files)} runs PASS (substeps=3 exact, 0 duplicates, unmanned={unmanned_count}, 100% 6-car Tier 1 post-stop)",
        details,
    )


# =============================================================================
# Stage 2B Verification (2B-T1 .. 2B-T4 + Pre-Committed Budget JSON)
# =============================================================================

def check_universal_stage2b_invariants_fast(
    path: Path,
    rows: list[list[str]],
    idx: dict[str, int],
    max_wire_v: float = DEFAULT_MAX_WIRE_VOLTAGE_V,
    max_wait_ns: int = DEFAULT_MAX_MAIN_THREAD_WAIT_NS,
) -> list[str]:
    errors: list[str] = []
    i_tick = idx["apply_tick"]
    i_cars = idx["consist_cars"]
    i_sc = idx["substep_count"]
    i_sa = idx["substeps_applied"]
    i_dup = idx["duplicate_substep_count"]
    i_tip = idx["tip_s"]
    i_perm = idx["permit_end_s"]
    i_rev = idx["sticky_permit_revoked"]
    i_bridge = idx["bridging_detected"]
    i_v = idx["wire_voltage_v"]
    i_wait = idx["main_thread_wait_ns"]
    i_layer = idx["active_control_layer"]
    i_tract = idx["applied_traction"]
    i_brake = idx["applied_brake"]
    i_speed = idx["speed_bps"]

    min_cars = 999999
    bad_substep = 0
    dup_count = 0
    overrun_count = 0
    worst_overrun = 0.0
    revoked_total = 0
    bridging_count = 0
    max_voltage = 0.0
    max_wait = 0
    priority_inv = 0
    weak_emg = 0

    for r in rows:
        cars = int(r[i_cars])
        if cars < min_cars:
            min_cars = cars
        if int(r[i_sc]) != EXPECTED_SUBSTEPS or int(r[i_sa]) != EXPECTED_SUBSTEPS:
            bad_substep += 1
        if int(r[i_dup]) > 0:
            dup_count += 1
        ov = float(r[i_tip]) - float(r[i_perm])
        if ov > EPS:
            overrun_count += 1
            if ov > worst_overrun:
                worst_overrun = ov
        revoked_total += int(r[i_rev])
        if r[i_bridge].strip().lower() == "true":
            bridging_count += 1
        wv = float(r[i_v])
        if wv > max_voltage:
            max_voltage = wv
        wn = int(r[i_wait])
        if wn > max_wait:
            max_wait = wn
        layer = r[i_layer]
        if layer in ("engine_protection", "engine_eb_latch"):
            if float(r[i_tract]) > 1e-4:
                priority_inv += 1
            if float(r[i_speed]) > STOP_SPEED_THRESHOLD_BPS and float(r[i_brake]) < B_MIN_EXPECTED:
                weak_emg += 1

    if min_cars < MIN_CONSIST_CARS:
        errors.append(f"{path.name}: consist_cars={min_cars} < {MIN_CONSIST_CARS}")
    if bad_substep > 0:
        errors.append(f"{path.name}: substep_count/substeps_applied != {EXPECTED_SUBSTEPS} on {bad_substep} tick(s)")
    if dup_count > 0:
        errors.append(f"{path.name}: duplicate_substep_count > 0 on {dup_count} tick(s)")
    if overrun_count > 0:
        errors.append(f"{path.name}: permit overrun on {overrun_count} tick(s) (worst=+{worst_overrun:.4f}b)")
    if revoked_total > 0:
        errors.append(f"{path.name}: sticky_permit_revoked={revoked_total} > 0")
    if bridging_count > 0:
        errors.append(f"{path.name}: cross-feeder bridging_detected on {bridging_count} tick(s)")
    if max_voltage > max_wire_v + 1e-2:
        errors.append(f"{path.name}: wire_voltage_v={max_voltage:.1f}V exceeds {max_wire_v:.1f}V cap")
    if max_wait > max_wait_ns:
        errors.append(f"{path.name}: main_thread_wait_ns={max_wait}ns exceeds {max_wait_ns}ns non-blocking cap")
    if priority_inv > 0:
        errors.append(f"{path.name}: control priority inversion (traction > 0 under protection/EB) on {priority_inv} tick(s)")
    if weak_emg > 0:
        errors.append(f"{path.name}: Layer [4] b_min violated (applied_brake < {B_MIN_EXPECTED}) on {weak_emg} tick(s)")

    return errors


def verify_2b_t1_blended_regen(phase2b_dir: Path) -> GateResult:
    regen_files = sorted(phase2b_dir.glob("2b_t1_regen*_run*.csv"))
    fail_files = sorted(phase2b_dir.glob("2b_t1_fail*_run*.csv"))
    eddy_files = sorted(phase2b_dir.glob("2b_t1_eddy*_run*.csv"))

    if len(regen_files) < 3 or len(fail_files) < 3 or len(eddy_files) < 3:
        return GateResult(
            "2B-T1",
            "INCONCLUSIVE",
            f"Need >=3 runs each: regen={len(regen_files)}/3, fail={len(fail_files)}/3, eddy={len(eddy_files)}/3",
        )

    failures: list[str] = []
    details: list[str] = []

    # (1) Normal blended regen + absorber / overvoltage fade
    for f in regen_files:
        rows, idx, errs = load_csv_fast(f, EXPECTED_STAGE2B_COLUMNS)
        if errs:
            failures.extend(errs)
            continue
        failures.extend(check_universal_stage2b_invariants_fast(f, rows, idx))

        max_regen_b = max(float(r[idx["regen_brake_bps2"]]) for r in rows)
        max_reg_inj = max(float(r[idx["regen_injected_w"]]) for r in rows)
        max_reg_acc = max(float(r[idx["regen_accepted_w"]]) for r in rows)
        max_abs_w = max(float(r[idx["absorber_power_w"]]) for r in rows)
        min_fade = min(float(r[idx["regen_fade_factor"]]) for r in rows)
        max_v = max(float(r[idx["wire_voltage_v"]]) for r in rows)

        if max_regen_b < 0.2:
            failures.append(f"{f.name}: regen_brake_bps2 never active (max={max_regen_b:.3f})")
        if max_reg_inj < 10_000.0 or max_reg_acc < 5_000.0:
            failures.append(
                f"{f.name}: insufficient CEE regen power (injected={max_reg_inj:.0f}W, accepted={max_reg_acc:.0f}W)"
            )
        if max_abs_w < 5_000.0 and min_fade > 0.99:
            failures.append(
                f"{f.name}: neither regen_absorber absorption (max={max_abs_w:.0f}W) nor OV fade (minFade={min_fade:.3f}) observed"
            )
        details.append(
            f"{f.name}: maxRegen={max_regen_b:.2f}b/s^2 acc={max_reg_acc/1000:.1f}kW abs={max_abs_w/1000:.1f}kW maxV={max_v:.0f}V minFade={min_fade:.2f}"
        )

    # (2) Disconnect / TTL regen loss -> <= 1 tick lower-brake handoff
    for f in fail_files:
        rows, idx, errs = load_csv_fast(f, EXPECTED_STAGE2B_COLUMNS)
        if errs:
            failures.extend(errs)
            continue
        failures.extend(check_universal_stage2b_invariants_fast(f, rows, idx))

        handoff_rows = [r for r in rows if parse_bool(r[idx["regen_failed_handoff"]])]
        if not handoff_rows:
            failures.append(f"{f.name}: regen_failed_handoff never triggered")
        else:
            max_lat = max(int(r[idx["handoff_latency_ticks"]]) for r in handoff_rows)
            if max_lat > 1:
                failures.append(f"{f.name}: lower-brake handoff latency={max_lat} ticks > 1 tick")
            gap_ticks = 0
            for r in handoff_rows:
                dem = float(r[idx["brake_demand_bps2"]])
                reg = float(r[idx["regen_brake_bps2"]])
                lower = (
                    float(r[idx["eddy_brake_bps2"]])
                    + float(r[idx["air_brake_bps2"]])
                    + float(r[idx["emergency_brake_bps2"]])
                )
                link_down = (not parse_bool(r[idx["panto_connected"]])) or (not parse_bool(r[idx["result_valid"]]))
                effective = lower if link_down else (reg + lower)
                if dem > 0.5 and effective < 0.85 * min(dem, 5.0):
                    gap_ticks += 1
            if gap_ticks > 0:
                failures.append(f"{f.name}: lower-brake handoff shortfall on {gap_ticks} tick(s)")

        # Whenever disconnected or result invalid, regen_brake_bps2 must immediately be 0
        illegal_regen = [
            r[idx["apply_tick"]]
            for r in rows
            if (not parse_bool(r[idx["panto_connected"]]) or not parse_bool(r[idx["result_valid"]]))
            and float(r[idx["regen_brake_bps2"]]) > 1e-4
        ]
        if illegal_regen:
            failures.append(
                f"{f.name}: regen_brake_bps2 > 0 while disconnected/invalid ({len(illegal_regen)} ticks, first={illegal_regen[0]})"
            )
        details.append(f"{f.name}: handoffTicks={len(handoff_rows)}")

    # (3) Eddy-current thermal trip & Layer [4] b_min invariance under air overheat
    for f in eddy_files:
        rows, idx, errs = load_csv_fast(f, EXPECTED_STAGE2B_COLUMNS)
        if errs:
            failures.extend(errs)
            continue
        failures.extend(check_universal_stage2b_invariants_fast(f, rows, idx))

        eddy_trip_rows = [r for r in rows if parse_bool(r[idx["eddy_overheated"]])]
        if not eddy_trip_rows:
            failures.append(f"{f.name}: eddy_overheated thermal lockout never observed")
        else:
            leak = [r[idx["apply_tick"]] for r in eddy_trip_rows if float(r[idx["eddy_brake_bps2"]]) > 1e-4]
            if leak:
                failures.append(f"{f.name}: eddy_brake_bps2 > 0 while eddy_overheated ({len(leak)} ticks)")
            has_air_or_emg = any(
                float(r[idx["air_brake_bps2"]]) > 0.2 or float(r[idx["emergency_brake_bps2"]]) >= B_MIN_EXPECTED
                for r in eddy_trip_rows
            )
            if not has_air_or_emg:
                failures.append(f"{f.name}: no air/emergency brake pickup during eddy overheat")

        emg_hot_rows = [
            r
            for r in rows
            if r[idx["active_control_layer"]] in ("engine_protection", "engine_eb_latch")
            and float(r[idx["air_efficiency"]]) < 0.95
        ]
        if emg_hot_rows:
            min_emg = min(float(r[idx["applied_brake"]]) for r in emg_hot_rows)
            if min_emg < B_MIN_EXPECTED:
                failures.append(f"{f.name}: Layer [4] brake degraded to {min_emg:.2f} < {B_MIN_EXPECTED} under hot air brake")
        details.append(f"{f.name}: eddyTripTicks={len(eddy_trip_rows)} emgHotTicks={len(emg_hot_rows)}")

    if failures:
        return GateResult("2B-T1", "FAIL", f"{len(failures)} failure(s)", failures + details)
    return GateResult(
        "2B-T1",
        "PASS",
        f"regen={len(regen_files)}, fail={len(fail_files)} (<=1t handoff), eddy={len(eddy_files)} (Layer 4 b_min invariant) all PASS",
        details,
    )


def verify_2b_t2_aero_tunnel(phase2b_dir: Path) -> GateResult:
    open_files = sorted(phase2b_dir.glob("2b_t2_open*_run*.csv"))
    plain_files = sorted(phase2b_dir.glob("2b_t2_plain*_run*.csv"))
    hood_files = sorted(phase2b_dir.glob("2b_t2_hood*_run*.csv"))

    if len(open_files) < 3 or len(plain_files) < 3 or len(hood_files) < 3:
        return GateResult(
            "2B-T2",
            "INCONCLUSIVE",
            f"Need >=3 runs each: open={len(open_files)}/3, plain={len(plain_files)}/3, hood={len(hood_files)}/3",
        )

    failures: list[str] = []
    details: list[str] = []

    open_rhos: list[float] = []
    plain_max_rhos: list[float] = []
    plain_peaks: list[float] = []
    hood_peaks: list[float] = []

    for label, files in (("open", open_files), ("plain", plain_files), ("hood", hood_files)):
        for f in files:
            rows, idx, errs = load_csv_fast(f, EXPECTED_STAGE2B_COLUMNS)
            if errs:
                failures.extend(errs)
                continue
            failures.extend(check_universal_stage2b_invariants_fast(f, rows, idx))

            max_recalc = max(int(r[idx["c_aero_recalc_count"]]) for r in rows)
            if max_recalc > 0:
                failures.append(f"{f.name}: c_aero_recalc_count={max_recalc} > 0 (must be 0 during motion)")

            min_c = min(float(r[idx["c_aero_cached"]]) for r in rows)
            if min_c <= 0.0:
                failures.append(f"{f.name}: c_aero_cached={min_c:.6f} <= 0")

            rhos = [float(r[idx["rho_eff"]]) for r in rows]
            peaks = [float(r[idx["tunnel_pressure_peak_pa"]]) for r in rows]
            in_tun_rows = [r for r in rows if parse_bool(r[idx["in_tunnel"]])]

            if label == "open":
                open_rhos.append(statistics.mean(rhos))
                details.append(f"{f.name}: meanRho={statistics.mean(rhos):.3f} recalc={max_recalc}")
            elif label == "plain":
                if not in_tun_rows:
                    failures.append(f"{f.name}: in_tunnel never true during plain tunnel run")
                else:
                    if any(parse_bool(r[idx["tunnel_hood_detected"]]) for r in in_tun_rows):
                        failures.append(f"{f.name}: plain tunnel unexpectedly flagged tunnel_hood_detected=true")
                plain_max_rhos.append(max(rhos))
                plain_peaks.append(max(peaks))
                details.append(f"{f.name}: maxRho={max(rhos):.3f} peakPa={max(peaks):.1f} recalc={max_recalc}")
            else:
                if not in_tun_rows:
                    failures.append(f"{f.name}: in_tunnel never true during hooded tunnel run")
                elif not any(parse_bool(r[idx["tunnel_hood_detected"]]) for r in in_tun_rows):
                    failures.append(f"{f.name}: tunnel_hood_detected never true during hooded tunnel run")
                hood_peaks.append(max(peaks))
                details.append(f"{f.name}: maxRho={max(rhos):.3f} peakPa={max(peaks):.1f} hood=true recalc={max_recalc}")

    if open_rhos and plain_max_rhos:
        if min(plain_max_rhos) <= max(open_rhos) * 1.15:
            failures.append(
                f"2B-T2: plain tunnel rho_eff ({min(plain_max_rhos):.3f}) did not exceed open-air ({max(open_rhos):.3f}) by >=15%"
            )
    if plain_peaks and hood_peaks:
        mean_plain = statistics.mean(plain_peaks)
        mean_hood = statistics.mean(hood_peaks)
        if mean_plain <= 50.0:
            failures.append(f"2B-T2: plain tunnel pressure peak too small ({mean_plain:.1f} Pa)")
        elif mean_hood >= mean_plain * 0.80:
            failures.append(
                f"2B-T2: portal hood failed >=20% micro-pressure wave reduction (hood={mean_hood:.1f}Pa vs plain={mean_plain:.1f}Pa)"
            )
        else:
            reduction_pct = (1.0 - mean_hood / mean_plain) * 100.0
            details.append(f"Hood pressure peak reduction: {reduction_pct:.1f}% ({mean_plain:.1f} -> {mean_hood:.1f} Pa)")

    if failures:
        return GateResult("2B-T2", "FAIL", f"{len(failures)} failure(s)", failures + details)
    return GateResult(
        "2B-T2",
        "PASS",
        f"open={len(open_files)}, plain={len(plain_files)}, hood={len(hood_files)} PASS (C_aero recalc=0, hood peak mitigated)",
        details,
    )


def verify_2b_t3_vvvf_sound(phase2b_dir: Path) -> GateResult:
    files = sorted(phase2b_dir.glob("2b_t3_vvvf*_run*.csv"))
    if not files:
        return GateResult("2B-T3", "INCONCLUSIVE", "No 2b_t3_vvvf*_run*.csv files found")

    failures: list[str] = []
    details: list[str] = []
    profiles_seen: set[str] = set()

    for f in files:
        rows, errs = load_csv_rows(f, EXPECTED_VVVF_COLUMNS)
        if errs:
            failures.extend(errs)
            continue

        # Zero server audio overhead & OpenAL pitch bounds [0.50, 2.00]
        overhead_hits = [r["client_tick"] for r in rows if parse_float(r["server_overhead_ms"]) > 1e-6]
        if overhead_hits:
            failures.append(f"{f.name}: server_overhead_ms > 0 on {len(overhead_hits)} row(s)")

        bad_pitch = [
            r["client_tick"]
            for r in rows
            if not (0.50 <= parse_float(r["inverter_pitch"]) <= 2.00)
            or not (0.50 <= parse_float(r["gear_pitch"]) <= 2.00)
        ]
        if bad_pitch:
            failures.append(f"{f.name}: pitch out of [0.50, 2.00] OpenAL bounds on {len(bad_pitch)} row(s)")

        for r in rows:
            profiles_seen.add(r["sound_profile"])

        # Traction: active inverter + >=2 distinct inverter modes
        tract_rows = [
            r for r in rows
            if parse_float(r["traction_ratio"]) > 0.1 and parse_bool(r["hv_energized"]) and parse_float(r["speed_bps"]) > 2.0
        ]
        if not tract_rows:
            failures.append(f"{f.name}: no energized traction rows observed")
        else:
            modes = {r["inverter_mode"] for r in tract_rows if parse_float(r["inverter_vol"]) > 0.05}
            if len(modes) < 2:
                failures.append(f"{f.name}: expected >=2 active inverter modes across speed range, saw {sorted(modes)}")

        # Coast: inverter vol MUST be 0.0 while gear remains active
        coast_rows = [
            r for r in rows
            if parse_float(r["traction_ratio"]) <= 0.01
            and parse_float(r["regen_ratio"]) <= 0.01
            and parse_float(r["speed_bps"]) >= 10.0
        ]
        if not coast_rows:
            failures.append(f"{f.name}: no coasting phase rows observed")
        else:
            coast_inv_leak = [r["client_tick"] for r in coast_rows if parse_float(r["inverter_vol"]) > 1e-4]
            if coast_inv_leak:
                failures.append(f"{f.name}: inverter_vol > 0 during coast ({len(coast_inv_leak)} ticks, first={coast_inv_leak[0]})")
            coast_gear_dead = [r["client_tick"] for r in coast_rows if parse_float(r["gear_vol"]) <= 0.05]
            if coast_gear_dead:
                failures.append(f"{f.name}: gear_vol dropped during coast ({len(coast_gear_dead)} ticks)")

        # Disconnected / regen-loss: inverter vol MUST immediately drop to 0.0
        disc_rows = [r for r in rows if not parse_bool(r["hv_energized"])]
        if not disc_rows:
            failures.append(f"{f.name}: no disconnected (hv_energized=false) rows observed")
        else:
            disc_inv_leak = [r["client_tick"] for r in disc_rows if parse_float(r["inverter_vol"]) > 1e-4]
            if disc_inv_leak:
                failures.append(
                    f"{f.name}: inverter_vol > 0 while disconnected ({len(disc_inv_leak)} ticks, first={disc_inv_leak[0]})"
                )

        # Re-energize recovery after disconnect
        re_rows = [r for r in rows if r["phase_tag"] == "re_energize" or parse_float(r["re_energize_ramp"]) < 0.99]
        if not any(parse_bool(r["hv_energized"]) and parse_float(r["inverter_vol"]) > 0.05 for r in re_rows):
            failures.append(f"{f.name}: re-energization inverter recovery not observed")

        # Tunnel layer
        tun_rows = [r for r in rows if parse_bool(r["in_tunnel"])]
        if not tun_rows or max(parse_float(r["tunnel_vol"]) for r in tun_rows) <= 0.05:
            failures.append(f"{f.name}: tunnel rumble layer never activated in tunnel")

        # Gear pitch continuity vs speed
        low_v_gear = [parse_float(r["gear_pitch"]) for r in rows if 8.0 <= parse_float(r["speed_bps"]) <= 18.0]
        high_v_gear = [parse_float(r["gear_pitch"]) for r in rows if parse_float(r["speed_bps"]) >= 60.0]
        if low_v_gear and high_v_gear and statistics.mean(high_v_gear) <= statistics.mean(low_v_gear):
            failures.append(
                f"{f.name}: gear_pitch did not rise with speed (low={statistics.mean(low_v_gear):.3f}, high={statistics.mean(high_v_gear):.3f})"
            )

        details.append(f"{f.name}: rows={len(rows)} coast={len(coast_rows)} disc={len(disc_rows)} tun={len(tun_rows)}")

    for req_prof in ("vvvf_sic_hsr", "vvvf_gto_tilting"):
        if req_prof not in profiles_seen:
            failures.append(f"2B-T3: missing required VVVF profile '{req_prof}' (seen={sorted(profiles_seen)})")

    if failures:
        return GateResult("2B-T3", "FAIL", f"{len(failures)} failure(s)", failures + details)
    return GateResult(
        "2B-T3",
        "PASS",
        f"{len(files)} VVVF run(s) PASS (profiles={sorted(profiles_seen)}, 0ms server load, exact coast/disconnect cutout)",
        details,
    )


def load_baseline_mspt(phase2b_dir: Path) -> tuple[dict[str, float] | None, list[str]]:
    json_path = phase2b_dir / "2b_t4_baseline_mspt.json"
    if json_path.exists():
        data = json.loads(json_path.read_text(encoding="utf-8"))
        for k in ("mean_ms", "p95_ms", "p99_ms"):
            if k not in data:
                return None, [f"{json_path.name}: missing key '{k}'"]
        return {k: float(data[k]) for k in ("mean_ms", "p95_ms", "p99_ms")}, []

    csv_files = sorted(phase2b_dir.glob("2b_t4_baseline*_run*.csv"))
    if not csv_files:
        return None, []

    all_ticks: list[float] = []
    for f in csv_files:
        with f.open("r", encoding="utf-8", newline="") as fp:
            reader = csv.DictReader(fp)
            if not reader.fieldnames or "tick_ms" not in reader.fieldnames:
                return None, [f"{f.name}: baseline CSV missing 'tick_ms' column"]
            for row in reader:
                all_ticks.append(parse_float(row["tick_ms"]))
    if not all_ticks:
        return None, ["Baseline CSVs contain 0 rows"]
    all_ticks.sort()
    return {
        "mean_ms": statistics.mean(all_ticks),
        "p95_ms": percentile(all_ticks, 95.0),
        "p99_ms": percentile(all_ticks, 99.0),
    }, []


def verify_2b_t4_endurance_perf(phase2b_dir: Path, budget_path: Path) -> GateResult:
    if not budget_path.exists():
        return GateResult("2B-T4", "FAIL", f"Missing pre-committed budget JSON: {budget_path}")
    try:
        budget = json.loads(budget_path.read_text(encoding="utf-8"))
    except Exception as ex:
        return GateResult("2B-T4", "FAIL", f"Malformed budget JSON {budget_path}: {ex}")

    obs_req = budget.get("observation_requirements", {})
    safety = budget.get("safety_invariants", {})
    profiles = budget.get("profiles", {})

    min_duration_s = int(obs_req.get("min_duration_seconds", 600))
    min_ticks = min_duration_s * 20
    min_runs = int(obs_req.get("min_runs_per_condition", 3))
    max_wire_v = float(safety.get("max_wire_voltage_v", DEFAULT_MAX_WIRE_VOLTAGE_V))
    max_wait_ns = int(safety.get("main_thread_wait_max_ns", DEFAULT_MAX_MAIN_THREAD_WAIT_NS))

    baseline, base_errs = load_baseline_mspt(phase2b_dir)
    if base_errs:
        return GateResult("2B-T4", "FAIL", "Invalid baseline MSPT reference", base_errs)

    profile_specs = [
        ("single_consist_pregen", "2b_t4_1c_pregen_run*.csv", 1, False),
        ("single_consist_ungen", "2b_t4_1c_ungen_run*.csv", 1, True),
        ("three_consist_pregen", "2b_t4_3c_pregen_run*.csv", 3, False),
        ("three_consist_ungen", "2b_t4_3c_ungen_run*.csv", 3, True),
    ]

    missing_summary: list[str] = []
    if baseline is None:
        missing_summary.append("baseline(2b_t4_baseline_mspt.json or 2b_t4_baseline*_run*.csv)=0")
    matched_files: dict[str, list[Path]] = {}
    for prof_key, pattern, _, _ in profile_specs:
        found = sorted(phase2b_dir.glob(pattern))
        matched_files[prof_key] = found
        if len(found) < min_runs:
            missing_summary.append(f"{prof_key}={len(found)}/{min_runs}")

    if missing_summary:
        return GateResult(
            "2B-T4",
            "INCONCLUSIVE",
            "Missing required endurance runs: " + ", ".join(missing_summary),
        )

    assert baseline is not None
    failures: list[str] = []
    details: list[str] = [
        f"Baseline MSPT: mean={baseline['mean_ms']:.2f}ms p95={baseline['p95_ms']:.2f}ms p99={baseline['p99_ms']:.2f}ms"
    ]

    for prof_key, _, min_consists, expect_ungen in profile_specs:
        prof_budget = profiles.get(prof_key)
        if not prof_budget:
            failures.append(f"Budget JSON missing profile '{prof_key}'")
            continue

        d_mean_max = float(prof_budget["delta_mspt_mean_max_ms"])
        d_p95_max = float(prof_budget["delta_mspt_p95_max_ms"])
        d_p99_max = float(prof_budget["delta_mspt_p99_max_ms"])
        max_chunks_cap = int(prof_budget["max_effective_loaded_chunks"])
        max_lat_cap = int(prof_budget["max_cee_result_latency_ticks"])
        max_pending_cap = int(prof_budget["max_concurrent_new_gen_chunks"])
        max_req_cap = int(prof_budget["max_new_gen_requests_per_tick"])

        for f in matched_files[prof_key]:
            rows, idx, errs = load_csv_fast(f, EXPECTED_STAGE2B_COLUMNS)
            if errs:
                failures.extend(errs)
                continue

            failures.extend(
                check_universal_stage2b_invariants_fast(f, rows, idx, max_wire_v=max_wire_v, max_wait_ns=max_wait_ns)
            )

            i_tick = idx["apply_tick"]
            i_mspt = idx["tick_ms"]
            i_chunks = idx["effective_loaded_chunks"]
            i_lat = idx["solver_latency_ticks"]
            i_valid = idx["result_valid"]
            i_pend = idx["pending_new_gen_chunks"]
            i_req = idx["new_gen_requests_this_tick"]
            i_cnt = idx["active_consist_count"]

            first_tick = int(rows[0][i_tick])
            last_tick = int(rows[-1][i_tick])
            tick_span = last_tick - first_tick
            if tick_span < min_ticks:
                failures.append(
                    f"{f.name}: duration {tick_span / 20.0:.1f}s ({tick_span} ticks) < required {min_duration_s}s ({min_ticks} ticks)"
                )

            tick_ms_vals: list[float] = []
            max_chunks = 0
            max_lat = 0
            max_pend = 0
            max_req = 0
            min_active_consists = 999999
            hang_count = 0
            max_gap = 0
            prev_t = first_tick

            for r in rows:
                t = int(r[i_tick])
                gap = t - prev_t
                if gap > max_gap:
                    max_gap = gap
                prev_t = t

                ms = float(r[i_mspt])
                tick_ms_vals.append(ms)
                if ms >= HANG_TICK_THRESHOLD_MS:
                    hang_count += 1

                ch = int(r[i_chunks])
                if ch > max_chunks:
                    max_chunks = ch

                if parse_bool(r[i_valid]):
                    lat = int(r[i_lat])
                    if lat > max_lat:
                        max_lat = lat

                p_ng = int(r[i_pend])
                if p_ng > max_pend:
                    max_pend = p_ng
                r_ng = int(r[i_req])
                if r_ng > max_req:
                    max_req = r_ng

                ac = int(r[i_cnt])
                if ac < min_active_consists:
                    min_active_consists = ac

            if min_active_consists < min_consists:
                failures.append(
                    f"{f.name}: active_consist_count={min_active_consists} < required {min_consists} for {prof_key}"
                )
            if hang_count > 0:
                failures.append(f"{f.name}: detected {hang_count} server hang tick(s) >= {HANG_TICK_THRESHOLD_MS:.0f}ms")
            if max_gap > MAX_ALLOWED_TICK_GAP:
                failures.append(f"{f.name}: apply_tick gap={max_gap} > {MAX_ALLOWED_TICK_GAP} ticks")

            tick_ms_vals.sort()
            r_mean = statistics.mean(tick_ms_vals)
            r_p95 = percentile(tick_ms_vals, 95.0)
            r_p99 = percentile(tick_ms_vals, 99.0)
            d_mean = r_mean - baseline["mean_ms"]
            d_p95 = r_p95 - baseline["p95_ms"]
            d_p99 = r_p99 - baseline["p99_ms"]

            if d_mean > d_mean_max:
                failures.append(f"{f.name}: delta_mspt_mean={d_mean:+.2f}ms > {d_mean_max:.2f}ms ({prof_key})")
            if d_p95 > d_p95_max:
                failures.append(f"{f.name}: delta_mspt_p95={d_p95:+.2f}ms > {d_p95_max:.2f}ms ({prof_key})")
            if d_p99 > d_p99_max:
                failures.append(f"{f.name}: delta_mspt_p99={d_p99:+.2f}ms > {d_p99_max:.2f}ms ({prof_key})")
            if max_chunks > max_chunks_cap:
                failures.append(f"{f.name}: max_effective_loaded_chunks={max_chunks} > {max_chunks_cap} ({prof_key})")
            if max_lat > max_lat_cap:
                failures.append(f"{f.name}: max_cee_latency={max_lat}t > {max_lat_cap}t ({prof_key})")
            if max_pend > max_pending_cap:
                failures.append(f"{f.name}: max_pending_new_gen_chunks={max_pend} > {max_pending_cap} ({prof_key})")
            if max_req > max_req_cap:
                failures.append(f"{f.name}: max_new_gen_requests_per_tick={max_req} > {max_req_cap} ({prof_key})")
            if expect_ungen and max_pend == 0 and max_req == 0:
                failures.append(f"{f.name}: ungenerated-chunk profile never exercised new chunk generation (pend=0, req=0)")

            details.append(
                f"{f.name} [{prof_key}]: dur={tick_span/20.0:.0f}s dMSPT=({d_mean:+.2f}/{d_p95:+.2f}/{d_p99:+.2f})ms "
                f"maxChunks={max_chunks}/{max_chunks_cap} maxLat={max_lat}t newGen={max_pend}/{max_req}"
            )

    if failures:
        return GateResult("2B-T4", "FAIL", f"{len(failures)} budget/endurance failure(s)", failures + details)
    return GateResult(
        "2B-T4",
        "PASS",
        f"All 4 profiles ({min_runs}x{min_duration_s}s each) strictly within {budget_path.name} ceilings (0 hangs, 0 violations)",
        details,
    )


def verify_server_log(server_log: Path | None) -> GateResult:
    if server_log is None:
        return GateResult("SERVER-LOG", "INCONCLUSIVE", "No --server-log path specified")
    if not server_log.exists():
        return GateResult("SERVER-LOG", "FAIL", f"Server log not found: {server_log}")

    hits: list[str] = []
    with server_log.open("r", encoding="utf-8", errors="replace") as f:
        for lineno, line in enumerate(f, start=1):
            for pat in SERVER_LOG_ERROR_PATTERNS:
                if pat.search(line):
                    hits.append(f"L{lineno}: {line.strip()[:160]}")
                    break
    if hits:
        return GateResult("SERVER-LOG", "FAIL", f"Found {len(hits)} anomaly line(s) in {server_log.name}", hits[:20])
    return GateResult("SERVER-LOG", "PASS", f"0 anomalies in {server_log.name}")


def evaluate_stage2a(phase2a_dir: Path, server_log: Path | None) -> list[GateResult]:
    results = [
        verify_2a_t1_ato(phase2a_dir),
        verify_2a_t2_eb_latch(phase2a_dir),
        verify_2a_t3_atc_transponders(phase2a_dir),
        verify_2a_reg_substeps3(phase2a_dir),
    ]
    if server_log is not None:
        results.append(verify_server_log(server_log))
    return results


def evaluate_stage2b(phase2b_dir: Path, budget_path: Path, server_log: Path | None) -> list[GateResult]:
    results = [
        verify_2b_t1_blended_regen(phase2b_dir),
        verify_2b_t2_aero_tunnel(phase2b_dir),
        verify_2b_t3_vvvf_sound(phase2b_dir),
        verify_2b_t4_endurance_perf(phase2b_dir, budget_path),
    ]
    if server_log is not None:
        results.append(verify_server_log(server_log))
    return results


def overall_status(results: list[GateResult]) -> tuple[str, int]:
    if any(r.status == "FAIL" for r in results):
        return "FAIL", 1
    if any(r.status == "INCONCLUSIVE" for r in results):
        return "INCONCLUSIVE", 2
    return "PASS", 0


# =============================================================================
# Built-in --self-test (Stage 2A + Stage 2B synthetic positive & negative suite)
# =============================================================================

def make_row(**overrides: Any) -> dict[str, Any]:
    row: dict[str, Any] = {
        "obs_tick": 100,
        "apply_tick": 101,
        "cmd_id": 1,
        "cmd_gen": 1,
        "cmd_status": "OK",
        "substep_count": 3,
        "substeps_applied": 3,
        "duplicate_substep_count": 0,
        "consist_cars": 6,
        "players_online": 1,
        "unmanned_run": False,
        "speed_bps": 80.0,
        "tip_s": 100.0,
        "tail_s": 44.0,
        "permit_end_s": 1200.0,
        "d_ready": 1100.0,
        "env_v": 90.0,
        "all_cars_tier1_covered": True,
        "sticky_permit_revoked": 0,
        "active_control_layer": "ato_cruise",
        "engine_limit_bps": 80.0,
        "atc_limit_bps": 80.0,
        "ato_target_bps": 80.0,
        "effective_limit_bps": 80.0,
        "applied_traction": 7.2,
        "applied_brake": 0.0,
        "effective_decel_bps2": 0.0,
        "has_computer": True,
        "computer_rpm": 128.0,
        "computer_su_ok": True,
        "backup_source": "flywheel",
        "backup_remaining_s": 12.0,
        "su_lost": False,
        "comm_lost": False,
        "eb_latched": False,
        "eb_latch_reason": "none",
        "eb_stable_recovery_ticks": 0,
        "eb_reset_count": 0,
        "atc_operational": True,
        "ato_operational": True,
        "ato_enabled": True,
        "ato_phase": "cruise",
        "station_target_s": 1100.0,
        "station_distance_b": 1000.0,
        "station_stop_error_b": -1000.0,
        "ato_stopped_at_target": False,
        "lead_train_dist_b": 9999.0,
        "active_tsr_bps": 9999.0,
        "dead_section_notice": False,
        "ato_pass_mode": False,
        "grade_warning_pct": 0.0,
        "transponder_pass_count": 0,
        "last_transponder_mode": "none",
        "last_transponder_redstone": 0,
        "effective_loaded_chunks": 1200,
        "tick_ms": 4.2,
        "bench_tag": "stage2a",
    }
    row.update(overrides)
    return row


def make_2b_row(**overrides: Any) -> dict[str, Any]:
    row: dict[str, Any] = {
        "obs_tick": 100,
        "apply_tick": 101,
        "cmd_id": 1,
        "cmd_gen": 1,
        "cmd_status": "OK",
        "substep_count": 3,
        "substeps_applied": 3,
        "duplicate_substep_count": 0,
        "consist_cars": 6,
        "players_online": 0,
        "unmanned_run": True,
        "speed_bps": 75.0,
        "tip_s": 200.0,
        "tail_s": 144.0,
        "permit_end_s": 1200.0,
        "d_ready": 1000.0,
        "env_v": 85.0,
        "all_cars_tier1_covered": True,
        "sticky_permit_revoked": 0,
        "active_control_layer": "blended_service_brake",
        "applied_traction": 0.0,
        "applied_brake": 0.0,
        "effective_decel_bps2": 0.0,
        "brake_demand_bps2": 0.0,
        "regen_brake_bps2": 0.0,
        "eddy_brake_bps2": 0.0,
        "air_brake_bps2": 0.0,
        "emergency_brake_bps2": 0.0,
        "eddy_temp_c": 35.0,
        "eddy_overheated": False,
        "air_temp_c": 35.0,
        "air_efficiency": 1.0,
        "regen_fade_factor": 1.0,
        "regen_failed_handoff": False,
        "handoff_latency_ticks": 0,
        "circuit_gen": 4,
        "result_gen": 4,
        "result_age_ticks": 1,
        "result_valid": True,
        "bridging_detected": False,
        "panto_connected": True,
        "wire_voltage_v": 15200.0,
        "drawn_power_w": 0.0,
        "regen_injected_w": 0.0,
        "regen_accepted_w": 0.0,
        "absorber_power_w": 0.0,
        "absorber_voltage_v": 15200.0,
        "cee_solve_ms": 0.28,
        "main_thread_wait_ns": 180,
        "solver_latency_ticks": 1,
        "c_aero_cached": 0.0085,
        "c_aero_recalc_count": 0,
        "rho_eff": 1.225,
        "davis_resist_accel_bps2": 7.05,
        "aero_drag_accel_bps2": 0.25,
        "in_tunnel": False,
        "tunnel_blockage_ratio": 0.0,
        "tunnel_hood_detected": False,
        "tunnel_pressure_peak_pa": 0.0,
        "active_consist_count": 1,
        "effective_loaded_chunks": 1720,
        "baseline_loaded_chunks": 2200,
        "hsr_added_chunks": 1200,
        "tier1_effective_chunks": 810,
        "tier2_effective_chunks": 1550,
        "pending_new_gen_chunks": 0,
        "new_gen_requests_this_tick": 0,
        "tick_ms": 5.5,
        "bench_tag": "stage2b",
    }
    row.update(overrides)
    return row


def write_synthetic_csv(path: Path, rows: list[dict[str, Any]], columns: list[str] = EXPECTED_STAGE2A_COLUMNS) -> None:
    with path.open("w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=columns)
        w.writeheader()
        for r in rows:
            out = {k: ("true" if v is True else ("false" if v is False else v)) for k, v in r.items()}
            w.writerow(out)


def write_fast_endurance_csv(path: Path, template_row: dict[str, Any], num_ticks: int, spike_tick_ms: float | None = None) -> None:
    """Writes a contiguous `num_ticks` Stage 2B endurance CSV quickly (~20ms for 12,005 rows)."""
    base_vals = [
        ("true" if template_row[c] is True else ("false" if template_row[c] is False else str(template_row[c])))
        for c in EXPECTED_STAGE2B_COLUMNS
    ]
    i_obs = EXPECTED_STAGE2B_COLUMNS.index("obs_tick")
    i_app = EXPECTED_STAGE2B_COLUMNS.index("apply_tick")
    i_ms = EXPECTED_STAGE2B_COLUMNS.index("tick_ms")
    base_ms = float(template_row["tick_ms"])

    lines = [",".join(EXPECTED_STAGE2B_COLUMNS)]
    for t in range(num_ticks):
        vals = base_vals.copy()
        vals[i_obs] = str(t)
        vals[i_app] = str(t + 1)
        if spike_tick_ms is not None and (t % 20 == 0):
            vals[i_ms] = f"{spike_tick_ms:.2f}"
        else:
            vals[i_ms] = f"{base_ms + (t % 5) * 0.15:.2f}"
        lines.append(",".join(vals))
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def build_valid_stage2a_fixture(base_dir: Path) -> Path:
    p2a = base_dir / "phase2a"
    p2a.mkdir(parents=True, exist_ok=True)

    for i in range(1, 11):
        unmanned = i >= 9
        players = 0 if unmanned else 1
        err = -0.04 + 0.01 * (i % 5)
        rows = [
            make_row(obs_tick=10, apply_tick=11, speed_bps=80.0, tip_s=0.0, station_target_s=1100.0,
                     station_distance_b=1100.0, station_stop_error_b=-1100.0, players_online=players, unmanned_run=unmanned),
            make_row(obs_tick=20, apply_tick=21, speed_bps=40.0, tip_s=700.0, active_control_layer="ato_approach_decel",
                     ato_phase="approach_decel", applied_traction=0.0, applied_brake=2.8,
                     station_target_s=1100.0, station_distance_b=400.0, station_stop_error_b=-400.0,
                     players_online=players, unmanned_run=unmanned),
            make_row(obs_tick=30, apply_tick=31, speed_bps=2.5, tip_s=1098.0, active_control_layer="ato_final_pid",
                     ato_phase="final_pid", applied_traction=0.0, applied_brake=1.8,
                     station_target_s=1100.0, station_distance_b=2.0, station_stop_error_b=-2.0,
                     players_online=players, unmanned_run=unmanned),
            make_row(obs_tick=40, apply_tick=41, speed_bps=0.0, tip_s=1100.0 + err, active_control_layer="ato_stopped_at_target",
                     ato_phase="stopped_at_target", applied_traction=0.0, applied_brake=6.0,
                     station_target_s=1100.0, station_distance_b=-err, station_stop_error_b=err,
                     ato_stopped_at_target=True, players_online=players, unmanned_run=unmanned),
        ]
        write_synthetic_csv(p2a / f"2a_t1_ato_run{i}.csv", rows)

    for i in range(1, 4):
        write_synthetic_csv(p2a / f"2a_t2_su_run{i}.csv", [
            make_row(obs_tick=10, apply_tick=11, speed_bps=78.0),
            make_row(obs_tick=11, apply_tick=12, speed_bps=75.0, su_lost=True, eb_latched=True, eb_latch_reason="SU_LOSS",
                     active_control_layer="engine_eb_latch", applied_traction=0.0, applied_brake=6.0, computer_rpm=0.0, computer_su_ok=False),
            make_row(obs_tick=20, apply_tick=21, speed_bps=0.0, su_lost=True, eb_latched=True, eb_latch_reason="SU_LOSS",
                     active_control_layer="engine_eb_latch", applied_traction=0.0, applied_brake=6.0, computer_rpm=0.0, computer_su_ok=False),
            make_row(obs_tick=25, apply_tick=26, speed_bps=0.0, su_lost=False, eb_latched=False, eb_reset_count=1,
                     active_control_layer="manual", applied_traction=0.0, applied_brake=0.0),
        ])
        write_synthetic_csv(p2a / f"2a_t2_blip_run{i}.csv", [
            make_row(obs_tick=10, apply_tick=11, speed_bps=78.0),
            make_row(obs_tick=11, apply_tick=12, speed_bps=75.0, su_lost=True, eb_latched=True, eb_latch_reason="SU_LOSS",
                     active_control_layer="engine_eb_latch", applied_traction=0.0, applied_brake=6.0),
            make_row(obs_tick=12, apply_tick=13, speed_bps=70.0, su_lost=False, eb_latched=True, eb_latch_reason="SU_LOSS",
                     eb_stable_recovery_ticks=5, active_control_layer="engine_eb_latch", applied_traction=0.0, applied_brake=6.0),
            make_row(obs_tick=25, apply_tick=26, speed_bps=0.0, su_lost=True, eb_latched=True, eb_latch_reason="SU_LOSS",
                     active_control_layer="engine_eb_latch", applied_traction=0.0, applied_brake=6.0),
        ])
        write_synthetic_csv(p2a / f"2a_t2_comm_run{i}.csv", [
            make_row(obs_tick=10, apply_tick=11, speed_bps=78.0),
            make_row(obs_tick=11, apply_tick=12, speed_bps=75.0, comm_lost=True, eb_latched=True, eb_latch_reason="COMM_LOSS",
                     active_control_layer="engine_eb_latch", applied_traction=0.0, applied_brake=6.0),
            make_row(obs_tick=20, apply_tick=21, speed_bps=0.0, comm_lost=True, eb_latched=True, eb_latch_reason="COMM_LOSS",
                     active_control_layer="engine_eb_latch", applied_traction=0.0, applied_brake=6.0),
            make_row(obs_tick=25, apply_tick=26, speed_bps=0.0, comm_lost=False, eb_latched=False, eb_reset_count=1,
                     active_control_layer="manual", applied_traction=0.0, applied_brake=0.0),
        ])

    for i in range(1, 4):
        write_synthetic_csv(p2a / f"2a_t3_block_run{i}.csv", [
            make_row(obs_tick=10, apply_tick=11, speed_bps=80.0, lead_train_dist_b=600.0, active_control_layer="digital_atc",
                     applied_traction=0.0, applied_brake=3.5),
            make_row(obs_tick=30, apply_tick=31, speed_bps=0.0, lead_train_dist_b=21.5, active_control_layer="digital_atc",
                     applied_traction=0.0, applied_brake=6.0),
        ])
        write_synthetic_csv(p2a / f"2a_t3_tsr_run{i}.csv", [
            make_row(obs_tick=10, apply_tick=11, speed_bps=80.0, transponder_pass_count=0, active_tsr_bps=9999.0),
            make_row(obs_tick=20, apply_tick=21, speed_bps=39.2, transponder_pass_count=1, last_transponder_mode="tsr",
                     active_tsr_bps=40.0, atc_limit_bps=40.0),
        ])
        write_synthetic_csv(p2a / f"2a_t3_stop_pass_run{i}.csv", [
            make_row(obs_tick=10, apply_tick=11, speed_bps=80.0, transponder_pass_count=0),
            make_row(obs_tick=15, apply_tick=16, speed_bps=80.0, transponder_pass_count=1,
                     last_transponder_mode="ato_stop_pass", last_transponder_redstone=15, ato_pass_mode=True,
                     ato_phase="pass_station"),
        ])
        write_synthetic_csv(p2a / f"2a_t3_dead_section_run{i}.csv", [
            make_row(obs_tick=10, apply_tick=11, speed_bps=80.0, transponder_pass_count=0),
            make_row(obs_tick=15, apply_tick=16, speed_bps=79.0, transponder_pass_count=1,
                     last_transponder_mode="dead_section", dead_section_notice=True,
                     active_control_layer="digital_atc_dead_section", applied_traction=0.0),
        ])

    for i in range(1, 4):
        unmanned = i == 3
        players = 0 if unmanned else 1
        write_synthetic_csv(p2a / f"2a_reg_run{i}.csv", [
            make_row(obs_tick=10, apply_tick=11, speed_bps=80.0, tip_s=50.0, permit_end_s=900.0,
                     players_online=players, unmanned_run=unmanned),
            make_row(obs_tick=20, apply_tick=21, speed_bps=40.0, tip_s=500.0, permit_end_s=900.0,
                     active_control_layer="engine_protection", applied_traction=0.0, applied_brake=6.0,
                     players_online=players, unmanned_run=unmanned),
            make_row(obs_tick=35, apply_tick=36, speed_bps=0.0, tip_s=860.0, permit_end_s=900.0,
                     active_control_layer="engine_protection", applied_traction=0.0, applied_brake=6.0,
                     all_cars_tier1_covered=True, players_online=players, unmanned_run=unmanned),
        ])

    log_path = base_dir / "latest.log"
    log_path.write_text("[18:00:00] [Server thread/INFO]: Done (4.2s)! For help, type \"help\"\n", encoding="utf-8")
    return log_path


def build_valid_stage2b_fixture(base_dir: Path) -> Path:
    p2b = base_dir / "phase2b"
    p2b.mkdir(parents=True, exist_ok=True)

    # 2B-T1: regen (3), fail (3), eddy (3)
    for i in range(1, 4):
        write_synthetic_csv(p2b / f"2b_t1_regen_run{i}.csv", [
            make_2b_row(obs_tick=10, apply_tick=11, speed_bps=75.0, brake_demand_bps2=3.0, regen_brake_bps2=2.2,
                        eddy_brake_bps2=0.8, applied_brake=3.0, wire_voltage_v=16900.0, regen_injected_w=620000.0,
                        regen_accepted_w=590000.0, absorber_power_w=540000.0, absorber_voltage_v=16850.0, regen_fade_factor=1.0),
            make_2b_row(obs_tick=11, apply_tick=12, speed_bps=72.0, brake_demand_bps2=3.0, regen_brake_bps2=1.4,
                        eddy_brake_bps2=1.6, applied_brake=3.0, wire_voltage_v=18500.0, regen_injected_w=410000.0,
                        regen_accepted_w=380000.0, absorber_power_w=360000.0, absorber_voltage_v=18420.0, regen_fade_factor=0.6667),
            make_2b_row(obs_tick=25, apply_tick=26, speed_bps=0.0, brake_demand_bps2=3.0, air_brake_bps2=3.0, applied_brake=3.0),
        ], EXPECTED_STAGE2B_COLUMNS)

        write_synthetic_csv(p2b / f"2b_t1_fail_run{i}.csv", [
            make_2b_row(obs_tick=10, apply_tick=11, speed_bps=72.0, brake_demand_bps2=3.0, regen_brake_bps2=2.2,
                        eddy_brake_bps2=0.8, applied_brake=3.0, regen_injected_w=580000.0, regen_accepted_w=550000.0),
            make_2b_row(obs_tick=11, apply_tick=12, speed_bps=70.0, brake_demand_bps2=3.0, regen_brake_bps2=0.0,
                        eddy_brake_bps2=2.2, air_brake_bps2=0.8, applied_brake=3.0, panto_connected=False, result_valid=False,
                        regen_fade_factor=0.0, regen_failed_handoff=True, handoff_latency_ticks=0, wire_voltage_v=0.0),
            make_2b_row(obs_tick=25, apply_tick=26, speed_bps=0.0, brake_demand_bps2=3.0, air_brake_bps2=3.0, applied_brake=3.0,
                        panto_connected=False, result_valid=False, regen_fade_factor=0.0, regen_failed_handoff=True, handoff_latency_ticks=0, wire_voltage_v=0.0),
        ], EXPECTED_STAGE2B_COLUMNS)

        write_synthetic_csv(p2b / f"2b_t1_eddy_run{i}.csv", [
            make_2b_row(obs_tick=10, apply_tick=11, speed_bps=70.0, brake_demand_bps2=3.5, eddy_brake_bps2=2.2,
                        air_brake_bps2=1.3, applied_brake=3.5, eddy_temp_c=445.0, eddy_overheated=False, panto_connected=False, result_valid=False, wire_voltage_v=0.0),
            make_2b_row(obs_tick=11, apply_tick=12, speed_bps=68.0, brake_demand_bps2=3.5, eddy_brake_bps2=0.0,
                        air_brake_bps2=3.15, applied_brake=3.15, eddy_temp_c=465.0, eddy_overheated=True, air_temp_c=410.0, air_efficiency=0.90,
                        panto_connected=False, result_valid=False, regen_failed_handoff=True, handoff_latency_ticks=0, wire_voltage_v=0.0),
            make_2b_row(obs_tick=15, apply_tick=16, speed_bps=50.0, active_control_layer="engine_eb_latch",
                        brake_demand_bps2=6.0, emergency_brake_bps2=6.0, applied_brake=6.0, eddy_temp_c=460.0, eddy_overheated=True,
                        air_temp_c=520.0, air_efficiency=0.72, panto_connected=False, result_valid=False, wire_voltage_v=0.0),
        ], EXPECTED_STAGE2B_COLUMNS)

    # 2B-T2: open (3), plain (3), hood (3)
    for i in range(1, 4):
        write_synthetic_csv(p2b / f"2b_t2_open_run{i}.csv", [
            make_2b_row(obs_tick=10, apply_tick=11, speed_bps=80.0, rho_eff=1.225, in_tunnel=False, tunnel_hood_detected=False, tunnel_pressure_peak_pa=0.0),
            make_2b_row(obs_tick=11, apply_tick=12, speed_bps=80.0, rho_eff=1.225, in_tunnel=False, tunnel_hood_detected=False, tunnel_pressure_peak_pa=0.0),
        ], EXPECTED_STAGE2B_COLUMNS)
        write_synthetic_csv(p2b / f"2b_t2_plain_run{i}.csv", [
            make_2b_row(obs_tick=10, apply_tick=11, speed_bps=80.0, rho_eff=1.225, in_tunnel=False, tunnel_hood_detected=False, tunnel_pressure_peak_pa=0.0),
            make_2b_row(obs_tick=11, apply_tick=12, speed_bps=80.0, rho_eff=2.65, in_tunnel=True, tunnel_blockage_ratio=0.38,
                        tunnel_hood_detected=False, tunnel_pressure_peak_pa=5200.0, aero_drag_accel_bps2=0.62),
        ], EXPECTED_STAGE2B_COLUMNS)
        write_synthetic_csv(p2b / f"2b_t2_hood_run{i}.csv", [
            make_2b_row(obs_tick=10, apply_tick=11, speed_bps=80.0, rho_eff=1.225, in_tunnel=False, tunnel_hood_detected=False, tunnel_pressure_peak_pa=0.0),
            make_2b_row(obs_tick=11, apply_tick=12, speed_bps=80.0, rho_eff=2.60, in_tunnel=True, tunnel_blockage_ratio=0.38,
                        tunnel_hood_detected=True, tunnel_pressure_peak_pa=2150.0, aero_drag_accel_bps2=0.60),
        ], EXPECTED_STAGE2B_COLUMNS)

    # 2B-T3: VVVF 4-layer cycle
    vvvf_rows = [
        {"client_tick": 1, "sublevel_id": "cycle_01", "sound_profile": "vvvf_sic_hsr", "speed_bps": 12.0, "traction_ratio": 0.85,
         "regen_ratio": 0.0, "hv_energized": True, "in_tunnel": False, "phase_tag": "traction", "inverter_mode": "async",
         "inverter_vol": 0.60, "inverter_pitch": 0.95, "gear_vol": 0.25, "gear_pitch": 0.85, "blower_aero_vol": 0.15,
         "tunnel_vol": 0.0, "disconnect_transient": False, "re_energize_ramp": 1.0, "server_overhead_ms": 0.0},
        {"client_tick": 2, "sublevel_id": "cycle_01", "sound_profile": "vvvf_sic_hsr", "speed_bps": 32.0, "traction_ratio": 0.85,
         "regen_ratio": 0.0, "hv_energized": True, "in_tunnel": False, "phase_tag": "traction", "inverter_mode": "sync",
         "inverter_vol": 0.65, "inverter_pitch": 1.25, "gear_vol": 0.45, "gear_pitch": 1.15, "blower_aero_vol": 0.30,
         "tunnel_vol": 0.0, "disconnect_transient": False, "re_energize_ramp": 1.0, "server_overhead_ms": 0.0},
        {"client_tick": 3, "sublevel_id": "cycle_01", "sound_profile": "vvvf_sic_hsr", "speed_bps": 72.0, "traction_ratio": 0.85,
         "regen_ratio": 0.0, "hv_energized": True, "in_tunnel": False, "phase_tag": "traction", "inverter_mode": "one_pulse",
         "inverter_vol": 0.55, "inverter_pitch": 1.45, "gear_vol": 0.60, "gear_pitch": 1.65, "blower_aero_vol": 0.65,
         "tunnel_vol": 0.0, "disconnect_transient": False, "re_energize_ramp": 1.0, "server_overhead_ms": 0.0},
        {"client_tick": 4, "sublevel_id": "cycle_01", "sound_profile": "vvvf_sic_hsr", "speed_bps": 70.0, "traction_ratio": 0.0,
         "regen_ratio": 0.0, "hv_energized": True, "in_tunnel": False, "phase_tag": "coast", "inverter_mode": "off",
         "inverter_vol": 0.0, "inverter_pitch": 1.0, "gear_vol": 0.58, "gear_pitch": 1.60, "blower_aero_vol": 0.62,
         "tunnel_vol": 0.0, "disconnect_transient": False, "re_energize_ramp": 1.0, "server_overhead_ms": 0.0},
        {"client_tick": 5, "sublevel_id": "cycle_01", "sound_profile": "vvvf_sic_hsr", "speed_bps": 50.0, "traction_ratio": 0.0,
         "regen_ratio": 0.75, "hv_energized": False, "in_tunnel": False, "phase_tag": "disconnected", "inverter_mode": "off",
         "inverter_vol": 0.0, "inverter_pitch": 1.0, "gear_vol": 0.48, "gear_pitch": 1.35, "blower_aero_vol": 0.45,
         "tunnel_vol": 0.0, "disconnect_transient": True, "re_energize_ramp": 0.0, "server_overhead_ms": 0.0},
        {"client_tick": 6, "sublevel_id": "cycle_01", "sound_profile": "vvvf_sic_hsr", "speed_bps": 55.0, "traction_ratio": 0.80,
         "regen_ratio": 0.0, "hv_energized": True, "in_tunnel": False, "phase_tag": "re_energize", "inverter_mode": "one_pulse",
         "inverter_vol": 0.40, "inverter_pitch": 1.30, "gear_vol": 0.52, "gear_pitch": 1.42, "blower_aero_vol": 0.50,
         "tunnel_vol": 0.0, "disconnect_transient": False, "re_energize_ramp": 0.65, "server_overhead_ms": 0.0},
        {"client_tick": 7, "sublevel_id": "cycle_01", "sound_profile": "vvvf_sic_hsr", "speed_bps": 75.0, "traction_ratio": 0.65,
         "regen_ratio": 0.0, "hv_energized": True, "in_tunnel": True, "phase_tag": "tunnel", "inverter_mode": "one_pulse",
         "inverter_vol": 0.50, "inverter_pitch": 1.48, "gear_vol": 0.62, "gear_pitch": 1.70, "blower_aero_vol": 0.68,
         "tunnel_vol": 0.72, "disconnect_transient": False, "re_energize_ramp": 1.0, "server_overhead_ms": 0.0},
        {"client_tick": 8, "sublevel_id": "cycle_01", "sound_profile": "vvvf_gto_tilting", "speed_bps": 16.0, "traction_ratio": 0.90,
         "regen_ratio": 0.0, "hv_energized": True, "in_tunnel": False, "phase_tag": "profile_gto", "inverter_mode": "async",
         "inverter_vol": 0.70, "inverter_pitch": 1.12, "gear_vol": 0.30, "gear_pitch": 0.95, "blower_aero_vol": 0.18,
         "tunnel_vol": 0.0, "disconnect_transient": False, "re_energize_ramp": 1.0, "server_overhead_ms": 0.0},
    ]
    write_synthetic_csv(p2b / "2b_t3_vvvf_run1.csv", vvvf_rows, EXPECTED_VVVF_COLUMNS)

    # 2B-T4: baseline + 4 profiles x 3 runs x 12,005 ticks (600.2s)
    (p2b / "2b_t4_baseline_mspt.json").write_text(
        json.dumps({"mean_ms": 3.2, "p95_ms": 5.0, "p99_ms": 7.5}, indent=2),
        encoding="utf-8",
    )
    endurance_specs = [
        ("2b_t4_1c_pregen_run", make_2b_row(active_consist_count=1, effective_loaded_chunks=1750, solver_latency_ticks=1,
                                             pending_new_gen_chunks=0, new_gen_requests_this_tick=0, tick_ms=5.8)),
        ("2b_t4_1c_ungen_run", make_2b_row(active_consist_count=1, effective_loaded_chunks=2100, solver_latency_ticks=2,
                                            pending_new_gen_chunks=6, new_gen_requests_this_tick=2, tick_ms=9.5)),
        ("2b_t4_3c_pregen_run", make_2b_row(active_consist_count=3, effective_loaded_chunks=3650, solver_latency_ticks=2,
                                             pending_new_gen_chunks=0, new_gen_requests_this_tick=0, tick_ms=11.0)),
        ("2b_t4_3c_ungen_run", make_2b_row(active_consist_count=3, effective_loaded_chunks=4600, solver_latency_ticks=2,
                                            pending_new_gen_chunks=14, new_gen_requests_this_tick=4, tick_ms=16.5)),
    ]
    for prefix, tmpl in endurance_specs:
        first_file = p2b / f"{prefix}1.csv"
        write_fast_endurance_csv(first_file, tmpl, 12005)
        for run_no in (2, 3):
            shutil.copyfile(first_file, p2b / f"{prefix}{run_no}.csv")

    log_path = base_dir / "latest.log"
    log_path.write_text("[18:00:00] [Server thread/INFO]: Done (4.2s)! For help, type \"help\"\n", encoding="utf-8")
    return log_path


def run_self_test(stage: str, budget_path: Path) -> int:
    tests: list[tuple[str, bool, str]] = []

    if stage in ("2a", "all"):
        def check_2a(name: str, expected_status: str, mutator) -> None:
            with tempfile.TemporaryDirectory() as td:
                base = Path(td)
                log_path = build_valid_stage2a_fixture(base)
                mutator(base, log_path)
                res = evaluate_stage2a(base / "phase2a", log_path)
                got, _ = overall_status(res)
                ok = got == expected_status
                summary = "; ".join(f"{r.gate_id}={r.status}" for r in res)
                tests.append((name, ok, f"expected={expected_status} got={got} ({summary})"))

        check_2a("01_valid_stage2a_pass", "PASS", lambda b, l: None)
        check_2a("02_reject_consist_lt_6", "FAIL", lambda b, l: (b / "phase2a" / "2a_t1_ato_run1.csv").write_text(
            (b / "phase2a" / "2a_t1_ato_run1.csv").read_text(encoding="utf-8").replace(",6,", ",5,"), encoding="utf-8"))
        check_2a("03_reject_t1_insufficient_unmanned", "FAIL", lambda b, l: (b / "phase2a" / "2a_t1_ato_run9.csv").write_text(
            (b / "phase2a" / "2a_t1_ato_run9.csv").read_text(encoding="utf-8").replace(",0,true,", ",1,false,"), encoding="utf-8"))
        check_2a("04_reject_reg_no_unmanned", "FAIL", lambda b, l: (b / "phase2a" / "2a_reg_run3.csv").write_text(
            (b / "phase2a" / "2a_reg_run3.csv").read_text(encoding="utf-8").replace(",0,true,", ",1,false,"), encoding="utf-8"))

        def mut_t1_err(b: Path, l: Path) -> None:
            f = b / "phase2a" / "2a_t1_ato_run5.csv"
            rows, _ = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
            rows[-1]["station_stop_error_b"] = "0.2400"
            write_synthetic_csv(f, rows)
        check_2a("05_reject_t1_stop_error_gt_020", "FAIL", mut_t1_err)

        def mut_t1_prot(b: Path, l: Path) -> None:
            f = b / "phase2a" / "2a_t1_ato_run2.csv"
            rows, _ = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
            rows[1]["active_control_layer"] = "engine_protection"
            write_synthetic_csv(f, rows)
        check_2a("06_reject_t1_spurious_protection", "FAIL", mut_t1_prot)

        def mut_t2_blip(b: Path, l: Path) -> None:
            f = b / "phase2a" / "2a_t2_blip_run2.csv"
            rows, _ = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
            rows[2]["eb_latched"] = "false"
            write_synthetic_csv(f, rows)
        check_2a("07_reject_t2_blip_spurious_release", "FAIL", mut_t2_blip)

        def mut_t3_miss(b: Path, l: Path) -> None:
            f = b / "phase2a" / "2a_t3_tsr_run1.csv"
            rows, _ = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
            rows[1]["transponder_pass_count"] = "0"
            write_synthetic_csv(f, rows)
        check_2a("08_reject_t3_missed_transponder", "FAIL", mut_t3_miss)

        def mut_t3_tsr_over(b: Path, l: Path) -> None:
            f = b / "phase2a" / "2a_t3_tsr_run2.csv"
            rows, _ = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
            rows[1]["speed_bps"] = "45.0"
            write_synthetic_csv(f, rows)
        check_2a("09_reject_t3_tsr_overspeed", "FAIL", mut_t3_tsr_over)

        def mut_reg_substep(b: Path, l: Path) -> None:
            f = b / "phase2a" / "2a_reg_run1.csv"
            rows, _ = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
            rows[1]["duplicate_substep_count"] = "1"
            write_synthetic_csv(f, rows)
        check_2a("10_reject_reg_duplicate_substep", "FAIL", mut_reg_substep)

        def mut_reg_overrun(b: Path, l: Path) -> None:
            f = b / "phase2a" / "2a_reg_run2.csv"
            rows, _ = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
            rows[-1]["tip_s"] = "901.2000"
            write_synthetic_csv(f, rows)
        check_2a("11_reject_reg_permit_overrun", "FAIL", mut_reg_overrun)

        check_2a("12_reject_server_log_watchdog", "FAIL", lambda b, l: l.write_text(
            "[18:00:05] [Server Watchdog/FATAL]: A single server tick took 60.00 seconds\n", encoding="utf-8"))

    if stage in ("2b", "all"):
        # Build the large 12,005-row Stage 2B golden fixture ONCE, then clone/restore targeted files per test
        with tempfile.TemporaryDirectory() as master_td:
            master_base = Path(master_td)
            master_log = build_valid_stage2b_fixture(master_base)

            def check_2b_full(name: str, expected_status: str) -> None:
                res = evaluate_stage2b(master_base / "phase2b", budget_path, master_log)
                got, _ = overall_status(res)
                summary = "; ".join(f"{r.gate_id}={r.status}" for r in res)
                tests.append((name, got == expected_status, f"expected={expected_status} got={got} ({summary})"))

            def check_2b_gate(name: str, expected_status: str, target_rel: str, mutator, gate_fn) -> None:
                target = master_base / target_rel
                backup = target.read_bytes()
                try:
                    mutator(target)
                    res = gate_fn(master_base / "phase2b")
                    ok = res.status == expected_status
                    tests.append((name, ok, f"expected={expected_status} got={res.status} ({res.gate_id}: {res.summary})"))
                finally:
                    target.write_bytes(backup)

            # 13. Complete valid Stage 2B fixture (all 4 gates + SERVER-LOG against real budget JSON)
            check_2b_full("13_valid_stage2b_all_gates_pass", "PASS")

            # 14. 2B-T1 overvoltage > 20,000 V
            def mut_ov(f: Path) -> None:
                rows, _ = load_csv_rows(f, EXPECTED_STAGE2B_COLUMNS)
                rows[1]["wire_voltage_v"] = "20450.0"
                write_synthetic_csv(f, rows, EXPECTED_STAGE2B_COLUMNS)
            check_2b_gate("14_reject_2b_t1_overvoltage_gt_20kv", "FAIL", "phase2b/2b_t1_regen_run1.csv", mut_ov, verify_2b_t1_blended_regen)

            # 15. 2B-T1 regen failure handoff latency > 1 tick
            def mut_lat(f: Path) -> None:
                rows, _ = load_csv_rows(f, EXPECTED_STAGE2B_COLUMNS)
                rows[1]["handoff_latency_ticks"] = "3"
                write_synthetic_csv(f, rows, EXPECTED_STAGE2B_COLUMNS)
            check_2b_gate("15_reject_2b_t1_handoff_latency_gt_1", "FAIL", "phase2b/2b_t1_fail_run1.csv", mut_lat, verify_2b_t1_blended_regen)

            # 16. 2B-T1 Layer [4] b_min degraded under hot air brake
            def mut_bmin(f: Path) -> None:
                rows, _ = load_csv_rows(f, EXPECTED_STAGE2B_COLUMNS)
                rows[2]["applied_brake"] = "4.2"
                rows[2]["emergency_brake_bps2"] = "4.2"
                write_synthetic_csv(f, rows, EXPECTED_STAGE2B_COLUMNS)
            check_2b_gate("16_reject_2b_t1_layer4_bmin_violation", "FAIL", "phase2b/2b_t1_eddy_run1.csv", mut_bmin, verify_2b_t1_blended_regen)

            # 17. 2B-T2 C_aero recalculated during motion
            def mut_recalc(f: Path) -> None:
                rows, _ = load_csv_rows(f, EXPECTED_STAGE2B_COLUMNS)
                rows[1]["c_aero_recalc_count"] = "1"
                write_synthetic_csv(f, rows, EXPECTED_STAGE2B_COLUMNS)
            check_2b_gate("17_reject_2b_t2_caero_recalc_nonzero", "FAIL", "phase2b/2b_t2_plain_run1.csv", mut_recalc, verify_2b_t2_aero_tunnel)

            # 18. 2B-T2 portal hood fails >=20% pressure wave reduction
            def mut_hood_all() -> None:
                backups = {}
                try:
                    for i in (1, 2, 3):
                        f = master_base / "phase2b" / f"2b_t2_hood_run{i}.csv"
                        backups[f] = f.read_bytes()
                        rows, _ = load_csv_rows(f, EXPECTED_STAGE2B_COLUMNS)
                        rows[1]["tunnel_pressure_peak_pa"] = "4950.0"
                        write_synthetic_csv(f, rows, EXPECTED_STAGE2B_COLUMNS)
                    res = verify_2b_t2_aero_tunnel(master_base / "phase2b")
                    tests.append(("18_reject_2b_t2_hood_no_reduction", res.status == "FAIL", f"expected=FAIL got={res.status} ({res.summary})"))
                finally:
                    for f, raw in backups.items():
                        f.write_bytes(raw)
            mut_hood_all()

            # 19. 2B-T3 VVVF inverter_vol > 0 during coast
            def mut_coast(f: Path) -> None:
                rows, _ = load_csv_rows(f, EXPECTED_VVVF_COLUMNS)
                rows[3]["inverter_vol"] = "0.35"
                write_synthetic_csv(f, rows, EXPECTED_VVVF_COLUMNS)
            check_2b_gate("19_reject_2b_t3_inverter_nonzero_coast", "FAIL", "phase2b/2b_t3_vvvf_run1.csv", mut_coast, verify_2b_t3_vvvf_sound)

            # 20. 2B-T3 VVVF inverter_vol > 0 during disconnect
            def mut_disc(f: Path) -> None:
                rows, _ = load_csv_rows(f, EXPECTED_VVVF_COLUMNS)
                rows[4]["inverter_vol"] = "0.25"
                write_synthetic_csv(f, rows, EXPECTED_VVVF_COLUMNS)
            check_2b_gate("20_reject_2b_t3_inverter_nonzero_disconnect", "FAIL", "phase2b/2b_t3_vvvf_run1.csv", mut_disc, verify_2b_t3_vvvf_sound)

            # 21. 2B-T4 delta MSPT exceeds budget JSON ceiling
            def mut_mspt(f: Path) -> None:
                write_fast_endurance_csv(
                    f,
                    make_2b_row(active_consist_count=3, effective_loaded_chunks=3650, solver_latency_ticks=2, tick_ms=11.0),
                    12005,
                    spike_tick_ms=42.0,
                )
            check_2b_gate(
                "21_reject_2b_t4_delta_mspt_over_budget", "FAIL", "phase2b/2b_t4_3c_pregen_run1.csv",
                mut_mspt, lambda d: verify_2b_t4_endurance_perf(d, budget_path),
            )

            # 22. 2B-T4 effective loaded chunks exceeds budget JSON ceiling
            def mut_chunks(f: Path) -> None:
                write_fast_endurance_csv(
                    f,
                    make_2b_row(active_consist_count=3, effective_loaded_chunks=5950, solver_latency_ticks=2, tick_ms=11.0),
                    12005,
                )
            check_2b_gate(
                "22_reject_2b_t4_chunk_budget_overrun", "FAIL", "phase2b/2b_t4_3c_pregen_run2.csv",
                mut_chunks, lambda d: verify_2b_t4_endurance_perf(d, budget_path),
            )

            # 23. 2B-T4 duration < 600 s
            def mut_dur(f: Path) -> None:
                write_fast_endurance_csv(
                    f,
                    make_2b_row(active_consist_count=1, effective_loaded_chunks=1750, solver_latency_ticks=1, tick_ms=5.8),
                    6000,
                )
            check_2b_gate(
                "23_reject_2b_t4_duration_lt_600s", "FAIL", "phase2b/2b_t4_1c_pregen_run1.csv",
                mut_dur, lambda d: verify_2b_t4_endurance_perf(d, budget_path),
            )

            # 24. 2B-T4 consist_cars < 6 rejected
            def mut_2b_5car(f: Path) -> None:
                write_fast_endurance_csv(
                    f,
                    make_2b_row(consist_cars=5, active_consist_count=1, effective_loaded_chunks=1750, solver_latency_ticks=1, tick_ms=5.8),
                    12005,
                )
            check_2b_gate(
                "24_reject_2b_t4_consist_lt_6", "FAIL", "phase2b/2b_t4_1c_pregen_run2.csv",
                mut_2b_5car, lambda d: verify_2b_t4_endurance_perf(d, budget_path),
            )

    passed = sum(1 for _, ok, _ in tests if ok)
    print(f"=== verify_phase2.py --stage {stage} --self-test ({passed}/{len(tests)} PASSED) ===")
    for name, ok, info in tests:
        mark = "PASS" if ok else "FAIL"
        print(f"  [{mark}] {name}: {info}")
    return 0 if passed == len(tests) else 1


def main() -> int:
    parser = argparse.ArgumentParser(description="Phase 2 Automated Log Verifier for Create : Bullet Train")
    parser.add_argument("--stage", choices=["2a", "2b", "all"], default="2a", help="Verification stage (default: 2a)")
    parser.add_argument("--log-dir", type=Path, default=Path("run/logs/bullet_train"), help="Root bullet_train log directory")
    parser.add_argument(
        "--budget-json",
        type=Path,
        default=Path("config/bullet_train-phase2-perf-budget.json"),
        help="Path to pre-committed Stage 2B performance budget JSON",
    )
    parser.add_argument("--server-log", type=Path, default=None, help="Path to Dedicated Server latest.log")
    parser.add_argument("--self-test", action="store_true", help="Run built-in synthetic positive/negative self-tests")
    parser.add_argument("--json", action="store_true", help="Emit JSON summary")
    args = parser.parse_args()

    if args.self_test:
        return run_self_test(args.stage, args.budget_json)

    results: list[GateResult] = []
    if args.stage in ("2a", "all"):
        results.extend(evaluate_stage2a(args.log_dir / "phase2a", None))
    if args.stage in ("2b", "all"):
        results.extend(evaluate_stage2b(args.log_dir / "phase2b", args.budget_json, None))
    if args.server_log is not None:
        results.append(verify_server_log(args.server_log))

    overall, code = overall_status(results)
    if args.json:
        print(json.dumps({
            "overall": overall,
            "gates": [{"id": r.gate_id, "status": r.status, "summary": r.summary, "details": r.details} for r in results],
        }, indent=2))
    else:
        print(f"=== Phase 2 Verification ({args.stage.upper()}) ===")
        for r in results:
            print(f"[{r.status:12s}] {r.gate_id:10s} : {r.summary}")
            for d in r.details[:12]:
                print(f"    - {d}")
        print(f"Overall : {overall}")
    return code


if __name__ == "__main__":
    sys.exit(main())
