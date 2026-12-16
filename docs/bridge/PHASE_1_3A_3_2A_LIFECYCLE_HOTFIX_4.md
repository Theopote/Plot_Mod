# Phase 1.3A.3.2A — Lifecycle Correctness Hotfix 4

**Baseline:** `b9eec8c`. Test authenticity only — no new planner features, no excavation.

## Defects fixed

| ID | Fix |
|---|---|
| A503 / H503 false positive | Control vs destroy: restore dependent fill target to **AIR**, assert `safe` true with abutSupport intact, then destroy that support and assert `safe` false + no writer. Dependency pair required (not first abut key / optional skip). |
| SyncServerPlacement unchanged | Match production: already-correct baseline increments `unchanged` only — **not** `successfulWriteIndices`. |
| H499 PROTECTED assert | Require `probe.kind() == PROTECTED` after smooth-stone pave (no tautology). A503 uses production `BridgeSite.classify`. |

## Stop line

Re-run JUnit + GameTest + smoke. Then close 1.3A.3.2A lifecycle if green. Still no 1.3A.3.2B.
