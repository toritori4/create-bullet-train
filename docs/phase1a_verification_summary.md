## Phase 1 Stage 1A 検証サマリー（直線 6 両 EMU・2 基パンタ＋高圧母線・チャンク最適化・実車規模電力スケーリング）

- **判定:** **PASS**（`python scripts/verify_phase1.py --server-log run/logs/latest.log` にて **exit code `0` / `Overall: PASS`**）
- **検証環境:** MC `1.21.1` / NeoForge `21.1.268` / Create `6.0.10` / Sable `2.0.6` (`sable_rapier` `2.0.6`, `substepsPerTick = 2`, `dt = 0.025 s`) / Create Simulated `1.3.3` / Create: Loconautics `0.1.4BETA` / CEE `1.21.1-1.1.4`
- **アーキテクチャ制約遵守:** **Mixin ゼロ**、走行中 `BlockState` 書換え **0 件**、メインスレッド `Future#get()` ブロッキング待機 **0 件**、`LevelTickEvent.Post` での剛体直接書込み **0 件**
- **1A-T1 (6 両・2 基パンタ 2 フィーダー境界通過 10 回):** **PASS**（異フィーダー橋絡 **0 / 10 回**、旧世代・TTL 超過採用 **0 件**、`AUTO` 連絡遮断器開放時の独立同時跨ぎ給電 **52 tick**、`CLOSE` 強制閉鎖フォールバック正逆 2 回とも橋絡 **0 件**、メインスレッド待機最大 **`13,900 ns` = `0.014 ms`**）
- **1A-T2 (高圧母線遮断と制御通信独立性 3 回):** **PASS**（`breaker_mode=open`・HV 電力 **`0.0 W`**・`control_link_active=true` 100% 下で全 3 回 **`121〜122 tick`（計 `364 tick`）連続の保証制動 `applied_brake = 6.000 b/s²`** 能動介入、`min_stop_margin = 16.163 m`、超過 **0 件**）
- **1A-T3 (6 両編成チャンク最適化 3 回＋同一 6 両 `off` 比較 1 回):** **PASS**（6 両最大 **`1,837 / 4,096`**［Phase 0B 単行最大 `3,095` 比 **`-40.65%` / `-1,258` チャンク削減**、同一 6 両 `chunk_opt=off` (`2,232`) 比 **`-17.7%` 削減**］、Sticky Permit 剥離 **0 件**、停止後 6 両 Tier 1 維持 **100.0%**）
- **1A-T4 (6 両 EMU 実車規模電力スケーリング実測 3 回):** **PASS**（`mass = 221.2`, `mechanical_power_scale = 7.50`：加速ピーク **`1,135.17 kW`**、75 b/s 巡航平均 **`966.16 kW`** [`74.803 b/s`]、最小車端電圧 **`10,564.9 V`**、最大パンタ電流 **`85.80 A`**［銅架線熱破断限界 `199.8 A` に対し余裕 **`+114.00 A`**］、油浸変圧器連続放熱限界 `1,230 kW` に対し余裕 **`+94.83 kW`**）
- **1A-REG (6 両 EMU 停止保護回帰 4 回 / うち完全 0 名無人 1 回):** **PASS**（最小停止余裕 **`16.154 m`**、超過 **0 件**、停止後 2 秒間 `bench_load 75` 維持で許可前発車 **0 件**、停止後 6 両全車体 Tier 1 維持 **100.0%**）
- **サーバーログ異常検知 (`run/logs/latest.log`):** **PASS（異常 0 件）**（例外・デッドロック・Watchdog 警告 0 件）

---

## 1. 試験構成と固定条件

| 項目 | 固定値・実測環境 |
|---|---|
| 試験速度・物理サブステップ | **`75.0 b/s`**、`substepsPerTick = 2` (`dt = 0.025 s`)、コライダー準備推定 **`+2 tick`**、Phase 0A 停止パラメータ無変更（`b_min = 6.0 b/s²`, `tau = 0.15 s`, `margin_m = 16.0 b`, `reaccel_hysteresis = 20 ticks`） |
| 6 両連結 EMU 編成 | 既設直線軌道 `(5,-60,-10) → (2504,-60,-10)` 上にナックルカプラーで物理連結した 6 両編成（`consists=1, cars=6`, 全長 `len = 56.1 b`, 総慣性質量 `mass = 221.2〜233.3`［全車体＋全 `GhostWheelBodies`］） |
| パンタグラフ＆高圧母線 | `pantograph_car_numbers = "2,5"`（2 号車 P1 / 5 号車 P2 の独立 3D スイープ集電）、`bus_tie_coupler_after_car = 3`（3–4 号車間自動連絡遮断器）、隣接車間 `HvBusCoupler` 仮想抵抗 **`0.02 Ω`**、標準軌道帰線抵抗 **`0.85 Ω`/両**（6 両並列実効 `0.142 Ω`） |
| 架線＆変電所設備 | 第 1 給電区間 `F_ffffff3fffffefc4_0`（`x = 5..1503`, 39 スパン）｜エアセクション `x = 1503 \| 1505`｜第 2 給電区間 `F_1787fffff6fca_0`（`x = 1505..2305`, 20 スパン）。両変電所とも 8 ロータ `AlternatorBrushes` @ 256 RPM ＋油浸 `TransformerCore`（放熱 `1.23 MW`、無負荷 `11,795.8 V`、`R_th ≈ 4.6 Ω`） |
| 電力・チャンク設定（`bullet_train-phase1.toml`） | `mechanical_power_scale = 7.5`, `max_traction_power_w = 1.10 MW`, `max_unit_power_w = 550 kW`, `bus_overcurrent_trip_a = 185.0 A`, `chunk_optimization_enabled = true`（Tier 1 `margin = 0`, 動的先読み `clamp(d_stop(v)+96, 128, 640)`, 走行中後方解放 `>= 20t && >= 48b`） |
| 総取得ログ量 | **本番 23 CSV（合計 `20,662` 行）＋ 比較用 `bench_chunk_off_run1.csv`（`825` 行）**（`run/logs/bullet_train/phase1a/`） |

---

## 2. 全 5 検証ゲート詳細実測値

### 2.1 `1A-T1`（6 両・2 基パンタ 2 フィーダー境界通過 10 回）
- **ファイル:** `1a_t1_run1..8.csv`（`breaker_mode=auto` 正逆各 4 回）＋ `1a_t1_run9..10.csv`（`breaker_mode=close` 正逆各 1 回）
- **実測:**
  - 異フィーダー橋絡（`bridging_detected == true` および構造的閉鎖橋絡アサーション）: **10 回中 0 件**
  - 旧世代解・TTL 超過解採用: **0 件**
  - メインスレッド待機時間: 最大 **`13,900 ns` (`0.014 ms`)**（上限 `500,000 ns`）
  - 2 段階 `SWITCHING_BREAK` 総計: **`36 tick`**、`AUTO` 連絡遮断器開放総計: **`108 tick`**、**`AUTO` 独立異フィーダー同時跨ぎ給電: `52 tick`**
- **実測トレース A（`AUTO` モード：前後ユニット独立 BBM ＋ 同時跨ぎ独立給電）:**
  - 前位パンタ（P1）がエアセクションに進入した瞬間、3–4 号車間連絡遮断器を自動開放（`tie_breaker_closed = false`）。Unit A（P1）が 2 段階 `SWITCHING_BREAK` → 旧カットおよび連絡遮断器開放を `FinishElectricSimulationEvent` で確認 → `CONNECTING` → `ENERGIZED (F2)` へ遷移する間も Unit B（P2）は `F1` 側で独立給電を維持。その後 Unit A = `F2`・Unit B = `F1` の異フィーダー同時跨ぎを `tie_breaker_closed = false`・`bridging_detected = false` で安全通過し、P2 が独立 2 段階 BBM で `F2` へ揃った後に自動再閉鎖（`tie_breaker_closed = true`）。
- **実測トレース B（`CLOSE` モード強制閉鎖フォールバック：`1a_t1_run9.csv` tick `173710..173721`）:**
  - `173710–173711`: 連絡遮断器閉鎖状態（`tie=true`）で異フィーダー跨ぎを検知 → **導通母線グループ全体（P1・P2 双方）が即座に `SWITCHING_BREAK`（`V=0.0 V`, `u=0`）** へ遷移し、両カット消滅を TAIL で確認。
  - `173712–173718`: 先頭側パンタ（P2）のみ `F1` へ `CONNECTING → ENERGIZED` (`10,701 V`, `u=2`) し、旧フィーダー側に残る後位パンタ（P1）は **`DISCONNECTED` 隔離を維持**（橋絡 0 件）。
  - `173719–173721`: P1 が `F1` へ進入した時点で安全に再投入（`CONNECTING → ENERGIZED`）。

### 2.2 `1A-T2`（高圧母線遮断と制御通信の独立性 3 回）
- **ファイル:** `1a_t2_run1..3.csv`（75 b/s 巡航中に `freeze_permit true` → 保護曲線直前 `d_ready ≈ 533 m` で `set_breaker open` を実行）
- **実測:**
  - 高圧遮断区間合計: **`971 tick`**（全 tick で `drawn_power_w = 0.0 W`・`hv_energized_units = 0`・`applied_traction = 0.0`）
  - 制御通信導通率（`control_link_active == true`）: **100.0%（欠落 0 件）**
  - **HV 電力 `0 W` 状態での保証制動能動介入:** 各ラン **`121〜122 tick`（計 `364 tick`）連続で `applied_brake = 6.000 b/s²`** が全 6 両へ同期適用され、全 3 回とも `tip_s <= permit_end_s` で安全停止（最小停止余裕 **`16.163 m`**）。

### 2.3 `1A-T3`（6 両編成チャンク最適化 3 回 ＋ 同一 6 両 `off` 比較）
- **ファイル:** `1a_t3_run1..3.csv`（`chunk_opt=on`）および参考比較 `bench_chunk_off_run1.csv`（同一 6 両で `chunk_opt=off`）
- **定量比較:**

| 条件 | `max_effective_loaded_chunks` | `max_tier1_effective` | `max_tier2_effective` | `max_hsr_added` | Phase 0B 単行 (`3,095`) 比 | 予算上限 (`4,096`) 占有率 |
|---|---:|---:|---:|---:|---:|---:|
| Phase 0B 単行（`chunk_opt=off`） | `3,095` | `1,001` | `2,954` | `3,095` | 基準 | `75.6%` |
| 6 両 EMU（`chunk_opt=off`） | `2,232` | `957` | `2,100` | `950` | `-27.9%` | `54.5%` |
| **6 両 EMU（`chunk_opt=on`, 3 点圧縮）** | **`1,837`** | **`837`** | **`1,775`** | **`775`** | **`-40.65%` (`-1,258`)** | **`44.8%`** |

- **不変条件:** Sticky Permit 剥離 **`0 件`**、停止後 6 両全車体占有 Tier 1 維持率 **`100.0%`**（静止時 `eff = 860〜985`、`look = 128 b`）。

### 2.4 `1A-T4`（6 両 EMU 実車規模電力スケーリング実測 3 回）
- **ファイル:** `1a_t4_run1..3.csv`（`mass = 221.2`, `mechanical_power_scale = 7.50`, `max_traction_power_w = 1.10 MW`）
- **実測:**
  - **0→75 b/s 加速ピーク電力:** **`1,135.17 kW`**（単一変電所区間クランプ `1,100.3 kW`、エアセクション両変電所独立同時給電時の過渡合計ピーク `1,226.3 kW`［各変電所約 `613 kW` 負担］）
  - **75 b/s 巡航平均電力:** **`966.16 kW`**（巡航 p95 `1,100.25 kW`、巡航平均速度 **`74.803 b/s`**）
  - **最小車端電圧:** **`10,564.9 V`**（無負荷 `11,795.8 V` 比 `-10.4%`、低電圧トリップ `1,500 V` に対し十分余裕）
  - **最大パンタ電流:** **`85.80 A`**（総電流最大 `108.07 A`、CEE 銅架線連続熱破断限界 `199.8 A` に対し余裕 **`+114.00 A`**）
  - **既製油浸変圧器での運用上限確定:** 油浸＋放熱器付きマルチブロック変圧器（連続放熱限界 `1,230 kW`）1 基あたり、12 kV 帯で **6 両 EMU 1 編成（`max_traction_power_w = 1.10 MW`）を熱余裕 `+94.83 kW` で連続運用可能**。同一き電区間へ複数編成を同時投入する場合は、変電所 2 基並列または `max_traction_power_w` / `mechanical_power_scale` の調整、もしくは将来フェーズでの専用き電変電所を検討する。

### 2.5 `1A-REG`（6 両 EMU 停止保護回帰 4 回・うち完全 0 名無人 1 回）
- **ファイル:** `1a_reg_run1..3.csv`（有人・遠隔停止 3 回）＋ **`1a_reg_unmanned_run4.csv`（オンラインプレイヤー 0 名・`forceload` 0 確認済みの完全無人 1 回）**
- **実測:**
  - `tip_s <= permit_end_s`: **全 4 回 PASS（超過 0 件、最小停止余裕 `16.154 m`、無人ラン `16.179 m`）**
  - 停止後 2 秒間 `bench_load 75` 維持中の許可前発車: **0 件**（無人ラン停止後最大残留速度 `0.017 b/s <= 0.05 b/s`）
  - 連続制動時減速度: ブレーキ単体 **`6.000 b/s²`** / 普遍抵抗込み実効減速度最大 **`12.489 b/s²`**（`6.0 + 0.09*72.1` 理論値一致）
  - 停止後 6 両全車体占有 Tier 1 維持率: **100.0%**（無人ランも完全 0 名・`forceload` 0 で 6 両維持を確認）

---

## 3. 実機検証で発見・反映したハードニング修正（Stage 1A 内で完了）

1. **低電圧トリップ時の負荷遮断＋低電圧垂下（UV Droop）（`Phase0aOrchestrator.java`）:**  
   初回ドライラン（Phase 0B 残存 `500 Ω` 直列抵抗による `R_th = 505.9 Ω` 弱き電状態）で発覚した「定電力負荷 `R = V² / P` の電圧崩壊ラッチ」を解消するため、低電圧トリップ時の無負荷待機復帰と定格 75% 未満での二次垂下（UV Droop）を実装。
2. **6 両編成停止直前のナックルカプラー弾性バウンス減衰（`TrainPhysicsBridge.java`）:**  
   初回無人ランの厳格検証で検知した停止直後 3 mm（`0.116 b/s`）のカプラー弾性リバウンドを解消するため、停止直前クランプ域（`speed <= max(0.25, brakeAccel * dt)`）で各車両および各 `GhostWheelBody` の個別残留速度を減衰させる制御を追加し、無人再計測 `1a_reg_unmanned_run4.csv` で `max_stop_v = 0.017 b/s`（発車誤検知 0 件）を実証。

---

## 4. 全 23 ラン（`20,662` 行）通算パフォーマンス＆Stage 1B への申し送り

- **`main_thread_wait_ns`:** 平均 **`118.5 ns`** / p95 **`200 ns`** / 最大 **`13,900 ns` (`0.014 ms`)**
- **`cee_solve_ms`:** 平均 **`0.157 ms`** / p95 **`0.207 ms`** / 最大 **`6.984 ms`**
- **`tick_ms`:** 平均 **`4.615 ms`** / p95 **`7.350 ms`** / 最大 **`65.842 ms`**（250 ms 超スパイク 0 件）
- **6 両連結安定性:** 全 24 ラン（延べ走行距離 `> 30 km`）で脱線・解結・カプラー破断 **0 件**
- **Stage 1B 着手前提:** Stage 1A 全 5 ゲート＋`latest.log` が完全 PASS したため、**Stage 1B（`HighSpeedTrackBlock`・連続カント描画＆`CantConfigScreen`・振り子式台車・蛇行動上限・3×3/5×5 車体断面収容性）** へ進む準備が整った。Stage 1B 着手時は承認済み方針に従い、`flywheel-neoforge-1.21.1-1.0.6.jar` の `libs/` 抽出＋`deps-lock.json` 記録、およびクライアント専用 `ClientSubLevel#renderPose(float)` 1 点 Mixin（Sable 物理姿勢・水平集電座標への非干渉維持）を適用する。
