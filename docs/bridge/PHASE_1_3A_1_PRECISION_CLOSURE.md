# Phase 1.3A.1 Precision Closure

Baseline: `16cad49`. Keeps construction waves / contact / UI from the hotfix. Stops at 1.3A.1 (no wing/stepped).

## Changes

| Task | Fix |
|---|---|
| A — Orthogonal exact ends | Cardinal abutment bounds from endpoint ± integer `depth` (no `s/length` then floor/ceil). Fixes float ceil+1 on e.g. L25/d7. |
| B — Diagonal `endRect` | Package-private `SlabPlanner.endRect` / `endOutline` with `sign`/`Cut` planes `d√Q`. `BridgeAbutments.body` and `outlineRects` use the same definition. |
| C — One Footprint | `BridgePlanner.Layout` stores `BridgeAbutments.Footprint` from `prepare`; `finish` reuses it (no second prepare). |
| D — Shared terrain budget | `ProbeBudget` with one `READ_LIMIT=12288` and `MAX_COLUMNS=256` across pier then abutment `append`. |
| E — Tests | Harden A399–A410; add A411–A414. |

## Counterexamples (orthogonal float ceil+1)

Before: longitudinal interval via `t = s/length` then corner interpolation could yield `25*(7/25) → 7.000…001 → ceil 8`.

After: START `[start, start+depth)` / END `(end-depth, end]` on the snapped deck axis — span equals `depth` for integer orthogonal paths.

| Length | Depth | Placement | Expected along span |
|---|---|---|---|
| 22 | 7 | END | 7 |
| 25 | 7 | START | 7 |
| 39 | 8 | END | 8 |
| 41 | 7 | START | 7 |
| 50 | 7 | START | 7 |
| 69 | 6 | END | 6 |

## Out of scope

No changes to `BridgeBuild`, scheduler, history framework, pier/cap geometry, roads, persistence, write budget increase, wing/stepped/fill/water abutments.
