# Phase 1.2B Recovery Closure

Baseline: `b16c756` (gate fixes on Recovery Closure). Stop at 1.2B — no abutments / 1.3.

## Verdict

Normal construction / redo / undo waves stay. Fixed:

1. **`finishReplay` journal** — compact operation index space (`opWrites` parallel success/unconfirmed/baselines); redo targets = applied; undo = originals.
2. **Partial-history settle** — `Snapshot.supportsFor(applied)` (not only remaining `need`); cap-in-history checks cap materials; already-matching historical targets re-checked at settle.
3. **Structure conflict counts** — task abort via `cancelled=true` without inventing placement `failed`.
4. **Upper mid-build `safe`** — occupancy aligned with first-build restorable / `checkColumn`.
5. **W344** — capture pier originals before write; restore **all** pier cells via `BridgeSite.parse` (no skip); assert restored still-water count `> 0` and equals water-overlay pier capture count; bed untouched. Does not claim fluids outside written cells.

## Regressions

| ID | Assert |
|---|---|
| R371 | Partial first-build journal indices match plan |
| R372 | Undo unconfirmed: XYZ + before + air restore target in log |
| R373 | Redo unconfirmed: XYZ + before + build target in log |
| R374 | Load saved journal; conflict positions protected |
| R375 | Pier-only history undo/redo settles OK |
| R376 | Full piers, no caps in history → redo OK |
| R377 | All confirmed + structure conflict → consistent counts |
| R378 | Empty remaining final-checks; structure reject; mid-settle cap strip fails |
| R379 | Preview/build upper occupancy aligned |
| R380 | Cursor −1 after undo / during redo; 0 after settle; world matches history |

## GameTest boundary

W344 runs on **ServerWorld** with synchronous `setBlockState` + tick callbacks. It does **not** cover client-async delayed writers; those stay in JUnit. **Client manual acceptance remains 未完成** — CI/GameTest do not replace 真机.

## Out of scope

Geometry, spans, riverbed, public scheduler/history frameworks, UI/data model, roads, budget, abutments/foundations/railings.
