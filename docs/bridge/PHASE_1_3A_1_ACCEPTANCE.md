# Phase 1.3A.1 Straight Wall Abutments — Acceptance

Straight-wall dry abutments only. 1.2B pier/wave/recovery frozen. No wing/stepped/fill/water abutments.

Hotfix: see [`PHASE_1_3A_1_HOTFIX.md`](PHASE_1_3A_1_HOTFIX.md). Precision closure: [`PHASE_1_3A_1_PRECISION_CLOSURE.md`](PHASE_1_3A_1_PRECISION_CLOSURE.md).

## Scope check

| Item | Status |
|---|---|
| `AbutmentSpec` / `Role.ABUTMENT_BODY` / persistence | Implemented |
| Cardinal endpoint±depth + diagonal `endRect` SAT | Precision closure |
| Shared `ProbeBudget` + Layout `Footprint` reuse | Precision closure |
| Per-column dry terrain; no excavate/fill | Implemented |
| Single plan + body-only abutment→pier→cap→upper waves | Hotfixed |
| Design / Components / Generate / mid-span & bridge-head UI | Hotfixed |
| A381–A414 | Implemented |
| Wing / stepped / water abutments | Out of scope |

## Orthogonal float counterexamples (before → after)

| Case | Before (ratio ceil) | After |
|---|---|---|
| L22/d7 END | along span 8 | 7 |
| L25/d7 START | along span 8 | 7 |
| L39/d8 END | along span 9 | 8 |
| L41/d7 START | along span 8 | 7 |
| L50/d7 START | along span 8 | 7 |
| L69/d6 END | along span 7 | 6 |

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
| A399–A403 | containsBody / upper waves / unique membership / lag on variable ground |
| A404–A408 | Exact depth span X/Z/reverse / positive-area ref / twin reject / outline |
| A409–A410 | Own mixed lag history / CommandService cursor settle |
| A411–A414 | Float counterexamples / diagonal SAT / shared budget / outline≡Footprint |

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
| bridge `*` tests | 通过（含 A381–A414） |
| `test` | 通过 |
| `build` | 通过 |
| `runServerSmoke` | 通过 |
| `runGameTest` | 通过（17/17） |

## Verification modes

| Mode | Status |
|---|---|
| Automatic JUnit (`AbutmentDesignerTest` A381–A414) | Required |
| GameTest 17/17 | Required |
| Minecraft client manual (abutment waves + canvas) | **Not replaced by CI** |

## Stop line

Phase 1.3A.1 precision closure complete when the commands above pass. Do not start wing/stepped/fill abutments in this change set.
