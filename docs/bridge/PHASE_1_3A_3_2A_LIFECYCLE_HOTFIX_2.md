# Phase 1.3A.3.2A — Lifecycle Correctness Hotfix 2

**Baseline:** `91f1532`. Freeze abutment geometry, `BridgeBuild` / scheduler / CommandService, budgets. **No excavation / no 1.3A.3.2B.**

## Defects fixed

| ID | Fix |
|---|---|
| P0-A | `approachGroundIntact` / admit / supportsFor: flush-paved columns require `surfaceMaterial` at ground Y after pave; other columns keep original `Ground.state`. Pre-build `approachVerify` still demands original soil. |
| P0-B | `approachSafe` surface target: `paveBaselines` exact BlockState match, else must be AIR (same severity as fill clearance). |
| P0-C | `Terrain.abutSupport` XYZ→material from plan-time occupancy; enforced in safe / admit / structureIntact. |
| P1-D | `stageReady` early-out only when **every** upcoming write is approach fill/surface. |
| P1-E | `reusedBlocks = reusedKeys.size()` only (no EndStats double-count). |
| Wave split | Approach **surfaces** get their own wave after fill and before pier/cap/upper. Sharing the deck upper wave made `stageReady` require `structureIntact` before surfaces existed → abort. |

## Tests

- `WorldBackedApproachSite` in `ApproachChecks` (single map for probe / Looking / Access.before).
- H484–H502 hardened; H488 uses wing join (landward overlap) for golden fill@62 + surface@63 + `abutSupport`.
- Async surface-target mutate refuse covered in H499.
- GameTest `BridgeUnderwaterGameTest.a503_approachPaveFill`: `BridgeBuild` on ServerWorld Land/Access via **sync checked placement** (dedicated GameTest cannot load client-only `BlockPlacementScheduler`/`ClientTickEvents`) — pave/fill, settle, undo restore, fence clearance, abut-support destroy refuse. JUnit keeps real `BlockPlacementScheduler` + `WorldBackedApproachSite`.

## Stop line

Satisfied under [FINAL_CLOSURE](PHASE_1_3A_3_2A_FINAL_CLOSURE.md). No excavation / 1.3A.3.2B.
