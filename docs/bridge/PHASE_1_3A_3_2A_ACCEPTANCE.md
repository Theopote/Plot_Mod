# Phase 1.3A.3.2A — Acceptance

## Scope

Flush paving + limited support fill into the single `BridgePlacementPlan`. Cut / clearance obstruction / adjacent surface step &gt; 1 → refuse approach construct.

## Tests

- Hardened H463–H482 toward production refuse paths.
- Added **H483–H502** (mapped from prompt F483–F502; repo uses H-prefix).
- Client manual GameTest for pave/fill restore: register separately if harness expands; underwater W344 remains the bridge GameTest baseline.

## Goldens

| Case | Expect |
|---|---|
| G=48, T=62, W=64 | net fill **2** |
| G=48, T=64, W=64 | `OWNED_BY_ABUT` |
| G=48, W=49, T=60, Δ=0 | `ABUT_CONFLICT` |
| CUT columns | formal `plan()` throws |
| Approach off | writes unchanged |

## Manual client

- Preview Ghost XYZ matches formal plan for admitted pave/fill.
- Undo restores paved surface BlockState; fill undo removes only this job’s blocks.
- Dirty Design params still block Generate construct until applied.
