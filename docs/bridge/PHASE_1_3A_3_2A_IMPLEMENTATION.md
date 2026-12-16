# Phase 1.3A.3.2A — Approach Surface & Limited Fill

**Status: CLOSED.** Gap matrix: [FINAL_CLOSURE](PHASE_1_3A_3_2A_FINAL_CLOSURE.md).

Baseline: `85ea672` (hotfix over `fb550bc` surface/fill admission). Frozen: abutment formal geometry, stepBand approach raster, walk-Y / net-fill helpers, `BridgePreview` / `BridgeBuild` / scheduler / CommandService history.

## Delivered

| Area | Implementation |
|---|---|
| A — Admission | `CLEARANCE=2`; `T==W` → `OWNED_BY_ABUT`; any `prepare` fail → `geometry_unavailable` without terrain; surface + clearance vs `WorldBounds` |
| B–F — Planner | [`BridgeApproachPlanner`](../../src/main/java/com/plot/plugin/bridge/BridgeApproachPlanner.java) appends after abutments in `Layout.finish`; role-keyed XYZ occupancy; flush pave; limited fill; CUT/step refuse; no forward AIR |
| C — Ownership | Occupancy from emitted writes; deck/girder/pier/cap/abut win; approach never overwrites |
| G — Materials | `Role.APPROACH_SURFACE` / `APPROACH_FILL`; `ApproachSpec.paveSurface` (default true); surface inherits deck; fill default `stone_bricks` |
| H–J | Shared ProbeBudget caps; Snapshot `withApproach` + fill waves + **surface wave** before pier/cap/upper; approach-first `safe`/`admit`/`verify`/`stageReady`; undo via existing BridgeBuild |
| K — UI / elev | Components materials + pave; Generate formal approach counts; ElevY computed before deck draw; diagnostic map for approach codes |
| Lifecycle 2 | Flush-pave settle ground; surface target AIR/baseline; `abutSupport`; whole-wave `stageReady`; unique `reusedBlocks` — [LIFECYCLE_HOTFIX_2](PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_2.md) |
| Lifecycle 3 | `approachVerify` skips unbuilt `abutSupport`; flush-pave settle by exact BlockState (not `SUPPORT_GROUND`); SyncServerPlacement null-baseline; H503 + real A503 destroy — [LIFECYCLE_HOTFIX_3](PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_3.md) |
| Lifecycle 4 | A503/H503 control vs destroy (AIR fill target); SyncServerPlacement unchanged≠success; strict PROTECTED pave — [LIFECYCLE_HOTFIX_4](PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_4.md) |
| Lifecycle 5 | Deck before CUT; abut CUT before NONE; ABUT_CONFLICT before CUT; H503 abutSupportOk; H504–H506 — [LIFECYCLE_HOTFIX_5](PHASE_1_3A_3_2A_LIFECYCLE_HOTFIX_5.md) |

## Caps (shared)

| Budget | Limit |
|---|---|
| Formal writes | 8,192 |
| Probe reads | 12,288 |
| Terrain columns | 256 |
| Max depth | 96 |

## Stop line

**Phase CLOSED.** No excavation / AIR clears. Do not start 1.3A.3.2B.
