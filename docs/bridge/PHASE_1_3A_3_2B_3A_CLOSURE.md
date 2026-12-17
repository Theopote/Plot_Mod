# Phase 1.3A.3.2B.3A — Closure

**Status:** Lifecycle integration complete. **User dig construct remains frozen.**

## Verification

| Gate | Result |
|---|---|
| Bridge JUnit (`com.plot.plugin.bridge.*`) | Pass |
| ApproachDesignerTest H530–H548 | Pass |
| GameTest | 19/19 pass |

## Core files

- `BridgeApproachExcavation` — neighbor baselines on `ColumnEvidence`
- `BridgeApproachPlanner` — `cutColumns`, consistency assert, phase verify
- `BridgeSupports.waves` — CUT top-down + exact cover
- `BridgeBuild` — eligibility freeze; `executeLifecycleForTest`
- `BridgePlacementPlan` — `isEligibleForConstruction` / `hasFormalCuts`
- `BridgePreview` / `BridgeCutOutlineStore` — AIR-only outlines + key/token
- `BridgePanel` — construct disabled when cuts present

## Not done (3.2B.3B)

- Unfreeze user dig construct
- Client buried-outline playtest
- Material admission expansion (grass etc.)
- Attached-block neighbor policy beyond fluid/gravity

**Stop here — do not start 3.2B.3B automatically.**
