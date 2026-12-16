# Phase 1.3A.3.2A — Final Closure

**Status:** CLOSED  
**Baseline (original acceptance):** `85ea672`  
**Closure HEAD:** post Lifecycle Hotfix 5 (planner/analysis consistency)

Construction Integration Hotfix + Lifecycle Hotfixes 2–5 satisfy the original Tasks A–L plus analysis/planner CUT/deck/conflict parity. This document is the **gap matrix and freeze line**, not a re-implementation.

**Frozen for 3.2A hotfixes.** Limited excavation analysis continues in [3.2B.1](PHASE_1_3A_3_2B_1_IMPLEMENTATION.md) (construct dig still frozen).

## Hotfix commit chain (post-`85ea672`)

| Ref | Role |
|---|---|
| `a4f9e79` | Construction integration: Terrain evidence, approach-first Snapshot, EndStats, shared walkY |
| `91f1532` | WorldBacked approach tests / H488 rewrite |
| `fc76c9a` / `b2d4458` | Lifecycle 2: `abutSupport`, surface wave split, stageReady |
| `68e1a59` | SyncServerPlacement + GameTest A503 path |
| `b9eec8c` | Lifecycle 3: `approachVerify` vs unbuilt abutSupport; settle/Sync semantics |
| `a9f1df6` | Lifecycle 4: A503/H503 control vs destroy authenticity |
| `57a264a` | Lifecycle 4 implementation note |
| Hotfix 5 | Deck before CUT; abut CUT stats; ABUT_CONFLICT diagnosis; H504–H506 |

Detail docs: [HOTFIX](PHASE_1_3A_3_2A_HOTFIX.md) · [LH2](PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_2.md) · [LH3](PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_3.md) · [LH4](PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_4.md) · [LH5](PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_5.md)

## Original P0 / P1 → HEAD

| Original item | Status | Symbol / evidence |
|---|---|---|
| P0-01 `safe()` pier misclassify | Fixed | `Snapshot.safe` approach-first → `BridgeApproachPlanner.approachSafe` ([`BridgeSupports.java`](../../src/main/java/com/plot/plugin/bridge/BridgeSupports.java)) |
| P0-02 `verify()` approach evidence | Fixed | `Snapshot.verify` → `approachVerify` (ground, fill AIR, pave baselines, walkY clearance); abutSupport **not** required pre-build |
| P0-03 admit / supportsFor / intact | Fixed | `approachAdmit`; `isApproachWrite` skips pier `groundMatches`; surface wave before pier/cap/upper |
| P1-01 AUTO target diverge | Fixed | Shared `BridgeApproachAnalysis.resolveTargetWalkY` used by analysis + `planEnd` |
| P1-02 material→role index | Fixed | `occupancyFromWrites` (XYZ → Role); no `byState` material reverse map |
| P1-03 clearance skip on reuse | Fixed | `assertClearance` on every traffic surface path in `planEnd` |
| P1-04 adjacency | Fixed | `assertAdjacentSurfaceSteps` on final surface set (4-neighbor) |

## Original Tasks A–L → HEAD

| Task | Status | Symbol / evidence |
|---|---|---|
| A — Component identity | Done | Approach XYZ before `layout.bottom` pier band; golden G60/W64/t=2 |
| B — Terrain evidence | Done | `Terrain`: ground, fillKeys, surfaceKeys, paveBaselines, abutSupport, walkY |
| C — Pre-build verify | Done | `approachVerify`; H496 / H503 / A503 |
| D — Build deps / stageReady | Done | Fill continuous + abutSupport; whole-wave approach `stageReady`; surface wave |
| E — History replay | Done | `approachAdmit` / supports; H499–H501 BridgeBuild + undo/redo |
| F — Unified AUTO target | Done | `resolveTargetWalkY` + outerBand end samples |
| G — XYZ ownership / reuse | Done | Occupancy from writes; reuse keeps material, still checks clearance/height |
| H — Clearance & continuity | Done | `assertClearance` + `assertAdjacentSurfaceSteps`; cut → refuse |
| I — UI / stats | Done | ElevY before deck; Generate formal approach counts; diagnostics |
| J — Cleanup | Done | `EndStats` record; shared budget caps unchanged |
| K — Harden H484–H502 | Done | Real assertions in `ApproachChecks`; +H503 |
| L — ServerWorld GameTest | Done | `BridgeUnderwaterGameTest.a503_approachPaveFill` |

## §15 Delivery checklist

| # | Requirement | Proven by |
|---|---|---|
| 1 | Slab-only low-ground fill+surface via production safe/stageReady | H488/H489 goldens; Snapshot approach-first |
| 2 | Joint abut net fill | H491 wing / H492 stepped |
| 3 | START/END AUTO analysis == formal walkY | Shared `resolveTargetWalkY` |
| 4 | Post-Ghost terrain change → refuse | H496; A503/H503 destroy abutSupport |
| 5 | Ghost XYZ == plan writes | H497 |
| 6 | Full undo/redo | H499 pave restore; H500 fill undo/redo |
| 7 | Partial history replay | H501 mid-stop + CommandService path |
| 8 | Real ServerWorld GameTest | A503 (control vs destroy, settle, undo, clearance) |

## Closure verification

| Gate | Hotfix 5 result |
|---|---|
| `ApproachDesignerTest` (H484–H506) | PASS |
| `gradlew test build` | PASS |
| `runServerSmoke` | `PLOT_SERVER_SMOKE_PASS` |
| `runGameTest` | **18/18** (includes A503) |

Hotfix 5 planner/analysis consistency verified; still no excavation.

## Freeze line

- Phase **1.3A.3.2A CLOSED** for flush pave + limited support fill.
- Do **not** open limited excavation or 1.3A.3.2B until a separate phase plan is approved.
- Do not raise budgets; do not rewrite BridgeBuild / CommandService / scheduler for approach.
- Manual client checklist in [ACCEPTANCE](PHASE_1_3A_3_2A_ACCEPTANCE.md) remains recommended before claiming player-facing readiness, but construction integration is covered by JUnit + GameTest.
