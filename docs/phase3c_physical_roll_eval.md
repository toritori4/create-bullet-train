# Phase 3 Stage 3C — Sable 物理ロール小規模比較評価レポート (`3C-T4`)

- **評価実施日:** 2026-12-17
- **評価対象スタック:** Minecraft `1.21.1` / NeoForge `21.1.268` / Sable `2.0.6` (`sable_rapier` `2.0.6`, `sub_level_substeps_per_tick = 3`) / Create: Loconautics `0.1.4BETA` / Create `6.0.10` / CEE `1.1.4`
- **評価実装経路:** 経路 A（サーバー側 Mixin ゼロ；`ForgeSablePrePhysicsTickEvent` `EventPriority.LOW` 内での公開 API `SableTrain#poseTweak()` ＋ `RailGlue.CONSTRAINTS` `GenericConstraintHandle#setFrame1/2` 整合；クライアント二重ロール防止ガード `SyncCarriageVisualPayload.physicalRollApplied` 付き；既定値 `experimental_physical_roll = false`）
- **最終採否判定:** **`ADOPT_VISUAL_ONLY`（描画ロール限定を正式仕様として確定）**

---

## 1. 採否基準（`docs/phase3c_instructions.md` §1.3）

物理ロール（`experimental_physical_roll = true`）を実験的オプションとして許容するための 5 条件（1 項目でも破綻すれば即座に描画ロール限定を正式仕様とする）：

1. **脱線・連結破綻 `0` 件**（全 6 物理ランで `any_derailed == false`・編成両数不変）
2. **集電瞬断・異フィーダー橋絡 `0` 件**（電化 6 両 2 パンタ EMU 走行で `panto_connected == true`, `bridging == false`）
3. **連結応力余裕:** `max_coupling_stress <= 1.2`（Loconautics `MAX_COUPLING_STRESS = 1.5` に対する安全余裕）
4. **振動発散なし:** 1 物理サブステップあたりのロール角変動 `roll_delta_step_deg <= 2.0°`
5. **追従精度＆MSPT 許容:** 目標ロール角への追従誤差 `<= 1.5°`、かつ描画ロール比で顕著な MSPT 劣化がないこと

---

## 2. 定量比較結果（全 12 ラン：`run/logs/bullet_train/phase3c/3c_t4_*.csv`）

### 2.1 単行・振り子曲線（`c3cfe1d4`, `NON_ELECTRIFIED` + `active_tilting`, Stage 1B `10°` カント曲線）

| 試験 CSV | モード | 両数 | 最高速度 | 目標角 | 実物理ロール角 | 最大追従誤差 | 最大ステップ変動 | 最大連結応力 | `glue` 整合 | 脱線 |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `3c_t4_visual_tilt_run1.csv` | 描画ロール | 1 | `11.65 b/s` | `2.04°` | `0.00°` | `0.00°` | `0.00°` | `0.0020` | `0%` | `False` |
| `3c_t4_visual_tilt_run2.csv` | 描画ロール | 1 | `11.48 b/s` | `2.00°` | `0.00°` | `0.00°` | `0.00°` | `0.0022` | `0%` | `False` |
| `3c_t4_visual_tilt_run3.csv` | 描画ロール | 1 | `10.98 b/s` | `2.08°` | `0.00°` | `0.00°` | `0.00°` | `0.0019` | `0%` | `False` |
| `3c_t4_phys_tilt_run1.csv` | 経路 A 物理 | 1 | `11.65 b/s` | `2.00°` | `2.00°` | `0.00°` | `0.00°` | `0.0024` | `100%` | `False` |
| `3c_t4_phys_tilt_run2.csv` | 経路 A 物理 | 1 | `11.48 b/s` | `2.06°` | `2.06°` | `0.00°` | `0.00°` | `0.0022` | `100%` | `False` |
| `3c_t4_phys_tilt_run3.csv` | 経路 A 物理 | 1 | `11.47 b/s` | `2.00°` | `2.00°` | `0.00°` | `0.00°` | `0.0022` | `100%` | `False` |

> **所見（単行）:** 連結器（`KnuckleCoupler`）を持たない単行車両では、`PoseTweak` ＋ `RailGlue.CONSTRAINTS` 整合により追従誤差 `0.000°`・ステップ振動 `0.000°`・`glue = 100%` で安定動作した。

### 2.2 連結 6 両 4M2T 2 パンタ EMU・`10.0°` 連続カント大曲線（`b7001844`, `R_min = 53.78 b`, 11.8 kV 通電）

| 試験 CSV | モード | 両数変化 | 最高速度 | 目標角 | 実物理ロール角 | 最大追従誤差 | 最大ステップ変動 | 最大連結応力 | 集電瞬断 | 脱線 | 平均 / p95 MSPT |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `3c_t4_visual_cant_run1.csv` | 描画ロール | **`6 → 6`** | `15.12 b/s` | `10.00°` | `0.00°` | `0.00°` | `0.00°` | `0.0034` | `0` | **`False`** | `3.89 / 4.60 ms` |
| `3c_t4_visual_cant_run2.csv` | 描画ロール | **`6 → 6`** | `24.42 b/s` | `5.11°` | `0.00°` | `0.00°` | `0.00°` | `0.0037` | `0` | **`False`** | `4.03 / 4.75 ms` |
| `3c_t4_visual_cant_run3.csv` | 描画ロール | **`6 → 6`** | `19.20 b/s` | `10.00°` | `0.00°` | `0.00°` | `0.00°` | `0.0033` | `0` | **`False`** | `3.82 / 4.52 ms` |
| `3c_t4_phys_cant_run1.csv` | 経路 A 物理 | **`6 → 4+1+1`** | `0.44 b/s` | `8.82°` | `8.82°` | **`92.47°`** | **`18.69°`** | **`0.1667`** | `0` | **`True`** | **`8.10 / 15.95 ms`** |
| `3c_t4_phys_cant_run2.csv` | 経路 A 物理 | `6 → 6` | `15.13 b/s` | `10.00°` | `9.99°` | `1.36°` | `1.16°` | `0.0034` | `0` | `False` | `4.38 / 5.33 ms` |
| `3c_t4_phys_cant_run3.csv` | 経路 A 物理 | **`6 → 4+1+1`** | `3.80 b/s` | `9.03°` | `9.03°` | **`54.02°`** | **`8.89°`** | `0.0033` | `0` | **`True`** | `4.65 / 5.94 ms` |

---

## 3. 破綻メカニズムの技術的根拠（tick 時系列解析）

`3c_t4_phys_cant_run1.csv`（ticks `19980–19991`）および再現ラン `3c_t4_phys_cant_run3.csv` の時系列ログから、単行では発生せず**複数両連結編成でのみ発生する構造的競合**を特定した：

```text
tick 19980 (v=0.0001 b/s): cars=6, err= 2.89°, step= 0.63°/substep, stress=0.00001, derailed=false
tick 19981 (v=0.0001 b/s): cars=6, err= 8.61°, step= 4.55°/substep, stress=0.00002, derailed=false
tick 19982 (v=0.0005 b/s): cars=6, err=19.66°, step= 2.44°/substep, stress=0.00003, derailed=false
tick 19983 (v=0.0001 b/s): cars=6, err= 7.42°, step= 9.42°/substep, stress=0.00004, derailed=false
tick 19984 (v=0.0018 b/s): cars=6, err=47.96°, step=18.69°/substep, stress=0.00015, derailed=false
tick 19985 (v=0.0034 b/s): cars=6, err=92.47°, step= 6.63°/substep, stress=0.00012, derailed=false
tick 19986 (v=0.4409 b/s): cars=6, err= 2.21°, step= 0.36°/substep, stress=0.16673, derailed=TRUE  <-- 脱線
tick 19991 (v=0.0749 b/s): cars=4 (2a6c2e1c & 42e612f7 が解結)                                      <-- 2両連結破綻
```

### 根本原因
1. **緩和曲線（カント遷移区間）における隣接車両間のロール差と `KnuckleCoupler` の 3D 剛体拘束競合:**
   - 6 両編成が直線（`0°`）と大曲線（`10°`）の境界を跨ぐと、先頭〜中間車両と後尾車両で異なる物理ロール角（および内側レール支点リフト `innerRailLift`）が `ServerSubLevel` 剛体へ与えられる。
   - Loconautics の `KnuckleCoupler` 拘束は隣接 `ServerSubLevel` のローカル連結器アンカー間を 3D 空間で直結する一方、各車両の `RailGlue`（`GlueMode.RIGID`）は各自のロール角へ強制固定しようとする。
   - その結果、**60 Hz（`substeps = 3`）の `Rapier3D.step(dt)` 内で `RailGlue` と `KnuckleCoupler` の剛体拘束が真っ向から干渉**し、停車寸前の極低速状態（`v = 0.0001 b/s`）からでもわずか **6 ticks（0.3 秒）** でロール角誤差が `92.47°` まで指数発散して脱線・2 両連結破綻を引き起こす。
2. **MSPT 負荷悪化:**
   - 物理ロール有効時の大曲線 6 両編成では、拘束ソルバの反復増加により平均 MSPT が `3.89 ms → 8.10 ms`（p95 `4.60 ms → 15.95 ms`）へ悪化した（破綻しなかった `run2` でも `4.38 ms` と描画ロール比 `+0.5 ms` 増加）。
3. **既存フェイルセーフの健全性:**
   - なお、破綻発生時には本 Mod の `GEN_MISMATCH` 検知と保護エンベロープ（`brakeLatched = true`, `emg = 6.00 b/s²`）が即時介入して全車両を安全停止させ、サーバー例外は 0 件であった。また、無効化時の `poseTweak.reset(); poseTweak.snap();` により NBT への傾斜残留がないことも確認した。

---

## 4. 正式決定事項

1. **描画ロール限定（`ADOPT_VISUAL_ONLY`）を正式仕様として確定する。**
   - カント傾斜・振り子傾斜の表現は、引き続きクライアント専用 1 点 Mixin（`ClientSubLevelVisualRollMixin`）＋ Flywheel パンタグラフ水平維持（`BogeyPantographVisual`）＋ サーバー側軌道力学（`TiltingBogieController` による実効曲線上限速度・快適横加速度・蛇行動上限）の組み合わせを正式仕様とする。
   - 描画ロールは 6 両 4M2T EMU での `10°` 連続カント大曲線往復 3/3 回すべてにおいて **脱線 `0`・連結破綻 `0`・集電瞬断 `0`・異フィーダー橋絡 `0`・`max_coupling_stress <= 0.0037`・平均 MSPT `3.82–4.03 ms`** と完璧な安定性を実証した。
2. **`experimental_physical_roll` の扱い:**
   - `config/bullet_train-phase3.toml` の既定値 `experimental_physical_roll = false` を維持し、本番運用では使用しない（マルチカー連結編成では構造的に不安定であるため非推奨）。
   - 将来 Sable / Loconautics 本体が連結器拘束側にロール対応（6-DOF カント対応カプラー＋ネイティブ `RailGlue` カント統合）を公式実装した場合にのみ再評価を行う。
