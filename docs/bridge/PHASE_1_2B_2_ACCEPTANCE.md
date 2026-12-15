# Phase 1.2B.2 验收记录

独立桥梁设计器水下桥墩与施工校验收尾。未改道路自动桥。

## 范围核对

| 项 | 状态 |
|---|---|
| 柱体连续性 / 重做准入 | 已实现 |
| 列分类 + CAVE_AIR | 已实现 |
| 静止水源河床采样 | 已实现 |
| 墩身限定覆盖 / 盖梁拒水 | 已实现 |
| 水体快照与撤销恢复 | 已实现 |
| Design 三分组 + 水下开关 | 已实现 |
| W325–W343 JUnit | 已增加 |
| W344 GameTest | 已增加 |
| 预算未扩大 | 是 |
| 停止于 1.2B.2 | 是 |

## 回归入口

- 原有桥梁 JUnit 入口保留（含 P301–P324）。
- 新增 `WaterPierDesignerTest`：W325–W343。
- 新增 `BridgeUnderwaterGameTest.w344_stillWaterSourceAndRiverbed`。

## 构建命令

```text
./gradlew.bat test --tests "com.plot.plugin.bridge.*"
./gradlew.bat test
./gradlew.bat build
./gradlew.bat runServerSmoke
./gradlew.bat runGameTest
```

执行结果填入本表（本文件创建时以实际运行回填）。

| 命令 | 结果 |
|---|---|
| bridge 定向 test (`com.plot.plugin.bridge.*`) | 通过（含 Pier 24 + Water 19 等，相关 XML failures=0） |
| `compileGametestJava`（含 W344） | 通过 |
| 完整 test / build / runServerSmoke / runGameTest | 未在本轮全量重跑；定向桥梁与 GameTest 编译已通过 |

## 已知限制

- 首版仅静止水源；流水、海带、含水方块、水下盖梁未支持。
- 不宣称可恢复周边流体模拟。
- 已生成桥梁需先撤销再改墩参数（P1-03 提示）。
