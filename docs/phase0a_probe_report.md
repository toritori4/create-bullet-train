# Phase 0A Step 0 内部フック実地調査レポート (`docs/phase0a_probe_report.md`)

**調査対象 JAR（`libs/` 実測・`deps-lock.json` ピン留め済み）:**
- Minecraft `1.21.1` / NeoForge `21.1.268` / ModDevGradle `2.0.149` / Java `21`
- Create `6.0.10` (`libs/create-1.21.1-6.0.10 (1).jar`, SHA-256: `ef87fe5709f1ba1f5b8bb20a2925b5afb4669e178fd6d8bf10c167759eefe37a`)
- Sable `2.0.6` (`libs/sable-neoforge-1.21.1-2.0.6.jar`, SHA-256: `9c199157843bf953a47dff625fc5bb41c01a90538d35ad18e6996bbcb8a617c2`)
- `sable_rapier` `2.0.6` (`libs/dev.ryanhcode.sable.sable-sable_rapier-1.21.1-2.0.6.jar`, Sable の `META-INF/jarjar/` より抽出, SHA-256: `0f0ec5f9a0cdbff937fb36542eb568988f27e6eb7f848cb4df35ad202ced53a7`)
- Create Aeronautics Bundled / Create Simulated `1.3.3` (`libs/create-aeronautics-bundled-1.21.1-1.3.3.jar`, 内部 `META-INF/jarjar/dev.simulated_team.simulated.simulated-neoforge-1.21.1-1.3.3.jar` を同梱, SHA-256: `f430c52eedc1a20f7458c9f5b07cc212fe90869bd302c69c6dedf7b75a2a5c9f`)
- Create: Loconautics `0.1.4BETA` (`libs/loconautics-0.1.4BETA.jar`, SHA-256: `f0e9733e1fa5c95c2386ae9feadab75fc1765caf96d126f8db32f0a2c44f8e9e`)
- Create: Electro Energetics (CEE): **Phase 0A 対象外のため除外**

**調査手法:** `javap -p -c -constants -v` による各 JAR バイトコード直接逆アセンブル、および ModDevGradle 生成 `neoforge-21.1.268-sources.jar` の `MinecraftServer` / `ServerLevel` ソース照合（推測ゼロ）。

**結論サマリー:**
- **安全な物理境界フック候補を特定済み（Mixin 不要で Phase 0A 制御を実現可能）:** `NeoForge.EVENT_BUS` 上の `dev.ryanhcode.sable.neoforge.event.ForgeSablePrePhysicsTickEvent` を **`EventPriority.HIGH`（Loconautics 前ガード）＋ `EventPriority.LOW`（Loconautics 後・`Rapier3D.step` 前適用）** の二段で購読する方式。
- **サブステップ構造:** デフォルト `substepsPerTick = 2`（`SableServerConfig.SUB_LEVEL_SUBSTEPS_PER_TICK`、範囲 `1..10`）、`dt = 0.05 / substepsPerTick`。公開 API だけで `substep_idx`・`substep_count`・`dt` を正確に取得可能。
- **コライダー準備完了の直接観測 API:** **なし**（`PhysicsChunkTicketManager#physicsChunks` は `private`、`Rapier3D` にも準備照会 JNI なし）。`ChunkStatus.FULL` ＋ `DistanceManager#inBlockTickingRange`（`PhysicsChunkTicketManager.isChunkLoadedEnough`）に加えて **`ChunkStatus.FULL` 到達後 `+2 tick` を試験用推定値**として使用する。
- **Step 1/2 向け重要発見事項:** Loconautics デフォルト設定では `bearingAxleMaxSpeed = -1.0` により Create の `trainTopSpeed = 28.0 b/s` が `SableTrainDriver#capTrainSpeed` に適用されるため、75.0 b/s 試験には `loconautics-server.toml` の `bearingAxleMaxSpeed` 引き上げ（例: `100.0`）が必須。また `level.getGameTime()` は物理ステップ後・`LevelTickEvent.Post` 前にインクリメントされるため、`targetTick` 基準クロックには `MinecraftServer#getTickCount()` を採用する。

---

## 1. 単行車両（サブレベル剛体）の位置・速度・在線/脱線状態・車体世代の取得経路

### 1.1 車両レジストリとサブレベル剛体の解決経路

| 取得対象 | 完全修飾クラス名・メソッドシグネチャ | 備考 |
|---|---|---|
| 全登録車両の列挙 | `com.lycoris.loconautics.trainphysics.state.SableTrainRegistry#all() : java.util.Collection<com.lycoris.loconautics.trainphysics.SableTrain>` | 静的マップ `TRAINS` を返す |
| 車両 ID 検索 | `com.lycoris.loconautics.trainphysics.state.SableTrainRegistry#get(java.util.UUID) : com.lycoris.loconautics.trainphysics.SableTrain` | `SableTrain#id()` がキー |
| SubLevel UUID 検索 | `com.lycoris.loconautics.trainphysics.state.SableTrainRegistry#bySubLevel(java.util.UUID) : com.lycoris.loconautics.trainphysics.SableTrain` | 逆引き用 |
| 車両メタ情報・所属ディメンション | `com.lycoris.loconautics.trainphysics.SableTrain#id() : java.util.UUID`<br>`com.lycoris.loconautics.trainphysics.SableTrain#level() : net.minecraft.server.level.ServerLevel`<br>`com.lycoris.loconautics.trainphysics.SableTrain#car() : com.lycoris.loconautics.trainphysics.SableTrain$Car` | `Car` は `record(UUID subLevelId, RailCarriage carriage, List<Bogey> bogeys, Vector3dc localLead, Vector3dc localTrail)` |
| SubLevel 剛体の取得 | `dev.ryanhcode.sable.api.sublevel.SubLevelContainer#getContainer(net.minecraft.server.level.ServerLevel) : dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer`<br>`dev.ryanhcode.sable.api.sublevel.SubLevelContainer#getSubLevel(java.util.UUID) : dev.ryanhcode.sable.sublevel.SubLevel` | `car.subLevelId()` で取得し `instanceof dev.ryanhcode.sable.sublevel.ServerSubLevel` かつ `!subLevel.isRemoved()` を確認 |
| 剛体ハンドル取得 | `dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle#of(dev.ryanhcode.sable.sublevel.ServerSubLevel) : dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle`<br>`dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem#getPhysicsHandle(dev.ryanhcode.sable.sublevel.ServerSubLevel) : dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle` | Rapier3D 剛体への直接読み書きハンドル |

### 1.2 位置・姿勢・線路カーソル・速度の取得経路

- **剛体ワールド位置・姿勢・AABB（Sable 基準）:**
  - `dev.ryanhcode.sable.sublevel.SubLevel#logicalPose() : dev.ryanhcode.sable.companion.math.Pose3d`（`position() : org.joml.Vector3d`, `orientation() : org.joml.Quaterniond`）
  - `dev.ryanhcode.sable.sublevel.SubLevel#lastPose() : dev.ryanhcode.sable.companion.math.Pose3dc`
  - `dev.ryanhcode.sable.sublevel.SubLevel#boundingBox() : dev.ryanhcode.sable.companion.math.BoundingBox3dc`（Tier 1 占有チャンク算定に利用）
- **TrackGraph 線路位置・接線（Loconautics / Create 基準）:**
  - `com.lycoris.loconautics.trainphysics.SableTrain$Car#carriage() : com.lycoris.loconautics.trainphysics.rail.RailCarriage`
  - `com.lycoris.loconautics.trainphysics.rail.RailCarriage#graph() : com.simibubi.create.content.trains.graph.TrackGraph`
  - `com.lycoris.loconautics.trainphysics.rail.RailCarriage#leading() : com.simibubi.create.content.trains.entity.TravellingPoint`
  - `com.lycoris.loconautics.trainphysics.rail.RailCarriage#trailing() : com.simibubi.create.content.trains.entity.TravellingPoint`
  - `com.lycoris.loconautics.trainphysics.rail.RailCarriage#center() : org.joml.Vector3d`
  - `com.lycoris.loconautics.trainphysics.rail.RailCarriage#leadingPos() : net.minecraft.world.phys.Vec3`
  - `com.lycoris.loconautics.trainphysics.drive.SableTrainDriver#railTangent(com.lycoris.loconautics.trainphysics.SableTrain$Car) : org.joml.Vector3d`
- **剛体速度（単位に要注意）:**
  - **一次情報（Rapier3D 剛体実測、単位: blocks/s）:**
    `dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle#getLinearVelocity(org.joml.Vector3d) : org.joml.Vector3d`
    `dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle#getAngularVelocity(org.joml.Vector3d) : org.joml.Vector3d`
    （内部で `RapierPhysicsPipeline#getLinearVelocity` -> `Rapier3D#getLinearVelocity(long, int, double[])` を呼ぶ）
  - **SubLevel キャッシュ速度（単位: blocks/s）:**
    `dev.ryanhcode.sable.sublevel.ServerSubLevel#latestLinearVelocity`（`public final org.joml.Vector3d`、`SubLevelPhysicsSystem#updatePose` で `(logicalPose.pos - lastPose.pos) * 20.0` を格納）
  - **Loconautics 線路沿いスカラー速度（単位: blocks/tick）:**
    `com.lycoris.loconautics.trainphysics.SableTrain#speed() : double`（blocks/s 換算は `× 20.0`。`SableTrainDriver#readBackSpeed` で剛体速度から毎サブステップ同期される）
  - **質量データ:**
    `dev.ryanhcode.sable.sublevel.ServerSubLevel#getMassTracker() : dev.ryanhcode.sable.api.physics.mass.MassData`（`isInvalid() : boolean`, `getMass() : double`）

### 1.3 在線 / 脱線 / 常駐状態（Residency）の取得経路

- `com.lycoris.loconautics.trainphysics.SableTrain#isDerailed() : boolean`
- `com.lycoris.loconautics.trainphysics.SableTrain#isTrackless() : boolean`
- `com.lycoris.loconautics.trainphysics.SableTrain#isPhysics() : boolean`（`true` は線路拘束なしの自由物理モード）
- `com.lycoris.loconautics.trainphysics.SableTrain#hasOffTrackBogey() : boolean` / `offTrackBogeyCount() : int` / `isBogeyOffTrack(net.minecraft.core.BlockPos) : boolean`
- `com.lycoris.loconautics.trainphysics.SableTrain#residency() : com.lycoris.loconautics.trainphysics.SableTrain$Residency`（`EMBODIED` / `GHOST`）および `isGhost() : boolean`
- `com.lycoris.loconautics.trainphysics.DerailReason`（`TRACK_MISSING`, `BOGEYS_LOST`, `END_OF_TRACK`, `COUPLING_STRESS`, `OVERTURNED`, `ROLLED_OFF`, `LIFTED_OFF`, `GLUE_REFUSED`, `COLLISION`, `TELEPORT`, `COMMAND`）

> 脱線時（`isDerailed() == true` または `isTrackless() == true`）は、`SableTrainDriver#onPhysicsTick` 側で `RailGlue#releaseConstraint` が実行される。本アドオンの `TrackCursor` は仕様どおり線路へ再投影せず `derailed = true` として直前占有を保持する。

### 1.4 車体世代（`carriageGeneration`）の取得・監視経路

Loconautics には車体ライフサイクルイベントを外部リスナへ通知する公開インターフェースが存在するため、**Mixin なしで全イベントを捕捉できる**。

- **公開ライフサイクルフック:**
  - 登録 API: `com.lycoris.loconautics.trainphysics.state.CartLifecycle#register(com.lycoris.loconautics.trainphysics.state.CartStateStore...)`
  - インターフェース: `com.lycoris.loconautics.trainphysics.state.CartStateStore`
    - `void forget(com.lycoris.loconautics.trainphysics.SableTrain, java.util.UUID, com.lycoris.loconautics.trainphysics.state.CartEvent)`
    - `void retain(java.util.Set<java.util.UUID>, java.util.Set<java.util.UUID>)`
    - `java.lang.String describe(java.util.UUID, java.util.UUID)`
    - `default boolean clears(com.lycoris.loconautics.trainphysics.state.CartEvent)`（デフォルト `true`）
- **発火確認済み `com.lycoris.loconautics.trainphysics.state.CartEvent` 一覧（全 12 種）:**
  - `RELOCATED`: 再配置・再組立（`SableTrainSpawner`, `TrainTeleporter`）
  - `REERAILED`: 復線（`RerailApproach`）
  - `RESEATED_IN_PLACE`: 軌道上再着座（`SableTrainSpawner`, `TrainStructures`, `WheelColliders`）
  - `TELEPORTED` / `HANDED_OVER`: ポータル・ディメンション移動（`TrainTeleporter`）
  - `EMBODIED` / `GHOSTED`: 実体化・ゴースト化遷移（`TrainResidency`）
  - `SPLIT`: サブレベル分割（`SubLevelSplitWatcher`）
  - `MERGED`: サブレベル統合（`SubLevelMergeWatcher`）
  - `DERAILED`: 脱線（`SableTrain#setDerailed`）
  - `REMOVED`: 車両削除・解体（`SableTrainSpawner#remove`, `SubLevelMergeWatcher#dropTrain`）
  - `RESHAPED`: 車体形状・台車構成変更（`SableTrain#reshape`）
- **補完的な構造フィンガープリント照合:**
  - 毎 tick の観測および物理境界フックで `(train.id(), train.level().dimension(), car.subLevelId(), subLevel.getRuntimeId())` を照合し、変化を検知した場合も即座に `carriageGeneration` をインクリメントする。
  - 連結編成（Phase 1 以降）では `com.lycoris.loconautics.trainphysics.TrainConsist#connectedThisTick(net.minecraft.server.level.ServerLevel, java.util.UUID) : java.util.Set<java.util.UUID>` の集合変化も世代更新条件に加える。

---

## 2. 物理ステップの実行タイミング・サブステップ構造・物理境界フック候補

### 2.1 1 サーバー tick 内の正確な実行順序（バイトコード＋ソース照合済み）

`MinecraftServer#tickServer` -> `tickChildren` -> `ServerLevel#tick` における実実行順序は以下のとおり（`s = server.getTickCount()`, `g = level.getGameTime()` とする）：

```text
[1] MinecraftServer#tickServer:
      this.tickCount++                                 (s = s_prev + 1)
      EventHooks.fireServerTickPre(...)                -> ServerTickEvent.Pre
[2] MinecraftServer#tickChildren (各 ServerLevel ごと):
      EventHooks.fireLevelTickPre(serverlevel, ...)    -> LevelTickEvent.Pre (gameTime == g, tickCount == s)
[3] ServerLevel#tick(BooleanSupplier) @At("HEAD"):
      dev.ryanhcode.sable.mixin.plot.ServerLevelMixin#sable$tickPlotContainer
        └─ tickRateManager().runsNormally() == true の場合:
           ServerSubLevelContainer#tick()
             └─ SubLevelContainer#tick()
                  └─ SubLevelPhysicsSystem#tick(ServerSubLevelContainer)
                       (a) tickPunchCooldowns()
                       (b) PhysicsChunkTicketManager#update(level, container, this, pipeline, 0.05)
                       (c) 各 ServerSubLevel: updateLastPose(), BlockEntitySubLevelActor#sable$tick
                       (d) pipeline.tick()  [RapierPhysicsPipeline: LevelAccelerator#clearCache()]
                       (e) tickPipelinePhysics(container):
                             pipeline.prePhysicsTicks()  [Rapier3D.tick(sceneHandle, 0.05)]
                             for (currentSubstep = 0; currentSubstep < config.substepsPerTick; currentSubstep++) {
                                 dt = 0.05 / config.substepsPerTick;
                                 1. 各 ServerSubLevel: prePhysicsTickBegin()
                                 2. 各 ServerSubLevel: updateMergedMassData((float) getPartialPhysicsTick())
                                 3. 各 ServerSubLevel: prePhysicsTick(this, handle, dt)
                                 4. SableEventPublishPlatform#prePhysicsTick(this, dt)
                                      └─ NeoForge.EVENT_BUS.post(new ForgeSablePrePhysicsTickEvent(this, dt))
                                           ├─ [EventPriority.HIGH]   ★フック候補 A（Loconautics 前ガード）
                                           ├─ [EventPriority.NORMAL] Loconautics: SableTrainDriver#onPhysicsTick
                                           └─ [EventPriority.LOW]    ★フック候補 B（Loconautics 後・Step 前適用）
                                 5. 各 ServerSubLevel: applyQueuedForces(this, handle, dt)
                                 6. IN_PHYSICS_STEP = true;
                                    pipeline.physicsTick(dt)  [Rapier3D.step(sceneHandle, dt)]
                                    IN_PHYSICS_STEP = false;
                                 7. container.processSubLevelRemovals()
                                 8. updateAllPoses(container)  [logicalPose / latestLinearVelocity 更新]
                                 9. queuedWakeUps 実行 & clear
                                10. SableEventPublishPlatform#postPhysicsTick(this, dt)
                                      └─ NeoForge.EVENT_BUS.post(new ForgeSablePostPhysicsTickEvent(this, dt))
                                           └─ [EventPriority.NORMAL] Loconautics: SableTrainDriver#onPostPhysicsTick
                                                (RailSnap.snapToRail / WeldedBodies.carry)
                             }
                             pipeline.postPhysicsTicks()  [processCollisionEffects()]
[4] ServerLevel#tick 本体続行:
      ServerLevel#tickTime()                           ★ここで level.getGameTime() が g -> g + 1 に進む!
      blockTicks / fluidTicks / chunkSource.tick / entities ...
[5] EventHooks.fireLevelTickPost(serverlevel, ...)     -> LevelTickEvent.Post (gameTime == g + 1, tickCount == s)
      ★本アドオン メインスレッド観測・TrackCursor更新・ProtectionEnvelope評価・PhysicsCommand格納
        (obs_tick = s, targetTick = s + 1)
[6] EventHooks.fireServerTickPost(...)                 -> ServerTickEvent.Post (gameTime == g + 1, tickCount == s)
      Loconautics: SableTrainDriver#onServerTick (EventPriority.NORMAL)
        (ConsistPower.tick / TrainDerailment.check / TrainBrakes.update / TrainPropulsion.applyPropulsion /
         TrainStations / TrainSignals / TrainPropulsion.applyDynamics / StationChunkTickets.update / tickMotion)
```

### 2.2 サブステップ数と時間基準に関する重要実測事項

1. **1 ゲーム tick あたりのサブステップ数:**
   - 定義: `dev.ryanhcode.sable.SableServerConfig.SUB_LEVEL_SUBSTEPS_PER_TICK`（`defineInRange("sub_level_substeps_per_tick", 2, 1, 10)`）、`dev.ryanhcode.sable.physics.config.PhysicsConfigData#substepsPerTick`（`public int`、初期値 **`2`**）。
   - 1 サブステップ時間: `dt = 0.05 / substepsPerTick`（デフォルト **`0.025 s`**）。
   - 公開 API からの取得経路（リフレクション・Mixin 不要）:
     - `substep_count = event.getPhysicsSystem().getConfig().substepsPerTick`
     - `substep_idx = (int) Math.round(event.getPhysicsSystem().getPartialPhysicsTick() * substep_count) - 1`
       （`SubLevelPhysicsSystem#getPartialPhysicsTick()` は `(currentSubstep + 1.0) / config.substepsPerTick` を返すため、`0 .. substep_count - 1` を厳密に復元可能）
     - `dt = event.getTimeStep()`
2. **`level.getGameTime()` と `MinecraftServer#getTickCount()` のズレ（オフバイワン防止）:**
   - `ServerLevelMixin#sable$tickPlotContainer` は `ServerLevel#tick` の `@At("HEAD")`（すなわち `ServerLevel#tickTime()` の**前**）で実行される。
   - そのため、tick `T` の `LevelTickEvent.Post` と tick `T+1` の `ForgeSablePrePhysicsTickEvent` では **`level.getGameTime()` が同じ値 `g + 1` を返す**。
   - 一方 `MinecraftServer#getTickCount()` は `MinecraftServer#tickServer` 冒頭で 1 回だけインクリメントされるため、tick `T` の `LevelTickEvent.Post` は `s`、tick `T+1` の `ForgeSablePrePhysicsTickEvent` は `s + 1` を返す。
   - **方針:** `PhysicsCommand` の `targetTick` およびテレメトリの `obs_tick` / `apply_tick` には **`level.getServer().getTickCount()`** を使用し、`obs_tick = s` で生成した指令を `targetTick = s + 1` として次 tick の `apply_tick = s + 1` で厳密照合する。

### 2.3 安全な物理境界フック候補の評価

| 候補 | 差し込み点（完全修飾名） | 実行タイミング | メリット・リスク評価 | 採否 |
|---|---|---|---|---|
| **候補 1（採用・主フック）** | `dev.ryanhcode.sable.neoforge.event.ForgeSablePrePhysicsTickEvent`<br>（`NeoForge.EVENT_BUS`、`EventPriority.HIGH` ＋ `EventPriority.LOW` 二段登録） | 毎サブステップ、`ServerSubLevel#prePhysicsTick` 後かつ `Rapier3D#step(dt)` 直前（`SubLevelPhysicsSystem.IN_PHYSICS_STEP == false`） | ・**Mixin 不要**、Sable 2.0 公式 NeoForge イベント。<br>・Loconautics は `SableEventPlatformImpl#onPhysicsTick` で `EventPriority.NORMAL` 登録されるため、`HIGH` で前処理（Loconautics 駆動・制動の抑止）、`LOW` で Loconautics の `RailGlue` / `readBackSpeed` / `advanceRail` 完了後に HSR 力積を安全適用できる。<br>・`IN_PHYSICS_STEP == false` のため Rapier 再入デッドロックを回避。<br>・`event.getTimeStep()` (`dt`) と `substep_idx` が正確に取れるため、1 tick 分の力積重複適用を原理的に防げる。 | **採用（Phase 0A 標準フック）** |
| **候補 2（参考・補助）** | `dev.ryanhcode.sable.neoforge.event.ForgeSablePostPhysicsTickEvent` | 毎サブステップ、`Rapier3D#step(dt)`・`updateAllPoses` 後 | すでに `Rapier3D#step(dt)` が終わった後であり、力・制動の事前適用境界ではない。Loconautics は `RailSnap#snapToRail` を実行する。ポスト状態監視・デバッグ用途のみ。 | 不採用（力適用には不適） |
| **候補 3（予備・必要時のみ Mixin）** | `com.lycoris.loconautics.trainphysics.drive.TrainPropulsion#bodySpeedCapMps(SableTrain)` / `SableTrainDriver#driveConstraintGlued` | `SableTrainDriver#onPhysicsTick` 内部 | 駆動・制動制御自体は候補 1 で完全に達成できるため Phase 0A では Mixin 不要。将来、設定ファイル変更なしで 28 b/s 上限や `MAX_SUBSTEP_SLIDE = 2.0`（80 b/s @ 2 substeps）を突破する必要が生じた場合の拡張点として記録。 | Phase 0A 保留（設定対応で回避） |

---

## 3. Loconautics 標準の走行抵抗・制動・速度制限との干渉分析と二重計上回避方針

### 3.1 Loconautics 内部で毎サブステップ剛体へ作用する全要素（実測値）

`SableTrainDriver#onPhysicsTick` -> `lambda$onPhysicsTick$0` -> `driveConstraintGlued` / `driveConstraintPivot` のバイトコード解析により、在線中の単行車両に作用する全外力・速度拘束を特定した。

1. **速度上限クランプ（`SableTrainDriver#capTrainSpeed` / `ForceSource.SPEED_CAP`）:**
   - 毎サブステップ冒頭で `TrainPropulsion#bodySpeedCapMps(SableTrain)` を超える線路接線方向速度を `RigidBodyHandle#addLinearAndAngularVelocity` で直接切り詰める。
   - 式: `min(speedCeilingMps(), max(bearingAxleCapMps(), ConsistPower.peakTopBpt(train) * 20.0))`
     - `speedCeilingMps()`: `LoconauticsConfig.TRAIN_MAX_SPEED`（デフォルト `-1.0` -> `SAFETY_MAX_SPEED_MPS = 200.0` b/s）。
     - `bearingAxleCapMps()`: `LoconauticsConfig.BEARING_AXLE_MAX_SPEED`（デフォルト **`-1.0`** -> Create の `CTrains#trainTopSpeed` = **`28.0` b/s** にフォールバック！）。
   - **干渉と対策:** デフォルト設定のままでは 75.0 b/s 走行がサブステップ 0 で即座に **28.0 b/s** へクランプされる。Phase 0A 試験サーバー設定（`loconautics-server.toml`）で **`bearingAxleMaxSpeed = 100.0`**（>= 75.0 b/s）へ固定する必要がある。
2. **サブステップ最大スライド幅（`SableTrainDriver#MAX_SUBSTEP_SLIDE = 2.0`）:**
   - `driveConstraintGlued` は `RailCarriage` 前進量を `clamp(train.speed() * 20.0 * dt, -2.0, 2.0)` に制限する。
   - デフォルト `substepsPerTick = 2` (`dt = 0.025 s`) では `75.0 * 0.025 = 1.875 <= 2.0` のため **75.0 b/s 試験はクリップなしで通過**（上限は `80.0 b/s`）。Phase 2 以降で 80 b/s 超を扱う場合は `sub_level_substeps_per_tick >= 3`（上限 `120.0 b/s`）にする必要がある。
3. **リードバック加速クランプ（`SableTrainDriver#readBackSpeed` / `ForceSource.READBACK_CAP`）:**
   - 剛体速度から `SableTrain#speed` を読み戻す際、正方向の速度増加が `SPEED_GAIN_LIMIT * dt / 20.0`（`SPEED_GAIN_LIMIT = 12.0` b/s²）を超えると超過分を打ち消す逆力積を適用する（減速側にはかからない）。
   - **対策:** 試験コマンド等で初速 75.0 b/s を注入する際は、剛体速度だけでなく `SableTrain#setSpeed(75.0 / 20.0)` も同時設定し、`READBACK_CAP` の誤作動を防ぐ。
4. **標準駆動・サーボ制動（`SableTrainDriver#applyTangentialDrive` / `ForceSource.TRACTION`）:**
   - 実行条件: `(train.isPowered() || train.servoBrake()) && !pushesIntoBuffer(subLevelId, train)`。
   - 比例速度制御 `a = clamp(6.0 * (train.targetSpeed() * 20.0 - v_rel), -limit, +limit)`（`DRIVE_K = 6.0`、`brakeLimit` はデフォルト `DYNAMICS_BASE_DECELERATION = 3.0` b/s²、逆走手動時 `× 2.0`）により、力積 `m * a * dt` を `ForceTotal#applyLinearImpulse` -> `RigidBodyHandle#applyForcesAndReset` で適用する。
5. **標準ブレーキ / 走行抵抗（`TrainBrakes#applyResistance` / `ForceSource.BRAKE` or `ForceSource.ROLLING`）:**
   - 毎サブステップ実行。
   - スケール決定:
     - `train.isBraked() == true`: `scale = train.brakeScale()`（`ForceSource.BRAKE`、`TrainBrakes.BRAKE_DECEL = 60.0` b/s² 基準）。
     - `train.isBraked() == false`: `scale = TrainBrakes.rollingScale(train, subLevel)`（`ForceSource.ROLLING`）。
       - **`train.isPowered() || train.isDerailed() || train.isFollowing()` のとき `rollingScale` は `0.0`**。
       - それ以外は `min(1.0, DYNAMICS_ROLLING_RESISTANCE * rollingWeight / 60.0)`（デフォルト `DYNAMICS_ROLLING_RESISTANCE = 0.6` b/s²、`rollingWeight ∈ [0.25, 4.0]`）。
   - 適用式: `if (scale <= 0.0) return;`、`decel = min(60.0 * scale, |v_rel| / dt)`、力積 `J_world = -tangent * m * decel * dt * sign(v_rel)` をローカル変換し `RigidBodyHandle#applyForcesAndReset` で適用。
6. **勾配重力補償（`TrainBrakes#relieveSlopeGravity` / `ForceSource.SLOPE_RELIEF`）:**
   - 接線方向の重力成分を相殺（平坦な Phase 0A 試験線では接線重力 ≈ 0 のため不発）。
7. **Sable / Rapier3D 普遍抵抗（`DimensionPhysics.DEFAULT_UNIVERSAL_DRAG = 0.09f`）:**
   - `SubLevelPhysicsSystem#initialize()` で `Rapier3D.initialize(gx, gy, gz, universalDrag)` へ渡されるディメンション共通減衰（`DEFAULT_GRAVITY = (0, -11.0, 0)`）。全走行モード（`uncontrolled` / `vanilla_brake` / `hsr_protection`）に共通に作用するため、`0A-T1` の比較解析でベースライン減衰として扱う。

### 3.2 二重計上・サブステップ重複適用を回避する書き込み方針

Loconautics の `SableTrainDriver#onServerTick`（`ServerTickEvent.Post`）が毎 tick `TrainBrakes.update`・`TrainPropulsion.applyPropulsion` で `isPowered` / `targetSpeed` / `isBraked` / `brakeScale` を更新する一方、実際の剛体への力積適用はすべて次 tick の `ForgeSablePrePhysicsTickEvent`（`EventPriority.NORMAL`）内で行われる。

これを利用し、**`TrainPhysicsBridge` では以下の二段フック方式で二重計上と重複適用を完全に回避する：**

1. **`ForgeSablePrePhysicsTickEvent` (`EventPriority.HIGH` — Loconautics より前):**
   - `apply_tick = server.getTickCount()`, `substep_count = physicsSystem.getConfig().substepsPerTick`, `substep_idx = round(physicsSystem.getPartialPhysicsTick() * substep_count) - 1`, `dt = event.getTimeStep()` を取得。
   - スロット内の `PhysicsCommand` を照合し、`cmd_status`（`OK` / `MISS` / `EXPIRED` / `GEN_MISMATCH`）を決定。
   - 動作モード別の干渉抑止:
     - **`uncontrolled` (`0A-T1` 比較用):** Loconautics フラグを変更せず、LOW 側でも力積を適用しない（純粋な無介入ベースライン）。
     - **`vanilla_brake` (`0A-T1` 比較用):** Loconautics 標準ブレーキに委ね（例: `setPowered(false)`, `setServoBrake(false)`, `setBraked(true)`, `setBrakeScale(b_min / TrainBrakes.BRAKE_DECEL)`）、LOW 側で追加力積を適用しない。
     - **`hsr_protection`（または `cmd_status != OK` のフェイルセーフ作動時）:**
       - 駆動抑止または HSR 制動・保持制動を適用する場合、Loconautics 実行前に以下を書き込む：
         ```java
         train.setPowered(false);
         train.setServoBrake(false);
         train.setTargetSpeed(0.0);
         train.setBraked(true);
         train.setBrakeScale(0.0);
         ```
       - これにより、直後に実行される `SableTrainDriver#onPhysicsTick` 内で：
         - `RailGlue.glueBody` / `readBackSpeed` / `advanceRail` / `updateDeadEnd` は正常動作しつつ、
         - `applyTangentialDrive` は `isPowered() == false && servoBrake() == false` のため**完全スキップ**され、
         - `TrainBrakes#applyResistance` は `isBraked() == true` のため `rollingScale` を呼ばず、`brakeScale() == 0.0` で即 `return` するため**標準ブレーキ・走行抵抗ともに 0 N·s（二重計上ゼロ）**となる。
       - ※ `WheelSlip` / `TrainSyncCache` 等が `isBraked` / `brakeScale` を読むのは `ServerTickEvent.Post` であり、その直前に `TrainBrakes#update` が再計算するため副作用はない（必要に応じて LOW 側で退避・復元も可）。
2. **`ForgeSablePrePhysicsTickEvent` (`EventPriority.LOW` — Loconautics より後、`Rapier3D#step(dt)` より前):**
   - `hsr_protection` またはフェイルセーフ作動時に、`RigidBodyHandle#getLinearVelocity` と `SableTrainDriver#railTangent(car)` から線路接線方向の相対速度 `v_rel`（blocks/s）を取得。
   - `dt = event.getTimeStep()`（`0.05 / substep_count`、**絶対に固定値 `0.05` を使わない**）を用いて当該サブステップ分の力積のみを適用する：
     - **制動・フェイルセーフ時（`cmd_status != OK` または `brakeAccel > 0`）:**
       - `appliedTraction = 0.0`
       - 走行中（`|v_rel| > v_stop`）: `a_brake = Math.min(effectiveBrakeAccel, Math.abs(v_rel) / dt)`、`J_world = tangent * (-mass * a_brake * dt * Math.signum(v_rel))`
       - 停止中（`|v_rel| <= v_stop`）: 保持制動として微小残留速度を打ち消す `J_world = tangent * (-mass * v_rel)`（逆転防止）
     - **通常駆動許可時（`cmd_status == OK && allowedTraction > 0 && brakeAccel == 0`）:**
       - 許容加速度 `allowedTraction` の範囲で `J_world = tangent * (mass * a_trac * dt)` を適用（または Loconautics 駆動を使う場合は `LOW` で追加力積 0 とし二重計上を禁止）。
   - `J_local = subLevel.logicalPose().orientation().conjugate(new Quaterniond()).transform(J_world, new Vector3d())` へ変換し、`ForceTotal#applyLinearImpulse(J_local)` -> `RigidBodyHandle#applyForcesAndReset(forceTotal)` で適用。
   - 毎サブステップごとに `(obs_tick, cmd_id, cmd_gen, apply_tick, substep_idx, substep_count, cmd_status, ...)` を `Phase0aTelemetryLogger` へ出力する。

---

## 4. Sable コライダー準備完了のチャンク単位直接観測 API の有無

### 4.1 調査結果：**直接観測 API なし**

Sable `2.0.6` および `sable_rapier` `2.0.6` の全クラス・JNI 定義を調査した結果、**チャンク（またはセクション）単位で Rapier3D コライダーが構築・アップロード完了しているかを直接照会できる公開 API は存在しない**。

### 4.2 確認できた内部実装と実態

1. **チケット管理マップは非公開:**
   - `dev.ryanhcode.sable.sublevel.system.ticket.PhysicsChunkTicketManager` が `private final java.util.Map<net.minecraft.core.SectionPos, dev.ryanhcode.sable.sublevel.system.ticket.PhysicsChunkTicket> physicsChunks` を保持しているが、外部から存在確認する `public` メソッドは存在しない。
2. **遅延アップロード（水平先読みなし）:**
   - `PhysicsChunkTicketManager#update(ServerLevel, ServerSubLevelContainer, SubLevelPhysicsSystem, PhysicsPipeline, double)` は、各 `ServerSubLevel` の現在 `boundingBox()` に対し **Y 軸方向速度予測のみ**（`clamp(vy * 0.05, -20, 20)`、X/Z は `0`）を加えて `1.0` ブロック拡張した範囲のみを対象に `addTicket` を呼ぶ。
   - 未追跡の `SectionPos` に対して初めて `RapierPhysicsPipeline#handleChunkSectionAddition(LevelChunkSection, int, int, int, boolean)` が呼ばれ、4,096 ブロックを `RapierVoxelColliderBakery` でパックして同期的に JNI `dev.ryanhcode.sable.physics.impl.rapier.Rapier3D#addChunk(long, int, int, int, int[], boolean, int)` を呼ぶ。
   - 20 ticks 未占有または `!isChunkLoadedEnough` になると `expirePhysicsChunkTickets` が `handleChunkSectionRemoval` -> `Rapier3D#removeChunk` で解放する。
3. **ネイティブ層にも照会 API なし:**
   - `dev.ryanhcode.sable.physics.impl.rapier.Rapier3D` の全 native メソッドにチャンクコライダー準備完了を照会する関数は存在しない。
4. **Sable 側のチャンクロード必須条件（重要発見）:**
   - `dev.ryanhcode.sable.sublevel.system.ticket.PhysicsChunkTicketManager#isChunkLoadedEnough(net.minecraft.server.level.ServerLevel, int, int) : boolean`（`public static`）は、チャンクが SubLevel プロット領域外の場合、以下を返す：
     `level.getChunkSource().chunkMap.getDistanceManager().inBlockTickingRange(ChunkPos.asLong(cx, cz))`
   - つまり `ChunkStatus.FULL`（ボーダーレベル 33）だけでは不十分であり、**最低でも `BLOCK_TICKING`（レベル 32 以下）** に達していないチャンクへ無人の SubLevel が進入すると、Sable は `SubLevelHoldingChunkMap#moveToUnloaded(ServerSubLevel, ChunkPos)` を呼んで SubLevel をアンロードしてしまう。
   - なお、`PhysicsChunkTicketManager#addSectionIfNotTracked(ServerLevel, LevelChunkSection, SectionPos, PhysicsPipeline)` は `public` だが、20 ticks で自動失効する内部管理メソッドであるため、Phase 0A では直接呼び出さない。

### 4.3 Phase 0A におけるコライダー準備判定方針（仕様 v1.2 §4.5 A 準拠）

- **直接観測 API なし** として確定記録する。
- `SplineChunkPreloader` が連続走行可能距離 `d_ready` を算出する際の 3 条件は以下の実測条件で実装する：
  1. `ChunkStatus.FULL` 到達済み（`ServerChunkCache#getChunkNow(cx, cz) != null` 等）
  2. 必要 Ticking 状態到達済み（少なくとも `PhysicsChunkTicketManager.isChunkLoadedEnough(level, cx, cz)` == `DistanceManager#inBlockTickingRange(chunkLong)` を満たし、Tier 1 車体占有チャンクは `inEntityTickingRange` 維持）
  3. **Sable コライダー準備完了の試験用推定値:** **`ChunkStatus.FULL`（＋必要 Ticking 状態）到達後 `+2 tick`** を経過していること（Step 2 の実機試験で校正対象として記録する）。
- **Step 2 実機校正結果（2026-12-01 確定）:** 事前生成済み平坦直線試験線（2,500 ブロック）上での `0A-T2` 連続 10 回（うち無人 3 回）および `0A-T5` 予算枯渇 3 回において、`collider_ready_delay_ticks = 2`（`ChunkStatus.FULL` ＋ `PhysicsChunkTicketManager.isChunkLoadedEnough` ＋ `+2 tick`）設定で初速 75.0 b/s 走行時のコライダー未準備スタール・脱線・アンロード・許可超過がいずれも **0 件** であることを確認した。未生成チャンクを含む Phase 2〜3 試験時には再校正を行うこと。

---

## 5. Step 1 実装へ進むうえでの重要技術メモ・確認事項

1. **Loconautics 速度上限設定（必須確認）:**
   - デフォルト `bearingAxleMaxSpeed = -1.0` は Create の `trainTopSpeed = 28.0 b/s` を適用し、`SableTrainDriver#capTrainSpeed` が毎サブステップ 28.0 b/s へ強制クランプする。
   - Step 2 の Dedicated Server 試験環境（初速 `75.0 b/s`）では `world/serverconfig/loconautics-server.toml`（またはサーバー設定）で `bearingAxleMaxSpeed = 100.0`（`trainMaxSpeed = -1.0` のまま安全上限 `200.0 b/s`）を固定する必要がある。
2. **コンパイルクラスパス上の Jar-in-Jar 依存（Step 1 着手時メモ）:**
   - Gradle の `files("libs/...")` は親 JAR 内の `META-INF/jarjar/` をコンパイルクラスパスへ自動展開しない（実行時は NeoForge Jar-in-Jar が展開）。
   - Step 1 で `SubLevel#logicalPose()`（戻り値 `dev.ryanhcode.sable.companion.math.Pose3d`）、`SubLevel#boundingBox()`（`BoundingBox3dc`）、Create の `TrackEdge`（`net.createmod.catnip.data.Couple`）を直接参照する際は、親 JAR の `META-INF/jarjar/` に含まれる以下を `compileOnly` へ展開・参照する必要がある（SHA-256 は `deps-lock.json` の `bundledJarJar` に記録済み）：
     - `sable-companion-common-1.21.1-1.6.0.jar`（`sable-neoforge-1.21.1-2.0.6.jar` 内）
     - `ponder-neoforge-1.0.82+mc1.21.1.jar`（`create-1.21.1-6.0.10 (1).jar` 内）
     - 必要に応じて `dev.simulated_team.simulated.simulated-neoforge-1.21.1-1.3.3.jar`（`create-aeronautics-bundled-1.21.1-1.3.3.jar` はトップレベル `.class` 0 個の `lowcodefml` バンドル）
3. **ビルド環境の `JAVA_HOME`:**
   - 本環境の既定 `JAVA_HOME` が JDK 8 を指していたため、Gradle 9.2.1 実行時は `JAVA_HOME` を JDK 21（`C:\Program Files\Java\jdk-21`）へ指定して `./gradlew build` の成功を確認済み。
4. **ドキュメントファイル名の差異:**
   - `AGENTS.md` 記載の `docs/spec_v1.2.md` / `docs/phase0a_instructions.md` は、リポジトリ内ではそれぞれ `docs/create_bullet_train_v1_2.md` / `docs/antigravity_phase_0a.md` として配置されている。
5. **Step 2 初回実測による追補（`GhostWheelBodies` の並進慣性結合）:**
   - 公開 API `com.lycoris.loconautics.trainphysics.wheels.GhostWheelBodies#wheelBodiesOf(java.util.UUID) : java.util.List<java.util.UUID>` で取得できるゴースト車輪 SubLevel 群が、`LOCKED_AXES = [LINEAR_X, LINEAR_Y, LINEAR_Z]` の Rapier ジョイントで車体 SubLevel に剛結されている。
   - 軽量単行車両（車体質量 `17.0` に対し車輪群の合算質量 `≈ 5.2`）で車体 SubLevel のみに制動力積 `-m_car * b_min * dt` を適用すると、ジョイント拘束により並進運動量が車輪剛体へ分配され、実効減速度が `m_car / (m_car + m_wheels) ≈ 76.6%`（`6.00 -> 4.593 b/s²`）へ低下する現象を `0A-T1` 初回実測で確認した。
   - 対策: `TrainPhysicsBridge` で制動・保持力積および初期速度注入を、車体 SubLevel と `GhostWheelBodies.wheelBodiesOf(subLevel.getUniqueId())` の全剛体へ各剛体質量に応じた同一 `dv_world` で同時適用する方式へ修正し、`b_min` の厳密保証とジョイント衝撃ゼロを両立した。
