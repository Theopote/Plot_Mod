# Phase 1.3A.3.2B.2 — Formal Excavation Placement Plan & Ghost Preview

**Baseline:** `db73522`. Formal AIR cut writes + clear Ghost outlines. **Construct dig still frozen.**

## Delivered

| Area | Implementation |
|---|---|
| A1 Admission | Shared `BridgeSite.excavationClearable(BlockState,World,BlockPos)` requires `stable`/`restorable`; no global restorable widen |
| A2 Heights | `CellDiff.hasGround()`; elev / station medians filter `Integer.MIN_VALUE` |
| A3 Local refuse | Deferred `localUnsafe` after `stationWalkYs`; AUTO outer-band fail → `approach_target` |
| Terrain | `cutKeys` / `cutBaselines` / `cutBlocks` on `BridgeApproachPlanner.Terrain` |
| Planner | Flag on → resample SAFE cuts → `minecraft:air` writes; flag off → `approach_cut` |
| Rank | Cuts wave with fill (before surface pave) |
| Ghost | Non-air → BRIDGE entity ghosts; cutKeys → `BridgeCutOutlineRenderer` boxes |
| Build stop | `excavation_build_not_available` before `BridgeBuild.start` |
| Tests | H530–H544; A507 shared production admission |

## Caps (unchanged)

| Budget | Limit |
|---|---|
| Formal writes (incl. AIR) | 8,192 |
| Probe reads | 12,288 |
| Terrain columns | 256 |
| Ground search depth | 96 |
| Max excavation depth | 4 |

## Stop line

Formal excav **preview** only. Do **not** start 3.2B.3 construct / undo for digs, slopes, retaining, or road linkage.
