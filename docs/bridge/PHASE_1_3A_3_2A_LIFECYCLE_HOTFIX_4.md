# Phase 1.3A.3.2A — Lifecycle Correctness Hotfix 4

**Baseline:** `b9eec8c`. Test authenticity only — no new planner features, no excavation.

## Defects fixed

| ID | Fix |
|---|---|
| A503 / H503 false positive | Control vs destroy: restore dependent fill target to **AIR**, assert `safe` true with abutSupport intact, then destroy that support and assert `safe` false + no writer. Dependency pair required (not first abut key / optional skip). |
| SyncServerPlacement unchanged | Match production: already-correct baseline increments `unchanged` only — **not** `successfulWriteIndices`. |
| H499 PROTECTED assert | Require `probe.kind() == PROTECTED` after smooth-stone pave (no tautology). A503 uses production `BridgeSite.classify`. |

## Stop line

Lifecycle closed under [FINAL_CLOSURE](PHASE_1_3A_3_2A_FINAL_CLOSURE.md). Still no 1.3A.3.2B / excavation.
