#!/usr/bin/env python3
"""
Phase 0B Automated Log Verifier for Create : Bullet Train (`bullet_train`).

Validates 31-column CSV telemetry logs produced by Phase0bTelemetryLogger under
`run/logs/bullet_train/phase0b/<test_id>_run<N>.csv` against all quantitative
PASS / FAIL / INCONCLUSIVE criteria defined in `docs/phase-b-instructions.md`
plus all independent-review carry-over requirements.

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

EXPECTED_COLUMNS = [
    "obs_tick",
    "cmd_gen",
    "circuit_gen",
    "result_gen",
    "result_age_ticks",
    "result_valid",
    "feeder_id",
    "panto_connected",
    "bridging_detected",
    "main_thread_wait_ns",
    "solver_latency_ticks",
    "wire_voltage_v",
    "drawn_current_a",
    "regen_injected_w",
    "regen_accepted_w",
    "speed_bps",
    "tip_s",
    "permit_end_s",
    "applied_traction",
    "applied_brake",
    "effective_decel_bps2",
    "effective_loaded_chunks",
    "baseline_loaded_chunks",
    "hsr_added_chunks",
    "tier1_effective_chunks",
    "tier2_effective_chunks",
    "cee_solve_ms",
    "tick_ms",
    "drawn_power_w",
    "panto_state",
    "bench_tag",
]

VALID_PANTO_STATES = {"DISCONNECTED", "SWITCHING_BREAK", "CONNECTING", "ENERGIZED"}
EPS = 1e-4
COPPER_CATENARY_BREAK_CURRENT_A = 199.8
DEFAULT_MAX_MAIN_WAIT_NS = 500_000  # 0.5 ms hard ceiling for non-blocking AtomicReference read
DEFAULT_MAX_TICK_SPIKE_MS = 250.0


@dataclass(frozen=True)
class Phase0bParams:
    b_min: float = 6.0
    stop_speed_threshold_bps: float = 0.05
    max_result_age_ticks: int = 2
    min_operating_voltage_v: float = 1500.0
    max_operating_voltage_v: float = 20000.0
    universal_drag: float = 0.09
    max_main_wait_ns: int = DEFAULT_MAX_MAIN_WAIT_NS
    max_tick_spike_ms: float = DEFAULT_MAX_TICK_SPIKE_MS
    t4_min_ticks: int = 1000


@dataclass(frozen=True)
class Phase0bRow:
    obs_tick: int
    cmd_gen: int
    circuit_gen: int
    result_gen: int
    result_age_ticks: int
    result_valid: bool
    feeder_id: str
    panto_connected: bool
    bridging_detected: bool
    main_thread_wait_ns: int
    solver_latency_ticks: int
    wire_voltage_v: float
    drawn_current_a: float
    regen_injected_w: float
    regen_accepted_w: float
    speed_bps: float
    tip_s: float
    permit_end_s: float
    applied_traction: float
    applied_brake: float
    effective_decel_bps2: float
    effective_loaded_chunks: int
    baseline_loaded_chunks: int
    hsr_added_chunks: int
    tier1_effective_chunks: int
    tier2_effective_chunks: int
    cee_solve_ms: float
    tick_ms: float
    drawn_power_w: float
    panto_state: str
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
    args: argparse.Namespace,
) -> Phase0bParams:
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

    def pick_float(cli_val: float | None, src: dict[str, Any], key: str, default: float) -> float:
        if cli_val is not None:
            return float(cli_val)
        return float(src[key]) if key in src else default

    def pick_int(cli_val: int | None, src: dict[str, Any], key: str, default: int) -> int:
        if cli_val is not None:
            return int(cli_val)
        return int(src[key]) if key in src else default

    return Phase0bParams(
        b_min=pick_float(args.b_min, data_0a, "b_min", 6.0),
        stop_speed_threshold_bps=pick_float(None, data_0a, "stop_speed_threshold_bps", 0.05),
        max_result_age_ticks=pick_int(args.max_age, data_0b, "max_result_age_ticks", 2),
        min_operating_voltage_v=pick_float(None, data_0b, "min_operating_voltage_v", 1500.0),
        max_operating_voltage_v=pick_float(None, data_0b, "max_operating_voltage_v", 20000.0),
        universal_drag=pick_float(None, data_0b, "universal_drag_coeff", 0.09),
        max_main_wait_ns=int(args.max_main_wait_ns),
        max_tick_spike_ms=float(args.max_tick_spike_ms),
        t4_min_ticks=int(args.t4_min_ticks),
    )


def parse_csv(path: Path) -> tuple[list[Phase0bRow], list[str]]:
    errors: list[str] = []
    rows: list[Phase0bRow] = []
    with path.open("r", encoding="utf-8", newline="") as fh:
        reader = csv.reader(fh)
        header = next(reader, None)
        if header is None:
            return [], [f"{path.name}: empty CSV file"]
        cleaned_header = [c.strip() for c in header]
        if cleaned_header != EXPECTED_COLUMNS:
            return [], [f"{path.name}: unexpected CSV columns ({len(cleaned_header)} cols != {len(EXPECTED_COLUMNS)})"]

        for line_no, raw in enumerate(reader, start=2):
            if not raw or all(not cell.strip() for cell in raw):
                continue
            if len(raw) != len(EXPECTED_COLUMNS):
                errors.append(f"{path.name}:{line_no}: expected {len(EXPECTED_COLUMNS)} columns, got {len(raw)}")
                continue
            try:
                panto_state = raw[29].strip().upper()
                if panto_state not in VALID_PANTO_STATES:
                    errors.append(f"{path.name}:{line_no}: invalid panto_state '{panto_state}'")
                    continue
                row = Phase0bRow(
                    obs_tick=int(raw[0]),
                    cmd_gen=int(raw[1]),
                    circuit_gen=int(raw[2]),
                    result_gen=int(raw[3]),
                    result_age_ticks=int(raw[4]),
                    result_valid=_parse_bool(raw[5]),
                    feeder_id=raw[6].strip(),
                    panto_connected=_parse_bool(raw[7]),
                    bridging_detected=_parse_bool(raw[8]),
                    main_thread_wait_ns=int(raw[9]),
                    solver_latency_ticks=int(raw[10]),
                    wire_voltage_v=float(raw[11]),
                    drawn_current_a=float(raw[12]),
                    regen_injected_w=float(raw[13]),
                    regen_accepted_w=float(raw[14]),
                    speed_bps=float(raw[15]),
                    tip_s=float(raw[16]),
                    permit_end_s=float(raw[17]),
                    applied_traction=float(raw[18]),
                    applied_brake=float(raw[19]),
                    effective_decel_bps2=float(raw[20]),
                    effective_loaded_chunks=int(raw[21]),
                    baseline_loaded_chunks=int(raw[22]),
                    hsr_added_chunks=int(raw[23]),
                    tier1_effective_chunks=int(raw[24]),
                    tier2_effective_chunks=int(raw[25]),
                    cee_solve_ms=float(raw[26]),
                    tick_ms=float(raw[27]),
                    drawn_power_w=float(raw[28]),
                    panto_state=panto_state,
                    bench_tag=raw[30].strip(),
                )
            except ValueError as exc:
                errors.append(f"{path.name}:{line_no}: parse error ({exc})")
                continue

            floats = (
                row.wire_voltage_v,
                row.drawn_current_a,
                row.regen_injected_w,
                row.regen_accepted_w,
                row.speed_bps,
                row.tip_s,
                row.permit_end_s,
                row.applied_traction,
                row.applied_brake,
                row.effective_decel_bps2,
                row.cee_solve_ms,
                row.tick_ms,
                row.drawn_power_w,
            )
            if not all(math.isfinite(v) for v in floats):
                errors.append(f"{path.name}:{line_no}: non-finite numeric value")
                continue
            rows.append(row)

    if not rows and not errors:
        errors.append(f"{path.name}: header only, 0 data rows")
    return rows, errors


def check_common_invariants(
    name: str,
    rows: list[Phase0bRow],
    params: Phase0bParams,
    strict_traction_on_invalid: bool = True,
) -> tuple[list[str], dict[str, int]]:
    fails: list[str] = []
    stats = {
        "main_wait_exceeded": 0,
        "stale_gen_accepted": 0,
        "ttl_expired_accepted": 0,
        "disconnected_valid": 0,
        "invalid_residual_traction": 0,
        "bridging_events": 0,
        "chunk_accounting_errors": 0,
    }
    prev_tick: int | None = None
    for r in rows:
        if prev_tick is not None and r.obs_tick <= prev_tick:
            fails.append(f"{name}: non-increasing obs_tick ({prev_tick} -> {r.obs_tick})")
            break
        prev_tick = r.obs_tick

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
                fails.append(f"{name}: obs_tick={r.obs_tick} bridging_detected=true (feeder={r.feeder_id})")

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
            if not r.panto_connected or r.feeder_id == "NONE":
                stats["disconnected_valid"] += 1
                if stats["disconnected_valid"] <= 3:
                    fails.append(
                        f"{name}: obs_tick={r.obs_tick} result_valid=true while disconnected "
                        f"(panto_connected={r.panto_connected}, feeder={r.feeder_id})"
                    )

        if strict_traction_on_invalid:
            if (not r.result_valid or not r.panto_connected or r.bridging_detected) and r.applied_traction > 1e-6:
                stats["invalid_residual_traction"] += 1
                if stats["invalid_residual_traction"] <= 3:
                    fails.append(
                        f"{name}: obs_tick={r.obs_tick} residual applied_traction={r.applied_traction:.4f} "
                        f"while result_valid={r.result_valid}, panto_connected={r.panto_connected}"
                    )

        if (
            r.effective_loaded_chunks < 0
            or r.baseline_loaded_chunks < 0
            or r.hsr_added_chunks < 0
            or r.tier1_effective_chunks < 0
            or r.tier2_effective_chunks < 0
            or r.hsr_added_chunks > r.effective_loaded_chunks
        ):
            stats["chunk_accounting_errors"] += 1
            if stats["chunk_accounting_errors"] <= 3:
                fails.append(
                    f"{name}: obs_tick={r.obs_tick} invalid chunk breakdown "
                    f"(eff={r.effective_loaded_chunks}, base={r.baseline_loaded_chunks}, "
                    f"hsr_added={r.hsr_added_chunks}, t1={r.tier1_effective_chunks}, t2={r.tier2_effective_chunks})"
                )

    return fails, stats


# -----------------------------------------------------------------------------
# 0B-T1: Single Feeder, Diagonal Section Boundary, Forward & Reverse (10 runs)
# -----------------------------------------------------------------------------

def verify_t1(files: list[Path], params: Phase0bParams) -> ScenarioResult:
    res = ScenarioResult(scenario="0B-T1", verdict="INCONCLUSIVE", runs_found=len(files))
    if not files:
        res.inconclusives.append("No 0B-T1 CSV files found.")
        return res

    mis_energizations = 0
    boundary_dropouts = 0
    main_wait_exceeded = 0
    max_main_wait_ns = 0
    latencies: list[float] = []
    forward_runs = 0
    reverse_runs = 0

    for path in files:
        rows, parse_errs = parse_csv(path)
        res.fails.extend(parse_errs)
        if not rows:
            continue

        low = path.name.lower()
        if any(tok in low for tok in ("rev", "neg", "back")):
            reverse_runs += 1
        elif any(tok in low for tok in ("fwd", "pos")):
            forward_runs += 1

        c_fails, c_stats = check_common_invariants(path.name, rows, params, strict_traction_on_invalid=True)
        res.fails.extend(c_fails)
        main_wait_exceeded += c_stats["main_wait_exceeded"]
        mis_energizations += c_stats["disconnected_valid"] + c_stats["invalid_residual_traction"]

        for r in rows:
            max_main_wait_ns = max(max_main_wait_ns, r.main_thread_wait_ns)
            if r.solver_latency_ticks >= 0:
                latencies.append(float(r.solver_latency_ticks))
            # Check carry-over voltage/current on disconnected ticks
            if not r.panto_connected and (r.wire_voltage_v > 1e-3 or r.drawn_current_a > 1e-3):
                mis_energizations += 1
                res.fails.append(
                    f"{path.name}: obs_tick={r.obs_tick} carry-over energization while disconnected "
                    f"(V={r.wire_voltage_v:.2f} V, I={r.drawn_current_a:.3f} A)"
                )

        # Detect unexpected momentary dropout inside continuous single-feeder energized corridor (Issue #278 check)
        energized_indices = [
            i for i, r in enumerate(rows)
            if r.panto_state == "ENERGIZED" and r.panto_connected and r.result_valid and r.feeder_id != "NONE"
        ]
        if not energized_indices:
            res.inconclusives.append(f"{path.name}: no ENERGIZED ticks observed.")
            continue

        feeders = {rows[i].feeder_id for i in energized_indices}
        if len(feeders) > 1:
            res.fails.append(f"{path.name}: 0B-T1 expects 1 feeder, observed {sorted(feeders)}")

        first_e, last_e = energized_indices[0], energized_indices[-1]
        in_gap = False
        gap_start_tick = -1
        for i in range(first_e, last_e + 1):
            r = rows[i]
            if not r.panto_connected:
                if not in_gap:
                    in_gap = True
                    gap_start_tick = r.obs_tick
            else:
                if in_gap:
                    boundary_dropouts += 1
                    res.fails.append(
                        f"{path.name}: unexpected momentary dropout inside single-feeder corridor "
                        f"at obs_tick={gap_start_tick}..{r.obs_tick - 1} (Issue #278 / boundary miss)"
                    )
                    in_gap = False

    if len(files) < 10:
        res.inconclusives.append(f"0B-T1 requires 10 runs (5 fwd + 5 rev); found {len(files)}.")
    elif (forward_runs > 0 or reverse_runs > 0) and (forward_runs < 5 or reverse_runs < 5):
        res.inconclusives.append(
            f"0B-T1 expects 5 forward + 5 reverse runs; filename tags show fwd={forward_runs}, rev={reverse_runs}."
        )

    res.metrics = {
        "total_runs": len(files),
        "forward_runs": forward_runs,
        "reverse_runs": reverse_runs,
        "mis_energizations": mis_energizations,
        "boundary_dropouts": boundary_dropouts,
        "main_wait_exceeded": main_wait_exceeded,
        "max_main_wait_ns": max_main_wait_ns,
        "solver_latency_mean": round(statistics.fmean(latencies), 3) if latencies else 0.0,
        "solver_latency_p95": round(_percentile(latencies, 95.0), 3) if latencies else 0.0,
        "solver_latency_max": int(max(latencies)) if latencies else 0,
    }
    res.verdict = _finalize_verdict(res)
    return res


# -----------------------------------------------------------------------------
# 0B-T2: Solver Delay / TTL Expiry (5 runs) + Forced Disconnect (5 runs)
# -----------------------------------------------------------------------------

def verify_t2(files: list[Path], params: Phase0bParams) -> ScenarioResult:
    res = ScenarioResult(scenario="0B-T2", verdict="INCONCLUSIVE", runs_found=len(files))
    if not files:
        res.inconclusives.append("No 0B-T2 CSV files found.")
        return res

    stale_or_ttl_accepted = 0
    residual_traction = 0
    missing_fallback_brake = 0
    delay_runs = 0
    disconnect_runs = 0
    brake_only_samples: list[float] = []
    realized_decel_samples: list[float] = []

    for path in files:
        rows, parse_errs = parse_csv(path)
        res.fails.extend(parse_errs)
        if not rows:
            continue

        c_fails, c_stats = check_common_invariants(path.name, rows, params, strict_traction_on_invalid=True)
        res.fails.extend(c_fails)
        stale_or_ttl_accepted += c_stats["stale_gen_accepted"] + c_stats["ttl_expired_accepted"] + c_stats["disconnected_valid"]
        residual_traction += c_stats["invalid_residual_traction"]

        saw_ttl = False
        saw_disconnect = False
        was_energized = False
        prev_connected = False
        prev_gen = rows[0].circuit_gen

        for r in rows:
            if r.result_valid and r.panto_connected:
                was_energized = True

            is_ttl_fault = r.result_age_ticks > params.max_result_age_ticks
            is_disconnect_fault = was_energized and (not r.panto_connected) and (r.panto_state == "DISCONNECTED")

            if is_ttl_fault:
                saw_ttl = True
            if prev_connected and (not r.panto_connected) and r.panto_state == "DISCONNECTED":
                saw_disconnect = True
                # Step 1.5 MUST increment circuit_gen on the exact disconnect tick
                if r.circuit_gen <= prev_gen:
                    res.fails.append(
                        f"{path.name}: obs_tick={r.obs_tick} disconnect did not increment circuit_gen "
                        f"({prev_gen} -> {r.circuit_gen})"
                    )

            if is_ttl_fault or is_disconnect_fault:
                if r.applied_traction > 1e-6:
                    residual_traction += 1
                    res.fails.append(
                        f"{path.name}: obs_tick={r.obs_tick} applied_traction={r.applied_traction:.4f} > 0 during fault"
                    )
                if r.applied_brake < params.b_min - 1e-3:
                    missing_fallback_brake += 1
                    if missing_fallback_brake <= 5:
                        res.fails.append(
                            f"{path.name}: obs_tick={r.obs_tick} missing guaranteed fallback brake "
                            f"(applied_brake={r.applied_brake:.3f} < b_min={params.b_min:.3f})"
                        )
                elif r.speed_bps > 2.0:
                    brake_only_samples.append(r.applied_brake)
                    realized_decel_samples.append(r.effective_decel_bps2)

            prev_connected = r.panto_connected
            prev_gen = r.circuit_gen

        if saw_ttl:
            delay_runs += 1
        if saw_disconnect:
            disconnect_runs += 1
        if not saw_ttl and not saw_disconnect:
            res.inconclusives.append(f"{path.name}: neither TTL expiry nor post-energization disconnect observed.")

    if len(files) < 10:
        res.inconclusives.append(f"0B-T2 requires 10 runs (5 delay + 5 disconnect); found {len(files)}.")
    if delay_runs < 5:
        res.inconclusives.append(f"0B-T2 requires >= 5 delay_solver (TTL) runs; observed {delay_runs}.")
    if disconnect_runs < 5:
        res.inconclusives.append(f"0B-T2 requires >= 5 force_disconnect runs; observed {disconnect_runs}.")

    res.metrics = {
        "total_runs": len(files),
        "delay_runs": delay_runs,
        "disconnect_runs": disconnect_runs,
        "stale_or_ttl_accepted": stale_or_ttl_accepted,
        "residual_traction": residual_traction,
        "missing_fallback_brake": missing_fallback_brake,
        "mean_applied_brake_bps2": round(statistics.fmean(brake_only_samples), 3) if brake_only_samples else 0.0,
        "mean_effective_decel_bps2": round(statistics.fmean(realized_decel_samples), 3) if realized_decel_samples else 0.0,
    }
    res.verdict = _finalize_verdict(res)
    return res


# -----------------------------------------------------------------------------
# 0B-T3: Two Feeders Boundary & Zero Cross-Feeder Bridging (10 crossings)
# -----------------------------------------------------------------------------

def verify_t3(files: list[Path], params: Phase0bParams) -> ScenarioResult:
    res = ScenarioResult(scenario="0B-T3", verdict="INCONCLUSIVE", runs_found=len(files))
    if not files:
        res.inconclusives.append("No 0B-T3 CSV files found.")
        return res

    bridging_count = 0
    total_crossings = 0
    bbm_verified_crossings = 0
    unsafe_direct_switches = 0

    for path in files:
        rows, parse_errs = parse_csv(path)
        res.fails.extend(parse_errs)
        if not rows:
            continue

        c_fails, c_stats = check_common_invariants(path.name, rows, params, strict_traction_on_invalid=True)
        res.fails.extend(c_fails)
        bridging_count += c_stats["bridging_events"]

        last_energized_feeder: str | None = None
        saw_unenergized_break_since_last = False
        saw_switching_break_state = False
        run_crossings = 0

        for r in rows:
            is_live_feeder = r.panto_connected and r.result_valid and r.feeder_id != "NONE"

            if not r.panto_connected or r.panto_state == "SWITCHING_BREAK" or not r.result_valid:
                saw_unenergized_break_since_last = True
                if r.panto_state == "SWITCHING_BREAK":
                    saw_switching_break_state = True
                if r.applied_traction > 1e-6:
                    res.fails.append(
                        f"{path.name}: obs_tick={r.obs_tick} traction={r.applied_traction:.4f} > 0 during feeder transition"
                    )

            if is_live_feeder:
                if last_energized_feeder is not None and r.feeder_id != last_energized_feeder:
                    run_crossings += 1
                    total_crossings += 1
                    if not saw_unenergized_break_since_last:
                        unsafe_direct_switches += 1
                        res.fails.append(
                            f"{path.name}: obs_tick={r.obs_tick} direct feeder switch "
                            f"{last_energized_feeder} -> {r.feeder_id} WITHOUT intervening unenergized Break!"
                        )
                    else:
                        bbm_verified_crossings += 1
                last_energized_feeder = r.feeder_id
                saw_unenergized_break_since_last = False
                saw_switching_break_state = False

        if run_crossings == 0:
            res.inconclusives.append(f"{path.name}: no 2-feeder boundary crossing observed.")

    if len(files) < 10 and total_crossings < 10:
        res.inconclusives.append(
            f"0B-T3 requires 10 feeder boundary crossings (across runs); found runs={len(files)}, crossings={total_crossings}."
        )

    res.metrics = {
        "total_runs": len(files),
        "total_crossings": total_crossings,
        "bbm_verified_crossings": bbm_verified_crossings,
        "unsafe_direct_switches": unsafe_direct_switches,
        "bridging_count": bridging_count,
    }
    res.verdict = _finalize_verdict(res)
    return res


# -----------------------------------------------------------------------------
# 0B-T4: Update Cost Comparison (Resistance Update vs Topology Switch, 1000t each)
# -----------------------------------------------------------------------------

def verify_t4(files: list[Path], params: Phase0bParams) -> ScenarioResult:
    res = ScenarioResult(scenario="0B-T4", verdict="INCONCLUSIVE", runs_found=len(files))
    if not files:
        res.inconclusives.append("No 0B-T4 CSV files found.")
        return res

    resist_rows: list[Phase0bRow] = []
    topo_rows: list[Phase0bRow] = []
    baseline_rows: list[Phase0bRow] = []
    spike_count = 0

    for path in files:
        rows, parse_errs = parse_csv(path)
        res.fails.extend(parse_errs)
        if not rows:
            continue

        c_fails, _ = check_common_invariants(path.name, rows, params, strict_traction_on_invalid=False)
        res.fails.extend(c_fails)

        low = path.name.lower()
        for r in rows:
            if r.tick_ms > params.max_tick_spike_ms:
                spike_count += 1
                if spike_count <= 5:
                    res.fails.append(
                        f"{path.name}: obs_tick={r.obs_tick} tick_ms={r.tick_ms:.2f} exceeds spike ceiling {params.max_tick_spike_ms:.1f} ms"
                    )
            tag = r.bench_tag.lower()
            if tag == "update_resist" or (tag == "none" and "resist" in low):
                resist_rows.append(r)
            elif tag == "update_topo" or (tag == "none" and "topo" in low):
                topo_rows.append(r)
            elif tag == "baseline" or "baseline" in low:
                baseline_rows.append(r)

    if len(resist_rows) < params.t4_min_ticks:
        res.inconclusives.append(
            f"0B-T4 resistance-update sample count {len(resist_rows)} < required {params.t4_min_ticks} ticks."
        )
    if len(topo_rows) < params.t4_min_ticks:
        res.inconclusives.append(
            f"0B-T4 topology-change sample count {len(topo_rows)} < required {params.t4_min_ticks} ticks."
        )

    def summarize(subset: list[Phase0bRow]) -> dict[str, float]:
        if not subset:
            return {"count": 0, "lat_mean": 0.0, "lat_p95": 0.0, "lat_max": 0.0, "solve_ms_mean": 0.0, "solve_ms_p95": 0.0, "tick_ms_mean": 0.0, "tick_ms_p95": 0.0, "tick_ms_max": 0.0}
        lats = [float(r.solver_latency_ticks) for r in subset if r.solver_latency_ticks >= 0]
        solves = [r.cee_solve_ms for r in subset]
        ticks = [r.tick_ms for r in subset]
        return {
            "count": len(subset),
            "lat_mean": round(statistics.fmean(lats), 3) if lats else 0.0,
            "lat_p95": round(_percentile(lats, 95.0), 3) if lats else 0.0,
            "lat_max": float(max(lats)) if lats else 0.0,
            "solve_ms_mean": round(statistics.fmean(solves), 4),
            "solve_ms_p95": round(_percentile(solves, 95.0), 4),
            "tick_ms_mean": round(statistics.fmean(ticks), 3),
            "tick_ms_p95": round(_percentile(ticks, 95.0), 3),
            "tick_ms_max": round(max(ticks), 3),
        }

    r_sum = summarize(resist_rows)
    t_sum = summarize(topo_rows)
    b_mean_mspt = round(statistics.fmean([r.tick_ms for r in baseline_rows]), 3) if baseline_rows else None

    res.metrics = {
        "resist": r_sum,
        "topo": t_sum,
        "baseline_tick_ms_mean": b_mean_mspt,
        "resist_delta_mspt": round(r_sum["tick_ms_mean"] - b_mean_mspt, 3) if b_mean_mspt is not None else round(r_sum["solve_ms_mean"], 4),
        "topo_delta_mspt": round(t_sum["tick_ms_mean"] - b_mean_mspt, 3) if b_mean_mspt is not None else round(t_sum["solve_ms_mean"], 4),
        "topo_minus_resist_mspt": round(t_sum["tick_ms_mean"] - r_sum["tick_ms_mean"], 3),
        "spike_count": spike_count,
    }
    res.verdict = _finalize_verdict(res)
    return res


# -----------------------------------------------------------------------------
# 0B-T5: Stock Transformer Load (Accel vs Cruise) & Regen (Parallel vs No-Load)
# -----------------------------------------------------------------------------

def verify_t5(files: list[Path], params: Phase0bParams) -> ScenarioResult:
    res = ScenarioResult(scenario="0B-T5", verdict="INCONCLUSIVE", runs_found=len(files))
    if not files:
        res.inconclusives.append("No 0B-T5 CSV files found.")
        return res

    accel_rows: list[Phase0bRow] = []
    cruise_rows: list[Phase0bRow] = []
    regen_parallel_rows: list[Phase0bRow] = []
    regen_noload_rows: list[Phase0bRow] = []
    all_valid_rows: list[Phase0bRow] = []

    for path in files:
        rows, parse_errs = parse_csv(path)
        res.fails.extend(parse_errs)
        if not rows:
            continue

        c_fails, _ = check_common_invariants(path.name, rows, params, strict_traction_on_invalid=True)
        res.fails.extend(c_fails)

        low = path.name.lower()
        for r in rows:
            if not r.result_valid or not r.panto_connected:
                continue
            all_valid_rows.append(r)
            tag = r.bench_tag.lower()

            if tag == "accel" or (tag == "none" and "accel" in low and r.drawn_power_w > 0):
                accel_rows.append(r)
            elif tag == "cruise" or (tag == "none" and "cruise" in low and r.drawn_power_w > 0):
                cruise_rows.append(r)
            elif tag == "regen_parallel_load" or (r.regen_injected_w > 0 and "parallel" in low):
                regen_parallel_rows.append(r)
            elif tag == "regen_no_load" or (r.regen_injected_w > 0 and ("no_load" in low or "noload" in low)):
                regen_noload_rows.append(r)

    if not accel_rows:
        res.inconclusives.append("0B-T5 missing 'accel' (0->75 b/s peak) samples.")
    if not cruise_rows:
        res.inconclusives.append("0B-T5 missing 'cruise' (75 b/s steady-state drag) samples.")
    if not regen_parallel_rows:
        res.inconclusives.append("0B-T5 missing 'regen_parallel_load' samples.")
    if not regen_noload_rows:
        res.inconclusives.append("0B-T5 missing 'regen_no_load' samples.")

    accel_peak_w = max((r.drawn_power_w for r in accel_rows), default=0.0)
    accel_peak_a = max((r.drawn_current_a for r in accel_rows), default=0.0)
    accel_min_v = min((r.wire_voltage_v for r in accel_rows), default=0.0)

    cruise_mean_w = statistics.fmean([r.drawn_power_w for r in cruise_rows]) if cruise_rows else 0.0
    cruise_mean_a = statistics.fmean([r.drawn_current_a for r in cruise_rows]) if cruise_rows else 0.0
    cruise_mean_v = statistics.fmean([r.wire_voltage_v for r in cruise_rows]) if cruise_rows else 0.0
    cruise_mean_traction = statistics.fmean([r.applied_traction for r in cruise_rows]) if cruise_rows else 0.0

    def regen_stats(subset: list[Phase0bRow]) -> dict[str, float]:
        if not subset:
            return {"count": 0, "injected_w_mean": 0.0, "accepted_w_mean": 0.0, "acceptance_pct": 0.0, "max_voltage_v": 0.0, "latency_mean_ticks": 0.0}
        inj = statistics.fmean([r.regen_injected_w for r in subset])
        acc = statistics.fmean([r.regen_accepted_w for r in subset])
        pct = (100.0 * acc / inj) if inj > 1e-6 else 0.0
        lats = [float(r.solver_latency_ticks) for r in subset if r.solver_latency_ticks >= 0]
        return {
            "count": len(subset),
            "injected_w_mean": round(inj, 2),
            "accepted_w_mean": round(acc, 2),
            "acceptance_pct": round(pct, 2),
            "max_voltage_v": round(max(r.wire_voltage_v for r in subset), 2),
            "latency_mean_ticks": round(statistics.fmean(lats), 3) if lats else 0.0,
        }

    rp = regen_stats(regen_parallel_rows)
    rn = regen_stats(regen_noload_rows)

    max_current_a = max((r.drawn_current_a for r in all_valid_rows), default=0.0)
    voltage_sag_ok = (accel_min_v >= params.min_operating_voltage_v) if accel_rows else False
    thermal_ok = max_current_a < COPPER_CATENARY_BREAK_CURRENT_A

    # Quantitative engineering recommendation for dedicated substation transformer block
    dedicated_needed = (not voltage_sag_ok) or (not thermal_ok) or (accel_peak_w > 1_000_000.0)

    res.metrics = {
        "accel_samples": len(accel_rows),
        "accel_peak_power_w": round(accel_peak_w, 2),
        "accel_peak_current_a": round(accel_peak_a, 3),
        "accel_min_voltage_v": round(accel_min_v, 2),
        "cruise_samples": len(cruise_rows),
        "cruise_mean_power_w": round(cruise_mean_w, 2),
        "cruise_mean_current_a": round(cruise_mean_a, 3),
        "cruise_mean_voltage_v": round(cruise_mean_v, 2),
        "cruise_mean_traction_bps2": round(cruise_mean_traction, 3),
        "regen_parallel_load": rp,
        "regen_no_load": rn,
        "max_catenary_current_a": round(max_current_a, 3),
        "below_copper_break_limit": thermal_ok,
        "dedicated_transformer_recommended": dedicated_needed,
    }
    res.verdict = _finalize_verdict(res)
    return res


# -----------------------------------------------------------------------------
# 0B-REG: Phase 0A Regression under CEE (3 runs incl. >=1 unmanned + micro-coast fix)
# -----------------------------------------------------------------------------

def verify_reg(
    files: list[Path],
    params: Phase0bParams,
    unmanned_override: set[int],
) -> ScenarioResult:
    res = ScenarioResult(scenario="0B-REG", verdict="INCONCLUSIVE", runs_found=len(files))
    if not files:
        res.inconclusives.append("No 0B-REG CSV files found.")
        return res

    overrun_count = 0
    max_overrun_b = 0.0
    pre_reacquire_departures = 0
    micro_coast_events = 0
    unmanned_runs = 0
    brake_only_samples: list[float] = []
    effective_decel_samples: list[float] = []
    max_eff_chunks = 0
    max_hsr_added_chunks = 0

    for path in files:
        rows, parse_errs = parse_csv(path)
        res.fails.extend(parse_errs)
        if not rows:
            continue

        run_no = _extract_run_number(path.name)
        is_unmanned = ("unmanned" in path.name.lower()) or (run_no in unmanned_override)
        if is_unmanned:
            unmanned_runs += 1

        c_fails, _ = check_common_invariants(path.name, rows, params, strict_traction_on_invalid=False)
        res.fails.extend(c_fails)

        # Detect frozen-permit segments (permit_end_s constant for >= 5 consecutive ticks while speed > stop_threshold)
        frozen_permit_val: float | None = None
        same_permit_run = 0
        brake_latched_during_freeze = False
        stopped_during_freeze = False

        for i, r in enumerate(rows):
            max_eff_chunks = max(max_eff_chunks, r.effective_loaded_chunks)
            max_hsr_added_chunks = max(max_hsr_added_chunks, r.hsr_added_chunks)

            overrun = r.tip_s - r.permit_end_s
            if overrun > EPS:
                overrun_count += 1
                max_overrun_b = max(max_overrun_b, overrun)
                if overrun_count <= 5:
                    res.fails.append(
                        f"{path.name}: obs_tick={r.obs_tick} tip_s={r.tip_s:.3f} > permit_end_s={r.permit_end_s:.3f} "
                        f"(overrun={overrun:.3f} b)"
                    )

            if i > 0 and abs(r.permit_end_s - rows[i - 1].permit_end_s) <= 1e-4:
                same_permit_run += 1
                if same_permit_run >= 5:
                    frozen_permit_val = r.permit_end_s
            else:
                same_permit_run = 0
                frozen_permit_val = None
                brake_latched_during_freeze = False
                stopped_during_freeze = False

            if frozen_permit_val is not None:
                is_stopped = r.speed_bps <= params.stop_speed_threshold_bps
                if r.applied_brake >= params.b_min - 1e-3:
                    brake_latched_during_freeze = True
                    if r.speed_bps > 2.0:
                        brake_only_samples.append(r.applied_brake)
                        effective_decel_samples.append(r.effective_decel_bps2)

                if brake_latched_during_freeze and not is_stopped and not stopped_during_freeze:
                    # Micro-coast check: while permitFrozen & brakingLatched, applied_brake MUST NOT drop to 0 before standstill!
                    if r.applied_brake < params.b_min - 1e-3:
                        micro_coast_events += 1
                        if micro_coast_events <= 5:
                            res.fails.append(
                                f"{path.name}: obs_tick={r.obs_tick} permitFrozen pre-stop micro-coast detected "
                                f"(v={r.speed_bps:.3f} b/s, applied_brake={r.applied_brake:.3f} < b_min={params.b_min:.3f})"
                            )

                if brake_latched_during_freeze and is_stopped:
                    stopped_during_freeze = True

                if stopped_during_freeze and (r.speed_bps > params.stop_speed_threshold_bps + 0.05 or r.applied_traction > 1e-6):
                    pre_reacquire_departures += 1
                    if pre_reacquire_departures <= 5:
                        res.fails.append(
                            f"{path.name}: obs_tick={r.obs_tick} premature departure while permit still frozen "
                            f"(v={r.speed_bps:.3f}, traction={r.applied_traction:.4f})"
                        )

        if not stopped_during_freeze and not any(r.speed_bps <= params.stop_speed_threshold_bps for r in rows[-10:]):
            res.inconclusives.append(f"{path.name}: train did not reach complete stop during 0B-REG run.")

    if len(files) < 3:
        res.inconclusives.append(f"0B-REG requires >= 3 runs (including >= 1 unmanned); found {len(files)}.")
    if unmanned_runs < 1:
        res.inconclusives.append("0B-REG requires >= 1 unmanned run (filename containing 'unmanned' or --unmanned-runs).")

    res.metrics = {
        "total_runs": len(files),
        "unmanned_runs": unmanned_runs,
        "overrun_count": overrun_count,
        "max_overrun_b": round(max_overrun_b, 4),
        "pre_reacquire_departures": pre_reacquire_departures,
        "micro_coast_events": micro_coast_events,
        "mean_applied_brake_bps2": round(statistics.fmean(brake_only_samples), 3) if brake_only_samples else 0.0,
        "mean_effective_decel_bps2": round(statistics.fmean(effective_decel_samples), 3) if effective_decel_samples else 0.0,
        "max_effective_loaded_chunks": max_eff_chunks,
        "max_hsr_added_chunks": max_hsr_added_chunks,
    }
    res.verdict = _finalize_verdict(res)
    return res


# -----------------------------------------------------------------------------
# Server Log Check (includes electroenergetics anomalies)
# -----------------------------------------------------------------------------

SERVER_LOG_FAIL_PATTERNS = [
    re.compile(r"ServerHangWatchdog", re.IGNORECASE),
    re.compile(r"A single server tick took .* considered it dead", re.IGNORECASE),
    re.compile(r"This crash report has been saved", re.IGNORECASE),
    re.compile(r"Deadlock", re.IGNORECASE),
    re.compile(r"FATAL", re.IGNORECASE),
    re.compile(
        r"(com\.example\.bullettrain|com\.lycoris\.loconautics|dev\.ryanhcode\.sable|com\.george_vi\.electroenergetics).*Exception",
        re.IGNORECASE,
    ),
    re.compile(
        r"Exception.*(bullet_train|loconautics|sable|electroenergetics)",
        re.IGNORECASE,
    ),
    re.compile(r"EMERGENCY: Cross-feeder bridging detected", re.IGNORECASE),
]


def check_server_log(server_log: Path | None) -> list[str]:
    if server_log is None or not server_log.is_file():
        return []
    hits: list[str] = []
    with server_log.open("r", encoding="utf-8", errors="replace") as fh:
        for lineno, line in enumerate(fh, start=1):
            for pat in SERVER_LOG_FAIL_PATTERNS:
                if pat.search(line):
                    hits.append(f"{server_log.name}:{lineno}: {line.strip()[:200]}")
                    break
            if len(hits) >= 20:
                break
    return hits


def discover_scenario_files(logs_dir: Path) -> dict[str, list[Path]]:
    groups: dict[str, list[Path]] = {
        "0B-T1": [],
        "0B-T2": [],
        "0B-T3": [],
        "0B-T4": [],
        "0B-T5": [],
        "0B-REG": [],
    }
    if not logs_dir.is_dir():
        return groups
    for path in sorted(logs_dir.glob("*.csv")):
        upper = path.name.upper()
        for key in groups:
            if upper.startswith(key):
                groups[key].append(path)
                break
    return groups


def evaluate_directory(
    logs_dir: Path,
    params: Phase0bParams,
    server_log: Path | None = None,
    unmanned_override: set[int] | None = None,
) -> tuple[str, int, dict[str, ScenarioResult], list[str]]:
    groups = discover_scenario_files(logs_dir)
    results = {
        "0B-T1": verify_t1(groups["0B-T1"], params),
        "0B-T2": verify_t2(groups["0B-T2"], params),
        "0B-T3": verify_t3(groups["0B-T3"], params),
        "0B-T4": verify_t4(groups["0B-T4"], params),
        "0B-T5": verify_t5(groups["0B-T5"], params),
        "0B-REG": verify_reg(groups["0B-REG"], params, unmanned_override or set()),
    }
    server_log_issues = check_server_log(server_log)

    any_fail = bool(server_log_issues) or any(r.verdict == "FAIL" for r in results.values())
    any_inconclusive = any(r.verdict == "INCONCLUSIVE" for r in results.values())
    if any_fail:
        return "FAIL", 1, results, server_log_issues
    if any_inconclusive:
        return "INCONCLUSIVE", 2, results, server_log_issues
    return "PASS", 0, results, server_log_issues


def render_markdown_summary(
    overall: str,
    results: dict[str, ScenarioResult],
    server_log_issues: list[str],
    params: Phase0bParams,
) -> str:
    t1 = results["0B-T1"]
    t2 = results["0B-T2"]
    t3 = results["0B-T3"]
    t4 = results["0B-T4"]
    t5 = results["0B-T5"]
    reg = results["0B-REG"]

    rp = t5.metrics.get("regen_parallel_load", {})
    rn = t5.metrics.get("regen_no_load", {})
    rec = "必要" if t5.metrics.get("dedicated_transformer_recommended") else "不要"

    lines = [
        "## Phase 0B 検証サマリー",
        f"- 判定: {overall}",
        f"- パラメータ: TTL={params.max_result_age_ticks} tick / b_min={params.b_min} b/s^2 / max_main_wait={params.max_main_wait_ns} ns",
        f"- CEE 実測特性: ソルバー遅延 (平均/p95/最大) = {t1.metrics.get('solver_latency_mean', 0)}/{t1.metrics.get('solver_latency_p95', 0)}/{t1.metrics.get('solver_latency_max', 0)} tick / Break-Before-Make 方式 = 2段階BBM (SWITCHING_BREAK + 削除反映確認)",
        f"- 0B-T1 (単一区間・斜め境界・正逆 {t1.metrics.get('total_runs', 0)}回): {t1.verdict}（誤通電: {t1.metrics.get('mis_energizations', 0)}件、境界瞬断: {t1.metrics.get('boundary_dropouts', 0)}件、メインスレッド待機超過: {t1.metrics.get('main_wait_exceeded', 0)}件）",
        f"- 0B-T2 (遅延・TTL・離線 {t2.metrics.get('total_runs', 0)}回): {t2.verdict}（旧世代/TTL超過採用: {t2.metrics.get('stale_or_ttl_accepted', 0)}件、旧駆動残留: {t2.metrics.get('residual_traction', 0)}件、ブレーキ単体={t2.metrics.get('mean_applied_brake_bps2', 0)} / 実効減速度={t2.metrics.get('mean_effective_decel_bps2', 0)} b/s^2）",
        f"- 0B-T3 (2フィーダー境界 {t3.metrics.get('total_crossings', 0)}回通過): {t3.verdict}（異フィーダー橋絡: {t3.metrics.get('bridging_count', 0)}件、BBM成立: {t3.metrics.get('bbm_verified_crossings', 0)}/{t3.metrics.get('total_crossings', 0)}回）",
        f"- 0B-T4 (更新コスト比較): {t4.verdict}（トポロジ変更差分MSPT = {t4.metrics.get('topo_delta_mspt', 0)} ms / 抵抗連続更新差分MSPT = {t4.metrics.get('resist_delta_mspt', 0)} ms / スパイク = {t4.metrics.get('spike_count', 0)}件）",
        f"- 0B-T5 (既製変圧器＆回生実測): {t5.verdict}",
        f"  - 加速ピーク電力 / 最小車端電圧: {t5.metrics.get('accel_peak_power_w', 0)} W / {t5.metrics.get('accel_min_voltage_v', 0)} V",
        f"  - 75 b/s 巡航持続電力 / 車端電圧: {t5.metrics.get('cruise_mean_power_w', 0)} W / {t5.metrics.get('cruise_mean_voltage_v', 0)} V（推力={t5.metrics.get('cruise_mean_traction_bps2', 0)} b/s^2）",
        f"  - 試験用逆送源（並列負荷あり）受入率 / 最大電圧 / 応答遅延: {rp.get('acceptance_pct', 0)}% / {rp.get('max_voltage_v', 0)} V / {rp.get('latency_mean_ticks', 0)} tick",
        f"  - 試験用逆送源（変電所単独・無負荷）受入率 / 最大電圧 / 応答遅延: {rn.get('acceptance_pct', 0)}% / {rn.get('max_voltage_v', 0)} V / {rn.get('latency_mean_ticks', 0)} tick",
        f"  - 専用き電変圧器ブロックの要否判定: {rec}（最大架線電流={t5.metrics.get('max_catenary_current_a', 0)} A / 銅架線破断限界=199.8 A）",
        f"- 0B-REG (Phase 0A 回帰 {reg.metrics.get('total_runs', 0)}回 / うち無人 {reg.metrics.get('unmanned_runs', 0)}回): {reg.verdict}（超過: {reg.metrics.get('overrun_count', 0)}件、許可前発車: {reg.metrics.get('pre_reacquire_departures', 0)}件、微惰行: {reg.metrics.get('micro_coast_events', 0)}件）",
        f"- サーバーログ異常検知: {len(server_log_issues)}件",
    ]
    return "\n".join(lines) + "\n"


# -----------------------------------------------------------------------------
# Built-in Dummy CSV Unit Test Suite (--self-test)
# -----------------------------------------------------------------------------

def _write_dummy_csv(path: Path, rows: list[dict[str, Any]]) -> None:
    defaults: dict[str, Any] = {
        "obs_tick": 1,
        "cmd_gen": 1,
        "circuit_gen": 2,
        "result_gen": 2,
        "result_age_ticks": 1,
        "result_valid": "true",
        "feeder_id": "F_100_0",
        "panto_connected": "true",
        "bridging_detected": "false",
        "main_thread_wait_ns": 320,
        "solver_latency_ticks": 1,
        "wire_voltage_v": 12000.0,
        "drawn_current_a": 45.0,
        "regen_injected_w": 0.0,
        "regen_accepted_w": 0.0,
        "speed_bps": 75.0,
        "tip_s": 100.0,
        "permit_end_s": 600.0,
        "applied_traction": 6.75,
        "applied_brake": 0.0,
        "effective_decel_bps2": 0.0,
        "effective_loaded_chunks": 420,
        "baseline_loaded_chunks": 300,
        "hsr_added_chunks": 220,
        "tier1_effective_chunks": 49,
        "tier2_effective_chunks": 390,
        "cee_solve_ms": 0.42,
        "tick_ms": 6.5,
        "drawn_power_w": 540000.0,
        "panto_state": "ENERGIZED",
        "bench_tag": "none",
    }
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8", newline="") as fh:
        w = csv.writer(fh)
        w.writerow(EXPECTED_COLUMNS)
        for overrides in rows:
            merged = dict(defaults)
            merged.update(overrides)
            w.writerow([merged[col] for col in EXPECTED_COLUMNS])


def _populate_valid_suite(base_dir: Path, server_log: Path) -> None:
    # 0B-T1: 5 fwd + 5 rev runs
    for idx in range(1, 11):
        direction = "fwd" if idx <= 5 else "rev"
        rows = []
        for t in range(1, 31):
            if t <= 25:
                rows.append({"obs_tick": t, "tip_s": t * 3.75})
            else:
                # Clean disconnect after catenary ends
                rows.append({
                    "obs_tick": t,
                    "circuit_gen": 3,
                    "result_gen": 2,
                    "result_valid": "false",
                    "feeder_id": "NONE",
                    "panto_connected": "false",
                    "wire_voltage_v": 0.0,
                    "drawn_current_a": 0.0,
                    "drawn_power_w": 0.0,
                    "applied_traction": 0.0,
                    "applied_brake": 6.0,
                    "effective_decel_bps2": 12.2,
                    "panto_state": "DISCONNECTED",
                })
        _write_dummy_csv(base_dir / f"0B-T1_{direction}_run{idx}.csv", rows)

    # 0B-T2: 5 delay (TTL) + 5 force_disconnect
    for idx in range(1, 6):
        rows = []
        for t in range(1, 21):
            if 8 <= t <= 12:
                rows.append({
                    "obs_tick": t,
                    "result_age_ticks": 3 + (t - 8),
                    "result_valid": "false",
                    "wire_voltage_v": 0.0,
                    "drawn_current_a": 0.0,
                    "drawn_power_w": 0.0,
                    "applied_traction": 0.0,
                    "applied_brake": 6.0,
                    "effective_decel_bps2": 12.5,
                    "speed_bps": max(5.0, 75.0 - (t - 7) * 0.6),
                })
            else:
                rows.append({"obs_tick": t})
        _write_dummy_csv(base_dir / f"0B-T2_delay_run{idx}.csv", rows)

    for idx in range(6, 11):
        rows = []
        for t in range(1, 21):
            if 8 <= t <= 12:
                rows.append({
                    "obs_tick": t,
                    "circuit_gen": 3,
                    "result_gen": 2,
                    "result_valid": "false",
                    "feeder_id": "NONE",
                    "panto_connected": "false",
                    "wire_voltage_v": 0.0,
                    "drawn_current_a": 0.0,
                    "drawn_power_w": 0.0,
                    "applied_traction": 0.0,
                    "applied_brake": 6.0,
                    "effective_decel_bps2": 12.6,
                    "speed_bps": max(5.0, 75.0 - (t - 7) * 0.6),
                    "panto_state": "DISCONNECTED",
                })
            elif t > 12:
                rows.append({"obs_tick": t, "circuit_gen": 4, "result_gen": 4})
            else:
                rows.append({"obs_tick": t})
        _write_dummy_csv(base_dir / f"0B-T2_disconnect_run{idx}.csv", rows)

    # 0B-T3: 10 runs with 2 feeders & explicit SWITCHING_BREAK 2-stage BBM
    for idx in range(1, 11):
        rows = []
        for t in range(1, 25):
            if t <= 10:
                rows.append({"obs_tick": t, "circuit_gen": 2, "result_gen": 2, "feeder_id": "F_100_0"})
            elif t in (11, 12):
                rows.append({
                    "obs_tick": t,
                    "circuit_gen": 3,
                    "result_gen": 2,
                    "result_valid": "false",
                    "feeder_id": "NONE",
                    "panto_connected": "false",
                    "wire_voltage_v": 0.0,
                    "drawn_current_a": 0.0,
                    "drawn_power_w": 0.0,
                    "applied_traction": 0.0,
                    "applied_brake": 0.0,
                    "panto_state": "SWITCHING_BREAK",
                })
            elif t in (13, 14):
                rows.append({
                    "obs_tick": t,
                    "circuit_gen": 4,
                    "result_gen": 3,
                    "result_valid": "false",
                    "feeder_id": "F_200_0",
                    "panto_connected": "true",
                    "wire_voltage_v": 0.0,
                    "drawn_current_a": 0.0,
                    "drawn_power_w": 0.0,
                    "applied_traction": 0.0,
                    "applied_brake": 0.0,
                    "panto_state": "CONNECTING",
                })
            else:
                rows.append({"obs_tick": t, "circuit_gen": 4, "result_gen": 4, "feeder_id": "F_200_0"})
        _write_dummy_csv(base_dir / f"0B-T3_run{idx}.csv", rows)

    # 0B-T4: 1000 ticks resist + 1000 ticks topo + baseline
    _write_dummy_csv(
        base_dir / "0B-T4_baseline_run1.csv",
        [{"obs_tick": t, "tick_ms": 5.0, "cee_solve_ms": 0.15, "bench_tag": "baseline"} for t in range(1, 101)],
    )
    _write_dummy_csv(
        base_dir / "0B-T4_resist_run1.csv",
        [{"obs_tick": t, "tick_ms": 5.4, "cee_solve_ms": 0.35, "bench_tag": "update_resist"} for t in range(1, 1001)],
    )
    _write_dummy_csv(
        base_dir / "0B-T4_topo_run1.csv",
        [{"obs_tick": t, "tick_ms": 6.1, "cee_solve_ms": 0.85, "bench_tag": "update_topo"} for t in range(1, 1001)],
    )

    # 0B-T5: accel + cruise + regen_parallel_load + regen_no_load
    accel_cruise = []
    for t in range(1, 41):
        if t <= 20:
            accel_cruise.append({
                "obs_tick": t,
                "speed_bps": t * 3.7,
                "wire_voltage_v": 11750.0,
                "drawn_current_a": 72.0,
                "drawn_power_w": 846000.0,
                "applied_traction": 10.5,
                "bench_tag": "accel",
            })
        else:
            accel_cruise.append({
                "obs_tick": t,
                "speed_bps": 75.0,
                "wire_voltage_v": 11880.0,
                "drawn_current_a": 45.0,
                "drawn_power_w": 534600.0,
                "applied_traction": 6.75,
                "bench_tag": "cruise",
            })
    _write_dummy_csv(base_dir / "0B-T5_traction_run1.csv", accel_cruise)
    _write_dummy_csv(
        base_dir / "0B-T5_regen_parallel_run1.csv",
        [
            {
                "obs_tick": t,
                "wire_voltage_v": 12450.0,
                "drawn_current_a": 0.0,
                "drawn_power_w": 0.0,
                "regen_injected_w": 300000.0,
                "regen_accepted_w": 285000.0,
                "applied_traction": 0.0,
                "bench_tag": "regen_parallel_load",
            }
            for t in range(1, 21)
        ],
    )
    _write_dummy_csv(
        base_dir / "0B-T5_regen_noload_run1.csv",
        [
            {
                "obs_tick": t,
                "wire_voltage_v": 15800.0,
                "drawn_current_a": 0.0,
                "drawn_power_w": 0.0,
                "regen_injected_w": 300000.0,
                "regen_accepted_w": 180000.0,
                "applied_traction": 0.0,
                "bench_tag": "regen_no_load",
            }
            for t in range(1, 21)
        ],
    )

    # 0B-REG: 3 runs (1 unmanned), zero overrun, zero micro-coast (full 75 -> 0 b/s stop)
    for idx in range(1, 4):
        tag = "unmanned_" if idx == 3 else ""
        rows = []
        v = 75.0
        tip = 0.0
        permit = 520.0
        for t in range(1, 201):
            if t < 6:
                permit = 520.0 + t * 5.0
                rows.append({"obs_tick": t, "speed_bps": v, "tip_s": tip, "permit_end_s": permit, "applied_traction": 6.75, "applied_brake": 0.0})
                tip += v * 0.05
            else:
                # Frozen permit: continuous b_min = 6.0 all the way down to v <= 0.05 (ZERO micro-coast!)
                decel = 6.0 + 0.09 * v
                next_v = max(0.0, v - decel * 0.05)
                rows.append({
                    "obs_tick": t,
                    "speed_bps": v,
                    "tip_s": tip,
                    "permit_end_s": permit,
                    "applied_traction": 0.0,
                    "applied_brake": 6.0,
                    "effective_decel_bps2": (v - next_v) / 0.05,
                })
                tip += v * 0.05
                v = next_v
        _write_dummy_csv(base_dir / f"0B-REG_{tag}run{idx}.csv", rows)

    server_log.write_text(
        "[21:00:00] [Server thread/INFO]: Done (3.210s)! For help, type \"help\"\n"
        "[21:00:05] [Server thread/INFO]: [Phase0B] Registered NeoForgeCeeCircuitBridge\n",
        encoding="utf-8",
    )


def run_self_tests() -> int:
    params = Phase0bParams()
    cases_passed = 0
    cases_total = 0

    def assert_case(name: str, condition: bool, detail: str) -> None:
        nonlocal cases_passed, cases_total
        cases_total += 1
        status = "PASS" if condition else "FAIL"
        print(f"  [SELF-TEST {status}] {name}: {detail}")
        if condition:
            cases_passed += 1

    print("=== verify_phase0b.py Dummy CSV Unit Test Suite ===")

    # Case 1: Clean all-PASS suite
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        log_file = root / "latest.log"
        _populate_valid_suite(root, log_file)
        overall, code, results, log_issues = evaluate_directory(root, params, log_file)
        assert_case(
            "Case 1 (All-PASS nominal suite)",
            overall == "PASS" and code == 0 and not log_issues,
            f"overall={overall} code={code} verdicts={{ {', '.join(f'{k}:{v.verdict}' for k, v in results.items())} }}",
        )

    # Case 2: 0B-T1 boundary dropout + carry-over energization + blocking wait
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        log_file = root / "latest.log"
        _populate_valid_suite(root, log_file)
        bad_t1 = [
            {"obs_tick": 1, "panto_state": "ENERGIZED"},
            {"obs_tick": 2, "panto_connected": "false", "result_valid": "false", "feeder_id": "NONE", "panto_state": "DISCONNECTED", "wire_voltage_v": 12000.0, "applied_traction": 0.0},
            {"obs_tick": 3, "panto_state": "ENERGIZED", "main_thread_wait_ns": 9_000_000},
        ]
        _write_dummy_csv(root / "0B-T1_fwd_run1.csv", bad_t1)
        overall, code, results, _ = evaluate_directory(root, params, log_file)
        t1 = results["0B-T1"]
        assert_case(
            "Case 2 (0B-T1 dropout + carry-over + blocking wait)",
            overall == "FAIL" and code == 1 and t1.verdict == "FAIL"
            and t1.metrics["boundary_dropouts"] >= 1
            and t1.metrics["mis_energizations"] >= 1
            and t1.metrics["main_wait_exceeded"] >= 1,
            f"t1={t1.verdict} dropouts={t1.metrics['boundary_dropouts']} mis={t1.metrics['mis_energizations']} wait_exc={t1.metrics['main_wait_exceeded']}",
        )

    # Case 3: 0B-T2 stale-gen accepted + TTL residual traction + missing fallback brake
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        log_file = root / "latest.log"
        _populate_valid_suite(root, log_file)
        bad_t2 = [
            {"obs_tick": 1},
            {"obs_tick": 2, "result_age_ticks": 4, "result_valid": "true", "applied_traction": 5.0, "applied_brake": 0.0},
            {"obs_tick": 3, "circuit_gen": 3, "result_gen": 2, "result_valid": "true", "panto_connected": "false", "panto_state": "DISCONNECTED", "applied_traction": 4.0, "applied_brake": 0.0},
        ]
        _write_dummy_csv(root / "0B-T2_delay_run1.csv", bad_t2)
        overall, code, results, _ = evaluate_directory(root, params, log_file)
        t2 = results["0B-T2"]
        assert_case(
            "Case 3 (0B-T2 stale-gen + TTL residual traction + missing brake)",
            overall == "FAIL" and t2.verdict == "FAIL"
            and t2.metrics["stale_or_ttl_accepted"] >= 2
            and t2.metrics["residual_traction"] >= 2
            and t2.metrics["missing_fallback_brake"] >= 2,
            f"t2={t2.verdict} stale_ttl={t2.metrics['stale_or_ttl_accepted']} resid={t2.metrics['residual_traction']} no_brake={t2.metrics['missing_fallback_brake']}",
        )

    # Case 4: 0B-T3 cross-feeder bridging + unsafe direct F1->F2 switch without Break
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        log_file = root / "latest.log"
        _populate_valid_suite(root, log_file)
        bad_t3 = [
            {"obs_tick": 1, "feeder_id": "F_100_0"},
            {"obs_tick": 2, "feeder_id": "F_200_0", "bridging_detected": "true"},
        ]
        _write_dummy_csv(root / "0B-T3_run1.csv", bad_t3)
        overall, code, results, _ = evaluate_directory(root, params, log_file)
        t3 = results["0B-T3"]
        assert_case(
            "Case 4 (0B-T3 cross-feeder bridging & direct switch)",
            overall == "FAIL" and t3.verdict == "FAIL"
            and t3.metrics["bridging_count"] >= 1
            and t3.metrics["unsafe_direct_switches"] >= 1,
            f"t3={t3.verdict} bridging={t3.metrics['bridging_count']} unsafe_direct={t3.metrics['unsafe_direct_switches']}",
        )

    # Case 5: 0B-T4 tick spike / stall detection
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        log_file = root / "latest.log"
        _populate_valid_suite(root, log_file)
        spike_rows = [{"obs_tick": t, "tick_ms": 5.5, "bench_tag": "update_topo"} for t in range(1, 1001)]
        spike_rows[500]["tick_ms"] = 410.0
        _write_dummy_csv(root / "0B-T4_topo_run1.csv", spike_rows)
        overall, code, results, _ = evaluate_directory(root, params, log_file)
        t4 = results["0B-T4"]
        assert_case(
            "Case 5 (0B-T4 tick spike detection)",
            overall == "FAIL" and t4.verdict == "FAIL" and t4.metrics["spike_count"] >= 1,
            f"t4={t4.verdict} spikes={t4.metrics['spike_count']}",
        )

    # Case 6: 0B-REG overrun + permitFrozen micro-coast detection
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        log_file = root / "latest.log"
        _populate_valid_suite(root, log_file)
        bad_reg = []
        for t in range(1, 15):
            # Constant frozen permit_end_s=500.0; brake engages at t=7, then falsely coasts (brake=0) at t=10 while v=1.2 b/s, and overruns at t=14
            brake = 6.0 if t in (7, 8, 9, 11, 12, 13, 14) else 0.0
            v = 10.0 if t < 10 else (1.2 if t == 10 else 0.0)
            tip = 480.0 if t < 14 else 501.5
            bad_reg.append({
                "obs_tick": t,
                "speed_bps": v,
                "tip_s": tip,
                "permit_end_s": 500.0,
                "applied_traction": 0.0,
                "applied_brake": brake,
            })
        _write_dummy_csv(root / "0B-REG_run1.csv", bad_reg)
        overall, code, results, _ = evaluate_directory(root, params, log_file)
        reg = results["0B-REG"]
        assert_case(
            "Case 6 (0B-REG overrun + permitFrozen micro-coast)",
            overall == "FAIL" and reg.verdict == "FAIL"
            and reg.metrics["overrun_count"] >= 1
            and reg.metrics["micro_coast_events"] >= 1,
            f"reg={reg.verdict} overruns={reg.metrics['overrun_count']} micro_coast={reg.metrics['micro_coast_events']}",
        )

    # Case 7: latest.log CEE exception & Watchdog detection
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        log_file = root / "latest.log"
        _populate_valid_suite(root, log_file)
        log_file.write_text(
            "[21:05:00] [CEE-Electrical-Simulator/ERROR]: com.george_vi.electroenergetics.simulation.CircuitBuilder IllegalArgumentException: Resistance can't be zero!\n",
            encoding="utf-8",
        )
        overall, code, _, log_issues = evaluate_directory(root, params, log_file)
        assert_case(
            "Case 7 (latest.log CEE exception detection)",
            overall == "FAIL" and code == 1 and len(log_issues) == 1,
            f"overall={overall} log_issues={len(log_issues)}",
        )

    # Case 8: Incomplete suite -> INCONCLUSIVE (exit 2)
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        log_file = root / "latest.log"
        _populate_valid_suite(root, log_file)
        (root / "0B-T5_regen_noload_run1.csv").unlink()
        overall, code, results, _ = evaluate_directory(root, params, log_file)
        assert_case(
            "Case 8 (Incomplete suite missing regen_no_load -> INCONCLUSIVE)",
            overall == "INCONCLUSIVE" and code == 2 and results["0B-T5"].verdict == "INCONCLUSIVE",
            f"overall={overall} code={code} t5={results['0B-T5'].verdict}",
        )

    print(f"=== Self-Test Result: {cases_passed}/{cases_total} PASSED ===")
    return 0 if cases_passed == cases_total else 1


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Verify Create : Bullet Train Phase 0B CSV logs (0B-T1..0B-T5 + 0B-REG).")
    parser.add_argument("--logs-dir", type=Path, default=Path("run/logs/bullet_train/phase0b"))
    parser.add_argument("--config-0a", type=Path, default=Path("run/config/bullet_train-phase0a.toml"))
    parser.add_argument("--config-0b", type=Path, default=Path("run/config/bullet_train-phase0b.toml"))
    parser.add_argument("--server-log", type=Path, default=None, help="Optional Dedicated Server latest.log path")
    parser.add_argument("--b-min", type=float, default=None)
    parser.add_argument("--max-age", type=int, default=None)
    parser.add_argument("--max-main-wait-ns", type=int, default=DEFAULT_MAX_MAIN_WAIT_NS)
    parser.add_argument("--max-tick-spike-ms", type=float, default=DEFAULT_MAX_TICK_SPIKE_MS)
    parser.add_argument("--t4-min-ticks", type=int, default=1000)
    parser.add_argument("--unmanned-runs", type=str, default="")
    parser.add_argument("--json-out", type=Path, default=None)
    parser.add_argument("--summary-out", type=Path, default=None)
    parser.add_argument("--self-test", action="store_true", help="Run built-in dummy CSV unit test suite")
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv if argv is not None else sys.argv[1:])
    if args.self_test:
        return run_self_tests()

    params = load_params(args.config_0a, args.config_0b, args)
    unmanned_override: set[int] = set()
    if args.unmanned_runs.strip():
        for part in args.unmanned_runs.split(","):
            part = part.strip()
            if part.isdigit():
                unmanned_override.add(int(part))

    overall, exit_code, results, server_log_issues = evaluate_directory(
        args.logs_dir,
        params,
        args.server_log,
        unmanned_override,
    )

    summary_md = render_markdown_summary(overall, results, server_log_issues, params)
    print(summary_md)

    for key, r in results.items():
        if r.fails:
            print(f"[{key} FAILURES]")
            for msg in r.fails:
                print(f"  - {msg}")
        if r.inconclusives:
            print(f"[{key} INCONCLUSIVE]")
            for msg in r.inconclusives:
                print(f"  - {msg}")
    if server_log_issues:
        print("[SERVER LOG FAILURES]")
        for msg in server_log_issues:
            print(f"  - {msg}")

    if args.json_out is not None:
        args.json_out.parent.mkdir(parents=True, exist_ok=True)
        payload = {
            "overall": overall,
            "params": params.__dict__,
            "server_log_issues": server_log_issues,
            "scenarios": {
                k: {
                    "verdict": v.verdict,
                    "runs_found": v.runs_found,
                    "fails": v.fails,
                    "inconclusives": v.inconclusives,
                    "metrics": v.metrics,
                }
                for k, v in results.items()
            },
        }
        args.json_out.write_text(json.dumps(payload, indent=2, ensure_ascii=False), encoding="utf-8")

    if args.summary_out is not None:
        args.summary_out.parent.mkdir(parents=True, exist_ok=True)
        args.summary_out.write_text(summary_md, encoding="utf-8")

    return exit_code


if __name__ == "__main__":
    raise SystemExit(main())
