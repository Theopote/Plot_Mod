# Phase 1.3A.3.2A — Acceptance

**Status: CLOSED** (flush pave + limited support fill), after Hotfix 5 consistency. See [FINAL_CLOSURE](PHASE_1_3A_3_2A_FINAL_CLOSURE.md).

**Frozen:** no limited excavation / no Phase 1.3A.3.2B.

## Scope

Flush paving + limited support fill into the single `BridgePlacementPlan`. Cut / clearance obstruction / adjacent surface step &gt; 1 → refuse approach construct.

## Hotfix (construction identity)

Approach fill/surface must pass Snapshot `safe` / Runtime `stageReady` **before** pier Y-band logic. See [PHASE_1_3A_3_2A_HOTFIX.md](PHASE_1_3A_3_2A_HOTFIX.md).

Lifecycle Hotfix 2 (flush-pave settle, surface target, `abutSupport`, wave split): [PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_2.md](PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_2.md).

Lifecycle Hotfix 3 (verify↔abutSupport contract, smooth-stone settle, real destroy refuse): [PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_3.md](PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_3.md).

Lifecycle Hotfix 4 (control vs destroy fill refuse authenticity): [PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_4.md](PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_4.md).

Lifecycle Hotfix 5 (deck vs CUT order, abut CUT stats, conflict diagnosis, H503/H504–H506): [PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_5.md](PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_5.md).

Final closure matrix (original `85ea672` P0/P1/Tasks A–L → HEAD): [PHASE_1_3A_3_2A_FINAL_CLOSURE.md](PHASE_1_3A_3_2A_FINAL_CLOSURE.md).

## Tests

- Hardened **H484–H506** (`WorldBackedApproachSite`; H503 = pre-build `verify` with unbuilt `abutSupport`; H504–H506 = deck/CUT/conflict consistency).
- ServerWorld GameTest: `BridgeUnderwaterGameTest.a503_approachPaveFill` — pre-build `verify`, BridgeBuild settle, **destroy built** abutSupport + fill refuse/no overwrite, undo, fence clearance.
- Underwater W344 remains the pier fluid baseline.

## Goldens

| Case | Expect |
|---|---|
| G=48, T=62, W=64 | net fill **2** writes per FILL column (fill + surface) |
| G=60, W=64, t=2 | fill 61–62, surface 63; `safe` + approach fill wave |
| G=48, T=64, W=64 | `OWNED_BY_ABUT` |
| G=48, W=49, T=60, Δ=0 | `ABUT_CONFLICT` |
| CUT columns | formal `plan()` throws `approach_cut` |
| Clearance obstacle in `[W,W+2)` | formal `plan()` throws `clearance` |
| Approach off | writes unchanged |

## Manual client

- Preview Ghost XYZ matches formal plan for admitted pave/fill.
- Generate shows formal approach fill / pave / reused counts (estimates labeled separately).
- Undo restores paved surface BlockState; fill undo removes only this job’s blocks.
- Dirty Design params still block Generate construct until applied.

## Stop line

Phase 1.3A.3.2A is **closed**. Do not start limited excavation or 1.3A.3.2B without a new approved plan.
