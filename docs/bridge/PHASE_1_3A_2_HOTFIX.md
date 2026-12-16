# Phase 1.3A.2 Geometry & Preview Hotfix

Baseline: `888695a`. Types, WingSpec/StepSpec, per-column `tops`, Footprint body/extension split, ProbeBudget, and `BridgeBuild` unchanged. Stop at 1.3A.2 (no bridgehead cut/fill).

## Fixes

| ID | Before | After |
|---|---|---|
| P1-01 Step width | Steps used `±width/2` about path center → 8 cells when body was 7 | Steps extrude `EndFrame` landward corners → transverse span == body |
| P1-02 Wing thickness | Center-on-edge ±halfT at 0° → thickness 2 | Outer edge anchored; thickness grows inward → thickness 1 |
| Connection | Fixed `pull=0.5` / `reach=length+pull` | Face-adjacent length; 1-cell outward stub for angled 4-neighbor contact |
| P1-04 Preview | Single elevation rect | STEPPED descending run/rise profile; one canvas label per end |

## Shared `EndFrame`

Built once per end from `SlabPlanner.endOutline` (snapped landward corners, outward unit, lateral unit, `bearingTop`). Consumed by `mergeWing`, `mergeSteps`, wing/step outlines, and canvas. Straight-wall `endRect` / body cells unchanged (A415/A416 preserved).

## Occupancy tables (golden)

### Steps — deck 8, abut 7, 2×run3×rise2, path (0,0)→(40,0)

| Layer | Transverse Z | Span | topY |
|---|---|---|---|
| Body | [-3, 4) | **7** | T0 |
| Step 1 | [-3, 4) | **7** | T0−2 |
| Step 2 | [-3, 4) | **7** | T0−4 |

Before: steps used [-3.5, 3.5] → 8 cells.

### Wings — deck 8, abut 8, angle 0°, thickness 1, length 5

| Arm | Outer edge | Thickness cells | Span |
|---|---|---|---|
| Left | landward outer | 1 | **1** |
| Right | landward outer | 1 | **1** |

Before: ±halfT about outer edge → span 2.

## Tests

- Harden W423–W438 (thickness, both-side connectivity, reverse endpoints, per-step tops, high-ground reject, shared budget, UNAVAILABLE chunk, BridgePreview+Ghost, full undo equality, partial CommandService).
- Add W439–W444 (step 7==7, wing thickness 1, EndFrame parity, clip+4-neighbor, step oracle, translate/reverse/preview).
- Independent clip oracle in `WingSteppedChecks` (does not treat Footprint as truth).

## Out of scope

No changes to `scan`/`support`/`endRect`, straight-wall formal cells, `BridgeBuild`, scheduler, CommandService, recovery, roads, budgets, cut/fill, underwater, foundations, railings.
