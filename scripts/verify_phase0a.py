#!/usr/bin/env python3
"""
Phase 0A Automated Log Verifier for Create : Bullet Train (`bullet_train`).

Validates CSV telemetry logs produced by Phase0aTelemetryLogger under
`run/logs/bullet_train/phase0a/<test_id>_run<N>.csv` against all quantitative
PASS / FAIL / INCONCLUSIVE criteria defined in `docs/antigravity_phase_0a.md`.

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
import tomllib
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

EXPECTED_COLUMNS = [
    "obs_tick",
    "cmd_id",
    "cmd_gen",
    "apply_tick",
    "substep_idx",
    "substep_count",
    "cmd_status",
    "speed_bps",
    "tip_s",
    "permit_end_s",
    "d_ready",
    "env_v",
    "applied_traction",
    "applied_brake",
    "effective_loaded_chunks",
]

VALID_CMD_STATUSES = {"OK", "MISS", "EXPIRED", "GEN_MISMATCH"}
FAULT_CMD_STATUSES = {"MISS", "EXPIRED", "GEN_MISMATCH"}

# Sable 2.0.6 DimensionPhysics.DEFAULT_UNIVERSAL_DRAG = 0.09f (baseline damping in all modes)
DEFAULT_UNIVERSAL_DRAG = 0.09
EPS = 1e-4


@dataclass(frozen=True)
class Phase0aParams:
    b_min: float = 6.0
    tau: float = 0.15
    residual_accel_during_delay: float = 6.0
    margin_m: float = 16.0
    target_test_speed_bps: float = 75.0
    stop_speed_threshold_bps: float = 0.05
    universal_drag: float = DEFAULT_UNIVERSAL_DRAG


@dataclass(frozen=True)
class TelemetryRow:
    obs_tick: int
    cmd_id: int
    cmd_gen: int
    apply_tick: int
    substep_idx: int
    substep_count: int
    cmd_status: str
    speed_bps: float
    tip_s: float
    permit_end_s: float
    d_ready: float
    env_v: float
    applied_traction: float
    applied_brake: float
    effective_loaded_chunks: int


@dataclass
class ScenarioResult:
    scenario: str
    verdict: str  # PASS | FAIL | INCONCLUSIVE
    runs_found: int
    fails: list[str] = field(default_factory=list)
    inconclusives: list[str] = field(default_factory=list)
    metrics: dict[str, Any] = field(default_factory=dict)


def load_params(config_path: Path | None, args: argparse.Namespace) -> Phase0aParams:
    data: dict[str, Any] = {}
    if config_path is not None and config_path.is_file():
        with config_path.open("rb") as fh:
            parsed = tomllib.load(fh)
        data = parsed.get("phase0a", parsed)

    def pick(cli_val: float | None, key: str, default: float) -> float:
        if cli_val is not None:
            return float(cli_val)
        if key in data:
            return float(data[key])
        return default

    return Phase0aParams(
        b_min=pick(args.b_min, "b_min", 6.0),
        tau=pick(args.tau, "tau", 0.15),
        residual_accel_during_delay=pick(None, "residual_accel_during_delay", 6.0),
        margin_m=pick(args.margin_m, "margin_m", 16.0),
        target_test_speed_bps=pick(args.target_speed, "target_test_speed_bps", 75.0),
        stop_speed_threshold_bps=pick(None, "stop_speed_threshold_bps", 0.05),
        universal_drag=float(args.universal_drag),
    )


def parse_csv(path: Path) -> tuple[list[TelemetryRow], list[str]]:
    errors: list[str] = []
    rows: list[TelemetryRow] = []
    with path.open("r", encoding="utf-8", newline="") as fh:
        reader = csv.reader(fh)
        header = next(reader, None)
        if header is None:
            return [], [f"{path.name}: empty CSV file"]
        if [c.strip() for c in header] != EXPECTED_COLUMNS:
            return [], [f"{path.name}: unexpected CSV columns {header} != {EXPECTED_COLUMNS}"]

        for line_no, raw in enumerate(reader, start=2):
            if not raw or all(not cell.strip() for cell in raw):
                continue
            if len(raw) != len(EXPECTED_COLUMNS):
                errors.append(f"{path.name}:{line_no}: expected 15 columns, got {len(raw)}")
                continue
            try:
                status = raw[6].strip()
                if status not in VALID_CMD_STATUSES:
                    errors.append(f"{path.name}:{line_no}: invalid cmd_status '{status}'")
                    continue
                row = TelemetryRow(
                    obs_tick=int(raw[0]),
                    cmd_id=int(raw[1]),
                    cmd_gen=int(raw[2]),
                    apply_tick=int(raw[3]),
                    substep_idx=int(raw[4]),
                    substep_count=int(raw[5]),
                    cmd_status=status,
                    speed_bps=float(raw[7]),
                    tip_s=float(raw[8]),
                    permit_end_s=float(raw[9]),
                    d_ready=float(raw[10]),
                    env_v=float(raw[11]),
                    applied_traction=float(raw[12]),
                    applied_brake=float(raw[13]),
                    effective_loaded_chunks=int(raw[14]),
                )
            except ValueError as exc:
                errors.append(f"{path.name}:{line_no}: parse error ({exc})")
                continue

            numeric_vals = (
                row.speed_bps,
                row.tip_s,
                row.permit_end_s,
                row.d_ready,
                row.env_v,
                row.applied_traction,
                row.applied_brake,
            )
            if not all(math.isfinite(v) for v in numeric_vals):
                errors.append(f"{path.name}:{line_no}: non-finite numeric value")
                continue
            if row.substep_count < 1 or not (0 <= row.substep_idx < row.substep_count):
                errors.append(
                    f"{path.name}:{line_no}: invalid substep_idx={row.substep_idx} for substep_count={row.substep_count}"
                )
                continue
            rows.append(row)

    if not rows and not errors:
        errors.append(f"{path.name}: header only, 0 data rows")
    return rows, errors


def check_substep_continuity(name: str, rows: list[TelemetryRow]) -> list[str]:
    issues: list[str] = []
    seen_pairs: set[tuple[int, int]] = set()
    counts = {r.substep_count for r in rows}
    if len(counts) > 1:
        issues.append(f"{name}: inconsistent substep_count values across run: {sorted(counts)}")
    for r in rows:
        key = (r.apply_tick, r.substep_idx)
        if key in seen_pairs:
            issues.append(f"{name}: duplicate (apply_tick={r.apply_tick}, substep_idx={r.substep_idx}) logged")
            break
        seen_pairs.add(key)
    return issues


def is_consecutive_substep(prev: TelemetryRow, curr: TelemetryRow) -> bool:
    if prev.substep_count != curr.substep_count or prev.substep_count < 1:
        return False
    if curr.apply_tick == prev.apply_tick and curr.substep_idx == prev.substep_idx + 1:
        return True
    if curr.apply_tick == prev.apply_tick + 1 and prev.substep_idx == prev.substep_count - 1 and curr.substep_idx == 0:
        return True
    return False


def compute_decel_samples(
    rows: list[TelemetryRow],
    universal_drag: float,
    min_speed: float = 2.0,
    require_hsr_brake_min: float | None = None,
) -> list[tuple[int, float, float, float, float]]:
    """
    Returns list of (substep_idx, v_mid, a_meas, a_excess_over_drag, applied_brake)
    on consecutive substep pairs while speed > min_speed.
    """
    samples: list[tuple[int, float, float, float, float]] = []
    for i in range(len(rows) - 1):
        r0 = rows[i]
        r1 = rows[i + 1]
        if not is_consecutive_substep(r0, r1):
            continue
        if r0.speed_bps < min_speed or r1.speed_bps < min_speed * 0.5:
            continue
        if require_hsr_brake_min is not None:
            if r0.applied_brake < require_hsr_brake_min - 1e-6 or r0.applied_traction > 1e-6:
                continue
        dt = 0.05 / r0.substep_count
        a_meas = (r0.speed_bps - r1.speed_bps) / dt
        v_mid = 0.5 * (r0.speed_bps + r1.speed_bps)
        # Rapier linear damping baseline: v_{k+1} = v_k / (1 + c * dt) => a_drag ~= c * v / (1 + c * dt)
        a_drag = (universal_drag * v_mid) / (1.0 + universal_drag * dt)
        a_excess = a_meas - a_drag
        samples.append((r0.substep_idx, v_mid, a_meas, a_excess, r0.applied_brake))
    return samples


def check_fault_rows_fail_safe(name: str, rows: list[TelemetryRow], b_min: float) -> tuple[list[str], int]:
    fails: list[str] = []
    residual_traction_count = 0
    for r in rows:
        if r.cmd_status in FAULT_CMD_STATUSES:
            if r.applied_traction > 1e-6:
                residual_traction_count += 1
                fails.append(
                    f"{name}: tick={r.apply_tick} sub={r.substep_idx} status={r.cmd_status} "
                    f"has residual applied_traction={r.applied_traction:.6f} (> 0)"
                )
            if r.applied_brake < b_min - 1e-6:
                fails.append(
                    f"{name}: tick={r.apply_tick} sub={r.substep_idx} status={r.cmd_status} "
                    f"applied_brake={r.applied_brake:.6f} < b_min={b_min:.6f}"
                )
    return fails, residual_traction_count


def check_permit_overrun(name: str, rows: list[TelemetryRow]) -> tuple[list[str], float]:
    fails: list[str] = []
    max_overrun = 0.0
    for r in rows:
        overrun = r.tip_s - r.permit_end_s
        if overrun > max_overrun:
            max_overrun = overrun
        if overrun > EPS:
            fails.append(
                f"{name}: tick={r.apply_tick} sub={r.substep_idx} OVERRUN tip_s={r.tip_s:.4f} > "
                f"permit_end_s={r.permit_end_s:.4f} (excess={overrun:.4f} b)"
            )
            break
    return fails, max_overrun


# -----------------------------------------------------------------------------
# Scenario 0A-T1: Physics Baseline Comparison (3x3 runs)
# -----------------------------------------------------------------------------


def verify_t1(files: list[Path], params: Phase0aParams) -> ScenarioResult:
    res = ScenarioResult(scenario="0A-T1", verdict="PASS", runs_found=len(files))
    by_mode: dict[str, list[tuple[Path, list[TelemetryRow]]]] = {
        "uncontrolled": [],
        "vanilla_brake": [],
        "hsr_protection": [],
    }

    for path in sorted(files):
        lower = path.name.lower()
        mode: str | None = None
        if "uncontrolled" in lower:
            mode = "uncontrolled"
        elif "vanilla" in lower:
            mode = "vanilla_brake"
        elif "hsr" in lower:
            mode = "hsr_protection"
        if mode is None:
            res.inconclusives.append(f"{path.name}: cannot infer 0A-T1 mode (expected uncontrolled/vanilla_brake/hsr_protection)")
            continue
        rows, errs = parse_csv(path)
        if errs:
            res.fails.extend(errs)
            continue
        cont_errs = check_substep_continuity(path.name, rows)
        res.fails.extend(cont_errs)
        by_mode[mode].append((path, rows))

    for mode, entries in by_mode.items():
        if len(entries) < 3:
            res.inconclusives.append(f"0A-T1 ({mode}): found {len(entries)} runs, required >= 3")

    uncontrolled_excess: list[float] = []
    vanilla_excess: list[float] = []
    hsr_excess_all: list[float] = []
    hsr_by_substep: dict[int, list[float]] = {}
    substep_counts: set[int] = set()

    min_init_speed = 0.90 * params.target_test_speed_bps

    for path, rows in by_mode["uncontrolled"]:
        substep_counts.update(r.substep_count for r in rows)
        if max(r.speed_bps for r in rows) < min_init_speed:
            res.inconclusives.append(f"{path.name}: peak speed {max(r.speed_bps for r in rows):.2f} < {min_init_speed:.2f} b/s")
        # Must have zero HSR intervention in uncontrolled mode
        if any(abs(r.applied_brake) > 1e-6 or abs(r.applied_traction) > 1e-6 for r in rows):
            res.fails.append(f"{path.name}: non-zero HSR applied_traction/applied_brake during uncontrolled mode")
        samples = compute_decel_samples(rows, params.universal_drag)
        if not samples:
            res.inconclusives.append(f"{path.name}: insufficient moving samples for uncontrolled baseline")
        else:
            uncontrolled_excess.extend(s[3] for s in samples)

    for path, rows in by_mode["vanilla_brake"]:
        substep_counts.update(r.substep_count for r in rows)
        if max(r.speed_bps for r in rows) < min_init_speed:
            res.inconclusives.append(f"{path.name}: peak speed {max(r.speed_bps for r in rows):.2f} < {min_init_speed:.2f} b/s")
        if any(abs(r.applied_brake) > 1e-6 or abs(r.applied_traction) > 1e-6 for r in rows):
            res.fails.append(f"{path.name}: non-zero HSR applied_traction/applied_brake during vanilla_brake mode")
        samples = compute_decel_samples(rows, params.universal_drag)
        if not samples:
            res.inconclusives.append(f"{path.name}: insufficient moving samples for vanilla_brake baseline")
        else:
            vanilla_excess.extend(s[3] for s in samples)

    double_count_detected = False
    substep_dup_detected = False

    for path, rows in by_mode["hsr_protection"]:
        substep_counts.update(r.substep_count for r in rows)
        if max(r.speed_bps for r in rows) < min_init_speed:
            res.inconclusives.append(f"{path.name}: peak speed {max(r.speed_bps for r in rows):.2f} < {min_init_speed:.2f} b/s")
        fs_fails, _ = check_fault_rows_fail_safe(path.name, rows, params.b_min)
        res.fails.extend(fs_fails)
        overrun_fails, _ = check_permit_overrun(path.name, rows)
        res.fails.extend(overrun_fails)

        samples = compute_decel_samples(rows, params.universal_drag, require_hsr_brake_min=params.b_min)
        if len(samples) < 4:
            res.inconclusives.append(f"{path.name}: too few active HSR braking substeps ({len(samples)})")
            continue

        run_excess = [s[3] for s in samples]
        run_med = statistics.median(run_excess)
        hsr_excess_all.extend(run_excess)
        for sub_idx, _vmid, _ameas, aexc, _abrk in samples:
            hsr_by_substep.setdefault(sub_idx, []).append(aexc)

        sub_cnt = rows[0].substep_count
        # Detector 1: Substep impulse duplication (e.g. applying full tick 0.05s impulse on each substep -> ~2x b_min)
        if sub_cnt >= 2 and run_med >= params.b_min * 1.45:
            substep_dup_detected = True
            res.fails.append(
                f"{path.name}: SUBSTEP_DUPLICATION detected — median decel above drag={run_med:.3f} b/s^2 "
                f"vs expected b_min={params.b_min:.3f} b/s^2 (ratio={run_med / params.b_min:.2f}x, substeps={sub_cnt})"
            )

        # Detector 2: Double-counting with rolling resistance or standard brake
        tol_high = max(0.35, 0.12 * params.b_min)
        if run_med > params.b_min + tol_high and not substep_dup_detected:
            double_count_detected = True
            res.fails.append(
                f"{path.name}: DOUBLE_COUNTING detected — median decel above drag={run_med:.3f} b/s^2 "
                f"exceeds b_min+tol ({params.b_min + tol_high:.3f} b/s^2)"
            )

        # Detector 3: Under-braking (HSR protective brake not achieving b_min)
        tol_low = max(0.35, 0.12 * params.b_min)
        if run_med < params.b_min - tol_low:
            res.fails.append(
                f"{path.name}: UNDER_BRAKING detected — median decel above drag={run_med:.3f} b/s^2 "
                f"< b_min-tol ({params.b_min - tol_low:.3f} b/s^2)"
            )

    # Cross-mode comparison against empirical uncontrolled / vanilla_brake baselines
    med_uncontrolled = statistics.median(uncontrolled_excess) if uncontrolled_excess else None
    med_vanilla = statistics.median(vanilla_excess) if vanilla_excess else None
    med_hsr = statistics.median(hsr_excess_all) if hsr_excess_all else None

    if med_hsr is not None and med_uncontrolled is not None and med_uncontrolled > 0.25:
        if med_hsr >= params.b_min + 0.70 * med_uncontrolled:
            double_count_detected = True
            res.fails.append(
                f"0A-T1 cross-mode: DOUBLE_COUNT_ROLLING — hsr_excess={med_hsr:.3f} >= "
                f"b_min({params.b_min:.2f}) + 0.7*rolling({med_uncontrolled:.3f})"
            )

    if med_hsr is not None and med_vanilla is not None and med_vanilla > 1.0:
        if med_hsr >= params.b_min + 0.50 * med_vanilla:
            double_count_detected = True
            res.fails.append(
                f"0A-T1 cross-mode: DOUBLE_COUNT_VANILLA_BRAKE — hsr_excess={med_hsr:.3f} >= "
                f"b_min({params.b_min:.2f}) + 0.5*vanilla({med_vanilla:.3f})"
            )

    # Uneven per-substep impulse check (e.g. applying full tick only on substep 0 and 0 on substep 1)
    if len(hsr_by_substep) >= 2:
        sub_medians = {k: statistics.median(v) for k, v in hsr_by_substep.items() if len(v) >= 2}
        if len(sub_medians) >= 2:
            spread = max(sub_medians.values()) - min(sub_medians.values())
            if spread > 0.45 * params.b_min:
                substep_dup_detected = True
                res.fails.append(
                    f"0A-T1 substep symmetry: UNEVEN_SUBSTEP_IMPULSE — per-substep excess decel medians={sub_medians}"
                )

    res.metrics = {
        "runs_uncontrolled": len(by_mode["uncontrolled"]),
        "runs_vanilla_brake": len(by_mode["vanilla_brake"]),
        "runs_hsr_protection": len(by_mode["hsr_protection"]),
        "substep_counts": sorted(substep_counts),
        "median_uncontrolled_excess_bps2": round(med_uncontrolled, 4) if med_uncontrolled is not None else None,
        "median_vanilla_excess_bps2": round(med_vanilla, 4) if med_vanilla is not None else None,
        "median_hsr_excess_bps2": round(med_hsr, 4) if med_hsr is not None else None,
        "double_counting": double_count_detected,
        "substep_duplication": substep_dup_detected,
    }
    res.verdict = _finalize_verdict(res)
    return res


# -----------------------------------------------------------------------------
# Scenario 0A-T2: Permit Freeze Regression (10 runs, >= 3 unmanned)
# -----------------------------------------------------------------------------


def verify_t2(files: list[Path], params: Phase0aParams, unmanned_runs_override: set[int]) -> ScenarioResult:
    res = ScenarioResult(scenario="0A-T2", verdict="PASS", runs_found=len(files))
    if len(files) < 10:
        res.inconclusives.append(f"0A-T2: found {len(files)} runs, required >= 10")

    unmanned_count = 0
    max_overrun = 0.0
    max_latency_ticks = 0
    min_stop_margin = math.inf
    min_init_speed = 0.90 * params.target_test_speed_bps
    max_allowed_latency_ticks = int(round(params.tau / 0.05))

    for path in sorted(files):
        rows, errs = parse_csv(path)
        if errs:
            res.fails.extend(errs)
            continue
        res.fails.extend(check_substep_continuity(path.name, rows))

        run_num = _extract_run_number(path.name)
        if "unmanned" in path.name.lower() or (run_num is not None and run_num in unmanned_runs_override):
            unmanned_count += 1

        peak_speed = max(r.speed_bps for r in rows)
        if peak_speed < min_init_speed:
            res.inconclusives.append(f"{path.name}: peak speed {peak_speed:.2f} < {min_init_speed:.2f} b/s")

        fs_fails, _ = check_fault_rows_fail_safe(path.name, rows, params.b_min)
        res.fails.extend(fs_fails)

        overrun_fails, run_overrun = check_permit_overrun(path.name, rows)
        max_overrun = max(max_overrun, run_overrun)
        res.fails.extend(overrun_fails)

        # Verify traction == 0 whenever HSR braking is active
        for r in rows:
            if r.applied_brake > 1e-6 and r.applied_traction > 1e-6:
                res.fails.append(
                    f"{path.name}: tick={r.apply_tick} simultaneous applied_traction={r.applied_traction:.4f} "
                    f"and applied_brake={r.applied_brake:.4f}"
                )
                break

        # Detect envelope entry -> brake onset latency
        # Envelope entry: first row where moving train satisfies speed_bps > env_v (or required_stop > d_ready)
        breach_tick: int | None = None
        brake_tick: int | None = None
        for r in rows:
            v = r.speed_bps
            v_brk = v + params.residual_accel_during_delay * params.tau
            d_delay = v * params.tau + 0.5 * params.residual_accel_during_delay * (params.tau ** 2)
            d_stop = d_delay + (v_brk ** 2) / (2.0 * params.b_min) + params.margin_m
            envelope_breached = (v > 1.0) and (r.d_ready < d_stop or v > r.env_v + 0.5)
            if breach_tick is None and envelope_breached:
                breach_tick = r.apply_tick
            if breach_tick is not None and brake_tick is None:
                if r.applied_brake >= params.b_min - 1e-6 and r.applied_traction <= 1e-6:
                    brake_tick = r.apply_tick
                    break

        if breach_tick is None:
            res.inconclusives.append(f"{path.name}: train never reached stopping envelope (freeze_permit not triggered?)")
        elif brake_tick is None:
            res.fails.append(f"{path.name}: envelope breached at tick={breach_tick} but protective brake never engaged")
        else:
            latency_ticks = max(0, brake_tick - breach_tick)
            max_latency_ticks = max(max_latency_ticks, latency_ticks)
            if latency_ticks > max_allowed_latency_ticks:
                res.fails.append(
                    f"{path.name}: brake onset latency {latency_ticks} ticks ({latency_ticks * 0.05:.3f}s) "
                    f"> tau={params.tau:.3f}s ({max_allowed_latency_ticks} ticks)"
                )

        # Complete stop before boundary
        tail_rows = rows[-max(2, rows[-1].substep_count) :]
        final_speed = min(r.speed_bps for r in tail_rows)
        if final_speed > params.stop_speed_threshold_bps:
            res.fails.append(
                f"{path.name}: did not reach complete stop (final speed={final_speed:.4f} > {params.stop_speed_threshold_bps})"
            )
        stop_margin = rows[-1].permit_end_s - rows[-1].tip_s
        min_stop_margin = min(min_stop_margin, stop_margin)
        if stop_margin < -EPS:
            res.fails.append(f"{path.name}: stopped past permit_end_s (margin={stop_margin:.4f} b)")

    if unmanned_count < 3:
        res.inconclusives.append(
            f"0A-T2: identified {unmanned_count} unmanned runs, required >= 3 "
            "(name files with 'unmanned' e.g. 0A-T2_unmanned_run1.csv or pass --unmanned-runs)"
        )

    res.metrics = {
        "total_runs": len(files),
        "unmanned_runs": unmanned_count,
        "max_overrun_b": round(max_overrun, 4),
        "max_latency_ticks": max_latency_ticks,
        "min_stop_margin_b": round(min_stop_margin, 4) if math.isfinite(min_stop_margin) else None,
    }
    res.verdict = _finalize_verdict(res)
    return res


# -----------------------------------------------------------------------------
# Scenario 0A-T3: Command Drop / Expiration (6 runs: 3 cruise + 3 decel)
# -----------------------------------------------------------------------------


def verify_t3(files: list[Path], params: Phase0aParams) -> ScenarioResult:
    res = ScenarioResult(scenario="0A-T3", verdict="PASS", runs_found=len(files))
    if len(files) < 6:
        res.inconclusives.append(f"0A-T3: found {len(files)} runs, required >= 6 (3 cruise + 3 decel)")

    cruise_runs = 0
    decel_runs = 0
    total_residual_traction = 0
    max_overrun = 0.0

    for path in sorted(files):
        rows, errs = parse_csv(path)
        if errs:
            res.fails.extend(errs)
            continue
        res.fails.extend(check_substep_continuity(path.name, rows))

        drop_indices = [i for i, r in enumerate(rows) if r.cmd_status in {"MISS", "EXPIRED"}]
        if not drop_indices:
            res.inconclusives.append(f"{path.name}: no MISS/EXPIRED rows found (drop_cmd not injected?)")
            continue

        # Classify cruise vs decel (prefer filename tag; otherwise inspect braking state right before drop)
        lower = path.name.lower()
        first_drop_idx = drop_indices[0]
        if "cruise" in lower:
            cruise_runs += 1
        elif "decel" in lower:
            decel_runs += 1
        else:
            pre_brake = first_drop_idx > 0 and rows[first_drop_idx - 1].applied_brake >= params.b_min - 1e-6
            if pre_brake:
                decel_runs += 1
            else:
                cruise_runs += 1

        fs_fails, residual_cnt = check_fault_rows_fail_safe(path.name, rows, params.b_min)
        total_residual_traction += residual_cnt
        res.fails.extend(fs_fails)

        overrun_fails, run_overrun = check_permit_overrun(path.name, rows)
        max_overrun = max(max_overrun, run_overrun)
        res.fails.extend(overrun_fails)

        # Must reach complete stop before permit_end_s
        tail_rows = rows[-max(2, rows[-1].substep_count) :]
        final_speed = min(r.speed_bps for r in tail_rows)
        if final_speed > params.stop_speed_threshold_bps:
            res.fails.append(
                f"{path.name}: did not reach complete stop after drop_cmd (final speed={final_speed:.4f})"
            )

    if cruise_runs < 3:
        res.inconclusives.append(f"0A-T3: cruise runs={cruise_runs}, required >= 3")
    if decel_runs < 3:
        res.inconclusives.append(f"0A-T3: decel runs={decel_runs}, required >= 3")

    res.metrics = {
        "total_runs": len(files),
        "cruise_runs": cruise_runs,
        "decel_runs": decel_runs,
        "residual_traction_events": total_residual_traction,
        "max_overrun_b": round(max_overrun, 4),
    }
    res.verdict = _finalize_verdict(res)
    return res


# -----------------------------------------------------------------------------
# Scenario 0A-T4: Generation Change & Post-Stop Departure Lockout (6 runs)
# -----------------------------------------------------------------------------


def verify_t4(files: list[Path], params: Phase0aParams) -> ScenarioResult:
    res = ScenarioResult(scenario="0A-T4", verdict="PASS", runs_found=len(files))
    if len(files) < 6:
        res.inconclusives.append(f"0A-T4: found {len(files)} runs, required >= 6 (3 moving + 3 stopped)")

    moving_runs = 0
    stopped_runs = 0
    pre_reacquire_departures = 0
    tier1_lost_events = 0

    for path in sorted(files):
        rows, errs = parse_csv(path)
        if errs:
            res.fails.extend(errs)
            continue
        res.fails.extend(check_substep_continuity(path.name, rows))

        mismatch_indices = [i for i, r in enumerate(rows) if r.cmd_status == "GEN_MISMATCH"]
        if not mismatch_indices:
            res.inconclusives.append(f"{path.name}: no GEN_MISMATCH rows found (bump_gen not triggered?)")
            continue

        first_mm_idx = mismatch_indices[0]
        lower = path.name.lower()
        if "moving" in lower:
            moving_runs += 1
        elif "stopped" in lower:
            stopped_runs += 1
        else:
            if rows[first_mm_idx].speed_bps > params.stop_speed_threshold_bps * 4.0:
                moving_runs += 1
            else:
                stopped_runs += 1

        # 1. Fail-safe on all GEN_MISMATCH (and any fault) rows
        fs_fails, _ = check_fault_rows_fail_safe(path.name, rows, params.b_min)
        res.fails.extend(fs_fails)

        overrun_fails, _ = check_permit_overrun(path.name, rows)
        res.fails.extend(overrun_fails)

        old_gen = rows[first_mm_idx].cmd_gen

        # Find first stopped row at or after first GEN_MISMATCH
        first_stopped_idx: int | None = None
        for i in range(first_mm_idx, len(rows)):
            if rows[i].speed_bps <= params.stop_speed_threshold_bps:
                first_stopped_idx = i
                break

        if first_stopped_idx is None:
            res.fails.append(f"{path.name}: train never came to a stop after GEN_MISMATCH")
            continue

        # Find generation re-establishment + valid permit recovery point:
        # first row after first_stopped_idx where cmd_status == OK and cmd_gen > old_gen and d_ready > margin_m
        reestablish_idx: int | None = None
        for i in range(first_stopped_idx, len(rows)):
            r = rows[i]
            if r.cmd_status == "OK" and r.cmd_gen > old_gen and r.d_ready > params.margin_m + 1.0:
                reestablish_idx = i
                break

        # 2. Tier 1 retention during stop & 3. 100% suppression before re-establishment + permit re-acquisition
        lock_end_idx = reestablish_idx if reestablish_idx is not None else len(rows)
        stopped_tip_s = rows[first_stopped_idx].tip_s
        for i in range(first_stopped_idx, lock_end_idx):
            r = rows[i]
            if r.effective_loaded_chunks <= 0:
                tier1_lost_events += 1
                res.fails.append(
                    f"{path.name}: tick={r.apply_tick} effective_loaded_chunks={r.effective_loaded_chunks} "
                    "(Tier 1 carriage occupancy not retained after stop)"
                )
                break
            # Any premature departure before re-establishment & permit re-acquisition is an immediate FAIL
            if r.applied_traction > 1e-6 or r.speed_bps > max(0.25, params.stop_speed_threshold_bps * 5.0) or (
                r.tip_s - stopped_tip_s > 0.25
            ):
                pre_reacquire_departures += 1
                res.fails.append(
                    f"{path.name}: tick={r.apply_tick} PRE_REACQUIRE_DEPARTURE detected before gen re-establishment "
                    f"(status={r.cmd_status}, cmd_gen={r.cmd_gen}, speed={r.speed_bps:.3f}, "
                    f"traction={r.applied_traction:.3f}, d_tip={r.tip_s - stopped_tip_s:.3f})"
                )
                break

        # 4. Normal departure after re-establishment + forward permit re-acquisition
        if reestablish_idx is None:
            res.inconclusives.append(
                f"{path.name}: generation re-establishment (cmd_status=OK, cmd_gen>{old_gen}) not observed in log"
            )
        else:
            post_rows = rows[reestablish_idx:]
            max_post_speed = max(r.speed_bps for r in post_rows)
            delta_post_tip = post_rows[-1].tip_s - post_rows[0].tip_s
            if max_post_speed < 0.5 and delta_post_tip < 0.5:
                res.fails.append(
                    f"{path.name}: failed to depart after generation re-establishment "
                    f"(max_post_speed={max_post_speed:.3f}, delta_tip_s={delta_post_tip:.3f})"
                )

    if moving_runs < 3:
        res.inconclusives.append(f"0A-T4: moving runs={moving_runs}, required >= 3")
    if stopped_runs < 3:
        res.inconclusives.append(f"0A-T4: stopped runs={stopped_runs}, required >= 3")

    res.metrics = {
        "total_runs": len(files),
        "moving_runs": moving_runs,
        "stopped_runs": stopped_runs,
        "pre_reacquire_departures": pre_reacquire_departures,
        "tier1_lost_events": tier1_lost_events,
    }
    res.verdict = _finalize_verdict(res)
    return res


# -----------------------------------------------------------------------------
# Scenario 0A-T5: Budget Exhaustion & Effective Loaded Chunks (3 runs)
# -----------------------------------------------------------------------------


def verify_t5(files: list[Path], params: Phase0aParams) -> ScenarioResult:
    res = ScenarioResult(scenario="0A-T5", verdict="PASS", runs_found=len(files))
    if len(files) < 3:
        res.inconclusives.append(f"0A-T5: found {len(files)} runs, required >= 3")

    max_effective_chunks = 0
    max_overrun = 0.0
    sticky_revocations = 0
    min_init_speed = 0.90 * params.target_test_speed_bps

    for path in sorted(files):
        rows, errs = parse_csv(path)
        if errs:
            res.fails.extend(errs)
            continue
        res.fails.extend(check_substep_continuity(path.name, rows))

        if max(r.speed_bps for r in rows) < min_init_speed:
            res.inconclusives.append(
                f"{path.name}: peak speed {max(r.speed_bps for r in rows):.2f} < {min_init_speed:.2f} b/s"
            )

        fs_fails, _ = check_fault_rows_fail_safe(path.name, rows, params.b_min)
        res.fails.extend(fs_fails)

        overrun_fails, run_overrun = check_permit_overrun(path.name, rows)
        max_overrun = max(max_overrun, run_overrun)
        res.fails.extend(overrun_fails)

        # Effective loaded chunks must be positive and recorded every row
        for r in rows:
            if r.effective_loaded_chunks <= 0:
                res.fails.append(f"{path.name}: tick={r.apply_tick} effective_loaded_chunks={r.effective_loaded_chunks} <= 0")
                break
            max_effective_chunks = max(max_effective_chunks, r.effective_loaded_chunks)

        # Sticky Permit check: permit_end_s must NOT jump backward while train approaches permit end
        # (tolerate <= 1.0 b quantization from discrete track walk; chunk revocation drops >= 12-16 b)
        for i in range(len(rows) - 1):
            r0 = rows[i]
            r1 = rows[i + 1]
            if r0.speed_bps > params.stop_speed_threshold_bps:
                drop = r0.permit_end_s - r1.permit_end_s
                if drop > 2.0:
                    sticky_revocations += 1
                    res.fails.append(
                        f"{path.name}: tick={r1.apply_tick} STICKY_PERMIT_REVOKED — permit_end_s shrank by "
                        f"{drop:.3f} b ({r0.permit_end_s:.3f} -> {r1.permit_end_s:.3f})"
                    )
                    break

        # Complete stop before permit_end_s
        tail_rows = rows[-max(2, rows[-1].substep_count) :]
        final_speed = min(r.speed_bps for r in tail_rows)
        if final_speed > params.stop_speed_threshold_bps:
            res.fails.append(
                f"{path.name}: did not reach complete stop under budget cap (final speed={final_speed:.4f})"
            )

    res.metrics = {
        "total_runs": len(files),
        "max_effective_loaded_chunks": max_effective_chunks,
        "max_overrun_b": round(max_overrun, 4),
        "sticky_permit_revocations": sticky_revocations,
    }
    res.verdict = _finalize_verdict(res)
    return res


# -----------------------------------------------------------------------------
# Server Log Check
# -----------------------------------------------------------------------------

SERVER_LOG_FAIL_PATTERNS = [
    re.compile(r"ServerHangWatchdog", re.IGNORECASE),
    re.compile(r"A single server tick took .* considered it dead", re.IGNORECASE),
    re.compile(r"This crash report has been saved", re.IGNORECASE),
    re.compile(r"Deadlock", re.IGNORECASE),
    re.compile(r"FATAL", re.IGNORECASE),
    re.compile(r"(com\.example\.bullettrain|com\.lycoris\.loconautics|dev\.ryanhcode\.sable).*Exception", re.IGNORECASE),
    re.compile(r"Exception.*(bullet_train|loconautics|sable)", re.IGNORECASE),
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


# -----------------------------------------------------------------------------
# Helpers & Orchestration
# -----------------------------------------------------------------------------


def _extract_run_number(filename: str) -> int | None:
    m = re.search(r"_run(\d+)\.csv$", filename, re.IGNORECASE)
    return int(m.group(1)) if m else None


def _finalize_verdict(res: ScenarioResult) -> str:
    if res.fails:
        return "FAIL"
    if res.inconclusives:
        return "INCONCLUSIVE"
    return "PASS"


def discover_scenario_files(logs_dir: Path) -> dict[str, list[Path]]:
    groups: dict[str, list[Path]] = {
        "0A-T1": [],
        "0A-T2": [],
        "0A-T3": [],
        "0A-T4": [],
        "0A-T5": [],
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


def render_markdown_summary(
    overall: str,
    results: dict[str, ScenarioResult],
    server_log_issues: list[str],
    params: Phase0aParams,
) -> str:
    t1 = results["0A-T1"]
    t2 = results["0A-T2"]
    t3 = results["0A-T3"]
    t4 = results["0A-T4"]
    t5 = results["0A-T5"]

    substeps = t1.metrics.get("substep_counts") or ["?"]
    lines = [
        "## Phase 0A 検証サマリー",
        f"- 判定: {overall}",
        f"- パラメータ: b_min={params.b_min} b/s^2 / tau={params.tau} s / margin_m={params.margin_m} b / target={params.target_test_speed_bps} b/s / universal_drag={params.universal_drag}",
        f"- 実測物理仕様: 1 game tick = {substeps[0]} substeps / 物理境界フック = ForgeSablePrePhysicsTickEvent (HIGH + LOW) / コライダー準備 = 推定 +2 tick",
        f"- 0A-T1 (ベースライン 3x3回): {t1.verdict}（二重計上: {'あり' if t1.metrics.get('double_counting') else 'なし'}、重複適用: {'あり' if t1.metrics.get('substep_duplication') else 'なし'}）",
        f"- 0A-T2 (許可延伸停止 {t2.metrics.get('total_runs', 0)}回 / うち無人 {t2.metrics.get('unmanned_runs', 0)}回): {t2.verdict}（最大超過: {t2.metrics.get('max_overrun_b', 0)} b、最大遅延: {t2.metrics.get('max_latency_ticks', 0)} tick、最小停止余裕: {t2.metrics.get('min_stop_margin_b', 'N/A')} b）",
        f"- 0A-T3 (指令欠落 {t3.metrics.get('total_runs', 0)}回): {t3.verdict}（旧駆動残留: {t3.metrics.get('residual_traction_events', 0)}件）",
        f"- 0A-T4 (世代変更・再発車抑止 {t4.metrics.get('total_runs', 0)}回): {t4.verdict}（許可前発車: {t4.metrics.get('pre_reacquire_departures', 0)}件）",
        f"- 0A-T5 (予算枯渇 {t5.metrics.get('total_runs', 0)}回): {t5.verdict}（最大実効ロードチャンク数: {t5.metrics.get('max_effective_loaded_chunks', 0)}）",
        f"- サーバーログ異常検知: {len(server_log_issues)}件",
    ]
    return "\n".join(lines) + "\n"


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Verify Create : Bullet Train Phase 0A CSV logs (0A-T1..0A-T5).")
    parser.add_argument("--logs-dir", type=Path, default=Path("run/logs/bullet_train/phase0a"))
    parser.add_argument("--config", type=Path, default=Path("run/config/bullet_train-phase0a.toml"))
    parser.add_argument("--server-log", type=Path, default=None, help="Optional Dedicated Server latest.log path")
    parser.add_argument("--b-min", type=float, default=None)
    parser.add_argument("--tau", type=float, default=None)
    parser.add_argument("--margin-m", type=float, default=None)
    parser.add_argument("--target-speed", type=float, default=None)
    parser.add_argument("--universal-drag", type=float, default=DEFAULT_UNIVERSAL_DRAG)
    parser.add_argument(
        "--unmanned-runs",
        type=str,
        default="",
        help="Comma-separated 0A-T2 run numbers executed unmanned (e.g. '8,9,10') if filenames omit 'unmanned'",
    )
    parser.add_argument("--json-out", type=Path, default=None)
    parser.add_argument("--summary-out", type=Path, default=None)
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv if argv is not None else sys.argv[1:])
    params = load_params(args.config, args)

    unmanned_override: set[int] = set()
    if args.unmanned_runs.strip():
        for part in args.unmanned_runs.split(","):
            part = part.strip()
            if part.isdigit():
                unmanned_override.add(int(part))

    groups = discover_scenario_files(args.logs_dir)
    results = {
        "0A-T1": verify_t1(groups["0A-T1"], params),
        "0A-T2": verify_t2(groups["0A-T2"], params, unmanned_override),
        "0A-T3": verify_t3(groups["0A-T3"], params),
        "0A-T4": verify_t4(groups["0A-T4"], params),
        "0A-T5": verify_t5(groups["0A-T5"], params),
    }

    server_log_issues = check_server_log(args.server_log)

    any_fail = bool(server_log_issues) or any(r.verdict == "FAIL" for r in results.values())
    any_inconclusive = any(r.verdict == "INCONCLUSIVE" for r in results.values())
    if any_fail:
        overall = "FAIL"
        exit_code = 1
    elif any_inconclusive:
        overall = "INCONCLUSIVE"
        exit_code = 2
    else:
        overall = "PASS"
        exit_code = 0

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
