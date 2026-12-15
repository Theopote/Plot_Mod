# Phase 1.3A.1 Geometry & Construction Hotfix

Baseline: `9875bd0`. Straight-wall abutments only; no wing/stepped/fill.

## Fixes

| ID | Issue | Fix |
|---|---|---|
| P0-01 | `abutmentLayer` used XZ only → girder/deck in abutment waves | `Terrain.top` + `containsBody` (`groundY < y < top`); rank/waves/safe/admit aligned |
| P1-01 | Station `round(depth/2)` half-cell offset | `SlabPlanner.along` end ranges `[0,depth]` / `[L-depth,L]` |
| P1-02 | Canvas `t-0.5` half-span shift | Shared `outlineRects` + START/END labels |
| P1-03 | Twin contact distance heuristic | Every planner bearing set must intersect abutment |

## Rules retained

- Shared `MAX_WRITES` 8192; abutment sample depth 96; no excavation/fill/fluid cover.
- Zero-height columns (`start >= top`) → `pier_blocked`.
- Geometry overlap/contact runs in `BridgePlanner.prepare` before terrain reads.
- UI: mid-span vs bridge-head thumbs; straight-wall label only; pier stats hidden when no stations.

## Tests

A399–A410 added; A384 / A397 / A398 strengthened (real twin contact; LagWorld delayed visibility; partial undo/redo).

## Stop line

Do not start 1.3A.2 wing/stepped abutments in this change set.
