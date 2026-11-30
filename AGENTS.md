\# AGENTS.md — Create : Bullet Train (`bullet\_train`)



\## Project Overview

\- \*\*Target:\*\* Minecraft 1.21.1 / NeoForge 21.1+ / Java 21 / ModDevGradle

\- \*\*Base Mods:\*\* Create 6.0, Sable 2.0 (`sable\_rapier`), Create Simulated 1.3, Create: Loconautics

\- \*\*Authoritative Docs:\*\*

&#x20; - Design Spec: `docs/spec\_v1.2.md`

&#x20; - Current Phase Instructions: `docs/phase0a\_instructions.md`

&#x20; - Dependency Lock: `deps-lock.json`



\## Immutable Guardrails (NEVER VIOLATE)

1\. \*\*No BlockState writes during motion:\*\* Never call `Level#setBlock` or mutate `BlockState` for train/visual state updates while moving (prevents Sable 2.0 / Rapier3D collider deadlock). Use BlockEntity fields + network sync packets.

2\. \*\*No direct physics writes in `LevelTickEvent.Post`:\*\* Observe and emit versioned `PhysicsCommand(cmdId, targetTick, carriageGeneration, ...)` on main thread; apply forces/braking only at the verified physics boundary hook.

3\. \*\*Zero guessing of external APIs:\*\* Before referencing any Create, Sable, or Loconautics class/method, inspect the actual JARs in `libs/` (via `javap` or decompilation) and record findings in `docs/phase0a\_probe\_report.md`.

4\. \*\*Strict Phase Scope:\*\* Follow only the active phase instruction file. Do NOT implement CEE integration, cant rendering, GUI, tilting, or ATC/ATO during Phase 0A.

5\. \*\*Fail-Safe Default:\*\* On missing, expired, or generation-mismatched `PhysicsCommand`, zero traction and apply guaranteed protective/holding braking immediately.



\## Build \& Verification Commands

\- Build: `./gradlew build`

\- Dedicated Server Run: `./gradlew runServer`

\- Phase 0A Log Verification: `python scripts/verify\_phase0a.py`



\## Workflow \& Escalation

\- Commit logically per step with clear messages.

\- \*\*STOP and report immediately\*\* if: required JARs are missing in `libs/`, no safe physics hook is found in Loconautics/Sable, or Dedicated Server hangs/crashes due to upstream mods.

