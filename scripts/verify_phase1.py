#!/usr/bin/env python3
"""
Phase 1 Automated Log Verifier for Create : Bullet Train (`bullet_train`).

Validates BOTH Stage 1A (41-column CSV logs under `run/logs/bullet_train/phase1a/`) and
Stage 1B (43-column CSV logs under `run/logs/bullet_train/phase1b/`) plus Dedicated Server
`latest.log` against all quantitative PASS / FAIL / INCONCLUSIVE criteria defined in
`docs/phase1-instructions.md`.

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
import tomllib
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

EXPECTED_STAGE1A_COLUMNS = [
    "obs_tick",
    "consist_cars",
    "cmd_gen",
    "circuit_gen",
    "result_gen",
    "result_age_ticks",
    "result_valid",
    "panto1_feeder",
    "panto1_state",
    "panto1_connected",
    "panto2_feeder",
    "panto2_state",
    "panto2_connected",
    "breaker_mode",
    "tie_breaker_closed",
    "hv_energized_units",
    "control_link_active",
    "bridging_detected",
    "main_thread_wait_ns",
    "solver_latency_ticks",
    "wire_voltage_v",
    "drawn_current_a",
    "max_panto_current_a",
    "drawn_power_w",
    "speed_bps",
    "tip_s",
    "tail_s",
    "permit_end_s",
    "applied_traction",
    "applied_brake",
    "effective_decel_bps2",
    "effective_loaded_chunks",
    "baseline_loaded_chunks",
    "hsr_added_chunks",
    "tier1_effective_chunks",
    "tier2_effective_chunks",
    "all_cars_tier1_covered",
    "sticky_permit_revoked",
    "cee_solve_ms",
    "tick_ms",
    "bench_tag",
]

EXPECTED_STAGE1B_COLUMNS = [
    "obs_tick",
    "apply_tick",
    "cmd_id",
    "cmd_gen",
    "cmd_status",
    "consist_cars",
    "speed_bps",
    "tip_s",
    "permit_end_s",
    "d_ready",
    "env_v",
    "effective_speed_limit_bps",
    "speed_limit_reason",
    "applied_traction",
    "applied_brake",
    "effective_decel_bps2",
    "bogey_tier",
    "on_high_speed_slab",
    "signed_curvature",
    "effective_radius_b",
    "cant_rad",
    "cant_slope_rad_per_b",
    "transition_length_b",
    "boundary_cant_jump_rad",
    "edge_boundary_crossed",
    "on_turnout_zone",
    "on_intersection",
    "turnout_speed_limit_bps",
    "roll_rate_speed_limit_bps",
    "curve_speed_limit_bps",
    "tilt_target_rad",
    "tilt_actual_rad",
    "tilt_lag_rad",
    "comfort_lat_accel",
    "derail_tilt_factor",
    "comfort_tilt_factor",
    "hunting_warning",
    "hunting_amplitude_rad",
    "hunting_speed_cap_bps",
    "one_hop_recalc_count",
    "effective_loaded_chunks",
    "tick_ms",
    "bench_tag",
]

VALID_BOGEY_TIERS = {"standard", "high_speed", "passive_tilting", "active_tilting"}
MAX_BOUNDARY_CANT_JUMP_RAD = 0.015  # ~0.86 deg continuity tolerance across 1-tick sample step
TURNOUT_CANT_ZERO_EPS_RAD = 1e-3
TURNOUT_SPEED_TOLERANCE_BPS = 1.5
ROLL_RATE_SPEED_TOLERANCE_BPS = 1.5
HUNTING_THRESHOLD_BPS = 56.0

VALID_PANTO_STATES = {"DISCONNECTED", "SWITCHING_BREAK", "CONNECTING", "ENERGIZED"}
VALID_BREAKER_MODES = {"auto", "open", "close"}
EPS = 1e-3
COPPER_CATENARY_BREAK_CURRENT_A = 199.8
OIL_TRANSFORMER_THERMAL_LIMIT_KW = 1230.0
PHASE0B_SINGLE_CAR_PEAK_CHUNKS = 3095
DEFAULT_MAX_EFFECTIVE_CHUNKS = 4096
DEFAULT_MAX_MAIN_WAIT_NS = 500_000  # 0.5 ms hard ceiling for AtomicReference non-blocking read
DEFAULT_MAX_TICK_SPIKE_MS = 250.0

SERVER_LOG_ERROR_PATTERNS = [
    re.compile(r"Watching Server|Server Watchdog|A single server tick took", re.IGNORECASE),
    re.compile(r"EMERGENCY:\s*Cross-feeder bridging", re.IGNORECASE),
    re.compile(r"Deadlock", re.IGNORECASE),
    re.compile(r"Exception\b|java\.lang\.Error\b|OutOfMemoryError|StackOverflowError"),
    re.compile(r"\bFATAL\b"),
]
# Known harmless startup/shutdown log lines that may match generic words
SERVER_LOG_ALLOWLIST_PATTERNS = [
    re.compile(r"ExceptionHandler|MixinEnvironment|NoSuchFieldException.*optional", re.IGNORECASE),
    # Known harmless upstream optional-compat Mixin class probes at startup (Create Big Cannons, Steam 'n' Rails, JetBrains annotations)
    re.compile(
        r"\[main/WARN\]\s+\[mixin/\]:\s+Error loading class:\s+"
        r"(rbasamoyai/createbigcannons/|com/railwayteam/railways/|org/jetbrains/annotations/ApiStatus)",
        re.IGNORECASE,
    ),
]


@dataclass(frozen=True)
class Phase1Params:
    b_min: float = 6.0
    stop_speed_threshold_bps: float = 0.05
    max_result_age_ticks: int = 2
    min_operating_voltage_v: float = 1500.0
    max_effective_chunks: int = DEFAULT_MAX_EFFECTIVE_CHUNKS
    max_main_wait_ns: int = DEFAULT_MAX_MAIN_WAIT_NS
    max_tick_spike_ms: float = DEFAULT_MAX_TICK_SPIKE_MS
    min_consist_cars: int = 6


@dataclass(frozen=True)
class Phase1aRow:
    obs_tick: int
    consist_cars: int
    cmd_gen: int
    circuit_gen: int
    result_gen: int
    result_age_ticks: int
    result_valid: bool
    panto1_feeder: str
    panto1_state: str
    panto1_connected: bool
    panto2_feeder: str
    panto2_state: str
    panto2_connected: bool
    breaker_mode: str
    tie_breaker_closed: bool
    hv_energized_units: int
    control_link_active: bool
    bridging_detected: bool
    main_thread_wait_ns: int
    solver_latency_ticks: int
    wire_voltage_v: float
    drawn_current_a: float
    max_panto_current_a: float
    drawn_power_w: float
    speed_bps: float
    tip_s: float
    tail_s: float
    permit_end_s: float
    applied_traction: float
    applied_brake: float
    effective_decel_bps2: float
    effective_loaded_chunks: int
    baseline_loaded_chunks: int
    hsr_added_chunks: int
    tier1_effective_chunks: int
    tier2_effective_chunks: int
    all_cars_tier1_covered: bool
    sticky_permit_revoked: int
    cee_solve_ms: float
    tick_ms: float
    bench_tag: str


@dataclass
class ScenarioResult:
    scenario: str
    verdict: str  # PASS | FAIL | INCONCLUSIVE
    runs_found: int
    fails: list[str] = field(default_factory=list)
    inconclusives: list[str] = field(default_factory=list)
    metrics: dict[str, Any] = field(default_factory=dict)


def _parse_bool(raw: str) -> bool:
    low = raw.strip().lower()
    if low == "true":
        return True
    if low == "false":
        return False
    raise ValueError(f"invalid boolean '{raw}'")


def _percentile(values: list[float], pct: float) -> float:
    if not values:
        return 0.0
    ordered = sorted(values)
    idx = (len(ordered) - 1) * (pct / 100.0)
    lo = int(math.floor(idx))
    hi = min(len(ordered) - 1, int(math.ceil(idx)))
    if lo == hi:
        return ordered[lo]
    frac = idx - lo
    return ordered[lo] * (1.0 - frac) + ordered[hi] * frac


def _extract_run_number(filename: str) -> int | None:
    m = re.search(r"_run(\d+)\.csv$", filename, re.IGNORECASE)
    return int(m.group(1)) if m else None


def _finalize_verdict(res: ScenarioResult) -> str:
    if res.fails:
        return "FAIL"
    if res.inconclusives:
        return "INCONCLUSIVE"
    return "PASS"


def load_params(
    config_0a: Path | None,
    config_0b: Path | None,
    config_1: Path | None,
    args: argparse.Namespace,
) -> Phase1Params:
    data_0a: dict[str, Any] = {}
    data_0b: dict[str, Any] = {}
    if config_0a is not None and config_0a.is_file():
        with config_0a.open("rb") as fh:
            parsed = tomllib.load(fh)
        data_0a = parsed.get("phase0a", parsed)
    if config_0b is not None and config_0b.is_file():
        with config_0b.open("rb") as fh:
            parsed = tomllib.load(fh)
        data_0b = parsed.get("phase0b", parsed)
    if config_1 is not None and config_1.is_file():
        with config_1.open("rb") as fh:
            _ = tomllib.load(fh)

    def pick_float(cli_val: float | None, src: dict[str, Any], key: str, default: float) -> float:
        if cli_val is not None:
            return float(cli_val)
        return float(src[key]) if key in src else default

    def pick_int(cli_val: int | None, src: dict[str, Any], key: str, default: int) -> int:
        if cli_val is not None:
            return int(cli_val)
        return int(src[key]) if key in src else default

    return Phase1Params(
        b_min=pick_float(args.b_min, data_0a, "b_min", 6.0),
        stop_speed_threshold_bps=pick_float(None, data_0a, "stop_speed_threshold_bps", 0.05),
        max_result_age_ticks=pick_int(args.max_age, data_0b, "max_result_age_ticks", 2),
        min_operating_voltage_v=pick_float(None, data_0b, "min_operating_voltage_v", 1500.0),
        max_effective_chunks=pick_int(args.max_chunks, data_0a, "default_global_budget_cap", DEFAULT_MAX_EFFECTIVE_CHUNKS),
        max_main_wait_ns=int(args.max_main_wait_ns),
        max_tick_spike_ms=float(args.max_tick_spike_ms),
        min_consist_cars=int(args.min_consist_cars),
    )


def parse_stage1a_csv(path: Path) -> tuple[list[Phase1aRow], list[str]]:
    errors: list[str] = []
    rows: list[Phase1aRow] = []
    with path.open("r", encoding="utf-8", newline="") as fh:
        reader = csv.reader(fh)
        header = next(reader, None)
        if header is None:
            return [], [f"{path.name}: empty CSV file"]
        cleaned_header = [c.strip() for c in header]
        if cleaned_header != EXPECTED_STAGE1A_COLUMNS:
            return [], [
                f"{path.name}: unexpected Stage 1A CSV columns "
                f"({len(cleaned_header)} cols != {len(EXPECTED_STAGE1A_COLUMNS)})"
            ]

        for line_no, raw in enumerate(reader, start=2):
            if not raw or all(not cell.strip() for cell in raw):
                continue
            if len(raw) != len(EXPECTED_STAGE1A_COLUMNS):
                errors.append(f"{path.name}:{line_no}: expected {len(EXPECTED_STAGE1A_COLUMNS)} columns, got {len(raw)}")
                continue
            try:
                p1_state = raw[8].strip().upper()
                p2_state = raw[11].strip().upper()
                b_mode = raw[13].strip().lower()
                if p1_state not in VALID_PANTO_STATES:
                    errors.append(f"{path.name}:{line_no}: invalid panto1_state '{p1_state}'")
                    continue
                if p2_state not in VALID_PANTO_STATES:
                    errors.append(f"{path.name}:{line_no}: invalid panto2_state '{p2_state}'")
                    continue
                if b_mode not in VALID_BREAKER_MODES:
                    errors.append(f"{path.name}:{line_no}: invalid breaker_mode '{b_mode}'")
                    continue
                row = Phase1aRow(
                    obs_tick=int(raw[0]),
                    consist_cars=int(raw[1]),
                    cmd_gen=int(raw[2]),
                    circuit_gen=int(raw[3]),
                    result_gen=int(raw[4]),
                    result_age_ticks=int(raw[5]),
                    result_valid=_parse_bool(raw[6]),
                    panto1_feeder=raw[7].strip(),
                    panto1_state=p1_state,
                    panto1_connected=_parse_bool(raw[9]),
                    panto2_feeder=raw[10].strip(),
                    panto2_state=p2_state,
                    panto2_connected=_parse_bool(raw[12]),
                    breaker_mode=b_mode,
                    tie_breaker_closed=_parse_bool(raw[14]),
                    hv_energized_units=int(raw[15]),
                    control_link_active=_parse_bool(raw[16]),
                    bridging_detected=_parse_bool(raw[17]),
                    main_thread_wait_ns=int(raw[18]),
                    solver_latency_ticks=int(raw[19]),
                    wire_voltage_v=float(raw[20]),
                    drawn_current_a=float(raw[21]),
                    max_panto_current_a=float(raw[22]),
                    drawn_power_w=float(raw[23]),
                    speed_bps=float(raw[24]),
                    tip_s=float(raw[25]),
                    tail_s=float(raw[26]),
                    permit_end_s=float(raw[27]),
                    applied_traction=float(raw[28]),
                    applied_brake=float(raw[29]),
                    effective_decel_bps2=float(raw[30]),
                    effective_loaded_chunks=int(raw[31]),
                    baseline_loaded_chunks=int(raw[32]),
                    hsr_added_chunks=int(raw[33]),
                    tier1_effective_chunks=int(raw[34]),
                    tier2_effective_chunks=int(raw[35]),
                    all_cars_tier1_covered=_parse_bool(raw[36]),
                    sticky_permit_revoked=int(raw[37]),
                    cee_solve_ms=float(raw[38]),
                    tick_ms=float(raw[39]),
                    bench_tag=raw[40].strip(),
                )
            except ValueError as exc:
                errors.append(f"{path.name}:{line_no}: parse error ({exc})")
                continue

            floats = (
                row.wire_voltage_v,
                row.drawn_current_a,
                row.max_panto_current_a,
                row.drawn_power_w,
                row.speed_bps,
                row.tip_s,
                row.tail_s,
                row.permit_end_s,
                row.applied_traction,
                row.applied_brake,
                row.effective_decel_bps2,
                row.cee_solve_ms,
                row.tick_ms,
            )
            if not all(math.isfinite(v) for v in floats):
                errors.append(f"{path.name}:{line_no}: non-finite numeric value")
                continue
            rows.append(row)

    if not rows and not errors:
        errors.append(f"{path.name}: header only, 0 data rows")
    return rows, errors


def check_stage1a_common_invariants(
    name: str,
    rows: list[Phase1aRow],
    params: Phase1Params,
) -> tuple[list[str], dict[str, int]]:
    fails: list[str] = []
    stats = {
        "main_wait_exceeded": 0,
        "stale_gen_accepted": 0,
        "ttl_expired_accepted": 0,
        "disconnected_valid": 0,
        "invalid_residual_traction": 0,
        "bridging_events": 0,
        "structural_closed_tie_bridge": 0,
        "sticky_permit_revoked_max": 0,
        "budget_exceeded": 0,
        "consist_under_min_cars": 0,
    }
    prev_tick: int | None = None
    for r in rows:
        if prev_tick is not None and r.obs_tick <= prev_tick:
            fails.append(f"{name}: non-increasing obs_tick ({prev_tick} -> {r.obs_tick})")
            break
        prev_tick = r.obs_tick

        if r.consist_cars < params.min_consist_cars:
            stats["consist_under_min_cars"] += 1
            if stats["consist_under_min_cars"] <= 3:
                fails.append(
                    f"{name}: obs_tick={r.obs_tick} consist_cars={r.consist_cars} < required {params.min_consist_cars}"
                )

        if r.main_thread_wait_ns < 0 or r.main_thread_wait_ns > params.max_main_wait_ns:
            stats["main_wait_exceeded"] += 1
            if stats["main_wait_exceeded"] <= 3:
                fails.append(
                    f"{name}: obs_tick={r.obs_tick} main_thread_wait_ns={r.main_thread_wait_ns} "
                    f"exceeds threshold {params.max_main_wait_ns}"
                )

        if r.bridging_detected:
            stats["bridging_events"] += 1
            if stats["bridging_events"] <= 3:
                fails.append(
                    f"{name}: obs_tick={r.obs_tick} bridging_detected=true "
                    f"(P1={r.panto1_feeder}, P2={r.panto2_feeder}, tie_closed={r.tie_breaker_closed})"
                )

        # Structural closed-tie cross-feeder bridge assertion (defense-in-depth over raw telemetry)
        if (
            r.tie_breaker_closed
            and r.panto1_connected
            and r.panto2_connected
            and r.panto1_feeder != "NONE"
            and r.panto2_feeder != "NONE"
            and r.panto1_feeder != r.panto2_feeder
        ):
            stats["structural_closed_tie_bridge"] += 1
            if stats["structural_closed_tie_bridge"] <= 3:
                fails.append(
                    f"{name}: obs_tick={r.obs_tick} STRUCTURAL BRIDGING: tie_breaker_closed=true while "
                    f"P1 connected to {r.panto1_feeder} and P2 connected to {r.panto2_feeder}"
                )

        any_connected = r.panto1_connected or r.panto2_connected
        if r.result_valid:
            if r.result_gen != r.circuit_gen:
                stats["stale_gen_accepted"] += 1
                if stats["stale_gen_accepted"] <= 3:
                    fails.append(
                        f"{name}: obs_tick={r.obs_tick} accepted stale generation "
                        f"(result_gen={r.result_gen} != circuit_gen={r.circuit_gen})"
                    )
            if r.result_age_ticks > params.max_result_age_ticks or r.result_age_ticks < 0:
                stats["ttl_expired_accepted"] += 1
                if stats["ttl_expired_accepted"] <= 3:
                    fails.append(
                        f"{name}: obs_tick={r.obs_tick} accepted TTL-expired result "
                        f"(age={r.result_age_ticks} > max={params.max_result_age_ticks})"
                    )
            if not any_connected or r.breaker_mode == "open" or r.hv_energized_units <= 0:
                stats["disconnected_valid"] += 1
                if stats["disconnected_valid"] <= 3:
                    fails.append(
                        f"{name}: obs_tick={r.obs_tick} result_valid=true while disconnected/open "
                        f"(P1_conn={r.panto1_connected}, P2_conn={r.panto2_connected}, "
                        f"mode={r.breaker_mode}, units={r.hv_energized_units})"
                    )

        if (not r.result_valid or not any_connected or r.breaker_mode == "open" or r.bridging_detected) and r.applied_traction > 1e-6:
            stats["invalid_residual_traction"] += 1
            if stats["invalid_residual_traction"] <= 3:
                fails.append(
                    f"{name}: obs_tick={r.obs_tick} applied_traction={r.applied_traction:.4f} > 0 "
                    f"while invalid/open/disconnected"
                )

        if r.sticky_permit_revoked > 0:
            stats["sticky_permit_revoked_max"] = max(stats["sticky_permit_revoked_max"], r.sticky_permit_revoked)

        if r.effective_loaded_chunks > params.max_effective_chunks:
            stats["budget_exceeded"] += 1
            if stats["budget_exceeded"] <= 3:
                fails.append(
                    f"{name}: obs_tick={r.obs_tick} effective_loaded_chunks={r.effective_loaded_chunks} "
                    f"> cap {params.max_effective_chunks}"
                )

        if r.tail_s > r.tip_s + 1e-2:
            fails.append(f"{name}: obs_tick={r.obs_tick} invalid geometry tail_s={r.tail_s:.2f} > tip_s={r.tip_s:.2f}")
            break

    if stats["sticky_permit_revoked_max"] > 0:
        fails.append(f"{name}: sticky_permit_revoked={stats['sticky_permit_revoked_max']} (must be 0)")

    return fails, stats


def collect_scenario_files(log_dir: Path, prefixes: tuple[str, ...]) -> list[Path]:
    matched: list[Path] = []
    if not log_dir.is_dir():
        return matched
    for p in log_dir.glob("*.csv"):
        low = p.name.lower()
        if any(low.startswith(pref) for pref in prefixes) and _extract_run_number(p.name) is not None:
            matched.append(p)
    matched.sort(key=lambda x: (_extract_run_number(x.name) or 0, x.name))
    return matched


# -----------------------------------------------------------------------------
# Stage 1A Scenario Evaluators (1A-T1 .. 1A-T4, 1A-REG)
# -----------------------------------------------------------------------------


def evaluate_1a_t1(files: list[Path], params: Phase1Params, min_runs: int = 10) -> ScenarioResult:
    res = ScenarioResult(scenario="1A-T1", verdict="INCONCLUSIVE", runs_found=len(files))
    if len(files) < min_runs:
        res.inconclusives.append(f"Need >= {min_runs} runs for 1A-T1 (2-panto 2-feeder crossing), found {len(files)}")
    if not files:
        res.verdict = _finalize_verdict(res)
        return res

    total_break_ticks = 0
    total_tie_open_ticks = 0
    total_split_straddle_ticks = 0
    total_closed_mode_runs = 0
    total_auto_mode_runs = 0
    max_wait_ns = 0
    max_solve_ms = 0.0

    for path in files:
        rows, parse_errs = parse_stage1a_csv(path)
        if parse_errs:
            res.fails.extend(parse_errs)
            continue
        common_fails, _ = check_stage1a_common_invariants(path.name, rows, params)
        res.fails.extend(common_fails)

        distinct_feeders: set[str] = set()
        break_ticks = 0
        tie_open_ticks = 0
        split_straddle_ticks = 0
        modes_seen: set[str] = set()

        for r in rows:
            modes_seen.add(r.breaker_mode)
            max_wait_ns = max(max_wait_ns, r.main_thread_wait_ns)
            max_solve_ms = max(max_solve_ms, r.cee_solve_ms)
            if r.panto1_feeder != "NONE":
                distinct_feeders.add(r.panto1_feeder)
            if r.panto2_feeder != "NONE":
                distinct_feeders.add(r.panto2_feeder)
            if r.panto1_state == "SWITCHING_BREAK" or r.panto2_state == "SWITCHING_BREAK":
                break_ticks += 1
            if not r.tie_breaker_closed and r.breaker_mode == "auto":
                tie_open_ticks += 1
                if (
                    r.panto1_connected
                    and r.panto2_connected
                    and r.panto1_feeder != "NONE"
                    and r.panto2_feeder != "NONE"
                    and r.panto1_feeder != r.panto2_feeder
                ):
                    split_straddle_ticks += 1

        if "close" in modes_seen:
            total_closed_mode_runs += 1
        if "auto" in modes_seen:
            total_auto_mode_runs += 1

        total_break_ticks += break_ticks
        total_tie_open_ticks += tie_open_ticks
        total_split_straddle_ticks += split_straddle_ticks

        if len(distinct_feeders) < 2:
            res.inconclusives.append(
                f"{path.name}: observed only {len(distinct_feeders)} distinct feeder(s) ({sorted(distinct_feeders)}); expected >= 2"
            )
        if break_ticks == 0:
            res.fails.append(f"{path.name}: zero SWITCHING_BREAK ticks observed across feeder crossing (2-stage BBM not verified)")

    res.metrics = {
        "runs": len(files),
        "auto_mode_runs": total_auto_mode_runs,
        "close_mode_runs": total_closed_mode_runs,
        "switching_break_ticks": total_break_ticks,
        "auto_tie_open_ticks": total_tie_open_ticks,
        "independent_split_straddle_ticks": total_split_straddle_ticks,
        "max_main_thread_wait_ns": max_wait_ns,
        "max_cee_solve_ms": round(max_solve_ms, 4),
    }
    res.verdict = _finalize_verdict(res)
    return res


def evaluate_1a_t2(files: list[Path], params: Phase1Params, min_runs: int = 3) -> ScenarioResult:
    res = ScenarioResult(scenario="1A-T2", verdict="INCONCLUSIVE", runs_found=len(files))
    if len(files) < min_runs:
        res.inconclusives.append(f"Need >= {min_runs} runs for 1A-T2 (HV breaker open + independent control link), found {len(files)}")
    if not files:
        res.verdict = _finalize_verdict(res)
        return res

    min_stop_margin = float("inf")
    open_ticks_total = 0
    open_brake_ticks_total = 0
    max_brake_seen = 0.0

    for path in files:
        rows, parse_errs = parse_stage1a_csv(path)
        if parse_errs:
            res.fails.extend(parse_errs)
            continue
        common_fails, _ = check_stage1a_common_invariants(path.name, rows, params)
        res.fails.extend(common_fails)

        max_speed = max(r.speed_bps for r in rows)
        if max_speed < 40.0:
            res.inconclusives.append(f"{path.name}: peak speed {max_speed:.2f} b/s too low for 1A-T2 cruise test")

        hv_isolated_ticks = 0
        hv_isolated_brake_ticks = 0
        control_link_lost_ticks = 0
        hv_power_leak_ticks = 0
        max_brake_run = 0.0
        stopped = False

        for r in rows:
            margin = r.permit_end_s - r.tip_s
            min_stop_margin = min(min_stop_margin, margin)
            if r.tip_s > r.permit_end_s + EPS:
                res.fails.append(
                    f"{path.name}: obs_tick={r.obs_tick} permit overrun tip_s={r.tip_s:.3f} > permit_end_s={r.permit_end_s:.3f}"
                )
                break
            max_brake_run = max(max_brake_run, r.applied_brake)
            if r.speed_bps <= params.stop_speed_threshold_bps:
                stopped = True

            is_isolated = r.breaker_mode == "open" or (not r.panto1_connected and not r.panto2_connected)
            if is_isolated:
                hv_isolated_ticks += 1
                if r.applied_brake >= params.b_min - 1e-3:
                    hv_isolated_brake_ticks += 1
                if not r.control_link_active:
                    control_link_lost_ticks += 1
                if r.drawn_power_w > 1.0 or r.hv_energized_units > 0:
                    hv_power_leak_ticks += 1

        open_ticks_total += hv_isolated_ticks
        open_brake_ticks_total += hv_isolated_brake_ticks
        max_brake_seen = max(max_brake_seen, max_brake_run)

        if hv_isolated_ticks == 0:
            res.inconclusives.append(f"{path.name}: no HV breaker open / disconnect ticks observed")
        if control_link_lost_ticks > 0:
            res.fails.append(f"{path.name}: control_link_active dropped to false on {control_link_lost_ticks} HV-isolated tick(s)")
        if hv_power_leak_ticks > 0:
            res.fails.append(f"{path.name}: non-zero HV power/energized units on {hv_power_leak_ticks} HV-isolated tick(s)")
        if not stopped:
            res.fails.append(f"{path.name}: consist never reached full stop (<= {params.stop_speed_threshold_bps} b/s)")
        if max_brake_run < params.b_min - 1e-3:
            res.fails.append(f"{path.name}: guaranteed braking not engaged (max applied_brake={max_brake_run:.2f} < {params.b_min:.2f})")

    res.metrics = {
        "runs": len(files),
        "hv_isolated_ticks_total": open_ticks_total,
        "hv_isolated_guaranteed_brake_ticks": open_brake_ticks_total,
        "min_stop_margin_m": round(min_stop_margin, 3) if math.isfinite(min_stop_margin) else None,
        "max_applied_brake_bps2": round(max_brake_seen, 3),
    }
    res.verdict = _finalize_verdict(res)
    return res


def evaluate_1a_t3(files: list[Path], params: Phase1Params, min_runs: int = 3) -> ScenarioResult:
    res = ScenarioResult(scenario="1A-T3", verdict="INCONCLUSIVE", runs_found=len(files))
    if len(files) < min_runs:
        res.inconclusives.append(f"Need >= {min_runs} runs for 1A-T3 (6-car chunk optimization), found {len(files)}")
    if not files:
        res.verdict = _finalize_verdict(res)
        return res

    peak_effective = 0
    peak_tier1 = 0
    peak_tier2 = 0
    peak_hsr_added = 0
    all_baselines: list[int] = []
    stopped_rows_total = 0
    stopped_tier1_covered = 0

    for path in files:
        rows, parse_errs = parse_stage1a_csv(path)
        if parse_errs:
            res.fails.extend(parse_errs)
            continue
        common_fails, _ = check_stage1a_common_invariants(path.name, rows, params)
        res.fails.extend(common_fails)

        max_speed = max(r.speed_bps for r in rows)
        if max_speed < 60.0:
            res.inconclusives.append(f"{path.name}: peak speed {max_speed:.2f} b/s too low for 75 b/s chunk benchmark")

        reached_stop = False
        for r in rows:
            peak_effective = max(peak_effective, r.effective_loaded_chunks)
            peak_tier1 = max(peak_tier1, r.tier1_effective_chunks)
            peak_tier2 = max(peak_tier2, r.tier2_effective_chunks)
            peak_hsr_added = max(peak_hsr_added, r.hsr_added_chunks)
            all_baselines.append(r.baseline_loaded_chunks)

            if r.speed_bps <= params.stop_speed_threshold_bps:
                reached_stop = True
                stopped_rows_total += 1
                if r.all_cars_tier1_covered:
                    stopped_tier1_covered += 1
                else:
                    res.fails.append(f"{path.name}: obs_tick={r.obs_tick} all_cars_tier1_covered=false while stopped")

        if not reached_stop:
            res.inconclusives.append(f"{path.name}: consist did not reach full stop to verify post-stop 6-car Tier 1 retention")

    delta_vs_0b = peak_effective - PHASE0B_SINGLE_CAR_PEAK_CHUNKS
    pct_vs_0b = (delta_vs_0b / PHASE0B_SINGLE_CAR_PEAK_CHUNKS) * 100.0
    res.metrics = {
        "runs": len(files),
        "max_effective_loaded_chunks": peak_effective,
        "phase0b_single_car_baseline_peak": PHASE0B_SINGLE_CAR_PEAK_CHUNKS,
        "delta_vs_phase0b_peak": delta_vs_0b,
        "pct_change_vs_phase0b_peak": round(pct_vs_0b, 2),
        "max_tier1_effective_chunks": peak_tier1,
        "max_tier2_effective_chunks": peak_tier2,
        "max_hsr_added_chunks": peak_hsr_added,
        "mean_baseline_loaded_chunks": round(statistics.mean(all_baselines), 1) if all_baselines else 0.0,
        "post_stop_6car_tier1_retention_pct": round(100.0 * stopped_tier1_covered / stopped_rows_total, 2) if stopped_rows_total > 0 else 0.0,
    }
    res.verdict = _finalize_verdict(res)
    return res


def evaluate_1a_t4(files: list[Path], params: Phase1Params, min_runs: int = 3) -> ScenarioResult:
    res = ScenarioResult(scenario="1A-T4", verdict="INCONCLUSIVE", runs_found=len(files))
    if len(files) < min_runs:
        res.inconclusives.append(f"Need >= {min_runs} runs for 1A-T4 (6-car power scaling), found {len(files)}")
    if not files:
        res.verdict = _finalize_verdict(res)
        return res

    accel_powers_kw: list[float] = []
    cruise_powers_kw: list[float] = []
    cruise_speeds: list[float] = []
    min_energized_v = float("inf")
    max_panto_i = 0.0
    max_total_i = 0.0
    max_power_kw = 0.0

    for path in files:
        rows, parse_errs = parse_stage1a_csv(path)
        if parse_errs:
            res.fails.extend(parse_errs)
            continue
        common_fails, _ = check_stage1a_common_invariants(path.name, rows, params)
        res.fails.extend(common_fails)

        run_accel_found = False
        run_cruise_found = False
        for r in rows:
            if r.max_panto_current_a >= COPPER_CATENARY_BREAK_CURRENT_A:
                res.fails.append(
                    f"{path.name}: obs_tick={r.obs_tick} max_panto_current_a={r.max_panto_current_a:.2f} A "
                    f">= copper catenary thermal break limit ({COPPER_CATENARY_BREAK_CURRENT_A} A)"
                )
            max_panto_i = max(max_panto_i, r.max_panto_current_a)
            max_total_i = max(max_total_i, r.drawn_current_a)
            p_kw = r.drawn_power_w / 1000.0
            max_power_kw = max(max_power_kw, p_kw)

            if r.result_valid and r.wire_voltage_v > 0.0:
                min_energized_v = min(min_energized_v, r.wire_voltage_v)
                if r.bench_tag == "accel" or (r.bench_tag == "none" and 1.0 <= r.speed_bps < 73.0 and r.applied_traction > 0.5):
                    accel_powers_kw.append(p_kw)
                    run_accel_found = True
                elif r.bench_tag == "cruise" or (r.bench_tag == "none" and r.speed_bps >= 73.0 and r.applied_traction > 0.5):
                    cruise_powers_kw.append(p_kw)
                    cruise_speeds.append(r.speed_bps)
                    run_cruise_found = True

        if not run_accel_found:
            res.inconclusives.append(f"{path.name}: no acceleration traction samples found")
        if not run_cruise_found:
            res.inconclusives.append(f"{path.name}: no 75 b/s cruise samples found")

    peak_accel_kw = max(accel_powers_kw) if accel_powers_kw else max_power_kw
    mean_cruise_kw = statistics.mean(cruise_powers_kw) if cruise_powers_kw else 0.0
    res.metrics = {
        "runs": len(files),
        "accel_peak_power_kw": round(peak_accel_kw, 2),
        "cruise_mean_power_kw": round(mean_cruise_kw, 2),
        "cruise_p95_power_kw": round(_percentile(cruise_powers_kw, 95.0), 2),
        "cruise_mean_speed_bps": round(statistics.mean(cruise_speeds), 3) if cruise_speeds else 0.0,
        "min_energized_wire_voltage_v": round(min_energized_v, 1) if math.isfinite(min_energized_v) else None,
        "max_panto_current_a": round(max_panto_i, 3),
        "max_total_current_a": round(max_total_i, 3),
        "copper_wire_current_margin_a": round(COPPER_CATENARY_BREAK_CURRENT_A - max_panto_i, 3),
        "oil_transformer_thermal_margin_kw": round(OIL_TRANSFORMER_THERMAL_LIMIT_KW - peak_accel_kw, 2),
    }
    res.verdict = _finalize_verdict(res)
    return res


def evaluate_1a_reg(files: list[Path], params: Phase1Params, min_runs: int = 3) -> ScenarioResult:
    res = ScenarioResult(scenario="1A-REG", verdict="INCONCLUSIVE", runs_found=len(files))
    if len(files) < min_runs:
        res.inconclusives.append(f"Need >= {min_runs} runs for 1A-REG (6-car stopping protection regression), found {len(files)}")
    if not files:
        res.verdict = _finalize_verdict(res)
        return res

    min_stop_margin = float("inf")
    stopped_rows_total = 0
    stopped_tier1_covered = 0
    pre_reacquire_departures = 0

    for path in files:
        rows, parse_errs = parse_stage1a_csv(path)
        if parse_errs:
            res.fails.extend(parse_errs)
            continue
        common_fails, _ = check_stage1a_common_invariants(path.name, rows, params)
        res.fails.extend(common_fails)

        max_speed = max(r.speed_bps for r in rows)
        if max_speed < 60.0:
            res.inconclusives.append(f"{path.name}: peak speed {max_speed:.2f} b/s too low for 75 b/s regression run")

        max_brake_run = 0.0
        reached_high_speed = False
        stopped_after_high_speed = False
        stopped_tip_s: float | None = None
        stopped_permit_end_s: float | None = None

        for r in rows:
            margin = r.permit_end_s - r.tip_s
            min_stop_margin = min(min_stop_margin, margin)
            if r.tip_s > r.permit_end_s + EPS:
                res.fails.append(
                    f"{path.name}: obs_tick={r.obs_tick} permit overrun tip_s={r.tip_s:.3f} > permit_end_s={r.permit_end_s:.3f}"
                )
                break
            max_brake_run = max(max_brake_run, r.applied_brake)
            if r.speed_bps >= 50.0:
                reached_high_speed = True
            if reached_high_speed and r.speed_bps <= params.stop_speed_threshold_bps:
                if not stopped_after_high_speed:
                    stopped_after_high_speed = True
                    stopped_tip_s = r.tip_s
                    stopped_permit_end_s = r.permit_end_s
                stopped_rows_total += 1
                if r.all_cars_tier1_covered:
                    stopped_tier1_covered += 1
                else:
                    res.fails.append(f"{path.name}: obs_tick={r.obs_tick} lost 6-car Tier 1 coverage after stop")
            elif stopped_after_high_speed:
                # While permit has NOT extended beyond stopped_permit_end_s, ANY departure is a pre-reacquire violation!
                if stopped_permit_end_s is not None and r.permit_end_s <= stopped_permit_end_s + 0.5:
                    if r.speed_bps > params.stop_speed_threshold_bps * 2.0 or (
                        stopped_tip_s is not None and (r.tip_s - stopped_tip_s) > 0.1
                    ):
                        pre_reacquire_departures += 1
                        if pre_reacquire_departures <= 3:
                            res.fails.append(
                                f"{path.name}: obs_tick={r.obs_tick} pre-reacquire departure / micro-coast while permit frozen "
                                f"(speed={r.speed_bps:.3f}, delta_tip_s={r.tip_s - (stopped_tip_s or r.tip_s):.3f})"
                            )

        if not stopped_after_high_speed:
            res.fails.append(f"{path.name}: consist did not reach full stop after high-speed cruise")
        if max_brake_run < params.b_min - 1e-3:
            res.fails.append(f"{path.name}: max applied_brake={max_brake_run:.2f} < b_min={params.b_min:.2f}")

    res.metrics = {
        "runs": len(files),
        "min_stop_margin_m": round(min_stop_margin, 3) if math.isfinite(min_stop_margin) else None,
        "pre_reacquire_departures": pre_reacquire_departures,
        "post_stop_6car_tier1_retention_pct": round(100.0 * stopped_tier1_covered / stopped_rows_total, 2) if stopped_rows_total > 0 else 0.0,
    }
    res.verdict = _finalize_verdict(res)
    return res


def evaluate_server_log(log_path: Path | None) -> ScenarioResult:
    res = ScenarioResult(scenario="SERVER-LOG", verdict="PASS", runs_found=1 if (log_path and log_path.is_file()) else 0)
    if log_path is None:
        res.metrics = {"checked": False}
        return res
    if not log_path.is_file():
        res.inconclusives.append(f"Server log not found: {log_path}")
        res.verdict = _finalize_verdict(res)
        return res

    hits: list[str] = []
    with log_path.open("r", encoding="utf-8", errors="replace") as fh:
        for line_no, line in enumerate(fh, start=1):
            stripped = line.strip()
            if not stripped:
                continue
            if any(allow.search(stripped) for allow in SERVER_LOG_ALLOWLIST_PATTERNS):
                continue
            if any(pat.search(stripped) for pat in SERVER_LOG_ERROR_PATTERNS):
                hits.append(f"{log_path.name}:{line_no}: {stripped[:180]}")

    if hits:
        res.fails.extend(hits[:10])
    res.metrics = {"checked": True, "anomaly_hits": len(hits)}
    res.verdict = _finalize_verdict(res)
    return res


def verify_stage1a(
    log_dir: Path,
    params: Phase1Params,
    server_log: Path | None = None,
) -> tuple[str, list[ScenarioResult]]:
    results = [
        evaluate_1a_t1(collect_scenario_files(log_dir, ("1a_t1_", "1a-t1_")), params, min_runs=10),
        evaluate_1a_t2(collect_scenario_files(log_dir, ("1a_t2_", "1a-t2_")), params, min_runs=3),
        evaluate_1a_t3(collect_scenario_files(log_dir, ("1a_t3_", "1a-t3_")), params, min_runs=3),
        evaluate_1a_t4(collect_scenario_files(log_dir, ("1a_t4_", "1a-t4_")), params, min_runs=3),
        evaluate_1a_reg(collect_scenario_files(log_dir, ("1a_reg_", "1a-reg_")), params, min_runs=3),
    ]
    if server_log is not None:
        results.append(evaluate_server_log(server_log))

    if any(r.verdict == "FAIL" for r in results):
        overall = "FAIL"
    elif any(r.verdict == "INCONCLUSIVE" for r in results):
        overall = "INCONCLUSIVE"
    else:
        overall = "PASS"
    return overall, results


# -----------------------------------------------------------------------------
# Comprehensive Self-Test (Dummy CSV Normal + Intentional Fault Injection)
# -----------------------------------------------------------------------------


def _write_dummy_csv(path: Path, rows: list[dict[str, Any]]) -> None:
    with path.open("w", encoding="utf-8", newline="") as fh:
        writer = csv.writer(fh)
        writer.writerow(EXPECTED_STAGE1A_COLUMNS)
        for row in rows:
            writer.writerow([row[col] for col in EXPECTED_STAGE1A_COLUMNS])


def _make_base_row(tick: int, **overrides: Any) -> dict[str, Any]:
    tip_s = float(tick) * 3.75
    row: dict[str, Any] = {
        "obs_tick": tick,
        "consist_cars": 6,
        "cmd_gen": 1,
        "circuit_gen": 2,
        "result_gen": 2,
        "result_age_ticks": 1,
        "result_valid": "true",
        "panto1_feeder": "F1",
        "panto1_state": "ENERGIZED",
        "panto1_connected": "true",
        "panto2_feeder": "F1",
        "panto2_state": "ENERGIZED",
        "panto2_connected": "true",
        "breaker_mode": "auto",
        "tie_breaker_closed": "true",
        "hv_energized_units": 2,
        "control_link_active": "true",
        "bridging_detected": "false",
        "main_thread_wait_ns": 220,
        "solver_latency_ticks": 1,
        "wire_voltage_v": 11920.0,
        "drawn_current_a": 52.0,
        "max_panto_current_a": 26.5,
        "drawn_power_w": 619840.0,
        "speed_bps": 75.0,
        "tip_s": tip_s,
        "tail_s": tip_s - 66.0,
        "permit_end_s": tip_s + 600.0,
        "applied_traction": 6.75,
        "applied_brake": 0.0,
        "effective_decel_bps2": 0.0,
        "effective_loaded_chunks": 1820,
        "baseline_loaded_chunks": 2211,
        "hsr_added_chunks": 1240,
        "tier1_effective_chunks": 620,
        "tier2_effective_chunks": 1410,
        "all_cars_tier1_covered": "true",
        "sticky_permit_revoked": 0,
        "cee_solve_ms": 0.18,
        "tick_ms": 3.4,
        "bench_tag": "cruise",
    }
    row.update(overrides)
    return row


def _build_valid_1a_t1_rows(close_mode: bool = False) -> list[dict[str, Any]]:
    rows: list[dict[str, Any]] = []
    if not close_mode:
        # AUTO mode: tie opens -> P1 breaks & connects F2 while P2 runs F1 -> P2 breaks & connects F2 -> tie recloses
        for t in range(1, 6):
            rows.append(_make_base_row(t, circuit_gen=2, result_gen=2))
        # Tick 6: P1 hits F2, tie opens, P1 enters SWITCHING_BREAK (gen=3)
        rows.append(_make_base_row(
            6, circuit_gen=3, result_gen=2, result_valid="false",
            panto1_feeder="NONE", panto1_state="SWITCHING_BREAK", panto1_connected="false",
            tie_breaker_closed="false", hv_energized_units=0, applied_traction=0.0, drawn_power_w=0.0, wire_voltage_v=0.0, drawn_current_a=0.0, max_panto_current_a=0.0,
        ))
        # Tick 7: P1 makes CONNECTING on F2 while P2 stays ENERGIZED on F1 (tie OPEN, gen=4)
        rows.append(_make_base_row(
            7, circuit_gen=4, result_gen=3, result_valid="false",
            panto1_feeder="F2", panto1_state="CONNECTING", panto1_connected="true",
            tie_breaker_closed="false", hv_energized_units=0, applied_traction=0.0, drawn_power_w=0.0, wire_voltage_v=0.0, drawn_current_a=0.0, max_panto_current_a=0.0,
        ))
        # Ticks 8..10: Independent split straddling (P1=F2, P2=F1, tie=OPEN -> ZERO bridging!)
        for t in range(8, 11):
            rows.append(_make_base_row(
                t, circuit_gen=4, result_gen=4, result_valid="true",
                panto1_feeder="F2", panto1_state="ENERGIZED", panto1_connected="true",
                panto2_feeder="F1", panto2_state="ENERGIZED", panto2_connected="true",
                tie_breaker_closed="false", hv_energized_units=2,
            ))
        # Tick 11: P2 enters SWITCHING_BREAK (gen=5), tie stays OPEN
        rows.append(_make_base_row(
            11, circuit_gen=5, result_gen=4, result_valid="false",
            panto1_feeder="F2", panto1_state="ENERGIZED", panto1_connected="true",
            panto2_feeder="NONE", panto2_state="SWITCHING_BREAK", panto2_connected="false",
            tie_breaker_closed="false", hv_energized_units=0, applied_traction=0.0, drawn_power_w=0.0, wire_voltage_v=0.0, drawn_current_a=0.0, max_panto_current_a=0.0,
        ))
        # Tick 12: P2 CONNECTING on F2 (gen=6)
        rows.append(_make_base_row(
            12, circuit_gen=6, result_gen=5, result_valid="false",
            panto1_feeder="F2", panto1_state="ENERGIZED", panto1_connected="true",
            panto2_feeder="F2", panto2_state="CONNECTING", panto2_connected="true",
            tie_breaker_closed="false", hv_energized_units=0, applied_traction=0.0, drawn_power_w=0.0, wire_voltage_v=0.0, drawn_current_a=0.0, max_panto_current_a=0.0,
        ))
        # Ticks 13..16: Both ENERGIZED on F2, tie re-closed (gen=7)
        for t in range(13, 17):
            rows.append(_make_base_row(
                t, circuit_gen=7, result_gen=7, result_valid="true",
                panto1_feeder="F2", panto1_state="ENERGIZED", panto1_connected="true",
                panto2_feeder="F2", panto2_state="ENERGIZED", panto2_connected="true",
                tie_breaker_closed="true", hv_energized_units=2,
            ))
    else:
        # CLOSE mode fallback: conducting bus group enters SWITCHING_BREAK -> ONLY P1 makes F2 while P2 isolated
        for t in range(1, 5):
            rows.append(_make_base_row(t, breaker_mode="close", tie_breaker_closed="true", circuit_gen=2, result_gen=2))
        rows.append(_make_base_row(
            5, breaker_mode="close", tie_breaker_closed="true", circuit_gen=3, result_gen=2, result_valid="false",
            panto1_feeder="NONE", panto1_state="SWITCHING_BREAK", panto1_connected="false",
            panto2_feeder="NONE", panto2_state="SWITCHING_BREAK", panto2_connected="false",
            hv_energized_units=0, applied_traction=0.0, drawn_power_w=0.0, wire_voltage_v=0.0, drawn_current_a=0.0, max_panto_current_a=0.0,
        ))
        for t in range(6, 10):
            rows.append(_make_base_row(
                t, breaker_mode="close", tie_breaker_closed="true", circuit_gen=4, result_gen=4, result_valid="true",
                panto1_feeder="F2", panto1_state="ENERGIZED", panto1_connected="true",
                panto2_feeder="NONE", panto2_state="DISCONNECTED", panto2_connected="false",
                hv_energized_units=2,
            ))
        for t in range(10, 14):
            rows.append(_make_base_row(
                t, breaker_mode="close", tie_breaker_closed="true", circuit_gen=5, result_gen=5, result_valid="true",
                panto1_feeder="F2", panto1_state="ENERGIZED", panto1_connected="true",
                panto2_feeder="F2", panto2_state="ENERGIZED", panto2_connected="true",
                hv_energized_units=2,
            ))
    return rows


def _build_valid_1a_t2_rows() -> list[dict[str, Any]]:
    rows: list[dict[str, Any]] = []
    # Cruise energized ticks 1..5
    for t in range(1, 6):
        rows.append(_make_base_row(t, speed_bps=75.0, tip_s=t * 3.75, tail_s=t * 3.75 - 66.0, permit_end_s=500.0))
    # Tick 6..180: HV breaker OPEN (0 W, control_link_active=true) + freeze_permit -> realistic braking to 0 <= permit_end_s
    speed = 75.0
    tip = 5 * 3.75
    for t in range(6, 181):
        brake = 6.0 if speed > 0.05 else 0.0
        decel = (brake + 0.09 * speed) if speed > 0.05 else 0.0
        speed = max(0.0, speed - decel * 0.05)
        tip = min(490.0, tip + speed * 0.05)
        rows.append(_make_base_row(
            t,
            circuit_gen=3,
            result_gen=3,
            result_valid="false",
            panto1_feeder="NONE",
            panto1_state="DISCONNECTED",
            panto1_connected="false",
            panto2_feeder="NONE",
            panto2_state="DISCONNECTED",
            panto2_connected="false",
            breaker_mode="open",
            tie_breaker_closed="false",
            hv_energized_units=0,
            control_link_active="true",
            wire_voltage_v=0.0,
            drawn_current_a=0.0,
            max_panto_current_a=0.0,
            drawn_power_w=0.0,
            speed_bps=speed,
            tip_s=tip,
            tail_s=tip - 66.0,
            permit_end_s=500.0,
            applied_traction=0.0,
            applied_brake=brake,
            effective_decel_bps2=decel,
            bench_tag="none",
        ))
    return rows


def _build_valid_1a_t3_rows() -> list[dict[str, Any]]:
    rows: list[dict[str, Any]] = []
    for t in range(1, 10):
        rows.append(_make_base_row(t, speed_bps=75.0, effective_loaded_chunks=1950, tier1_effective_chunks=640, tier2_effective_chunks=1510, hsr_added_chunks=1350))
    for t in range(10, 20):
        rows.append(_make_base_row(
            t, speed_bps=0.0, tip_s=450.0, tail_s=384.0, permit_end_s=500.0, applied_traction=0.0,
            effective_loaded_chunks=980, tier1_effective_chunks=640, tier2_effective_chunks=520, hsr_added_chunks=580,
            all_cars_tier1_covered="true", sticky_permit_revoked=0,
        ))
    return rows


def _build_valid_1a_t4_rows() -> list[dict[str, Any]]:
    rows: list[dict[str, Any]] = []
    for t in range(1, 11):
        spd = 10.0 + t * 6.0
        rows.append(_make_base_row(
            t, speed_bps=spd, wire_voltage_v=11680.0, drawn_current_a=86.5, max_panto_current_a=44.0,
            drawn_power_w=1_010_320.0, applied_traction=8.5, bench_tag="accel",
        ))
    for t in range(11, 21):
        rows.append(_make_base_row(
            t, speed_bps=75.0, wire_voltage_v=11860.0, drawn_current_a=51.4, max_panto_current_a=26.1,
            drawn_power_w=609_600.0, applied_traction=6.75, bench_tag="cruise",
        ))
    return rows


def _build_valid_1a_reg_rows() -> list[dict[str, Any]]:
    rows: list[dict[str, Any]] = []
    for t in range(1, 6):
        rows.append(_make_base_row(t, speed_bps=75.0, tip_s=t * 3.75, tail_s=t * 3.75 - 66.0, permit_end_s=500.0))
    speed = 75.0
    tip = 5 * 3.75
    for t in range(6, 181):
        brake = 6.0 if speed > 0.05 else 0.0
        decel = (brake + 0.09 * speed) if speed > 0.05 else 0.0
        speed = max(0.0, speed - decel * 0.05)
        tip = min(485.0, tip + speed * 0.05)
        rows.append(_make_base_row(
            t, speed_bps=speed, tip_s=tip, tail_s=tip - 66.0, permit_end_s=500.0,
            applied_traction=0.0, applied_brake=brake, effective_decel_bps2=decel,
            all_cars_tier1_covered="true",
        ))
    return rows


def _populate_clean_stage1a_suite(base_dir: Path) -> Path:
    for i in range(1, 11):
        _write_dummy_csv(base_dir / f"1a_t1_run{i}.csv", _build_valid_1a_t1_rows(close_mode=(i >= 9)))
    for i in range(1, 4):
        _write_dummy_csv(base_dir / f"1a_t2_run{i}.csv", _build_valid_1a_t2_rows())
        _write_dummy_csv(base_dir / f"1a_t3_run{i}.csv", _build_valid_1a_t3_rows())
        _write_dummy_csv(base_dir / f"1a_t4_run{i}.csv", _build_valid_1a_t4_rows())
        _write_dummy_csv(base_dir / f"1a_reg_run{i}.csv", _build_valid_1a_reg_rows())
    srv_log = base_dir / "latest.log"
    srv_log.write_text("[22:00:00] [Server thread/INFO]: [Phase1A] All tests completed cleanly.\n", encoding="utf-8")
    return srv_log


# =============================================================================
# Stage 1B Data Model, CSV Loader, and Gates (1B-T1, 1B-T2, 1B-T3)
# =============================================================================


@dataclass(frozen=True)
class Phase1bRow:
    obs_tick: int
    apply_tick: int
    cmd_id: int
    cmd_gen: int
    cmd_status: str
    consist_cars: int
    speed_bps: float
    tip_s: float
    permit_end_s: float
    d_ready: float
    env_v: float
    effective_speed_limit_bps: float
    speed_limit_reason: str
    applied_traction: float
    applied_brake: float
    effective_decel_bps2: float
    bogey_tier: str
    on_high_speed_slab: bool
    signed_curvature: float
    effective_radius_b: float
    cant_rad: float
    cant_slope_rad_per_b: float
    transition_length_b: float
    boundary_cant_jump_rad: float
    edge_boundary_crossed: bool
    on_turnout_zone: bool
    on_intersection: bool
    turnout_speed_limit_bps: float
    roll_rate_speed_limit_bps: float
    curve_speed_limit_bps: float
    tilt_target_rad: float
    tilt_actual_rad: float
    tilt_lag_rad: float
    comfort_lat_accel: float
    derail_tilt_factor: float
    comfort_tilt_factor: float
    hunting_warning: bool
    hunting_amplitude_rad: float
    hunting_speed_cap_bps: float
    one_hop_recalc_count: int
    effective_loaded_chunks: int
    tick_ms: float
    bench_tag: str


def load_stage1b_csv(path: Path) -> tuple[list[Phase1bRow], list[str]]:
    errors: list[str] = []
    rows: list[Phase1bRow] = []
    with path.open("r", encoding="utf-8", newline="") as f:
        reader = csv.DictReader(f)
        if reader.fieldnames != EXPECTED_STAGE1B_COLUMNS:
            errors.append(
                f"{path.name}: header mismatch (got {len(reader.fieldnames or [])} cols, expected {len(EXPECTED_STAGE1B_COLUMNS)})"
            )
            return rows, errors
        for idx, raw in enumerate(reader, start=2):
            try:
                tier = raw["bogey_tier"].strip().lower()
                if tier not in VALID_BOGEY_TIERS:
                    errors.append(f"{path.name}:{idx}: invalid bogey_tier '{tier}'")
                    continue
                rows.append(
                    Phase1bRow(
                        obs_tick=int(raw["obs_tick"]),
                        apply_tick=int(raw["apply_tick"]),
                        cmd_id=int(raw["cmd_id"]),
                        cmd_gen=int(raw["cmd_gen"]),
                        cmd_status=raw["cmd_status"].strip(),
                        consist_cars=int(raw["consist_cars"]),
                        speed_bps=float(raw["speed_bps"]),
                        tip_s=float(raw["tip_s"]),
                        permit_end_s=float(raw["permit_end_s"]),
                        d_ready=float(raw["d_ready"]),
                        env_v=float(raw["env_v"]),
                        effective_speed_limit_bps=float(raw["effective_speed_limit_bps"]),
                        speed_limit_reason=raw["speed_limit_reason"].strip(),
                        applied_traction=float(raw["applied_traction"]),
                        applied_brake=float(raw["applied_brake"]),
                        effective_decel_bps2=float(raw["effective_decel_bps2"]),
                        bogey_tier=tier,
                        on_high_speed_slab=_parse_bool(raw["on_high_speed_slab"]),
                        signed_curvature=float(raw["signed_curvature"]),
                        effective_radius_b=float(raw["effective_radius_b"]),
                        cant_rad=float(raw["cant_rad"]),
                        cant_slope_rad_per_b=float(raw["cant_slope_rad_per_b"]),
                        transition_length_b=float(raw["transition_length_b"]),
                        boundary_cant_jump_rad=float(raw["boundary_cant_jump_rad"]),
                        edge_boundary_crossed=_parse_bool(raw["edge_boundary_crossed"]),
                        on_turnout_zone=_parse_bool(raw["on_turnout_zone"]),
                        on_intersection=_parse_bool(raw["on_intersection"]),
                        turnout_speed_limit_bps=float(raw["turnout_speed_limit_bps"]),
                        roll_rate_speed_limit_bps=float(raw["roll_rate_speed_limit_bps"]),
                        curve_speed_limit_bps=float(raw["curve_speed_limit_bps"]),
                        tilt_target_rad=float(raw["tilt_target_rad"]),
                        tilt_actual_rad=float(raw["tilt_actual_rad"]),
                        tilt_lag_rad=float(raw["tilt_lag_rad"]),
                        comfort_lat_accel=float(raw["comfort_lat_accel"]),
                        derail_tilt_factor=float(raw["derail_tilt_factor"]),
                        comfort_tilt_factor=float(raw["comfort_tilt_factor"]),
                        hunting_warning=_parse_bool(raw["hunting_warning"]),
                        hunting_amplitude_rad=float(raw["hunting_amplitude_rad"]),
                        hunting_speed_cap_bps=float(raw["hunting_speed_cap_bps"]),
                        one_hop_recalc_count=int(raw["one_hop_recalc_count"]),
                        effective_loaded_chunks=int(raw["effective_loaded_chunks"]),
                        tick_ms=float(raw["tick_ms"]),
                        bench_tag=raw["bench_tag"].strip(),
                    )
                )
            except Exception as ex:
                errors.append(f"{path.name}:{idx}: parse error ({ex})")
    return rows, errors


def _check_stage1b_common(name: str, rows: list[Phase1bRow], params: Phase1Params, res: ScenarioResult) -> None:
    if not rows:
        res.inconclusives.append(f"{name}: CSV has 0 rows")
        return
    for r in rows:
        if r.tip_s > r.permit_end_s + EPS:
            res.fails.append(f"{name} tick {r.apply_tick}: tip_s={r.tip_s:.3f} > permit_end_s={r.permit_end_s:.3f}")
            break
    for r in rows:
        if r.effective_loaded_chunks > params.max_effective_chunks:
            res.fails.append(
                f"{name} tick {r.apply_tick}: effective_loaded_chunks={r.effective_loaded_chunks} > {params.max_effective_chunks}"
            )
            break
    for r in rows:
        if r.tick_ms > params.max_tick_spike_ms:
            res.fails.append(f"{name} tick {r.apply_tick}: tick_ms={r.tick_ms:.2f} > {params.max_tick_spike_ms:.1f}")
            break


def _finalize_result(res: ScenarioResult) -> ScenarioResult:
    if res.fails:
        res.verdict = "FAIL"
    elif res.inconclusives:
        res.verdict = "INCONCLUSIVE"
    else:
        res.verdict = "PASS"
    return res


def verify_1b_t1(files: list[Path], params: Phase1Params) -> ScenarioResult:
    """1B-T1: Continuous cant across multi-edge grand curve + turnout zero-cant & speed limit + 1-hop recalc (>= 3 runs)."""
    res = ScenarioResult("1B-T1", "PASS", runs_found=len(files))
    if len(files) < 3:
        res.inconclusives.append(f"need >= 3 runs for 1B-T1, found {len(files)}")
        return _finalize_result(res)

    max_boundary_jump = 0.0
    boundary_crossings = 0
    turnout_ticks = 0
    max_turnout_cant = 0.0
    max_turnout_speed = 0.0
    max_one_hop = 0

    for path in files:
        rows, errs = load_stage1b_csv(path)
        res.fails.extend(errs)
        _check_stage1b_common(path.name, rows, params, res)
        if not rows:
            continue

        canted_ticks = 0
        run_crossings = 0
        run_turnout_ticks = 0
        for r in rows:
            max_one_hop = max(max_one_hop, r.one_hop_recalc_count)
            if abs(r.cant_rad) > 0.05:
                canted_ticks += 1
            if r.edge_boundary_crossed and abs(r.cant_rad) > 0.02:
                run_crossings += 1
                boundary_crossings += 1
                max_boundary_jump = max(max_boundary_jump, r.boundary_cant_jump_rad)
                if r.boundary_cant_jump_rad > MAX_BOUNDARY_CANT_JUMP_RAD:
                    res.fails.append(
                        f"{path.name} tick {r.apply_tick}: curve boundary cant discontinuity "
                        f"jump={r.boundary_cant_jump_rad:.5f} rad > {MAX_BOUNDARY_CANT_JUMP_RAD:.3f} rad"
                    )
            if r.on_turnout_zone or r.on_intersection:
                run_turnout_ticks += 1
                turnout_ticks += 1
                max_turnout_cant = max(max_turnout_cant, abs(r.cant_rad))
                max_turnout_speed = max(max_turnout_speed, r.speed_bps)
                if abs(r.cant_rad) > TURNOUT_CANT_ZERO_EPS_RAD:
                    res.fails.append(
                        f"{path.name} tick {r.apply_tick}: non-zero cant {r.cant_rad:.5f} rad on turnout/intersection"
                    )
                if r.turnout_speed_limit_bps >= 900.0:
                    res.fails.append(f"{path.name} tick {r.apply_tick}: turnout speed limit not enforced")
                elif r.speed_bps > r.turnout_speed_limit_bps + TURNOUT_SPEED_TOLERANCE_BPS:
                    res.fails.append(
                        f"{path.name} tick {r.apply_tick}: turnout speed violation "
                        f"{r.speed_bps:.2f} > {r.turnout_speed_limit_bps:.2f} + {TURNOUT_SPEED_TOLERANCE_BPS}"
                    )
        if canted_ticks == 0:
            res.inconclusives.append(f"{path.name}: no canted curve ticks observed")
        if run_crossings == 0:
            res.inconclusives.append(f"{path.name}: no canted curve edge-boundary crossings observed")
        if run_turnout_ticks == 0:
            res.inconclusives.append(f"{path.name}: no turnout/intersection ticks observed")

    if max_one_hop <= 0:
        res.fails.append("1-hop recalculation count never incremented (one_hop_recalc_count == 0)")

    res.metrics = {
        "runs": len(files),
        "canted_boundary_crossings": boundary_crossings,
        "max_boundary_cant_jump_rad": round(max_boundary_jump, 6),
        "turnout_ticks": turnout_ticks,
        "max_turnout_cant_rad": round(max_turnout_cant, 6),
        "max_turnout_speed_bps": round(max_turnout_speed, 3),
        "one_hop_recalc_count": max_one_hop,
    }
    return _finalize_result(res)


def verify_1b_t2(long_files: list[Path], short_files: list[Path], params: Phase1Params) -> ScenarioResult:
    """1B-T2: Roll-rate speed limit comparison (long L_t vs short L_t, >= 3 runs each)."""
    res = ScenarioResult("1B-T2", "PASS", runs_found=len(long_files) + len(short_files))
    if len(long_files) < 3 or len(short_files) < 3:
        res.inconclusives.append(
            f"need >= 3 long-L_t runs and >= 3 short-L_t runs for 1B-T2 (found long={len(long_files)}, short={len(short_files)})"
        )
        return _finalize_result(res)

    def analyze_group(files: list[Path], label: str) -> tuple[list[float], list[float], list[float]]:
        lts: list[float] = []
        roll_lims: list[float] = []
        peak_curve_speeds: list[float] = []
        for path in files:
            rows, errs = load_stage1b_csv(path)
            res.fails.extend(errs)
            _check_stage1b_common(path.name, rows, params, res)
            if not rows:
                continue
            trans_rows = [r for r in rows if abs(r.cant_slope_rad_per_b) > 1e-4 and r.roll_rate_speed_limit_bps < 900.0]
            if not trans_rows:
                res.inconclusives.append(f"{path.name} ({label}): no roll-rate transition ticks observed")
                continue
            lts.append(statistics.mean(r.transition_length_b for r in trans_rows))
            min_lim = min(r.roll_rate_speed_limit_bps for r in trans_rows)
            roll_lims.append(min_lim)
            peak_v = max(r.speed_bps for r in trans_rows)
            peak_curve_speeds.append(peak_v)
            for r in trans_rows:
                if r.speed_bps > r.roll_rate_speed_limit_bps + ROLL_RATE_SPEED_TOLERANCE_BPS:
                    res.fails.append(
                        f"{path.name} tick {r.apply_tick}: speed {r.speed_bps:.2f} exceeded roll-rate limit "
                        f"{r.roll_rate_speed_limit_bps:.2f} (+{ROLL_RATE_SPEED_TOLERANCE_BPS})"
                    )
                    break
        return lts, roll_lims, peak_curve_speeds

    long_lt, long_lim, long_v = analyze_group(long_files, "long")
    short_lt, short_lim, short_v = analyze_group(short_files, "short")

    if long_lt and short_lt and long_lim and short_lim:
        mean_long_lt = statistics.mean(long_lt)
        mean_short_lt = statistics.mean(short_lt)
        mean_long_lim = statistics.mean(long_lim)
        mean_short_lim = statistics.mean(short_lim)
        mean_long_v = statistics.mean(long_v)
        mean_short_v = statistics.mean(short_v)

        if mean_short_lt >= mean_long_lt:
            res.fails.append(f"short L_t ({mean_short_lt:.2f}) is not shorter than long L_t ({mean_long_lt:.2f})")
        if mean_short_lim >= mean_long_lim * 0.85:
            res.fails.append(
                f"short L_t roll-rate speed limit ({mean_short_lim:.2f}) did not drop meaningfully below long L_t ({mean_long_lim:.2f})"
            )
        if mean_short_v >= mean_long_v:
            res.fails.append(
                f"short L_t transition speed ({mean_short_v:.2f}) did not drop below long L_t ({mean_long_v:.2f})"
            )

        res.metrics = {
            "long_runs": len(long_files),
            "short_runs": len(short_files),
            "mean_long_lt_b": round(mean_long_lt, 2),
            "mean_short_lt_b": round(mean_short_lt, 2),
            "mean_long_roll_limit_bps": round(mean_long_lim, 3),
            "mean_short_roll_limit_bps": round(mean_short_lim, 3),
            "mean_long_peak_trans_speed_bps": round(mean_long_v, 3),
            "mean_short_peak_trans_speed_bps": round(mean_short_v, 3),
        }
    return _finalize_result(res)


def verify_1b_t3(
    std_files: list[Path],
    passive_files: list[Path],
    active_files: list[Path],
    hunting_files: list[Path],
    params: Phase1Params,
) -> ScenarioResult:
    """1B-T3: Standard vs Passive vs Active Lookahead tilting bogey curve limits + lag + >56 b/s hunting ceiling."""
    total_runs = len(std_files) + len(passive_files) + len(active_files) + len(hunting_files)
    res = ScenarioResult("1B-T3", "PASS", runs_found=total_runs)
    if len(std_files) < 3 or len(passive_files) < 3 or len(active_files) < 3 or len(hunting_files) < 3:
        res.inconclusives.append(
            f"need >= 3 runs each for std/passive/active/hunting "
            f"(found std={len(std_files)}, passive={len(passive_files)}, active={len(active_files)}, hunting={len(hunting_files)})"
        )
        return _finalize_result(res)

    def analyze_curve_tier(files: list[Path], expected_tier: str) -> tuple[list[float], list[float], list[float], list[float]]:
        curve_lims: list[float] = []
        lags: list[float] = []
        comforts: list[float] = []
        derail_factors: list[float] = []
        for path in files:
            rows, errs = load_stage1b_csv(path)
            res.fails.extend(errs)
            _check_stage1b_common(path.name, rows, params, res)
            if not rows:
                continue
            curve_rows = [r for r in rows if abs(r.signed_curvature) > 1e-3 and r.curve_speed_limit_bps < 900.0]
            if not curve_rows:
                res.inconclusives.append(f"{path.name}: no curved-track rows observed")
                continue
            if any(r.bogey_tier != expected_tier for r in curve_rows):
                res.fails.append(f"{path.name}: unexpected bogey_tier (expected {expected_tier})")
            curve_lims.append(min(r.curve_speed_limit_bps for r in curve_rows))
            lags.append(statistics.mean(r.tilt_lag_rad for r in curve_rows))
            comforts.append(statistics.mean(abs(r.comfort_lat_accel) for r in curve_rows))
            derail_factors.append(curve_rows[0].derail_tilt_factor)
            if expected_tier != "standard":
                if abs(curve_rows[0].comfort_tilt_factor - curve_rows[0].derail_tilt_factor) < 0.05:
                    res.fails.append(f"{path.name}: comfortTiltFactor and derailTiltFactor are not separated")
        return curve_lims, lags, comforts, derail_factors

    std_lim, _, std_comf, std_df = analyze_curve_tier(std_files, "standard")
    pas_lim, pas_lag, pas_comf, pas_df = analyze_curve_tier(passive_files, "passive_tilting")
    act_lim, act_lag, act_comf, act_df = analyze_curve_tier(active_files, "active_tilting")

    hunting_warn_ticks = 0
    max_hunting_amp = 0.0
    max_hunting_speed = 0.0
    for path in hunting_files:
        rows, errs = load_stage1b_csv(path)
        res.fails.extend(errs)
        _check_stage1b_common(path.name, rows, params, res)
        if not rows:
            continue
        run_hunt = [r for r in rows if r.hunting_warning]
        hunting_warn_ticks += len(run_hunt)
        if not run_hunt:
            res.fails.append(f"{path.name}: tilting bogey hunting_warning never activated above {HUNTING_THRESHOLD_BPS} b/s")
            continue
        for r in run_hunt:
            max_hunting_amp = max(max_hunting_amp, r.hunting_amplitude_rad)
            max_hunting_speed = max(max_hunting_speed, r.speed_bps)
            if r.hunting_amplitude_rad <= 0.0:
                res.fails.append(f"{path.name} tick {r.apply_tick}: hunting_warning=true but hunting_amplitude_rad<=0")
                break
            if r.hunting_speed_cap_bps > HUNTING_THRESHOLD_BPS + 2.0:
                res.fails.append(
                    f"{path.name} tick {r.apply_tick}: hunting_speed_cap_bps={r.hunting_speed_cap_bps:.2f} too high"
                )
                break
        peak_v = max(r.speed_bps for r in rows)
        if peak_v > HUNTING_THRESHOLD_BPS + 4.0:
            res.fails.append(f"{path.name}: tilting bogey speed {peak_v:.2f} escaped hunting ceiling ({HUNTING_THRESHOLD_BPS + 4.0:.1f})")

    if std_lim and pas_lim and act_lim:
        m_std = statistics.mean(std_lim)
        m_pas = statistics.mean(pas_lim)
        m_act = statistics.mean(act_lim)
        m_pas_lag = statistics.mean(pas_lag)
        m_act_lag = statistics.mean(act_lag)

        if not (m_std < m_pas < m_act):
            res.fails.append(
                f"curve speed limit did not increase monotonically (std={m_std:.2f}, passive={m_pas:.2f}, active={m_act:.2f})"
            )
        if not (m_act_lag < m_pas_lag):
            res.fails.append(
                f"active lookahead tilt lag ({m_act_lag:.5f} rad) did not improve over passive ({m_pas_lag:.5f} rad)"
            )
        res.metrics = {
            "std_curve_limit_bps": round(m_std, 3),
            "passive_curve_limit_bps": round(m_pas, 3),
            "active_curve_limit_bps": round(m_act, 3),
            "passive_mean_tilt_lag_rad": round(m_pas_lag, 5),
            "active_mean_tilt_lag_rad": round(m_act_lag, 5),
            "passive_derail_factor": round(statistics.mean(pas_df), 3),
            "active_derail_factor": round(statistics.mean(act_df), 3),
            "hunting_warning_ticks": hunting_warn_ticks,
            "max_hunting_amplitude_rad": round(max_hunting_amp, 5),
            "max_hunting_speed_bps": round(max_hunting_speed, 3),
        }
    return _finalize_result(res)


def verify_stage1b(
    log_dir: Path,
    params: Phase1Params,
    server_log: Path | None = None,
) -> tuple[str, list[ScenarioResult]]:
    csv_files = sorted(log_dir.glob("*.csv")) if log_dir.exists() else []

    def match(prefix: str) -> list[Path]:
        return [p for p in csv_files if p.name.lower().startswith(prefix)]

    results: list[ScenarioResult] = [
        verify_1b_t1(match("1b_t1_"), params),
        verify_1b_t2(match("1b_t2_long_"), match("1b_t2_short_"), params),
        verify_1b_t3(
            match("1b_t3_std_"),
            match("1b_t3_passive_"),
            match("1b_t3_active_"),
            match("1b_t3_hunting_"),
            params,
        ),
    ]
    if server_log is not None:
        results.append(evaluate_server_log(server_log))

    verdicts = {r.verdict for r in results}
    if "FAIL" in verdicts:
        overall = "FAIL"
    elif "INCONCLUSIVE" in verdicts:
        overall = "INCONCLUSIVE"
    else:
        overall = "PASS"
    return overall, results


def _write_dummy_1b_csv(path: Path, rows: list[dict[str, Any]]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=EXPECTED_STAGE1B_COLUMNS)
        writer.writeheader()
        for r in rows:
            writer.writerow(r)


def _base_1b_row(tick: int, **overrides: Any) -> dict[str, Any]:
    row: dict[str, Any] = {
        "obs_tick": tick,
        "apply_tick": tick + 1,
        "cmd_id": tick + 10,
        "cmd_gen": 1,
        "cmd_status": "OK",
        "consist_cars": 6,
        "speed_bps": 40.0,
        "tip_s": 100.0 + tick * 2.0,
        "permit_end_s": 600.0,
        "d_ready": 500.0 - tick * 2.0,
        "env_v": 75.0,
        "effective_speed_limit_bps": 48.0,
        "speed_limit_reason": "curve",
        "applied_traction": 1.0,
        "applied_brake": 0.0,
        "effective_decel_bps2": 0.0,
        "bogey_tier": "high_speed",
        "on_high_speed_slab": "true",
        "signed_curvature": 0.016667,
        "effective_radius_b": 60.0,
        "cant_rad": 0.174533,
        "cant_slope_rad_per_b": 0.0,
        "transition_length_b": 32.0,
        "boundary_cant_jump_rad": 0.0,
        "edge_boundary_crossed": "false",
        "on_turnout_zone": "false",
        "on_intersection": "false",
        "turnout_speed_limit_bps": 9999.0,
        "roll_rate_speed_limit_bps": 61.1,
        "curve_speed_limit_bps": 48.6,
        "tilt_target_rad": 0.0,
        "tilt_actual_rad": 0.0,
        "tilt_lag_rad": 0.0,
        "comfort_lat_accel": 0.9,
        "derail_tilt_factor": 0.0,
        "comfort_tilt_factor": 0.0,
        "hunting_warning": "false",
        "hunting_amplitude_rad": 0.0,
        "hunting_speed_cap_bps": 9999.0,
        "one_hop_recalc_count": 3,
        "effective_loaded_chunks": 1750,
        "tick_ms": 4.2,
        "bench_tag": "cruise",
    }
    row.update(overrides)
    return row


def _build_valid_1b_t1_rows() -> list[dict[str, Any]]:
    rows = []
    for t in range(1, 21):
        if t == 10:
            rows.append(_base_1b_row(t, edge_boundary_crossed="true", boundary_cant_jump_rad=0.0005))
        elif t >= 15:
            rows.append(
                _base_1b_row(
                    t,
                    speed_bps=21.2,
                    effective_speed_limit_bps=22.0,
                    speed_limit_reason="turnout",
                    cant_rad=0.0,
                    signed_curvature=0.0,
                    on_turnout_zone="true",
                    turnout_speed_limit_bps=22.0,
                )
            )
        else:
            rows.append(_base_1b_row(t))
    return rows


def _build_valid_1b_t2_rows(long_lt: bool) -> list[dict[str, Any]]:
    lt = 32.0 if long_lt else 8.0
    slope = 0.00818 if long_lt else 0.03272
    roll_lim = 61.1 if long_lt else 15.3
    speed = 46.0 if long_lt else 15.0
    return [
        _base_1b_row(
            t,
            transition_length_b=lt,
            cant_slope_rad_per_b=slope,
            roll_rate_speed_limit_bps=roll_lim,
            effective_speed_limit_bps=min(48.6, roll_lim),
            speed_limit_reason="roll_rate" if not long_lt else "curve",
            speed_bps=speed,
        )
        for t in range(1, 16)
    ]


def _build_valid_1b_t3_curve_rows(tier: str) -> list[dict[str, Any]]:
    cfg = {
        "standard": (25.3, 0.0, 0.0, 0.0, 0.0, 2.0),
        "passive_tilting": (29.5, 0.50, 0.85, 0.045, 0.095, 0.9),
        "active_tilting": (33.1, 0.80, 0.95, 0.008, 0.140, 0.25),
    }[tier]
    c_lim, df, cf, lag, act_tilt, comfort = cfg
    return [
        _base_1b_row(
            t,
            bogey_tier=tier,
            on_high_speed_slab="false",
            signed_curvature=0.03125,
            effective_radius_b=32.0,
            cant_rad=0.0,
            curve_speed_limit_bps=c_lim,
            effective_speed_limit_bps=c_lim,
            speed_bps=c_lim - 0.5,
            derail_tilt_factor=df,
            comfort_tilt_factor=cf,
            tilt_target_rad=act_tilt + lag,
            tilt_actual_rad=act_tilt,
            tilt_lag_rad=lag,
            comfort_lat_accel=comfort,
        )
        for t in range(1, 16)
    ]


def _build_valid_1b_t3_hunting_rows() -> list[dict[str, Any]]:
    rows = []
    for t in range(1, 16):
        hunting = t >= 6
        rows.append(
            _base_1b_row(
                t,
                bogey_tier="passive_tilting",
                on_high_speed_slab="false",
                signed_curvature=0.0,
                effective_radius_b=9999.0,
                cant_rad=0.0,
                speed_bps=56.4 if hunting else 50.0 + t,
                effective_speed_limit_bps=56.5,
                speed_limit_reason="hunting" if hunting else "none",
                hunting_warning="true" if hunting else "false",
                hunting_amplitude_rad=0.015 if hunting else 0.0,
                hunting_speed_cap_bps=56.5,
                derail_tilt_factor=0.50,
                comfort_tilt_factor=0.85,
            )
        )
    return rows


def _populate_clean_stage1b_suite(base_dir: Path) -> Path:
    for i in range(1, 4):
        _write_dummy_1b_csv(base_dir / f"1b_t1_run{i}.csv", _build_valid_1b_t1_rows())
        _write_dummy_1b_csv(base_dir / f"1b_t2_long_run{i}.csv", _build_valid_1b_t2_rows(True))
        _write_dummy_1b_csv(base_dir / f"1b_t2_short_run{i}.csv", _build_valid_1b_t2_rows(False))
        _write_dummy_1b_csv(base_dir / f"1b_t3_std_run{i}.csv", _build_valid_1b_t3_curve_rows("standard"))
        _write_dummy_1b_csv(base_dir / f"1b_t3_passive_run{i}.csv", _build_valid_1b_t3_curve_rows("passive_tilting"))
        _write_dummy_1b_csv(base_dir / f"1b_t3_active_run{i}.csv", _build_valid_1b_t3_curve_rows("active_tilting"))
        _write_dummy_1b_csv(base_dir / f"1b_t3_hunting_run{i}.csv", _build_valid_1b_t3_hunting_rows())
    srv_log = base_dir / "latest.log"
    srv_log.write_text("[22:10:00] [Server thread/INFO]: [Phase1B] All Stage 1B tests completed cleanly.\n", encoding="utf-8")
    return srv_log


def run_self_test() -> int:
    params = Phase1Params()
    failures: list[str] = []
    checks_passed = 0

    def assert_case(
        label: str,
        expected_verdict: str,
        actual_verdict: str,
        results: list[ScenarioResult],
        expected_failed_scenario: str | None = None,
    ) -> None:
        nonlocal checks_passed
        failed_scenarios = [r.scenario for r in results if r.verdict == "FAIL"]
        scenario_ok = (
            expected_failed_scenario is None
            or failed_scenarios == [expected_failed_scenario]
        )
        if actual_verdict == expected_verdict and scenario_ok:
            checks_passed += 1
            print(f"  [OK] {label}: verdict={actual_verdict}" + (f" ({expected_failed_scenario})" if expected_failed_scenario else ""))
        else:
            details = "; ".join(f"{r.scenario}:{r.verdict}({r.fails + r.inconclusives})" for r in results if r.verdict != "PASS")
            msg = f"  [NG] {label}: expected={expected_verdict}({expected_failed_scenario}), got={actual_verdict}({failed_scenarios}) [{details}]"
            print(msg)
            failures.append(msg)

    print("Running verify_phase1.py Stage 1A self-test suite...")

    # Case 1: Full clean Stage 1A suite -> PASS
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        srv = _populate_clean_stage1a_suite(d)
        verdict, res = verify_stage1a(d, params, server_log=srv)
        assert_case("clean_full_stage1a_suite", "PASS", verdict, res)

    # Case 2: 1A-T1 bridging_detected=true -> FAIL
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        srv = _populate_clean_stage1a_suite(d)
        bad = _build_valid_1a_t1_rows()
        bad[7]["bridging_detected"] = "true"
        _write_dummy_csv(d / "1a_t1_run1.csv", bad)
        verdict, res = verify_stage1a(d, params, server_log=srv)
        assert_case("fault_1a_t1_bridging_flag", "FAIL", verdict, res, "1A-T1")

    # Case 3: 1A-T1 structural closed-tie bridge (even if bridging_detected=false) -> FAIL
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        srv = _populate_clean_stage1a_suite(d)
        bad = _build_valid_1a_t1_rows()
        bad[8]["tie_breaker_closed"] = "true"  # P1=F2, P2=F1 simultaneously connected with tie closed!
        _write_dummy_csv(d / "1a_t1_run2.csv", bad)
        verdict, res = verify_stage1a(d, params, server_log=srv)
        assert_case("fault_1a_t1_structural_closed_tie_bridge", "FAIL", verdict, res, "1A-T1")

    # Case 4: Stale generation accepted -> FAIL
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        srv = _populate_clean_stage1a_suite(d)
        bad = _build_valid_1a_t1_rows()
        bad[2]["result_gen"] = 1
        bad[2]["circuit_gen"] = 2
        bad[2]["result_valid"] = "true"
        _write_dummy_csv(d / "1a_t1_run3.csv", bad)
        verdict, res = verify_stage1a(d, params, server_log=srv)
        assert_case("fault_stale_gen_accepted", "FAIL", verdict, res, "1A-T1")

    # Case 5: TTL expired accepted -> FAIL
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        srv = _populate_clean_stage1a_suite(d)
        bad = _build_valid_1a_t1_rows()
        bad[2]["result_age_ticks"] = 3
        bad[2]["result_valid"] = "true"
        _write_dummy_csv(d / "1a_t1_run4.csv", bad)
        verdict, res = verify_stage1a(d, params, server_log=srv)
        assert_case("fault_ttl_expired_accepted", "FAIL", verdict, res, "1A-T1")

    # Case 6: Main thread wait exceeded -> FAIL
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        srv = _populate_clean_stage1a_suite(d)
        bad = _build_valid_1a_t1_rows()
        bad[3]["main_thread_wait_ns"] = 750_000
        _write_dummy_csv(d / "1a_t1_run5.csv", bad)
        verdict, res = verify_stage1a(d, params, server_log=srv)
        assert_case("fault_main_thread_wait_exceeded", "FAIL", verdict, res, "1A-T1")

    # Case 7: 1A-T2 control link dropped on HV breaker open -> FAIL
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        srv = _populate_clean_stage1a_suite(d)
        bad = _build_valid_1a_t2_rows()
        bad[6]["control_link_active"] = "false"
        _write_dummy_csv(d / "1a_t2_run1.csv", bad)
        verdict, res = verify_stage1a(d, params, server_log=srv)
        assert_case("fault_1a_t2_control_link_dropped", "FAIL", verdict, res, "1A-T2")

    # Case 8: 1A-T3 sticky permit revoked -> FAIL
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        srv = _populate_clean_stage1a_suite(d)
        bad = _build_valid_1a_t3_rows()
        bad[5]["sticky_permit_revoked"] = 1
        _write_dummy_csv(d / "1a_t3_run1.csv", bad)
        verdict, res = verify_stage1a(d, params, server_log=srv)
        assert_case("fault_1a_t3_sticky_permit_revoked", "FAIL", verdict, res, "1A-T3")

    # Case 9: 1A-T4 copper catenary overcurrent (>= 199.8 A) -> FAIL
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        srv = _populate_clean_stage1a_suite(d)
        bad = _build_valid_1a_t4_rows()
        bad[4]["max_panto_current_a"] = 204.2
        _write_dummy_csv(d / "1a_t4_run1.csv", bad)
        verdict, res = verify_stage1a(d, params, server_log=srv)
        assert_case("fault_1a_t4_copper_overcurrent", "FAIL", verdict, res, "1A-T4")

    # Case 10: 1A-REG permit overrun -> FAIL
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        srv = _populate_clean_stage1a_suite(d)
        bad = _build_valid_1a_reg_rows()
        bad[15]["tip_s"] = 505.5
        _write_dummy_csv(d / "1a_reg_run1.csv", bad)
        verdict, res = verify_stage1a(d, params, server_log=srv)
        assert_case("fault_1a_reg_permit_overrun", "FAIL", verdict, res, "1A-REG")

    # Case 11: 1A-REG lost 6-car Tier 1 after stop -> FAIL
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        srv = _populate_clean_stage1a_suite(d)
        bad = _build_valid_1a_reg_rows()
        bad[-1]["all_cars_tier1_covered"] = "false"
        _write_dummy_csv(d / "1a_reg_run2.csv", bad)
        verdict, res = verify_stage1a(d, params, server_log=srv)
        assert_case("fault_1a_reg_post_stop_tier1_loss", "FAIL", verdict, res, "1A-REG")

    # Case 12: Server log watchdog / exception -> FAIL
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        srv = _populate_clean_stage1a_suite(d)
        srv.write_text("[22:01:00] [Server Watchdog/FATAL]: A single server tick took 60.00 seconds\n", encoding="utf-8")
        verdict, res = verify_stage1a(d, params, server_log=srv)
        assert_case("fault_server_log_watchdog", "FAIL", verdict, res, "SERVER-LOG")

    print("Running verify_phase1.py Stage 1B self-test suite...")

    # Case 13: Full clean Stage 1B suite -> PASS
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        srv = _populate_clean_stage1b_suite(d)
        verdict, res = verify_stage1b(d, params, server_log=srv)
        assert_case("clean_full_stage1b_suite", "PASS", verdict, res)

    # Case 14: 1B-T1 curve boundary cant jump (0-deg reset / step) -> FAIL
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        srv = _populate_clean_stage1b_suite(d)
        bad = _build_valid_1b_t1_rows()
        bad[9]["boundary_cant_jump_rad"] = 0.1745
        _write_dummy_1b_csv(d / "1b_t1_run1.csv", bad)
        verdict, res = verify_stage1b(d, params, server_log=srv)
        assert_case("fault_1b_t1_boundary_cant_jump", "FAIL", verdict, res, "1B-T1")

    # Case 15: 1B-T1 non-zero cant on turnout -> FAIL
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        srv = _populate_clean_stage1b_suite(d)
        bad = _build_valid_1b_t1_rows()
        bad[16]["cant_rad"] = 0.08
        _write_dummy_1b_csv(d / "1b_t1_run2.csv", bad)
        verdict, res = verify_stage1b(d, params, server_log=srv)
        assert_case("fault_1b_t1_turnout_nonzero_cant", "FAIL", verdict, res, "1B-T1")

    # Case 16: 1B-T1 turnout speed violation -> FAIL
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        srv = _populate_clean_stage1b_suite(d)
        bad = _build_valid_1b_t1_rows()
        bad[16]["speed_bps"] = 35.0
        _write_dummy_1b_csv(d / "1b_t1_run3.csv", bad)
        verdict, res = verify_stage1b(d, params, server_log=srv)
        assert_case("fault_1b_t1_turnout_speed_violation", "FAIL", verdict, res, "1B-T1")

    # Case 17: 1B-T2 short L_t speed exceeded roll-rate limit -> FAIL
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        srv = _populate_clean_stage1b_suite(d)
        bad = _build_valid_1b_t2_rows(False)
        bad[5]["speed_bps"] = 40.0
        _write_dummy_1b_csv(d / "1b_t2_short_run1.csv", bad)
        verdict, res = verify_stage1b(d, params, server_log=srv)
        assert_case("fault_1b_t2_roll_rate_exceeded", "FAIL", verdict, res, "1B-T2")

    # Case 18: 1B-T3 active tilting did not beat passive lag -> FAIL
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        srv = _populate_clean_stage1b_suite(d)
        for i in range(1, 4):
            bad = _build_valid_1b_t3_curve_rows("active_tilting")
            for r in bad:
                r["tilt_lag_rad"] = 0.06
            _write_dummy_1b_csv(d / f"1b_t3_active_run{i}.csv", bad)
        verdict, res = verify_stage1b(d, params, server_log=srv)
        assert_case("fault_1b_t3_active_lag_not_improved", "FAIL", verdict, res, "1B-T3")

    # Case 19: 1B-T3 tilting hunting warning never triggered -> FAIL
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        srv = _populate_clean_stage1b_suite(d)
        bad = _build_valid_1b_t3_hunting_rows()
        for r in bad:
            r["hunting_warning"] = "false"
        _write_dummy_1b_csv(d / "1b_t3_hunting_run1.csv", bad)
        verdict, res = verify_stage1b(d, params, server_log=srv)
        assert_case("fault_1b_t3_hunting_missing", "FAIL", verdict, res, "1B-T3")

    # Case 20: 1B-T3 speed escaped tilting hunting cap -> FAIL
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        srv = _populate_clean_stage1b_suite(d)
        bad = _build_valid_1b_t3_hunting_rows()
        bad[8]["speed_bps"] = 68.0
        _write_dummy_1b_csv(d / "1b_t3_hunting_run2.csv", bad)
        verdict, res = verify_stage1b(d, params, server_log=srv)
        assert_case("fault_1b_t3_hunting_cap_escaped", "FAIL", verdict, res, "1B-T3")

    total = checks_passed + len(failures)
    print(f"Self-test summary: {checks_passed}/{total} PASSED")
    return 0 if not failures else 1


def main() -> int:
    parser = argparse.ArgumentParser(description="Create : Bullet Train Phase 1 (Stage 1A / 1B) Automated Log Verifier")
    parser.add_argument("--stage", choices=("1a", "1b", "all"), default="1a", help="Verification stage (default: 1a)")
    parser.add_argument(
        "--log-dir",
        type=Path,
        default=None,
        help="Directory containing Stage 1A/1B CSV logs (defaults to run/logs/bullet_train/phase1a or phase1b)",
    )
    parser.add_argument(
        "--log-dir-1b",
        type=Path,
        default=Path("run/logs/bullet_train/phase1b"),
        help="Stage 1B CSV log directory when --stage all is used",
    )
    parser.add_argument(
        "--server-log",
        type=Path,
        default=None,
        help="Optional path to Dedicated Server latest.log for exception/watchdog scanning",
    )
    parser.add_argument("--config-0a", type=Path, default=Path("run/config/bullet_train-phase0a.toml"))
    parser.add_argument("--config-0b", type=Path, default=Path("run/config/bullet_train-phase0b.toml"))
    parser.add_argument("--config-1", type=Path, default=Path("run/config/bullet_train-phase1.toml"))
    parser.add_argument("--b-min", type=float, default=None)
    parser.add_argument("--max-age", type=int, default=None)
    parser.add_argument("--max-chunks", type=int, default=None)
    parser.add_argument("--max-main-wait-ns", type=int, default=DEFAULT_MAX_MAIN_WAIT_NS)
    parser.add_argument("--max-tick-spike-ms", type=float, default=DEFAULT_MAX_TICK_SPIKE_MS)
    parser.add_argument("--min-consist-cars", type=int, default=6)
    parser.add_argument("--json", action="store_true", help="Emit structured JSON report")
    parser.add_argument("--self-test", action="store_true", help="Run built-in dummy CSV unit test suite")
    args = parser.parse_args()

    if args.self_test:
        return run_self_test()

    params = load_params(args.config_0a, args.config_0b, args.config_1, args)
    if args.stage == "1a":
        log_dir = args.log_dir if args.log_dir is not None else Path("run/logs/bullet_train/phase1a")
        overall, results = verify_stage1a(log_dir, params, server_log=args.server_log)
    elif args.stage == "1b":
        log_dir = args.log_dir if args.log_dir is not None else Path("run/logs/bullet_train/phase1b")
        overall, results = verify_stage1b(log_dir, params, server_log=args.server_log)
    else:
        log_dir_1a = args.log_dir if args.log_dir is not None else Path("run/logs/bullet_train/phase1a")
        log_dir_1b = args.log_dir_1b
        log_dir = log_dir_1a
        v1a, r1a = verify_stage1a(log_dir_1a, params, server_log=None)
        v1b, r1b = verify_stage1b(log_dir_1b, params, server_log=args.server_log)
        results = r1a + r1b
        verdicts = {v1a, v1b}
        overall = "FAIL" if "FAIL" in verdicts else ("INCONCLUSIVE" if "INCONCLUSIVE" in verdicts else "PASS")

    if args.json:
        payload = {
            "stage": args.stage,
            "overall": overall,
            "results": [
                {
                    "scenario": r.scenario,
                    "verdict": r.verdict,
                    "runs_found": r.runs_found,
                    "fails": r.fails,
                    "inconclusives": r.inconclusives,
                    "metrics": r.metrics,
                }
                for r in results
            ],
        }
        print(json.dumps(payload, indent=2, ensure_ascii=False))
    else:
        print(f"=== Create : Bullet Train Phase 1 (Stage {args.stage.upper()}) Verification ===")
        print(f"Log dir : {log_dir.resolve()}")
        print(f"Overall : {overall}")
        for r in results:
            print(f"\n[{r.verdict}] {r.scenario} (runs={r.runs_found})")
            if r.metrics:
                for k, v in r.metrics.items():
                    print(f"  {k}: {v}")
            for f in r.fails:
                print(f"  FAIL: {f}")
            for inc in r.inconclusives:
                print(f"  INCONCLUSIVE: {inc}")

    return {"PASS": 0, "FAIL": 1, "INCONCLUSIVE": 2}[overall]


if __name__ == "__main__":
    sys.exit(main())
