# Phase 1.3A.3.2A — Construction Integration & Replay Hotfix

**Baseline:** `85ea672`. Frozen: abutment geometry, approach stepBand, net-fill helpers, `BridgeBuild` / scheduler / CommandService. **No excavation / no AIR clears / no 1.3A.3.2B.**

## Root cause

Approach writes already landed in `BridgePlacementPlan` and `waves()`, but Snapshot `safe` / `admit` / `supportsFor` still treated `y < layout.bottom` as **pier**. On slab-only bridges (`layout.bottom == bearingTop`, empty pier `ground`), fill below the deck failed `safeToPlace` while Ghost looked fine.

## Fix summary

| Area | Change |
|---|---|
| P0 Snapshot / Runtime | Approach-first identity in `safe` / `verify` / `admit` / `supportsFor` / `groundIntact` / `structureIntact` / `stageReady`; Terrain holds pave baselines, fill/surface keys, clearance walk Y |
| P1 Planner | Shared `resolveTargetWalkY` / `outerBand`; occupancy from emitted writes; clearance on every traffic surface; 4-neighbor `assertAdjacentSurfaceSteps` |
| UI | ElevY before deck draw; Generate formal approach counts; diagnostic codes; `EndStats`; gitignore `compile-out.txt` / `test-out.txt` |
| Tests | Hardened H484–H502; GameTest `BridgeUnderwaterGameTest.a503_approachPaveFill` |

## Lifecycle Hotfix 2

See [PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_2.md](PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_2.md): flush-pave settle ground rule, surface target AIR/baseline, `abutSupport` deps, whole-wave `stageReady`, `reusedBlocks` unique keys, approach-surface wave split, WorldBacked H484–H502 + BridgeBuild A503.

## Lifecycle Hotfix 3

See [PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_3.md](PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_3.md): `approachVerify` vs unbuilt `abutSupport` contract, smooth-stone settle without `SUPPORT_GROUND` kind, SyncServerPlacement null-baseline, real A503 abut destroy, H499 queue mutate + H503 verify entry.

## Lifecycle Hotfix 4

See [PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_4.md](PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_4.md): A503/H503 control vs destroy (AIR target), SyncServerPlacement unchanged semantics, strict PROTECTED pave assert.

## Lifecycle Hotfix 5

See [PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_5.md](PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_5.md): deck ownership before CUT; abut CUT accounting; ABUT_CONFLICT diagnosis priority; H503/H504–H506.

## Golden (slab-only)

W=64, thickness 2 → bottom 62; G=60; fill 61–62; surface 63; no piers/abuts → production `safe` + `stageReady` admit approach fill without pier `ground`.

## Stop line

**Satisfied.** Final closure: [PHASE_1_3A_3_2A_FINAL_CLOSURE.md](PHASE_1_3A_3_2A_FINAL_CLOSURE.md). Do not open limited excavation / 1.3A.3.2B.
