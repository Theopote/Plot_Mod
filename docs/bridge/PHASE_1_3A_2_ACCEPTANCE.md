# Phase 1.3A.2 Acceptance — Wing & Stepped Abutments (+ Geometry Hotfix)

## Scope

| Item | Status |
|---|---|
| `WING_WALL` / `STEPPED` + WingSpec / StepSpec | Implemented |
| Per-column `topY` occupancy | Implemented |
| Shared `EndFrame` from `endOutline` | Implemented (hotfix) |
| Step width inherits body lateral | Implemented (hotfix P1-01) |
| Wing edge-anchored thickness | Implemented (hotfix P1-02) |
| Stepped elevation preview + one label/end | Implemented (hotfix P1-04) |
| Independent clip oracle | Implemented (hotfix) |
| W421–W448 | Implemented |
| Diagonal step radical bands | Implemented (closure) |
| WingGeom arm+band outlines | Implemented (closure) |
| Unified L_view elevation + rise | Implemented (closure) |
| Bridgehead cut/fill | Out of scope |

## Occupancy (before → after)

### Steps (deck 8 / abut 7 / 2×3×2)

| | Before | After |
|---|---|---|
| Body transverse | 7 | 7 |
| Step transverse | **8** (`±width/2`) | **7** (EndFrame corners) |

### Wings (deck 8 / abut 8 / 0° / thickness 1)

| | Before | After |
|---|---|---|
| Orthogonal thickness | **2** | **1** |

## Tests

| ID | Focus |
|---|---|
| W421–W422 | Legacy straight + type persistence |
| W423–W428 | Wings: 0° thickness, angle, full connect, no mid-fill, reverse/BOTH |
| W429–W432 | Steps: tops/XYZ, forced high-ground reject, occupancy, waves |
| W433–W435 | Pier mix / shared budget / chunk / BridgePreview Ghost |
| W436–W438 | Lag full undo equality + CommandService partial |
| W439–W444 | 7==7, thickness 1, EndFrame, clip oracle, translate/preview |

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
| bridge `*` | 通过（含 W421–W444、A381–A420） |
| `test` | 通过 |
| `build` | 通过 |
| `runServerSmoke` | 通过 |
| `runGameTest` | 通过 |

## Stop line

Stop at 1.3A.2. Do not start bridgehead terrain transition (1.3A.3).
