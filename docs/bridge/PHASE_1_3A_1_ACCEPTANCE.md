# Phase 1.3A.1 Straight Wall Abutments — Acceptance

Straight-wall dry abutments only. 1.2B pier/wave/recovery frozen. No wing/stepped/fill/water abutments.

## Scope check

| Item | Status |
|---|---|
| `AbutmentSpec` / `Role.ABUTMENT_BODY` / persistence | Implemented |
| Inward START/END/BOTH geometry + reverse | Implemented |
| Per-column dry terrain; no excavate/fill | Implemented |
| Single plan + abutment→pier→cap→upper waves | Implemented |
| Design / Components / Generate / canvas / profile | Implemented |
| A381–A398 | Implemented |
| Wing / stepped / water abutments | Out of scope |

## Tests

| ID | Focus |
|---|---|
| A381 | Abutment off → hash/writes unchanged |
| A382–A384 | Slab BOTH / box bearing / twin both girders |
| A385–A386 | START only / END only |
| A387 | Path reverse semantics |
| A388–A389 | Diagonal + negative/fractional ends |
| A390 | Variable column heights |
| A391–A394 | Overlap / water-protected / chunk-depth-budget rejects |
| A395 | Legacy JSON + new field persist |
| A396 | Preview == construct writes |
| A397–A398 | Delayed build/undo/redo + partial history indices |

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
| bridge `*` tests | 通过（含 A381–A398） |
| `test` | 通过 |
| `build` | 通过 |
| `runServerSmoke` | 通过 |
| `runGameTest` | 通过（17/17） |

## Stop line

Phase 1.3A.1 complete when the commands above pass. Do not start wing/stepped/fill abutments in this change set.
