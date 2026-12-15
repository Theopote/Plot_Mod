# Phase 1.2B.2 / 1.2B.2.1 / Final Closure / Recovery Closure 验收记录

独立桥梁设计器水下桥墩与施工校验收尾，含热修、Final Closure 与 Recovery Closure。未改道路自动桥；未进入桥台。

## 范围核对

| 项 | 状态 |
|---|---|
| 柱体连续性 / 重做准入 | 已实现 |
| 依赖 wave（首次 + 重做/撤销） | Final Closure 统一 |
| 盖梁完整性 / 最终结构复核 | Final Closure |
| 计划水源精确匹配（拒空气） | Final Closure |
| 跨 wave 进度聚合 | Final Closure |
| finishReplay 计划索引 / 基线 / 操作目标 journal | Recovery Closure |
| 部分历史 scoped settle（supportsFor） | Recovery Closure |
| 结构冲突不虚增 failed | Recovery Closure |
| 上部 safe 与 checkColumn 对齐 | Recovery Closure |
| W325–W343 / U345–U358 / C359–C370 / R371–R380 | 已增加 |
| W344 GameTest（parse 恢复 + 更长 tick） | Recovery Closure |
| 预算未扩大 | 是 |
| 停止于 1.2B Recovery Closure | 是 |

## 验收模式区分

| 模式 | 入口 | 说明 |
|---|---|---|
| 自动 JUnit（同步/延迟写入） | `*DesignerTest`、`FinalClosureDesignerTest`、`RecoveryClosureDesignerTest` | 含真实 journal 读回（R371–R374、C368）与延迟重做 |
| ServerWorld GameTest | `BridgeUnderwaterGameTest` W344 | 真实流体、写入墩身、`BridgeSite.parse` 恢复、tick |
| 客户端人工 | — | 陆上/箱梁/水下取消与重做手感待人工（冻结后 checklist） |

详见 [`PHASE_1_2B_2_1_HOTFIX.md`](PHASE_1_2B_2_1_HOTFIX.md)、[`PHASE_1_2B_2_FINAL_CLOSURE.md`](PHASE_1_2B_2_FINAL_CLOSURE.md)、[`PHASE_1_2B_RECOVERY_CLOSURE.md`](PHASE_1_2B_RECOVERY_CLOSURE.md)。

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
| bridge 定向 test (`com.plot.plugin.bridge.*`) | 通过（含 R371–R380、C364/C365/C368 加强） |
| `test` | 通过 |
| `runGameTest` | 通过（17/17，含 W344 parse 恢复） |
| `runServerSmoke` | 通过 |
| `build` | 通过 |

## 已知限制

- 首版仅静止水源；流水、海带、含水方块、水下盖梁未支持。
- 不宣称可恢复周边流体模拟。
- 已生成桥梁需先撤销再改墩参数。
- 人工陆上/箱梁/水下取消重做 checklist 为冻结后验收，不在本编码范围。
