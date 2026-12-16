# Phase 1.3A.3.2B.1 — Acceptance

## Scope

Read-only limited excavation admission for bridgehead approaches. Construct remains refused for CUT columns.

## Checklist

| Item | Expect |
|---|---|
| Default / old JSON | `allowExcavation=false` |
| Flag off | Same cut estimates + `approach_cut` refuse as 3.2A |
| G=67 W=64 | 4 clear Ys `{64..67}`; S=63 not cleared |
| Depth 5 | `OVER_DEPTH` |
| Natural snapshot | Full BlockState strings on clears |
| Protected / fluid / cavity / missing S support | `UNSAFE` with coded reason |
| Deck shared end | Not excavatable clears |
| Abut conflict | `STRUCTURE_CONFLICT`, not SAFE |
| START/END/BOTH | Independent demand |
| ProbeBudget | Shared; overflow → `terrain_budget` |
| Stamp | Flag/length/world invalidate cache |
| Formal plan | Still `approach_cut`; world write count 0 |
| GameTest A507 | classify dirt/bricks/sand/cavity; SAFE then UNSAFE; no dig |

## CI (this round)

| Gate | Result |
|---|---|
| `ApproachDesignerTest` (H449–H522) | PASS |
| `gradlew test build` | PASS |
| `runServerSmoke` | `PLOT_SERVER_SMOKE_PASS` |
| `runGameTest` | **19/19** (includes A507) |

## Stop line

No 3.2B.2 until this acceptance is green. Analysis-only; construct dig still frozen.
