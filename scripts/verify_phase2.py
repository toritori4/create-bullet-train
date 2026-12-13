#!/usr/bin/env python3
"""
Phase 2 Automated Log Verifier for Create : Bullet Train (`bullet_train`).

Validates Stage 2A (57-column CSV logs under `run/logs/bullet_train/phase2a/`) and
Dedicated Server `latest.log` against all quantitative PASS / FAIL / INCONCLUSIVE criteria
defined in `docs/phase2_instructions.md` (with Stage 2B slot ready).

Enforces Phase 1 carry-over review strictness on EVERY scenario:
  - `consist_cars >= 6` on all rows
  - Required unmanned run counts (`players_online == 0` & `unmanned_run == true`):
      * `2A-T1`: >= 2 unmanned runs out of >= 10 runs
      * `2A-REG`: >= 1 unmanned run out of >= 3 runs
  - `substep_count == 3`, `substeps_applied == 3`, `duplicate_substep_count == 0`
  - `latest.log` zero anomalies (Watchdog, Exception, Crash, Rapier, Mixin, Cross-Feeder)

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

SERVER_LOG_ERROR_PATTERNS = [
    re.compile(r"Watching Server|Server Watchdog|A single server tick took", re.IGNORECASE),
    re.compile(r"EMERGENCY:\s*Cross-feeder bridging", re.IGNORECASE),
    re.compile(r"Exception ticking world|Encountered an unexpected exception", re.IGNORECASE),
    re.compile(r"java\.lang\.(NullPointerException|IllegalStateException|ConcurrentModificationException|IndexOutOfBoundsException|ClassCastException)", re.IGNORECASE),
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


def check_universal_stage2a_invariants(path: Path, rows: list[dict[str, str]]) -> tuple[list[str], bool]:
    """
    Validates invariants required across ALL Stage 2A runs:
      - consist_cars >= 6
      - substep_count == 3, substeps_applied == 3, duplicate_substep_count == 0
      - tip_s <= permit_end_s + EPS
      - sticky_permit_revoked == 0
      - Engine protection / EB latch never outputs positive traction
    Returns (errors, is_unmanned_run).
    """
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

        details.append(
            f"{f.name}: peak={max_speed:.2f}b/s err={stop_err:+.4f}b unmanned={is_unmanned}"
        )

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

    # (1) SU loss -> immediate EB latch -> full stop -> recovery + reset release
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

    # (2) Momentary RPM recovery blip -> 0% spurious latch release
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

    # (3) Control comm loss -> immediate EB latch -> full stop -> recovery + reset release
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

    # (1) Leading train block occupancy stop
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

    # (2) TSR Transponder zero-miss + speed compliance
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

    # (3) ATO Stop/Pass Redstone-linked transponder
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

    # (4) Dead-section notice transponder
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
        details.append(
            f"{f.name}: peak={peak_v:.2f}b/s minMargin={min_margin:.2f}b unmanned={is_unmanned} stoppedT1=100%"
        )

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


def overall_status(results: list[GateResult]) -> tuple[str, int]:
    if any(r.status == "FAIL" for r in results):
        return "FAIL", 1
    if any(r.status == "INCONCLUSIVE" for r in results):
        return "INCONCLUSIVE", 2
    return "PASS", 0


# -----------------------------------------------------------------------------
# Built-in --self-test (synthetic Stage 2A positive + negative verification)
# -----------------------------------------------------------------------------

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


def write_synthetic_csv(path: Path, rows: list[dict[str, Any]]) -> None:
    with path.open("w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=EXPECTED_STAGE2A_COLUMNS)
        w.writeheader()
        for r in rows:
            out = {k: ("true" if v is True else ("false" if v is False else v)) for k, v in r.items()}
            w.writerow(out)


def build_valid_stage2a_fixture(base_dir: Path) -> Path:
    p2a = base_dir / "phase2a"
    p2a.mkdir(parents=True, exist_ok=True)

    # 2A-T1: 10 runs (runs 9, 10 unmanned)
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

    # 2A-T2: su (3), blip (3), comm (3)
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

    # 2A-T3: block (3), tsr (3), stop_pass (3), dead_section (3)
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

    # 2A-REG: 3 runs (run 3 unmanned)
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


def run_self_test() -> int:
    tests: list[tuple[str, bool, str]] = []

    def check(name: str, expected_status: str, mutator) -> None:
        with tempfile.TemporaryDirectory() as td:
            base = Path(td)
            log_path = build_valid_stage2a_fixture(base)
            mutator(base, log_path)
            res = evaluate_stage2a(base / "phase2a", log_path)
            got, _ = overall_status(res)
            ok = got == expected_status
            summary = "; ".join(f"{r.gate_id}={r.status}" for r in res)
            tests.append((name, ok, f"expected={expected_status} got={got} ({summary})"))

    # 1. Valid baseline
    check("01_valid_stage2a_pass", "PASS", lambda b, l: None)

    # 2. Reject consist_cars < 6
    def mut_5car(b: Path, l: Path) -> None:
        f = b / "phase2a" / "2a_t1_ato_run1.csv"
        f.write_text(f.read_text(encoding="utf-8").replace(",6,", ",5,"), encoding="utf-8")
    check("02_reject_consist_lt_6", "FAIL", mut_5car)

    # 3. Reject missing unmanned runs in 2A-T1 (only 1 unmanned)
    def mut_t1_unmanned(b: Path, l: Path) -> None:
        f = b / "phase2a" / "2a_t1_ato_run9.csv"
        f.write_text(f.read_text(encoding="utf-8").replace(",0,true,", ",1,false,"), encoding="utf-8")
    check("03_reject_t1_insufficient_unmanned", "FAIL", mut_t1_unmanned)

    # 4. Reject missing unmanned run in 2A-REG
    def mut_reg_unmanned(b: Path, l: Path) -> None:
        f = b / "phase2a" / "2a_reg_run3.csv"
        f.write_text(f.read_text(encoding="utf-8").replace(",0,true,", ",1,false,"), encoding="utf-8")
    check("04_reject_reg_no_unmanned", "FAIL", mut_reg_unmanned)

    # 5. Reject 2A-T1 stop error > 0.20 b
    def mut_t1_err(b: Path, l: Path) -> None:
        f = b / "phase2a" / "2a_t1_ato_run5.csv"
        rows, _ = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
        rows[-1]["station_stop_error_b"] = "0.2400"
        write_synthetic_csv(f, rows)
    check("05_reject_t1_stop_error_gt_020", "FAIL", mut_t1_err)

    # 6. Reject 2A-T1 spurious engine protection intervention
    def mut_t1_prot(b: Path, l: Path) -> None:
        f = b / "phase2a" / "2a_t1_ato_run2.csv"
        rows, _ = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
        rows[1]["active_control_layer"] = "engine_protection"
        write_synthetic_csv(f, rows)
    check("06_reject_t1_spurious_protection", "FAIL", mut_t1_prot)

    # 7. Reject 2A-T2 momentary RPM blip releasing EB latch
    def mut_t2_blip(b: Path, l: Path) -> None:
        f = b / "phase2a" / "2a_t2_blip_run2.csv"
        rows, _ = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
        rows[2]["eb_latched"] = "false"
        write_synthetic_csv(f, rows)
    check("07_reject_t2_blip_spurious_release", "FAIL", mut_t2_blip)

    # 8. Reject 2A-T3 missed transponder
    def mut_t3_miss(b: Path, l: Path) -> None:
        f = b / "phase2a" / "2a_t3_tsr_run1.csv"
        rows, _ = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
        rows[1]["transponder_pass_count"] = "0"
        write_synthetic_csv(f, rows)
    check("08_reject_t3_missed_transponder", "FAIL", mut_t3_miss)

    # 9. Reject 2A-T3 TSR overspeed
    def mut_t3_tsr_over(b: Path, l: Path) -> None:
        f = b / "phase2a" / "2a_t3_tsr_run2.csv"
        rows, _ = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
        rows[1]["speed_bps"] = "45.0"
        write_synthetic_csv(f, rows)
    check("09_reject_t3_tsr_overspeed", "FAIL", mut_t3_tsr_over)

    # 10. Reject 2A-REG wrong substep count / duplicate substep
    def mut_reg_substep(b: Path, l: Path) -> None:
        f = b / "phase2a" / "2a_reg_run1.csv"
        rows, _ = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
        rows[1]["duplicate_substep_count"] = "1"
        write_synthetic_csv(f, rows)
    check("10_reject_reg_duplicate_substep", "FAIL", mut_reg_substep)

    # 11. Reject 2A-REG permit overrun
    def mut_reg_overrun(b: Path, l: Path) -> None:
        f = b / "phase2a" / "2a_reg_run2.csv"
        rows, _ = load_csv_rows(f, EXPECTED_STAGE2A_COLUMNS)
        rows[-1]["tip_s"] = "901.2000"
        write_synthetic_csv(f, rows)
    check("11_reject_reg_permit_overrun", "FAIL", mut_reg_overrun)

    # 12. Reject latest.log anomaly
    def mut_log_watchdog(b: Path, l: Path) -> None:
        l.write_text("[18:00:05] [Server Watchdog/FATAL]: A single server tick took 60.00 seconds\n", encoding="utf-8")
    check("12_reject_server_log_watchdog", "FAIL", mut_log_watchdog)

    passed = sum(1 for _, ok, _ in tests if ok)
    print(f"=== verify_phase2.py --self-test ({passed}/{len(tests)} PASSED) ===")
    for name, ok, info in tests:
        mark = "PASS" if ok else "FAIL"
        print(f"  [{mark}] {name}: {info}")
    return 0 if passed == len(tests) else 1


def main() -> int:
    parser = argparse.ArgumentParser(description="Phase 2 Automated Log Verifier for Create : Bullet Train")
    parser.add_argument("--stage", choices=["2a", "2b", "all"], default="2a", help="Verification stage (default: 2a)")
    parser.add_argument("--log-dir", type=Path, default=Path("run/logs/bullet_train"), help="Root bullet_train log directory")
    parser.add_argument("--server-log", type=Path, default=None, help="Path to Dedicated Server latest.log")
    parser.add_argument("--self-test", action="store_true", help="Run built-in synthetic positive/negative self-tests")
    parser.add_argument("--json", action="store_true", help="Emit JSON summary")
    args = parser.parse_args()

    if args.self_test:
        return run_self_test()

    results: list[GateResult] = []
    if args.stage in ("2a", "all"):
        results.extend(evaluate_stage2a(args.log_dir / "phase2a", args.server_log))
    if args.stage in ("2b", "all"):
        results.append(GateResult("STAGE-2B", "INCONCLUSIVE", "Stage 2B gates will be enabled after Stage 2A PASS"))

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
