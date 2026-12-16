# Phase 1.3A.3.2B.1 — Excavation Admission Closure

**Baseline:** `77ee24d`. **Still analysis-only** — `approach_cut` construct freeze retained; no AIR writes / Ghost dig / BridgeBuild cut waves.

## Closed defects

| ID | Fix |
|---|---|
| P1-01 | `surfaceBaseline` at W−1; `foundationBaseline` at W−2; cavity/fluid/unsafe foundation → `excavation_foundation` |
| P1-02 | Excavation-only `BridgeSite.excavationClearableAt` / `excavationNeighborHazardAt`; Land path uses exact gravity ids (no `contains("sand")`) |
| P1-03 | Neighbor probes: 4-horizontal + G+1 + edge G+1/top-of-clear; lava / waterlogged / FallingBlock |
| P1-04 | Local UNSAFE columns when `allowExcavationAnalysis` (pier_water / pier_blocked / no_ground); global fail for chunk / budget / world / AUTO |
| P1-05 | Elevation: `gTop > top` → fill blue; `gTop < top` → excavation safety color; end×station cache |
| Over-depth | `CutDepth > 4` → `OVER_DEPTH` with zero `[W,G]` probes |
| Digest | Stable-ordered clears + baselines + verdicts via `digestFragment` |

## Evidence contract

- Clears closed `[W, G]`; pave S=`W−1` never cleared; foundation `W−2` required for SAFE
- Golden: G=67, W=64 → clears `{64..67}`, pave 63, foundation 62
- Formal `planEnd` still throws `approach_cut` for CUT

## Tests

| Gate | Coverage |
|---|---|
| H507–H522 | Strengthened (round-trip, XYZ, fluids, W−1/W−2, conflict clears empty, reverse XYZ, exact counts, shared budget analyze, plan refuse) |
| H523–H529 | Foundation cavity; neighbor hazards; sandstone OK; reach refuse; over-depth zero probes; elev colors + end isolation; digest state-sensitive |
| GameTest A507 | Foundation / sandstone / neighbor lava + byte-compare world immutability |

## CI (this closure)

| Gate | Result |
|---|---|
| `ApproachDesignerTest` (H449–H529) | PASS |
| `gradlew test build` | PASS |
| `runServerSmoke` | `PLOT_SERVER_SMOKE_PASS` |
| `runGameTest` | **19/19** (includes A507) |

## Stop line

**3.2B.1 admission is closed.** Formal Placement Plan / Ghost continues in [PHASE_1_3A_3_2B_2_IMPLEMENTATION.md](PHASE_1_3A_3_2B_2_IMPLEMENTATION.md). Construct dig still frozen until 3.2B.3.
