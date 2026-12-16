# Phase 1.3A.3.1 — Bridgehead Approach Design & Terrain Analysis

Baseline: abutment formal geometry (`endRect` / `stepBand` / `WingGeom`) frozen from 1.3A.2. This phase ships Task A UI fixes, optional `ApproachSpec`, local approach geometry, and **read-only** terrain analysis. No fill/cut writes, no approach construct, no 1.3A.3.2.

## Task A — Prefixed UI fixes

### A1 — Rise Y-scale

`BridgePanel.stepElevationTops(count, rise, REF_ABUT_HEIGHT, ELEV_SPAN_PX)` uses fixed reference height 16 and span 28 px. Rise is **not** in the denominator; different rise → different tops; last step retains positive height (W447).

### A2 — Layout Footprint cache

`diagnose` caches `BridgePlanner.Layout` with `GeometryInput`. Abutment column count reads `cachedLayout.abutments()` only — no per-frame `BridgeAbutments.prepare`.

### A3 — Wing extension from WingGeom

`BridgeAbutments.wingLandwardReach` projects all arm+band outline corners onto the path outward axis. Theory `extensionWorld` uses that reach (formal cells unchanged).

### W448

Mid-cancel CommandService path uses production-like `structureIntactFor` / `admit`; final world equals recorded successes.

## Task B — ApproachSpec

Optional on `Section` (null / `NONE` = off). Fields: placement, length 4–32, widthMode INHERIT_DECK|CUSTOM, targetMode AUTO_TERRAIN|MANUAL. `BridgeStore` strips null approach; legacy JSON loads disabled. Disabled → plan writes / PlanKey unchanged (H449/H450).

## Task C — BridgeApproach

Package-private landward band from deck end (deck width by default). START/END user-path semantics; BOTH reverse → same physical cells. Orthogonal + diagonal; not added to `BridgePlacementPlan.writes`.

## Task D–F — BridgeApproachAnalysis

Read-only: sample via `Land` / `ProbeBudget` (caps unchanged), linear→integer stepped profile, classify NONE/FILL/CUT/ABUT_CONFLICT/UNSAFE with **counts only**. Stamp: bridge id, revision, alignment, approach params, world key, digest (H464).

## Task G–I — UI & caches

Design: bridgehead approach group. Generate: “Read approach terrain” — no approach construct button. Canvas: blue-gray platform; muted brown fill / orange cut / red conflict. Elevation: `L_view` includes approach pads; deck length reported separately from approach length. Geometry cache (params→outlines) vs analysis cache (explicit sample).

## Stop line

No earthwork writes, no approach construct scheduler, no 1.3A.3.2.
