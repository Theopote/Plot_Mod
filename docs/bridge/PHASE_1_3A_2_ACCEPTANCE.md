# Phase 1.3A.2 Acceptance — Wing & Stepped Abutments

## Scope

| Item | Status |
|---|---|
| `WING_WALL` / `STEPPED` + WingSpec / StepSpec | Implemented |
| Per-column `topY` occupancy | Implemented |
| Design UI type + params | Implemented |
| W421–W438 | Implemented |
| Bridgehead cut/fill | Out of scope |

## Tests

| ID | Focus |
|---|---|
| W421–W422 | Legacy straight + type persistence |
| W423–W428 | Wings: 0°, angle, connect, no mid-fill, reverse/BOTH |
| W429–W432 | Steps: tops, no float, occupancy, waves |
| W433–W435 | Pier mix / rejects / Ghost==construct |
| W436–W438 | Lag history + CommandService |

Keep A415 / A416.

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
| bridge `*` | 通过（含 W421–W438、A381–A420） |
| `test` | 通过 |
| `build` | 通过 |
| `runServerSmoke` | 通过 |
| `runGameTest` | 通过（17/17） |

## Stop line

Stop at 1.3A.2. Do not start bridgehead terrain transition (1.3A.3).
