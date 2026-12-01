## Phase 0A 検証サマリー
- 判定: **PASS**
- 検証環境: MC `1.21.1` / NeoForge `21.1.268` / Create `6.0.10` / Sable `2.0.6` (`sable_rapier` `2.0.6`) / Create Simulated `1.3.3` / Loconautics `0.1.4BETA` (`f0e9733e1fa5c95c2386ae9feadab75fc1765caf96d126f8db32f0a2c44f8e9e`) / CEE 除外 / Dedicated Server (`--nogui`, Java 21)
- 実測物理仕様: 1 game tick = `2` substeps (`dt = 0.025 s`) / 物理境界フック = `ForgeSablePrePhysicsTickEvent` (`EventPriority.HIGH` + `EventPriority.LOW`, Mixin 不使用) / コライダー準備 = 推定 `+2 tick`（事前生成済み 75.0 b/s 環境で異常 0 件を確認）
- 0A-T1 (ベースライン 3x3回): **PASS**（二重計上: **なし**、重複適用: **なし** — `uncontrolled` 超過減速度中央値 `0.1190 b/s²`、`vanilla_brake` `2.3199 b/s²`、`hsr_protection` `5.9945 b/s²` vs 設定 `b_min = 6.0000 b/s²`、普遍抵抗傾き `0.090` 一致）
- 0A-T2 (許可延伸停止 10回 / うち無人 3回): **PASS**（最大超過: `0.0 b`、最大遅延: `2 tick` (`0.10 s <= tau = 0.15 s`)、最小停止余裕: `16.1884 b`）
- 0A-T3 (指令欠落 6回): **PASS**（旧駆動残留: `0件`、最大超過: `0.0 b` — 巡航中 3 回＋減速中 3 回すべて `EXPIRED` 検知即座に `applied_traction = 0`・`applied_brake = 6.0` で停止）
- 0A-T4 (世代変更・再発車抑止 6回): **PASS**（許可前発車: `0件`、停止後 Tier 1 消失: `0件` — 走行中 3 回＋停止中 3 回すべて `GEN_MISMATCH` 抑止後に再確立・20 tick ヒステリシス経由で正常再発車）
- 0A-T5 (予算枯渇 3回): **PASS**（最大実効ロードチャンク数: `1795`、Sticky Permit 剥離: `0件`、最大超過: `0.0 b`）
- 次フェーズ（Phase 0B: CEE 統合）への申し送り事項:
  1. **80 b/s 超対応時のサブステップ数:** Loconautics の `SableTrainDriver#MAX_SUBSTEP_SLIDE = 2.0` により、既定 `substepsPerTick = 2` (`dt = 0.025 s`) では軌道前進クランプ上限が `80.0 b/s` となる。Phase 0A の `75.0 b/s` は範囲内で通過したが、80 b/s 超を扱うフェーズでは `sable-server.toml` の `sub_level_substeps_per_tick >= 3`（上限 `120.0 b/s`）への引き上げが必要。
  2. **`GhostWheelBodies` 慣性結合の維持:** Loconautics の各車体 SubLevel は `GhostWheelBodies.wheelBodiesOf(subLevelId)` の車輪剛体群と Rapier 並進拘束で結合されており、軽量単行車では約 23% の並進慣性を車輪側が持つ。Phase 0B 以降の駆動力・回生制動・常用ブレーキ力積でも、車体 SubLevel 単独ではなく車体＋全 `GhostWheelBodies` へ同一 `dv_world` で適用する方式を維持すること。
  3. **高速巡航時の Sable 普遍抵抗（`DEFAULT_UNIVERSAL_DRAG = 0.09f`）:** 75.0 b/s 走行時には普遍抵抗だけで `0.09 * 75 = 6.75 b/s²` 相当の減衰が常時作用するため、Loconautics 標準駆動（`baseAcceleration = 3.0`）のみでは 75 b/s を定常維持できない。Phase 0B の CEE 主電動機トラクション出力設計では、この普遍抵抗を上回る推力・電力予算（および `loconautics-server.toml` の `bearingAxleMaxSpeed` 上限設定）を前提に設計すること。
  4. **未生成チャンクでのコライダー準備 `+2 tick` 再校正:** 本試験は事前生成済みフラットワールドで `collider_ready_delay_ticks = 2` の安全性を実証した。未生成チャンクを含む Phase 2〜3 検証ではチャンク生成・ライティング遅延を含む再校正を行うこと。
  5. **停止直前の微小速度ヒステリシス改善メモ:** `d_ready` が `margin_m` に近い状態で `v ≈ 0.055 b/s` まで減速した際、一時的に `d_ready >= d_stop` 条件へ戻ると `brakeAccel = 0` で 1〜2 秒惰行する挙動が `0A-T3` 途中で観測された。Phase 0B/1 では `permitFrozen` 中の `brakingLatched` 維持時に完全停止まで `b_min` を保持する微調整を検討すると停止キレがさらに向上する。

---

## 検証詳細データ

### 固定試験パラメータ（`config/bullet_train-phase0a.toml` / `config/loconautics-server.toml`）
- `b_min = 6.0 b/s²` / `tau = 0.15 s`（3 ticks） / `residual_accel_during_delay = 6.0 b/s²` / `margin_m = 16.0 b`
- `target_test_speed_bps = 75.0 b/s` / `collider_ready_delay_ticks = 2` / `reaccel_hysteresis_ticks = 20` / `stop_speed_threshold_bps = 0.05 b/s`
- `default_global_budget_cap = 4096` / `max_forward_lookahead_blocks = 640.0 b` / `loconautics.train.bearingAxleMaxSpeed = 100.0`
- 試験線: フラットワールド直線・平坦 2,500 ブロック `(5, -60, -10) -> (2504, -60, -10)`（事前生成済み 477 チャンク、`TrackGraph` 158 ノード・`total_edge_len = 2500.00 b`）

### シナリオ別定量結果（`scripts/verify_phase0a.py` 自動判定・全 34 CSV）

| シナリオ | ラン数 | 判定 | 主要実測指標 |
|---|---:|---|---|
| **0A-T1** 物理ベースライン比較 | 9 (3×3) | **PASS** | `uncontrolled`: `0.1190 b/s²` / `vanilla_brake`: `2.3199 b/s²` / `hsr_protection`: `5.9945 b/s²`（対 `6.0000` 誤差 0.09%） / 二重計上: なし / サブステップ重複: なし |
| **0A-T2** 許可延伸停止（回帰） | 10 (有人7 / 無人3) | **PASS** | 最大超過: `0.0 b` / 最大制動立ち上がり遅延: `2 tick` (`0.10 s <= 0.15 s`) / 最小停止余裕: `16.1884 b` |
| **0A-T3** 指令欠落・期限切れ | 6 (巡航3 / 減速3) | **PASS** | 旧駆動残留: `0件` / 最大超過: `0.0 b` / 全 6 回完全停止 |
| **0A-T4** 世代変更・停止後再発車 | 6 (走行3 / 停車3) | **PASS** | 許可・再確立前発車: `0件` / 停車後 Tier 1 消失: `0件` / 全 6 回再確立後正常発車 |
| **0A-T5** 予算枯渇・実効ロード数 | 3 | **PASS** | 最大実効ロードチャンク数: `1795` / Sticky Permit 剥離: `0件` / 最大超過: `0.0 b` / 全 3 回完全停止 |
| **サーバーログ健全性** | `latest.log` | **PASS** | 例外・デッドロック・Watchdog ハング警告: `0件` |

### 生 CSV ログ一式
- 格納先: `run/logs/bullet_train/phase0a/`（計 34 ファイル、約 2.52 MB）
- 自動検証コマンド:
  ```bash
  python scripts/verify_phase0a.py --logs-dir run/logs/bullet_train/phase0a --config run/config/bullet_train-phase0a.toml --server-log run/logs/latest.log
  ```
