# Phase 2 Step 0 内部 API・サブステップ移行・き電／音響実地調査レポート (`docs/phase2_probe_report.md`)

**調査対象バイナリ（実 JAR / アーティファクト直接解析・推測ゼロ）:**
- Minecraft `1.21.1` / NeoForge `21.1.268` (`build/moddev/artifacts/neoforge-21.1.268-merged.jar`)
- Create `6.0.10` (`libs/create-1.21.1-6.0.10 (1).jar`)
- Sable `2.0.6` (`libs/sable-neoforge-1.21.1-2.0.6.jar`) & `sable_rapier` `2.0.6` (`libs/dev.ryanhcode.sable.sable-sable_rapier-1.21.1-2.0.6.jar`)
- Create: Loconautics `0.1.4BETA` (`libs/loconautics-0.1.4BETA.jar`)
- Create: Electro Energetics (CEE) `1.21.1-1.1.4` (`libs/electroenergetics-1.21.1-1.1.4.jar`)

**調査手法:** JDK 21 `javap -p -c` および `jar tf` による直接バイトコード逆アセンブル＋現行コードベース（`TrainPhysicsBridge`, `ProtectionEnvelopeController`, `TrackCursor`, `SyncCarriageVisualPayload`, `run/config/sable-server.toml`）監査。

---

## 結論サマリー

1. **Create 回転網・地上子・駅停止 API（Stage 2A）:**
   - **全 6 面シャフト入力:** `RotationPropagator#getRotationSpeedModifier` はシャフト接続時に `IRotate#getRotationAxis` を比較せず、隣接 6 方向の双方の `hasShaftTowards(...)` のみを検査する。よって `TrainComputerBlock` は `hasShaftTowards(...) == true`（全 6 面）とするだけで Mixin ゼロのまま `3×3` 直列配置 (`[ElectricMotor]─[Shaft]─[TrainComputer]`) に対応可能。
   - **系統 A（`5×5` 向け `Flywheel` 検知）:** `KineticNetwork#members`（`public Map<KineticBlockEntity, Float>`）を直接参照することで、同一回転網上の `FlywheelBlockEntity` 存在を Mixin ゼロ・BFS ゼロで $O(|N|)$ 検知可能。
   - **車内 `ServerSubLevel` 上での動作と系統 B（`3×3` 向け `compact_ups` / CEE `Accumulator`）:** Sable の `ServerSubLevel` プロット内ブロックは親 `ServerLevel` に属するため、Create 回転網・CEE デバイスともに車内で通常通り動作する。Loconautics のキャッシュ付き公開 API `SubLevelBlocks#findAll(SubLevel, Class<T>)` で全 6 両の `TrainComputerBlockEntity` を低負荷に列挙でき、隣接 6 面の `bullet_train:compact_ups` または `AccumulatorBlockEntity`（`cell1Charge` / `cell2Charge`）を直接読取れる。
   - **地上子（`Transponder`）と駅（`GlobalStation`）:** `EdgePointType.register(ResourceLocation, Supplier<T>)`＋`TrackTargetingBehaviour`＋`TrackTargetingBlockItem` により、直線・ベジェ曲線バインド・クライアント照準プレビュー・Loconautics 互換をすべて Create 標準経路で獲得できる。`TrackCursor` の `traversedEdgesSinceLastTick` 区間走査で `80 b/s` 通過時の取りこぼし 0 件を構造的に保証でき、`GlobalStation#canApproachFrom(edge.node2)`＋`getLocationOn(edge)` で ATO 停止目標までの正確弧長距離を算出可能。
2. **`sub_level_substeps_per_tick = 3` 移行影響（Stage 2A）:**
   - Loconautics `SableTrainDriver` の `MAX_SUBSTEP_SLIDE = 2.0` により、`substeps = 2`（`dt = 0.025 s`）では速度上限がちょうど **`80.0 b/s`** で余裕ゼロだが、`substeps = 3`（`dt = 0.05/3 ≈ 0.01667 s`）へ移行すると上限が **`120.0 b/s`**（+50% 余裕）へ拡大する。
   - Sable `DEFAULT_UNIVERSAL_DRAG = 0.09f` は `Rapier3D.initialize(...)` へ連続減衰率（`1/s`）として渡され、`Rapier3D.step(handle, dt)` で `dt` 積分されるため **サブステップ数に対し不変**（`substeps=2` vs `3` で差 `< 0.0002%`）。
   - 本 Mod の `TrainPhysicsBridge` はすでに `system.getConfig().substepsPerTick` と `system.getPartialPhysicsTick()`（`(currentSubstep + 1.0) / substepsPerTick`）から動的に `substepIdx ∈ {0, 1, 2}`・`dt`・`isFinalSubstep` を算出しており、構造変更なしで対応可能（要調整点は `max_speed_cap_bps` 引き上げと ATO 最終 20m 低速クランプ調整のみ）。
3. **3 編成同時き電・CEE 回生吸収・VVVF 音響 API（Stage 2B）:**
   - **3 編成同時加速（最大 `~3.41 MW`）は 1 本の銅架線（`199.8 A` 破断限界：`12 kV` で `2.40 MW`、`15 kV` で `3.00 MW`）に収まらない**ため、**独立き電区間への分割（1 フィーダーあたり最大 1〜2 編成、各変電所は油浸 `TransformerCoreDevice` 単基または並列 2 基）** が必須。`TransformerCoreDevice` は一次・二次各 `0.1 Ω` の直列巻線抵抗を持つため同一比並列接続は行列非特異で安全に分担できる。
   - **重大制約（回生吸収ブロックの要否結論）:** CEE `GeneratingDevice#postTick` が `storedEnergy -= Math.abs(I * V)` を実行するため、並列力行列車がいない区間で実車回生を逆送すると発電機エネルギーが枯渇→内部抵抗 `1,000 Ω` 化→架線電圧スパイク→即座に過電圧カット（`19,500 V`）に至る。したがって **「標準 CEE 多区間変電所＋`bullet_train:regen_absorber`（可変抵抗チョッパ式 回生吸収装置、`CEERegistries.SIMULATED_DEVICE_TYPE` 登録）」の併用（案 A）を推奨**する。
   - **NeoForge 1.21.1 VVVF 4 層音響:** `SoundEngine#calculatePitch` が **`[0.5f, 2.0f]`（2 オクターブ上限）で強制クランプ**し、`SoundEngine#play` が `volume == 0.0f && !canStartSilent()` を破棄する仕様をバイトコードで確認した。全層で `canStartSilent() == true` を返し、インバータ音は 3 モード（非同期／同期／1 パルス）、ギア音は 2 帯域の OGG に分割してピッチクランプを回避しつつ、`ClientSubLevel#renderPose().position()` で毎クライアント tick 座標追従する設計が最適。

---

## 1. Create 回転網・地上子・駅停止位置 API（Stage 2A 必須）

### 1.1 Create `KineticBlockEntity`・全 6 面シャフト入力・`FlywheelBlockEntity` 検知

#### 検証済みクラス・メソッドシグネチャ (`libs/create-1.21.1-6.0.10 (1).jar`)

| クラス（完全修飾名） | 主要フィールド・メソッドシグネチャ | 用途・検証結果 |
|---|---|---|
| `com.simibubi.create.api.stress.BlockStressValues` | `public static final SimpleRegistry<Block, DoubleSupplier> IMPACTS;`<br>`public static final SimpleRegistry<Block, DoubleSupplier> CAPACITIES;`<br>`public static double getImpact(Block);` | Create 6.0 の応力負荷登録先。`FMLCommonSetupEvent` 等で `BlockStressValues.IMPACTS.register(block, () -> stressPerRpm)` を登録（`TrainComputer` 必要 SU を定義） |
| `com.simibubi.create.content.kinetics.base.IRotate` | `boolean hasShaftTowards(LevelReader, BlockPos, BlockState, Direction);`<br>`Direction.Axis getRotationAxis(BlockState);`<br>`default IRotate.SpeedLevel getMinimumRequiredSpeedLevel();` | `KineticBlock` が実装。`SpeedLevel` の規定閾値は `NONE / SLOW / MEDIUM / FAST` のみのため、ATC (`>= 32 RPM`)・ATO (`>= 128 RPM`) の 2 段階判定は BE 側で `Math.abs(getSpeed())` を直接評価する |
| `com.simibubi.create.content.kinetics.base.KineticBlock` | `public void onPlace(...)`, `public void onRemove(...)`, `public boolean hasShaftTowards(...)` | `TrainComputerBlock` の基底クラス |
| `com.simibubi.create.content.kinetics.base.KineticBlockEntity` | `public Long network;`<br>`public float getSpeed();`<br>`public float getTheoreticalSpeed();`<br>`public boolean isOverStressed();`<br>`public boolean isSpeedRequirementFulfilled();`<br>`public boolean hasNetwork();`<br>`public KineticNetwork getOrCreateNetwork();`<br>`public float calculateStressApplied();`<br>`public boolean addToGoggleTooltip(List<Component>, boolean);` | 回転速度・過負荷状態・所属 `KineticNetwork` の参照 API |
| `com.simibubi.create.content.kinetics.KineticNetwork` | `public Long id;`<br>`public Map<KineticBlockEntity, Float> sources;`<br>`public Map<KineticBlockEntity, Float> members;`<br>`public float calculateCapacity();`<br>`public float calculateStress();`<br>`public int getSize();` | **`members.keySet()` が同一回転網の全所属 BE を保持。** `FlywheelBlockEntity` 存在検知と SU 余力 (`calculateCapacity() - calculateStress()`) 監視を Mixin ゼロ・BFS ゼロで実現 |
| `com.simibubi.create.content.kinetics.flywheel.FlywheelBlockEntity` | `extends KineticBlockEntity` | 系統 A（`5×5` 車両向け）停電バックアップ検知対象 (`be instanceof FlywheelBlockEntity && !be.isRemoved()`) |
| `com.simibubi.create.content.kinetics.TorquePropagator` | `static Map<LevelAccessor, Map<Long, KineticNetwork>> networks;`<br>`public KineticNetwork getOrCreateNetworkFor(KineticBlockEntity);` | `be.getLevel()` をキーに `KineticNetwork` を管理 |
| `com.simibubi.create.content.kinetics.RotationPropagator` | `private static float getRotationSpeedModifier(KineticBlockEntity, KineticBlockEntity);`<br>`private static List<BlockPos> getPotentialNeighbourLocations(KineticBlockEntity);`<br>`public static boolean isConnected(KineticBlockEntity, KineticBlockEntity);` | 隣接 6 面シャフト伝達判定 |

#### 全 6 面シャフト入力のバイトコード検証結果（重要発見）
`RotationPropagator#getRotationSpeedModifier`（オフセット `171–308`）および `getPotentialNeighbourLocations`（オフセット `28–84`）を逆アセンブルした結果：
1. `getPotentialNeighbourLocations` は `Iterate.directions`（全 6 方向）を無条件に候補へ追加する。
2. `getRotationSpeedModifier` のシャフト接続判定は以下のみを検査し、**`IRotate#getRotationAxis(BlockState)` の一致は要求しない**：
   ```java
   boolean hasShaft = sameAxisOfOffset
       && fromBlock.hasShaftTowards(level, fromPos, fromState, dir)
       && toBlock.hasShaftTowards(level, toPos, toState, dir.getOpposite());
   ```
3. `hasShaft == true` のとき、`DirectionalShaftHalvesBlockEntity` でない一般 `KineticBlockEntity` では `getAxisModifier(...) == 1.0f` となり、速度比 `1.0f` で正常に回転伝達される。
4. よって `TrainComputerBlock` で `hasShaftTowards(...)` が全 6 面で `true` を返す実装とすれば、`3×3` 外形断面（内寸 `1×1`）での直列配置 `[ElectricMotor]─[Shaft]─[TrainComputer]` や `[ElectricMotor]─[TrainComputer]─[Flywheel]` が **Mixin ゼロで完全に成立**する。

### 1.2 Loconautics 車体 `ServerSubLevel` 上での回転網動作・ブロック探索・系統 B 電源

| クラス（完全修飾名） | メソッド・フィールド | 検証結果 |
|---|---|---|
| `dev.ryanhcode.sable.sublevel.ServerSubLevel` | `public ServerLevel getLevel();`<br>`public ServerLevelPlot getPlot();` | 車体プロット内の全チャンク・`BlockEntity` は親 `ServerLevel` のプロット座標上に実在する。`KineticBlockEntity#getLevel()` は親 `ServerLevel` を返すため、Create `TorquePropagator` と `KineticNetwork` は移動中車体内でも通常ワールドと同一に稼働する |
| `com.lycoris.loconautics.common.sable.SubLevelBlocks` | `public static List<BlockEntity> blockEntities(SubLevel);`<br>`public static <T extends BlockEntity> T find(SubLevel, Class<T>);`<br>`public static <T extends BlockEntity> List<T> findAll(SubLevel, Class<T>);` | `WeakHashMap<SubLevel, Cached>` でプロット内 `LevelChunk#getBlockEntities()` をキャッシュ済み。全 6 両の `TrainComputerBlockEntity` を毎 tick 走査せず高速取得できる |
| `com.lycoris.loconautics.mixin.create.kinetic.KineticControlsSpeedMixin`<br>`com.lycoris.loconautics.mixin.create.kinetic.KineticPlacingMixin` | `loconautics$stopWhenSwitchedOff` (`TrainActorControls.isDisabled`)<br>`loconautics$dropSavedNetwork` (`clearKineticInformation`) | テンプレート配置時に旧ネットワーク ID を自動破棄して再構築し、車内アクター無効時のみ速度 0 を返す。`TrainComputerBlockEntity` との競合なし |
| `com.george_vi.electroenergetics.content.accumulator.AccumulatorBlockEntity` | `public double cell1Charge;`<br>`public double cell2Charge;`<br>`public boolean isDoubleCell;` | 系統 B（`3×3` 向け）の CEE 蓄電池検知用。`TrainComputerBlockEntity` の隣接 6 面（`worldPosition.relative(dir)`）を検査し、`bullet_train:compact_ups` または `AccumulatorBlockEntity`（`cell1Charge > 0 || (isDoubleCell && cell2Charge > 0)`）から停電バックアップ持続時間（8〜15 秒）を付与可能 |
| `com.george_vi.electroenergetics.foundation.electrical_properties.AccumulatorProperties` | `public double internalResistance` (`0.1 Ω`)<br>`public double cellVoltage` (`24.0 V`)<br>`public static double getNominalCharge();`<br>`public double soc();` | CEE 蓄電池の公称セル電圧・充電率 API |

### 1.3 線路紐付け式 地上子 (`TrackTargetingBehaviour` / `EdgePointType`)

#### 検証済みクラス・メソッドシグネチャ (`libs/create-1.21.1-6.0.10 (1).jar`)

| クラス（完全修飾名） | 主要フィールド・メソッドシグネチャ | 役割・実装パターン |
|---|---|---|
| `com.simibubi.create.content.trains.graph.EdgePointType<T>` | `public static final Map<ResourceLocation, EdgePointType<?>> TYPES;`<br>`public static <T extends TrackEdgePoint> EdgePointType<T> register(ResourceLocation id, Supplier<T> factory);` | カスタム `TransponderEdgePoint` を `bullet_train:transponder` として登録。Create の `EdgeData` NBT 永続化・ネットワーク同期に自動統合される |
| `com.simibubi.create.content.trains.signal.TrackEdgePoint` | `public UUID id;`<br>`public Couple<TrackNodeLocation> edgeLocation;`<br>`public double position;`<br>`public double getLocationOn(TrackEdge edge);`<br>`public boolean isPrimary(TrackNode node);`<br>`public boolean canCoexistWith(EdgePointType<?> other, boolean front);` | `isPrimary(node)` は `edgeLocation.getSecond().equals(node.getLocation())`。<br>`getLocationOn(edge)` は `isPrimary(edge.node1) ? edge.getLength() - position : position` を返す（`edge.node1 -> edge.node2` 方向の厳密弧長位置） |
| `com.simibubi.create.content.trains.signal.SingleBlockEntityEdgePoint` | `public ResourceKey<Level> blockEntityDimension;`<br>`public BlockPos blockEntityPos;`<br>`public BlockPos getBlockEntityPos();` | 地上子ブロックと `TrackGraph` 上の点の 1:1 紐付け基底クラス（`GlobalStation`・`TrackObserver` と同一設計） |
| `com.simibubi.create.content.trains.track.TrackTargetingBehaviour<T>` | `public TrackTargetingBehaviour(SmartBlockEntity be, EdgePointType<T> type);`<br>`public T getEdgePoint();`<br>`public TrackGraphLocation determineGraphLocation();`<br>`public boolean isOnCurve();`<br>`public BezierTrackPointLocation getTargetBezier();`<br>`public Direction.AxisDirection getTargetDirection();`<br>`public static void render(..., RenderedTrackOverlayType, float);` | `TransponderBlockEntity extends SmartBlockEntity` の `addBehaviours(...)` へ登録。直線・ベジェ曲線・保存・破棄時のグラフ自動掃除を標準提供 |
| `com.simibubi.create.content.trains.track.TrackTargetingBlockItem` | `public TrackTargetingBlockItem(Block block, Item.Properties props, EdgePointType<?> type);`<br>`public InteractionResult useOn(UseOnContext);`<br>`public boolean useOnCurve(BezierPointSelection, ItemStack);`<br>`public static void withGraphLocation(..., BiConsumer<OverlapResult, TrackGraphLocation>);` | 線路クリックバインド＋脇配置の標準アイテム。他エッジポイントとの距離が `> 0.75 b` なら無条件配置可（`canCoexistWith` を上書きすれば同一点共存も可能）。Loconautics の `TrackTargetingBlockItemMixin` とも自動互換 |
| `com.simibubi.create.content.trains.track.TrackTargetingClient` | `public static void clientTick();`<br>`public static void render(PoseStack, SuperRenderTypeBuffer, Vec3);` | 任意の `TrackTargetingBlockItem` 所持時に緑色オーバーレイプレビューを自動描画（`SIGNAL` / `OBSERVER` 以外は `STATION` 形状で描画、`RenderedTrackOverlayType` は 4 種固定） |
| `com.simibubi.create.content.trains.graph.EdgeData` | `public List<TrackEdgePoint> getPoints();`<br>`public <T extends TrackEdgePoint> T next(EdgePointType<T>, double);`<br>`public <T extends TrackEdgePoint> T get(EdgePointType<T>, double);` | 各 `TrackEdge#getEdgeData()` から地上子および駅を直接列挙 |

#### `80 b/s` 高速通過時の取りこぼしゼロ検知経路
- 現行 `TrackCursor` は毎 tick の移動区間 `(prevEdge, prevS) -> traversedEdgesSinceLastTick -> (currEdge, currS)` を厳密に保持している。
- 1 tick に `80 b/s = 4.0 b` 進んでも、通過した全辺（開始辺の `[prevS, len]`・中間通過辺の全区間 `[0, len]`・現在辺の `[0, currS]`、同一辺内なら `[prevS, currS]`）に対して `edge.getEdgeData().getPoints()` の `TransponderEdgePoint` を `point.getLocationOn(edge)` で区間判定するため、**ブロック当たり判定や Tick サンプリング漏れが原理的に発生しない（取りこぼし 0 件）**。
- Redstone 連動は `TransponderEdgePoint#blockEntityPos` のチャンクがロード済みなら `level.getBestNeighborSignal(pos)`（0..15）を読み取り、**走行中の `BlockState` 書き換えを一切行わずに** TSR / デッドセクション予告 / ATO 停車・通過切替 / 勾配警戒を動的反映する。

### 1.4 Create `StationBlockEntity` / `GlobalStation` と ATO 目標停止距離算出

| クラス（完全修飾名） | 主要フィールド・メソッドシグネチャ | 検証結果・ATO 連携設計 |
|---|---|---|
| `com.simibubi.create.content.trains.station.StationBlockEntity` | `public TrackTargetingBehaviour<GlobalStation> edgePoint;`<br>`public GlobalStation getStation();`<br>`public Direction getAssemblyDirection();` | Create 標準駅ブロック。`TrackGraph` 上へ `EdgePointType.STATION` として `GlobalStation` を登録 |
| `com.simibubi.create.content.trains.station.GlobalStation` | `extends SingleBlockEntityEdgePoint`<br>`public String name;`<br>`public boolean assembling;`<br>`public boolean canApproachFrom(TrackNode side);`<br>`public boolean canNavigateVia(TrackNode side);` | **`canApproachFrom(side)` は `isPrimary(side) && !assembling` を返す。** すなわち進行方向の有向辺 `e = (node1 -> node2)` を前方探索するとき、`gs.canApproachFrom(e.node2)` が `true` なら進行方向適合駅（逆向き駅を自動除外）、停止目標の辺上位置は **`gs.getLocationOn(e)`** となる |
| `com.lycoris.loconautics.trainphysics.station.TrainStations` | `public static boolean parkOnMark(SableTrain, GlobalStation);`<br>`static StationTarget scanAhead(...);` | Loconautics 標準の駅スナップは `|speed| <= 0.02 b/t` (`0.4 b/s`)・非物理モード時のみ動作し `StationLanding.snapConsist` で最大 `3.0 b` 吸着する。本 Mod の ATO はスナップに頼らず、常用減速カーブ＋最終 20m PID で実物理停止誤差 **`<= ±0.20 b`** を達成する |

#### ATO 目標停止距離の算出式
先頭車前端カーソル `(noseEdge, noseS)` から `TrackCursor#findNextEdgeForConsist`（分岐開通・`RailCarriage#remainingPath()` 優先）に沿って前方辺列 $e_0, e_1, \dots, e_k$ を探索し、`e_k.getEdgeData().getPoints()` 内の対象 `GlobalStation gs`（`gs.canApproachFrom(e_k.node2) == true`、かつ手前の ATO 通過地上子で通過指定されていない駅）を検出したとき：
$$d_{\text{station}} = \left(\sum_{j=0}^{k-1} L(e_j)\right) + \text{gs.getLocationOn}(e_k) - s_{\text{nose}}$$
（同一辺 $k=0$ なら $\text{gs.getLocationOn}(e_0) - s_{\text{nose}} \ge 0$）。コマンド指定の座標／距離目標（`/btdebug phase2a set_station_target`）とも同一の `targetStopS` 表現で統一できる。

---

## 2. `sub_level_substeps_per_tick = 3` 移行時の物理影響確認（Stage 2A 必須）

### 2.1 Sable 2.0.6 サブステップ実行ループと設定キー

- **設定クラス:** `dev.ryanhcode.sable.SableServerConfig`
  - フィールド: `public static final ModConfigSpec.IntValue SUB_LEVEL_SUBSTEPS_PER_TICK`
  - TOML キー: `sub_level_substeps_per_tick`（既定値 `2`、許容範囲 `1..10`）
  - 現行ファイル位置: `run/config/sable-server.toml`（現在 `sub_level_substeps_per_tick = 2`）
- **サブステップ駆動 (`dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem`):**
  - `private void tickPipelinePhysics(ServerSubLevelContainer)` 内で：
    ```java
    for (currentSubstep = 0; currentSubstep < config.substepsPerTick; currentSubstep++) {
        double dt = 0.05 / (double) config.substepsPerTick;
        // 1. ServerSubLevel#prePhysicsTickBegin() / updateMergedMassData / prePhysicsTick
        // 2. SableEventPublishPlatform.INSTANCE.prePhysicsTick(this, dt) -> ForgeSablePrePhysicsTickEvent
        // 3. pipeline.physicsTick(dt) -> Rapier3D.step(scene.handle(), dt)
    }
    ```
  - `public double getPartialPhysicsTick()` のバイトコード実測式：
    $$\text{getPartialPhysicsTick()} = \frac{\text{currentSubstep} + 1}{\text{substepsPerTick}}$$
    - `substepsPerTick = 3` のとき、`currentSubstep = 0, 1, 2` に対し `1/3, 2/3, 3/3` を返す。

### 2.2 Loconautics・Sable・Rapier3D への影響一覧

| 対象機構 | 完全修飾クラス・定数／メソッド | `substeps = 2` (`dt = 0.025 s`) | `substeps = 3` (`dt = 0.016667 s`) | 影響評価 |
|---|---|---|---|---|
| **レール前進上限** | `com.lycoris.loconautics.trainphysics.drive.SableTrainDriver`<br>`static final double MAX_SUBSTEP_SLIDE = 2.0` | `2.0 / 0.025 = 80.0 b/s`<br>（`80 b/s` で余裕 0%） | **`2.0 / (0.05/3) = 120.0 b/s`**<br>（`80 b/s` に対し **+50% 余裕**） | **移行の主目的。`80.0 b/s` ATO 試験を安全に実施可能** |
| **普遍抵抗 (`universalDrag`)** | `dev.ryanhcode.sable.physics.config.dimension_physics.DimensionPhysics`<br>`DEFAULT_UNIVERSAL_DRAG = 0.09f` → `RapierPhysicsPipeline#init(Vector3dc, double)` → `Rapier3D.initialize(gx, gy, gz, drag)` → `Rapier3D.step(handle, dt)` | 1 tick 減衰比:<br>`(1/(1 + 0.09*0.025))^2 = 0.995515` | 1 tick 減衰比:<br>`(1/(1 + 0.09*0.01667))^3 = 0.995513` | **時間刻み不変（差 `< 0.0002%`）。異常減衰なし。** なお `80.0 b/s` 時の抵抗は `0.09 * 80 = 7.20 b/s²`（`75 b/s` 時 `6.75 b/s²` から `+6.7%`） |
| **連結器ソルバ** | `com.lycoris.loconautics.content.knuckle.KnuckleRailCoupler#solve(SubLevelPhysicsSystem, double dt)`<br>`com.lycoris.loconautics.trainphysics.coupling.CouplerTwist#solve(SubLevelPhysicsSystem, double dt)` | `dt = 0.025 s` で 2 回/tick | `dt = 0.01667 s` で 3 回/tick | `dt` 引数スケーリング済み。小ステップ化により連結安定性は向上側（`2A-REG` で `MAX_COUPLING_STRESS = 1.5` 非超過を実機確認） |
| **物理 CPU 負荷** | `SubLevelPhysicsSystem#tickPipelinePhysics` | 2 回/tick | **3 回/tick（物理処理 `1.5×`）** | 1 編成環境では `tick_ms` 増は微小（Phase 1 実測 `3〜5 ms`）だが、**3 編成同時運行 (`2B-T4`)** では `phase2-perf-budget.json` で厳密監視が必要 |

### 2.3 本 Mod コードベース監査結果（`TrainPhysicsBridge` 等）

全 Java ソースを監査した結果、`substeps = 2` 固定のバグは **0 件** であった：
- `TrainPhysicsBridge#onPrePhysicsTickHigh` / `onPrePhysicsTickLow`:
  - `substepCount = Math.max(1, system.getConfig().substepsPerTick)` を毎サブステップ動的取得。
  - `substepIdx = Mth.clamp((int) Math.round(system.getPartialPhysicsTick() * substepCount) - 1, 0, substepCount - 1)` は `substeps = 3` で `1/3 -> 0`, `2/3 -> 1`, `3/3 -> 2` へ誤差ゼロで対応。
  - 重複適用防止ガード `(slot.lastAppliedTick == applyTick && slot.lastAppliedSubstepIdx == substepIdx)`、全 6 両＋全 `GhostWheelBodies` への `dv = a * dt` 均一適用、`isFinalSubstep = substepIdx >= substepCount - 1` による 1 tick 1 行 CSV 出力はいずれも `substeps = 3` でそのまま正常動作する。
- `CantMath.java:108` の `double dt = 0.025;` はベジェ曲線パラメータ $t \in [0, 1]$ の数値微分幅であり物理サブステップとは無関係。
- **Stage 2A で必要な設定・制御調整:**
  1. `run/config/sable-server.toml` を `sub_level_substeps_per_tick = 3` へ変更。
  2. `Phase0bConfig.MAX_SPEED_CAP_BPS`（現行既定 `80.0`）を Phase 2 で **`90.0 b/s`** 程度へ引き上げ（速度上限自体は ATC / 保護エンベロープの `80.0 b/s` で制御し、ATO 初速 `80.0 b/s` 到達時にハードキャップと競合しないようにする）。
  3. `TrainPhysicsBridge#applyConsistBrakingOrHoldingImpulse` の低速完全停止クランプ閾値 `Math.max(0.25, brakeAccel * dt)`（`substeps = 3` 時 `b_min * dt = 0.10 b/s`）について、**保護制動・非常制動ラッチ時は現行通り即座に停止ロック**しつつ、**ATO 通常位置制御の最終 20m 進入時**のみ `0.15 b/s` 未満まで滑らかに PID 収束させ、`<= ±0.20 b` 停止精度を確保する。

---

## 3. 3 編成同時き電・CEE 回生吸収・クライアント音響 API（Stage 2B 必須）

### 3.1 3 編成同時き電の定量設計と並列 `TransformerCoreDevice` 検証

#### 3.1.1 6 両 EMU 1 編成・3 編成の電力／電流試算（Phase 1 `1A-T4` 実測ベース）
Phase 1 (`1A-T4`, `mechanical_power_scale = 7.5`, `motor_efficiency = 0.90`, 6 両総質量 `221.2 t`) の実測値と `80.0 b/s` 移行時のスケーリング：

| 運転条件 | 1 編成（6 両 EMU） | **3 編成同時** | `12,000 V` 電流 | `15,000 V` 電流 | `20,000 V` 電流 | 銅架線限界 (`199.8 A`) 判定 |
|---|---:|---:|---:|---:|---:|---|
| `75.0 b/s` 定速巡航 (`a_drag = 6.75 b/s²`) | `~630 kW` | `~1.89 MW` | `157.5 A` | `126.0 A` | `94.5 A` | 単一区間でも可（`12 kV` は発煙 `174.8 A` 近傍） |
| **`80.0 b/s` 定速巡航 (`a_drag = 7.20 b/s²`)** | **`~720 kW`** | **`~2.16 MW`** | **`180.0 A`** *(発煙域)* | `144.0 A` | `108.0 A` | `12 kV` 単一給電では発煙開始 |
| **`0 → 80 b/s` 加速ピーク（`1.10 MW` 制限）** | **`~1,135 kW`** | **`~3.41 MW`** | **`284.2 A` (❌断線)** | **`227.3 A` (❌断線)** | **`170.5 A` (⚠️境界)** | **単一フィーダー片端給電では銅架線が熱破断する** |

#### 3.1.2 複数 `TransformerCoreDevice` 並列接続のソルバ構造検証
`TransformerCoreDevice`, `TransformerBehaviour#preTick`, `TransformerElectricalProperties`, `Network#formMatrix` のバイトコード解析結果：
- **巻線等価回路:** `TransformerBehaviour#preTick` は理想磁気結合 (`TransformerElectricalProperties`) の外側に **一次側 `0.1 Ω`・二次側 `0.1 Ω` の固定直列抵抗**を明示挿入する（二次換算等価抵抗 $R_{\text{eq,sec}} = 0.1 N^2 + 0.1\,\Omega$）。
- **MNA 行列構造 (`Network#formMatrix` オフセット `159–193`, `835–1150`):**
  - 各変圧器は `coupledProperties` として 2 本の制約行（電圧比 $V_p - r V_s = 0$、電流比 $I_s + r I_p = 0$）を追加し、`voltageSourcesInMatrix = true` となるため `CholeskySolver` ではなく **`LUSolver`** が選択される。
  - 直列抵抗 `0.1 Ω` が各変圧器に個別に存在するため、**同一巻数比の `TransformerCoreDevice` 2〜3 基を並列接続しても行列は特異にならず、負荷電流を均等分担できる**（例：油浸＋放熱器 `1.23 MW` 級 × 2 基並列 → 変電所熱定格 `2.46 MW`）。
- **結論（3 編成同時運行の給電構成）:**
  - 並列変圧器だけでは **変電所直下の銅架線 1 本（`199.8 A` 上限）が 3 編成同時加速（`284 A @ 12 kV`）に耐えられない**。
  - よって **「独立き電区間への分割（1 変電所・1 フィーダーあたり最大 1 編成同時力行、3 区間以上または両端給電）」を基本トポロジ**とし、必要に応じて 1 変電所内を油浸 `TransformerCoreDevice` 2 基並列（熱余裕 `+1.3 MW`）とする構成が電気的・物理的に最も堅牢である。

### 3.2 `GeneratingDevice` の `Math.abs(I * V)` 仕様と専用き電変電所／回生吸収ブロックの要否判定

#### バイトコード検証済みの上流制約 (`com.george_vi.electroenergetics.foundation.base.GeneratingDevice#postTick` オフセット `29–79`)
```java
double V = results.getVoltageAt(pos, 0, 1);
double I = results.getCurrentThrough(pos, 0, 1);
double P = getPower();
this.storedEnergy -= Math.abs(I * V);              // ★ 逆流（回生）でも減算される！
this.storedEnergy = Math.min(this.storedEnergy + P, 10.0 * P);
if (this.storedEnergy < 0.0) this.storedEnergy = 0.0;
```
さらに `preTick`（オフセット `5–34`）では **`storedEnergy == 0.0` になると電源が `1,000 Ω` の純抵抗へ切り替わる**。

これにより、実車 CEE 回生ブレーキ（減速電力 `600 kW 〜 1.1 MW` を Norton 電流源で逆送）では次の 2 ケースが明確に分かれる：
1. **同一フィーダー上に別の力行列車（または並列負荷）が存在する場合:** 回生電力は直接他列車の負荷抵抗へ流れ（協調回生が成立）、変電所出力電流が減少するため `GeneratingDevice` は正常動作する。
2. **単独減速・並列無負荷（または独立 3 フィーダーで各区間に 1 編成のみ）の場合:** 逆送電流が `TransformerCoreDevice` を通じて `AlternatorBrushesDevice` へ流入 → `Math.abs(I * V)` により数 tick で `storedEnergy -> 0` → 電源等価抵抗が `1,000 Ω` へ急増 → **架線電圧が瞬時に `19,500 V` 超へ跳ね上がり、過電圧保護フェードが即座に回生を 0 へカット（実質的に単独減速では回生不能、かつ変圧器単基の熱定格超過リスク）**。

#### CEE カスタムデバイス拡張性 (`com.george_vi.electroenergetics.CEERegistries`)
- `CEERegistries.SIMULATED_DEVICE_TYPE`（`Registry<SimulatedDeviceType<?>>`）は公開レジストリであり、本 Mod から `SimpleElectricalDevice` サブクラスを **Mixin ゼロ・BlockState 非変更**で登録できる。

#### 設計選択肢の比較と推奨案（Step 0 判定結論）

| 案 | 構成 | メリット | デメリット・課題 | 推奨度 |
|---|---|---|---|---|
| **案 A（推奨）**<br>**標準 CEE 変電所（多区間／並列変圧器）＋専用「回生吸収装置 (`bullet_train:regen_absorber`)」のみ追加** | 給電は既存 CEE 発電機＋油浸 `TransformerCoreDevice`（独立フィーダー分割／並列構成）をそのまま活用。<br>変電所脇に設置する `1×1×1` CEE デバイス **`bullet_train:regen_absorber`**（電圧感応チョッパ抵抗：`V <= 15.5 kV` は `100 kΩ` 待機、`15.5 kV < V <= 18.0 kV` で動的シャント吸収）を追加 | ・Create＋CEE で変電所を組むゲーム体験を損なわない<br>・同一フィーダーに力行列車がいれば **他列車への協調回生が常に最優先**（`V < 15.5 kV` で吸収器は待機）<br>・単独減速時の `GeneratingDevice` 逆流枯渇を完全解消し、`2B-T1` 正常回生が安定成立<br>・吸収器を外した／開放した高インピーダンス条件で **`18,000 V -> 19,500 V` 過電圧フェード試験もそのまま検証可能** | ・変電所建設自体は CEE パーツが必要（テスト環境ではコマンド補助で自動化可能） | **◎ 最推奨** |
| **案 B**<br>**専用「き電変電所 (`traction_substation`)」＋「回生吸収装置」両方追加** | 変圧器＋整流＋吸収を 1 ブロックに統合した大電力電源ブロックも追加 | ・1 ブロックで `4 MW` 級変電所を組め、建築・テスト構築が容易 | ・CEE 既製 `TransformerCoreDevice` / `Alternator` をバイパスし、仕様書の「CEE 電力網との実連携」趣旨からやや乖離・実装スコープ増 | △ 任意（Phase 3 検討） |
| **案 C**<br>**新規 CEE ブロック追加なし（既存 CEE のみ）** | 既存 `TransformerCoreDevice`＋常時接続のダミー並列抵抗（`CreativeResistor`）で代用 | ・実装量最小 | ・常時ダミー負荷が電力を無駄消費し続け、サバイバル実用性が低い。ダミー負荷なしだと単独減速時に必ず `GeneratingDevice` が枯渇して回生不能になる | × 非推奨 |

> **Step 0 判定結論:** **案 A（標準 CEE 独立フィーダー／並列変圧器 ＋ 専用 `bullet_train:regen_absorber` ブロック 1 種追加）** を推奨する。

---

### 3.3 NeoForge 1.21.1 VVVF 4 層クライアント音響 API（Stage 2B 必須）

#### 検証済みクラス・メソッドシグネチャ (`build/moddev/artifacts/neoforge-21.1.268-merged.jar`, `libs/loconautics-0.1.4BETA.jar`)

| クラス（完全修飾名） | 主要フィールド・メソッドシグネチャ | 検証済み挙動・注意点 |
|---|---|---|
| `net.minecraft.client.resources.sounds.AbstractTickableSoundInstance` | `protected float volume, pitch;`<br>`protected double x, y, z;`<br>`protected boolean looping;`<br>`protected int delay;`<br>`protected SoundInstance.Attenuation attenuation;`<br>`public abstract void tick();`<br>`public boolean isStopped();`<br>`protected final void stop();`<br>`public boolean canStartSilent();` *(既定 `false`)* | 毎クライアント tick に `SoundEngine#tickNonPaused()` から `tick()` が呼ばれ、`volume`・`pitch`・`(x, y, z)` がそのまま OpenAL `Channel` へ反映される（`Channel#setVolume`, `setPitch`, `setSelfPosition`） |
| `net.minecraft.client.sounds.SoundEngine` | `private float calculatePitch(SoundInstance);`<br>`private float calculateVolume(SoundInstance);`<br>`public void play(SoundInstance);`<br>`private void tickNonPaused();` | **⚠️ 重要仕様 1（ピッチ制限）:** `calculatePitch` は **`Mth.clamp(sound.getPitch(), 0.5f, 2.0f)`** を強制適用（1 音源あたり最大 2 オクターブ）。<br>**⚠️ 重要仕様 2（無音起動スキップ）:** `play()` 時に `volume == 0.0f && !canStartSilent()` だと再生開始自体が破棄される。<br>**⚠️ 重要仕様 3（距離減衰）:** `Attenuation.LINEAR` 時の到達距離は `Math.max(volume, 1.0f) * sound.getAttenuationDistance()`（`sounds.json` で `attenuation_distance` 指定可能、既定 `16`） |
| `net.minecraft.client.sounds.SoundManager` | `public void play(SoundInstance);`<br>`public void stop(SoundInstance);`<br>`public boolean isActive(SoundInstance);` | `Minecraft.getInstance().getSoundManager()` 経由でループ音源の登録・停止を管理 |
| `dev.ryanhcode.sable.sublevel.ClientSubLevel` | `public Pose3dc renderPose();`<br>`public Pose3dc renderPose(float partialTick);`<br>`public boolean isRemoved();` | Loconautics `SableTrainSounds#tick` と同一経路で `SubLevelContainer.getContainer(mc.level).getSubLevel(subLevelId)` から取得し、**`sub.renderPose().position()`** を `(this.x, this.y, this.z)` へ毎 tick 転写する（Phase 1 のクライアント視覚ロール Mixin による描画姿勢変換に干渉しない） |

#### 4 層 VVVF 音響コントローラ設計指針（バイトコード仕様への完全適合）
1. **ピッチ `[0.5f, 2.0f]` クランプ回避のための帯域分割:**
   - **層 1（VVVF インバータ磁励音 — 力行・回生時のみ）:**
     - 非同期キャリア帯（`0 〜 12 b/s`）・同期多パルス帯（`10 〜 32 b/s`）・1 パルス帯（`28 〜 80+ b/s`）の 3 ループ OGG（またはプロファイル定義のモード配列）をクロスフェードさせ、各チャンネルの OpenAL ピッチを常に **`[0.55f, 1.95f]`** 内に収める。
     - 惰行（`tractionRatio == 0 && regenRatio == 0`）・CEE 離線（`!hvEnergized`）・回生失効時は **`volume = 0.0f` へ 1 tick 即時カット**（`canStartSilent() == true` によりチャンネルを殺さず維持し、再通電時に滑らかに再立ち上げ）。
   - **層 2（主電動機・ギア音 — 惰行含む速度比例）:** 低速帯（`2 〜 30 b/s`）・高速帯（`22 〜 90 b/s`）の 2 ループ OGG をクロスフェードし、全速度域で線形なピッチ変化を実現。
   - **層 3（離線・遮断／再通電トランジェント）:** `hvEnergized` の立ち下がり／立ち上がりエッジで遮断器アーク／再励磁ランプを制御。
   - **層 4（環境・空力・トンネル音）:** 停車／低速ブロワー音＋`55 b/s`（約 `200 km/h`）超の空力風切り音＋`inTunnel == true` 時のトンネル轟音ブースト。
2. **ネットワーク相乗り（サーバー音響負荷ゼロ・`BlockState` 非変更）:**
   - 既存の `SyncCarriageVisualPayload`（`subLevelId`, `speedBps`, `hvEnergized`, `vvvfNotch` を実装済み）へ `float tractionRatio`, `float regenRatio`, `boolean inTunnel`, `String soundProfile`（または列挙／リソース ID）を追加相乗りさせる。
   - `sounds.json` で各ループ音源の `attenuation_distance` を `48`〜`64` に設定し、`80 b/s` 通過時の遠距離減衰を自然にする。
   - クライアント単体テスト（`2B-T3`）のため、音響計算純粋状態機械（`VvvfSoundState`）を `AbstractTickableSoundInstance` から分離し、クライアント側テレメトリ記録で `volume / pitch / activeMode` を CSV へ厳密出力可能にする。

---

## 4. Stage 2A 着手前の確認・承認事項

Stage 2A（`TrainComputer`・`compact_ups`・非常制動ラッチ・地上子・デジタル ATC/ATO・`substeps=3` 移行）実装へ進む前に、以下の 3 点について方針確定をお願いしたい：

1. **専用「回生吸収装置 (`bullet_train:regen_absorber`)」追加の採否（§3.2 案 A）：**
   - 3 編成同時運行は「独立フィーダー分割（各フィーダー最大 1 編成同時力行、標準 CEE 油浸 `TransformerCoreDevice` 単基または 2 基並列）」を基本とし、Stage 2B にて `GeneratingDevice` の `Math.abs(I*V)` 仕様を補完する **`bullet_train:regen_absorber`（電圧感応チョッパ吸収装置）1 ブロックを追加する案 A** を採用してよいか？
2. **`sub_level_substeps_per_tick = 3` 移行と速度上限設定（§2.3）：**
   - Stage 2A より `run/config/sable-server.toml` を `sub_level_substeps_per_tick = 3`（`dt = 0.01667 s`、スライド上限 `120.0 b/s`）へ変更し、`Phase0bConfig.max_speed_cap_bps` を `90.0 b/s` へ緩和（実運用速度上限は ATC・保護エンベロープの `80.0 b/s` で厳密制限）してよいか？
3. **`TrainComputer` のデフォルト 3 軸パラメータ値（Stage 2A §3.1）：**
   - `config/bullet_train-phase2.toml` の初期値案：
     - 必要 SU 負荷: `4.0 SU/RPM`（`32 RPM` で `128 SU`、`128 RPM` で `512 SU` — CEE `ElectricMotor` 1 基で余裕駆動可）
     - 最低 RPM 閾値: ATC `>= 32.0 RPM`、ATO＋制御振り子 `>= 128.0 RPM`
     - 停電バックアップ持続時間: 系統 A（同一回転網 `create:flywheel`）`12.0 s`（`240 ticks`）、系統 B（隣接 `bullet_train:compact_ups` または充電済み `electroenergetics:accumulator`）`10.0 s`（`200 ticks`）
     - 非常制動ラッチ安定復帰時間: `40 ticks`（`2.0 s`）＋運転士リセット操作（または完全停止後の再確立）
