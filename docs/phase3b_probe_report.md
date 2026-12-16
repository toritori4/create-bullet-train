# Phase 3 Stage 3B — API 実地調査＆設計確定レポート（Step 0）

**作成日:** 2026-12-16  
**対象フェーズ:** Phase 3 Stage 3B（手持ち架線ストリンガー `bullet_train:catenary_stringer` ※架線延線車は今回凍結）  
**調査対象 JAR / ソース:**
- `libs/electroenergetics-1.21.1-1.1.4.jar` (CEE 1.1.4)
- `libs/create-1.21.1-6.0.10 (1).jar` (Create 6.0.10)
- `libs/ponder-neoforge-1.0.82+mc1.21.1.jar` (Catnip / Ponder 1.0.82)
- 既存実装: `Phase0bCatenaryBuilder`, `FeederTopologyIndex`, `SweepPantographSensor`, `NeoForgeCeeCircuitBridge`, `ClientTrackInteractionHandler`, `CantConfigScreen`, `Phase0bConfig`, `Phase3Config`

---

## 1. CEE 1.1.4 架線ホルダ・銅線接続／切断 API と最大スパン長

### 1.1 `InfrastructureSavedData` 正確なメソッドシグネチャと内部挙動

`com.george_vi.electroenergetics.simulation.infrastructure.InfrastructureSavedData` を `javap -p -c` で解析した確定事実：

| 操作 | 完全修飾メソッドシグネチャ | 内部挙動・副作用（バイトコード確認済み） |
|---|---|---|
| 保存データ取得 | `public static InfrastructureSavedData load(net.minecraft.server.level.ServerLevel)` | ワールド単位の CEE インフラデータ取得 |
| ノード同期登録 | `public void registerOrUpdateNodes(net.minecraft.core.BlockPos, java.util.List<java.lang.Integer>)` | `NODES_BY_POS` / `ALL_NODES` / `NODES_BY_CHUNK` に `InWorldNode(0, pos)` を即時登録（`CatenaryHolderBlock#onPlace` の 1-tick 遅延 `scheduleTick` を待たずに同一 tick で `connectCatenary` 可能） |
| 架線スパン接続 | `public void connectCatenary(net.minecraft.core.BlockPos pos1, net.minecraft.core.BlockPos pos2)` | ① `CATENARY_ADJACENCY` へ双方向追加（**重複チェックなし** → 呼出側で `getAllCatenaryConnections()` 事前照合必須）、② 両端 `BlockState` の `CatenaryHolderBlock.STYLE.isLow()` を検査し `CatenaryConnectionData(0f, isLow1 \|\| isLow2, 0d)` を生成して `CATENARY_DATA` へ格納、③ `wireSimulationState.addCatenaryConnection(InWorldNodeConnection(node0(pos1), node0(pos2)), data, false)`、④ `wireSync.handleCatenaryAdded(pos1, pos2)` で近傍クライアントへ即同期。<br>**注意:** `setDirty()` と `wireSimulationState.reloadLazyConnections()` は呼ばれないため、一括施工末尾で明示呼出しが必須。 |
| 架線スパン切断（Undo 用） | `public void removeCatenary(net.minecraft.core.BlockPos pos1, net.minecraft.core.BlockPos pos2)` | ① `CATENARY_ADJACENCY` から双方向削除、② `CATENARY_DATA.remove(new CatenaryConnection(pos1, pos2))`、③ `wireSimulationState.removeConnection(new InWorldNodeConnection(node0(pos1), node0(pos2)))`、④ `wireSync.handleCatenaryRemoved(pos1, pos2)` でクライアント同期。<br>**重要:** **アイテムを一切ドロップしない**。また `CatenaryConnection#equals` および `InWorldNodeConnection#equals` はいずれも順序非依存（無向一致・XOR ハッシュ）であることをバイトコード確認済み。 |
| ノード削除 | `public void removeNodes(net.minecraft.core.BlockPos pos)` | `NODES_BY_POS` からノード除去後、**`CATENARY_ADJACENCY.get(pos)` に残存する接続数 × `wiresPerSpool` 個の `CEEItems.COPPER_WIRE` をワールドへドロップする**。 |
| 接続一覧参照 | `public java.util.Set<com.george_vi.electroenergetics.content.railway_electrification.catenary.CatenaryConnection> getAllCatenaryConnections()` | 既存の架線スパン照合（重複接続防止・既存ホルダ連結判定）に使用 |
| 遅延接続再構築 | `WireSimulationState#reloadLazyConnections()` | `sd.setDirty()` と合わせて施工・Undo の末尾で 1 回呼ぶことで空間インデックスを即時同期 |

> **Undo 時のアイテム増殖防止ルール（最重要発見）:**  
> `SimpleElectricalDeviceBlock` は `onRemove` をオーバーライドしない一方、`sd.removeNodes(pos)` は残存 `CATENARY_ADJACENCY` に対して `CEEItems.COPPER_WIRE` をドロップする。したがって Undo トランザクションでは **必ず「① 全新規スパンの `sd.removeCatenary(a, b)` → ② 新規設置ホルダのみの `sd.removeNodes(pos)`＋`Blocks.AIR` 復元 → ③ 支持柱/腕ブロック復元 → ④ `sd.setDirty()`＋`reloadLazyConnections()`＋`FeederTopologyIndex#refresh(..., true)`」** の厳密順序で実行する。これによりワールドへの余剰ワイヤードロップを構造的に 0 件とする。

### 1.2 CEE 1.1.4 銅線・架線の最大スパン長と資材定数

`com.george_vi.electroenergetics.config.CServer` および `com.george_vi.electroenergetics.content.wire_spool.WireSpoolItem` のバイトコード解析結果：

- **`CEEConfigs.server().maxCatenaryLength`（`catenaryLength`）:** 既定 **`64` ブロック**（下限 `8`、`[in Meters]`）。
  - `WireSpoolItem#useOn` は `CatenaryHolderBlock` 同士を `CEEWireTypes.COPPER` で結線する際、`Math.sqrt(pos1.distSqr(pos2)) > CEEConfigs.server().maxCatenaryLength.get()` を超過すると拒否（`AllSoundEvents.DENY` + `InteractionResult.FAIL`）する。
  - 一般銅線の上限 `maxWireLength`（既定 `128`）とは別に、架線は **`maxCatenaryLength = 64` ブロック** がハード上限。
  - `InfrastructureSavedData#connectCatenary` 自体は距離検査を持たないため、本 Mod 側 `TrackPathTracer` で **`L_max = Math.min(configuredStraightSpan, Math.max(8, CEEConfigs.server().maxCatenaryLength.get() - 1))`**（既定直線スパン `28` ブロック、常に CEE 上限内）へ強制クランプする。
- **CEE 側アイテム／ブロック ID と消費単位:**
  - ホルダブロック／アイテム: `electroenergetics:catenary_holder`（`CEEBlocks.CATENARY_HOLDER`）
  - 銅線アイテム: `electroenergetics:copper_wire`（`CEEItems.COPPER_WIRE`）および `electroenergetics:copper_wire_spool`（`CEEItems.COPPER_WIRE_SPOOL`、1 スプール = `CEEConfigs.server().wiresPerSpool.get()` 既定 **`4`** 銅線、`CEEItems.EMPTY_SPOOL` を返却する通常仕様）
  - コンクリート柱: `electroenergetics:concrete_pole`（`ConcretePoleBlock`）

### 1.3 `CatenaryHolderBlock` の `Style`・ノード高さ・自動アーム接続（重要発見）

`CatenaryHolderBlock` / `CatenaryHolderBlockEntity` のバイトコード確認により、以下の **極めて重要な 2 点** が判明した：

1. **`getNodePosition(...)` のスタイル別 Y オフセット:**
   - `Style.STANDARD` / `Style.WEATHERED`: `(0.5, 22.0 / 16.0, 0.5) = (0.5, +1.375, 0.5)`（ブロック底面から **`+1.375 b`** 上に架線ノードが位置する！）
   - `Style.LOW` / `Style.WEATHERED_LOW`: `(0.5, 0.5 / 16.0, 0.5) = (0.5, +0.03125, 0.5)`（ブロック底面から **`+0.03125 b`**。さらに `connectCatenary` が両端いずれかの `isLow()` を検知して自動的にトンネル向け低背単線 `CatenaryConnectionData.isLow = true` へ切り替える！）
   - **高さオフセット `+5〜+7` と `SweepPantographSensor`（`panto_height_above_rail_m = 5.5`, `vertical_reach = ±2.0` → 許容帯 `[3.5, 7.5]`）の整合:**
     - もし `Style.STANDARD` を素朴に `holderY = trackY + 7` へ置くと、実際の架線ノード Y は `trackY + 8.375` となり `7.5` を超過して集電不能になる！
     - そこでストリンガーの「架線高さ `H ∈ {5, 6, 7}`」を **レール面からの目標ワイヤー高さ** として解釈し、
       - **屋外（`Style.STANDARD`）:** `holderY = round(railY + H - 1.375)` → `H=+5` で `holderY=trackY+4`（ワイヤー `+5.375`）、既定 `H=+6` で `holderY=trackY+5`（ワイヤー `+6.375`、**既存 Phase 0B/1/2 試験線と完全一致！**）、`H=+7` で `holderY=trackY+6`（ワイヤー `+7.375`、`<= 7.5` で全 3 段階が確実に集電可能）。
       - **トンネル天井直付け（`Style.LOW`）:** `holderY = round(railY + H)`（天井直下へクランプ）→ ワイヤー高さ `+5.03 / +6.03 / +7.03` となり、吊架線がトンネル天井へ突き抜けることなく全 3 段階で確実に集電可能。
2. **`CatenaryHolderBlockEntity` の柱自動認識（`getPoleWidth` / `offsets`）:**
   - ホルダと同じ Y 面で水平半径 4 ブロック以内（`BlockPos.spiralAround(ZERO, 4, EAST, SOUTH)`）に `FenceBlock`（幅 4）・`GirderBlock` / `WallBlock` / `ConcretePoleBlock`（幅 8）が存在すると、CEE 自身が水平ブラケット（支持棒）を自動描画する。
   - これにより `SINGLE_MAST` / `AUTO_TUNNEL`（屋外）で軌道中心から水平オフセット `±3〜4 b`（建築限界外）に既定建材（`minecraft:deepslate_brick_wall` 等、オフハンドにブロックがあればそれを優先）の柱を立てた際、CEE 標準のブラケット描画と美しく連動しつつ、オフハンドがフルブロック（非 `Wall`/`Fence`/`Girder`）の場合のみ上部支持アームを明示配置するハイブリッド設計が可能になる。

### 1.4 `FeederTopologyIndex` 即時再構築通知経路

- `Phase0aOrchestrator#ceeBridge()` で取得する `NeoForgeCeeCircuitBridge` に `public void forceRefreshFeederTopology(ServerLevel level)` を追加し、`CatenaryDeploymentService` の施工／Undo 完了直後に以下をメインスレッドで即時実行する（非ブロッキング）：
  1. `sd.setDirty();`
  2. `sd.wireSimulationState.reloadLazyConnections();`
  3. `feederIndex.refresh(sd, null, serverTick, true);`
  4. 稼働中編成がいれば次 tick の `AddToElectricGraphEvent` / `FinishElectricSimulationEvent` で自然に新スパンが参照される（`latency <= 1 tick`、走行中編成が存在する経路自体は後述の安全ガードで施工拒否するため競合ゼロ）。

---

## 2. Create 6.0.10 `TrackGraph` 2 点間最短経路探索と曲線中央部クリック選択

### 2.1 線路クリック位置 → `TrackGraphLocation` 解決 API

`com.simibubi.create.content.trains.graph.TrackGraphHelper` および `ITrackBlock` / `TrackBlockOutline` の `javap -p -c` 確認結果：

| クリック対象 | 取得経路 | `TrackGraphLocation` 変換シグネチャ |
|---|---|---|
| **直線・通常線路ブロック** (`TrackBlock` / `HighSpeedTrackBlock`) | `Item#useOn(UseOnContext)` で `BlockPos`・`BlockState` 取得 → `ITrackBlock#getNearestTrackAxis(BlockGetter, BlockPos, BlockState, Vec3 lookAngle)` が `Pair<Vec3, AxisDirection>` を返却 | `TrackGraphHelper.getGraphLocationAt(Level, BlockPos, Direction.AxisDirection, Vec3 axis)` → `TrackGraphLocation(TrackGraph graph, Couple<TrackNodeLocation> edge, double position)` |
| **曲線中央部** (`BezierConnection` 上の任意セグメント) | クライアント側で `TrackBlockOutline.pickCurves()` が**所持アイテム無関係に毎フレーム自動実行**され、`public static TrackBlockOutline.BezierPointSelection result`（`blockEntity()`, `loc()` [`BezierTrackPointLocation(curveTarget, segment)`], `vec()`, `angles()`, `direction()`）を更新 | `TrackGraphHelper.getBezierGraphLocationAt(Level, BlockPos bePos, Direction.AxisDirection, BezierTrackPointLocation loc)` → `TrackGraphLocation(graph, edge, position)` |
| **既存 `CatenaryHolderBlock`**（既設架線からの延長・連結用） | `useOn` で `CatenaryHolderBlock` を検知 → 直下 `4..9 b`（水平 `±1 b`）の `ITrackBlock` または最寄り `TrackEdge` を検索して `TrackGraphLocation` を解決し、`anchorHolderPos = clickedPos` として既存ホルダを再利用（新規ホルダ重複配置なし） | 上記 2 経路または `Create.RAILWAYS.sided(level).trackNetworks` の最寄りエッジ投影 |

### 2.2 Stage 1B レンチ GUI（`ClientTrackInteractionHandler`）との完全非競合

- `ClientTrackInteractionHandler#onInteractionInput(InputEvent.InteractionKeyMappingTriggered)` は **`AllItems.WRENCH.isIn(player.getMainHandItem()) && !player.isShiftKeyDown()`** のときのみ介入する。
- ストリンガー（`bullet_train:catenary_stringer`）は別アイテムであるため、`InputEvent.InteractionKeyMappingTriggered` で `player.getMainHandItem().is(ModItems.CATENARY_STRINGER.get())` かつ `TrackBlockOutline.result != null` を検知して C2S パケットを送信しても、Stage 1B のレンチ GUI 入力と **100% 競合しない**。

### 2.3 2 点間最短経路探索（Bounded Dijkstra）の設計

Create の `Navigation#search` は `Train`＋`GlobalStation` 前提のため、汎用 2 点間探索には **`TrackGraph` 上の方向付き有界 Dijkstra（`TrackPathTracer`）** を実装する（所要時間 `< 0.2 ms`）：

1. **同一グラフ・同一ディメンション検証:** 始点 `TrackGraphLocation A`・終点 `TrackGraphLocation B` が同一 `TrackGraph` に属し、全エッジ `!edge.isInterDimensional()` であることを検証。
2. **同一エッジ直接ショートカット:** `A` と `B` が同一無向エッジ（`{n1, n2}` または `{n2, n1}`）上にある場合は、直接区間 `[sA, sB]`（距離 `|sB - sA|`）を探索なしで即時返却。
3. **双方向初期シード＋有界 Dijkstra:**
   - 始点 `A` からは所属エッジの両向き（`A -> edge.node2` および `A -> edge.node1`）をそれぞれ初期コスト `distToNode` で優先度キューへ投入。
   - ノード展開時は `graph.getConnectionsFrom(curNode)` から `prevEdge.canTravelTo(nextEdge)` を満たす（折り返し／急角分岐を禁止した鉄道走行可能な）接続エッジのみを辿る。
   - **距離ハードカットオフ:** 累積距離 `g > maxAllowedDistance`（既定 `256.0 b`、設定上限 `512.0 b`）となった枝は即時枝刈りし、ノード展開数にも安全上限（例：`4096` 展開）を設けて計算量スパイクを防止。
   - 終点 `B` の所属エッジ（正逆いずれかの向き）へ到達した瞬間に `g + remainingToB` で最適解を更新し、最短経路 `List<EdgeSlice(TrackEdge, double startS, double endS)>` を復元する。

### 2.4 曲率半径 $R$ に基づく適応スパン分割＋整数グリッド検証＋カント整合

Phase 1 Step 0 で確認済み通り `BezierConnection#getRadius()` は Create 6.0.10 で常に `0.0` を返すため、`TrackEdge#getPosition(graph, t)` と `TrackEdge#getDirectionAt(t)` から局所曲率を直接算出する：

1. **局所曲率半径の算出:**
   - パス全体を弧長刻み $\Delta s = 1.0\text{ b}$ で高密度サンプリング（最大 512 点 → 計算量極小）。
   - 各サンプル点 $i$ にて前後接線ベクトル（水平射影 $\mathbf{t}_{i-1}, \mathbf{t}_{i+1}$）の偏角 $\Delta\theta_i = \arccos(\text{clamp}(\mathbf{t}_{i-1}\cdot\mathbf{t}_{i+1}, -1, 1))$ から、
     $$R_i = \frac{2\Delta s}{\Delta\theta_i} \quad (\Delta\theta_i < 10^{-4} \Rightarrow R_i = \infty)$$
2. **矢高（弦・弧偏位）制約式と `SweepPantographSensor` 余裕:**
   - `SweepPantographSensor` の既定許容幅は `panto_shoe_half_width_m = 1.25 b`（`Phase0bConfig`）。
   - ホルダ座標が整数 `BlockPos`（中心 `(x+0.5, z+0.5)`）へスナップされる際、曲線中心線との間に最大 $e_{\text{grid}} \le \frac{\sqrt{2}}{2} \approx 0.707\text{ b}$ の離散化誤差が生じる。
   - したがって純粋な弦・弧矢高の上限を **$h_{\max} = 0.35\text{ b}$**（設定可能：`stringer_max_sagitta_blocks`）とし、区間局所最小半径 $R_{\min}$ に対して適応スパン長を次式で決定する：
     $$L(R_{\min}) = \text{clamp}\!\left(\sqrt{8\,R_{\min}\,h_{\max}},\; L_{\min},\; L_{\max}\right)$$
     - $L_{\min} = 6.0\text{ b}$、$L_{\max} = \min(\text{straightSpan}, \text{maxCatenaryLength} - 1)$（既定 `28.0 b`）。
     - 代表例（$h_{\max} = 0.35\text{ b}$）：$R = 30\text{ b} \Rightarrow L \approx 9.2\text{ b}$、$R = 56\text{ b}$ (Stage 1B カント曲線) $\Rightarrow L \approx \mathbf{12.5\text{ b}}$、$R = 120\text{ b} \Rightarrow L \approx 18.3\text{ b}$、直線 $\Rightarrow 28.0\text{ b}$。
3. **スナップ後 2D/3D 弦誤差ポスト検証（自動二分法）:**
   - 連続位置 $(x, y, z)$ を整数 `BlockPos` へスナップした後、隣接ホルダ `(pos_k, pos_{k+1})` を結ぶ実際の 3D 弦と、その区間内の全曲線サンプル点との **水平距離（`dx, dz`）および垂直距離（`dy`）** を厳密検証する。
   - 水平距離が安全上限 **`0.95 b`**（`1.25 b` に対し `0.30 b` 余裕）または垂直距離が **`1.40 b`**（`2.0 b` に対し `0.60 b` 余裕、急勾配対応）を超えるスパンが 1 点でも存在する場合、そのスパンを中点で自動二分（再帰上限 3 回）し、全区間で集電瞬断 0 件を数学的に保証する。
4. **連続カント軌道（`HighSpeedTrackBlock`）との整合:**
   - `TrackEdge#getPosition(graph, t)` は常にカント前の **水平軌道中心線（$\Delta y = 0$）** を返す。
   - Stage 1B のパンタグラフ（`BogeyPantographVisual` 逆ロール水平維持＋`SweepPantographSensor` 水平台車基準座標）と完全一致するため、カント付き曲線でも追加の高さ・横オフセット補正を行わず水平中心線真上へホルダを配置する。
5. **エアセクション（`AIR_SECTION` モード）の 2 ブロック分離:**
   - パス中点付近（または終端近傍）で隣接ホルダ対 `(posA, posB)` の水平距離が **2〜3 ブロック** になるよう 2 点を連続配置し、**`(posA, posB)` 間の `connectCatenary` を意図的にスキップ** する。
   - **重要確認（Stage 3A 教訓）:** パンタグラフ集電幅が `±1.25 b`（全幅 `2.50 b`）であるため、単純な 2 ブロック未接続ギャップ（中心間距離 `2.0 b`）だと 1 基のパンタが両端ホルダへ同時接触（`contactingFeederIds.size() == 2`）し得る。既存の Phase 0B 試験線（`x=1498 | 1500`）でも `2.0 b` ギャップに対し `SweepPantographSensor` が両端同時接触を検知して 2 段階 BBM の `SWITCHING_BREAK` へ安全遷移する設計だが、**3 ブロック未接続ギャップ（中心間 `3.0 b` > `2.50 b`）** にすると幾何学的に 1 tick の自然離線（完全非同時接触）となり、かつ 1 基・2 基パンタ双方で橋絡 0 件・2 段階 BBM 成立がさらに確実になる。
   - ※ `docs/phase3b_instructions.md` §1.2 の記述「2 ブロック未接続のガルバニック分離境界」との整合について、Step 0 確認事項としてユーザーへ確認する（既定 2 ブロックギャップでも `NeoForgeCeeCircuitBridge` の 2 段階 BBM で橋絡 0 件になるため、2 ブロック既定＋設定可能にする案が最も仕様忠実）。

---

## 3. NeoForge 1.21.1 `DataComponentType`・操作体系・プレビュー・Undo 設計

### 3.1 `DataComponentType` 永続化設計（`ModDataComponents`）

CEE 1.1.4 の `CEEDataComponents` と同一の NeoForge 1.21.1 標準方式を採用する：

- レジストリ: `DeferredRegister.DataComponents DATA_COMPONENTS = DeferredRegister.createDataComponents(Registries.DATA_COMPONENT_TYPE, CreateBulletTrain.MODID)`
- コンポーネントレコード: `CatenaryStringerState`（`record`, `Codec` + `StreamCodec` 両対応、`.persistent(CODEC).networkSynchronized(STREAM_CODEC)`）：
  - `ConnectionMode connectionMode`: `NORMAL`（既定） / `AIR_SECTION`
  - `SupportMode supportMode`: `AUTO_TUNNEL`（既定） / `SINGLE_MAST` / `HOLDER_ONLY`
  - `int wireHeightOffset`: `5` / `6`（既定） / `7`
  - `Optional<AnchorSelection> startAnchor`: 始点情報（`ResourceLocation dimension`, `BlockPos anchorPos`, `Optional<BlockPos> curveTarget`, `int curveSegment`, `Optional<BlockPos> existingHolderPos`, `Vec3 hitPos`）
  - `Optional<AnchorSelection> endAnchor`: 終点情報（プレビュー待機中のみ保持、確定・キャンセル時にクリア）
- アイテム発光（`Item#isFoil`）: 始点選択中またはプレビュー待機中はエンチャント光沢を表示し、視認性を高める（`WireSpoolItem` と同パターン）。

### 3.2 操作体系と設定 GUI（`AbstractSimiScreen`）

| 操作 | 状態 | 挙動 |
|---|---|---|
| **右クリック**（直線線路 / 曲線中央部 / 既存ホルダ） | 未選択 | 始点（Start）を記録しアクションバー通知＋始点マーカー表示 |
| **右クリック**（別の線路 / 曲線 / ホルダ） | 始点のみ選択中 | サーバーで `TrackPathTracer` 実行 → 施工計画（`DeploymentPlan`）を算出し、`SyncCatenaryPreviewPayload` でクライアントへ仮プレビュー＋必要資材数 HUD を同期 |
| **右クリック**（再クリック：線路または空中） | 有効なプレビュー表示中 | **施工確定**（サバイバル資材検証＆消費 → 走行列車安全チェック → 一括施工 → Undo 記録 → 選択クリア） |
| **Shift + 右クリック** | 始点選択中 または プレビュー表示中 | **選択キャンセル**（始点・終点・プレビューをクリア） |
| **Shift + 右クリック**（空中） | 未選択（アイドル時） | **`CatenaryStringerConfigScreen`（`AbstractSimiScreen`, 日英対応）を開く**。接続モード・支持モード・架線高さ（`+5/+6/+7`）・「直前施工を Undo」ボタンを即操作可能 |

### 3.3 クライアント仮プレビュー描画（Catnip `Outliner`）

`net.createmod.catnip.outliner.Outliner.getInstance()` を `ClientTickEvent.Post` で駆動（`BlockState` 非変更、サーバー負荷 0）：

- **架線スパン線:** `Outliner.getInstance().showLine("bt_str_span_" + i, startWirePos, endWirePos).colored(0x38D9FF).lineWidth(1/16f)`
- **ホルダ位置ボックス:** `showAABB("bt_str_h_" + i, new AABB(holderPos)).colored(newlyPlaced ? 0x55FF88 : 0xFFE066)`（既存ホルダ再利用は黄色、新規配置は緑）
- **エアセクション分離境界:** ギャップ両端を赤橙（`0xFF5544`）で強調表示＋中央ギャップ破線
- **柱・支持アーム:** `showCluster("bt_str_masts", mastAndArmBlockPositions).colored(0xAAAAAA)`（`showCluster` により 256 b 施工でも 1 描画スロットで軽量レンダリング）
- **必要資材 HUD:** プレビュー有効中、`RenderGuiEvent.Post`（またはアクションバー＋小オーバーレイ）に距離・スパン数・ホルダ数・銅線数・柱ブロック数・不足資材（赤字警告）を表示。

### 3.4 新規ネットワークパケット（`ModNetworking` 追加 3 種）

1. `CatenaryStringerActionPayload`（**C2S**）:
   - アクション種別: `SELECT_TRACK_BLOCK`, `SELECT_BEZIER_POINT`, `CONFIRM_DEPLOY`, `CANCEL_SELECTION`, `UPDATE_SETTINGS`, `UNDO_LAST`
   - 曲線クリック時は `TrackBlockOutline.result` の `(bePos, curveTarget, segment, hitVec)` をサーバーへ安全伝達（サーバー側で到達距離・ディメンション・権限を再検証）。
2. `SyncCatenaryPreviewPayload`（**S2C**）:
   - `boolean active`, `boolean valid`, `String statusKey`, `double totalLength`, `List<BlockPos> newHolders`, `List<BlockPos> reusedHolders`, `List<SpanPair> spans`, `Optional<SpanPair> airSectionGap`, `List<BlockPos> supportBlocks`, 資材サマリー（必要数 vs 所持数）を送信。

### 3.5 サバイバル資材消費・走行中安全ガード・Undo トランザクション

1. **走行中列車に対する安全ガード（不変ガードレール #1）:**
   - 施工確定前・Undo 実行前に `SableTrainRegistry.all()` を走査し、`level` 内の任意の走行中列車（`speed > 0.05 b/s`）の占有 AABB または前方停止距離領域が施工計画の AABB（水平 `±16 b` 拡張）と重なる場合、施工／Undo を安全拒否する（`BlockState` 変更による Sable 物理干渉・CEE 競合を構造的にゼロ化）。
2. **トンネル天井自動検知（`AUTO_TUNNEL`）:**
   - 各ホルダ計画点について `holderY + 1 .. holderY + 3`（既定 3 ブロック上まで）に `isSolidRender` / 遮蔽ブロックがあるかを検査。
   - **天井あり:** 柱・腕を省略し、天井直下（`ceilingY - 1`、ただし `railY + 4 .. railY + 7` の許容帯内）に `CatenaryHolderBlock`（`Style.LOW`）を天井直付け配置。
   - **天井なし（屋外）:** `SINGLE_MAST` と同様に `Style.STANDARD` ホルダ＋軌道脇（左右のうち障害物が少ない側、軌道中心から水平 `3.5〜4.0 b` 外側）に柱＋必要に応じてアーム＋基礎ブロックを配置。
   - 柱建材はプレイヤーの **オフハンドアイテム** が配置可能ブロック（フルブロック／壁／フェンス／桁等、流体・タイルエンティティ・特殊線路除外）であればそれを優先使用し、未指定時は `Phase3Config` 既定建材（`minecraft:deepslate_brick_wall`、アーム既定 `minecraft:iron_bars` ※CEE の `CatenaryHolderBlockEntity` が自動ブラケット認識する `Wall`/`Fence`/`Girder`/`ConcretePole` の場合はアーム省略可能）。
3. **サバイバル資材事前検証＆一括消費:**
   - クリエイティブ時は無消費。
   - サバイバル時は **ブロックを 1 個も置く前に** インベントリ全体を走査して必要資材を検証：
     - `electroenergetics:catenary_holder` × 新規ホルダ数
     - 銅線資材: `electroenergetics:copper_wire` × (`新規スパン数 × copperWirePerSpan`、既定 1 スパンあたり `1` 本または `wiresPerSpool` — Step 0 確認事項参照) または `electroenergetics:copper_wire_spool`（1 スプール = `wiresPerSpool` 本相当として自動換算消費＋空スプール返却可）
     - 柱建材 × 新規柱ブロック数（＋アームブロック数）
   - 1 種類でも不足する場合は **配置 0 件で即時拒否** し、不足アイテムと必要数をチャット／HUD 通知する。
4. **Undo トランザクション（プレイヤー毎・直近 1 件、`CatenaryStringerManager`）:**
   - 施工時に `UndoTransaction(dimension, createdSpans, placedHolders, placedSupportsWithPrevState, consumedItems)` をサーバー側メモリへ記録（ログアウト・ディメンションアンロード時クリーンアップ）。
   - Undo 実行時：
     1. 走行中列車安全ガードチェック。
     2. 全 `createdSpans` に対して `sd.removeCatenary(a, b)` を先行実行（ドロップ 0 件）。
     3. 各 `placedHolder` について、現在ブロックが依然 `CatenaryHolderBlock` であり外部ワイヤーが追加接続されていない場合のみ `sd.removeNodes(pos)`＋元の `BlockState`（通常 `AIR`）へ復元（外部改変済みブロックは保護スキップし返却数からも除外）。
     4. 各 `placedSupport` について、現在ブロックが施工時と一致する場合のみ元の `BlockState` へ復元（外部改変済みは保護スキップ）。
     5. `sd.setDirty()`、`sd.wireSimulationState.reloadLazyConnections()`、`NeoForgeCeeCircuitBridge#forceRefreshFeederTopology(level)` を即時実行。
     6. サバイバル時、実際に撤去された分に対応する消費資材をプレイヤーインベントリへ返却（満杯時は足元ドロップ）。

---

## 4. Step 1 着手前の設計提案・確認事項

Step 1 の実装へ進む前に、以下 3 点の方針をご確認ください：

1. **サバイバル時の銅線消費単位（`electroenergetics:copper_wire` / `copper_wire_spool`）:**
   - CEE 1.1.4 では 1 スパンを手動結線すると `copper_wire_spool` 1 個（= `copper_wire` 4 本相当、`empty_spool` 1 個返却）を消費し、破壊すると `copper_wire` 4 本がドロップします。
   - ストリンガーのサバイバル消費は **「`electroenergetics:copper_wire` を 1 スパンあたり `wiresPerSpool`（既定 4 本）消費（`copper_wire_spool` 所持時は 1 スプール = 4 本分として代替消費＋`empty_spool` 返却）」** として CEE 原作の経済バランスおよび破壊ドロップ量と 1:1 整合させる案を提案します（`Phase3Config` で 1 スパンあたりの本数を調整可能にします）。
2. **`AIR_SECTION` モードのギャップ幅（2 ブロック vs 3 ブロック）:**
   - `docs/phase3b_instructions.md` §1.2 の記述どおり、既定は **2 ブロック未接続ギャップ**（`air_section_gap_blocks = 2`、Phase 0B 試験線の `x=1498|1500` と同一・2 段階 BBM で橋絡 0 件実証済み）としつつ、`config/bullet_train-phase3.toml` で `2〜4` ブロックの範囲で設定可能にする案を提案します。
3. **`AUTO_TUNNEL` 時の `CatenaryHolderBlock.STYLE` 切替と架線高さ基準:**
   - 今回の `javap` 調査で判明した `CatenaryHolderBlock#getNodePosition` の `+1.375 b`（`STANDARD`）vs `+0.03125 b`（`LOW`）の差を踏まえ、
     - 設定値 `+5〜+7` を **目標ワイヤー高さ** として解釈し、既定 `+6` で屋外は `holderY = trackY + 5`（`Style.STANDARD`、ワイヤー `+6.375`＝既存試験線完全互換）、トンネル内は天井直下へ `Style.LOW`（ワイヤー `+6.03`、吊架線天井貫通なし）を自動適用する設計を提案します。
   - これにより `+5 / +6 / +7` の全設定値で `SweepPantographSensor`（`5.5 ± 2.0 b`）から外れるリスクを完全に排除できます。
