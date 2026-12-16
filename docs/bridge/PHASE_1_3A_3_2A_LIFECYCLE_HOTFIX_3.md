# Phase 1.3A.3.2A — Lifecycle Correctness Hotfix 3

**Baseline:** `68e1a59`. No excavation / no 1.3A.3.2B. Focus: real build-entry state contract.

## Defects fixed

| ID | Fix |
|---|---|
| P0 verify↔abutSupport | `approachVerify` no longer requires planned `abutSupport` XYZ to already exist. Pre-build AIR for abutment body stays in `Snapshot.verify`. `approachSafe` / `approachStructureIntact` still enforce real abut materials after they land. |
| P0 smooth-stone settle | `approachGroundOk` flush-pave path matches exact `surfaceMaterial` BlockState — does **not** require `Kind.SUPPORT_GROUND` (artificial pave is `PROTECTED` in production `BridgeSite.classify`). |
| P1 SyncServerPlacement | `baseline == null` → no write; records `failed` / `cancelled`; still chains waves synchronously. |
| P1 A503 | Pre-build `verify`; destroy **built** abutSupport; fill refuse without overwrite. |
| P1 H499 | Queue mutate before first `tickForTest`; smooth-stone settle + gold integrity fail; precise history cursor. |
| P1 H501 / H500 | Full original BlockState restore on undo; H503 pre-build verify + destroy refuse. |

## Acceptance matrix

- [x] Unbuilt abut + approach → `snapshot.verify` succeeds
- [x] Abutments placed → approach structure deps OK
- [x] Destroy real abutSupport → fill `safe` refuses / no overwrite
- [x] DIRT flush pave → SMOOTH_STONE settle OK
- [x] SMOOTH_STONE → GOLD → integrity fail
- [x] Queued mutate of surface target → no overwrite
- [x] Full undo restores originals
- [x] Full redo restores target materials

## Stop line

Freeze at 1.3A.3.2A once UI build + flush pave settle + abut destroy refuse + undo/redo pass. No excavation.
