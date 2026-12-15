# Phase 1.3A.1 Rasterization Final Gate

Baseline: `257efec`. Keeps Footprint reuse, ProbeBudget, waves/UI, and orthogonal longitudinal endpoint±depth. Freezes straight-wall end rasterization after this gate.

## Fixes

### P1-01 — Diagonal full SAT

`SlabPlanner.endRect` no longer builds an oversized AABB from midFrac + full-depth `hx/hz`.

World X/Z scan bounds come from the four abutment-rectangle corners via `edge()` radical offsets (START: along `{0,depth}`; END: from P1 with inward `{0,depth}`). Longitudinal/transverse `Cut`s unchanged. Together with tight X/Z bounds this is full positive-area SAT on the unit grid.

**Golden:** `(0,0)→(30,40)`, width 7, depth 1, START → **17** columns; excludes `(-3,3)`.

### P1-02 — Orthogonal whole-unit lateral snap

Cardinal `endOutline` / `endRect` use girder-style snap:

```text
left = floor((deckWidth - abutWidth) / 2)
right = left + abutWidth
```

Actual transverse width equals the setting; parity mismatch may shift the center by ≤½ cell. No dual-edge `Math.rint`.

**Deck width 8 × abut widths 1–8:** transverse span equals setting for all.

### Independent reference

A412+ use Sutherland–Hodgman clip of each unit square against an independently constructed continuous end quad (not production `Cut`/`endRect`). Accept iff clipped area > 0.

## Tests

| ID | Focus |
|---|---|
| A412 | Clip oracle (rewritten) |
| A415 | Golden 17 / exclude (−3,3) |
| A416 | Deck 8 × width 1–8 parity snap |
| A417 | Orthogonal X/Z / reverse / fractional occupancy |
| A418 | Multi-quadrant diagonal vs clip |
| A419 | Translate / BOTH reverse / outline↔Footprint |
| A420 | Mixed pier/abut construct unchanged |

## Out of scope

No changes to construction executor, scheduler, CommandService, pier/cap geometry, ProbeBudget limits, roads, or wing/stepped abutments.
