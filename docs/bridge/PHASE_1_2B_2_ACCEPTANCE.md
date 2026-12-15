# Phase 1.2B.2 / Final Closure / Recovery Closure / Acceptance Gate 验收记录

独立桥梁设计器水下桥墩与施工校验收尾。未改道路自动桥；未进入桥台（1.3A）。

## 范围核对

| 项 | 状态 |
|---|---|
| 柱体连续性 / 重做准入 | 已实现 |
| 依赖 wave（首次 + 重做/撤销） | Final Closure 统一 |
| finishReplay 紧凑操作索引 + applied 最终验收 | Acceptance Gate |
| 部分历史 supportsFor（含盖梁自身） | Acceptance Gate |
| 结构冲突不虚增 failed | Recovery Closure |
| W344 真实水源恢复（无 pierCells 跳过） | Acceptance Gate |
| W325–W343 / U345–U358 / C359–C370 / R371–R380 | 已加强 |
| 预算未扩大 | 是 |
| 冻结 Phase 1.2B 核心 | 本轮后 |

## 验收模式区分

| 模式 | 入口 | 说明 |
|---|---|---|
| 自动 JUnit | `*DesignerTest`、`FinalClosureDesignerTest`、`RecoveryClosureDesignerTest` | journal 读回、游标、空剩余 settle |
| ServerWorld GameTest | `BridgeUnderwaterGameTest` W344 | 捕获墩身原始状态 → parse 恢复 → 水源数量断言 |
| 客户端人工 | — | **未完成**（不得用 CI 替代真机） |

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
| bridge 定向 test | 通过（Acceptance Gate） |
| `test` | 通过 |
| `runGameTest` | 通过（17/17，W344 真实水源恢复） |
| `runServerSmoke` | 通过 |
| `build` | 通过 |

## 已知限制

- 首版仅静止水源；流水、海带、含水方块、水下盖梁未支持。
- 不宣称可恢复施工范围之外的流体模拟。
- 客户端人工陆上/箱梁/水下取消重做 checklist 仍待完成。
