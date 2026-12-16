# Phase 1.3A.2 — Wing Wall & Stepped Abutments

Baseline: `c9f2284`. Straight-wall `endRect`/`endOutline`, pier/cap, `BridgeBuild`, and ProbeBudget limits are frozen.

## Types

| Type | Spec | Geometry |
|---|---|---|
| `STRAIGHT_WALL` | body only | Existing inward `endRect` |
| `WING_WALL` | `WingSpec(length, angleDeg, thickness)` | Body + two mirrored landward wings |
| `STEPPED` | `StepSpec(count, run, rise)` | Body + outward longitudinal steps |

Defaults: wing 6 / 30° / 1; step 2 / 3 / 2.

## Per-column occupancy

`Footprint.targetTop` and `Terrain.tops` store each column’s `topY`.  
`containsBody` / `abutmentLayer` / intact / verify use `groundY < y < columnTopY`.

Straight wall: every column shares bearing underside `T0`.  
Steps: column top `Ti = T0 − i·rise`. Wings: top `T0`.

## Local raster

`SlabPlanner.orientedRect` / `orientedOutline` — local SAT helper. Does not modify `scan` / `support` / `endRect`.

## Budget / plan

Shared `ProbeBudget`; Layout reuses Footprint; one formal plan for Ghost and construct.
