# Phase 1.3A.1 Straight Wall Abutments — Acceptance

Straight-wall dry abutments only. 1.2B pier/wave/recovery frozen. No wing/stepped/fill/water abutments.

Hotfix: [`PHASE_1_3A_1_HOTFIX.md`](PHASE_1_3A_1_HOTFIX.md). Precision closure: [`PHASE_1_3A_1_PRECISION_CLOSURE.md`](PHASE_1_3A_1_PRECISION_CLOSURE.md). Rasterization final gate: [`PHASE_1_3A_1_RASTERIZATION_FINAL_GATE.md`](PHASE_1_3A_1_RASTERIZATION_FINAL_GATE.md).

## Scope check

| Item | Status |
|---|---|
| `AbutmentSpec` / `Role.ABUTMENT_BODY` / persistence | Implemented |
| Cardinal endpoint±depth + whole-unit lateral snap | Final gate |
| Diagonal `endRect` full SAT (true X/Z `edge` bounds) | Final gate |
| Shared `ProbeBudget` + Layout `Footprint` reuse | Precision closure |
| Per-column dry terrain; no excavate/fill | Implemented |
| Single plan + body-only abutment→pier→cap→upper waves | Hotfixed |
| Design / Components / Generate / mid-span & bridge-head UI | Hotfixed |
| A381–A420 | Implemented |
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

## Diagonal golden (P1-01)

| Case | Before | After |
|---|---|---|
| (0,0)→(30,40) w7 d1 START | 18 cols incl. (−3,3) | **17** cols; excludes (−3,3) |

## Lateral parity (P1-02) — deck width 8

| Abut width | Actual transverse span |
|---|---|
| 1–8 | equals setting (whole-unit snap) |

## Tests

| ID | Focus |
|---|---|
| A381–A410 | Prior straight-wall / history coverage |
| A411–A414 | Float counterexamples / clip oracle / budget / Footprint |
| A415–A419 | Golden 17 / parity snap / orthogonal / multi-diagonal / translate |
| A420 | Mixed pier/abut construct unchanged |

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
| bridge `*` tests | 通过（含 A381–A420） |
| `test` | 通过 |
| `build` | 通过 |
| `runServerSmoke` | 通过 |
| `runGameTest` | 通过（17/17） |

## Verification modes

| Mode | Status |
|---|---|
| Automatic JUnit (`AbutmentDesignerTest` A381–A420) | Required |
| GameTest 17/17 | Required |
| Minecraft client manual (abutment waves + canvas) | **Not replaced by CI** |

## Stop line

Phase 1.3A.1 rasterization final gate complete when the commands above pass. Straight-wall abutment geometry core is frozen; next functional phase is 1.3A.2 wing/stepped.
