# AGENTS.md — Create : Bullet Train (`bullet_train`)

## Project Overview
- **Target:** Minecraft 1.21.1 / NeoForge 21.1+ / Java 21 / ModDevGradle
- **Base Mods:** Create 6.0, Sable 2.0 (`sable_rapier`), Create Simulated 1.3, Create: Loconautics, Create: Electro Energetics (CEE 1.1.4)
- **Authoritative Docs:**
  - Design Spec: `docs/create_bullet_train_v1_2.md`
  - Current Phase Instructions (Phase 0B): `docs/phase-b-instructions.md`
  - Completed Phase 0A Summary: `docs/phase0a_verification_summary.md`
  - Dependency Lock: `deps-lock.json`

## Immutable Guardrails (NEVER VIOLATE)
1. **No BlockState writes during motion:** Never call `Level#setBlock` or mutate `BlockState` for train/visual/electrical state updates while moving (prevents Sable 2.0 / Rapier3D collider deadlock). Use BlockEntity fields + network sync packets + virtual CEE graph injection.
2. **No direct physics writes in `LevelTickEvent.Post`:** Observe and emit versioned `PhysicsCommand(cmdId, targetTick, carriageGeneration, ...)` on main thread; apply forces/braking only at the verified physics boundary hook (`ForgeSablePrePhysicsTickEvent` `HIGH`/`LOW`), applying uniform `dv_world` across carriage + all `GhostWheelBodies`.
3. **No blocking waits on CEE solver on main thread:** Never block the server main thread waiting for CEE off-thread solver results (`Future#get`, lock spin, etc.). Strictly separate Step 1.5 immediate invalidation (`circuitGeneration`), Phase 4A non-blocking snapshot consumption (+ TTL check), and Phase 4B asynchronous enqueue.
4. **Zero guessing of external APIs:** Before referencing any Create, Sable, Loconautics, or CEE class/method, inspect the actual JARs in `libs/` (via `javap` or decompilation) and record findings in `docs/phase0a_probe_report.md` / `docs/phase0b_probe_report.md`.
5. **Strict Phase Scope:** Follow only the active phase instruction file (`docs/phase-b-instructions.md`). Do NOT implement multi-car coupling, cant rendering, Flywheel visuals, wrench GUI, tilting, ATC/ATO, balises, or catenary stringer during Phase 0B. Do NOT degrade Phase 0A protection invariants (`0A-T1`..`0A-T5`).
6. **Fail-Safe Default:** On missing, expired, or generation-mismatched `PhysicsCommand` (or invalid/stale/TTL-expired CEE result), zero traction/regen and apply guaranteed protective/holding braking immediately.

## Build & Verification Commands
- Build (JDK 21): `$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21'; .\gradlew.bat build`
- Dedicated Server Run: `$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21'; .\gradlew.bat runServer`
- RCON Console Helper: `python scripts/rcon.py "<command>"`
- Phase 0A Log Verification: `python scripts/verify_phase0a.py`
- Phase 0B Log Verification: `python scripts/verify_phase0b.py`

## Workflow & Escalation
- Commit logically per step with clear messages.
- **STOP and report immediately** if: required JARs are missing in `libs/`, no safe non-blocking CEE virtual node/resistance path is found, or Dedicated Server hangs/crashes due to upstream mods.
