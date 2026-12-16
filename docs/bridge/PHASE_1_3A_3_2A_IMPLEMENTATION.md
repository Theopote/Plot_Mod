# Phase 1.3A.3.2A — Approach Surface & Limited Fill

Baseline: `fb550bc`. Frozen: abutment formal geometry, stepBand approach raster, walk-Y / net-fill helpers, `BridgePreview` / `BridgeBuild` / scheduler / CommandService history.

## Delivered

| Area | Implementation |
|---|---|
| A — Admission | `CLEARANCE=2`; `T==W` → `OWNED_BY_ABUT`; any `prepare` fail → `geometry_unavailable` without terrain; surface + clearance vs `WorldBounds` |
| B–F — Planner | [`BridgeApproachPlanner`](../../src/main/java/com/plot/plugin/bridge/BridgeApproachPlanner.java) appends after abutments in `Layout.finish`; XYZ occupancy; flush pave; limited fill; CUT/step refuse; no forward AIR |
| C — Ownership | Occupancy from emitted writes; deck/girder/pier/cap/abut win; approach never overwrites |
| G — Materials | `Role.APPROACH_SURFACE` / `APPROACH_FILL`; `ApproachSpec.paveSurface` (default true); surface inherits deck; fill default `stone_bricks` |
| H–J | Shared ProbeBudget caps; Snapshot `withApproach` + fill waves before upper; undo via existing BridgeBuild |
| K — UI / elev | Components materials + pave; Generate construct hints; unified `ElevY` + per-station ground median |

## Caps (shared)

| Budget | Limit |
|---|---|
| Formal writes | 8,192 |
| Probe reads | 12,288 |
| Terrain columns | 256 |
| Max depth | 96 |

## Stop line

No excavation / AIR clears. Do not start 1.3A.3.2B.
