# Phase 1.3A.3.1 Acceptance

## Task A

| ID | Result | Notes |
|---|---|---|
| A1 / W447 | PASS | `stepElevationTops` rise1 ≠ rise4; last step height > 0 |
| A2 | PASS | Abutment columns from cached Layout; no per-frame prepare |
| A3 | PASS | WingGeom corner projection ≥ L·cosθ |
| W448 | PASS | Mid-cancel + CommandService; world == recorded successes |

## Approach model & geometry

| ID | Result | Notes |
|---|---|---|
| H449 | PASS | Legacy JSON → approach null; writes unchanged |
| H450 | PASS | Placement NONE → writes unchanged |
| H451 | PASS | BOTH reverse → same physical cells |
| H452 | PASS | Width inherits deck, not abutment |
| H453 | PASS | Diagonal finite band (no AABB flood) |

## Analysis scenarios

| Scenario | Ground | Target | Expect |
|---|---|---|---|
| Flat (H456) | gy ≈ surface | deck Y | fill=0, cut=0, none>0 |
| Fill (H457) | gy ≪ surface | deck Y | fill>0, cut=0 |
| Cut (H458) | gy ≫ surface | below ground | cut>0, fill=0 |
| Mix (H459) | split band | mid | fill>0 and cut>0 |
| Abut conflict (H460) | normal | auto | abutConflict>0 |
| Water (H461) | water column | — | issue pier_water / fail |
| Chunk (H462) | UNAVAILABLE | — | issue chunk |
| Budget (H463) | — | huge band | terrain_budget; caps 12288/256/96 |

| ID | Result | Notes |
|---|---|---|
| H454 | PASS | Walk-Y splices deck→target along landward t |
| H455 | PASS | AUTO_TERRAIN outer-band median |
| H464 | PASS | Stamp invalidates on world/params/revision |
| H465 | PASS | Analysis cells ∉ construct Ghost writes |
| H466 | PASS | Geometry params-only; static re-prepare equal |

## UI

- Design: enable / placement / length / width mode / target mode
- Generate: read approach terrain; slope + fill/cut/conflict counts; **no** approach construct
- Canvas + elevation distinct from formal Ghost
- Construct builds bridge only

## Freeze

Stop at 1.3A.3.1 — no fill/cut writes, no approach construct, no 1.3A.3.2.
