# Phase 1.3A.3.1 Acceptance

Closure: see [`PHASE_1_3A_3_1_CLOSURE.md`](PHASE_1_3A_3_1_CLOSURE.md).

## Prefixed UI (prior)

| ID | Result | Notes |
|---|---|---|
| A1 / W447 | PASS | Rise tops via fixed REF; last step height > 0 |
| A2 | PASS | Layout Footprint cache |
| A3 / W448 | PASS | WingGeom reach; mid-cancel history |

## Walk elevation contract

| Ground block Y | Target walk Y | Correct | Notes |
|---|---|---|---|
| 63 | 64 | NONE | H456 / H468 |
| 64 | 64 | CUT 1 | groundWalk 65 |
| 40 | 64 | FILL Σδ | H457 / H473 blocks > columns |
| 70 | 64 | CUT; sample 70 | H458 / H467 (not truncated at deck) |

`delta = targetWalkY − (groundBlockY + 1)`.

## Per-end & geometry

| ID | Result | Notes |
|---|---|---|
| H451 | PASS | BOTH reverse same cells |
| H452 / H470 | PASS | Inherit span 7; custom 4 exact |
| H453 / H471 | PASS | Diagonal = stepBand oracle |
| H454 / H472 | PASS | First/last stations exact |
| H455 / H469 | PASS | AUTO walk median; dual banks 58 vs 70 |
| H460 / H474 | PASS | Wing/step 3D join; cut-into-body conflict |
| H475 | PASS | `L_view` max(E,A); approach without abut |
| H476 | PASS | Stamp world key without Ghost |

## High / low / flat / dual-bank / wing-step

| Scene | Result |
|---|---|
| High ground block 70 | Sampled 70; AUTO walk 71 |
| Low ground 40 → walk 64 | fillBlocks > fillColumns |
| Flat groundBlock 63 → walk 64 | zero fill/cut |
| BOTH banks 57 / 69 | START 58, END 70 |
| Wing flat join | not blanket ABUT_CONFLICT |
| Wing cut to Y 50 | abutConflict > 0 |

## Stop line

Read-only. No fill/cut writes. No 1.3A.3.2. Client manual acceptance pending.
