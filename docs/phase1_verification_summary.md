# Phase 1 総合検証サマリー（Stage 1A ＋ Stage 1B）

- **総合判定:** **PASS**（`python scripts/verify_phase1.py --stage all --server-log run/logs/latest.log` にて **exit code `0` / `Overall : PASS`**、および `--self-test` **20/20 PASSED**）
- **検証環境:** Minecraft `1.21.1` / NeoForge `21.1.268` / Java `21` / Create `6.0.10` / Sable `2.0.6` (`sable_rapier` `2.0.6`, `substepsPerTick = 2`, `dt = 0.025 s`) / Create Simulated `1.3.3` / Create: Loconautics `0.1.4BETA` / CEE `1.21.1-1.1.4` / Flywheel `1.0.6`
- **不変ガードレール遵守:**
  - 走行中の `BlockState` 書換え: **0 件**
  - `LevelTickEvent.Post` での Sable 剛体直接書込み: **0 件**（全車体＋全 `GhostWheelBodies` へ `ForgeSablePrePhysicsTickEvent` 境界で均一 `dv_world` を同期適用）
  - メインスレッド CEE ソルバー待機 (`Future#get()` 等): **0 件**（最大 `13,900 ns = 0.014 ms`）
  - サーバー側 Mixin: **0 件**（クライアント専用 `ClientSubLevel#renderPose(float)` 1 点 Mixin のみ使用し、`logicalPose()` および水平物理集電座標へ一切干渉せず）
- **総取得実機ログ:** 本番 **44 ラン（合計 `29,131` 行）**［Stage 1A: 23 ラン `20,662` 行 (`run/logs/bullet_train/phase1a/`) ＋ Stage 1B: 21 ラン `8,469` 行 (`run/logs/bullet_train/phase1b/`)］＋ 参考比較 `bench_chunk_off_run1.csv`（`825` 行）＋ 3×3 / 5×5 車体断面収容性検証レポート（`docs/phase1_clearance_report.md`）

---

## 1. Phase 1 全検証ゲート一覧

| ゲート | 区分 | 試行数 | 判定 | 主要実測値 |
|---|---|---:|:---:|---|
| **1A-T1** | 6 両・2 基パンタ 2 フィーダー通過 | 10 回 | **PASS** | 異フィーダー橋絡 **0 / 10 回**、旧世代・TTL 採用 **0 件**、`AUTO` 独立同時跨ぎ **52 tick**、`CLOSE` 強制閉鎖フォールバック橋絡 **0 件**、待機最大 **`13,900 ns`** |
| **1A-T2** | 高圧遮断と制御通信独立性 | 3 回 | **PASS** | HV 遮断 `971 tick` 中 `control_link_active = true` **100%**、HV `0 W` 状態で保証制動 `6.0 b/s²` 連続 **`364 tick`** 能動介入、`min_stop_margin = 16.163 m` |
| **1A-T3** | 6 両編成チャンク最適化 | 3 回 | **PASS** | 最大 **`1,837 / 4,096`**（Phase 0B 単行最大 `3,095` 比 **`-40.65%` / `-1,258` 削減**、同一 6 両 `off` (`2,232`) 比 `-17.7%`）、Sticky Permit 剥離 **0 件**、停止後 6 両 Tier 1 維持 **100%** |
| **1A-T4** | 6 両 EMU 実車規模電力スケーリング | 3 回 | **PASS** | `scale = 7.50`：加速ピーク **`1,135.17 kW`**、75 b/s 巡航平均 **`966.16 kW`**（`74.803 b/s`）、最小車端電圧 **`10,564.9 V`**、最大パンタ電流 **`85.80 A`**（銅架線限界 `199.8 A` に対し余裕 **`+114.00 A`**）、変圧器熱余裕 **`+94.83 kW`** |
| **1A-REG** | 6 両 EMU 停止保護回帰（無人含む） | 4 回 | **PASS** | 最小停止余裕 **`16.154 m`**（完全 0 名無人 `16.179 m`）、許可前発車 **0 件**、停止後 6 両 Tier 1 維持 **100%** |
| **1B-T1** | 連続カント大曲線＋分岐器整合 | 3 回 | **PASS** | 2 エッジ大曲線（`R = 56.0 b`, `±10.00°`）境界通過 **6 回**・最大角度段差 **`0.000000 rad`**、次数 3 分岐器通過 **`35 tick`**・最大カント **`0.000000 rad`**・最大通過速度 **`21.718 b/s`**（制限 `22.0 b/s` 以下）、1-hop 再計算正常動作確認 |
| **1B-T2** | ロール変化率制限（`L_t` 長短比較） | 6 回 | **PASS** | `L_t = 32.0 b`（ロール制限 **`61.115 b/s`**・遷移域ピーク **`28.676 b/s`**）vs `L_t = 8.0 b`（ロール制限 **`15.279 b/s`**・遷移域ピーク **`15.038 b/s`**）で自動減速・上限厳守を確認 |
| **1B-T3** | 振り子台車比較＆`56 b/s` 超蛇行動上限 | 12 回 | **PASS** | 在来線急曲線（`R ≈ 32 b`, `0°` カント）上限：**通常 `22.822` ＜ 自然振り子 `25.640` ＜ 制御振り子 `29.729 b/s`**、追従遅れ **`0.04315 rad` → `0.00258 rad`（`-94.0%` 改善）**、`comfortTiltFactor` / `derailTiltFactor` 分離確認、直線 `56 b/s` 超で蛇行動警告 **`18 tick`**・最大振幅 **`0.01499 rad`**・速度上限 **`56.554 b/s`** 拘束を確認 |
| **1B-T4** | 3×3 / 5×5 車体断面収容性検証 | 実測 | **PASS** | `create:flywheel` 実寸 OBJ（直径 `2.746 b` × 軸長 `0.625 b`）を解析し、5×5 断面は余裕 `+0.127 b` で収容可、3×3 断面はフライホイール干渉を定量特定し Phase 2 電源設計案を `docs/phase1_clearance_report.md` へ文書化 |
| **SERVER-LOG** | `run/logs/latest.log` 異常検知 | 全稼働 | **PASS** | 例外・デッドロック・Watchdog 警告 **`0 件`** |

---

## 2. Stage 1A 検証詳細（直線 6 両 EMU）

詳細トレースと 23 ラン個別結果は `docs/phase1a_verification_summary.md` を参照。要点は以下の通り：
- **2 基パンタ＋高圧母線 2 段階 BBM:** `AUTO` モードでは 3–4 号車間連絡遮断器を開放して前後 3 両ユニット独立 2 段階 `SWITCHING_BREAK` を行い、異フィーダー同時跨ぎ中（`52 tick`）も橋絡 0 件で無停電通過。`CLOSE` 強制閉鎖時でも導通母線グループ全体を一括遮断して構造的に橋絡を 0 件に保証。
- **高圧遮断と制御通信独立性:** `breaker_mode = open` で高圧電力が `0 W` になっても `control_link_active = true` を 100% 維持し、保証制動 `6.0 b/s²` で確実に停止。
- **チャンク最適化:** Tier 1 `margin = 0`・速度連動動的先読み `clamp(d_stop(v)+96, 128, 640)`・走行中後方解放（`>= 20 ticks && >= 48 b`）の 3 施策により、6 両編成ながら Phase 0B 単行最大 `3,095` から **`1,837 / 4,096`（`-40.65%`）** へ大幅圧縮し、Sticky Permit と停止後 6 両 Tier 1 維持 100% を保持。
- **電力スケーリングと既製変圧器上限:** 12 kV 帯・油浸＋放熱器付きマルチブロック変圧器（連続放熱限界 `1.23 MW`）1 基あたり、6 両 EMU 1 編成（`max_traction_power_w = 1.10 MW`）を熱余裕 `+94.83 kW`・銅架線電流余裕 `+114.0 A` で連続運用可能と確定。

---

## 3. Stage 1B 検証詳細（連続カント・分岐器・レンチ GUI・振り子台車）

### 3.1 コース構成および永続化カント実測（`bullet_train_high_speed_track.dat`）
- **HSR 大曲線＋分岐コース（`(0, -60, 120)` 起点、`HighSpeedTrackBlock`、`nodes = 26`）:**
  - カーブ第 1 区間 `(121.0,-60,120.5) -> (162.0,-60,138.0)`（`45.73 b`, `cant = [0.00°, +10.00°, +10.00°]`, `L_t = 32.0 b`）
  - 中間 `PD` 1 ブロック接続橋渡し `(162.0,-60,138.0) -> (163.0,-60,139.0)`（`1.41 b`, `cant = [+10.00°, +10.00°, +10.00°]`）
  - カーブ第 2 区間 `(163.0,-60,139.0) -> (180.5,-60,180.0)`（`45.75 b`, `cant = [+10.00°, +10.00°, 0.00°]`, `L_t = 32.0 b`）
  - 次数 3 分岐器 `(180.5,-60,231.0)` に接続する全 3 エッジで `turnout = true`・`cant = 0.00°` を強制。
- **在来線急曲線コース（`(0, -60, 360)` 起点、`create:track`、`R ≈ 32 b`、カント `0°`、`nodes = 18`）**
- **クライアント実機目視＆GUI 確認:**
  - Flywheel 1.0.6 `HighSpeedTrackVisual` にて連続カント曲線（内側レール支点持ち上げ・楔形基礎スカート・中間ジャンクションの連続傾斜）・`LightShaders.FLAT`＋`CardinalLightingMode.CHUNK` による継ぎ目のないライティング・日本語／英語両対応の `CantConfigScreen`（レンチ右クリック開閉・ホイール操作でのリアルタイム仮プレビュー・Shift+レンチ撤去共存）を実機クライアントで確認済み。

### 3.2 `1B-T1`（連続カント・分岐器整合 ×3 回）
- **ファイル:** `1b_t1_run1..3.csv`（正逆往復 3 回、計 `1,346` 行）
- **実測:**
  - 連続カント曲線実測曲率半径: `R_min = 56.0 b`、曲率・カント符号一致率 100%（正方向 `+10.00°` / 逆方向 `-10.00°`）
  - 2 エッジ連結ジャンクション（`PD` 1 ブロック橋渡し前後）境界通過: **計 6 回**、最大角度段差 **`0.000000 rad`**（0° 落ち込み・段差 0 件）
  - 分岐器通過: **計 `35 tick`**、最大カント **`0.000000 rad`**、最大通過速度 **`21.718 b/s`**（制限 `22.0 b/s` を前方ブレーキパターンで自動遵守）
  - 1-hop 境界再計算カウンタ: `one_hop_recalc_count = 4`

### 3.3 `1B-T2`（ロール変化率制限：`L_t = 32.0 b` vs `L_t = 8.0 b` 各 3 回）
- **ファイル:** `1b_t2_long_run1..3.csv`（計 `1,249` 行）vs `1b_t2_short_run1..3.csv`（計 `1,489` 行）
- **実測比較（`theta_dot_max = 0.50 rad/s`, `cant = 10.0° = 0.17453 rad`）:**

| 条件 | 実測平均 `L_t` | 理論・実測ロール速度制限 | 緩和区間ピーク通過速度 | 上限超過 |
|---|---:|---:|---:|:---:|
| 長緩和曲線（`long` ×3） | **`32.0 b`** | **`61.115 b/s`** | **`28.676 b/s`** | **0 件** |
| 短緩和曲線（`short` ×3） | **`8.0 b`** | **`15.279 b/s`** | **`15.038 b/s`** | **0 件** |

- `L_t` を `32 b -> 8 b` へ短縮した際、ロール変化率制限 $v \cdot |d\theta/ds| \le \dot{\theta}_{\max}$ に従い上限速度が `61.115 -> 15.279 b/s`（`-75.0%`）へ自動低下し、前方ブレーキパターンが進入前に `15.038 b/s` へ減速・維持することを全 3 回で確認。

### 3.4 `1B-T3`（振り子台車比較 ×9 回 ＋ `56 b/s` 超蛇行動上限 ×3 回）
- **曲線比較ファイル（在来線 `R ≈ 32 b`, カント `0°`, `051904e8`）:** `1b_t3_std_run1..3.csv` / `1b_t3_passive_run1..3.csv` / `1b_t3_active_run1..3.csv`（計 `2,762` 行）

| 台車 Tier | `comfortTiltFactor` | `derailTiltFactor` | 曲線通過上限速度（平均） | 通常台車比 | 平均傾斜追従遅れ |
|---|---:|---:|---:|---:|---:|
| 通常台車 (`standard`) | `0.00` | `0.00` | **`22.822 b/s`** | 基準 | — |
| 自然振り子 (`passive_tilting`) | `0.85` | `0.50` | **`25.640 b/s`** | **`+12.3%`** | **`0.04315 rad`** (`2.47°`) |
| 制御付き振り子 (`active_tilting`) | `0.95` | `0.80` | **`29.729 b/s`** | **`+30.3%`** | **`0.00258 rad`** (`0.15°`, **`-94.0%`**) |

- **蛇行動上限ファイル（直線 6 両 EMU `b7001844`, `active_tilting`）:** `1b_t3_hunting_run1..3.csv`（計 `1,623` 行）
  - `56.0 b/s`（約 200 km/h）超過時に全 3 回で蛇行動警告（計 **`18 tick`**、最大振幅 **`0.01499 rad`**）が発動し、`hunting_speed_cap = 56.5 b/s` による自動牽引遮断＋保護制動で最大速度を **`56.554 b/s`**（許容上限 `60.0 b/s` に対し十分余裕）に拘束。
- **Stage 1B 全 21 ラン（`8,469` 行）サーバー負荷:** `tick_ms` 平均 **`2.54 ms`** / p95 **`5.48 ms`** / 最大 **`96.45 ms`**（脱線 0 件）。

---

## 4. Stage 1B 実機検証で発見・修正した重要不具合（すべて解決・コミット済み）

1. **Create `TrackEdge#getDirection(false)` の符号規約（`1506aa8`）:** `getDirection(false)` が既に進行方向 `pos(1.0) - pos(0.75)` を返すことを `javap -c` で確認し、`HighSpeedTrackSavedData` の不要な `.scale(-1.0)` を除去して連続 2 エッジカーブ＋1 ブロック `PD` 接続橋渡しを完全成立させた。
2. **Create `TrackEdge#getDirectionAt(double)` の距離引数単位（`a1510b9`）:** 引数が正規化 `t ∈ [0, 1]` ではなくブロック距離 `s ∈ [0, length]` であることを `javap -c` と生 CSV から特定し、`CantMath` / `TiltingBogieController` 全 4 箇所を修正（実測曲率半径 `R = 56.0 b` / `32.0 b` を正確に復元）。
3. **`HighSpeedTrackVisual` のモデルロード・`RenderShape`・ライティング（`9216091` / `5bacf77`）:**
   - `ModTrackMaterials` を `.standardModels()` から Create 標準ベイクモデルを使う `.defaultModels()` へ修正。
   - `Models.block` に渡す際のみ `HAS_BE=false`（`RenderShape.MODEL`）を使用しつつ、ワールド側は `ENTITYBLOCK_ANIMATED` を維持して Z-fighting を防止。
   - 接続点ブロック・基礎スカート・仮プレビューを `LightShaders.FLAT`＋`CardinalLightingMode.CHUNK` へ統一し、`ShaderLightVisual` 下でのブラックアウトを完全解消。
4. **レンチ GUI の完全日本語化（`9222dc6`）:** `CantConfigScreen` の全テキスト・モード名・ツールチップ・テレメトリ行を `Component.translatable` 化し、`ja_jp.json` / `en_us.json` 全 20 キーを追加。

---

## 5. Phase 2 への申し送り事項

1. **3×3 / 5×5 車載電源設計（`docs/phase1_clearance_report.md` 結論）:**
   - `5×5` 車体は `create:flywheel`（直径 `2.746 b`）を余裕 `+0.127 b` で収容可能だが、`3×3` 車体（内幅 `1.0〜2.0 b`）では `create:flywheel` が外板を貫通する。Phase 2 の `TrainComputer` 補助電源には、SU 機械式バックアップ（5×5 向け）と並行して **`1×1×1` 小型車載バッテリー（3×3 向け）** のデュアル構成を採用することを推奨。
2. **既製油浸変圧器と複数編成同時き電:**
   - 現行 CEE 既製油浸変圧器（`1.23 MW` 放熱上限）は 12 kV 帯で 6 両 EMU 1 編成（`1.10 MW`）に適合。Phase 2 で同一き電区間へ複数編成＋回生協調ブレーキを導入する際は、回生エネルギーの他編成融通によるピーク削減効果と変電所並列構成を検証する。
3. **クライアント描画ロール・VVVF 連携フックの準備完了:**
   - `SyncCarriageVisualPayload` には Phase 2 以降で使用する `vvvfNotch` フィールドを予約済みであり、`ClientSubLevelVisualRollMixin`（クライアント専用 1 点 Mixin）と `BogeyPantographVisual` の逆回転水平維持はそのまま Phase 2 の ATC/ATO・VVVF・空力システムへ引き継ぎ可能。
4. **Phase 1 成果物一覧:**
   - 調査レポート: `docs/phase1_probe_report.md`
   - 車体断面収容性レポート (`1B-T4`): `docs/phase1_clearance_report.md`
   - Stage 1A 個別サマリー: `docs/phase1a_verification_summary.md`
   - Phase 1 総合サマリー: `docs/phase1_verification_summary.md`（本書）
   - 自動検証スクリプト: `scripts/verify_phase1.py`（Stage 1A / 1B / ALL 対応・20 ケース自己テスト内蔵）
   - 生 CSV ログ: `run/logs/bullet_train/phase1a/`（23 本番＋1 比較）・`run/logs/bullet_train/phase1b/`（21 本番）
