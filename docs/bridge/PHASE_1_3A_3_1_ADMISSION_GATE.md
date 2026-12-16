# Phase 1.3A.3.1 — Construction Admission Gate

Baseline: `a651242`. Frozen: abutment formal geometry, EndAnalysis model, stepBand approach raster, walk-Y contract, column-top sampling. **Read-only** — no fill/cut writes / no 1.3A.3.2 construct.

## Delivered

| Task | Contract |
|---|---|
| A — Net fill | Per column: `terrainFill = max(0, W-(G+1))`, `abutOccupied` in `[G+1, min(W,T))`, `netFill = max(0, terrainFill − abutOccupied)`. UI primary = net; terrain/structure secondary. |
| B — 3D join | `classifyJoin` uses space occupancy + clearance=1 traffic slab `[W, W+1)`. Golden: G=48, W=49, T=60, Δ=0 → `ABUT_CONFLICT`. Legal sit-on: surface at/above exclusive abut top `T`. |
| C — Shared voxels | Deck/girder XZ owns shared approach columns (`OWNED_BY_DECK`); abut columns fold into conflict / zero net. Formal abut/deck rasters unchanged. |
| D — Safety | Live `WorldBounds` from `BridgeSite`; MANUAL walk validated; abut on + `prepare` fail → `geometry_unavailable`; `columnTopY` / UNAVAILABLE → hard fail with `Problem.cell`; blank/`invalid`/`proj|` world key refused; sample evidence on Result. |
| E — Elevation | Unified `screenY(worldY, refWalk, bodyTop, yScale)`; rising & descending; ground walk + target surface when analysis live; AUTO unread → no invented ground. |
| F — Cache | Geometry key = alignment/section/elevation; analysis = stamp; Ghost = `preview.clear()`. No per-frame `runtime.invalidate()` on dirty. |
| G — Tests | H460/H474 hardened; **H477–H482** added; this doc. |

## Golden

| Inputs | Expect |
|---|---|
| G=48, T=62, W=64 | terrain 15, occupied 13, **net 2** |
| G=48, W=49, T=60, Δ=0 | **ABUT_CONFLICT** (not NONE) |
| Deck 64 → target 70 | station walks rise; screenY last above first |

## Caps (unchanged)

| Budget | Limit |
|---|---|
| Formal writes | 8,192 |
| Probe reads | 12,288 |
| Terrain columns | 256 |
| Max depth | 96 |

## Stop line

Freeze read-only approach analysis core. Do **not** implement 1.3A.3.2 construct or AIR/fill writes from analysis diffs.
