# Phase 1.3A.3.2B.3A — Acceptance

## Check matrix

| Dimension | Conclusion |
|---|---|
| Formal cut evidence on Terrain | Pass — `cutColumns` with S/F/neighbors |
| AIR == cutKeys == cutBaselines | Pass — refuse on mismatch |
| CUT in construction waves | Pass — top-down; exact cover |
| Phase-aware verify | Pass — PRE/IN_PROGRESS/POST cut semantics |
| Ghost honesty | Pass — no cutKey compensation |
| Unified construct freeze | Pass — start/startOwned/Runtime.build |
| UI preview-only for cuts | Pass — construct disabled |
| Undo/redo via same plan | Pass — test harness `executeLifecycleForTest` |
| User dig open | **Not opened** (frozen) |

## 3.2B.3B unfreeze preconditions

1. GameTest world: full cut construct + undo/redo under real chunks.
2. Client: cut outlines visible when buried; clear on world/dim/designer close.
3. Neighbor attached-block conservative policy (torches/plants) reviewed.
4. Material admission (e.g. grass) reviewed only after safety loop closed.
5. Explicit product decision to remove `isEligibleForConstruction` cut refuse.

## Residual risks

- Outline depth-test / first-person visibility needs client playtest.
- Attached blocks outside cutKeys may pop on real dig (conservative admit until then).
- H547 uses isolated scheduler Access, not full `BridgeRuntime` UI path (intentionally frozen).
