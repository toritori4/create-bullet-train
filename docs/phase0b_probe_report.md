# Phase 0B Step 0 内部フック・回路ソルバ実地調査レポート (`docs/phase0b_probe_report.md`)

**調査対象 JAR（`libs/` 実測・`deps-lock.json` ピン留め済み）:**
- Minecraft `1.21.1` / NeoForge `21.1.268` / ModDevGradle `2.0.149` / Java `21`
- **Create Electro Energetics (CEE) `1.21.1-1.1.4`**
  - ファイル: `libs/electroenergetics-1.21.1-1.1.4.jar`（`modId = electroenergetics`, `version = 1.21.1-1.1.4`）
  - サイズ: `4,774,719` bytes
  - SHA-256: `2362decf60ace66037eb2ae79f34fed57b5f152e0435164f5f91912ea837052f`
  - 同梱 Jar-in-Jar: `META-INF/jarjar/sable-companion-common-1.21.1-1.6.0.jar`（`35,444` bytes, SHA-256 `873633e35046e3761b277ff8a1ecad0d55d9a3014fa81a0b084c9aecba1f3bed` — Sable `2.0.6` 同梱版と完全一致）
- 既ロック済み基盤 Mod: Create `6.0.10`, Sable `2.0.6` (`sable_rapier` `2.0.6`), Create Aeronautics Bundled / Create Simulated `1.3.3`, Create: Loconautics `0.1.4BETA`
- ビルド検証: `JAVA_HOME=C:\Program Files\Java\jdk-21` で `.\gradlew.bat build` **成功 (`BUILD SUCCESSFUL`)**

**調査手法:** `javap -p -c -constants -v` による `libs/electroenergetics-1.21.1-1.1.4.jar` の直接逆アセンブル（推測ゼロ）。

---

## 結論サマリー

1. **非同期回路ソルバ構造:** CEE 1.1.4 は `MinecraftServerMixin` により、`tickServer` **HEAD** で単一ワーカスレッド（`CEE-Electrical-Simulator`）へ回路計算を非同期投入し、`tickServer` **TAIL** で `Future#get()` により結果を回収する。**本 Mod 自身は `Future#get()` を一切呼ばず**、公開 NeoForge イベント **`AddToElectricGraphEvent`（HEAD 注入）** と **`FinishElectricSimulationEvent`（TAIL 読取・不変スナップショット公開）** を使うことで、サーバーメインスレッドでの自前ブロック待機ゼロ（`main_thread_wait_ns ~ O(100 ns)`）かつ **1 tick 先行／`resultAgeTicks = 1`** の非同期パイプラインを構成できる。
2. **BlockState 非改変での仮想注入経路:** `AddToElectricGraphEvent#builder`（`CircuitBuilder`）へ仮想ノード **`AttachedNode(int id, String ownerID)`**、接地（`CircuitBuilder#ground(Node, double conductance)` — **単位は Siemens [S] であり Ω ではない**）、仮想負荷抵抗（`ElectricalProperties.resistor(R)`）、試験用逆送源（**Norton 電流源 `new ElectricalProperties(R_src, 0.0, +I_src)` または `ElectricalProperties.fromThevenin(R_src, V_oc)` — 理想 MNA 電圧源は禁止**）を直接注入可能。`Level#setBlock` や NBT 永続化は一切不要。
3. **トポロジ変更 vs 抵抗値更新のコスト差:** CEE 1.1.4 には tick をまたぐ行列・グラフキャッシュが存在せず、毎 tick フル再構築・再分解を行う。一方で、**同一エッジの抵抗値更新**は `WireSimulationState#reloadLazyConnections()` を発動しないが、**架線カットの作成／移動／削除（`createCut` / `relocateCut` / `removeCut`）**はメインスレッド上で全ワールドの電線リストを再走査する `reloadLazyConnections()` と、ワーカスレッド上での 3 次数 T 分岐発生（`Network#optimize` 縮約不能化）を引き起こす。
4. **Break-Before-Make（BBM）の実現方式:** CEE 1.1.4 には tick 間の削除完了コールバック API はないが、毎 tick `CircuitBuilder` が白紙再構築される性質と `FinishElectricSimulationEvent` の結果参照（`results.circuitBuilder.getNode(oldCutNode) == null`）を利用し、**給電区分切替時に明示的な 1 tick 無給電状態 `SWITCHING_BREAK`（旧カット削除＋新未接続、力行 0）を挟み、TAIL で旧接続消滅を確認した次 tick に Make する 2 段階 BBM** で異電源短絡ゼロを構造的に保証できる。
5. **CEE Issue #278 の真因特定と回避経路:** `WireSimulationState#getConnectionsInSection(long sectionPosLong, BiConsumer<InWorldNodeConnection, ConnectionEntry>)` が `SectionPos` 空間インデックスを公開している。CEE 本体 `CatenaryModule#buildCircuit` は **6 面隣接のみ探索（斜め 20 セクション欠落）** ＋ **負軸側（WEST/DOWN/NORTH）での符号反転バグ**により境界付近で架線見落としを起こす。本 Mod はスイープ AABB が交差する全 `SectionPos` を直接走査し、接触判定は現 tick 座標 `P_t` で厳密評価することで完全に回避する。
6. **既製機器のコード上定格と Phase 0B 設計への重大知見:**
   - **銅架線 (`COPPER`) の熱破断電流は約 `199.8 A`**（`3,000 V` 時は約 `600 kW`、`20,000 V` 時は約 `4.0 MW` 上限）。
   - **単体変圧器 (`TransformerDevice`) は `~25.3 kW` で発火焼損**するため HSR 試験変電所には不適。**マルチブロック変圧器 (`TransformerCoreDevice`)** は油浸＋放熱器構成で `300 kW 〜 1+ MW` 級だが、定格 `~103.6%` 超過で **爆発（`power = 4.0f`・ブロック破壊）** する。
   - **発電機 (`GeneratingDevice` / `AlternatorBrushesDevice`)** は `postTick` で `storedEnergy -= Math.abs(I * V)` を計算する上流仕様のため、試験用逆送源で回生電流を押し込むと `storedEnergy` が増加ではなく減少する点に留意が必要。

---

## 1. 回路網の別スレッド実行構造・同期方式・結果公開タイミング

### 1.1 スレッドモデルとライフサイクル（完全修飾クラス名・シグネチャ）

| 構成要素 | 完全修飾クラス名・メソッドシグネチャ | 実行スレッド | 役割 |
|---|---|---|---|
| サーバー起動・停止・tick 駆動 Mixin | `com.george_vi.electroenergetics.mixins.MinecraftServerMixin` (`net.minecraft.server.MinecraftServer` へ注入)<br>- `runServer` `@At("HEAD")` -> `SimulationTicker.runServer()`<br>- `tickServer` `@At("HEAD")` -> 各 `ServerLevel` の `sd.ticker.tick()`<br>- `tickServer` `@At("TAIL")` -> 各 `ServerLevel` の `sd.ticker.endTick()` および `sd.deviceSD.tick()`<br>- `runServer` `@At("TAIL")` -> `SimulationTicker.stopServer()` | サーバーメインスレッド | 毎 tick のソルバ投入と回収を駆動 |
| 専用ワーカスレッド | `com.george_vi.electroenergetics.simulation.util.WorkerThread`<br>(`Executors.newSingleThreadExecutor`, スレッド名 `"CEE-Electrical-Simulator"`, `daemon = true`) | 専用単一ワーカスレッド | 回路グラフ結合・DFS・縮約・行列構築・線形求解を実行 |
| レベル別ティッカー | `com.george_vi.electroenergetics.simulation.simulator.SimulationTicker`<br>- `public static void runServer()`<br>- `public static void stopServer()`<br>- `public void tick()`<br>- `public void endTick()`<br>- `public java.util.concurrent.Future<SimulationResults> future`<br>- `public com.george_vi.electroenergetics.simulation.SimulationResults lastResults`<br>- `public int microTicks` | `tick()`/`endTick()`: メインスレッド<br>`lambda$tick$1(...)`: ワーカスレッド | 1 tick あたり最大 1 回 `electricalWorkerThread.submit(Callable)` |
| グラフ注入イベント | `com.george_vi.electroenergetics.events.AddToElectricGraphEvent`<br>(`public final CircuitBuilder builder; public final ServerLevel level; public final InfrastructureSavedData sd;`) | サーバーメインスレッド（`tickServer` HEAD 内） | ワーカスレッド投入**直前**に `NeoForge.EVENT_BUS.post(...)` で発火 |
| 計算結果公開イベント | `com.george_vi.electroenergetics.events.FinishElectricSimulationEvent`<br>(`public final SimulationResults results; public final ServerLevel level; public final InfrastructureSavedData sd;`) | サーバーメインスレッド（`tickServer` TAIL 内） | `future.get()` 完了**直後**に `NeoForge.EVENT_BUS.post(...)` で発火 |
| 補助 `LevelTickEvent.Post` | `com.george_vi.electroenergetics.events.GameEvents#serverLevelTickEvent(LevelTickEvent.Post)` | サーバーメインスレッド | `sd.tick()`（Sable 動的ノード位置更新・遅延削除）、`wireSync`、`BlownFuseTracker.tick()` のみ（**ソルバ駆動ではない**） |

### 1.2 1 サーバー tick 内の正確な実行順序（Phase 0A 物理境界フックとの対応）

```text
=== Server Tick T (server.getTickCount() == T) ===
[0] MinecraftServer#tickServer @At("HEAD")  [Main Thread]
      └─ MinecraftServerMixin -> SimulationTicker#tick() (各 ServerLevel)
           (a) level.tickRateManager().isFrozen() なら早期 return
           (b) microTicks = CEEConfigs.server().simulationConfig.microTicks.get() (既定 1, 範囲 1..32)
           (c) sd.getNodes().isEmpty() && tickingDevices.isEmpty() なら早期 return
           (d) circuitBuilder = sd.wireSimulationState.createCircuitBuilder()  // 毎 tick 新規生成
           (e) 各 TickingElectricalDevice#preTick(new BridgeCollector(circuitBuilder, sd, microTicks))
           (f) NeoForge.EVENT_BUS.post(new AddToElectricGraphEvent(circuitBuilder, level, sd))
                 ├─ CEE GameEvents#addToElectricGraph: wireSimulationState.rebuild() / catenaryModule / wireElectrocutionModule
                 └─ ★ Bullet Train Phase 4B 適用点: 前 tick にキュー投入済みの circuitGen=G を注入
           (g) lazyConnections = new ArrayList<>(sd.wireSimulationState.getLazyConnections())
           (h) this.future = electricalWorkerThread.submit(lambda$tick$1)  // 即座に返却（非同期開始）

    ┌─────────────────────────────────────────────────────────────┐
    │ [Worker Thread: "CEE-Electrical-Simulator"] (並行実行)      │
    │  1. circuitBuilder.connectAll(lazyConnections)              │
    │  2. networks = circuitBuilder.dfsAndGround()  (2-pass DFS)  │
    │  3. 各連結成分 (size >= 2 かつ非単純抵抗辺あり):            │
    │       new Network(nodes, circuitBuilder, sd)                │
    │       if (optimizeGraph) network.optimize()                 │
    │       network.mapToSimNodes()                               │
    │  4. for (mt = 0; mt < microTicks; mt++):                    │
    │       MicroTickingElectricalProperties#tick(...)            │
    │       network.formMatrix()                                  │
    │       if (voltageSourcesInMatrix) LUSolver.solve(...)       │
    │       else                        CholeskySolver.solve(...) │
    │       network.getResults(...) -> voltages[], sourceAmps     │
    │       MicroTickingElectricalProperties#afterTick(...)       │
    │  5. return new SimulationResults(...)                       │
    └─────────────────────────────────────────────────────────────┘

[1] ServerTickEvent.Pre -> LevelTickEvent.Pre                      [Main Thread]
[2] ServerLevel#tick @At("HEAD"): Sable 2.0 物理サブステップ群     [Main Thread]
      └─ ForgeSablePrePhysicsTickEvent (HIGH -> Loconautics -> LOW -> Rapier3D.step)
           └─ PhysicsCommand(targetTick == T) 適用（車体＋GhostWheelBodies 同一 dv_world）
[3] Entities / BlockEntities / Create / Loconautics                [Main Thread]
[4] LevelTickEvent.Post                                            [Main Thread]
      ├─ CEE GameEvents#serverLevelTickEvent (sd.tick(), wireSync, BlownFuseTracker)
      └─ ★ Bullet Train 制御ループ:
           Step 1   : TrackCursor / 剛体観測 / パンタ位置算出
           Step 1.5 : 離線・脱線・給電区分切替検知 -> circuitGen++ & 即時失効
           Step 2   : 動的先読みローダ / 走行許可判定（Phase 0A 不変条件維持）
           Step 3/4A: AtomicReference<SolvedCircuitSnapshot>.get()（非ブロッキング読取・世代/TTL 検査）
           Step 4   : 保護優先調停 & PhysicsCommand(targetTick = T+1) 発行
           Step 5/4B: 次回 AddToElectricGraphEvent 用の所望回路指令を非ブロッキング投入

[5] ServerTickEvent.Post                                           [Main Thread]
[6] MinecraftServer#tickServer @At("TAIL")                         [Main Thread]
      └─ MinecraftServerMixin -> SimulationTicker#endTick() (各 ServerLevel)
           (a) SimulationResults results = this.future.get()       // ★ CEE 本体の同期点
           (b) TickingElectricalDevice#postTick(results) / wireLifetimeModule.finishSimulation(results)
           (c) NeoForge.EVENT_BUS.post(new FinishElectricSimulationEvent(results, level, sd))
                 └─ ★ Bullet Train 結果抽出点: スカラー値を抽出し AtomicReference へ公開 (solvedTick = T)
           (d) VoltageSync.finishSimulation(...) / this.lastResults = results
```

### 1.3 同期方式・スレッド安全性・上流の注意点

- **本 Mod の非ブロッキング性:** `AddToElectricGraphEvent`・`LevelTickEvent.Post`・`FinishElectricSimulationEvent` は**すべてサーバーメインスレッド**で直列に発火するため、本 Mod が `SimulationTicker#future.get()` に触れる必要は一切ない。スナップショット受渡しは不変レコード（`SolvedCircuitSnapshot`）の参照更新のみで完結し、ロック待ちは発生しない。
- **CEE 側の `endTick()` ブロッキング挙動（重要発見）:** ワーカスレッドが Minecraft の 1 tick 処理（`[1]`〜`[5]`）より長くかかった場合、**CEE 自身の `SimulationTicker#endTick()` 内の `this.future.get()` が `tickServer` TAIL をブロックする**。この時間は本 Mod 側からは `SimulationTicker.profiler`（`lastProfilerResults`）および `AddToElectricGraphEvent`〜`FinishElectricSimulationEvent` の経過時間・サーバー tick 時間 (`tick_ms`) で監視する必要がある。
- **`this.future` 未クリアの上流癖:** `SimulationTicker#tick()` がノード空等で早期 `return` した場合でも `this.future` が `null` に戻されない（`endTick()` でもクリアされない）。そのため `FinishElectricSimulationEvent` を受信した tick でも `results` インスタンス参照の同一性（`results != lastProcessedResults`）または送信世代タグで確認するのが安全。
- **自然なパイプライン遅延:**
  - Tick `T` の `LevelTickEvent.Post`（Phase 4B）で `circuitGen = G` をキュー投入
  - Tick `T+1` の `AddToElectricGraphEvent` で CEE グラフへ注入
  - Tick `T+1` の `FinishElectricSimulationEvent` で `SolvedCircuitSnapshot(circuitGen = G, solvedTick = T+1)` を公開
  - Tick `T+2` の `LevelTickEvent.Post`（Phase 4A）で消費 -> **`resultAgeTicks = (T+2) - (T+1) = 1` tick**（Tick `T+1` の `LevelTickEvent.Post` 時点ではまだ `G-1` しか存在しないため、世代変更時は Step 1.5 / Phase 4A で正しく保護側へ倒れる）。

---

## 2. BlockState を書き換えずに仮想ノード／仮想抵抗・試験用逆送源を注入・更新・削除する経路

### 2.1 公開 API 一覧（`BlockState` 書換えゼロ・NBT 汚染ゼロ）

| 操作 | 完全修飾クラス名・メソッドシグネチャ | 補足・注意点 |
|---|---|---|
| 仮想ノード生成 | `new com.george_vi.electroenergetics.foundation.nodes.AttachedNode(int id, java.lang.String ownerID)` | 例: `ownerID = "bullet_train:panto"`, `id = trainLocalId`。ワールド NBT へ保存されない |
| ノード明示追加 | `com.george_vi.electroenergetics.simulation.CircuitBuilder#addNode(com.george_vi.electroenergetics.foundation.nodes.Node) : com.george_vi.electroenergetics.simulation.WrappedIndexedNode` | `connect()` / `ground()` 呼び出し時にも自動登録される |
| 接地（基準電位） | `com.george_vi.electroenergetics.simulation.CircuitBuilder#ground(com.george_vi.electroenergetics.foundation.nodes.Node, double conductance)` | **⚠️ 第 2 引数は抵抗 [Ω] ではなくコンダクタンス [S = 1/R]！**（`Network#formMatrix()` で対角成分に `+= node.groundConductance` として直接加算。`GroundRodDevice` は `1.0` S = `1.0 Ω`、`CatenaryModule` は `10.0` S = `0.1 Ω` を使用） |
| 仮想負荷抵抗 | `com.george_vi.electroenergetics.simulation.electrical_properties.ElectricalProperties#resistor(double resistance) : ElectricalProperties`<br>`CircuitBuilder#connect(Node n1, Node n2, ElectricalProperties props)` | **`resistance > 0` 必須**（`0.0` を渡すと開発環境で `IllegalArgumentException("Resistance can't be zero!")`）。`connect()` は並列辺が存在する場合、コンダクタンス加算＋電流源加算で安全に合成する |
| 試験用逆送源（回生注入） | `new com.george_vi.electroenergetics.simulation.electrical_properties.ElectricalProperties(double resistance, double voltageSource, double currentSource)`<br>または `ElectricalProperties#fromThevenin(double resistance, double voltage) : ElectricalProperties` | `fromThevenin(R, V)` は `new ElectricalProperties(R, 0.0, V / R)` を返す（`voltageSource = 0`, `isForcedVoltageSource = false`）。**必ず Norton/Thévenin 形式を使うこと**（理由は §2.3） |
| 電圧・電流の読取 | `com.george_vi.electroenergetics.simulation.SimulationResults#getVoltageAt(com.george_vi.electroenergetics.foundation.nodes.Node) : double`<br>`SimulationResults#getVoltageAt(Node n1, Node n2) : double` (`V(n1) - V(n2)`)<br>`SimulationResults#getCurrentThrough(Node n1, Node n2) : double` | `FinishElectricSimulationEvent#results` から取得。`microTicks > 1` 時は平均値を返す |
| 仮想ノードの削除 | 次 tick の `AddToElectricGraphEvent` で `addNode` / `connect` / `ground` を呼ばない（および `WireSimulationState#removeCut` を呼ぶ） | `CircuitBuilder` は毎 tick 新規生成されるため、注入しなければグラフから完全に消滅する |

### 2.2 架線スパンへのパンタグラフ接続（2 つの検証済み経路）

- **経路 A（CEE 標準の中間カット方式 — `WireSimulationState`）:**
  - ハンドル取得: `WireSimulationState#createHandle(java.lang.String name) : WireSimulationState$WireCutHandle`
  - カット作成: **`WireSimulationState#createCut(WireCutHandle handle, InWorldNodeConnection connection, float point) : AttachedNode`**
    - **⚠️ 上流バグ回避:** オーバーロード `createCut(WireCutHandle, ConnectionEntry, float)` は内部ソートループで `(float) i > point`（ループ添字と正規化座標 `0..1` を誤比較）するバグがあるため**使用禁止**。必ず **`InWorldNodeConnection` 版オーバーロード**を使用すること。
  - カット移動・削除: `relocateCut(WireCutHandle, AttachedNode, float point)`, `removeCut(WireCutHandle, AttachedNode)`, `removeCutsFrom(WireCutHandle)`, `cutExists(WireCutHandle, AttachedNode)`, `invalidateHandle(WireCutHandle)`
  - 接続: `builder.connect(cutNode, busNode, ElectricalProperties.resistor(R_contact))`
  - **上流挙動メモ（`WireAssemblerModule#loadLazyConnections`）:** カット分割ループ内で `prevPoint` が `0.0f` のまま更新されないため、1 点カット `t ∈ (0, 1)` に対し両端セグメント抵抗は `R_1 = max(0.001, R_span * t)`、`R_2 = max(0.001, R_span * 1.01)` となる（実効スパン抵抗は `1.01x〜2.01x` で安全側・電圧降下大きめ）。また `createCut` / `relocateCut` / `removeCut` は毎回 `reloadLazyConnections()` を呼ぶ。
- **経路 B（`WireSimulationState` 非改変の直接端点タップ方式 — `CircuitBuilder` のみ）:**
  - `WireSimulationState` へ一切カットを作らず、`AddToElectricGraphEvent` 内で `InWorldNodeConnection#node1()` / `node2()`（架線スパン両端の `InWorldNode`）へ `builder.connect(span.node1(), busNode, ElectricalProperties.resistor(R_1))` および `builder.connect(span.node2(), busNode, ElectricalProperties.resistor(R_2))` を直接張る方式（`t` に応じた並列／分圧接触抵抗、または最寄り端点接続）。
  - `reloadLazyConnections()` を全く発動せずメインスレッド負荷が最小になる。Phase 0B の `0B-T4` ベンチマークでは「経路 A によるスパン毎カット切替（トポロジ変更）」と「固定カット／同一エッジ抵抗値更新」の差を直接計測し、必要に応じ経路 B との比較も容易に行える。

### 2.3 試験用逆送源（`regen_inject <watts>`）の極性と `sourceAmps` 制約（重大発見）

`Network#formMatrix()` のバイトコード逆アセンブルにより以下が確定した：

1. **極性:** `builder.connect(n1, n2, new ElectricalProperties(R_src, 0.0, +I_src))` のとき、RHS ベクトルに対し `rhs[n1] -= I_src`、`rhs[n2] += I_src` が加算される。すなわち **内部電流源 `+I_src` は `n1`（低電位・接地側）から `n2`（高電位・バス側）へ向かって電流を押し出し、`V(n2) - V(n1)` を上昇させる**。
2. **電流読取式（`SimulationResults#getCurrentThrough(n1, n2)`）:**
   - 辺が `isVoltageSource() == false`（抵抗または Norton 電流源）の場合：
     $$I(n_1 \to n_2) = \frac{V(n_1) - V(n_2)}{R} + I_{\text{src}}$$
     したがって `n1 = groundNode`, `n2 = busNode`, `I_src = +I_inj` とすると、
     `results.getCurrentThrough(groundNode, busNode) = I_inj - (V_bus - V_gnd) / R_src`
     となり、**架線バスへ実際に逆送・受電された正味回生電流 [A]** を `AttachedNode` 間で正確に読み取れる（受電電力 `regen_accepted_w = I_net * (V_bus - V_gnd)`）。
3. **⚠️ 理想 MNA 電圧源 (`voltageSource != 0` / `isForcedVoltageSource == true`) を禁止する 2 つの理由:**
   - **理由 1（`sourceAmps` の `InWorldNode` 限定バグ/仕様）:** `SimulationTicker#lambda$tick$1` は `sourceAmps` マップへの格納時に両端が `instanceof InWorldNode` である場合のみ記録する。そのため `AttachedNode` を含む辺に理想電圧源を使うと **`getCurrentThrough(groundNode, busNode)` が常に `0.0` を返す**。
   - **理由 2（行列特異性・ソルバ低下）:** 変電所側と理想電圧源が並列競合すると MNA 行列が特異になり得る上、`voltageSourcesInMatrix = true` となって高速な `CholeskySolver`（SPD 専用）から `LUSolver` へフォールバックする。
   - **結論:** 試験用逆送源は必ず **Norton 電流源**（`new ElectricalProperties(R_src, 0.0, +I_inj)`、例: 目標電力 `P_req` と直前スナップショット電圧 `V_prev` から `I_inj = clamp(P_req / max(V_prev, V_min), 0, I_max)`、過電圧クランプ付き高インピーダンス `R_src` または過電圧保護クランプ抵抗）として注入する。

---

## 3. トポロジ変更（接続切替）と同一エッジ抵抗値更新の再計算コスト差

### 3.1 CEE 1.1.4 におけるキャッシュ有無

- `com.george_vi.electroenergetics.simulation.circuit_graph.CircuitGraph` クラスは JAR 内に存在するが、**他クラスから一切参照されていない未使用コード**である。
- 実稼働パス（`SimulationTicker#tick` -> `lambda$tick$1`）では、**tick をまたいだ行列キャッシュ・LU/Cholesky 因子の再利用・インクリメンタル更新は一切存在しない**。毎 tick 以下の全工程が必ず実行される：
  1. `WireSimulationState#createCircuitBuilder()`（メインスレッド）
  2. `CircuitBuilder#connectAll(lazyConnections)`（ワーカスレッド）
  3. `CircuitBuilder#dfsAndGround()`（2 パス DFS、ワーカスレッド）
  4. `new Network(...)` -> `Network#optimize()`（`optimizeGraph = true` 時、直列縮約＋Y-Δ 変換）-> `mapToSimNodes()`
  5. `Network#formMatrix()` -> `CholeskySolver#solve` または `LUSolver#solve`

### 3.2 それでも生じる 2 つの明確なコスト差

| 項目 | 同一エッジの抵抗値更新のみ<br>（接続先固定、`ElectricalProperties.resistor(R)` 変更） | トポロジ変更（接続切替）<br>（`WireSimulationState` の `removeCut` + `createCut` / `relocateCut`） |
|---|---|---|
| **メインスレッド `reloadLazyConnections()`** | **発動しない**（既存の `lazyConnections` をそのままシャローコピー） | **毎回 `reloadLazy = true` が立ち、次 tick HEAD の `getLazyConnections()` 内で `WireAssemblerModule#loadLazyConnections` + `WireCrossContactModule#loadLazyConnections` が全ワールド電線を再走査** |
| **ワーカスレッド `Network#optimize()` / 行列構造** | グラフ構造不変（直列鎖の縮約数・非ゼロ構造が安定） | 架線スパン上へのカット生成・移動により次数 3 の T 分岐点が生まれ、直列縮約が止まり（条件により `starToDeltaOptimize` も発火）、疎行列サイズ・フィルインが変化 |
| **GC / 割り当て負荷** | `ElectricalProperties` 1 個の生成のみ | `AttachedNode` 生成、`CutWireEntry` リスト更新、`lazyConnections` 再構築 |

> **Phase 0B `0B-T4` ベンチマーク設計への示唆:**
> 1. 同一スパン内走行時は、カット位置を毎 tick `relocateCut` するのではなく、**スパン進入時に 1 回だけ作成（または一定距離閾値でのみ更新）** することでメインスレッドの `reloadLazyConnections()` コストを大幅に削減できる。
> 2. `0B-T4` では (a) **同一エッジ抵抗値更新のみ（固定接続・負荷抵抗変動）** と (b) **毎 tick / スパン跨ぎ接続切替（`removeCut` + `createCut` 伴うトポロジ変更）** を分離計測し、`cee_solve_ms`・`main_thread_wait_ns`・サーバー `tick_ms` への影響を定量比較する。

---

## 4. Break-Before-Make（BBM）の可否と推奨実現方式

### 4.1 CEE 1.1.4 の仕様上の性質

- **同一 tick 内のグラフ更新:** `AddToElectricGraphEvent` の時点で `CircuitBuilder` は白紙から構築されるため、1 回のイベント内で「旧接続を張らず新接続だけ張る」こと自体は単一 MNA 行列内に中間状態（旧・新同時接続）を作らない。
- **tick 間・非同期パイプラインにおける削除反映確認 API の有無:** CEE 1.1.4 には「接続削除完了コールバック」や「トランザクション ID」は存在しない。
- **ただし、計算完了後の構造検証は可能:** `FinishElectricSimulationEvent#results.circuitBuilder` が `public` フィールドとして公開されており、`results.circuitBuilder.getNode(oldCutNode) == null`（および旧カットの `wireSimulationState.cutExists(handle, oldCutNode) == false`）により、**実際に解かれた回路グラフ上に旧接続が存在しなかったこと**を確定検証できる。

### 4.2 確定設計：明示的 1 tick 無給電 `SWITCHING_BREAK` による 2 段階 BBM

異給電区分（例：`feeder_1 -> feeder_2`）間での瞬間的ブリッジ短絡を **0 件保証** し、かつ非同期遅延解の誤混入も防ぐため、Phase 0B Step 1 では以下を採用する：

```text
状態遷移: ENERGIZED(F1) ──[Step 1.5: 区分切替検知 F1 != F2]──▶ SWITCHING_BREAK(pending=F2)
                                                                     │
  [Tick T Step 1.5]                                                  │
   - circuitGen++                                                    │
   - 走行制御: energized = false, traction = 0, regen = 0            │
   - 要求キュー: DISCONNECT(remove oldCut on F1, connect NOTHING)    │
                                                                     ▼
  [Tick T+1 AddToElectricGraphEvent (Main HEAD)]
   - wireSimulationState.removeCut(handle, oldCut)
   - パンタ・負荷・逆送源を一切 connect しない（完全無給電）
  [Tick T+1 FinishElectricSimulationEvent (Main TAIL)]
   - 検証: results.circuitBuilder.getNode(oldCut) == null
           && !wireSimulationState.cutExists(handle, oldCut)
   - Break 完了フラグを確定 -> 次要求を CONNECT(F2, circuitGen++) へ遷移
                                                                     │
  [Tick T+2 AddToElectricGraphEvent (Main HEAD)]                     ▼
   - newCut = wireSimulationState.createCut(handle, spanF2, t)
   - builder.connect(newCut, busNode, R_contact) 等を注入
  [Tick T+2 FinishElectricSimulationEvent (Main TAIL)]
   - SolvedCircuitSnapshot(circuitGen, feederId=F2, solvedTick=T+2) を公開
                                                                     ▼
  [Tick T+3 LevelTickEvent.Post (Phase 4A)] ───────────────▶ ENERGIZED(F2)
```

- **特徴:**
  1. `F1` と `F2` が同一 `CircuitBuilder` に同時接続される経路が**コード構造上存在しない**（`cross_feeder_bridge_count == 0` を厳密保証）。
  2. 切替中の `2〜3 tick`（`0.10〜0.15 s`）は仕様通り無給電（`ENERGIZED = false`・力行/回生 0）で惰行し、安全保護系（Phase 0A）を一切阻害しない。
  3. 同一給電区分内の隣接スパン切替（`F1 -> F1`）でも同様に「旧カット削除と新カット作成を同 tick で置換（異電源ではないため無給電不要、ただし `circuitGen` と整合管理）」または「カット方式／直接端点タップ方式」を明確に切り分けられる。

---

## 5. `SectionPos` 単位の架線スパン空間インデックス・CEE Issue #278 回避経路・給電区分（Feeder ID）取得

### 5.1 公開空間インデックス API

- フィールド: `InfrastructureSavedData#wireSimulationState` (`com.george_vi.electroenergetics.simulation.infrastructure.WireSimulationState`)
- 内部データ構造: `Long2ObjectMap<Map<InWorldNodeConnection, ConnectionEntry>> connectionsBySection`
- **公開検索メソッド:**
  - `WireSimulationState#getConnectionsInSection(long sectionPosLong) : java.util.Map<InWorldNodeConnection, ConnectionEntry>`
  - `WireSimulationState#getConnectionsInSection(long sectionPosLong, java.util.function.BiConsumer<InWorldNodeConnection, ConnectionEntry>)`
  - `WireSimulationState#getConnectionsInSection(long sectionPosLong, java.util.function.Consumer<ConnectionEntry>)`
  - 補助全量参照（初期化・デバッグ用）: `InfrastructureSavedData#getAllCatenaryConnections() : java.util.Set<com.george_vi.electroenergetics.content.railway_electrification.catenary.CatenaryConnection>`
- **エントリ内容 (`com.george_vi.electroenergetics.simulation.infrastructure.ConnectionEntry`):**
  - `public final boolean isCatenary`（架線フィルタに使用）
  - `public final net.minecraft.world.phys.Vec3 pos1, pos2`（架線スパン両端ワールド座標）
  - `public final java.util.List<net.minecraft.world.phys.Vec3> points`（`0.5` ブロック刻みのサンプリング点列）
  - `public final net.minecraft.world.phys.AABB bb`
  - `public final WireData wireData`（架線時は `instanceof CatenaryConnectionData`、`isLow` フラグ保持）
  - `public double resistance`（スパン全体の抵抗値 [Ω]）
- **インデックス登録範囲（`WireSimulationState#addCatenaryConnection` 確認済み）:**
  - `QuadraticWireHelper.cablePoints(pos1, pos2, 0.0f, 0.5f)` の各サンプル点が属する全 `SectionPos` へ登録（`!isLow` の場合は上側吊架線 `+1.5 Y` の点も登録）。

### 5.2 CEE Issue #278 のバイトコード上の真因（`CatenaryModule#buildCircuit` オフセット 483–691）

CEE 本体のパンタグラフ検索ロジックに **2 つの明確なバグ** があることを確認した：
1. **斜め・辺・頂点セクションの完全欠落:** パンタ現在 `SectionPos` と 6 面隣接（`Direction.values()`）しか見ないため、3×3×3 近傍の残り **20 セクション（辺隣接 12 + 頂点隣接 8）** にある架線スパンを一切検出できない。
2. **負軸側（`WEST`, `DOWN`, `NORTH`: `step = -1`）の境界判定符号反転バグ:**
   - 判定式が `(((coord % 16) + 16) % 16) - 8 >= step * 6` となっている。
   - `step = +1` のときは `local >= 14`（正側境界から 2 ブロック以内）で正しく隣接検索するが、**`step = -1` のときは `local >= 2`** となり、実際に境界直近の **`local ∈ [0, 2)` では負側隣接セクションを検索しない**（逆に境界から離れた `local ∈ [2, 16)` で検索してしまう）。

### 5.3 本 Mod の回避設計（75 b/s 対応・スイープ検索＋厳密現座標接触）

1. 前 tick のパンタワールド位置 $P_{t-1}$ と現 tick のパンタワールド位置 $P_t$ を包むスイープ AABB を生成し、探索余白 $(\text{halfWidth}, \text{verticalReach}, \text{halfWidth})$ で膨張させる（75 b/s = `3.75 blocks/tick` でも見落としゼロ）。
2. AABB 内の全整数セクション座標 $(sx, sy, sz) \in [\lfloor x_{\min} \rfloor \gg 4 \dots \lfloor x_{\max} \rfloor \gg 4] \times \dots$ を走査し、`wireSimulationState.getConnectionsInSection(SectionPos.asLong(sx, sy, sz), ...)` で `entry.isCatenary == true` のスパン候補を重複排除収集する（6 面限定も負軸符号バグも完全に排除）。
3. **厳密な現在接触判定（Spec v1.2 §3.2 準拠）:** 候補スパンの線分 `(entry.pos1, entry.pos2)` と **現 tick のパンタ位置 $P_t$** との最近接点パラメータ $t \in [0, 1]$・水平距離・垂直距離（および `entry.pos1`/`pos2` が属する `InWorldNode` のロード状態）を評価する。前 tick に通過済みの架線を次 tick へ持ち越さず、離線時は即座に `Step 1.5` で失効させる。

### 5.4 給電区分（Feeder ID）の導出経路

CEE 1.1.4 には「給電区分 ID / Feeder ID」の組込みフィールドは存在しない。以下の決定論的アルゴリズムで取得する：

- `FinishElectricSimulationEvent#results.circuitBuilder.allNodes()`（または `InfrastructureSavedData` の実電線接続グラフ）から、**本 Mod の仮想 `AttachedNode` を除外し、かつ `WrappedIndexedNode#invisibleAdjacency`（変圧器磁気結合）を辿らずに `WrappedIndexedNode#adjacency`（ガルバニック導通辺）のみで連結成分分解（BFS/DFS）** を行う。
- 各ガルバニック連結成分に属する `InWorldNode` 群の最小 `BlockPos#asLong()`（および node `id`）を正規代表キーとして決定論的な `feederId`（例: `long` ハッシュまたは最小 `InWorldNode` の座標文字列）を割り当てる。
- 物理的にエアセクション（無接続ギャップ）や開放開閉器、または別変圧器二次巻線で分離された 2 区間は**確実に異なる `feederId`** となる。
- 計算結果のキャッシュは `FinishElectricSimulationEvent`（トポロジ変更検知時または定期リフレッシュ）で更新し、`LevelTickEvent.Post` での参照を $O(1)$ に保つ。

---

## 6. 既製 `Alternator` / `Transformer` / `ElectricMotor` / `Catenary` 電線のコード上定格値

すべて `libs/electroenergetics-1.21.1-1.1.4.jar` の Config クラス（`com.george_vi.electroenergetics.config.*`）および各 Device / Module クラスのバイトコード定数から直接抽出した値である。

### 6.1 サーバー設定デフォルト値一覧

| 設定クラス | キー | デフォルト値（範囲） | 単位・意味 |
|---|---|---|---|
| `CSimulation` | `optimizeGraph` | `true` | 直列・Y-Δ 縮約の有効化 |
| `CSimulation` | `microTicks` | `1` (`1..32`) | 1 ゲーム tick あたりの回路サブステップ数 |
| `CResistances` | `wireResistance` | `0.005` | 銅線・標準線・二重被覆・重絶縁・架線の抵抗 [Ω/m] |
| `CResistances` | `electrumWireResistance` | `0.005` | エレクトラム線 [Ω/m] |
| `CResistances` | `ironWireResistance` | `0.01` | 鉄線 [Ω/m] |
| `CResistances` | `ironRailResistance` | `0.003` | 鉄レール [Ω/m] |
| `CResistances` | `motorResistance` | `30.0` | `ElectricMotorDevice` 基準抵抗 [Ω] |
| `CResistances` | `electricTrainAccelerationPowerConsumption` | `40000.0` | CEE 既製電車の加速消費電力 [W] |
| `CResistances` | `electricTrainCruisePowerConsumption` | `20000.0` | CEE 既製電車の巡航消費電力 [W] |
| `CVoltages` | `motorMinVoltage` | `80.0` | 電動機最低動作電圧 [V] |
| `CVoltages` | `trainMinVoltage` / `trainMaxVoltage` | `1900.0` / `5000.0` | CEE 既製電車の動作電圧帯 [V] |
| `CVoltages` | `wireMaxVoltage` / `heavilyInsulatedWireMaxVoltage` | `1500.0` / `20000.0` | 標準絶縁／重絶縁電線の耐電圧 [V] |
| `CRotor` | `rotorStressMultiplier` | `1.0` | 応力係数 [SU/W] |
| `CRotor` | `rotorPowerMultiplier` | `48.0` | 発電機出力係数 [W / (magnet·RPM)] |
| `CRotor` | `rotorFullLoadCurrent` | `100.0` | 発電機定格全負荷電流 [A] |
| `CServer` | `maxWireLength` / `maxCatenaryLength` | `128` / `64` | 一般電線／架線の最大スパン長 [m] |
| `CServer` | `maxHeavilyInsulatedWireLength` / `maxBusWireLength` | `32` / `8` | 重絶縁線／バスバー最大長 [m] |
| `CServer` | `maxFuseAmperage` | `500.0` | ヒューズ最大定格 [A] |
| `CServer` | `wiresBreak` / `componentDamage` | `true` / `true` | 過熱断線・機器焼損/爆発の有効化 |
| `CServer` | `converterMaxPowerKw` / `wattFeTConversionRate` | `100.0` / `34.0` | FE コンバータ最大出力 [kW]・換算率 [W/(FE/t)] |
| `CRatings` | `variacMaxPower` / `potentiometerMaxPower` / `resistorMaxPower` | `20000.0` / `1300.0` / `1300.0` | 可変単巻変圧器・可変抵抗器・固定抵抗器定格 [W] |

### 6.2 `Catenary` および各種電線の抵抗・熱破断定格（`CEEWireTypes`, `WireLifetimeModule`）

`WireLifetimeModule#finishSimulation` の熱更新式（1 tick あたり）:
$$I_{\text{eff}} = \min(|I_{\text{wire}}|, 1000), \quad T_{\text{next}} = \max\!\left(0,\; T - 33.3 + \frac{I_{\text{eff}}}{1 + T / 1000}\right)$$
平衡温度 $T_{\text{eq}} = 1000\,(I / 33.3 - 1)$ より、**連続通電時の破断限界電流は $I_{\text{break}} = 33.3 \times (1 + T_{\max} / 1000)$**（発煙開始は $0.85\,T_{\max}$）となる：

| 電線種 (`CEEWireTypes`) | 抵抗 [Ω/m] | 耐電圧 [V] | `maxTemp` | 連続発煙電流 [A] | **連続破断電流 [A]** | 過負荷時挙動 |
|---|---:|---:|---:|---:|---:|---|
| **`COPPER`（架線 `Catenary` 含む）** | `0.005` | 裸線（制限なし） | `5000.0` | `174.8 A` | **`199.8 A`** | **断線・消滅**（`wiresBreak = true` 時） |
| `STANDARD` | `0.005` | `1,500 V` | `3540.0` | `133.5 A` | `151.2 A` | 被覆焼失 -> `COPPER` へ変化 |
| `HEAVILY_INSULATED` | `0.005` | `20,000 V` | `5000.0` | `174.8 A` | `199.8 A` | 被覆焼失 -> `COPPER` へ変化 |
| `ELECTRUM` | `0.005` | 裸線 | `3540.0` | `133.5 A` | `151.2 A` | 断線・消滅 |
| `IRON` | `0.010` | 裸線 | `6000.0` | `203.1 A` | `233.1 A` | 断線・消滅 |
| `IRON_BUS` | `0.010` | 裸線 | `10000.0` | `316.4 A` | `366.3 A` | 断線・消滅 |
| `IRON_RAIL` | `0.003` | 裸線 | `15000.0` | `457.9 A` | `532.8 A` | 断線・消滅 |
| `CREATIVE` | `1e-5` | 制限なし | `1e11` | — | 事実上無制限 | 破損なし |

- **架線送電能力の算出:**
  - `3,000 V` 給電時: 連続上限 `3,000 V × 199.8 A ≈ 599.4 kW`（安全域 `170 A` で約 `510 kW`）。`1,000 m` 片端給電時の往復抵抗は `0.005 × 1000 = 5.0 Ω`（`100 A` で `500 V` 降下）。
  - `20,000 V` 給電時: 連続上限 `20,000 V × 199.8 A ≈ 3.996 MW`（`100 A` で `2.0 MW`、1 km 電圧降下はわずか `500 V = 2.5%`）。

### 6.3 発電機（`AlternatorBrushesBlockEntity` / `AlternatorRotorBlockEntity` / `AlternatorBrushesDevice` / `GeneratingDevice`）

- **構成上限:** ブラシ 1 基あたり直結ロータ最大 **`16` 個**、各ロータ周囲にステータ最大 **`4` 個**（各ステータ磁石 `3` 個 -> 1 ロータ最大 **`12` 磁石**）。単相 (`AlternatorBrushesDevice`)・三相 (`ThreePhaseAlternatorBrushesDevice`) とも同一の `AlternatorBrushesBlockEntity` を共有。
- **発電出力・無負荷電圧・応力:**
  - 出力: $P = \sum_i (\text{magnets}_i \cdot |\text{RPM}_i|) \times 48.0\;\text{[W]}$
    - 1 ロータ（12 磁石）@ 256 RPM = **`147,456 W` (`147.5 kW`)**
    - 16 ロータ（最大構成）@ 256 RPM = **`2,359,296 W` (`2.36 MW`)**
  - 無負荷電圧: $V_{\text{oc}} = P / \text{rotorFullLoadCurrent} = P / 100.0\;\text{[V]}$
    - 1 ロータ @ 256 RPM = **`1,474.6 V`**
    - 16 ロータ @ 256 RPM = **`23,593.0 V`**
  - 応力消費: 1 ロータあたり $(\text{magnets} + 0.125) \times 48.0 \times \text{rotorStressMultiplier}$ SU/RPM（12 磁石で `582 SU/RPM`、256 RPM 時に `148,992 SU`）。
- **電気的等価モデル（`GeneratingDevice` -> `BridgeCollector.Builder#energyLimitedSource`）:**
  - 内部蓄積エネルギー `storedEnergy` を `[0, 10 * P]` で管理し、Thévenin 内部抵抗 $R_{\text{int}} = V_{\text{oc}}^2 / (4 \cdot \text{storedEnergy})$ を生成。
  - **⚠️ 重大な上流挙動（回生試験 `0B-T5` 向け）:** `GeneratingDevice#postTick` は `storedEnergy -= Math.abs(I * V)` を実行する。そのため、**発電機側へ逆送電流を押し込んでも `storedEnergy` は回復せず逆に減算される**（ただし電源インピーダンスと並列負荷が電流を吸収して架線電圧を押し上げる挙動自体は観測可能）。

### 6.4 変圧器（`TransformerDevice` / `TransformerBlockEntity` / `TransformerCoreDevice` / `TransformerBehaviour` / `TransformerElectricalProperties`）

両種とも内部磁気結合に `TransformerElectricalProperties` を使用し、巻線直列抵抗は **一次側 `0.1 Ω`・二次側 `0.1 Ω` 固定**（二次側換算等価直列抵抗 $R_{\text{eq,sec}} = 0.1\,N^2 + 0.1\;\Omega$、励磁シャント `1e8 Ω`）。

| 機種 | 変圧比範囲 | 連続電力定格・熱モデル | 過負荷時挙動（`componentDamage = true`） | Phase 0B 適性 |
|---|---|---|---|---|
| **単体変圧器**<br>(`TransformerDevice` / `TransformerBlockEntity`) | 42 組の固定比配列 (`ratios[]`: `9:10`..`1:50`) とその逆数＋`1:1` の計 **85 段階 (`1:50`〜`50:1`)** | `temp = updateTemp(temp, min(70000, |P|) / 10)`<br>発煙: `temp > 62,000` (**`~20.7 kW`**)<br>焼損: `temp > 76,000` (**`~25.3 kW`**) | **ブロックが炎 (`Blocks.FIRE`) へ変化して焼失** | **❌ 不可**（HSR 負荷で即焼損） |
| **マルチブロック変圧器**<br>(`TransformerCoreDevice` / `TransformerBehaviour`) | 一次・二次とも巻数 `1..100`（実質 **`1:100`〜`100:1`**） | 放熱容量 $P_{\text{diss}} = (1 + \sum \frac{1}{\sqrt{d}}) \cdot f_{\text{oil}} \cdot 60{,}000\;\text{W}$<br>（`f_oil`: 乾式 `0.49` / 片側油 `0.70` / 両側油浸 `1.0`、距離 $\le 4$ ブロック内の放熱ブロック・油を DFS 集計）<br>- 乾式単体: `29.4 kW`<br>- 油浸単体: `60.0 kW`<br>- 油浸＋放熱器タンク: **`300 kW 〜 1+ MW`**<br>発煙: `temp > 26,000` (`~86.9%` of $P_{\text{diss}}$)<br>爆発: `temp > 31,000` (`~103.6%` of $P_{\text{diss}}$) | **爆発（`power = 4.0f`・周辺ブロック破壊＋炎上）** | **✅ 必須**（油浸＋十分な放熱器を併設すること） |

### 6.5 電動機（`ElectricMotorDevice` / `ElectricMotorBlockEntity`）

- **動作最低電圧:** `motorMinVoltage = 80.0 V`（`CVoltages`）
- **動的等価抵抗:** 基準抵抗 $R_m = 30.0\;\Omega$（`CResistances`）、負荷率 $\ell = \text{clamp}(\text{load}, 0.05, 1.0)$ に対し
  $$R_{\text{eff}} = 0.8 \cdot \min\!\left(6\,R_m,\; \frac{R_m}{\ell}\right) \in [24.0\;\Omega\;\text{(全負荷)},\; 144.0\;\Omega\;\text{(無負荷)}]$$
- **出力応力容量:** $\text{SU} = (V^2 / 30.0) \times \text{motorStressMultiplier}$、最高速度 `±256 RPM`。Create Simulated (`simulated`) 導入時は速度変更閾値 `speedChangeThreshold = 1` tick（未導入時は `12` tick）。

---

## 7. Step 1 設計への反映事項・独立レビュー持ち越し条件・懸念点

### 7.1 独立レビュー持ち越し 5 要件の Step 1 組み込み方針

| # | 独立レビュー持ち越し要件 | Phase 0B Step 1 での具体的実装方針 |
|---|---|---|
| 1 | **初回条件の固定** | 初回 CEE 統合試験（`0B-T1`〜`0B-T5`）は **`75.0 b/s`・`2 substeps` (`dt = 0.025 s`)・`+2 tick` 推定値・Phase 0A 停止設定そのまま**に固定し、速度上限変更・サブステップ変更を同時に行わない。 |
| 2 | **ブレーキ寄与と実効減速度の分離記録** | Phase 0B CSV に `applied_brake`（ブレーキ単体減速度寄与 [b/s²]）、`universal_drag_est`（Sable 普遍抵抗 `0.09 * v` [b/s²]）、`realized_decel`（実測減速度 $-\Delta v / \Delta t$ [b/s²]）を分離出力し、`b_min = 6.0` を無条件保証値とみなさない。 |
| 3 | **ロードチャンク数の内訳分離** | `effective_loaded_chunks` に加え、`baseline_loaded_chunks`（HSR なし基準）、`hsr_delta_chunks`（HSR 起因増分）、`tier1_loaded_chunks`、`tier2_loaded_chunks` を分離記録する。 |
| 4 | **駆動予算の分離計測** | Phase 0A の車体＋`GhostWheelBodies` 同一 `dv_world` 適用機構をそのまま再利用し、75 b/s 時の普遍抵抗相当（`0.09 × 75 ≈ 6.75 b/s²`）を出発点として、**(a) 定速 75 b/s 維持に必要な推力・消費電力** と **(b) 0→75 b/s 加速時の加速余力・ピーク電力** を別モード／別区間で計測する。 |
| 5 | **段階的試験順序の厳守** | 最初に **単行・パンタ 1 基・給電区間 1 つ** で『75 b/s 巡航中の離線（`0B-T1`）→ 遅延旧世代解の破棄（`0B-T2`）→ 走行許可延伸停止による安全停止』を通し、その次に **2 給電区間（`0B-T3`: `SWITCHING_BREAK` による旧接続削除反映確認＆切替中無給電）**、さらに **`0B-T4`（負荷計測）**・**`0B-T5`（回生逆送・電圧上昇・変電所容量測定）** へ進む。 |

*(付記)* Phase 0A 検証レポートで記録済みの軽微課題（`permitFrozen = true` かつ非失速時の微速惰行 `v = 0.67 b/s`）も、Step 1 の保護ブレーキ調停確認時に影響範囲を明示的に検証する。

### 7.2 Step 1 着手前に確認・合意しておくべき懸念点

1. **CEE 本体の `endTick()` 内 `future.get()` によるメインスレッド待機:**
   - 本 Mod 自身は一切 `future.get()` を呼ばないが、CEE 1.1.4 本体が `tickServer` TAIL で必ず `future.get()` を呼ぶ構造である。
   - **対策:** Step 1 の計測ログでは、(a) 本 Mod 側の `main_thread_wait_ns`（`AtomicReference` 読取のみ、目標 `< 0.1 ms`）と、(b) CEE ワーカ計算時間 `cee_solve_ms`（`SimulationTicker.profiler` 実測）＋サーバー全体 `tick_ms` を分けて記録し、CEE 側 `endTick()` の同期待ちが `tick_ms` を圧迫していないかを `0B-T4` で直接可視化する。
2. **試験変電所の設計（変圧器種別と母線電圧の選定）:**
   - 単体 `TransformerDevice` は `~25.3 kW` で炎上焼失するため、Phase 0B の変電所には必ず **油浸＋放熱器付きマルチブロック変圧器 (`TransformerCoreDevice`)** または **高出力 `AlternatorBrushes` 直結給電** を使う必要がある。
   - また銅架線の連続熱破断電流が **`199.8 A`** であるため、もし 75 b/s 駆動（普遍抵抗 `6.75 b/s²` × 実車質量）＋加速ピーク電力が `500 kW` を超える場合、**`3,000 V` 給電では架線熱破断限界に到達する**。`0B-T5` で実車質量と定速/加速電力を計測する際、初期母線電圧を `3,000 V` 基準とするか、あるいは最初から `15,000〜20,000 V` 級（最大 `4.0 MW`）も比較するかが設計上の分岐点となる。
3. **回生逆送試験（`0B-T5`）での `GeneratingDevice` 挙動:**
   - `GeneratingDevice#postTick` が `storedEnergy -= Math.abs(I * V)` を計算するため、発電機へ連続的に大電力逆送すると発電機の `storedEnergy` が減衰して内部抵抗が変動する可能性がある。
   - **対策:** `0B-T5` の試験回路に「変電所＋一定負荷（または並列ダミー抵抗／別消費側）」を置くケースと「変電所単独（無負荷）」ケースを分け、過電圧発生（`wire_voltage_v > V_max`）・`regen_accepted_w` 低下・回生カット（発電/空気ブレーキ切替）を正確に観測できる構成にする。
4. **架線カット方式（経路 A）の `reloadLazyConnections()` コストと `prevPoint` 上流癖:**
   - `WireSimulationState#createCut` / `removeCut` / `relocateCut` は毎回メインスレッドで `reloadLazyConnections()` を発動する。スパン進入時の 1 回だけカットを生成する（同一スパン内では毎 tick `relocateCut` しない）運用により負荷を抑えられるが、大規模架線網で `tick_ms` が悪化する場合は経路 B（`CircuitBuilder` 直接端点タップ）へ切り替えられるよう抽象化（`CeeCircuitBridge`）しておくのが望ましい。
