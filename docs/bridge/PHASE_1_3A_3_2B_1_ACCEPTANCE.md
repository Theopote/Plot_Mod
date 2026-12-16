# Phase 1.3A.3.2B.1 — Acceptance

## Scope

Read-only limited excavation admission for bridgehead approaches. Construct remains refused for CUT columns.

**Admission closure:** [PHASE_1_3A_3_2B_1_CLOSURE.md](PHASE_1_3A_3_2B_1_CLOSURE.md).

## Checklist

| Item | Expect |
|---|---|
| Default / old JSON | `allowExcavation=false`; true round-trips |
| Flag off | Same cut estimates + `approach_cut` refuse as 3.2A |
| G=67 W=64 | 4 clear Ys `{64..67}`; S=63 / foundation 62; exact XYZ |
| Depth 5 | `OVER_DEPTH` with zero `[W,G]` probes |
| Natural snapshot | Full BlockState strings on clears + baselines |
| Protected / fluid / cavity / missing S / foundation | `UNSAFE` with coded reason |
| Sandstone | Not gravity false-positive |
| Deck shared end | Not excavatable clears |
| Abut conflict | `STRUCTURE_CONFLICT`, clears empty |
| START/END/BOTH | Independent demand; reverse XYZ parity |
| ProbeBudget | Shared analyze path; overflow → `terrain_budget` |
| Stamp / digest | Flag/length/world + state-sensitive digest |
| Elev UI | fill vs cut color swap; end×station isolation |
| Formal plan | Still `approach_cut`; world write count 0 |
| GameTest A507 | foundation / sandstone / neighbor lava; byte-compare immutability |

## CI (admission closure)

| Gate | Result |
|---|---|
| `ApproachDesignerTest` (H449–H529) | PASS |
| `gradlew test build` | PASS |
| `runServerSmoke` | `PLOT_SERVER_SMOKE_PASS` |
| `runGameTest` | **19/19** (includes A507) |

## Stop line

**3.2B.1 closed.** See [3.2B.2](PHASE_1_3A_3_2B_2_IMPLEMENTATION.md) for formal plan/Ghost. Construct dig still frozen until 3.2B.3.
