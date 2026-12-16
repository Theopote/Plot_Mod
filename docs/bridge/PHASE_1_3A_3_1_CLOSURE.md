# Phase 1.3A.3.1 Closure — Terrain Analysis & Approach Contracts

Baseline: `760b898`. Abutment formal geometry remains frozen. Read-only analysis only — no fill/cut construct, no 1.3A.3.2.

## Fixes

| ID | Fix |
|---|---|
| P1-01 | Column-top sampling via `Land.columnTopY`; search down with bridge Kind rules |
| P1-02 | Walk contract: `groundWalkY = groundBlockY + 1`; `delta = targetWalkY - groundWalkY` |
| P1-03 | Per-end `EndAnalysis`; BOTH AUTO medians independent |
| P1-04 | Separate `fillColumns`/`cutColumns` vs `fillBlocks`/`cutBlocks` |
| P1-05 | Approach raster via `SlabPlanner.stepBand` (abutLateral parity) |
| P1-06 | 3D abut join from current `BridgePlanner.prepare`; XZ alone ≠ conflict |
| P1-07 | `L_view = L + max(E,A)`; approach drawn from deck end independently |
| P1-08 | Discrete stations: first = deckWalk, last = targetWalk, monotonic |

## Contracts

- `deckWalkY = floor(elevation)`
- `targetSurfaceBlockY = targetWalkY - 1`
- AUTO_TERRAIN median uses **walk** Y (block+1)
- MANUAL shared target on both ends; finite integer within world height
- Steep: `|ΔY|/length > 0.5` — diagnose only; never change length/deck Y
- Stamp: bridge/revision/alignment/approach + world session\|dim\|instance\|projection

## Golden scenarios

| Scene | Expect |
|---|---|
| Deck 64, groundBlock 63, targetWalk 64 | none / 0 blocks |
| Deck 64, groundBlock 64, targetWalk 64 | cut 1 block/col |
| Ground top 70 above deck | sampled 70; AUTO walk 71 |
| BOTH banks 57 vs 69 block | START walk 58, END walk 70 |
| Deck 7 / custom width 4 | transverse span == 4 |
| Profile 64→56 length 8 | stations[0]=64, [7]=56 |

## Tests

Strengthened H449–H466; added H467–H476. Caps unchanged: 8192 / 12288 / 256 / 96.

## Stop line

No AIR writes, no approach construct, no abutment core rewrite. Client manual acceptance separate.
