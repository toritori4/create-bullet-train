# Phase 1 Step 0 内部 API 実地調査レポート（`docs/phase1_probe_report.md`）

**調査対象環境:** Minecraft `1.21.1` / NeoForge `21.1.268` / Java `21`  
**解析済み JAR（すべて `libs/` 実バイナリを `javap -p -c` で直接解析、推測ゼロ）:**
- `libs/loconautics-0.1.4BETA.jar` (`SHA-256: f0e9733e...`)
- `libs/sable-neoforge-1.21.1-2.0.6.jar` (`SHA-256: 9c199157...`)
- `libs/create-1.21.1-6.0.10 (1).jar` (`SHA-256: ef87fe57...`)
- `libs/create-1.21.1-6.0.10 (1).jar!/META-INF/jarjar/flywheel-neoforge-1.21.1-1.0.6.jar` (`SHA-256: 31dda15c...`)
- `libs/ponder-neoforge-1.0.82+mc1.21.1.jar` (`SHA-256: 0cf4611a...`)
- `libs/electroenergetics-1.21.1-1.1.4.jar` (`SHA-256: 2362decf...`)

> [!IMPORTANT]
> **ビルド依存に関する事前確認:** `flywheel-neoforge-1.21.1-1.0.6.jar` は現在 `libs/create-1.21.1-6.0.10 (1).jar` の `META-INF/jarjar/` に同梱されており、`libs/` 直下へは未抽出です。Stage 1A では不要ですが、**Stage 1B 着手時に `ponder-neoforge` と同様に `libs/` へ抽出して `build.gradle` に `compileOnly` 追加＋`deps-lock.json` 登録**を行います（ランタイムでは Create の Jar-in-Jar が供給）。

---

## 1. Loconautics 複数両編成・連結・全車輪剛体・チャンク圧縮（Stage 1A 必須）

### 1.1 複数両編成の基本構造と 8 種の `CouplingProvider`
Loconautics `0.1.4BETA` では複数両を 1 つの `SableTrain` に統合するのではなく、**1 両 = 1 `SableTrain` (`train.id()`) ＋ 1 `ServerSubLevel` (`train.car().subLevelId()`)** として独立管理し、連結グラフを `TrainConsist` が毎 tick 解決します。

- **連結プロバイダ登録元:** `com.lycoris.loconautics.Loconautics.<init>` および `com.lycoris.loconautics.trainphysics.spawn.ArticulationLinks.registerProviders()` にて以下 8 種が `TrainConsist.registerProvider(CouplingProvider)` へ登録される：
  1. `com.lycoris.loconautics.trainphysics.coupling.RopeCouplingProvider`
  2. `BlockEntityCouplingProvider` (`dev.simulated_team.simulated.content.blocks.spring.SpringBlockEntity`, twist 対応)
  3. `BlockEntityCouplingProvider` (**`com.lycoris.loconautics.content.knuckle.KnuckleBlockEntity`**, twist 対応 — 標準ナックルカプラー)
  4. `BlockEntityCouplingProvider` (`dev.simulated_team.simulated.content.blocks.docking_connector.DockingConnectorBlockEntity`, welded)
  5. `BlockEntityCouplingProvider` (`com.simibubi.create.content.contraptions.chassis.StickerBlockEntity`, welded)
  6. `com.lycoris.loconautics.trainphysics.coupling.SteelCableCouplingProvider`
  7. `com.lycoris.loconautics.trainphysics.coupling.ScrewLinkCouplingProvider`
  8. `com.lycoris.loconautics.trainphysics.spawn.ArticulationLinks` (`SwivelBearingBlockEntity` / `SwivelBearingPlateBlockEntity` 連接ヒンジ)

### 1.2 編成識別・車両リスト順序（先頭→最後尾）・連結カプラー取得 API
#### `com.lycoris.loconautics.trainphysics.TrainConsist`
```java
public static Set<UUID> connectedThisTick(ServerLevel level, UUID subLevelId);
public static List<UUID> orderedChainThisTick(ServerLevel level, UUID subLevelId);
public static List<UUID> orderedChain(ServerLevel level, UUID subLevelId);
public static List<UUID> orderedConsist(ServerLevel level, UUID subLevelId);
public static Set<UUID> neighbours(ServerLevel level, UUID subLevelId);
public static void twistLinks(ServerLevel level, UUID subLevelId, Consumer<TwistLink> out);
public static Set<UUID> weldedSubLevels(ServerLevel level, UUID subLevelId);
public static ServerSubLevel resolveFront(ServerLevel level, UUID subLevelId);
public static List<ServerSubLevel> subLevelsBehind(ServerLevel level, UUID subLevelId);
public static double totalMass(ServerLevel level, UUID subLevelId);
public static double subLevelMass(ServerSubLevel subLevel);
```
- `connectedThisTick` / `orderedChainThisTick` は `level.getGameTime()` ごとに `CONSIST_HITS` / `CHAIN_HITS` を自動キャッシュするため、毎 tick 呼び出しても O(1) で再利用される。
- **注意（`orderedChain` の向き）:** `orderedChain(level, seed)` は内部で `walkArm` を 2 回呼び出して「片端 → 反対端」の線形チェーンを返すが、**進行方向（先頭→最後尾）は保証しない**。

#### `com.lycoris.loconautics.trainphysics.station.ConsistNose`（先頭・最後尾の確定）
```java
public static ConsistNose.Nose of(SableTrain train);
public static ConsistNose.Nose tail(SableTrain train);
public static TravellingPoint point(SableTrain train);
public static RailCarriage rail(SableTrain train);
public static int senseOf(SableTrain train);
public static Vec3 noseTangent(SableTrain train);
public static Vec3 noseTangent(ConsistNose.Nose nose);
// Record:
public record ConsistNose.Nose(SableTrain car, RailCarriage rail, TravellingPoint point) {}
```
- **先頭→最後尾の厳密順序付け手順:**
  1. 編成内任意の `SableTrain` から `ConsistNose.Nose nose = ConsistNose.of(seed)` を取得し、`UUID leadSubId = nose.car().car().subLevelId()` を先頭車とする。
  2. `List<UUID> rawChain = TrainConsist.orderedChainThisTick(level, leadSubId)` を取得。
  3. `rawChain.get(rawChain.size() - 1).equals(leadSubId)` であれば `Collections.reverse(...)` して **index `0` = 1 号車（先頭）、index `N-1` = N 号車（最後尾）** へ正規化する。
  4. 各 `subId` から `SableTrainRegistry.bySubLevel(subId)` で `SableTrain` を引く（`SableTrainRegistry.all()` を走査し、既処理の `subId` を `Set<UUID>` でスキップすることで全編成を重複なく列挙可能）。
- **カノニカル編成 ID:** Loconautics に永続的な編成 UUID は存在しないため、`TrainConsistSnapshot` の編成キーは `orderedSubLevelIds` の最小 `UUID`（または運転台・先頭車の `trainId` との対応表）＋メンバー構成フィンガープリント `List<UUID>` で管理する。

#### 連結カプラー実体取得 API
- `com.lycoris.loconautics.content.knuckle.KnuckleBlockEntity`:
  ```java
  public boolean isConnected();
  public boolean isReleasing();
  public UUID getPartnerSubLevelId();
  public BlockPos getPartnerLocalPos();
  public TwistLink twistLink(ServerSubLevel self);
  public double signedHingeGap(ServerSubLevel self, ServerSubLevel partner, KnuckleBlockEntity other);
  public void releaseCoupling();
  ```
- `com.lycoris.loconautics.trainphysics.coupling.TwistLink` (`Record`):
  ```java
  public record TwistLink(UUID subA, Vector3d anchorA, UUID subB, Vector3d anchorB,
                          TwistLink.Kind kind, double strength, Vector3d axisA) {
      public UUID other(UUID subLevelId);
  }
  ```
- `TrainConsist.twistLinks(level, subId, consumer)` により、隣接車両間の連結アンカー・相手 `subLevelId`・連結種別をブロック走査なしで直接取得できる。

### 1.3 `CartEvent.SPLIT` / `CartEvent.MERGED` の発火条件（重要発見）
`loconautics-0.1.4BETA.jar` 全クラスをバイトコード解析した結果、`CartLifecycle.fire(SableTrain, CartEvent)` の呼び出し元は以下の 12 クラスのみであった：
- **`CartEvent.SPLIT`:** `com.lycoris.loconautics.trainphysics.spawn.SubLevelSplitWatcher` のみ（`SubLevelHeatMapManager.addSplitListener` 経由で **単一 `ServerSubLevel` のブロック群が物理的に 2 分割されたとき** に発火）。
- **`CartEvent.MERGED`:** `com.lycoris.loconautics.trainphysics.spawn.SubLevelMergeWatcher#onMerged(ServerLevel, UUID, UUID)` のみ（Merging Glue により **2 つの `ServerSubLevel` が 1 つの SubLevel へ統合されたとき** に発火）。
- **重要結論:** **ナックルカプラーによる連結（`KnuckleBlockEntity#setConnection`）および解結（`KnuckleBlockEntity#clearConnection` / `releaseCoupling` / `KnuckleDetacher` / `ConsistDecoupler`）は `CartEvent.SPLIT` / `MERGED` を一切発火しない。**
- **Phase 1 設計への必須反映:**
  - `TrainPhysicsBridge` の世代管理（`carriageGeneration`）および `CeeCircuitBridge` の Step 1.5 無効化（`circuitGeneration`）は、`CartLifecycle`（`CartStateStore#forget`）に加えて **毎 tick の `TrainConsist.orderedChainThisTick` メンバー集合・隣接辺集合の差分監視** を必須とし、編成連結・解結を観測した同一 tick に即座に世代更新・旧コマンド破棄・旧 CEE 解破棄・高圧母線再構成を行う。

### 1.4 物理サブステップ実行順序と全車両＋全 `GhostWheelBodies` 同期 `dv_world` 適用
`dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem` のサブステップ（`substepsPerTick = 2`, `dt = 0.025 s`）実行順をバイトコード確認した：
1. `PhysicsPipeline#prePhysicsTicks()`
2. 各サブステップ内：
   - `ServerSubLevel#prePhysicsTickBegin()`
   - `ServerSubLevel#prePhysicsTick(system, handle, dt)` → 各 `BlockEntitySubLevelActor#sable$physicsTick(...)` 実行（**`KnuckleBlockEntity#sable$physicsTick` → `KnuckleJoint.hold(...)` による連結拘束力計算はここで実行**）
   - `SableEventPublishPlatform#prePhysicsTick(system, dt)` → **`ForgeSablePrePhysicsTickEvent`** 発火：
     - **`EventPriority.HIGH`（本 Mod バイパス）:** 編成内 **全 6 両の `SableTrain`** に対し `setPowered(false)`, `setServoBrake(false)`, `setTargetSpeed(0.0)`, `setBraked(...)`, `setBrakeScale(0.0)` を適用（`ConsistFollow.apply` / `ConsistPower` / `ConsistBrake` による後続車両の独自力行・制動二重計上を完全抑止）。
     - **`EventPriority.NORMAL`（Loconautics）:** `SableTrainDriver#onPhysicsTick(system, dt)` が全車に対し `RailGlue`・`CarriageRoll`・`GhostWheelBodies.retarget(...)` を実行。
     - **`EventPriority.LOW`（本 Mod 同期力積適用）:** 編成内 **全 6 両の `ServerSubLevel`（`RigidBodyHandle.of(carSub)`）および各車の全 `GhostWheelBodies.wheelBodiesOf(carSubId)`（`RigidBodyHandle.of(wheelSub)`）** に対し、各車のレール接線方向に沿った均一速度増分 `dv = a * dt`（力積 `J = m_body * dv`、`ForceTotal#applyLinearImpulse` → `RigidBodyHandle#applyForcesAndReset`）を同一サブステップ内で同期適用する。
   - `PhysicsPipeline#physicsTick(dt)`（`Rapier3D.step(dt)`）
   - `SableEventPublishPlatform#postPhysicsTick(system, dt)` → `SableTrainDriver#onPostPhysicsTick`
3. `PhysicsPipeline#postPhysicsTicks()`

- **連結応力脱線上限の実測値:** `com.lycoris.loconautics.trainphysics.drive.TrainDerailment#checkCouplingStress` は **`MAX_COUPLING_STRESS = 1.5`** を超えるとボギーを脱線させる。全 6 両＋全 `GhostWheelBodies` へ同一 `a * dt` を同期適用する構造は、75 b/s 加速・`6.0 b/s²` 保護制動時のカプラー伸縮衝撃をゼロ化し、この上限超過を構造的に防ぐ。

#### 全車両・全車輪列挙 API
```java
// com.lycoris.loconautics.trainphysics.state.SableTrainRegistry
public static Collection<SableTrain> all();
public static SableTrain bySubLevel(UUID subLevelId);

// com.lycoris.loconautics.trainphysics.wheels.GhostWheelBodies
public static List<UUID> wheelBodiesOf(UUID carSubLevelId);
public static UUID parentCarOf(UUID wheelSubLevelId);
public static boolean isWheelBody(UUID subLevelId);

// dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer & RigidBodyHandle
ServerSubLevel carSub = (ServerSubLevel) container.getSubLevel(subLevelId);
RigidBodyHandle handle = RigidBodyHandle.of(carSub);
MassData mass = carSub.getMassTracker(); // double m = mass.getMass();
```

### 1.5 `SplineChunkPreloader` チャンク予算最適化案（`3,095 / 4,096` の原因と圧縮策）
Sable `dev.ryanhcode.sable.sublevel.system.ticket.PhysicsChunkTicketManager` のバイトコード解析により以下を確認した：
- `PhysicsChunkTicketManager.isChunkLoadedEnough(ServerLevel, int cx, int cz)` は `DistanceManager#inBlockTickingRange(ChunkPos.asLong(cx, cz))`（＝**ChunkLevel ≤ 32、`BLOCK_TICKING`**）を要求する。
- Sable 自身も `inhabitChunk(...)` で `SUB_LEVEL_LOADED_TICKET_TYPE`（`ENTITY_TICKING`, level 31）を 20 ticks 有効で発行するが、停止・無人時に剥がれる恐れがあるため本 Mod の Tier 1 永続保持は引き続き必須。
- **Phase 0B 単行で最大 `3,095` に膨らんだ定量的原因:**
  - Minecraft 1.21.1 の伝播半径は `effectiveLoadedRadius(d) = d + ChunkLevel.RADIUS_AROUND_FULL_CHUNK` (`d + 11`)。
    - Tier 1 (`distance = 2`, level 31): 1 チケットあたり半径 `13`（`27 × 27 = 729` チャンク）。Phase 0A/0B では `tier1_safety_margin_chunks = 1` により `3×3` 格子へ過剰発行し、単行だけで `29 × 29 = 841..870` チャンクを消費。
    - Tier 2 (`distance = 1`, level 32): 1 チケットあたり半径 `12`（幅 **`25` チャンク**、これ以上細くはできない）。
  - 停止中・低速時でも固定 `max_forward_lookahead_blocks = 640 b`（40 チャンク）を先読みし、さらに `permit_trailing_release_delay_ticks = 60`（75 b/s で後方 `14` チャンク残留、折返し時は旧方向 40 チャンク＋新方向 40 チャンクが同時滞留して `(40 + 40 + 24) × 25 ≈ 2,600〜3,095` チャンクへスパイク）。

#### 6 両編成化に向けた 3 点圧縮案（安全不変条件・Sticky Permit 完全維持）
| 最適化施策 | 変更内容 | 安全性への影響 | 削減効果（6 両編成・約 60 b = 4 チャンク長） |
|---|---|---|---|
| **① Tier 1 `margin = 0`＋編成実占有限定** | 6 両全車体＋全ボギーの AABB が実占有するチャンクのみへ `distance = 2`（level 31）を発行 | level 31 は周囲 `±1` チャンク（`3×3`）へ `level = 32` (`BLOCK_TICKING`)、`±2` チャンクへ `FULL` を自然伝播するため安全余裕を維持 | Tier 1 帯幅 `29 → 27`（約 `-150〜250` チャンク） |
| **② 速度連動動的先読み距離** | `lookahead(v) = clamp(d_stop(v) + 96 b, 128 b, 640 b)`（75 b/s 時は約 `604 b` = 38 チャンク、低速・停車時は `128 b` = 8 チャンク） | 常に $d_{\text{stop}}(v) + 96\text{ b}$ を確保するため停止式余裕は維持 | 停車・加速・折返し時 **`-500〜-900` チャンク** |
| **③ 後方解放の距離・時間併用短縮** | 走行中かつ未凍結時に限り、編成後端から `> 48 b`（3 チャンク）離脱かつ `20 ticks`（1.0 s）経過で解放（停車中・`permitFrozen` 中は一切解放しない） | Sticky Permit 不変条件を 100% 維持 | 75 b/s 巡航時 `-275` チャンク、折返しスパイク **`-1,000` チャンク** |

- **圧縮後試算（6 両 EMU・75 b/s 巡航時）:** 編成 4 チャンク＋前方 38 チャンク＋後方 3 チャンク = 45 チャンク長 → `(45 + 24) × 25 ≈ 1,725` チャンク（Phase 0B 単行最大 `3,095` 比で **約 44% 削減**、上限 `4,096` に対し `> 2,300` チャンクの余裕を確保）。

---

## 2. Create 6.0.10 曲線・分岐 `TrackGraph` と軌道拡張（Stage 1B 必須）

### 2.1 `TrackGraph` / `TrackEdge` / `BezierConnection`（曲線半径・弧長・接線・曲率）
#### `com.simibubi.create.content.trains.graph.TrackGraph` & `TrackEdge`
```java
// TrackGraph
public Map<TrackNode, TrackEdge> getConnectionsFrom(TrackNode node);
public TrackEdge getConnection(Couple<TrackNode> nodes);
public TrackNode locateNode(TrackNodeLocation location);
public TrackNode getNode(int netId);
public int getChecksum(); // グラフ編集検知（graphRevision 相当）

// TrackEdge
public TrackNode node1;
public TrackNode node2;
public boolean isTurn();
public BezierConnection getTurn();
public TrackMaterial getTrackMaterial();
public EdgeData getEdgeData();
public double getLength();
public Vec3 getDirection(boolean fromFirst);
public Vec3 getDirectionAt(double t);
public Vec3 getPosition(TrackGraph graph, double t);
public Vec3 getNormal(TrackGraph graph, double t);
public boolean canTravelTo(TrackEdge other);
```

#### `com.simibubi.create.content.trains.track.BezierConnection`
```java
public final Couple<BlockPos> bePositions;
public final Couple<Vec3> starts;
public final Couple<Vec3> axes;
public final Couple<Vec3> normals;
public final boolean primary;
public final boolean hasGirder;

public double getLength();              // 16分割折れ線による弧長
public double getRadius();              // ⚠ 下述の S 字 / 平行曲線罠あり
public double getHandleLength();
public int getSegmentCount();           // (int)(length * 2.0)
public float getSegmentT(int index);
public Vec3 getPosition(double t);      // VecHelper.bezier(...)
public Vec3 getNormal(double t);        // VecHelper.bezierDerivative(...) ベース
public Iterator<BezierConnection.Segment> iterator(); // Segment(index, position, derivative, faceNormal, normal)
public BezierConnection.SegmentAngles getBakedSegments(); // tieTransform[], railTransforms[], lightPosition[]
```
- **⚠ 重要発見（`BezierConnection$Runtime#determineHandles` の `getRadius() == 0.0` 仕様）:**
  - 両端接線軸の角度差が 0（**S 字カーブや平行オフセット曲線**）のとき、`BezierConnection#getRadius()` は **`0.0` を返す**。また非対称な 3 次ベジェ曲線では区間内で局所曲率が変動する。
  - **対策:** `CantMath` および均衡カント自動計算（`Auto`）では `getRadius()` のみに依存せず、Loconautics の `ScheduleCurveSpeed#sharpest(BezierConnection)` や `RailCarriage#signedLateralCurvature()` と同様に **`BezierConnection#iterator()`（`Segment.position` / `Segment.derivative`）または `TrackEdge#getDirectionAt(t)` の離散サンプリングから符号付き局所曲率 $\kappa(s) = \frac{(\mathbf{T} \times \mathbf{T}')_y}{|\mathbf{T}|^3}$ と局所半径 $R(s) = 1/|\kappa(s)|$（左右旋回符号込み）を直接算出**する。

### 2.2 分岐器（3 本以上合流ノード）と開通方向・交差の取得
- **分岐器判定:** `graph.getConnectionsFrom(TrackNode node).size() >= 3` を満たすノードを分岐器（スイッチ）として検出し、当該ノード端のカント角を強制的に $\theta_{\text{boundary}} = 0$・分岐制限速度を課す。
- **平面交差（ダイヤモンドクロス）判定:** `edge.getEdgeData().hasIntersections()`（`EdgeData#getIntersections()`）が `true` のエッジもゼロカント・速度制限対象とする。
- **進行方向・開通分岐の追跡 API:**
  - Create の `TrackNode` 自体は固定の転轍状態を持たず、列車の進入ルートは以下で決まる：
    - `TrackEdge#canTravelTo(TrackEdge candidate)`（進入可能分岐フィルタ）
    - Loconautics `com.lycoris.loconautics.trainphysics.rail.TurnMemory#route()` / `#settle(...)`（予約済みルート `List<Couple<TrackNode>>`）
    - Loconautics `SableTrain#steerIntent()` (`Direction`) および Create `TravellingPoint$SteerDirection` (`NONE` / `LEFT` / `RIGHT`)
    - 未指定時の直進フォールバック：`TrackAhead#straightest(...)` 相当（進入接線との内積最大エッジ）

### 2.3 `HighSpeedTrackBlock` 拡張点と `IWrenchable` レンチ処理
#### `TrackBlock` / `TrackBlockEntity` / `TrackMaterial` 拡張点
- `com.simibubi.create.content.trains.track.TrackBlock` は `Block` を継承し `IBE<TrackBlockEntity>`, `IWrenchable`, `ITrackBlock`, `SpecialBlockItemRequirement`, `ProperWaterloggedBlock`, `IHaveBigOutline` を実装。
- `TrackMaterial` は `TrackMaterialFactory.make(ResourceLocation id).block(...).customModels(...).build()` で登録し、Create の `TrackPlacement` / `TrackPropagator` / `TrackBlockItem` による曲線敷設をそのまま利用できる。
- **独自 `BlockEntityType<HighSpeedTrackBlockEntity>` の採用可否（検証済み）:**
  - Create `6.0.10` および Loconautics `0.1.4BETA` 全クラスを走査した結果、`AllBlockEntityTypes.TRACK` を直接比較する箇所はなく、すべて `instanceof TrackBlockEntity` および `instanceof ITrackBlock` で判定している。
  - したがって **`HighSpeedTrackBlock extends TrackBlock`** と **`HighSpeedTrackBlockEntity extends TrackBlockEntity`** を定義し、`getBlockEntityType()` を自前 `ModBlockEntityTypes.HIGH_SPEED_TRACK` へ向けることで、**Create の `TrackVisual` / `TrackRenderer` へ一切 Mixin を入れずに専用のカント描画 Visual と Renderer を登録可能**。
  - さらに `edge.getTrackMaterial()` が高速スラブ軌道マテリアルであるかで帰線抵抗（標準 `0.85 Ω` vs 高速スラブ `0.05 Ω`）を O(1) 判別できる。

#### `IWrenchable` と曲線中央部のレンチ右クリック共存（重要発見）
1. **直線・ノードブロック上のレンチ操作（`TrackBlock` オーバーライド）:**
   - Create 標準 `TrackBlock#onWrenched(BlockState, UseOnContext)` の実体は **`return InteractionResult.SUCCESS;` の完全 NO-OP**。
   - Create 標準 `TrackBlock#onSneakWrenched(BlockState, UseOnContext)` は接続中の `BezierConnection` アイテムを返却したうえで `IWrenchable.super.onSneakWrenched(...)` で撤去する。
   - よって `HighSpeedTrackBlock#onWrenched` をオーバーライドして `CantConfigScreen` 起動（サーバーへ現設定要求 or クライアント同期済みデータで即オープン）を行い、`onSneakWrenched` は `super` へ委譲することで **通常レンチ＝設定 GUI、Shift＋レンチ＝撤去** が完全に共存する。
2. **曲線（`BezierConnection`）中央部でのレンチ操作（`CurvedTrackInteraction` 調査結果）:**
   - `com.simibubi.create.content.trains.track.CurvedTrackInteraction#onClickInput(InputEvent.InteractionKeyMappingTriggered)` は、視線が曲線上（`TrackBlockOutline.result != null`、`BezierPointSelection(blockEntity, loc, vec, angles, direction)`) にあるとき、`AllItems.WRENCH.isIn(mainHandItem) && player.isShiftKeyDown()` の場合のみ `CurvedTrackDestroyPacket` を送信し、**非 Shift のレンチ右クリックは `false` を返して素通しする**。
   - したがってクライアント側で `InputEvent.InteractionKeyMappingTriggered` を購読し、`event.isUseItem() && !player.isShiftKeyDown() && TrackBlockOutline.result != null` かつ対象 `TrackBlockEntity` が `HighSpeedTrackBlock` のとき、対象 `BezierConnection` エッジを指定して `CantConfigScreen` を開くことで **曲線のどこをレンチ右クリックしても GUI を開ける（Mixin ゼロ）**。

---

## 3. Flywheel 1.0.6 Visual・Sable 描画ロール・`AbstractSimiScreen`（Stage 1B 必須）

### 3.1 線路側カント描画（BlockState 非変更・Mixin ゼロ）
#### Flywheel 1.0.6 検証済み API（`flywheel-neoforge-1.21.1-1.0.6.jar`）
```java
// 登録
dev.engine_room.flywheel.lib.visualization.SimpleBlockEntityVisualizer
    .builder(ModBlockEntityTypes.HIGH_SPEED_TRACK.get())
    .factory(HighSpeedTrackVisual::new)
    .skipVanillaRender(be -> true)
    .apply(); // 内部で VisualizerRegistry.setVisualizer(...) を呼ぶ

// 再ベイク通知（カント設定・1ホップ再計算パケット受信時、BlockState 変更なし）
dev.engine_room.flywheel.lib.visualization.VisualizationHelper.queueUpdate(BlockEntity be);

// Visual 基底・インスタンス
dev.engine_room.flywheel.lib.visual.AbstractVisual
dev.engine_room.flywheel.api.visual.BlockEntityVisual<T>
dev.engine_room.flywheel.api.visual.ShaderLightVisual
dev.engine_room.flywheel.lib.instance.InstanceTypes.TRANSFORMED // TransformedInstance
dev.engine_room.flywheel.lib.model.Models.partial(PartialModel)
dev.engine_room.flywheel.lib.model.baked.PartialModel.of(ResourceLocation)
```
- **線路側描画実装経路（`HighSpeedTrackVisual` + `HighSpeedTrackRenderer`）:**
  - Create の `TrackVisual` / `TrackVisual$BezierTrackVisual` と同じ構造で、`BezierConnection#iterator()`（各 `Segment` の位置・接線・法線）に対し、`HighSpeedTrackSavedData`（クライアントキャッシュ）から取得した連続カント角 $\theta(s)$（緩和区間長 $L_t$ による滑らか補間）を適用：
    1. **内側レール支点持ち上げ:** レール中心を法線方向へ $\Delta y = \frac{G}{2}\sin|\theta(s)|$（軌間 $G \approx 1.4375\text{ b}$ 基準）持ち上げ、接線軸まわりに $\theta(s)$ ロール回転。
    2. **楔形基礎スカート:** 内側レール側を下端基準とし、外側レール下の隙間（高さ $G \sin|\theta(s)|$）を埋めるスラブ基礎ウェッジ `PartialModel` を各セグメントへ `TransformedInstance` 配置。
    3. **繋ぎ目 `HighSpeedTrackBlock` 本体:** `HighSpeedTrackBlock` は境界カント角 $\theta_{\text{boundary}} \neq 0$ を持つ場合も BlockState を変更せず、`RenderShape.ENTITYBLOCK_ANIMATED`（常時 `HighSpeedTrackBlockEntity` 保持、または境界ノードの Flywheel インスタンス描画）で傾斜枕木・レール・基礎スカートを一貫描画する。
    4. **Flywheel 無効時フォールバック:** `SafeBlockEntityRenderer<HighSpeedTrackBlockEntity>`（`VisualizationManager.supportsVisualization(level)` が `false` のときのみ実行）で同一行列を描画。
  - **1 ホップ再計算後のクライアント再ベイク:** サーバーが `HighSpeedTrackSavedData` を更新し隣接 1 ホップエッジのカント境界値を同期パケットで送信 → クライアントは該当エッジ両端の `HighSpeedTrackBlockEntity` に対して `VisualizationHelper.queueUpdate(be)` を呼ぶだけで Flywheel インスタンスが即座に再構築される（`BlockState` 書き換えゼロ）。

### 3.2 車体側描画ロールと水平物理・台車直結パンタグラフの整合（重要発見）
#### Sable 2.0.6 クライアント描画パイプラインの調査結果
`sable-neoforge-1.21.1-2.0.6.jar` の全イベントおよび `renderPose` 呼び出し箇所（50 クラス）を解析した結果：
1. **パブリック描画姿勢イベントの不在:** Sable 2.0.6 が公開するイベントは `SablePrePhysicsTickEvent`・`SablePostPhysicsTickEvent`・`SableSubLevelContainerReadyEvent` の 3 種のみであり、**`ClientSubLevel` の描画姿勢へ外部から変換を注入するパブリック API / イベントは存在しない**。
2. **単一の描画姿勢エントリポイント:** 一方、Sable の全クライアント描画経路——
   - `dev.ryanhcode.sable.sublevel.render.dispatcher.FancySubLevelRenderDispatcher`（Veil ブロックメッシュ描画）
   - `dev.ryanhcode.sable.sublevel.render.dispatcher.VanillaSubLevelRenderDispatcher`（バニラチャンク描画）
   - `SubLevelRenderDispatcher#renderBlockEntities(...)`（車内 BlockEntity 描画）
   - `dev.ryanhcode.sable.neoforge.compatibility.flywheel.FlywheelCompatNeoForge#updateEntry(...)`（車内 Flywheel Visual 描画）
   - `EntityRenderDispatcherMixin` / `EntityRendererMixin` / `CameraMixin`（搭乗プレイヤー・カメラ追従）
   ——は、すべて **`dev.ryanhcode.sable.sublevel.ClientSubLevel#renderPose(float partialTick)`**（内部キャッシュ `private final Pose3d renderPose`）を参照している。
3. **安全な車体描画ロール適用経路（クライアント専用最小 Mixin 1 点）:**
   - **サーバー側 `ServerSubLevel#logicalPose()` およびクライアント側 `ClientSubLevel#logicalPose()` には一切触れない**（物理剛体・当たり判定・連結カプラー・集電スイープ座標は 100% 水平維持）。
   - クライアント専用の最小 Mixin（`@Mixin(ClientSubLevel.class)`、`@Inject(method = "renderPose(F)Ldev/ryanhcode/sable/companion/math/Pose3dc;", at = @At("RETURN"))`、かつキャッシュヒット早期 return 経路では二重適用しないよう `lastRenderPosePartialTick` 更新後のみ実行）で、`SyncCarriageVisualPayload` により補間された $\theta_{\text{visual}} = \theta_{\text{cant}} + \theta_{\text{tilt}}$ と内側レール支点リフト $\Delta y = \frac{G}{2}\sin|\theta_{\text{cant}}|$ を `this.renderPose` へ合成する。
   - これにより、プレイヤーが任意ブロックで建築した車体全体・車内 BlockEntity・座席上の乗客が破綻なく一体ロールする。

#### Loconautics 物理ロール遮断（`loconautics:no_wheel_lift`）と台車・パンタの水平維持
- **★重大発見（`CarriageRoll.NO_WHEEL_LIFT`）:** `com.lycoris.loconautics.trainphysics.glue.CarriageRoll#lockReason(...)` は車両サブレベル内のボギーブロックに対しブロックタグ **`loconautics:no_wheel_lift`** を検査し、該当すれば Loconautics 側の平地前提物理ロール（遠心片輪浮き・`SuspensionLeanPacket`・`ROLL_UNGLUE_DEGREES` 脱線）を完全ロック（`lockReason = "no_wheel_lift"`）する。
  - Stage 1B の高速台車および振り子台車ブロックへ `data/loconautics/tags/block/no_wheel_lift.json` を付与することで、Loconautics の平地脱線および二重ロール競合を **Mixin ゼロで完全防止** でき、本 Mod の `CantMath`＋`TiltingBogieController`（`comfortTiltFactor` / `derailTiltFactor` / 56 b/s 蛇行動上限）へ安全に一元化できる。
- **ボギーおよび台車直結パンタグラフの水平維持:**
  - Loconautics の `com.lycoris.loconautics.trainphysics.visual.BogeyRenderFrame#of(AbstractBogeyBlockEntity, ClientSubLevel, float)` はすでに `clientSubLevel.renderPose().orientation().conjugate()` でボギー描画姿勢をレール面へ逆補正している。
  - 本 Mod の台車直結パンタグラフは `SimpleDynamicVisual`（`dev.engine_room.flywheel.lib.visual.SimpleDynamicVisual#beginFrame(DynamicVisual.Context)`）として実装し、自車が属する `ClientSubLevel` の現在適用中ビジュアルロール $q_{\text{visualRoll}}$ の逆クォータニオン $q_{\text{visualRoll}}^{-1}$ とロール支点オフセット補償を毎フレーム適用することで、**車体がカント＋振り子で傾いてもパンタグラフは描画上も水平・架線中心を厳密維持**する。

### 3.3 `AbstractSimiScreen`（`CantConfigScreen`）＆クライアント仮プレビュー描画経路
#### 検証済み GUI API（`ponder-neoforge-1.0.82+mc1.21.1.jar` & Create `6.0.10`）
```java
// ベーススクリーン＆起動
net.createmod.catnip.gui.AbstractSimiScreen extends net.minecraft.client.gui.screens.Screen
  protected void setWindowSize(int width, int height);
  protected void init();
  public void tick();
  protected abstract void renderWindow(GuiGraphics graphics, int mouseX, int mouseY, float partialTicks);
  protected void renderWindowForeground(GuiGraphics graphics, int mouseX, int mouseY, float partialTicks);
  public boolean isPauseScreen(); // マルチ/プレビュー時は false 維持

net.createmod.catnip.gui.ScreenOpener.open(Screen screen);

// Create 組み込みウィジェット（Create 6.0.10）
com.simibubi.create.foundation.gui.widget.ScrollInput           // カント角・緩和区間長 Lt のスクロール数値入力
com.simibubi.create.foundation.gui.widget.SelectionScrollInput  // 境界モード（AUTO / ZERO / CONTINUOUS）選択
com.simibubi.create.foundation.gui.widget.IconButton            // Auto（均衡カント自動計算）・連続カーブ一括適用・確定/キャンセル
com.simibubi.create.foundation.gui.AllIcons
com.simibubi.create.foundation.gui.AllGuiTextures
```
- **クライアント側仮プレビュー描画経路（2 層併用・BlockState 非変更）:**
  1. **Flywheel `Effect` による半透明／ゴースト実寸カントプレビュー:**
     - `dev.engine_room.flywheel.api.visual.Effect`（`EffectVisual<?> visualize(VisualizationContext, float)`）を実装し、`CantConfigScreen` が開いている間だけ `VisualizationHelper.queueAdd(previewEffect)` / 値変更時に `VisualizationHelper.queueUpdate(previewEffect)` / 画面終了時に `VisualizationHelper.queueRemove(previewEffect)` を呼ぶ。
     - 対象エッジ（連続カーブ一括適用 ON 時は同方向連結カーブ全体）の仮カント角・仮 $L_t$ に基づく枕木・レール・基礎スカートのプレビューインスタンスを Flywheel 上でゼロコスト描画（`isPauseScreen() == false` により背景ワールド越しにリアルタイム確認可能）。
  2. **Catnip `Outliner` による軌道中心線・境界ロール角・緩和区間可視化:**
     - `net.createmod.catnip.outliner.Outliner.getInstance().showLine(slot, p1, p2)` / `showAABB(...)`（`Outline.OutlineParams#colored(int)`・`lineWidth(float)`）を `CantConfigScreen#tick()` から毎 tick 発行し、緩和区間境界・最高通過可能速度（ロール変化率制限適用後）・均衡カント対象エッジを視覚ハイライトする。

---

## 4. Stage 1A 着手前の設計案・懸念点まとめ

### 4.1 Stage 1A アーキテクチャ設計案
1. **`TrainConsistSnapshot`（`control/`）:**
   - 毎 tick `LevelTickEvent.Post` の Step 1 で `TrainConsist.orderedChainThisTick`＋`ConsistNose.of` から 6 両編成を先頭→最後尾へ正規化構築し、各車両の `(trainId, subLevelId, runtimeId, mass, railed, bogeys, worldAABB)`・総質量・先頭 `tip_s`・最後尾 `tail_s`・編成構成フィンガープリントを保持。
   - 編成構成の変化（ナックル連結・解結含む）を検知した同一 tick に `carriageGeneration++`・`circuitGeneration++` を即時発行。
2. **`HvBusCoupler` ＆ 2 基パンタ（2 号車・5 号車）の 2 段階 BBM（`bridge/cee/`）:**
   - 車両 `i = 0..5` ごとに `AttachedNode busNode[i]` と `groundNode[i]`（在線時 `1.0 / R_ground` [S]）を生成し、隣接車両間を `HvBusCoupler`（`breakerClosed == true` 時 `0.02 Ω` 仮想抵抗、`controlLinkActive` は完全独立）で結線。
   - 2 基のパンタグラフ（2 号車・5 号車）をそれぞれ水平台車基準座標で独立 `SweepPantographSensor` 判定。
   - **異フィーダー同時跨ぎ時の橋絡ゼロ保証:** 同一導通母線グループ内の複数パンタが異なる `feeder_id`（両方非 `NONE`）を検知した場合、デフォルト戦略 **`AUTO_SPLIT_TIE`** によりユニット間連絡遮断器（3–4 号車間 `HvBusCoupler`）を自動開放して前後 3 両ユニット単位で独立 2 段階 `SWITCHING_BREAK` を実行する（万一同一非分割ユニット内に複数パンタが混在する場合も母線グループ単位で 2 段階 `SWITCHING_BREAK` へフォールバックし、**構造的に橋絡 0 件を保証**）。
3. **実車規模電力スケーリング（`config/bullet_train-phase1.toml`）:**
   - 単行質量 `22.2` × 6 両 ≈ `133.2`。**`mechanical_power_scale = 7.5`**（初期推奨値）を適用すると：
     - **75 b/s 巡航:** 約 **`600 kW`**（`~51 A` @ `11.8 kV`）
     - **0→75 b/s 加速ピーク:** 約 **`960 kW`〜`1.05 MW`**（`~82〜90 A` @ `11.6–11.8 kV`）
     - 銅架線連続破断限界（`199.8 A`）および既製油浸変圧器放熱容量（`1.23 MW`）の双方に対して実測余裕を持ちつつ、実車 EMU 級の電圧降下・変電所負荷を実証できる。
4. **全 6 両同期 `dv_world` とチャンク予算最適化:**
   - `TrainPhysicsBridge` の `HIGH` バイパスと `LOW` 均一 `dv_world` を 6 両全車体＋全 `GhostWheelBodies` へ一括拡張。
   - `SplineChunkPreloader` に §1.5 の 3 点最適化（Tier 1 `margin = 0`・速度連動先読み・20t/48b 後方解放）を導入し、6 両編成化しても `effective_loaded_chunks` を約 `1,700` 前後（上限 `4,096` の半分以下）へ抑制する。

### 4.2 懸念点と確認・承認事項
1. **Stage 1B 車体描画ロールにおける最小クライアント Mixin の是非:**
   - Sable 2.0.6 にはクライアント描画姿勢を変更するパブリックイベントが存在しないため、Stage 1B でプレイヤー建築車体全体をロール描画するには **`ClientSubLevel#renderPose(float)` へのクライアント専用 1 点 Mixin** が唯一の安全経路です（サーバー物理・`logicalPose` には一切触れず、Stage 1A では Mixin ゼロを維持）。Stage 1B 着手時にこのクライアント専用 1 点 Mixin の採用可否をご確認ください。
2. **6 両連結時の Loconautics ナックルカプラー安定性（75 b/s 走行・6.0 b/s² 非常制動）:**
   - `TrainDerailment.MAX_COUPLING_STRESS = 1.5` を超えないよう全 6 両＋全 `GhostWheelBodies` へ完全同期 `dv_world` を入れますが、6 両編成での高速走行・非常制動時のカプラー挙動は Stage 1A 実機試験で最初に確認します（連結破綻が出た場合は `phase1-instructions.md` §0 の STOP 条件に従い即報告します）。
3. **変電所 1 基（`1.23 MW`）での 6 両加速ピーク余裕:**
   - 初期値 `mechanical_power_scale = 7.5`（ピーク約 `1.0 MW`）は既製油浸変圧器 `1.23 MW` の約 80% 負荷となり、単一変電所での限界近傍を安全に計測できます。もし 6 両実車の総質量が `133.2` を大きく上回る（例：`200+`）場合は、Stage 1A の実測開始前に `1A-T4` で変圧器焼損を起こさないよう `max_traction_power_w`（例：`1.10 MW`）でクランプ保護する設計とします。
