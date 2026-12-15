# Phase 1.2B Recovery Closure

Baseline: `4bdbc2b`. Stop at 1.2B — no abutments / 1.3.

## Verdict

Normal construction / redo / undo waves stay. Fixed:

1. **`finishReplay` journal indices** — plan-index success / unconfirmed / baselines, parallel to journaled operation targets (redo = applied; undo = originals). No `0..n-1` over a `HashSet`, no empty success/baseline lists when writes occurred.
2. **Partial-history settle** — `Snapshot.supportsFor(scope)` so pier-only / no-caps history does not require full-bridge `structureIntact`.
3. **Structure conflict counts** — task abort via `cancelled=true` without inventing placement `failed`; partitions stay non-negative and sum to `total`.
4. **Upper mid-build `safe`** — occupancy aligned with first-build restorable / `checkColumn` (stage gates own supports).
5. **W344** — restore via production `BridgeSite.parse` from captured state strings; longer fluid tick window; still-source + bed + pier asserts.

## Regressions

| ID | Assert |
|---|---|
| R371 | Partial first-build journal indices match plan |
| R372 | Undo unconfirmed: pos + before + restore target in log |
| R373 | Redo unconfirmed: log correct |
| R374 | Load saved journal; conflict positions protected |
| R375 | Pier-only history undo/redo settles OK |
| R376 | Full piers, no caps in history → redo OK |
| R377 | All confirmed + structure conflict → consistent counts |
| R378 | Empty remaining redo still final-checks |
| R379 | Preview/build upper occupancy aligned |
| R380 | Multi-wave partial redo moves CommandService cursor only after settle |

Strengthened: C364 (settle conflict after upper), C365 (planned writes only), C368 (parse journal content).

## GameTest boundary

W344 runs on **ServerWorld** with synchronous `setBlockState` + tick callbacks. It does **not** cover client-async delayed writers; those stay in JUnit (`FinalClosureChecks` / `RecoveryClosureChecks`).

## Out of scope

Geometry, spans, riverbed, public scheduler/history frameworks, UI/data model, roads, budget, abutments/foundations/railings.
