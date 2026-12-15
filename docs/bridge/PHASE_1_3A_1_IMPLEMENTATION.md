# Phase 1.3A.1 Straight Wall Abutments — Implementation

Baseline: `ca16f2b` (1.2B pier/wave/recovery frozen). Scope: **STRAIGHT_WALL only**, dry land.

## Architecture

| Piece | Role |
|---|---|
| `AbutmentSpec` on `Section` | Optional; null / `NONE` = disabled (legacy Gson) |
| `Role.ABUTMENT_BODY` | Material when abutments enabled |
| `BridgeAbutments` | Inward geometry, dry `Land.probe` sampling, body writes |
| `BridgePlanner.Layout.finish` | Appends abutment writes into the same plan after deck / with pier append |
| `Snapshot.abutments` | Ground map + height ranges; `withAbutments` folds digest into plan key |
| `BridgeSupports.waves` | Abutment layers → pier layers → caps → upper |
| `BridgeBuild` / recovery | Unchanged index space; abutment ground in `verify` / `safe` / `supportsFor` / `admit` |

## Geometry rules

- User **START** = `(x1,z1)`, **END** = `(x2,z2)`; reverse path swaps physical ends with user endpoints.
- Thickness extends **inward** via `SlabPlanner.support` inset stations; span length unchanged.
- Top Y = bearing underside (`elevation - thickness - girderHeight`); bottom Y per column from terrain.
- Rejects: deck/girder detachment, twin single-girder contact, pier/cap overlap, start/end mutual overlap, fluids, protected, unloaded chunk, depth/budget.

## UI

Design: enable, placement (START/END/BOTH), type (STRAIGHT_WALL; wing/stepped labeled later), width, depth, auto-height note.  
Components: `ABUTMENT_BODY` when enabled.  
Generate: abutment block/column counts and start/end height ranges.  
Canvas + profile sketches show end walls under the deck.

## Out of scope (stop line)

Wing/stepped abutments, cut/fill, underwater abutments, foundations, railings, curves, unequal spans, road auto-bridge, budget increase, scheduler/history rewrite.

## 1.2B pre-release (not blocking 1.3A.1)

Undo settle match, unconfirmed cross-command, empty `isFullSuccess` retry UI remain pre-release checklist items from 1.2B acceptance.
