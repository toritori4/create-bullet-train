# Phase 3 Stage 3B Verification Summary — Create : Bullet Train (`bullet_train`)

- **Date:** 2026-12-16
- **Target Stack:** Minecraft `1.21.1` / NeoForge `21.1.268` / Java `21` / ModDevGradle `2.0.149`
- **Base Mods:** Create `6.0.10`, Sable `2.0.6` (`sable_rapier` `2.0.6`, `sub_level_substeps_per_tick = 3`), Create Simulated `1.3.3`, Create: Loconautics `0.1.4BETA`, Create: Electro Energetics (`CEE 1.21.1-1.1.4`), Flywheel `1.0.6`, Ponder `1.0.82`
- **Stage 3B Scope:** Handheld Catenary Stringer (`bullet_train:catenary_stringer`) — `TrackGraph` shortest-path tracing, adaptive curve span shortening, `NORMAL` / `AIR_SECTION` connection modes, `HOLDER_ONLY` / `SINGLE_MAST` / `AUTO_TUNNEL` support modes (`Style.STANDARD` ↔ `Style.LOW` automatic transition), client Catnip `Outliner` preview + `CatenaryStringerConfigScreen`, survival inventory consumption, and zero-duplication Undo transaction. (Catenary layer car remains frozen.)
- **Stage 3B Calibration (`config/bullet_train-phase3.toml`):** `stringer_max_distance_blocks = 256`, `stringer_default_span_blocks = 28`, `stringer_max_chord_horiz_err = 0.90 b` (`<= 0.95 b` gate), `stringer_air_section_gap_blocks = 2`, `stringer_wires_per_span = 4`, `stringer_default_wire_height_offset = 6` (`5..7`)
- **Automated Verifier:** `python scripts/verify_phase3b.py --server-log run/logs/latest.log` → **`Overall : PASS` (exit code `0`, 7/7 gates PASS, `14/14` `--self-test` PASS, `8,038` server log lines scanned with `0` anomalies)**
- **Raw Telemetry Logs:** `run/logs/bullet_train/phase3b/` (**31 CSV files**: 21 operation CSVs + 10 live drive CSVs; all drive CSVs `virtual_equipment_active = false`, `equipment_scan_count = 0`)

---

## 1. Overall Gate Scorecard

| Gate | Scope | Verdict | Key Quantitative Result |
| --- | --- | --- | --- |
| **`HEADER-SYNC`** | Java↔Python CSV スキーマ完全一致 | **PASS** | Operation ログ **32 カラム** ＋ 走行テレメトリ **68 カラム** 完全一致 |
| **`3B-T1`** | 直線＋大曲線＆連続カント自動展開＆実車走行 × 各 3 回 | **PASS** | 直線 (`200.0 b`, `errH = 0.441 b`)・大曲線 (`223.9 b`, `R_min = 53.78 b`, `10°` 連続カント, スパン自動短縮 `3.0–28.0 b`, `errH = 0.650 b <= 0.95 b`, `errV = 1.765 b < 2.0 b`) ともに **実ブロック 6 両 4M2T 2 パンタ EMU** 走行 3/3 で **集電瞬断 0 件・CEE 遅延 `<= 1 tick`・異フィーダー橋絡 0 件** |
| **`3B-T2`** | `AIR_SECTION` 自動施工＋6 両 2 パンタ EMU 2 段階 BBM × 3 回 | **PASS** | `140.0 b` 区間へギャップ `2 b` のエアセクションを自動挿入し **`distinct_feeders_count = 2`** を即時認識（`6.25 ms`）。6 両 4M2T 2 パンタ EMU（`b7001844`）3/3 通過で **2 段階 BBM（`SWITCHING_BREAK`）確認 3/3・異フィーダー橋絡 0 件・CEE 遅延 `<= 1 tick`** |
| **`3B-T3`** | 3 支持モード・`AUTO_TUNNEL` 自動切替・サバイバル資材消費／不足拒否・Undo 原状復帰 × 各 3 回 | **PASS** | `HOLDER_ONLY`（`sup = 0`）・`SINGLE_MAST`（左手 `minecraft:stone_bricks` カスタム柱＋腕金 `sup = 33`）・`AUTO_TUNNEL`（トンネル内 `Style.LOW` `3` 基＋屋外 `Style.STANDARD` `2` 基の自動切替）を各 3/3 実証。資材不足は **`INSUFFICIENT_MATERIALS`（配置 `0`・所持品無傷）**、Undo は全件 **残骸ブロック `0`・残骸ワイヤー `0`・資材返却 100% 一致（増殖 `0`）** |
| **`3B-T4`** | 最大距離 `256 b` 一括施工＆`> 256 b` 拒否 × 各 3 回 | **PASS** | `256.0 b` 一括施工 3/3（`holders = 11`, `spans = 10`, `sup = 77`）の所要時間 **`4.824–9.268 ms`**（Undo **`1.602–3.468 ms`**・残骸 `0/0`）、`300.0 b` 超過は 3/3 で **`EXCEEDS_MAX_DISTANCE`（配置 `0`、`0.279–0.385 ms`）**、スパイク／Watchdog／例外すべて 0 件 |
| **`3B-REG`** | Stage 3A 回帰確認（6 両 4M2T EMU＋無人 ATO＋非電化振り子） | **PASS** | 6 両 4M2T 走行（`maxP = 497.9 kW`, `lat = 1`, `bridge = 0`）、無人 6 両実ブロック ATO 停止誤差 **`-0.0833 b`（`|err| <= 0.20 b`、`substeps = 3/3/0`、停止後 Tier 1 `100%`）**、非電化振り子（`c3cfe1d4`: `drawn_power_w = 0.0 W`, `injected_virtual_nodes = 0`）の無劣化を確認 |
| **`SERVER-LOG`** | Dedicated Server `latest.log` 異常検知（全試験〜クリーン終了まで） | **PASS** | **`8,038` 行スキャン、`0 anomalies`**（Watchdog・デッドロック・例外・FATAL すべて 0 件） |

---

## 2. Detailed Results by Gate (`run/logs/bullet_train/phase3b/`)

### 2.1 `3B-T1` — Straight & Grand-Curve Continuous-Cant Auto-Deployment and Live 6-Car EMU Runs (8 CSVs)
- **Straight Deployment & Runs (`3b_t1_straight_deploy_run1.csv`, `3b_t1_straight_run1..3.csv`):**
  - **Deployed Corridor:** `z = -10` 直線区間 `200.0 b`（`normal / auto_tunnel`, `wireHeightOffset = 6`）— `holders_placed = 9`（既存ホルダ再利用含む屋外 `12` 基）, `spans_connected = 10`, `support_blocks_placed = 63`, `max_chord_horiz_err = 0.4412 b`, `distinct_feeders_count = 1`, `exec_time_ms = 17.491 ms`.
  - **Consist Used:** 実ブロック **6 両 4M2T 2 パンタ EMU**（`b7001844`, `consist_cars = 6`, `total_traction_motors = 4`, `total_pantographs = 2`, `virtual_equipment_active = false`）.
  - **Drive Metrics (3 runs):** `maxV = 41.94 b/s`, `maxP = 679.0–679.9 kW`, `solver_latency_ticks <= 1`, `main_thread_wait_ns <= 500 ns`, `dropouts = 0`, `bridging_detected = 0`, `substeps = 3/3/0`.
- **Grand-Curve + `10°` Continuous-Cant Deployment & Runs (`3b_t1_curve_deploy_run1.csv`, `3b_t1_curve_run1..3.csv`):**
  - **Track Geometry:** `z = +30` 幹線から分岐する大曲線テスト線（実測最小曲率半径 `R_min = 53.781 b`、Create `TrackGraph` 上の `2` 本の `BezierConnection` へ `CantConfigSavedData` で `10°` 連続カントを付与、曲線実効速度制限 `34.60–34.94 b/s`）.
  - **Stringer Deployment:** 経路長 `223.896 b` に対して曲率連動でスパン長を **`3.000–28.000 b`** へ自動短縮し、`holders_placed = 16`（屋外 `17` 基）, `spans_connected = 16`, `support_blocks_placed = 112`, `max_chord_horiz_err = 0.6496 b <= 0.95 b`, `max_chord_vert_err = 1.7647 b < 2.0 b`（`SweepPantographSensor` 垂直到達圏内）, `distinct_feeders_count = 1`, `exec_time_ms = 46.812 ms`.
  - **Consist Used (Explicit Record):** 実ブロック **6 両 4M2T 2 パンタ EMU**（`ba44513c`, `consist_cars = 6`, `total_traction_motors = 4`, `total_pantographs = 2`, `virtual_equipment_active = false`, `equipment_scan_count = 0`）.
  - **Drive Metrics (3 runs):** `maxV = 31.62 / 21.55 / 21.55 b/s`, `maxP = 411.4 / 382.0 / 381.9 kW`, `wire_voltage_v = 11,392.9–11,877.6 V`, `solver_latency_ticks <= 1`, `main_thread_wait_ns <= 1,100 ns`, **集電瞬断 `0` 件**（全走行 tick で `panto1_state == ENERGIZED`・`panto2_state == ENERGIZED`・`panto_connected == true`）, `bridging_detected = 0`, `substeps = 3/3/0`.

### 2.2 `3B-T2` — Automatic Air-Section Insertion & 2-Stage BBM (4 CSVs)
- **Deployment (`3b_t2_airsection_deploy_run1.csv`):**
  - `z = -10` の 2 変電所境界区間（`140.0 b`）を `connection_mode = air_section`（ギャップ `2 b`）で施工：`holders_placed = 11`, `spans_connected = 11`, `support_blocks_placed = 77`, `air_section_inserted = true`, `distinct_feeders_count = 2`, `exec_time_ms = 6.251 ms`.
- **Live 6-Car EMU Runs (`3b_t2_airsection_run1..3.csv`):**
  - **Consist Used:** 実ブロック **6 両 4M2T 2 パンタ EMU**（`b7001844`）.
  - **Drive Metrics (3 runs):** `maxV = 34.24 / 34.83 / 34.94 b/s`, `maxP = 549.4 / 547.7 / 549.5 kW`, `wire_voltage_v = 11,570.6–11,890.0 V`, 2 独立フィーダー間遷移時の `SWITCHING_BREAK` 2 段階 BBM を **3/3 全ランで観測**、`bridging_detected = 0`, `solver_latency_ticks <= 1`, `main_thread_wait_ns <= 800 ns`.

### 2.3 `3B-T3` — Support Modes, `AUTO_TUNNEL`, Survival Material Safety & Undo Integrity (12 CSVs)
- **`HOLDER_ONLY` (`3b_t3_holder_only_run1..3.csv`, `survival_mode = true`):** `holders = 5`, `spans = 4`, `support_blocks = 0` → Undo で `leftover_blocks = 0`, `leftover_wires = 0`, `undo_refund_exact = true`（3/3）.
- **`SINGLE_MAST` (`3b_t3_single_mast_run1..3.csv`, `survival_mode = true`, オフハンド `minecraft:stone_bricks` カスタム柱指定):** `holders = 3`, `spans = 2`, `support_blocks = 33`（石レンガ柱＋鉄格子腕金）→ Undo で `leftover_blocks = 0`, `leftover_wires = 0`, `undo_refund_exact = true`（3/3）.
- **`AUTO_TUNNEL` (`3b_t3_auto_tunnel_run1..3.csv`, `survival_mode = true`, 屋外＋トンネル境界 `105.0 b`):** トンネル天井自動検知により `tunnel_holders_count = 3`（`Style.LOW` 直付け）＋ `outdoor_holders_count = 2`（`Style.STANDARD`＋柱・腕金 `sup = 14`）へ自動切替（`exec = 4.227–7.618 ms`）→ Undo で `leftover_blocks = 0`, `leftover_wires = 0`, `undo_refund_exact = true`（3/3）.
- **Survival Insufficient Materials (`3b_t3_survival_short_run1..3.csv`, `survival_mode = true`):** `status_code = INSUFFICIENT_MATERIALS`, `success = false`, `holders_placed = 0`, `spans_connected = 0`, `support_blocks_placed = 0`, `undo_refund_exact = true`（インベントリ無消費）を 3/3 確認。

### 2.4 `3B-T4` — Maximum Single-Action Distance `256 b` & Over-Distance Refusal (6 CSVs)
- **Max `256 b` Deploy + Undo (`3b_t4_max_dist_run1..3.csv`):** `route_length_blocks = 256.000 b`, `holders = 11`, `spans = 10`, `sup = 77`, Deploy **`4.824–9.268 ms`**, Undo **`1.602–3.468 ms`**（`leftover_blocks = 0`, `leftover_wires = 0`）, サーバー tick MSPT `<= 9.5 ms`, Watchdog・例外 `0`.
- **Over-Distance `300 b > 256 b` Refusal (`3b_t4_over_dist_run1..3.csv`):** `status_code = EXCEEDS_MAX_DISTANCE`, `success = false`, `holders = 0`, `spans = 0`, `sup = 0`, `exec = 0.279–0.385 ms`（3/3）.

### 2.5 `3B-REG` — Stage 3A Regression Checks (3 CSVs)
- **6-Car 4M2T EMU (`3b_reg_emu_run1.csv`, `b7001844`):** `maxV = 27.82 b/s`, `maxP = 497.9 kW`, `solver_latency_ticks <= 1`, `bridging_detected = 0`, 2 フィーダー BBM 正常。
- **Unmanned Real-Block 6-Car ATO (`3b_reg_ato_run1.csv`, `b7001844`, `players_online = 0`):** 駅停止誤差 **`-0.0833 b`**（`|err| <= 0.20 b`）, `ato_stopped_at_target = true`, `substeps = 3/3/0`, `all_cars_tier1_covered = true`.
- **Non-Electrified Active Tilting (`3b_reg_non_elec_run1.csv`, `c3cfe1d4`, `NON_ELECTRIFIED`):** `maxV = 16.16 b/s`, `drawn_power_w = 0.0 W`, `injected_virtual_nodes = 0`, `main_thread_wait_ns = 0 ns`, `bridging_detected = 0`.

---

## 3. Live-Testing Fixes Discovered & Resolved
1. **Reversed-Bezier Tangent Sign Flip (`TrackPathTracer#samplePath`, commit `789d59a`):**
   - Create `TrackEdge#getDirectionAt(t)` は逆向きトラバースされる `BezierConnection` 境界で接線符号が反転することがあり、曲率半径が人工的に `0.6 b` と算出される事象を実機曲線テストで発見。連続サンプル点差分から順方向単位接線を算出する方式へ改修し、`R_min = 53.78 b` を正確に取得・スパン自動短縮を正常化。
2. **Pre-Existing Endpoint Holder Reuse & Vertical Tolerance (`TrackPathTracer#createHolderAtS` / `#refineSpanRecursive`):**
   - 既存架線線の `trackY + 6` `Style.STANDARD` ホルダ（ワイヤー高さ `+7.375 b`、`SweepPantographSensor` 垂直到達圏 `5.5 ± 2.0 b` 内）との接続時に `±1 Y` 再利用および再利用端点スパンの過剰再帰分割防止（垂直許容 `1.90 b < 2.0 b`）を実装し、`verify_phase3b.py` の `3B-T1` 垂直到達チェックとも整合させた。
3. **Curve Spur & Substation Recovery Helpers (`Phase3bCommands`):**
   - Stage 1B `Phase1bTrackBuilder` と同一の `TrackBlock#getCurveStart` 経路で仮設大曲線＋連続カント軌道展開・復元および第 2 変電所再結線を行う試験用コマンドを整備し、全 5 ゲートの完全自動検証と試験後の軌道復元を実現。

---

## 4. Immutable Guardrails Audit & Stage 3C Carry-Over Notes
1. **No `BlockState` writes during motion:** Verified (`CatenaryDeploymentService` inspects `SableTrainRegistry` bounding boxes + speed and refuses deploy/undo across any moving-train corridor; all live drive CSVs record `0` motion BlockState mutations).
2. **No direct physics writes in `LevelTickEvent.Post`:** Verified (`ForgeSablePrePhysicsTickEvent` `HIGH`/`LOW` exclusively; `substeps = 3/3/0`).
3. **No main-thread blocking waits on CEE solver:** Verified (`main_thread_wait_ns <= 1.1 µs` on EMU runs, `0 ns` on `NON_ELECTRIFIED`).
4. **Zero server-side Mixins:** Verified (only the approved client-only `ClientSubLevelVisualRollMixin` exists).
5. **Control priority & Fail-Safe invariance:** `[1] Server Engine Protection > [2] Digital ATC > [3] ATO / Manual` and `b_min = 6.0 b/s²` preserved unchanged.
6. **Test World Note for Stage 3C:**
   - The `z = -10` (2-feeder straight + ATO station, `b7001844`), `z = +10` (`935e00c9`), and `z = +120` (`c3cfe1d4`) corridors and both substations are cleanly restored and energized.
   - The `z = +30` straight track and catenary are cleanly restored, while the 6-car EMU `ba44513c` remained near the removed temporary curve spur (`x ≈ 1460, z ≈ 65..116`) at shutdown; if 3-corridor parallel testing is reused in Stage 3C, re-seat/re-couple `ba44513c` onto `z = +30` before running 3-consist tests.
