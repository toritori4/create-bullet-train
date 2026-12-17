# AGENTS.md — Create : Bullet Train (`bullet_train`)

## Project Overview
- **Target:** Minecraft 1.21.1 / NeoForge 21.1+ / Java 21 / ModDevGradle
- **Base Mods:** Create 6.0, Sable 2.0 (`sable_rapier`), Create Simulated 1.3, Create: Loconautics, Create: Electro Energetics (CEE 1.1.4)
- **Authoritative Docs:**
  - Design Spec: `docs/create_bullet_train_v1_2.md`
  - Current Phase Instructions (Phase 3 Stage 3D-1): `docs/phase3d_models_instructions.md`
  - Completed Phase 0A Summary: `docs/phase0a_verification_summary.md`
  - Completed Phase 0B Summary: `docs/phase0b_verification_summary.md`
  - Completed Phase 1 Summary: `docs/phase1_verification_summary.md`
  - Phase 1 Clearance Report (`1B-T4`): `docs/phase1_clearance_report.md`
  - Completed Phase 2 Summary: `docs/phase2_verification_summary.md`
  - Completed Phase 3 Stage 3A Summary: `docs/phase3a_verification_summary.md`
  - Completed Phase 3 Stage 3B Summary: `docs/phase3b_verification_summary.md`
  - Completed Phase 3 Stage 3C Summary: `docs/phase3c_verification_summary.md`
  - Phase 3C Physical Roll Evaluation (`ADOPT_VISUAL_ONLY`): `docs/phase3c_physical_roll_eval.md`
  - Public Datapack/Resource-Pack Schema: `docs/datapack_schema.md`
  - Dependency Lock: `deps-lock.json`

## Immutable Guardrails (NEVER VIOLATE)
1. **No BlockState writes during motion:** Never call `Level#setBlock` or mutate `BlockState` for train/visual/electrical state updates (cant angle, tilt angle, pantograph state, bus breaker state, etc.) while moving (prevents Sable 2.0 / Rapier3D collider deadlock). Use BlockEntity/SavedData fields + network sync packets (`SyncCarriageVisualPayload`) + Flywheel Visual + virtual CEE graph injection. (Catenary stringer block placement is strictly player-initiated static infrastructure construction, never executed on active moving-train occupancy.)
2. **No direct physics writes in `LevelTickEvent.Post`:** Observe and emit versioned `PhysicsCommand(cmdId, targetTick, carriageGeneration, ...)` on main thread; apply forces/braking only at the verified physics boundary hook (`ForgeSablePrePhysicsTickEvent` `HIGH`/`LOW`), applying uniform `dv_world` across all carriages + all `GhostWheelBodies`.
3. **No blocking waits on CEE solver on main thread:** Never block the server main thread waiting for CEE off-thread solver results (`Future#get`, lock spin, etc.). Strictly separate Step 1.5 immediate invalidation (`circuitGeneration`), Phase 4A non-blocking snapshot consumption (+ TTL check), and Phase 4B asynchronous enqueue.
4. **Zero guessing of external APIs:** Before referencing any Create, Sable, Loconautics, Flywheel, Ponder, CEE, or NeoForge class/method, inspect the actual JARs in `libs/` (and ModDev NeoForge artifacts) via `javap` or decompilation and record findings in `docs/phase0a_probe_report.md` / `docs/phase0b_probe_report.md` / `docs/phase1_probe_report.md` / `docs/phase2_probe_report.md` / `docs/phase3a_probe_report.md` / `docs/phase3b_probe_report.md` / `docs/phase3c_probe_report.md`.
5. **Strict Phase Scope:** Follow only the active phase instruction file (`docs/phase3d_models_instructions.md`: Stage 3D-1). Focus strictly on refreshing the 9 target 3D JSON models and 16×16 Create/CEE-aligned textures (excluding the 3 bogeys), integrating client-only Flywheel `PartialModel` rendering with `BogeyPantographVisual` and `HighSpeedTrackVisual`, and adding the `/btdebug showcase models` inspection helper. Do NOT change physics, CEE electrical simulation, `TrainConsistSnapshot` detection, or implement Stage 3D-2 recipes/loot-tables/Ponder yet. Do NOT add any server-side Mixins (only the approved client-only `ClientSubLevel#renderPose(float)` Mixin is allowed). Never invert control priority (`[1] Server Engine Protection > [2] Digital ATC > [3] ATO / Manual`) and never degrade Phase 0A/0B/1/2/3A/3B/3C safety & non-blocking invariants.
6. **Fail-Safe Default:** On missing, expired, or generation-mismatched `PhysicsCommand` (or invalid/stale/TTL-expired CEE result, or malformed/out-of-range external datapack/resource-pack JSON), zero traction/regen and apply guaranteed protective/holding braking or safe clamped default fallback immediately.

## Build & Verification Commands
- Build (JDK 21): `$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21'; .\gradlew.bat build`
- Dedicated Server Run: `$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21'; .\gradlew.bat runServer`
- RCON Console Helper: `python scripts/rcon.py "<command>"`
- Phase 0A Log Verification: `python scripts/verify_phase0a.py`
- Phase 0B Log Verification: `python scripts/verify_phase0b.py`
- Phase 1 Log Verification: `python scripts/verify_phase1.py`
- Phase 2 Log Verification: `python scripts/verify_phase2.py`
- Phase 3A Log Verification: `python scripts/verify_phase3a.py`
- Phase 3B Log Verification: `python scripts/verify_phase3b.py`
- Phase 3C Log Verification: `python scripts/verify_phase3c.py`

## Workflow & Escalation
- Commit logically per step with clear messages.
- **STOP and report immediately** if: required JARs are missing in `libs/`, external datapack/resource-pack validation allows crashing or weakening safety invariants (`b_min = 6.0`, overvoltage `20,000 V`), or existing Phase 3A/3B/2 regressions degrade. If Sable 2.0.6 / Loconautics 0.1.4BETA public APIs cannot inject physical roll without conflicting with `RailGlue` or requiring server-side Mixins, stop physical roll implementation and document Path B (visual-roll-only finalized specification) in `docs/phase3c_probe_report.md` and `docs/phase3c_physical_roll_eval.md`.
