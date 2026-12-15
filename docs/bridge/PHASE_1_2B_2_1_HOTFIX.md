# Phase 1.2B.2.1 — Underwater Construction Integration Hotfix

基线：`bf56ee8`。保留 1.2B.2 分类 / 河床采样 / 限定水源覆盖 / Snapshot / UI；本轮只修生产施工集成，**不进入 1.3（桥台）**。

## Root causes fixed

| ID | Fault | Fix |
|---|---|---|
| P0-01 | `baseline(pos, snapshot)` 对计划水源格在墩身建成后仍只认 `WATER_SOURCE` → `null` | `observe` / `authorizeOverlay` / `matchesExpected`；水源格 `baseline` 走 `observe` |
| P0-02 | 同批发送时 `safe` 要求下方墩身已在世界，但调度器跨批才回读 → 假连续性失败 | `BridgeBuild` 依赖 wave：pier 层 → caps → upper；下层确认后才发上层 |
| P0-03 | `Batch.feetOk` 贯穿整次 submit 缓存过期 | 删除 `Batch`；盖梁柱脚每次 `groundMatches` |
| P1 | 水源格跳过可达性；上部裸放行；重做仅上部不验支撑 | `checkReachable` 与 overlay 拆分；`supportsIntact` / `stageReady`；`admit` 含上部 |

## API / behavior

- `BridgeSite.observe` / `authorizeOverlay` / `matchesExpected`；`baseline(pos, snapshot)` 水源格可读建成墩身。
- `BridgeSupports.waves(plan)` + `BridgeBuild` 链式 `enqueueChecked`；`successfulWriteIndices` 始终映射正式计划下标。
- `Land.checkReachable`；append / Runtime 对水源格也跑可达性。
- `Snapshot.supportsIntact`；`BridgeBuild.Access.stageReady` / `admitRedo`。

## Tests

| Suite | Coverage |
|---|---|
| W325–W343（强化 W338–W343） | 生产式 observe 撤销、上部 redo、unconfirmed、陆地 wave 完成、索引映射 |
| U345–U358 (`HotfixDesignerTest`) | observe/overlay；延迟写入依赖等待；同层并行；下层失败停发；跨批地面；未确认结算；索引；stage gate；可达性；无 Batch 缓存；水下撤销 |
| W344 (`BridgeUnderwaterGameTest`) | ServerWorld 分类 + 正式计划（河床未挖、水源采样）；已注册 `fabric.mod.json` |

验收模式区分：同步 / 延迟写入模拟（U348+）/ ServerWorld GameTest（W344）/ 客户端人工。

## Commands

```text
./gradlew.bat test --tests "com.plot.plugin.bridge.*"
./gradlew.bat test
./gradlew.bat build
./gradlew.bat runServerSmoke
./gradlew.bat runGameTest
```

## Stop line

停止于 **1.2B.2.1**。不进入桥台 / 1.3。
