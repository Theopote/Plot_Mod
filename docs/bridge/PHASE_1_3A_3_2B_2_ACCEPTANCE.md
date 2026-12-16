# Phase 1.3A.3.2B.2 — Acceptance

## Scope

Formal approach excavation enters the unique `BridgePlacementPlan` with AIR writes + cutKeys evidence and clear Ghost outlines. Construct of excavating plans is refused.

## Checklist

| Item | Expect |
|---|---|
| Restorable-aligned admission | Production clearable ≡ stable/restorable; grass/dirt special classes refuse |
| Elev scale | Missing ground never skews Y range |
| Local refuse walk Y | Uses station target after `stationWalkYs` |
| AUTO outer fail | Explicit `approach_target` (no silent median) |
| Flag off | `approach_cut` unchanged |
| Flag on SAFE | AIR writes for `[W,G]`; S/W−2 not in cutKeys |
| All-or-nothing | Any UNSAFE/OVER_DEPTH/conflict refuses whole plan |
| Ghost | Outlines ≡ cutKeys; solids exclude AIR; clear on cancel |
| Build | `excavation_build_not_available`; world writes 0 |
| H530–H544 | Registered and green |
| GameTest | Shared static admission + A507 immutability |

## CI (this round)

| Gate | Result |
|---|---|
| `ApproachDesignerTest` (H449–H544) | PASS (96 tests) |
| `gradlew test build` | PASS |
| `runServerSmoke` | `PLOT_SERVER_SMOKE_PASS` |
| `runGameTest` | **19/19** |

## Stop line

**No 3.2B.3** until accepted. Preview digs only; construct dig frozen.
