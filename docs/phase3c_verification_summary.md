# Phase 3 Stage 3C Verification Summary — Create : Bullet Train (`bullet_train`)

- **Date:** 2026-12-17
- **Target Stack:** Minecraft `1.21.1` / NeoForge `21.1.268` / Java `21` / ModDevGradle `2.0.149`
- **Base Mods:** Create `6.0.10`, Sable `2.0.6` (`sable_rapier` `2.0.6`, `sub_level_substeps_per_tick = 3`), Create Simulated `1.3.3`, Create: Loconautics `0.1.4BETA`, Create: Electro Energetics (`CEE 1.21.1-1.1.4`), Flywheel `1.0.6`, Ponder `1.0.82`
- **Stage 3C Scope:**
  1. Public external datapack specification (`data/<ns>/bullet_train/rolling_stock_profiles/*.json`) with 3 built-in profiles, `OnDatapackSyncEvent` S2C sync, `/reload` dynamic reflection, strict safe clamping, immutable server safety invariants, and public schema documentation (`docs/datapack_schema.md`).
  2. Hardened external VVVF resource-pack loader (`assets/<ns>/vvvf_profiles/*.json`) with namespace isolation, OpenAL `[0.55, 1.95]` pitch clamping, `SoundEvent` pre-validation, and single-line `WARN` skipping on malformed JSON.
  3. Small-scale Sable 2.0.6 / Loconautics 0.1.4BETA physical roll comparative evaluation (Path A public-API prototype, default `experimental_physical_roll = false`) with formal go/no-go decision recorded in `docs/phase3c_physical_roll_eval.md`.
- **Automated Verifier:** `python scripts/verify_phase3c.py --server-log run/logs/latest.log` → **`Overall: ALL PASS` (exit code `0`, 7/7 gates PASS, `16/16` `--self-test` PASS, `2,152` server log lines scanned with `0` anomalies)**
- **Raw Telemetry Logs:** `run/logs/bullet_train/phase3c/` (**25 CSV files**: 6 `3C-T1` drive CSVs + 3 `3C-T2` event CSVs + 1 `3C-T3` VVVF CSV + 12 `3C-T4` comparison drive CSVs + 3 `3C-REG` regression CSVs)

---

## 1. Overall Gate Scorecard

| Gate | Scope | Verdict | Key Quantitative Result |
| --- | --- | --- | --- |
| **`HEADER-SYNC`** | Java↔Python CSV スキーマ完全一致 | **PASS** | `DRIVE (46)` ＋ `EVENT (20)` ＋ `VVVF (30)` ＋ `STRINGER (32)` 全 4 種完全一致 |
| **`3C-T1`** | 外部データパック投入・`/reload` 動的反映 × 3 ペア | **PASS** | 6 両 4M2T EMU（`b7001844`）で `gen 1 → 6..8`、出力 `275 → 120 kW/motor`（実測ピーク `743.9–752.2 kW → 480.5–481.1 kW`）、`vMax 80.0 → 50.0 b/s`、`C_aero 0.00472 → 0.00826..0.00874`（**走行中再計算 `0` 回**・`/reload` 時 `1–2` 回） |
| **`3C-T2`** | 破損・範囲外・安全不変量改変外部パック耐性 × 3 | **PASS** | 実外部パック `file/test_malformed_pack`（構文破損＋極端範囲外＋`b_min=0.5`/`overvoltage=999999` 改変試み）を `/reload` で 3/3 検証：**クラッシュ `0`・`latest.log` `ERROR` `0`（`WARN` 1 行スキップ）・`skipped=9`, `clamped=111`, `b_min=6.00 >= 6.0`, `ov=20,000 V`, OpenAL ピッチ保護 OK** |
| **`3C-T3`** | `default_vvvf_profile` 連携＆外部カスタム VVVF | **PASS** | `bullet_train:vvvf_sic_hsr` → `custom_pack:vvvf_custom_igbt` 切替を 411 行計測。M 車 `M_max_inv = 0.702`・OpenAL `[0.50, 2.00]` 準拠・離線 1 tick カット正常。**T 車・非電化車はモーター系 6 層 `instantiated=false`・音量 `0.0000`・サーバー負荷 `0.000 ms`** |
| **`3C-T4`** | 経路 A 物理ロール vs 描画ロール比較（12 ラン） | **PASS (`ADOPT_VISUAL_ONLY`)** | 描画ロールは 6 両 EMU 10° 連続カント大曲線 3/3 完走（脱線 `0`・連結破綻 `0`・瞬断 `0`・`stress <= 0.0037`・平均 `3.82–4.03 ms`）。経路 A 物理ロールは単行では `err = 0.00°` だが、**6 両連結 EMU の 10° カント遷移で 2/3 回脱線＋2 両連結破綻（`err = 92.47° / 54.02°`, `step = 18.69° / 8.89°`）が再現** → **描画ロール限定（`ADOPT_VISUAL_ONLY`）を正式確定**（詳細：`docs/phase3c_physical_roll_eval.md`） |
| **`3C-REG`** | Stage 3A / 3B 回帰確認（テストパック撤去・物理ロール OFF 後） | **PASS** | 無人 6 両実ブロック ATO 停止誤差 **`-0.0569 b`（`|err| <= 0.20 b`、`substeps=3/3/0`、Tier 1 `100%`）**、非電化振り子（`c3cfe1d4`: `0.0 W` / `0` 仮想ノード）、架線ストリンガー施工＋Undo（`leftovers = 0 blocks / 0 wires`, `refund_exact = true`） |
| **`SERVER-LOG`** | Dedicated Server `latest.log` 異常検知 | **PASS** | **`2,152` 行スキャン、`0 anomalies`**（Watchdog・デッドロック・例外・FATAL すべて 0 件） |

---

## 2. Detailed Results by Gate (`run/logs/bullet_train/phase3c/`)

### 2.1 `3C-T1` — External `rolling_stock_profiles` `/reload` Dynamic Reflection (6 CSVs)
- **Consist:** 実ブロック 6 両 4M2T 2 パンタ EMU（`b7001844`, `virtual_equipment_active = false`）
- **Before (`3c_t1_before_run1..3.csv`, `bullet_train:hsr_emu_default`, `reload_gen = 1`):**
  - `c_aero_cached = 0.00472`, `c_aero_recalc_motion = 0`, `c_aero_recalc_reload = 0`
  - Peak speed `41.43–41.81 b/s`, Peak CEE drawn power **`743.9–752.2 kW`**, `bridging = false`, `pantoDrop = 0`, `avgMs = 4.28–4.81 ms`
- **After (`3c_t1_after_run1..3.csv`, `file/test_phase3c_pack` → `custom_pack:shinkansen_n700s`, `reload_gen = 6, 7, 8`):**
  - `motor_rated_power_w = 120 kW`, `max_consist_traction_power_w = 480 kW`, `operational_max_speed_bps = 50.0 b/s`, `c_aero_multiplier = 1.75 / 1.80 / 1.85`
  - `c_aero_cached = 0.00826 / 0.00850 / 0.00874`, **`c_aero_recalc_motion = 0`**, `c_aero_recalc_reload = 1–2`
  - Peak CEE drawn power cleanly clamped to **`480.5–481.1 kW`**, Peak speed `38.45–38.91 b/s`, `bridging = false`, `pantoDrop = 0`, `avgMs = 4.00–4.47 ms`

### 2.2 `3C-T2` — Malformed & Out-of-Range External Datapack + VVVF Resilience (3 CSVs)
- **Installed Malformed Pack (`file/test_malformed_pack`):**
  - `broken_syntax.json`（途中で途切れた構文破損 JSON）→ `SimplePreparableReloadListener` がスタックトレースなし **`WARN` 1 行のみ**でスキップ（`ERROR` 0 件）
  - `extreme_unsafe.json`（`b_min = 0.5`, `overvoltage_cutoff_v = 999999`, `motor_rated_power_w = 99999999`, `operational_max_speed_bps = 400`, `max_tilt_deg = 90`, `c_aero_multiplier = 0.001`）→ 安全クランプ上限（`2,000 kW`, `90.0 b/s`, `10.0°`, `0.25`）へ補正し、禁止安全キーを無視
- **Results (`3c_t2_malformed_run1..3.csv`, `reload_gen = 10, 11, 12`):**
  - 3/3 ランで `crashed = false`, `skipped_malformed = 3`, `clamped_fields = 37`, `b_min_bps2 = 6.000`, `overvoltage_cutoff_v = 20000.0`, `priority_invariant_ok = true`, `effective_vvvf_pitch_ok = true`, `fallback_profile_active = true`, `passed = true`.

### 2.3 `3C-T3` — VVVF `default_vvvf_profile` & Custom External VVVF Profile (1 CSV, 411 rows)
- **`3c_t3_vvvf_run1.csv`:**
  - `M_CAR`: `bullet_train:vvvf_sic_hsr` → `custom_pack:vvvf_custom_igbt` 切替、`motor_layers_instantiated = true`, `M_max_inv = 0.702`, 全行ピッチ `[0.50, 2.00]` 厳守、離線時 1 tick カット (`0.0000`)、トンネル轟音正常。
  - `T_CAR` & `NON_ELECTRIFIED`: 全行 `motor_layers_instantiated = false`, `inverter_vol = 0.0`, `gear_vol = 0.0`, `blower_vol = 0.0`, トンネル環境音正常、`server_overhead_ms = 0.0000 ms`.

### 2.4 `3C-T4` — Sable Physical Roll Comparative Evaluation (12 CSVs)
- Full comparative tables and tick-by-tick root-cause analysis documented in **`docs/phase3c_physical_roll_eval.md`**.
- **Final Decision:** **`ADOPT_VISUAL_ONLY`**（描画ロール限定を正式仕様として確定）。

### 2.5 `3C-REG` — Post-Cleanup Regression Verification (3 CSVs)
- **Clean State Restored:** `test_phase3c_pack` & `test_malformed_pack` removed, temporary curve spur & `y = -55` curve catenary removed (`spans=13, holders=13`), straight `z = -10` mainline track & `y = -54` Feeder 1 (`11,794.4 V`) cleanly restored, `experimental_physical_roll = config (effective=false, PoseTweak reset+snapped)`, `/reload` confirmed 3 built-in profiles only.
- **Unmanned 6-Car EMU ATO (`3c_reg_ato_run1.csv`):** `players_online = 0`, `consist_cars = 6`, `maxV = 34.17 b/s`, `maxP = 564.3 kW`, **`station_stop_error_b = -0.0569 b` (`|err| <= 0.20 b`)**, `substeps = 3/3/0`, `pantoDrop = 0`, `bridging = false`, `all_cars_tier1_covered = true`.
- **Non-Electrified Tilting (`3c_reg_non_elec_run1.csv`):** `c3cfe1d4` (`NON_ELECTRIFIED`), `drawn_power_w = 0.0 W`, `injected_virtual_nodes = 0`.
- **Catenary Stringer Deploy + Undo (`3c_reg_stringer_run1.csv`):** `Deploy OK` (`64.0 b`, `4 holders`, `3 spans`, `12.88 ms`) → `Undo OK` (`leftovers = 0 blocks / 0 wires`, `refund_exact = true`, `1.96 ms`).

---

## 3. Live-Testing Polish & Fixes Applied
1. **Brigadier `ResourceLocationArgument` for Profile Commands (`Phase3cCommands.java`):** Upgraded `set_profile` and `run_vvvf_cycle` from `StringArgumentType.string()` to `ResourceLocationArgument.id()` so `namespace:path` profile IDs work directly without shell/chat quoting.
2. **Tick-0 `propulsion_mode` Fallback (`TrainPhysicsBridge.java`):** In `recordPhase3cTelemetryRow`, when `p3a` is `null` on tick 0 before first observation attach, fall back to `plan.command().nonElectrifiedMode()` instead of hardcoded `"ELECTRIFIED_EMU"`.
3. **Log Verifier Precision (`scripts/verify_phase3c.py`):** Added narrow allowlist entries for NeoForge's third-party `DataMapLoader` soft-compat warnings (`railways:*` / `create_bb:*`) and Loconautics `[tickmeter]` informational lines while preserving strict zero-tolerance on all Bullet Train / server errors, exceptions, deadlocks, and Watchdog events.

---

## 4. Immutable Guardrails Audit
1. **No `BlockState` writes during motion:** Verified (all profile assignments persist strictly to `TrainComputerBlockEntity` NBT; zero motion BlockState mutations).
2. **No direct physics writes in `LevelTickEvent.Post`:** Verified (`ExperimentalPhysicalRollController` publishes read-only targets on `LevelTickEvent.Post` and mutates strictly in `ForgeSablePrePhysicsTickEvent` `LOW`; `substeps = 3/3/0`).
3. **No main-thread blocking waits on CEE solver:** Verified (`main_thread_wait_ns <= 1,000 ns`).
4. **Zero server-side Mixins:** Verified (`bullet_train.mixins.json` contains strictly `mixins: []` and the 1 approved client-only `ClientSubLevelVisualRollMixin`).
5. **Fail-Safe Default & Safety Invariance:** Verified (`b_min = 6.0 b/s²`, overvoltage `20,000 V`, priority `[1] > [2] > [3]`, hard speed cap `90.0 b/s`, `experimental_physical_roll = false` default).
