# Phase 3 Stage 3C Step 0 Probe Report — Create : Bullet Train (`bullet_train`)

- **Date:** 2026-12-16
- **Inspected Artifacts (Zero-Guessing Bytecode Verification via `javap -p -c`):**
  - `libs/loconautics-0.1.4BETA.jar`
  - `libs/sable-neoforge-1.21.1-2.0.6.jar`
  - `libs/dev.ryanhcode.sable.sable-sable_rapier-1.21.1-2.0.6.jar`
  - `build/moddev/artifacts/neoforge-21.1.268-merged.jar`
  - Existing `bullet_train` source tree (`HEAD = b90847c`)

---

## 1. Sable 2.0.6 / Loconautics 0.1.4BETA 物理ロール介入可否（経路 A / B 判定）

### 1.1 バイトコード実測サマリー

| 対象クラス・メソッド / フィールド | 可視性・シグネチャ | 実測挙動（`javap -p -c`） |
| --- | --- | --- |
| `com.lycoris.loconautics.trainphysics.glue.CarriageRoll#lockReason` | `public static String lockReason(ServerSubLevel, SableTrain$Car, boolean, SableTrain)` | 台車ブロックに `loconautics:no_wheel_lift` タグ（本 Mod の 3 台車すべてが該当）が付与されていると `"no_wheel_lift"` を返し、`GlueMode.ROLLING` への遷移を恒久ロックする。 |
| `com.lycoris.loconautics.trainphysics.glue.CarriageRoll#unglueAngle` | `public static double unglueAngle(double speed)` | `v >= 10.0 b/s` では `ROLL_UNGLUE_DEGREES = 12.0°`（低速では `25.0°`）。`ROLLING` モード時にこれを超過すると `RailSnap#snapRolling` が `DerailReason.ROLLED_OFF` で強制脱線させる。 |
| `com.lycoris.loconautics.trainphysics.glue.RollDynamics#torsion` | `static boolean torsion(RollDynamics$Step, double, int)` | `ROLLING` モード時、`WHEEL_LIFT_DEGREES = 8.0°` 基準の復元ばねトルクを車輪支持点へ印加してロール角 `0°` へ引き戻す。 |
| `com.lycoris.loconautics.trainphysics.glue.RailGlue.CONSTRAINTS` | `public static final Map<UUID, GenericConstraintHandle>` | 各車体 SubLevel の Rapier3D ガイド拘束ハンドル。`GlueMode.RIGID` では `{LINEAR_Y, LINEAR_Z, ANGULAR_X, ANGULAR_Y, ANGULAR_Z}` の 5 軸をハードロック（`LINEAR_X` のみ自由）。 |
| `com.lycoris.loconautics.trainphysics.glue.RailGlue#glueBody` | `public static boolean glueBody(PhysicsPipeline, ServerSubLevel, Vector3dc, Vector3d, Vector3d, Vector3d, Quaterniond, GlueMode, ServerSubLevel)` | `SableTrainDriver#driveConstraintGlued`（`ForgeSablePrePhysicsTickEvent` `NORMAL`）から毎サブステップ呼ばれ、`RIGID` モード時は `RailCarriage#orientationTo(tangent)`（未ロール `0°`）で `setFrame1`/`setFrame2` を更新する。 |
| `com.lycoris.loconautics.trainphysics.glue.RailSnap#snapToRail` | `public static void snapToRail(PhysicsPipeline, ServerSubLevel, SableTrain$Car, SableTrain, double)` | `SableTrainDriver#onPostPhysicsTick` から毎サブステップ呼ばれ、`PoseTweak.apply(sub, basePos, baseOri, refFwd, train.poseTweak())` を適用した姿勢へ `logicalPose` を更新し、`pipeline.teleport(sub, pos, ori)`＋`GhostWheelBodies.holdPivots(sub, train)`＋`handle.addLinearAndAngularVelocity(dv, -angVel)`（角速度完全ゼロ化）を実行する。 |
| `com.lycoris.loconautics.trainphysics.SableTrain#poseTweak` | `public PoseTweak poseTweak()` | `PoseTweak` の公開メソッド `setRoll(double deg)`・`setOffset(x, y, z)`・`setLerpSpeed(double)`・`snap()`・`reset()` および `public static PoseTweak.apply(...)`・`PoseTweak.counter(...)` を提供。 |
| `com.lycoris.loconautics.trainphysics.wheels.GhostWheelBodies` / `BogeyVisualUpdates` | `public static void holdPivots(...)` / `static void updateYaw(...)` | 双方とも `PoseTweak.counter(...)` を既定で呼び出し、車体 `PoseTweak` 適用時もゴースト車輪ピボットおよび台車描画位置を線路中心へ逆補正する。 |
| `com.lycoris.loconautics.trainphysics.drive.TrainDerailment#checkAttitudeDerail` | `static boolean checkAttitudeDerail(SableTrain)` | `RailCarriage#hostTilt()`（線路ホスト側の傾斜）のみを検査し、`ServerSubLevel.logicalPose()` の `PoseTweak` ロールでは `OVERTURNED` 脱線を発火しない。 |
| `com.lycoris.loconautics.content.knuckle.KnuckleJoint#hold` | `public static KnuckleJoint$Live hold(...)` | 連結器拘束は `LINEAR_X` 軸のばねモータのみ（回転軸ロックなし）。隣接車体の `logicalPose.transformPosition(couplerLocal)` 間距離を維持するため、曲線進入・脱出で隣接車体間にロール角差が生じると横方向・上下方向オフセット差が連結応力（`MAX_COUPLING_STRESS = 1.5`）へ影響し得る。 |
| `dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle` / `GenericConstraintHandle` | `applyTorqueImpulse(Vector3dc)` / `setFrame1(Vector3dc, Quaterniondc)` / `setFrame2(Vector3dc, Quaterniondc)` | `RapierGenericConstraintHandle#setFrame1/setFrame2` は JNI 経由で直接 `Rapier3D.setConstraintFrame(...)` を更新する公開 API。 |
| `com.example.bullettrain.bridge.cee.SweepPantographSensor#computePantographWorldPos` | `private static Vec3 computePantographWorldPos(SableTrain, ServerSubLevel)` | `RailCarriage.leading()/trailing().getPosition(graph)`（水平線路基準）＋固定高さオフセットで集電座標 `P_t` を算出するため、車体物理ロールと幾何学的に干渉しない。 |

### 1.2 3 つの物理ロール方式の比較分析

1. **方式 1：トルク／角力積注入（`RigidBodyHandle#applyTorqueImpulse` / `ForceTotal`）→ 成立不可**
   - `loconautics:no_wheel_lift` により `RailGlue.GlueMode.RIGID` が `ANGULAR_X/Y/Z` を完全ロックし、さらに毎サブステップ後の `RailSnap#snapToRail` が角速度を `-angVel` で全消去＋`teleport` するため、トルク注入は物理的に 0° へ即座に潰される。
   - `no_wheel_lift` を外して `GlueMode.ROLLING` に入れた場合も、`CarriageRoll#unglueAngle(v >= 10 b/s) = 12.0°` で強制脱線（本 Mod のカント `10°`＋振り子 `8°` = 最大 `18°` と構造衝突）し、`RollDynamics#torsion` 復元ばねとも競合するため不採用。
2. **方式 2：`SableTrain#poseTweak()` 単体設定 → サブステップ競合あり**
   - `RailSnap#snapToRail`（post-step）は `PoseTweak` を適用してロール姿勢へ `teleport` する一方、`SableTrainDriver#driveConstraintGlued`（pre-step `RIGID`）は `PoseTweak` 未適用の `0°` 姿勢で `RailGlue` 拘束を組むため、毎サブステップ（60 Hz）で「pre-step `0°` 引き戻し ↔ post-step `roll°` テレポート」の拘束衝突が発生する。
3. **方式 3（公開 API 整合経路）：`ForgeSablePrePhysicsTickEvent` (`LOW`) での `SableTrain#poseTweak()` ＋ `RailGlue.CONSTRAINTS` 同期更新 → サーバー側 Mixin ゼロで技術的に実行可能！**
   - `SableTrainDriver.onPhysicsTick`（`NORMAL` 優先度）の直後、`Rapier3D.step(dt)` の直前に実行される **`ForgeSablePrePhysicsTickEvent` (`EventPriority.LOW`)** にて、以下を同期実行できる（すべて `public` API、リフレクション不要、サーバー側 Mixin ゼロ）：
     1. 対象車体の `train.poseTweak().setRoll(targetRollDeg)`・`setOffset(0.0, innerRailLift, 0.0)`・`setLerpSpeed(1.0)`・`snap()` を設定。
     2. `GenericConstraintHandle glue = RailGlue.CONSTRAINTS.get(subId)` を取得し、`PoseTweak.apply(...)` と **完全に同一の目標姿勢・アンカー位置** へ `glue.setFrame1(...)` / `glue.setFrame2(...)` を整合更新してから `Rapier3D.step(dt)` を走らせる（60 Hz 拘束衝突を解消）。
     3. クライアント側 `SyncCarriageVisualPayload` に `boolean physicalRollApplied` を相乗りさせ、`ClientSubLevelVisualRollMixin` は `physicalRollApplied == true` 時に二重ロールをスキップしつつ `ClientVisualRollTracker` へロール情報を記録し、`BogeyPantographVisual` の逆ロール水平維持を継続する。
     4. 無効化時・サーバー停止時・車両離脱時は必ず `poseTweak.reset(); poseTweak.snap();` を呼び、`SableTrainPersistence` NBT への残留ロール保存を防止する。

### 1.3 判定提案：**経路 A（小規模比較実装・定量評価を実施）を推奨**

- **推奨理由:** 公開 API（`SableTrain#poseTweak()` ＋ `RailGlue.CONSTRAINTS` の `GenericConstraintHandle#setFrame1/2`）のみでサーバー側 Mixin ゼロのまま物理ロール適用と `RailGlue` 拘束整合が実装可能と判明したため、**経路 A** として `ExperimentalPhysicalRollController`（`config/bullet_train-phase3.toml` の `experimental_physical_roll = false` 既定 OFF）を実装し、`3C-T4` で「描画ロール限定（`false`）vs 物理ロール（`true`）」を実車 6 両 EMU（`R ≈ 54 b, 10°` 連続カント曲線）および振り子車（`R ≈ 32 b` 急曲線）で各 3 回定量比較する。
- **採否ゲート（指示書 §1.3 厳守）:** 1 件でも脱線・連結破綻（`MAX_COUPLING_STRESS = 1.5` 超過）・集電瞬断・ロール発振・有意な MSPT 劣化が観測された場合は、実測データとバイトコード根拠を `docs/phase3c_physical_roll_eval.md` に記録し **「描画ロール限定を正式仕様として確定」** する（`experimental_physical_roll` は既定 `false` 維持）。
- **注意点（実機試験で重点監視すべきリスク）:**
  - `KnuckleJoint` が隣接 2 車の `logicalPose.transformPosition(couplerLocal)` 間でばね拘束を張るため、緩和曲線（カント逓減区間）で隣接車体間のロール角差による `couplingStress` 増加が起きないかを実測する。
  - `PoseTweak.local(refForward)` の回転符号と `ClientSubLevelVisualRollMixin` の世界軸回転符号の一致を実測確認する。

---

## 2. NeoForge 1.21.1 データパック同期＆リソースリロード経路

### 2.1 NeoForge 21.1.268 イベント仕様（`javap -p` 実測）

| イベント完全修飾クラス名 | 登録バス | 主な公開メソッド | 用途 |
| --- | --- | --- | --- |
| `net.neoforged.neoforge.event.AddReloadListenerEvent` | **Game Bus** (`NeoForge.EVENT_BUS`) ※ `IModBusEvent` 非実装 | `void addListener(PreparableReloadListener)` | `data/<ns>/bullet_train/rolling_stock_profiles/*.json` の読込リスナー登録（起動時＆`/reload`）。 |
| `net.neoforged.neoforge.event.OnDatapackSyncEvent` | **Game Bus** (`NeoForge.EVENT_BUS`) ※ `IModBusEvent` 非実装 | `Stream<ServerPlayer> getRelevantPlayers()`, `ServerPlayer getPlayer()` | ログイン時（単一プレイヤー）および `/reload` 時（全オンラインプレイヤー）に `SyncRollingStockProfilesPayload`（S2C）を一斉配信。 |
| `net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent` | **Mod Bus** (`modEventBus`, `Dist.CLIENT`) ※ `IModBusEvent` 実装 | `void registerReloadListener(PreparableReloadListener)` | `assets/<ns>/vvvf_profiles/*.json` の読込リスナー登録（既存 `CreateBulletTrainClient` にて登録済み）。 |

### 2.2 重要発見：破損 JSON に対するログレベルと `NaN` クランプ罠

1. **`SimpleJsonResourceReloadListener#scanDirectory` の `ERROR` ログ回避:**
   - バニラの `SimpleJsonResourceReloadListener#scanDirectory` は構文エラー JSON（`JsonParseException`）をキャッチすると `LOGGER.error("Couldn't parse data file {} from {}", id, path, ex)`（スタックトレース付き `ERROR`）を出力する。
   - 指示書 §1.1 の「**警告ログ 1 行を出力してスキップ**」および `latest.log` の `ERROR` 0 件ゲートを両立するため、`RollingStockProfileManager` および `VvvfSoundProfile.ReloadListener` は **`SimplePreparableReloadListener`（または `prepare()` オーバーライド）** を用いて自前で `FileToIdConverter.json(...)`＋`Gson` パースを `try/catch` し、破損 JSON 時は **スタックトレースなしの `LOGGER.warn(...)` 1 行のみ** を出力してスキップする構成とする。
2. **`Mth.clamp(Float.NaN, min, max)` の罠:**
   - Java の `Math.min/max` は `NaN` をそのまま返すため、`Mth.clamp` に `NaN` や非有限値を渡すと検証を素通りする。すべての数値フィールドはパース直後に `Double.isFinite(v)` / `Float.isFinite(v)` を検査し、非有限値・型不一致・負値は拒否（既定値フォールバック）＋安全範囲クランプを適用する。
3. **`VvvfSoundProfile` の名前空間対応:**
   - 現行 `VvvfSoundProfile`（`src/.../client/sound/VvvfSoundProfile.java`）は `:` 以前を剥ぎ取ってパスのみでキー登録しているため、他ネームスペース（例：`custom_pack:vvvf_custom_igbt`）と `bullet_train:*` の区別・上書き管理が不十分。
   - Stage 3C でレジストリキーを完全修飾 `ResourceLocation` 文字列（`"bullet_train:vvvf_sic_hsr"`, `"custom_pack:vvvf_custom_igbt"`）へ拡張し、短い ID（`"vvvf_sic_hsr"`）は `bullet_train:<id>` 優先＋後方互換検索とすることで、既存コード・外部パック追加・`bullet_train:*` 上書きをすべて安全に両立する。

### 2.3 既存 Mod コンポーネントへの安全反映フック

| コンポーネント | 現行参照箇所 | Stage 3C プロファイル反映設計 |
| --- | --- | --- |
| **編成プロファイル保持** | 新設 `RollingStockProfileManager` ＋ `TrainComputerBlockEntity` | 編成単位のランタイム割当（`/btdebug phase3c set_profile <id>`）に加え、`TrainComputerBlockEntity` の NBT（`BlockState` 非変更）に `rollingStockProfileId` を保持。未指定時は物理構成から自動既定選択（`ELECTRIFIED_EMU`＋高速台車 → `bullet_train:hsr_emu_default`、`ELECTRIFIED_EMU`＋振り子台車 → `bullet_train:tilting_emu_express`、`NON_ELECTRIFIED` → `bullet_train:tilting_dmu_express`）。 |
| **`Phase0aOrchestrator` / `BlendedBrakeController`** | `Phase3Config.motorRatedPowerW()`, `motorRatedRegenPowerW()`, `maxConsistTractionPowerW()`, `operationalMaxSpeedBps`, `soundProfile` | 毎 tick `RollingStockProfileManager.resolveForConsist(...)` から O(1) 参照。`b_min = 6.0 b/s²`・過電圧上限 `20,000 V`・制御優先順位 `[1] > [2] > [3]` は一切変更不可（データパック定義対象外＋ハード上限クランプ）。 |
| **`TiltingBogieController`** | `BogeyTier#comfortTiltFactor()`, `derailTiltFactor()`, `maxTiltRad()`, `huntingThresholdBps()` | 編成プロファイルの `bogie` 係数（安全クランプ済み）を優先適用。 |
| **`AerodynamicsModel`** | `Phase2Config.aeroDavisA/B/BaseDragCoeff()`, `cachedFingerprint` | キャッシュキーを `topologyFingerprint + "|" + profileId + "|g" + reloadGeneration` へ拡張。`/reload` による `reloadGeneration` 変化時は **1 回だけ** `C_aero` を再計算（`profileReloadRecalcCount++`）、通常走行中の `cAeroRecalcCountDuringMotion` は厳格に **`0`** を維持。 |
| **`SyncCarriageVisualPayload` / `ClientVvvfSoundManager`** | `soundProfile` 文字列（最大 64 文字） | プロファイルの `audio.default_vvvf_profile` を `soundProfile` へ自動連携（明示的デバッグ上書きがある場合のみデバッグ側優先）。`SyncCarriageVisualPayload` へ `boolean physicalRollApplied` を 1 bit 追加（プロトコルバージョン `2 → 3`）。 |

---

## 3. Stage 3C 実機試験向けワールド・編成整理

Stage 3B 完了時点のテストワールド状態を踏まえた最小手間の実機試験構成：

| 既存編成 / 線路 | 現行状態 | Stage 3C での役割 |
| --- | --- | --- |
| **`b7001844`**（`z = -10` 直線 2 フィーダー＋ATO 駅） | 6 両 4M2T 2 パンタ EMU（実ブロック `traction_motor × 4`, `pantograph × 2`, `train_computer` 256 RPM + `compact_ups`）、健全・通電済み | **`3C-T1`**（外部データパック投入＆`/reload` 前後の出力・速度・`C_aero` 動的変化 × 3）、**`3C-T2`**（不正データパック＆不正 VVVF 耐性 × 3）、**`3C-T3`**（`default_vvvf_profile` 切替＆M/T 役割検証）、**`3C-T4`**（`z = -10` 仮設大曲線 `R ≈ 54 b, 10°` 連続カントでの 6 両 EMU 描画ロール vs 物理ロール比較 × 各 3 回 — ※撤去前に必ず本線直線へ後退復帰）、**`3C-REG`**（無人 6 両 ATO `<= 0.20 b`・`substeps=3/3/0`・ストリンガー施工＆Undo） |
| **`c3cfe1d4`**（`z = +120` Stage 1B 常設大曲線＋`R ≈ 32 b` 急曲線） | `NON_ELECTRIFIED`＋`ACTIVE_TILTING` 台車（CEE 0 W）、健全 | **`3C-T4`**（`R ≈ 32 b` 振り子急曲線での描画ロール vs 物理ロール比較 × 各 3 回）、**`3C-T3`**（非電化車ロールのモーター 6 層 `instantiated=false`・音量 `0.0` 検証）、**`3C-REG`**（非電化振り子 CEE `0.0 W` 回帰） |
| **`935e00c9`**（`z = +10`） | 健全・通電済み（予備） | Stage 3C 単体では操作不要（無改変維持） |
| **`ba44513c`**（`x ≈ 1460, z ≈ 65..116` 残置） | Stage 3B 仮設曲線撤去後の残置状態 | Stage 3C の全ゲート（`3C-T1`〜`3C-T4`, `3C-REG`）は `b7001844` と `c3cfe1d4` で完結するため、**手動再載線・クライアント介入ゼロ** で全自動実行可能。 |

---

## 4. Step 1 実装へ進むうえでの確認事項

1. **物理ロール評価の経路採用（経路 A 推奨）:**
   - 公開 API（`SableTrain#poseTweak()` ＋ `RailGlue.CONSTRAINTS` の `GenericConstraintHandle#setFrame1/2`、`ForgeSablePrePhysicsTickEvent` `LOW` 境界限定・サーバー側 Mixin ゼロ）による **経路 A（小規模比較実装＋定量評価）** を採用してよいか（既定値は必ず `experimental_physical_roll = false`）。
2. **`rolling_stock_profiles` の安全クランプ上限（外部パック制作者向け公開仕様）:**
   - サーバー側安全不変条件（`b_min = 6.0 b/s²`、過電圧カット `20,000 V`、制御優先順位 `[1] > [2] > [3]`、物理サブステップ上限 `90.0 b/s`）はデータパックから緩められない設計とし、各フィールドのクランプ範囲案を以下で確定してよいか：
     - `motor_rated_power_w`: `[10_000, 2_000_000]` W、`motor_rated_regen_power_w`: `[0, 2_000_000]` W、`max_consist_traction_power_w`: `[50_000, 10_000_000]` W、`operational_max_speed_bps`: `[5.0, 90.0]` b/s
     - `comfort_tilt_factor`: `[0.0, 0.90]`、`derail_tilt_factor`: `[0.0, 0.60]`、`max_tilt_deg`: `[0.0, 10.0]`°、`hunting_threshold_bps`: `[20.0, 90.0]` b/s
     - `davis_a`: `[0.0, 1.0]`、`davis_b`: `[0.0, 0.05]`、`c_aero_multiplier`: `[0.25, 4.0]`
3. **破損 JSON の `WARN` 1 行スキップ方針:**
   - `SimpleJsonResourceReloadListener#scanDirectory` が吐く `ERROR`＋スタックトレースを避けるため、自前 `SimplePreparableReloadListener`（`prepare()` で `try/catch`＋`LOGGER.warn` 1 行）で `rolling_stock_profiles` および `vvvf_profiles` を安全読み込みする設計で進めてよいか。
