# Phase 3 Stage 3A Empirical Probe Report (`bullet_train`)

- **Date:** 2026-12-15
- **Scope:** Phase 3 Stage 3A Step 0 (Empirical Investigation & Pre-Implementation Design Lock — no runtime implementation changes yet)
- **Inspected Artifacts:**
  - `libs/loconautics-0.1.4BETA.jar` (`SubLevelBlocks`, `SableTrainDriver`, `ConsistPower`, `ConsistFollow`, `TrainPropulsion`)
  - `libs/sable-neoforge-1.21.1-2.0.6.jar` & `libs/sable-companion-common-1.21.1-1.6.0.jar` (`SubLevel`, `ClientSubLevel`, `SubLevelAccess`, `Pose3dc`, `LevelPlot`)
  - Workspace sources: `BogeyPantographBlock`, `BogeyPantographVisual`, `BogeyPantographRenderer`, `ModBlocks`, `Phase1Config`, `TrainConsistSnapshot`, `HvBusCoupler`, `NeoForgeCeeCircuitBridge`, `SweepPantographSensor`, `TrainPhysicsBridge`, `Phase0aOrchestrator`, `SyncCarriageVisualPayload`, `ClientVvvfSoundManager`, `VvvfLayerSoundInstance`, `VvvfSoundState`
  - Workspace server config: `run/config/loconautics-server.toml`

---

## 1. Existing Pantograph Implementation & Migration to Physical Block Auto-Detection

### 1.1 Current State (Verified from Source)
- **Block / BE / Visual:**
  - `ModBlocks.BOGEY_PANTOGRAPH` (`bullet_train:bogey_pantograph`) -> `com.example.bullettrain.rollingstock.BogeyPantographBlock` (`HorizontalDirectionalBlock implements EntityBlock`, `RenderShape.ENTITYBLOCK_ANIMATED`, zero `BlockState` writes during motion).
  - `BogeyPantographBlockEntity` (zero-ticking BE).
  - `BogeyPantographVisual` (`Flywheel SimpleDynamicVisual`) applies exact local counter-roll `q_counter = q_base^-1 * q_roll^-1 * q_base` + lateral roof shift `-3.2 * sin(totalRollRad)` + inner-rail lift compensation so the collector pan remains horizontal and centered on the catenary wire even while the carbody tilts. Fallback `BogeyPantographRenderer` (`SafeBlockEntityRenderer`) handles Flywheel-disabled clients.
- **Hardcoded Pantograph Placement (To Be Replaced):**
  - `TrainConsistSnapshot#buildConsistSnapshot` (`TrainConsistSnapshot.java:210`) currently assigns pantographs via `Phase1Config.resolvePantographCarIndices(carCount)` reading `pantograph_car_numbers = "2,5"`, completely ignoring whether a physical pantograph block is actually mounted on the car.
  - `SweepPantographSensor#computePantographWorldPos` (`SweepPantographSensor.java:225`) computes the horizontal bogey-midpoint + `pantoHeightAboveRailM` (strictly immune to visual roll per Spec v1.2 §4.3).

### 1.2 Verified Loconautics `SubLevelBlocks` Detection API
Inspected `com.lycoris.loconautics.common.sable.SubLevelBlocks` in `libs/loconautics-0.1.4BETA.jar`:
```java
public final class com.lycoris.loconautics.common.sable.SubLevelBlocks {
  private static final Map<SubLevel, SubLevelBlocks$Cached> CACHE;
  public static List<BlockEntity> blockEntities(SubLevel);
  public static <T extends BlockEntity> T find(SubLevel, Class<T>);
  public static <T extends BlockEntity> List<T> findAll(SubLevel, Class<T>);
  public static boolean hasBlock(SubLevel, Class<? extends Block>);
  public static void forEachBlock(SubLevel, SubLevelBlocks$BlockVisitor);
}
```
- `SubLevelBlocks.findAll(SubLevel, Class<T>)` reads an internal per-`SubLevel` cached `BlockEntity` list (invalidated automatically when any BE is removed via `noneRemoved(...)`), providing **O(1) cached detection** with zero chunk/block iteration during motion — already proven in production by `TrainComputerMonitor.java:153`.

### 1.3 Proposed Stage 3A Block & Logical HV Bus Distribution Architecture
1. **New `bullet_train:traction_motor` (`TractionMotorBlock` + zero-tick `TractionMotorBlockEntity`):**
   - `1×1×1` full cube (fits both `3×3` and `5×5` carriage cross-sections, underfloor or equipment bay).
   - Zero-tick `BlockEntity` enables O(1) `SubLevelBlocks.findAll(sub, TractionMotorBlockEntity.class)` discovery and exact local-coordinate centroid extraction (`motorLocalOffset`).
2. **Canonical `bullet_train:pantograph` + Seamless Legacy Unification:**
   - Extract shared zero-tick base class `PantographBlockEntity` (with `BogeyPantographBlockEntity extends PantographBlockEntity`), and register canonical `bullet_train:pantograph` (`PantographBlock`) reusing `BogeyPantographVisual` + `BogeyPantographRenderer` (preserving counter-roll & horizontal alignment).
   - A single `SubLevelBlocks.findAll(sub, PantographBlockEntity.class)` call detects **both** new `bullet_train:pantograph` and legacy `bullet_train:bogey_pantograph` without breaking existing saved worlds.
3. **Topology-Change Cached Scan in `TrainConsistSnapshot`:**
   - Cache per-car equipment `(motorCount, pantographCount, motorLocalOffset, pantoLocalOffset)` keyed by `(subLevelId, SubLevelBlocks.blockEntities(sub).size(), consistTopologyFingerprint)` so **0 full scans occur during motion**, while stationary edits (adding/removing motors or pantographs) refresh immediately.
   - Local offset convention verified from `SableTrainDriver#pivotLocalAnchor` (`libs/loconautics-0.1.4BETA.jar`) and `LevelPlot#getCenterBlock()` (`libs/sable-neoforge-1.21.1-2.0.6.jar`):
     $$\Delta\mathbf{p}_{\text{local}} = \left(\frac{1}{N}\sum_{i=1}^{N} (bp_{i,x} + 0.5) - c_x,\;\; \frac{1}{N}\sum_{i=1}^{N} (bp_{i,y} + 0.5) - c_y,\;\; \frac{1}{N}\sum_{i=1}^{N} (bp_{i,z} + 0.5) - c_z\right)$$
     where `c = sub.getPlot().getCenterBlock()`.
   - Add `PropulsionMode` enum (`NON_ELECTRIFIED`, `ELECTRIFIED_EMU`) directly to `TrainConsistSnapshot`:
     - `totalTractionMotors == 0` -> `PropulsionMode.NON_ELECTRIFIED`
     - `totalTractionMotors >= 1` -> `PropulsionMode.ELECTRIFIED_EMU`
   - Provide an explicit debug-only override (`/btdebug phase3a set_virtual_equipment ...`, off by default) for legacy compatibility tests, keeping physical block auto-detection strictly authoritative by default.
4. **Automatic Logical HV Bus Distribution (`NeoForgeCeeCircuitBridge`):**
   - `NeoForgeCeeCircuitBridge#onAddToElectricGraph` (`line 1292`) ALREADY partitions cars into galvanically connected HV bus units via `compId = computeBusComponents(carCount, couplerClosed)` and tracks energized components via `actuallyTappedComps`.
   - Extend `CircuitIntent` with `int[] carMotorCounts` and expose `boolean[] carUnitEnergized`, `int activeEnergizedMotors`, `int totalMotors` in `ConsistStep15Observation` / `Phase4aEvaluation`:
     - **`NON_ELECTRIFIED` (`totalMotors == 0`):** Clean up any stale taps immediately and **completely bypass** `step15ObserveConsist`, `phase4a`, `phase4b`, and `onAddToElectricGraph` (`0` virtual CEE nodes, `0.0 W` drawn, `0` catenary sweeps).
     - **`ELECTRIFIED_EMU` with `totalPantographs == 0` (`3A-T4`):** `pantoSlots` is empty -> `anyPantoConnected = false`, `activeEnergizedMotors = 0`, `hvEnergizedUnits = 0` -> traction `0.0`, regen `0.0`; server protection, air brakes, and EB remain 100% active.
     - **`ELECTRIFIED_EMU` with `>= 1` pantograph:** Any conducting HV bus component `comp` containing `>= 1` contacted pantograph sets `carUnitEnergized[i] = true` for all cars `i ∈ comp`. Traction load conductance and regen Norton current are distributed **proportionally to `carMotorCounts[i]` across M-cars in energized components only** (T-cars carry `0.02 Ω` bus continuity and rail return grounding only). When the inter-unit tie breaker is OPEN and one unit loses catenary contact (or lacks a pantograph), only that isolated unit's M-cars lose power (`carUnitEnergized[i] = false`, `activeEnergizedMotors` drops accordingly).

---

## 2. Non-Electrified External-Drive Mode (`NON_ELECTRIFIED`) Safety Override Boundary

### 2.1 Verified Loconautics Drive Execution Order (Bytecode Inspection)
Inspected `SableTrainDriver`, `ConsistPower`, `ConsistFollow`, and `TrainPropulsion` in `libs/loconautics-0.1.4BETA.jar`:
1. **`ServerTickEvent.Post` (before next tick's physics substeps):** `ConsistPower#tick` solves Create rotational networks / Bearing Axles / Create: Diesel Generators / `AnalogControllerBlockEntity` and writes `SableTrain#setPowered`, `setTargetSpeed`, `setServoBrake`.
2. **`ForgeSablePrePhysicsTickEvent` (`EventPriority.HIGH` — `TrainPhysicsBridge#onPrePhysicsTickHigh`):** Runs **before** Loconautics `SableTrainDriver#onPhysicsTick` (`EventPriority.NORMAL`).
3. **`ForgeSablePrePhysicsTickEvent` (`EventPriority.NORMAL` — `SableTrainDriver#onPhysicsTick`):**
   - `ConsistFollow#apply(SableTrain)`: returns immediately if `servoBrake() || brakeHold()`. Otherwise copies `targetSpeed` and `servoBrake = true` ONLY if another coupled car has `servoBrake() == true && !isFollowing()`.
   - `SableTrainDriver#applyTangentialDrive`: applies proportional tangential impulse `6.0 * (targetSpeed*20 - vAlong)` clamped by `TrainPropulsion#tractionAccelLimit`.
   - `SableTrainDriver#capTrainSpeed`: caps speed at `TrainPropulsion#bodySpeedCapMps(SableTrain) = min(speedCeilingMps(), max(bearingAxleCapMps(), peakTopBpt*20))`.
   - In workspace `run/config/loconautics-server.toml`: `bearingAxleMaxSpeed = 100.0`, `trainMaxSpeed = -1.0` (200 b/s safety ceiling), `capAtCreateTopSpeed = false` — so non-electrified external-drive trains can naturally reach > 56 b/s when powered by high-SU engines / gearing!
4. **`ForgeSablePrePhysicsTickEvent` (`EventPriority.LOW` — `TrainPhysicsBridge#onPrePhysicsTickLow`):** Runs **after** `SableTrainDriver#onPhysicsTick`, **before** `Rapier3D.step(dt)`.

### 2.2 Exact Safe Override Boundary (`TrainPhysicsBridge` & `Phase0aOrchestrator`)
`TrainPhysicsBridge#onPrePhysicsTickHigh` (`lines 1240–1258`) already separates safety intervention (`hsrIntervening`) from CEE propulsion bypass (`cmd.ceePropulsionActive()`):

| Consist State (`HSR_PROTECTION`) | `onPrePhysicsTickHigh` (`HIGH`) | `SableTrainDriver` (`NORMAL`) | `onPrePhysicsTickLow` (`LOW`) |
| --- | --- | --- | --- |
| **`NON_ELECTRIFIED` — Normal External Drive**<br>(`hsrIntervening == false`, `v <= effectiveLimitBps`) | **Does NOT cut `powered`/`braked`.** Optional smooth ceiling clamp: if `effectiveLimitBps` is finite and `|carTrain.targetSpeed() * 20| > effectiveLimitBps`, clamp `targetSpeed` magnitude to `effectiveLimitBps / 20.0` (preserves sign & external drive while preventing sawtooth overshoot against `56 b/s` hunting or curve limits). | Create / Loconautics external engine (`ConsistPower` + `ConsistFollow`) drives normally up to `effectiveLimitBps`. | Applies Davis quadratic aerodynamic drag (`applyConsistAeroDragImpulse`) uniformly across all cars + `GhostWheelBodies` (no artificial traction added). |
| **`NON_ELECTRIFIED` — Safety Override Triggered**<br>(`failSafe`, `permit_end_s` envelope, `ebLatched`, `v > stage1bLimitBps` [curve / turnout `22 b/s` / tilting hunting `56.0 b/s`], or ATC block/TSR brake) | **`hsrIntervening = true` -> immediately writes on ALL cars:** `setPowered(false)`, `setServoBrake(false)`, `setTargetSpeed(0.0)`, `setBraked(true)`, `setBrakeScale(0.0)`. Because `servoBrake == false` on ALL cars, `ConsistFollow#apply` is guaranteed no-op and `applyTangentialDrive` is 100% suppressed for this substep. | Skips tangential drive cleanly (rail-pinning & coupler constraints stay intact). | Applies guaranteed braking (`b_min = 6.0 b/s²` for engine protection / EB / overspeed `> limit + 0.25`, or ATC service brake) uniformly across ALL cars + ALL `GhostWheelBodies`. |
| **`ELECTRIFIED_EMU`**<br>(`totalTractionMotors >= 1`) | Unchanged from Phase 2 (`HIGH` always suppresses Loconautics drive; `hsrIntervening` sets `braked=true`). | Skips tangential drive cleanly. | Applies CEE motor-scaled traction `dv_world` or 3-stage blended / guaranteed `b_min` braking across ALL cars + ALL `GhostWheelBodies`. |

- **Additional Safeguard for `NON_ELECTRIFIED`:**
  - `Phase0aOrchestrator` must NEVER trigger CEE-loss fault braking (`faultOrLostSupply` in `Phase0aOrchestrator.java:679–689`) for `NON_ELECTRIFIED` consists, and `BlendedBrakeController` must set `regenBrakeBps2 = 0.0` when `PropulsionMode.NON_ELECTRIFIED` (falling straight through to eddy/air/Layer 4 guaranteed braking).
  - Tilting bogey curve-limit relaxation (`PASSIVE_TILTING` / `ACTIVE_TILTING`), `loconautics:no_wheel_lift`, continuous cant rendering, `56.0 b/s` hunting protection, `SplineChunkPreloader` + `ProtectionEnvelopeController` (`tip_s <= permit_end_s`), `AerodynamicsModel`, and `AtcController` all remain **100% active** for `NON_ELECTRIFIED` consists.

---

## 3. M-Car-Only 3D VVVF Audio & MT-Ratio Power Scaling Parameters

### 3.1 `SyncCarriageVisualPayload` & `ClientVvvfSoundManager` Design
- **Payload Extension (`SyncCarriageVisualPayload.java`):** Add 5 compact fields per carriage (total +14 bytes, still sent only on differential change or 10-tick heartbeat; zero server audio overhead):
  - `boolean hasTractionMotor` (`car.motorCount() > 0`)
  - `boolean unitEnergized` (whether this car's conducting HV bus unit is energized; always `false` for `NON_ELECTRIFIED`)
  - `float motorOffsetX`, `float motorOffsetY`, `float motorOffsetZ` (local centroid offset relative to `getPlot().getCenterBlock()`)
- **3D Spatial Tracking (`VvvfLayerSoundInstance`):**
  - Store `float localOffsetX, localOffsetY, localOffsetZ` on motor-bound layers (`VVVF_ASYNC`, `VVVF_SYNC`, `VVVF_ONEPULSE`, `GEAR_LOW`, `GEAR_HIGH`, `BLOWER`).
  - Each client tick in `VvvfLayerSoundInstance#tick()`:
    ```java
    Pose3dc pose = csl.renderPose();
    Vector3d worldOffset = pose.orientation().transform(new Vector3d(localOffsetX, localOffsetY, localOffsetZ));
    this.x = pose.position().x() + worldOffset.x;
    this.y = pose.position().y() + worldOffset.y;
    this.z = pose.position().z() + worldOffset.z;
    ```
  - Aero wind & tunnel rumble layers remain centered on `pose.position()`.
- **Strict Per-Car Layer Gating (`ClientVvvfSoundManager` & `VvvfSoundState`):**
  - Split Phase 2's combined `blowerAeroLayer` cleanly into separate `blowerVol` (M-car energized only) and `aeroVol` (all cars `v > aeroThresholdBps`) in `VvvfSoundState.FrameOutput` (with `blowerAeroVol = clamp(blowerVol + aeroVol)` preserved for backward-compatible CSV reporting alongside separate `blower_vol` and `aero_vol` columns in Stage 3A CSV!).
  - **M-car (`hasTractionMotor == true`):** Instantiates all layers (`async`, `sync`, `onePulse`, `gearLow`, `gearHigh`, `blower`, `aero`, `tunnel`). Inverter + blower require `unitEnergized == true` (1-tick cutout to `0.0` on disconnect/coast/tie-open isolation); gear plays on `v >= 0.5 b/s` including coasting.
  - **T-car (`hasTractionMotor == false`, `ELECTRIFIED_EMU`) & Non-Electrified Car (`NON_ELECTRIFIED`):** **NEVER creates or plays** the 5 VVVF/gear `SoundInstance`s nor the motor blower (`inverter_vol == 0.0`, `gear_vol == 0.0`, `blower_vol == 0.0` always); instantiates **ONLY** the 2 ambient layers (`aero` wind + `tunnel` rumble). Also saves 5 OpenAL channels per T-car!

### 3.2 MT-Ratio Power Scaling Initial Parameters (`config/bullet_train-phase3.toml`)
Calibrated directly against Phase 2's verified 6-car EMU (`mass ≈ 237 t`, `mechanical_power_scale = 5.5`, 80.0 b/s cruise `~832 kW`, peak accel `1.10 MW < 1.23 MW` oil-immersed transformer limit):

| Parameter (`bullet_train-phase3.toml`) | Proposed Default | Rationale |
| --- | --- | --- |
| `motor_rated_power_w` | **`275,000.0` (`275 kW`)** | 4M2T = `4 × 275 kW = 1.10 MW` — **exact 1:1 match** to Phase 2 calibrated 6-car HSR EMU (`80 b/s` cruise + full accel reserve). 2M4T = `550 kW` (clear, measurable power/accel reduction for `3A-T1`). Unit split (2M active) = `550 kW` (exact match to `Phase1Config.maxUnitPowerW`). |
| `motor_rated_regen_power_w` | **`220,000.0` (`220 kW`)** | 4M2T = `880 kW` regen ceiling (~`3.2 b/s²` blended regen at 80 b/s); scales down linearly for 2M4T (`440 kW`) or isolated single unit (`440 kW`). |
| `max_consist_traction_power_w` | **`1,100,000.0` (`1.10 MW`)** | Keeps default 6M0T safely inside single oil-immersed `TransformerCoreDevice` (`1.23 MW`) thermal margin unless operator increases cap for multi-transformer feeders. |
| `non_electrified_target_speed_clamp` | **`true`** | Smoothly clamps Loconautics `targetSpeed` to `effectiveLimitBps` in `NON_ELECTRIFIED` normal drive; hard `hsrIntervening` (`powered=false` + `b_min=6.0`) still engages unconditionally on any overspeed / envelope / EB / ATC trigger. |
| `allow_virtual_legacy_emu_fallback` | **`false`** | Forces true physical `traction_motor` / `pantograph` block auto-detection in Stage 3A (toggleable for legacy Phase 0B/1/2 worlds). |

---

## 4. Phase 2 `three_consist_pregen` p99 Regression Check Plan (`3A-REG`)
- During Phase 2 (`2B-T4`), `three_consist_pregen` recorded `p99 = 48.89–49.21 ms` (`Δp99 = +39.23〜+39.56 ms <= +40.0 ms`) **before** commit `6578d5a` (`FeederTopologyIndex` 20-tick -> 200-tick refresh).
- In Stage 3A `3A-REG`, after mounting real `bullet_train:pantograph` and `bullet_train:traction_motor` blocks on the 3 parallel 6+ car EMUs, we will execute a lightweight **60-second (`1,200+ ticks`)** `three_consist_pregen` sampling run (`3a_reg_3c_pregen_run1.csv`) against the same `2b_t4_baseline_mspt.json` reference and log Mean / p95 / p99 MSPT, `maxChunks`, `maxLat`, and `0` exceptions/hangs.
