# Phase 1.2B.2 / 1.2B.2.1 验收记录

独立桥梁设计器水下桥墩与施工校验收尾，含 1.2B.2.1 生产施工集成热修。未改道路自动桥；未进入桥台。

## 范围核对

| 项 | 状态 |
|---|---|
| 柱体连续性 / 重做准入 | 已实现 |
| 列分类 + CAVE_AIR | 已实现 |
| 静止水源河床采样 | 已实现 |
| 墩身限定覆盖 / 盖梁拒水 | 已实现 |
| 水体快照与撤销恢复 | 已实现 |
| Design 三分组 + 水下开关 | 已实现 |
| W325–W343 JUnit | 已增加（W338+ 强化） |
| W344 GameTest | 已注册并扩展 |
| U345–U358 热修 | 已增加（`HotfixDesignerTest`） |
| observe / overlay / replay 拆分 | 1.2B.2.1 |
| 依赖 wave + 计划索引映射 | 1.2B.2.1 |
| 删除 Batch 缓存 | 1.2B.2.1 |
| 水源可达性 + 上部阶段门禁 | 1.2B.2.1 |
| 预算未扩大 | 是 |
| 停止于 1.2B.2.1 | 是 |

## 回归入口

- 原有桥梁 JUnit 入口保留（含 P301–P324）。
- `WaterPierDesignerTest`：W325–W343。
- `HotfixDesignerTest`：U345–U358。
- `BridgeUnderwaterGameTest.w344_stillWaterSourceAndRiverbed`（`fabric-gametest` 已注册）。

详见 [`PHASE_1_2B_2_1_HOTFIX.md`](PHASE_1_2B_2_1_HOTFIX.md)。

## 构建命令

```text
./gradlew.bat test --tests "com.plot.plugin.bridge.*"
./gradlew.bat test
./gradlew.bat build
./gradlew.bat runServerSmoke
./gradlew.bat runGameTest
```

| 命令 | 结果 |
|---|---|
| bridge 定向 test (`com.plot.plugin.bridge.*`) | 通过（含 WaterPier / Hotfix U345–U358 / 施工安全与历史回归） |
| `compileGametestJava`（含 W344） | 通过 |
| `build`（不含强制 GameTest 时） | 通过 |
| `runGameTest` | 通过（17 required，含 `bridge_underwater_game_test_w344_...`） |
| `runServerSmoke` | 通过 |

## 已知限制

- 首版仅静止水源；流水、海带、含水方块、水下盖梁未支持。
- 不宣称可恢复周边流体模拟。
- 已生成桥梁需先撤销再改墩参数（P1-03 提示）。
