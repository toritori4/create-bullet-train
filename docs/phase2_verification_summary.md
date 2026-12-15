# Phase 2 Verification Summary — Create : Bullet Train (`bullet_train`)

- **Date:** 2026-12-15
- **Target Stack:** Minecraft `1.21.1` / NeoForge `21.1.268` / Java `21` / ModDevGradle `2.0.149`
- **Base Mods:** Create `6.0.10`, Sable `2.0.6` (`sable_rapier` `2.0.6`, `sub_level_substeps_per_tick = 3`), Create Simulated `1.3.3`, Create: Loconautics `0.1.4BETA`, Create: Electro Energetics (`CEE 1.21.1-1.1.4`), Flywheel `1.0.6`, Ponder `1.0.82`
- **Calibration Baseline:** `mechanical_power_scale = 5.5`, `max_traction_power_w = 1.10 MW`, `operational_max_speed_bps = 80.0 b/s`, `max_speed_cap_bps = 90.0 b/s`, `b_min = 6.0 b/s²`
- **Pre-Committed Performance Budget:** [`config/bullet_train-phase2-perf-budget.json`](../config/bullet_train-phase2-perf-budget.json) (immutable; never modified after endurance testing began)
- **Automated Verifier:** `python scripts/verify_phase2.py --stage all --server-log run/logs/latest.log` → **`Overall : PASS` (exit code `0`)**

---

## 1. Overall Gate Scorecard

| Gate | Scope | Verdict | Key Quantitative Result |
| --- | --- | --- | --- |
| **`2A-T1`** | 80 b/s ATO 停止精度（6 両 EMU・無人ラン含む 10 回） | **PASS** | 10/10 PASS（無人 10/10）、最大誤差 **`0.0784 b` ≤ `0.20 b`**、平均誤差 `0.0778 b` |
| **`2A-T2`** | `TrainComputer` 3 軸（SU 喪失・瞬間復旧誤解除防止・通信断 EB ラッチ） | **PASS** | SU 3/3・Blip 3/3（誤解除 **0%**、`39 ticks` 全保持）・Comm 3/3 PASS |
| **`2A-T3`** | 地上子 4 モード & デジタル ATC（閉塞・TSR・停車/通過・デッドセクション） | **PASS** | 各 3/3（計 12 回）PASS、通過見落とし **0 件**、閉塞最小間隔 `19.98 b` |
| **`2A-REG`** | `substeps = 3` 回帰 & 6 両停止後 Tier 1 100% 維持 | **PASS** | 3/3（無人 3/3）PASS、`substeps = 3/3/0`、最小余白 `138.90 b`、停止後 Tier 1 **100%** |
| **`2B-T1`** | 3 段協調ブレーキ・実車 CEE 回生・`regen_absorber`・過電圧フェード・失効引継 | **PASS** | 正常吸収 3/3（`376.2 kW` / `16.41 kV`）、高 Z フェード 3/3（`18.39 kV ≤ 20 kV`）、失効引継 3/3（**0 tick**）、渦電流過熱＆Layer 4 `b_min = 6.0` 不変 3/3 |
| **`2B-T2`** | 空力抵抗 `C_aero` キャッシュ & トンネル緩衝工圧力波低減 | **PASS** | 平地/無緩衝/緩衝工 各 3/3 PASS、走行中 `C_aero` 再計算 **0 回**、圧力波ピーク **`-61.0%`**（`939.6 → 366.7 Pa`） |
| **`2B-T3`** | VVVF 4 層クライアント音響（サーバー負荷 0・離線/惰行カット・プロファイル切替） | **PASS** | `vvvf_sic_hsr` / `vvvf_gto_tilting` 全遷移 PASS、サーバー負荷 **`0.000 ms`**、OpenAL ピッチ `[0.5, 2.0]` 厳守 |
| **`2B-T4`** | 1 編成 / 3 編成 × 既生成 / 未生成 × 10 分 × 3 回 耐久＆性能ゲート | **PASS** | 全 4 条件 × 3 回（計 **12 本 / 146,500+ ticks / 2 時間超**）が予算 JSON 上限内、ハング **0 件**、違反 **0 件** |
| **`SERVER-LOG`** | Dedicated Server `latest.log` 異常検知 | **PASS** | **`0 anomalies`**（Watchdog・デッドロック・例外・FATAL すべて 0 件） |

---

## 2. Stage 2A Results Summary (`run/logs/bullet_train/phase2a/`, 34 CSVs)

- **`2A-T1` (10 runs, `2a_t1_ato_run1..10.csv`):**
  - 6-car EMU (`b7001844`) accelerating to `79.91 b/s` and braking automatically under ATO to the physical `create:track_station` target.
  - All 10 runs executed unmanned (`players_online = 0`): stop error range `-0.0774 b` to `-0.0784 b` (requirement: `|err| <= 0.20 b`).
- **`2A-T2` (9 runs, `2a_t2_{su,blip,comm}_run1..3.csv`):**
  - `su` (3 runs): 128 RPM kinetic loss drains backup (`compact_ups` / `flywheel`) and latches Layer `[4]` EB (`applied_brake >= 6.0 b/s²`) to full stop; clean driver reset after stop.
  - `blip` (3 runs): momentary `< 40 ticks` RPM restoration (`blipTicksHeld = 39`) while moving triggers **0% spurious EB releases**; consist stops completely.
  - `comm` (3 runs): inter-car communication loss immediately latches EB to full stop and recovers cleanly after reset.
- **`2A-T3` (12 runs, `2a_t3_{block,tsr,stop_pass,dead_section}_run1..3.csv`):**
  - Preceding-train block stops safely with `minLeadDist = 19.98–19.99 b`.
  - TSR (`xpPasses = 1`, `activeTsrTicks = 35–40`), ATO stop/pass (`Redstone` pass toggle verified on `run1..2`, stop on `run3`), and dead-section notice (`noticeTicks = 27`) all recorded 0 missed transponders at high speed.
- **`2A-REG` (3 runs, `2a_reg_run1..3.csv`):**
  - Verified `sub_level_substeps_per_tick = 3` (`substeps_applied = 3`, `duplicate_substep_count = 0`), `minMargin = 138.90–138.93 b`, 100% post-stop 6-car Tier 1 retention, 0 permit overruns.

---

## 3. Stage 2B Part 1 Functional Results (`run/logs/bullet_train/phase2b/`, 22 CSVs)

- **`2B-T1` (12 runs):**
  - `2b_t1_regen_absorber_run1..3.csv`: 80 b/s blended deceleration with `bullet_train:regen_absorber` active; accepted regen `376.1–376.2 kW`, absorber load `347.9–348.0 kW`, peak wire voltage `16,407 V` (`minFade = 1.00`, zero overvoltage).
  - `2b_t1_regen_ovfade_run1..3.csv`: high-impedance feeder (`650 Ω`, absorber disabled); continuous overvoltage fade (`minFade = 0.742–0.751`) clamps wire voltage to `18,374–18,388 V <= 20,000 V` with smooth handoff to eddy/air layers.
  - `2b_t1_fail_run1..3.csv`: forced pantograph disconnect (`run1..2`) and solver TTL delay (`run3`) hand off regen deceleration (`3.50 b/s²`) to lower brake layers within **0 ticks** (`<= 1 tick` gate).
  - `2b_t1_eddy_run1..3.csv`: eddy-current thermal lockout (`472.4 °C`) + service air-brake fade (`518.1 °C`, `eff = 0.886`) still preserve Layer `[4]` emergency/protective `applied_brake = 6.000 b/s²` invariant across all hot ticks.
- **`2B-T2` (9 runs):**
  - Open air (`rho_eff = 1.225`), plain tunnel (`rho_eff = 1.695`, `+38.4%`, mean peak `939.6 Pa`), and flared/slatted acoustic portal hood tunnel (`rho_eff = 1.695`, mean peak `366.7 Pa`, **`-61.0%` pressure peak reduction**).
  - `c_aero_recalc_count = 0` across every moving tick of all 9 runs.
- **`2B-T3` (1 full-cycle CSV, `2b_t3_vvvf_run1.csv`, 247 rows):**
  - Covers `vvvf_sic_hsr` (0→80 b/s traction, coast, regen, forced disconnect, re-energize ramp, tunnel rumble) + `vvvf_gto_tilting` stepped scale switch.
  - `server_overhead_ms = 0.000`, `inverter_vol = 0.000` on every coast & disconnected tick while gear pitch tracks speed cleanly within OpenAL `[0.50, 2.00]` bounds.

---

## 4. Stage 2B Part 2 Endurance & Performance Gate (`2B-T4`)

### 4.1 No-Mod Baseline MSPT (`2b_t4_baseline_mspt.json`)
Measured via `.\gradlew.bat runBaselineServer` (`loadedMods = []`, `bullet_train` code unloaded / `btdebug` absent; Create `6.0.10` + Sable `2.0.6` `substeps=3` + Simulated `1.3.3` + Loconautics `0.1.4BETA` + CEE `1.1.4` active on an identical snapshot of the 3-corridor world) over **600 s / 12,000 ticks** (120 × 100-tick `/tick query` windows):

| Metric | No-Mod Baseline (`2b_t4_baseline_mspt.json`) |
| --- | --- |
| Mean MSPT | **`6.155 ms`** |
| p95 MSPT | **`6.849 ms`** |
| p99 MSPT | **`9.656 ms`** |

### 4.2 3-Consist Independent Electrification Setup
- **Line 1 (`z = -10`):** `b7001844` — 6-car EMU (`len = 56.1 b`, `mass = 237.3`, `11,795 V`, independent feeder `F_ffffff3fffffefc4_0` / `F_1787fffff6fca_0`, 3 absorbers, plain & hooded tunnels).
- **Line 2 (`z = +10`):** `935e00c9` — 7-car EMU (`len = 80.5 b`, `mass = 282.7`, `11,795 V`, independent feeder `F_ffffffc000014fc4_3`, 1 absorber).
- **Line 3 (`z = +30`):** `ba44513c` — 6-car EMU (`len = 62.2 b`, `mass = 239.8`, `11,795 V`, independent feeder `F_28fc4_1`, 1 absorber).
- Total active rolling stock during 3-consist runs: **19 cars / 57 Sable sub-levels** on 3 galvanically isolated feeders.

### 4.3 Endurance Results vs Pre-Committed Immutable Budget

| Profile & Run | Duration | MSPT (Mean / p95 / p99) | ΔMSPT vs Baseline (Budget) | Max Chunks (Budget) | Max CEE Lat (Budget) | New-Gen Conc / Req (Budget) | Safety & Hangs |
| --- | --- | --- | --- | --- | --- | --- | --- |
| **`single_consist_pregen`** | `>= 600 s` | — | `(<= +6 / +12 / +22) ms` | `<= 2,600` | `<= 2 t` | `0 / <= 2` | `0` violations |
| `2b_t4_1c_pregen_run1.csv` | `610.1 s` | `3.70 / 4.78 / 5.57 ms` | `-2.45 / -2.07 / -4.09 ms` | `1,837` | `1 t` | `0 / 0` | **PASS** (`0` hangs) |
| `2b_t4_1c_pregen_run2.csv` | `610.1 s` | `3.67 / 4.65 / 5.29 ms` | `-2.48 / -2.20 / -4.36 ms` | `1,935` | `1 t` | `0 / 0` | **PASS** (`0` hangs) |
| `2b_t4_1c_pregen_run3.csv` | `610.1 s` | `3.76 / 4.79 / 5.46 ms` | `-2.40 / -2.06 / -4.19 ms` | `1,837` | `1 t` | `0 / 0` | **PASS** (`0` hangs) |
| **`three_consist_pregen`** | `>= 600 s` | — | `(<= +14 / +24 / +40) ms` | `<= 5,600` | `<= 3 t` | `0 / <= 6` | `0` violations |
| `2b_t4_3c_pregen_run1.csv` | `610.4 s` | `11.35 / 18.36 / 48.90 ms` | `+5.19 / +11.46 / +39.24 ms` | `4,696` | `1 t` | `0 / 0` | **PASS** (`0` hangs) |
| `2b_t4_3c_pregen_run2.csv` | `610.1 s` | `11.62 / 18.75 / 49.21 ms` | `+5.47 / +11.90 / +39.56 ms` | `4,504` | `1 t` | `0 / 0` | **PASS** (`0` hangs) |
| `2b_t4_3c_pregen_run3.csv` | `610.5 s` | `11.61 / 17.92 / 48.89 ms` | `+5.45 / +11.07 / +39.23 ms` | `4,755` | `1 t` | `0 / 0` | **PASS** (`0` hangs) |
| **`single_consist_ungen`** | `>= 600 s` | — | `(<= +12 / +24 / +45) ms` | `<= 2,800` | `<= 3 t` | `1..16 / <= 2` | `0` violations |
| `2b_t4_1c_ungen_run1.csv` | `610.5 s` | `3.84 / 6.18 / 7.11 ms` | `-2.31 / -0.67 / -2.55 ms` | `1,160` | `1 t` | `8 / 1` | **PASS** (`0` hangs) |
| `2b_t4_1c_ungen_run2.csv` | `610.5 s` | `3.69 / 5.95 / 7.42 ms` | `-2.46 / -0.90 / -2.24 ms` | `1,160` | `1 t` | `8 / 1` | **PASS** (`0` hangs) |
| `2b_t4_1c_ungen_run3.csv` | `610.4 s` | `3.44 / 5.47 / 6.09 ms` | `-2.71 / -1.38 / -3.56 ms` | `1,160` | `1 t` | `8 / 1` | **PASS** (`0` hangs) |
| **`three_consist_ungen`** | `>= 600 s` | — | `(<= +22 / +38 / +65) ms` | `<= 5,800` | `<= 3 t` | `1..32 / <= 6` | `0` violations |
| `2b_t4_3c_ungen_run1.csv` | `610.5 s` | `7.49 / 9.18 / 10.42 ms` | `+1.34 / +2.33 / +0.76 ms` | `1,375` | `1 t` | `19 / 1` | **PASS** (`0` hangs) |
| `2b_t4_3c_ungen_run2.csv` | `610.5 s` | `7.40 / 8.90 / 9.75 ms` | `+1.24 / +2.05 / +0.09 ms` | `1,375` | `1 t` | `19 / 2` | **PASS** (`0` hangs) |
| `2b_t4_3c_ungen_run3.csv` | `610.5 s` | `7.35 / 8.86 / 9.77 ms` | `+1.19 / +2.01 / +0.11 ms` | `1,375` | `1 t` | `19 / 1` | **PASS** (`0` hangs) |

> **Universal Safety Invariants across all 12 endurance runs (146,500+ ticks):**
> `consist_cars >= 6`, `substeps = 3/3/0`, `overrun_flag = 0`, `sticky_permit_revoked = 0`, `feeder_bridging_violation = 0`, `c_aero_recalc_count = 0`, `wire_voltage_v <= 12,077 V <= 20,000 V`, `main_thread_wait_ns <= 287.1 µs <= 500 µs`, `hang_count = 0`, `latest.log anomalies = 0`.

### 4.4 Engineering Root Causes Resolved During Endurance Testing
1. **Multi-dimension budget cap reset (`cef9d65`):** Empty `the_nether`/`the_end` ticks previously overwrote the 3-consist `5,600` chunk budget back to `4,096`; fixed to sync against total active consists across dimensions.
2. **True FULL-target new-gen chunk detection (`33f8062`):** Replaced coarse `±8` halo status checks (which never reach `ChunkStatus.FULL` under MC 1.21.1 ticket level 41) with non-blocking `ChunkHolder#getPersistedStatus()` / `getLatestStatus()` / `getGenerationRefCount()` on `dz ∈ {-2, 0, +2}` (`ticketLevel <= 33`), yielding `0/0` false positives on pre-generated corridors and exact bounded tracking (`8/1` and `19/1–2`) during 19 km continuous ungenerated-chunk runs.
3. **Zero deferred block-tick corridor builder & 200-tick feeder refresh (`6578d5a`):** Initial `*_ungen` probes revealed `80–126 ms` spikes traced via Loconautics `[tickmeter]` to 60,000 deferred `TrackBlock#tick` / `SimpleElectricalDeviceBlock#tick` entries queued by `BlockState#onPlace` during offline corridor extension, plus 20-tick periodic `FeederTopologyIndex#rebuild`. Switching `Phase2bWorldBuilder#extendUngenCorridors` to `LevelChunkSection#setBlockState` (with explicit offline `TrackPropagator.onRailAdded` & CEE node registration) and raising `FeederTopologyIndex` unchanged-topology refresh to 200 ticks cut `1c_ungen` p95/p99 by **10×** (`82.3/99.5 → 6.18/7.11 ms`) and `3c_ungen` p95/p99 by **7×** (`67.2/91.0 → 9.18/10.42 ms`).

---

## 5. Immutable Guardrails Audit

1. **No `BlockState` writes during motion:** Verified (0 calls to `Level#setBlock` during motion; all offline world-builder commands refuse execution if any train is moving or recording is active).
2. **No direct physics writes in `LevelTickEvent.Post`:** Verified (`TrainPhysicsBridge` applies uniform `dv_world` across all consist cars and `GhostWheelBodies` strictly at `ForgeSablePrePhysicsTickEvent` `HIGH`/`LOW`).
3. **No main-thread blocking waits on CEE solver:** Verified (`main_thread_wait_ns` max `287.1 µs` across 2+ hours of endurance testing; zero `Future#get()` or spin locks).
4. **Zero server-side Mixins:** Verified (only the approved client-only `ClientSubLevelVisualRollMixin` exists).
5. **Control priority & Fail-Safe invariance:** `[1] Server Engine Protection > [2] Digital ATC > [3] ATO / Manual` and Layer `[4]` `b_min = 6.0 b/s²` preserved across every failure, thermal lockout, disconnect, and endurance condition.

---

## 6. Phase 3 Carry-Over Notes & Approved Architectural Proposals

- **Approved User Proposals for Phase 3 Rolling Stock & Propulsion:**
  1. **`bullet_train:traction_motor` (High-Speed Traction Motor Block):** Consist-mounted motor block that determines electric propulsion capacity (`M`-car vs `T`-car configuration) and serves as the 3D spatial sound emitter for VVVF inverter & gear audio (using the Phase 2 4-layer `ClientVvvfSoundManager` and `ClientSubLevel#renderPose()`).
  2. **`bullet_train:pantograph` (Pantograph Block):** Explicit rooftop collector block feeding CEE catenary power into the consist HV bus & `traction_motor` blocks, automatically distinguishing **electrified EMUs** (high-speed electric traction + regen + VVVF audio) from **non-electrified Sable sub-level diesel/steam trains** (which still benefit from high-speed/tilting bogies, canted tracks, ATC/ATO, and aerodynamics without requiring electrification).
- **Planned Phase 3 Scope (`docs/create_bullet_train_v1_2.md`):**
  - Catenary Stringer & Catenary Layer Car (automated curved/straight catenary & mast construction).
  - Full public datapack / Ponder / creative-tab polish & survival recipes.
  - Optional evaluation of Sable physical rigid-body roll vs visual-only cant/tilt.
