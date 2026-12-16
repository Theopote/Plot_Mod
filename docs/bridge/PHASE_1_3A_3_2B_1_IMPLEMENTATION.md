# Phase 1.3A.3.2B.1 — Limited Excavation Analysis

**Baseline:** `20b4e48`. **Analysis only** — no AIR Placement Plan writes, no cut waves, no BridgeBuild/history changes.

## Delivered

| Area | Implementation |
|---|---|
| Spec | `ApproachSpec.allowExcavation` (default `false`; old JSON → false) |
| Depth cap | `BridgeApproachExcavation.MAX_EXCAVATION_DEPTH = 4` (not a slider) |
| Contract | `CutDepth = max(0, G-W+1)`; clears closed `[W,G]`; pave `S=W-1` excluded |
| Evidence | `ColumnEvidence` + `Summary` (demand / safe / over-depth / unsafe / conflict) |
| Safety | Continuous `SUPPORT_GROUND` in `[W,G]`; fluid/protected/cavity/support/neighbor gravity refuse |
| Budget | Shared `ProbeBudget` inside `BridgeApproachAnalysis.analyze` |
| Formal freeze | `BridgeApproachPlanner` still throws `approach_cut` for CUT when flag on |
| UI | Analyze-limited-excavation checkbox + elevation cut colors + counters |
| Tests | H507–H529; GameTest `a507_excavationClassify` (classify only + immutability) |
| Closure | Foundation W−2, exact gravity, neighbor fluid/lava, local refuse, elev color swap |

## Not in this phase

- Formal AIR clear writes / Ghost cut voxels
- Cut construction waves / undo-redo for digs
- Side slopes, retaining walls, depth slider
- Road-plugin integration

## Caps (unchanged)

| Budget | Limit |
|---|---|
| Formal writes | 8,192 |
| Probe reads | 12,288 |
| Terrain columns | 256 |
| Ground search depth | 96 |
| Max excavation depth | 4 |

## Stop line

**3.2B.1 admission closed** — see [PHASE_1_3A_3_2B_1_CLOSURE.md](PHASE_1_3A_3_2B_1_CLOSURE.md). Do **not** start 3.2B.2 Placement Plan / AIR Ghost.
