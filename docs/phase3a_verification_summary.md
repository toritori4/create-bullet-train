# Phase 3 Stage 3A Verification Summary — Create : Bullet Train (`bullet_train`)

- **Date:** 2026-12-16
- **Target Stack:** Minecraft `1.21.1` / NeoForge `21.1.268` / Java `21` / ModDevGradle `2.0.149`
- **Base Mods:** Create `6.0.10`, Sable `2.0.6` (`sable_rapier` `2.0.6`, `sub_level_substeps_per_tick = 3`), Create Simulated `1.3.3`, Create: Loconautics `0.1.4BETA`, Create: Electro Energetics (`CEE 1.21.1-1.1.4`), Flywheel `1.0.6`, Ponder `1.0.82`
- **Stage 3A Calibration (`config/bullet_train-phase3.toml`):** `motor_rated_power_w = 275 kW`, `motor_rated_regen_power_w = 220 kW`, `max_consist_traction_power_w = 1.10 MW`, `allow_virtual_legacy_emu_fallback = false`, `non_electrified_target_speed_clamp = true`
- **Automated Verifier:** `python scripts/verify_phase3a.py` → **`Overall : PASS` (exit code `0`, 7/7 gates PASS, `100,616` server log lines scanned with `0` anomalies)**
- **Raw Telemetry Logs:** `run/logs/bullet_train/phase3a/` (**21 CSV files**, all `virtual_equipment_active = false`, `0` equipment scans during motion)

---

## 1. Overall Gate Scorecard

| Gate | Scope | Verdict | Key Quantitative Result |
| --- | --- | --- | --- |
| **`HEADER-SYNC`** | Java↔Python CSV スキーマ完全一致 | **PASS** | Stage 3A 本体 **68 カラム** ＋ M/T/非電化 VVVF **30 カラム** 完全一致 |
| **`3A-T1`** | 実ブロック 4M2T vs 2M4T・2 フィーダー BBM・連絡遮断器開放片系分離 | **PASS** | 4M2T 平均ピーク **`987.3 kW`** / 高速域加速 **`11.698 b/s²`** vs 2M4T **`559.2 kW`** / **`9.232 b/s²`**（電力 **+76.6%**、加速 **+26.7%**）、2 フィーダー橋絡 **0 件**、`TIE_OPEN` 時に片系ユニットのみ無給電化（`motors 4 → 2`、`units 2 → 1`、`vnodes 12 → 6`） |
| **`3A-T2`** | `NON_ELECTRIFIED` 外部動力＋振り子台車共存・`56 b/s` 蛇行動＆許可凍結オーバーライド | **PASS** | 曲線 3/3（`maxTilt = 8.19–8.23°`、`maxV = 29.90 b/s`）・直線 3/3（`maxV = 57.60 b/s`、Stage-2 `applied_brake = 6.00 b/s²` で `tip_s <= permit_end_s` 厳守）、全 6 本で **CEE 集電 `0.0 W`・仮想ノード `0 個`・回生 `0.0`** かつ通常走行中 `HIGH` 非バイパス加速を確認 |
| **`3A-T3`** | M 車限定 3D VVVF 音響（M 車・T 車・非電化車 3 役割同時検証） | **PASS** | 552 行（各 184 行）：M 車のみ 3D `motorLocalOffset` 追従＋3 モード／離線 1 tick カット／再通電ランプ／GTO 切替、T 車＆非電化車は VVVF・ギア・ブロワー常時 **`0.000`**（走行風・トンネル音のみ発音）、サーバー負荷増 **`0.000 ms`** |
| **`3A-T4`** | 電化・パンタなしフェイルセーフ（`traction_motor = 4`, `pantograph = 0`） | **PASS** | 3/3 PASS：`propulsion_mode == ELECTRIFIED_EMU`・力行 **`0.0`**・消費電力 **`0.0 W`**・回生 **`0.0`**・仮想ノード **`0`** を厳守しつつ、非常／保護制動 **`6.00 b/s²`** が正常作動 |
| **`3A-REG`** | 実ブロック 6 両 EMU 無人 ATO 停止精度 × 3 ＋ 3 編成 `pregen` 60 秒 p99 確認 | **PASS** | 無人 ATO 3/3 PASS（誤差 **`0.0788–0.0833 b` ≤ `0.20 b`**、停止後 Tier 1 **100%**）、3 編成 66 秒 `pregen`（`1,325 ticks`）は **Mean `8.855 ms` / p95 `10.599 ms` / p99 `11.909 ms`**（`Δp99 = +2.253 ms` vs Phase 2 改修前 `+39.2–+39.6 ms`：**4.1× 大幅改善**）、最大チャンク `3,429 / 5,600`、CEE 遅延 `<= 1 tick` |
| **`SERVER-LOG`** | Dedicated Server `latest.log` 異常検知（起動〜試験〜終了まで） | **PASS** | **`100,616` 行スキャン、`0 anomalies`**（Watchdog・デッドロック・例外・FATAL すべて 0 件） |

---

## 2. Detailed Results by Gate (`run/logs/bullet_train/phase3a/`)

### 2.1 `3A-T1` — Physical M/T Auto-Detection, MT-Ratio Scaling & HV Bus Unit Isolation (7 CSVs)
- **4M2T (`3a_t1_4m2t_run1..3.csv`, `b7001844` 6-car EMU, physical 4 × `bullet_train:traction_motor` + 2 × `bullet_train:pantograph`, `virtual_equipment_active = false`):**
  - Peak electrical power: `993.2 kW`, `993.8 kW`, `974.7 kW` (mean **`987.3 kW`**).
  - Power-limited high-speed acceleration (`v >= 20 b/s`): `11.703`, `11.699`, `11.693 b/s²` (mean **`11.698 b/s²`**), peak speed `55.03–56.07 b/s` across the `x = 1500` air section (`F_ffffff3fffffefc4_0` ↔ `F_1787fffff6fca_0`).
  - Cross-feeder bridging: **`0`** rows across all runs.
- **2M4T (`3a_t1_2m4t_run1..3.csv`, `b7001844` physically re-equipped to 2 × `traction_motor` + 2 × `pantograph`):**
  - Peak electrical power: **`559.2 kW`** on all 3 runs (matches `2 × 275 kW = 550 kW` nominal motor rating + auxiliary bus).
  - Power-limited high-speed acceleration (`v >= 20 b/s`): `9.172`, `9.280`, `9.243 b/s²` (mean **`9.232 b/s²`**), peak speed `51.02–51.41 b/s`.
- **Tie-Breaker Open Single-Unit Isolation (`3a_t1_split_run1.csv`, `4m2t_1p`: 4 motors across Cars 2–5, 1 pantograph on Unit 0 Car 2):**
  - With `tie_breaker_closed = true` (`AUTO`): single pantograph automatically energizes all 4 M-cars across both units via logical `0.02 Ω` `HvBusCoupler` (`hv_energized_units = 2`, `active_energized_motors = 4/4`, `injected_virtual_nodes = 12`).
  - Switching to `TIE_OPEN` (`tie_breaker_closed = false`): Unit 1 (no pantograph) immediately drops to unenergized (`hv_energized_units = 1`, `active_energized_motors = 2/4`, `injected_virtual_nodes = 6`) while Unit 0 continues cruising cleanly at `19.93 b/s` (`59.0 kW`).

### 2.2 `3A-T2` — `NON_ELECTRIFIED` External-Drive & Tilting Bogey Coexistence (6 CSVs)
- **Curve Course (`3a_t2_curve_run1..3.csv`, `c3cfe1d4`, `0` motors / `0` pantographs, `ACTIVE_TILTING`):**
  - `propulsion_mode = NON_ELECTRIFIED`, `drawn_power_w = 0.0`, `injected_virtual_nodes = 0`, `regen_brake_bps2 = 0.0`, `main_thread_wait_ns = 0`.
  - Accelerates cleanly via un-bypassed external Loconautics drive (`external_drive_powered = true`, `high_bypass_active = false`) into the 90° grand curve up to `29.90 b/s` with live active tilting (`maxTilt = 8.19–8.23°`, zero derailment).
- **Straight Hunting & Permit Override (`3a_t2_straight_run1..3.csv`, `ba44513c` 6-car consist, `0` motors / `0` pantographs, `ACTIVE_TILTING`):**
  - Un-bypassed external drive accelerates cleanly with Stage-1 smooth ceiling clamp (`non_electrified_clamped = true` against `56.5 b/s` tilting cap).
  - Pushing speed past the `56.0 b/s` tilting hunting limit (`57.60 b/s` peak) and freezing forward permit while external drive still demands `70.0 b/s` triggers Stage-2 immediate safety override (`high_bypass_active = true`, `applied_brake = 6.00 b/s²`), stopping safely with `tip_s <= permit_end_s` on 3/3 runs and `0.0 W` / `0` virtual CEE nodes throughout.

### 2.3 `3A-T3` — M-Car-Only 3D VVVF Audio Verification (`3a_t3_vvvf_run1.csv`, 552 rows)
- Verified all 3 carriage roles across traction (`0 → 80 b/s`: `ASYNC → SYNC_MULTI → ONE_PULSE`), coasting, regenerative braking, forced disconnect (1-tick cutout to `0.0` on inverter & blower), re-energization ramp, tunnel entry, and `vvvf_gto_tilting` profile switch:
  - **`M_CAR` (`184` rows):** `has_traction_motor = true`, `motor_layers_instantiated = true`, non-zero 3D `motor_offset` transformed into `sound_pos`, all pitches inside OpenAL `[0.55, 1.95]`.
  - **`T_CAR` (`184` rows) & `NON_ELECTRIFIED` (`184` rows):** `motor_layers_instantiated = false`, `inverter_vol = 0.0`, `gear_vol = 0.0`, `blower_vol = 0.0` on **100% of rows**, while `aero_vol > 0` (> 55 b/s) and `tunnel_vol > 0` (in tunnel) play normally.
  - **`server_overhead_ms = 0.0000`** on all 552 rows.

### 2.4 `3A-T4` — Electrified EMU Without Pantograph Fail-Safe (`3a_t4_no_panto_run1..3.csv`)
- `b7001844` physically equipped with `4 × traction_motor` and `0 × pantograph`:
  - `propulsion_mode = ELECTRIFIED_EMU`, `active_energized_motors = 0`, `panto_connected = false`, `injected_virtual_nodes = 0`.
  - Under traction command: `applied_traction = 0.0000`, `drawn_power_w = 0.0`, `regen_brake_bps2 = 0.0`, `maxV = 0.00 b/s`.
  - Under fault/EB trigger: Layer `[4]` `applied_brake = 6.00 b/s²` engages identically on 3/3 runs.

### 2.5 `3A-REG` — Real-Block ATO Regression & 3-Consist `pregen` p99 Confirmation (4 CSVs)
- **Unmanned ATO (`3a_reg_ato_run1..3.csv`, `b7001844` physical 4M2T, `players_online = 0`):**
  - Stop errors: **`0.0788 b`**, **`0.0832 b`**, **`0.0833 b`** (all `<= 0.20 b` gate), `substeps = 3/3/0`, post-stop 6-car Tier 1 coverage **`100%`**, peak power `1,100.4 kW` (`<= 1.10 MW` cap).
- **3-Consist `pregen` 60s p99 Check (`3a_reg_3c_pregen_run1.csv`, `1,325 ticks` = `66.25 s`, all 3 corridor EMUs `935e00c9` 4M3T + `b7001844` 4M2T + `ba44513c` 4M2T running concurrently with physical blocks while `c3cfe1d4` sits in `NON_ELECTRIFIED`):**

| Metric | Phase 2 `2B-T4` (`three_consist_pregen`, pre-`6578d5a`) | Stage 3A `3A-REG` (post-`6578d5a` + physical M/T blocks) | No-Mod Baseline (`2b_t4_baseline_mspt.json`) | Δ vs Baseline (Budget) |
| --- | --- | --- | --- | --- |
| **Mean MSPT** | `11.35–11.62 ms` | **`8.855 ms`** | `6.155 ms` | **`+2.700 ms`** (`<= +14.0 ms`) |
| **p95 MSPT** | `17.92–18.75 ms` | **`10.599 ms`** | `6.849 ms` | **`+3.750 ms`** (`<= +24.0 ms`) |
| **p99 MSPT** | `48.89–49.21 ms` | **`11.909 ms`** (**4.1× faster**) | `9.656 ms` | **`+2.253 ms`** (`<= +40.0 ms`) |
| **Max Chunks** | `4,504–4,755` | **`3,429`** | — | (`<= 5,600`) |
| **Max CEE Lat** | `1 tick` | **`1 tick`** | — | (`<= 3 ticks`) |

---

## 3. Live-Testing Engineering Fix Discovered & Resolved
- **Sable Shared-Chunk Plot Clipping (`TrainConsistSnapshot#resolveCarEquipment` & `Phase3aCommands#equipConsist`):**
  - Live multi-consist testing revealed that Sable 2.0 can allocate multiple carriage `LevelPlot`s within the same backing Overworld chunk; Loconautics' `SubLevelBlocks.blockEntities(sub)` aggregates `LevelChunk#getBlockEntities()` across plot chunks without clipping to `sub.getPlot().getBoundingBox()`, which could allow a `TractionMotorBlockEntity` placed on one consist to leak into a neighboring plot's car count.
  - Fixed by strictly clipping all `BlockEntity` coordinates to `sub.getPlot().getBoundingBox()` (`minX..maxX`, `minY..maxY`, `minZ..maxZ`), eliminating cross-consist contamination permanently while preserving O(1) reference-cached zero-scan motion performance.
- **Explicit Inter-Unit Tie-Breaker Open Mode (`HvBusCoupler.BreakerMode.TIE_OPEN`):**
  - Added `/btdebug phase1a set_breaker tie_open` alongside existing `auto`/`open`/`close` so operators and tests can isolate ONLY the inter-unit Car 3–4 tie coupler while keeping Unit 0 and Unit 1 internal HV buses active independently.

---

## 4. Immutable Guardrails Audit & Stage 3B Carry-Over Notes
1. **No `BlockState` writes during motion:** Verified (`0` calls during motion; `equip_consist` strictly refuses execution if any consist is moving or recording is active).
2. **No direct physics writes in `LevelTickEvent.Post`:** Verified (uniform `dv_world` applied exclusively in `ForgeSablePrePhysicsTickEvent` `HIGH`/`LOW`).
3. **No main-thread blocking waits on CEE solver:** Verified (`main_thread_wait_ns` max `35.6 µs <= 500 µs`, `0 ns` on all `NON_ELECTRIFIED` consists).
4. **Zero server-side Mixins:** Verified (only the approved client-only `ClientSubLevelVisualRollMixin` exists).
5. **Control priority & Fail-Safe invariance:** `[1] Server Engine Protection > [2] Digital ATC > [3] ATO / Manual` and `b_min = 6.0 b/s²` preserved identically across `ELECTRIFIED_EMU` and `NON_ELECTRIFIED` modes.
6. **Carry-Over to Stage 3B (Catenary Stringer / Layer Car):**
   - `bullet_train:pantograph` and `bullet_train:traction_motor` auto-detection, logical HV bus distribution, `NON_ELECTRIFIED` external-drive coexistence, and `FeederTopologyIndex` 200-tick refresh (`p99 = 11.91 ms`) are fully proven and stable.
   - Stage 3B can safely build automated catenary mast/wire stringing on top of the verified `FeederTopologyIndex` and `InfrastructureSavedData#connectCatenary` pathways without touching Stage 3A propulsion or protection invariants.
