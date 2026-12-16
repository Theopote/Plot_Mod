# Phase 1.3A.2 Geometry & Preview Closure

Baseline: `606418f`. Orthogonal width/thickness and EndFrame retained. This closure fixes diagonal step radical bounds, unifies wing arm+connection geometry, and rewrites theory elevation to one `L_view` scale.

## P1-01 — Diagonal step rational bounds

`SlabPlanner.stepBand` uses raw Alignment `D` and radical Cuts (same core as `endRect`), not outline-renormalized unit vectors.

Golden `(0,0)→(30,40)`, width 2, depth 1, run 2 START: production steps do **not** occupy `X ≤ -3` (no `(-3,-1)` / `(-3,-2)`). Covered by W443 / W445.

`endRect` / A415 / A416 unchanged.

## P1-02 — WingGeom

`WingGeom` = wing-axis arm + bounded 1-cell outward connection band. Raster and canvas outlines both consume arm + band. Length remains along the wing axis; band is not part of length. 0° thickness and 4-neighbor BFS retained (W440 / W446).

## P1-03 / P1-04 — Elevation

`BridgePanel.elevationLayout`: `L_view = bridgeLength + E_start + E_end`, one horizontal scale for deck/piers/body/extensions. STEPPED tops use `i × rise` with shared Y scale. Wing elevation top flush with body (`y+6`). Reported bridge length stays deck-only (W447).

## UI

- Plan-time abutment column count near abutment controls (no per-frame world reads).
- `WingSpec.angleDeg` kept as float in the panel (`ImFloat`) — no silent integer round-trip on load.

## Tests

| ID | Focus |
|---|---|
| W424 | Diagonal flared wings vs independent clip |
| W429 | Per-step XYZ span + topY |
| W442–W444 | Multi-path wing clip, step envelope, translate XYZ, arm+band outlines |
| W445 | Diagonal step rational golden |
| W446 | Wing band in canvas outlines |
| W447 | L_view / rise layout |
| W448 | Mid-build cancel; history records successes only |

Independent oracle builds frames from Alignment + `endOutline` snap — not `BridgeAbutments.endFrame`.

## Freeze

Phase 1.3A.2 abutment shaping core is frozen. Next: 1.3A.3 bridgehead transition (not started here).
