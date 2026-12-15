# Phase 1.3A.1 Straight Wall Abutments — Acceptance

Straight-wall dry abutments only. 1.2B pier/wave/recovery frozen. No wing/stepped/fill/water abutments.

Hotfix: see [`PHASE_1_3A_1_HOTFIX.md`](PHASE_1_3A_1_HOTFIX.md) (P0 wave Y-bounds, end geometry, canvas outline, twin contact).

## Scope check

| Item | Status |
|---|---|
| `AbutmentSpec` / `Role.ABUTMENT_BODY` / persistence | Implemented |
| Inward START/END/BOTH exact along ranges + reverse | Hotfixed |
| Per-column dry terrain; no excavate/fill | Implemented |
| Single plan + body-only abutment→pier→cap→upper waves | Hotfixed |
| Design / Components / Generate / mid-span & bridge-head UI | Hotfixed |
| A381–A410 | Implemented |
| Wing / stepped / water abutments | Out of scope |

## Tests

| ID | Focus |
|---|---|
| A381 | Abutment off → hash/writes unchanged |
| A382–A384 | Slab BOTH / box bearing / twin both girders (strict) |
| A385–A386 | START only / END only |
| A387 | Path reverse semantics |
| A388–A389 | Diagonal + negative/fractional ends |
| A390 | Variable column heights |
| A391–A394 | Overlap / water-protected / chunk-depth-budget rejects |
| A395 | Legacy JSON + new field persist |
| A396 | Preview == construct writes |
| A397–A398 | Lag delayed build/undo/redo + partial Command history |
| A399–A403 | containsBody / upper waves / unique membership / mixed delayed |
| A404–A408 | Depths 1–8 / fractional ends / twin reject / BOTH reverse / outline |
| A409–A410 | Full delayed history / partial Command redo |

## Commands

```text
./gradlew.bat test --tests "com.plot.plugin.bridge.*"
./gradlew.bat test
./gradlew.bat build
./gradlew.bat runServerSmoke
./gradlew.bat runGameTest
```

| Command | Result |
|---|---|
| bridge `*` tests | 通过（含 A381–A410） |
| `test` | 通过 |
| `build` | 通过 |
| `runServerSmoke` | 通过 |
| `runGameTest` | 通过（17/17） |

## Verification modes

| Mode | Status |
|---|---|
| Automatic JUnit (`AbutmentDesignerTest` A381–A410) | Required for hotfix |
| GameTest 17/17 | Required |
| Minecraft client manual (abutment waves + canvas) | **Not replaced by CI** |

## Stop line

Phase 1.3A.1 hotfix complete when the commands above pass. Do not start wing/stepped/fill abutments in this change set.
