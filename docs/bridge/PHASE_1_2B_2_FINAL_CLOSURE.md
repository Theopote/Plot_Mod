# Phase 1.2B.2 Final Closure — Dependency Replay & Support Integrity

基线：`ae2a46e`。保留首次施工 `waves()` 架构；本轮统一重做执行器、盖梁完整性、水源匹配、进度结算与 W344 真实写入。**不进入 1.3。**

## 修复摘要

| ID | 修复 |
|---|---|
| P0-01 | `BridgeBuild.replay` 重做/撤销复用依赖 wave（重做正序过滤 remaining；撤销反序） |
| P1-01 | `groundIntact` / `shaftsIntact` / `capsIntact`；上部 stage 与 `admit` 校验盖梁 |
| P1-02 | 计划水源格 `clearance` 仅接受匹配静止水源（拒空气） |
| P1-03 | 最终 `structureIntact` 结算；失败仍保留已确认历史 |
| 进度 | 跨 wave 聚合；每次 `start`/`replay` 重置 |
| 性能 | 上部单格不再全桥扫描；检查在阶段门与最终结算 |
| W344 | 共用 `BridgeSite.classify`；实际写入墩身 + 恢复水源 + tick |
| C359–C370 | `FinalClosureDesignerTest` 走真实 `BridgeBuild` + 延迟写入 |

## 验收模式区分

| 模式 | 覆盖 |
|---|---|
| 同步 / 延迟写入 JUnit | C359–C370、U348+、施工安全 B121+ |
| ServerWorld GameTest | W344 分类、计划、写入、水源恢复、流体 tick |
| 客户端人工 | 网络异步施工、Ctrl+Z/Y 手感（待人工） |

## 命令

```text
./gradlew.bat test --tests "com.plot.plugin.bridge.*"
./gradlew.bat test
./gradlew.bat build
./gradlew.bat runServerSmoke
./gradlew.bat runGameTest
```

## 停止线

冻结 Phase 1.2B 核心实现，等待独立验收。不自动进入桥台 / 1.3。
