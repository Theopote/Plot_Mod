# Phase 1.3A.3.2B.3A — Excavation Lifecycle Integration

**Baseline:** `995c083` (3.2B.2 formal AIR + Ghost outlines).  
**User dig construct remains frozen.** Lifecycle exercised only via `BridgeBuild.executeLifecycleForTest`.

## Delivered

| Area | Implementation |
|---|---|
| Cut evidence | `Terrain.cutColumns` stores immutable `ColumnEvidence` (clears, S/F, neighbors) |
| Consistency | `assertCutPlanConsistency`: AIR XYZ == cutKeys == cutBaselines == column clears |
| Waves | Explicit CUT wave (top-down Y) after abutments, before fill/surface; `assertWaveCover` |
| Phase verify | `ApproachPhase` PRE/IN_PROGRESS/POST/UNDO/REDO; cut-aware ground/clearance |
| History | Same `BridgeBuild` waves; undo reverses within-wave (low Y first for cuts) |
| Ghost | Outlines from formal AIR cut writes only; no cutKey compensation |
| Outline store | Bound to plan `Key` + preview token; `clearIfNot` |
| Freeze | `isEligibleForConstruction` on `start` / `startOwned` / `Runtime.build` before History |
| UI | Construct disabled when `cutBlocks > 0`; preview-only copy |
| Tests | Hardened H534–H544; H545–H548 lifecycle |

## Construction invariants

1. Every write index appears in exactly one wave.
2. CUT executes top-down; pave/surface after CUT.
3. Preview / Build / History share one `BridgePlacementPlan`.
4. User paths refuse plans with formal cuts (`excavation_build_not_available`).

## State transitions (cut cells)

| Phase | Expected |
|---|---|
| PRE_BUILD | Match cutBaselines + S/F + neighbors |
| IN_PROGRESS | Applied → AIR; pending → baseline; F intact |
| POST_BUILD | All cutKeys AIR; surface pave/retain; F intact |
| UNDO | Restore captured originals (low Y first within column) |
| REDO | Re-admit then re-apply formal plan writes |

## Caps (unchanged)

| Budget | Limit |
|---|---|
| Formal writes (incl. AIR) | 8,192 |
| Max excavation depth | 4 |
| Approach columns | 256 |

## Stop line

Do **not** unfreeze user dig construct (3.2B.3B). No material admission widening. No new bridge types.
