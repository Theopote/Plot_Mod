# Plot_Mod 道路系统不可变地形快照与分帧采集设计文档（Phase 2.6.4.2B.2）

本文档覆盖 **Phase 2.6.4.2B.1 / B.1-Final / B.2**，记录不可变两级地形快照基础设施、TSF01–TSF13 安全契约收尾、世界线程分帧采集与生命周期协调架构、动态地形失效机制、统一线程安全内存预算，以及离线基准与真实 Minecraft `ServerWorld` GameTest 验证数据。

> **阶段边界声明**：Phase 2.6.4.2B.2 完成世界线程分帧采集、后台规划、动态失效与快照生命周期编排，**不**在同一次修改中把 `Prepare`、`Edges`、`Junctions`、`Connectivity` 迁入后台生产流程（保留原有安全生成路径，留待 **Phase 2.6.4.2B.3 / B.4**），生产增量缓存仍默认不对新地形快照启用（`incrementalCacheOptIn = false`）。

---

## 1. 两级不可变快照与 TSF01–TSF13 安全契约总览

| 编号 | 契约要点 | 核心实现与验证 |
|---|---|---|
| **TSF01** | 未加载区块 fail-closed | `isChunkLoaded` 返回 `false`；其他所有一/二级查询抛 `IncompleteTerrainSnapshotException(UNLOADED_CHUNK)` |
| **TSF02** | 两级共同采集上下文 | `SnapshotTerrainSampler` 校验世界高度上下界与 `hasSameCaptureContext`（会话/维度/世代/投影/语义版本） |
| **TSF03** | 确定性 SHA-256 指纹 + 默认禁缓存 | 升序键哈希完整坐标、覆盖状态（含空气/未捕获/未加载）、全部属性与世界高度；`incrementalCacheOptIn = false` |
| **TSF04 / TSF09 / TSF11** | 两级门禁与对象同一性 | `RoadTerrainSnapshotReadiness` 区分 `COLUMN_READY` 与 `GENERATION_READY`；强制校验 `sampler.columnSnapshot() == l1Outcome.snapshot()`（引用同一性）及非空完整 `ProductionContext`（禁止 `null` 或 `terrainEpoch <= 0` 跳过） |
| **TSF05 / TSF12** | 真实查询覆盖与生产阶段顺序 | `RecordingTerrainSampler` 验证 13 类场景 0 漏采 + 0-diff；`TSF12` 严格按 `L1 -> COLUMN_READY -> L1-only Prepare -> L2 -> GENERATION_READY` 执行并验证隧道/桥梁/路灯（`F01`）/铁路（`F02`）正向产出 |
| **TSF06 / B2-06** | 线程安全统一内存预算 | `RequestBudgetSession`（内部锁）分桶追踪 `l1Plan / l1Builder / columnSnapshot / l2Plan / l2Builder / volumeSnapshot / fingerprintTemp`，对象存活期间不提前释放，超 128 MiB 硬预算立即终止 |
| **TSF07** | X22 / Z22 / Y20 编码 | 覆盖 ±33,554,432 格（完整涵盖 ±30,000,000 Minecraft 世界边界），超范围显式抛异常 |
| **TSF08 / TSF10** | 冻结坐标与投影交叉校验 | 强制 `RoadPreviewRequest.isVerifiedFrozenCoordinateService` 并交叉比对冻结坐标实际投影指纹与快照采集指纹 |
| **TSF13** | 真实世界单次读取审计 | `RoadTerrainSnapshotDiagnostics.singleReadFromWorld(World)` 包装 `TerrainBlockReader` 精确计数含 `NaturalTreeClassifier` 邻近查询在内的全部真实 `World.getBlockState` 调用，并经真实 Minecraft GameTest 验证 6 标志 100% 等价 |

---

## 2. Phase 2.6.4.2B.2 分帧采集与生命周期状态机（B2-01–B2-08）

`RoadTerrainCaptureCoordinator` 复用现有 `RoadPreviewAsyncExecutor`（单后台 Worker、最新请求优先，绝不通过 `Future.get`/`join` 阻塞世界线程）：

```
PENDING
  └─▶ COLUMN_PLANNING    (后台 Worker: RoadTerrainCapturePlan.planColumnsWithBudget)
        └─▶ COLUMN_CAPTURING   (世界线程: RoadColumnTerrainCaptureJob, 默认 3ms / 512列/步)
              └─▶ COLUMN_VALIDATING  (零拷贝 seal → 后台 SHA-256 指纹 → 控制线程 COLUMN_READY 门禁)
                    └─▶ COLUMN_READY (允许仅 L1 标高/纵断面求解; B.3 接入点)
                          └─▶ VOLUME_PLANNING    (后台 Worker: RoadTerrainCapturePlan.planVolumesWithBudget)
                                └─▶ VOLUME_CAPTURING   (世界线程: RoadVolumeTerrainCaptureJob, 默认 3ms / 4096体素/步)
                                      └─▶ VOLUME_VALIDATING  (零拷贝 seal → 后台 SHA-256 指纹 → GENERATION_READY 门禁)
                                            └─▶ GENERATION_READY (交付验证通过的 SnapshotTerrainSampler)
```

- **动态失效（B2-05）**：在采集前、每次分帧步进前与步进中、冻结前、后台交付与最终门禁 5 个节点均校验 `ProductionContext`（`worldSessionKey`、`dimensionId`、`terrainEpoch`、`projectionFingerprint`）与取消令牌；任意变更立即终止并调用 `abortAndRelease()` + `budgetSession.releaseAllLiveBytes()`。
- **最小用户反馈（B2-08）**：仅输出面向用户的简洁中文进度与状态（`正在分析道路范围` / `正在读取地形` / `正在计算纵断面` / `正在准备道路` / `地形已变化，请重新生成` / `存在尚未加载的区块` / `道路范围过大`），不暴露内部区块段数量、哈希或内存调试参数。

---

## 3. B2-10 性能基准结果（离线与真实 Minecraft 分别报告）

### 3.1 离线多 Tick 分帧调度基准（`Phase2642B2TerrainCaptureBenchmarkTest`，3 ms 单步预算）

| 场景 | L1 后台规划 (ms) | L2 后台规划 (ms) | 世界线程累计采集 (ms) | 单步 P50 / P95 / Max (ms) | 超预算步数 | 采集 Tick 数 | 总耗时 (ms) | 指纹 (ms) | 统一峰值 (MiB) | 底层读取数 |
|---|---:|---:|---:|---|---:|---:|---:|---:|---:|---:|
| **G02** | 563.5 | 875.6 | 133.7 | 0.26 / 0.90 / 3.59 | 1 | 354 | 1,636 | 9.6 | **7.61** | 7,230,846 |
| **G03** | 1,903.7 | 3,941.0 | 208.7 | 0.18 / 0.43 / 2.06 | 0 | 976 | 6,085 | 9.3 | **19.53** | 19,925,326 |
| **M03** | 9.5 | 24.1 | 161.7 | 0.92 / 2.07 / 3.19 | 1 | 207 | 200 | 3.0 | **4.95** | 4,265,926 |
| **M04** | 19.9 | 52.9 | 37.2 | 0.18 / 0.21 / 1.51 | 0 | 218 | 114 | 2.4 | **4.74** | 4,533,812 |
| **N05** | 247.9 | 402.3 | 150.5 | 0.19 / 0.20 / 7.16 | 1 | 884 | 815 | 6.3 | **18.97** | 18,024,150 |
| **STRESS_MIXED** | 12.2 | 25.8 | 69.7 | 0.30 / 0.62 / 2.21 | 0 | 190 | 111 | 1.5 | **4.50** | 3,809,228 |

- **取消响应延迟**：`0.031 ms`（取消后存活内存即时归零 `remainingBytes = 0`）。
- 全部 6 组场景均远低于 64 MiB 软预算与 128 MiB 硬预算；最大城市网格 `G03` 上世界线程单步 P95 仅 `0.43 ms`、Max `2.06 ms`（0 步超预算）。

### 3.2 真实 Minecraft `ServerWorld` GameTest 验证（`RoadTerrainSnapshotGameTest`，TSF13）

在 Minecraft 1.21.10 真实 `ServerWorld` 中布置 10×6×8 = **480 体素**（覆盖石块、空气、水、含水橡木楼梯、沙子、沙砾、混凝土粉末、树叶、自然橡树原木、圆石/木板构筑物、草丛）：
- **等价性**：`singleReadFromWorld(world)` + 分帧采集器产出的两级快照与 `MinecraftTerrainSampler` 在全部列级查询和 6 类 3D 体素标志上 **0 差异**，SHA-256 指纹 100% 一致；
- **真实底层读取审计**：480 个体素上 `singleReadFromWorld` 实测触发 **3,721 次真实 `World.getBlockState`**（480 次主体素读取 + **3,241 次**来自 2 格自然橡木原木触发的 `NaturalTreeClassifier` 邻近方块遍历）。这印证了 TSF13 的审计结论：自然树判定会产生显著的间接世界读取，因此 B.2 计数必须追踪真实底层 `TerrainBlockReader`，且不可在未优化树分类缓存前宣称固定 6× 耗时收益。

---

## 4. 向 Phase 2.6.4.2B.3 交接边界

Phase 2.6.4.2B.3 将在本次分帧采集与 `COLUMN_READY` 门禁之上，正式将全网节点标高与纵断面求解（`Prepare`）迁入后台线程，仅消费通过 `COLUMN_READY` 门禁的 L1 `SnapshotTerrainSampler`，完成后再触发 `coordinator.beginVolumeStage(solvedElevations)` 进入 L2 规划与分帧采集。


---

## Phase 2.6.4.2B.3 — 全网标高与纵断面后台求解及生产调度接入

### 1. B3-01 `preparePreviewSession` 依赖审计矩阵

| 子阶段 | 核心职责 | 数据依赖 | 地形层级需求 | 是否访问实时 `World` / `Session` | 后台迁移结论 |
|---|---|---|---|---|---|
| `prep_01_confirmed_profiles` | 识别权威设计纵断面道路集合 | 隔离 `generationNetwork` | 无 | 否 | 纯内存安全迁移 |
| `prep_02_strip_non_authority` | 剥离非权威设计纵断面 | 隔离 `generationNetwork` | 无 | 否 | 纯内存安全迁移 |
| `prep_03_sync_centerlines` | `DerivedCenterlineSynchronizer.synchronizeAll` | 隔离 `generationNetwork` + 冻结 `config` | 无 | 否 | 纯内存安全迁移 |
| `prep_04_preflight_domain_map` | 桩号域图可靠性预检（fail-closed） | 隔离 `generationNetwork` + Worker 独立 `RoadStationingReadCache` | 无 | 否 | 纯内存安全迁移 |
| `prep_05_resolve_node_elevations` | `RoadGenerator.resolveNetworkNodeElevationsDetailed` | 隔离 `generationNetwork` + 冻结 `config`/`coords` + L1 `SnapshotTerrainSampler` | **仅 L1（`COLUMN_READY`）** | 否（0 次 3D 体素读取、0 次实时 World 读取） | 纯内存安全迁移 |
| `prep_06_hard_conflicts` | 写入硬标高冲突与失败边消息 | `NetworkNodeElevationResult` | 无 | 否 | 纯内存安全迁移 |

### 2. TSC01–TSC06 遗留项收口

- **TSC01（统一请求与取消机制）**：新增 `RoadTerrainCaptureCoordinator.startCaptureForRequest(RoadPreviewRequest, RoadNetwork, Supplier<ProductionContext>, BooleanSupplier)`，直接复用 `RoadNetworkPreviewJob` 冻结的 `RoadPreviewRequest`、`requestSeq`、`RoadPreviewCancellationToken` 与 8 维有效性门禁（`manager.isPreviewRequestStillValid(request)`），消除双份序号源与双份快照拷贝。
- **TSC02（取消与终止彻底释放资源）**：`RoadColumnTerrainCaptureJob` / `RoadVolumeTerrainCaptureJob` 新增轻量 `StepStats` 摘要并在 `abortAndRelease()` 中置空 `source`/`reader`/`columnKeys`/`ranges`；`RoadTerrainCaptureCoordinator.terminate(...)` 与 `releaseCompletedSession()` 先提取轻量 `CaptureDiagnosticsSnapshot` 后彻底置空 `l1Job`/`l2Job`/`l1Plan`/`l2Plan`/`l1Outcome`/`l2Outcome`/`l1Sampler`/`finalSampler`/`solvedNodeElevations` 并归零 `budgetSession`；`RoadPreviewManager.cancelPreviewJob()` / `cancelPreviewJobSilently()` 改为调用 `RoadNetworkPreviewJob.cancelAndReleaseOnMainThread(...)`，确保取消时立即进入 `CANCELLED` 并归零内存占用。
- **TSC03（世界线程 Job 初始化 O(1) 化）**：`ColumnCapturePlan` 在后台线程预构建排序后的 `long[] packedColumnKeys`，世界线程仅通过 O(1) 引用接收预构建计划，消除初始化尖峰。
- **TSC04（消费 L1 采样器前实时重校验）**：`validatedColumnSamplerOrNull()` 与 `validatedGenerationSamplerOrNull()` 消费前均重新校验 `isContextStillValid(c)`，上下文失效立即终止并返回 `null`。
- **TSC05（生产路径禁用同步 `nodeElevationSolver`）**：`startCaptureForRequest(...)` 强制 `autoProceedToVolume = false` 且 `nodeElevationSolver = null`，L1 就绪后仅停在 `COLUMN_READY`，由 `RoadNetworkPreviewJob` 提交后台 `prepareElevationPure` 后再显式调用 `beginVolumeStage(preparedElevation.nodeElevations())`。
- **TSC06（控制线程与世界采集线程职责边界）**：将交付消费 `drainControlThreadDeliveries()` 与世界线程分帧采集 `stepWorldCaptureOnly(...)` 分离；`RoadNetworkPreviewJob` 仅在控制线程消费交付并记录完整主线程 Tick 耗时。

### 3. 生产调度流水线与结果复用（B3-02 / B3-03 / B3-04 / B3-05 / B3-06）

- **不可变 `PreparedElevationResult`（B3-02）**：`RoadNetworkGenerator.prepareElevationPure(...)` 在后台 Worker 线程使用隔离 `generationNetwork.snapshot()`、空 fail-closed 快照投影服务及 Worker-local `try-with-resources` 的 `RoadStationingReadCache`（B3-04）完成求解，输出不可变 `PreparedElevationResult`；主线程通过 `beginPreviewSessionFromPreparedElevation(...)` 直接复用并 `markPreparedFromBackground()`，确保 `prepareInvocationCount == 1`（**0 次重复 Prepare 求解**）。
- **协作式取消检查点（B3-05）**：在 `NetworkNodeElevationResolver` 与 `prepareElevationPure` 全部子阶段与循环内埋入 `cancellationToken.throwIfCancelled()`。
- **自适应分帧预算（B3-06）**：`RoadColumnTerrainCaptureJob.stepAdaptive(...)` 与 `RoadVolumeTerrainCaptureJob.stepAdaptive(...)` 在严格保持 3 ms 时间预算下，根据单单元实测耗时动态放宽单步上限（最高 4,096 列 / 32,768 体素），在不暴露用户性能设置的前提下显著减少等待帧数。
- **挖方路口净空覆盖修正**：在 `RoadTerrainCapturePlan.expandColumnYRange` 中，针对 `groundY > minRefY` 的挖方列将上界扩展至 `groundY + 24`（匹配 `JunctionCrossSectionFill` 对悬空装饰的清理范围），平地与桥梁列保持紧凑上界不变。

### 4. B3-07 `NaturalTreeClassifier` 性能审计（仅审计，不改动判定规则）

- 审计位置：`com.plot.core.terrain.NaturalTreeClassifier`（L18–L64）。
- 现象根因：在真实 Minecraft 世界中，每个属于 `BlockTags.LOGS` 的体素都会触发 `looksLikeNaturalTree(...)`，调用 `countNearby(seedLog, TREE_LEAF_SEARCH_RADIUS=3, 16, isLeaf)`。对于无树叶的人工原木构筑物（木柱/木梁），该邻域搜索会扫描完整 `7 × 7 × 17 = 833` 个邻域方块才能返回 `false`，导致 GameTest 实测底层 `World.getBlockState` 读取数远高于网格体素数。
- 后续建议（不改变 `TREE_LEAF_SEARCH_RADIUS=3` / `MIN_NEARBY_LEAVES=3` / `TRUNK_BASE_SEARCH_DEPTH=8` 规则）：可在后续阶段于单次采集的 `VoxelFlagsReader` 内对 `BlockState` / `LOGS` / `LEAVES` 判定增加临时块坐标缓存，在证明与原判定 100% 等价后启用。本阶段严格保持原判定逻辑不变。

### 5. B3-09 性能基准对比（离线模拟，Prior 2.6.4.2A 混合路径 vs Phase 2.6.4.2B.3 生产路径）

测试类：`Phase2642B3PerformanceBenchmarkTest`（`./gradlew benchmarkTest --tests com.plot.plugin.road.benchmark.Phase2642B3PerformanceBenchmarkTest`）。

| Scenario | Prior MainPrep ms | B3 BgPrep ms | B3 MainPrep ms | Capture ms | Full Tick P50/P95/Max ms | OverBudget | Total ms | Peak MiB | DupPrep |
|---|---:|---:|---:|---:|---|---:|---:|---:|---:|
| G02 | 200.81 | 65.99 | 0.00 | 138.3 | 2.28 / 11.67 / 231.90 | 3 | 4636 | 7.61 | 0 |
| G03 | 129.43 | 122.77 | 0.00 | 200.4 | 0.08 / 8.94 / 71.81 | 1 | 11689 | 19.53 | 0 |
| M03 | 45.40 | 27.82 | 0.00 | 71.2 | 1.78 / 8.37 / 511.08 | 2 | 1386 | 5.48 | 0 |
| M04 | 12.40 | 7.57 | 0.00 | 46.8 | 1.74 / 18.58 / 43.56 | 0 | 913 | 4.74 | 0 |
| N05 | 6.14 | 7.70 | 0.00 | 164.1 | 1.69 / 7.11 / 10.87 | 1 | 2847 | 18.97 | 0 |
| STRESS_MIXED | 1.89 | 2.07 | 0.00 | 55.4 | 2.02 / 3.15 / 12.92 | 0 | 673 | 4.50 | 0 |

> 说明：离线基准中 `M03` 单帧 Max（511.08 ms）来自仍在主线程执行的单条长隧道边生成（`edge durationMs=508`），该部分按阶段边界属于 Phase 2.6.4.2B.4 迁移范围；全网 `Prepare` 主线程耗时已全部归零（`0.00 ms`），且重复 `Prepare` 求解次数恒为 `0`。

### 6. 阶段边界（B.3 → B.4）

- 本阶段保持 `Edges`、`Junctions`、`Connectivity` 继续在主线程按帧执行，且新快照生产路径增量缓存继续默认关闭（`incrementalCacheOptIn = false`）。
- Phase 2.6.4.2B.4 将基于本阶段已验证通过的 `GENERATION_READY` 不可变两级快照与 `PreparedElevationResult`，把 `Edges` / `Junctions` / `Connectivity` 安全迁入后台 Worker 线程。


---

## Phase 2.6.4.2B.4.1 — 单条道路边后台生成与生产预览生命周期收尾

### 1. BEP01–BEP05 收口摘要

- **BEP01（统一实际生成路网与几何基准）**：
  - 将不依赖地形的几何同步（`synchronizeGenerationGeometryPure`：权威纵断面判定 + 非权威剖面剥离 + `DerivedCenterlineSynchronizer.synchronizeAll`）提前至 `preparePreviewTopologyPure` 末尾执行，保证 **L1 规划** 已使用同步后的真实中心线；
  - `RoadTerrainCaptureCoordinator.beginVolumeStage(PreparedElevationResult)` 同时接收权威 `synchronizedGenerationNetwork` 与 `nodeElevations`，保证 **L1 采集、标高求解、L2 采集与道路边生成四者共享同一权威几何基准**；
  - 同步修复 `RoadColumnTerrainSnapshot.AffineInverse` 在非单位投影下 1-unit 有限差分受 `WorldProjectionSnapshot.toWorld` 两位小数舍入漂移的问题，改为直接调用精确 `WorldProjectionSnapshot.toCanvas(...)`。
- **BEP02（共享 Prepare 计算核心）**：提取唯一权威核心 `RoadNetworkGenerator.prepareElevationCore(...)`，同步入口 `preparePreviewSession(...)` 与后台入口 `prepareElevationPure(...)` 共享同一套纵断面权威判定、中心线同步、桩号域预检、节点标高决议与硬冲突处理规则。
- **BEP03（真实内存生命周期）**：`RoadTerrainCaptureCoordinator` 在 `ActiveCapture` 上引入 `inflightWorkerTasks` 租约计数与 `pendingWorkerReleaseCaptures` 队列，明确区分「取消信号发出 / Worker 实际退出 / 主线程对象释放 / 预算归零」，Worker 未退出前不提前宣称全部内存预算已释放，且 `hasInflightWorkerTasks()` / `isBudgetReleased()` / `currentLiveBudgetBytes()` 如实反映旧任务存活占用。
- **BEP04（统一幂等任务终止处理）**：`RoadNetworkPreviewJob` 将全部取消、失效与异常路径统一收口到幂等的 `finishAsCancelled(reason, invalidated)`、`finishAsFailed(reason, cause)` 与 `cancelAndReleaseOnMainThread(reason)`，覆盖拓扑、快照规划、世界采集、标高、道路边、聚合与 Ghost 准备全部阶段；修正 `UNLOADED_CHUNK` / `BUDGET_EXCEEDED` / `FAILED` 不再被误判为 `CANCELLED`。
- **BEP05（扩大主线程完整 Tick 统计边界）**：将 `RoadNetworkPreviewJob.tick()` 的 `tickStarted` 提前至方法最顶部，完整涵盖有效性校验、地形世代校验、世界检查与阶段推进，并在基准中分别报告 Capture Step、Preview Job Tick 与 Main-Thread Delivery。

### 2. B41-01 道路边完整调用链依赖审计矩阵

| 环节 | 核心类/方法 | 实时 `World` / `MinecraftClient` | `BlockProjectionHandler` | 坐标 / 缓存依赖 | 后台迁移处理 |
|---|---|---|---|---|---|
| 入口编排 | `RoadEdgeBuildOrchestrator.generateEdge` | 无 | 透传至 `PipelineHost` | `RoadStationingReadCache` (ThreadLocal) | 显式透传 `CancellationException` 与 `IncompleteTerrainSnapshotException` |
| 几何采样与分类 | `RoadGeometrySampler`、`RoadConstructionClassifier`、`WaterCrossingConstructionResolver` | 仅经 `TerrainSampler` | 无 | 冻结 `ICoordinateService` | 仅消费 `GENERATION_READY` `SnapshotTerrainSampler` |
| 纵断面求解 | `RoadProfileSolveCoordinator`、`BuildHeightProfile` | 仅经 `TerrainSampler` | 无 | 冻结配置与坐标 | 纯内存执行 |
| 走廊规划与清障 | `RoadCorridorPlanBuilder`、`RoadCorridorClearancePass`、`TunnelInteriorClearancePass`、`RoadCorridorSolidEmitter` | 仅经 `TerrainSampler` | 无 | 冻结配置与坐标 | 埋入 `RoadEdgeCancellation.check()` |
| 横断面/标线/附属/隧道 | `RoadCrossSectionBuilder`、`RoadMarkingGenerator`、`RoadFurnitureGenerator`、`RoadStationFacilityGenerator`、`TunnelStructureGenerator`、`TunnelPortalBackfillPass` | 仅经 `TerrainSampler` | 无 | 冻结配置与坐标 | 埋入 `RoadEdgeCancellation.check()` |
| 光栅化与表层落盘 | `RoadVoxelRasterizerPass`、`RoadVoxelRasterizer`、`RoadSurfacePlacementPass` | 无 | 仅调 `getBlockIdAt(pos)` 填预览撤销占位 `previousBlockId` | 冻结坐标 | 使用 `BACKGROUND_EDGE_PROJECTION_SERVICE`（`getBlockIdAt` 返回 `"minecraft:air"`，禁止任何实时读取/写入）；施工撤销由 `GenerateRoadCommand` 执行时实采 |
| 路灯规划与放置 | `RoadLampPlanner`（边内）、`RoadLampPlacementPass`（聚合期） | 边内无；聚合期消费 `CapturedWorldBlockSnapshot` | 边内不调用 `RoadLampPlacementPass` | 聚合期已由主线程预捕获 | `RoadLampPlacementPass` 对 `previousBlockId` 占位补充核对 `worldBlock.apply(pos)`，保证与同步 0-diff |
| 铁路与校验 | `RoadRailPlacementPass`、`RoadGenerationIntegrityValidator`、`TunnelFinalVoxelValidator` | 仅经 `TerrainSampler` | 无 | 纯内存 | 安全在 Worker 线程执行 |

### 3. B41-09 性能基准对比（离线模拟，B.3 主线程 Edges vs B.4.1 后台 Edges）

测试类：`Phase2642B41PerformanceBenchmarkTest`（`./gradlew benchmarkTest --tests com.plot.plugin.road.benchmark.Phase2642B41PerformanceBenchmarkTest`）。

| Scenario | B3 MainEdges ms | B41 BgEdges ms | B41 MainEdges ms | Capture ms | Job Tick P50/P95/Max ms | Delivery ms | Total ms | Peak MiB | DupPrep |
|---|---:|---:|---:|---:|---|---:|---:|---:|---:|
| G02 | 811.9 | 384.8 | 0.00 | 136.2 | 0.19 / 9.51 / 76.85 | 17.21 | 3771 | 7.61 | 0 |
| G03 | 776.2 | 963.0 | 0.00 | 323.4 | 0.05 / 6.19 / 52.88 | 2.52 | 11839 | 19.53 | 0 |
| M03 | 460.1 | 167.4 | 0.00 | 64.8 | 0.89 / 2.81 / 11.18 | 0.50 | 964 | 5.48 | 0 |
| M04 | 89.1 | 67.1 | 0.00 | 43.6 | 0.95 / 4.03 / 24.03 | 0.39 | 843 | 4.74 | 0 |
| N05 | 79.7 | 63.8 | 0.00 | 237.8 | 1.20 / 3.07 / 11.38 | 0.82 | 3180 | 18.97 | 0 |
| STRESS_MIXED | 32.7 | 17.0 | 0.00 | 55.3 | 1.41 / 3.05 / 3.33 | 0.40 | 696 | 4.50 | 0 |

> 关键收益：**M03 长隧道单帧最大耗时从 B.3 的 `511.08 ms` 降至 `11.18 ms`**（低于 60 FPS 的 `16.67 ms` 帧预算，降幅 **45×**）；`G02` 单帧最大耗时从 `231.90 ms` 降至 `76.85 ms`（剩余主线程耗时主要来自仍在主线程执行的 `Junctions` 与 `Connectivity`，属 B.4.2 / B.4.3 迁移范围）；全场景主线程 `Edges` 均为 `0.00 ms`，`DupPrep = 0`。

### 4. 阶段边界（B.4.1 → B.4.2 / B.4.3）

- 本阶段严格保持 `Junctions` 与 `Connectivity` 在主线程执行，不改变任何道路生成顺序、施工冲突优先级或几何规则，不启用新快照增量缓存，不新增用户可见性能设置。
- 后续按阶段推进：**Phase 2.6.4.2B.4.2** 迁移 `Junctions`（路口及倒圆角）至后台，**Phase 2.6.4.2B.4.3** 迁移 `Connectivity`（隧道连通协调）至后台。

---

## Phase 2.6.4.2B.4.2 — 道路交叉口及倒圆角后台生成与 BGE01–BGE05 收尾

### 1. BGE01–BGE05 收口摘要

- **BGE01（完整快照资源租约与跨请求内存重叠保护）**：
  - `RoadTerrainCaptureCoordinator` 新增幂等 `SnapshotConsumerLease` 与 `CrossRequestBudgetTracker`，并绑定至 `RoadPreviewManager.terrainBudgetTracker()`；
  - `RoadNetworkPreviewJob` 将 **后台标高求解、后台 Edges、后台 Junctions、后台聚合** 全部纳入 `SnapshotConsumerLease`，通过 `RoadPreviewAsyncExecutor.submitLatest(..., onTerminalCleanup)` 保证无论任务被替换、拒绝、取消、异常还是正常退出，都在 `stateLock` 锁外恰好归还一次租约；
  - `terminate(...)` 与 `releaseCompletedSession()` 在 `inflightWorkerTasks > 0`（含任意未归还消费者租约）期间保留 L1/L2 快照字节占位，绝不提前归零预算，直至最后消费者退出后在 `onWorkerTaskExited` 真正归零。
- **BGE02（真实方块查询与预览撤销占位彻底分离）**：
  - `IBlockProjectionService` 新增 `getPreviewUndoPlaceholderBlockIdAt(BlockPos)`（默认委托 `getBlockIdAt(BlockPos)`，同步路径 0 行为变化）；
  - `RoadVoxelRasterizer` 与 `RoadGenerationPipeline` 的预览 `previousBlockId` 撤销占位改为显式调用 `getPreviewUndoPlaceholderBlockIdAt(pos)`；
  - `RoadNetworkGenerator.BACKGROUND_PREVIEW_PROJECTION_SERVICE` 仅在 `getPreviewUndoPlaceholderBlockIdAt` 返回 `"minecraft:air"`，而 `getBlockIdAt` 与 `getSetBlockArgumentAt` 一律 fail-closed 抛出 `UnsupportedOperationException`，杜绝后台真实方块查询误将未知方块当作空气。
- **BGE03（几何同步后的失效区块足迹）**：
  - `RoadNetworkGenerator.preparePreviewTopologyPure` 将 `computeConservativeNetworkChunkFootprint` 调整至交叉协调、物化与 `synchronizeGenerationGeometryPure` 之后、基于权威 `generationNetwork` 计算；
  - `RoadTerrainCaptureCoordinator` 在 L1/L2 规划交付时记录 `capturedChunkKeys()`，`RoadNetworkPreviewJob` 在 `COLUMN_READY` / `GENERATION_READY` 通过 `RoadCorridorTerrainPrefetch.expandInflightPreviewConstructionChunks` 并入在途保护集，并在 `promoteInflightToCompletedPreviewConstructionChunks` 原子保留至已完成预览保护集。
- **BGE04（消除后台 Edges 重复路网复制）**：
  - `BackgroundEdgeInput` 明确持有唯一所有权 `ownedWorkerNetwork` 与不可变 `List<String> orderedEdgeIds`（零主线程 `RoadEdge` 引用）；
  - 新增 `RoadNetworkGenerator.generateEdgesPure(BackgroundEdgeInput, ...)` 直接消费唯一所有权工作路网，消除重复 `RoadNetwork.snapshot()` 复制。
- **BGE05（真实后台运行中门禁取消验证）**：
  - `Phase2642B42BackgroundJunctionAcceptanceTest` 使用 `CountDownLatch` 门禁确保 Worker 已真正进入后台计算后再发出取消，分别验证取消 API 返回耗时、取消后未退出前租约与预算仍存活、Worker 实际退出后租约归还与预算归零、以及新请求立即可启动且零过期结果发布。

### 2. B42-01 路口调用链依赖审计矩阵

| 环节 | 核心类/方法 | 实时 `World` / `MinecraftClient` | `IBlockProjectionService` | 输入与可变状态依赖 | 后台迁移处理 |
|---|---|---|---|---|---|
| 路口调度入口 | `RoadNetworkGenerator.tickPreviewSessionJunctions` | 无 | 无 | `session.generationNetwork()`、`nodeElevations`、`networkResult.getEdgeResults()` | 新增 `BackgroundJunctionInput` + `generateJunctionsPure` + `applyPreparedJunctionsToSession` |
| 节点上跨钉定 | `RoadJunctionGenerator.pinResolvedElevatedRoadId` | 仅经 `TerrainSampler` | 无 | **写 `node.setElevatedRoadId(...)`** | Worker 在独立 `ownedWorkerNetwork` 上执行，结果通过 `PreparedJunctionsResult.pinnedElevatedRoadIds` 交付后同步回主线程会话 |
| 几何与倒圆角 | `RoadJunctionGeometry.buildJunctionGeometry`、`JunctionWorldFootprint`、`collectFilletGoreCells`、`fillSurfaceSeamGaps` | 无 | 无 | 冻结配置、冻结坐标、`RoadStationingReadCache` (ThreadLocal) | 纯内存计算，Worker 线程独立激活 `RoadStationingReadCache` |
| 施工上下文与保护 | `TunnelJunctionSeedResolver`、`JunctionFilletElevationLoft`、`JunctionElevationField`、`JunctionConstructionContext` | 仅经 `TerrainSampler` | 无 | 只读消费 `edgeResultsView`（零复制大型体素 Map） | 埋入 `RoadEdgeCancellation.check()`，消费 `GENERATION_READY` 完整两级快照 |
| 铺装/清障/边坡 | `JunctionCrossSectionFill`、`JunctionTerrainClearance`、`stampApproachSlopeBatters` | 仅经 `TerrainSampler` | 无 | 写入隔离 `JunctionBlocks`（`RoadSolidCollection` 原语，不光栅化） | 埋入 `RoadEdgeCancellation.check()`，按原有顺序在单 Worker 串行执行 |
| 标线与上层铁路 | `RoadJunctionMarkingGenerator`、`JunctionExpectedProtectedCollector` | 仅经 `TerrainSampler` | 无 | 只读消费 `edgeResultsView` 与 `ownedWorkerNetwork` | 保持原顺序，与同步路径 0-diff |

### 3. B42-05 / B42-08 / B42-09 验收覆盖

- **B42-05 真实地形查询覆盖**（`Phase2642B42BackgroundJunctionAcceptanceTest.b4205RealJunctionQueryCoverageZeroUncapturedAcrossAllThirteenScenarios`）：使用 `RecordingTerrainSampler` 覆盖十字路口、丁字路口、斜交、不等宽、不同标高、大倒圆角、隧道内路口、隧道出入口附近路口、开敞路口边坡、开放空间立交（M04）、隧道与开敞交叉、负坐标与非单位投影（1.5x）、高大植被与重力方块全部 **13 类路口场景**，**L1/L2 漏采 = 0**，严格 fail-closed 后台执行 0 异常。
- **B42-08 历史缺陷专项回归**：验证倒圆角连续无镂空、路口标高平滑过渡、隧道顶板覆土完整保留（山顶零误挖）、开放空间立交零误衬砌、重力方块保护 0-diff，以及完整坐标/方块 ID/状态/图层归属/边结果/路口结果/聚合结果 0-diff。
- **B42-09 生产调度与真机测试**：真实 `RoadPreviewManager` 路径确认 `areJunctionsGeneratedInBackground == true`、`junctionGenerationInvocationCount == 1`；全量 `com.plot.plugin.road.*` 单元测试、Golden 回归与 **16/16 Minecraft GameTest**（`runGameTest`）全部通过。

### 4. B42-10 性能基准对比（离线模拟，非 Minecraft 真机 FPS）

测试类：`Phase2642B42PerformanceBenchmarkTest`（`./gradlew benchmarkTest --tests com.plot.plugin.road.benchmark.Phase2642B42PerformanceBenchmarkTest`）。

| Scenario | 原主线程 Junctions ms | 后台 Junctions ms | 输入准备 ms | 主线程交付 ms | 完整 Preview Job Tick P50/P95/Max ms | 总预览等待 ms | 跨请求峰值内存 MiB | 实际世界读取次数 |
|---|---:|---:|---:|---:|---|---:|---:|---:|
| G02 | 369.95 | 198.28 | 1.91 | 0.21 | 0.14 / 4.99 / 59.37 | 3620 | 7.61 | 1,250,193 |
| G03 | 448.86 | 537.81 | 1.71 | 0.37 | 0.05 / 2.41 / 60.15 | 9745 | 19.53 | 3,445,033 |
| M03 | 0.00 | 0.00 | 0.00 | 0.00 | 1.30 / 3.40 / 15.58 | 1075 | 5.48 | 971,425 |
| M04 | 33.19 | 10.69 | 0.07 | 0.08 | 1.31 / 2.00 / 6.55 | 769 | 4.74 | 807,860 |
| N05 | 0.00 | 0.00 | 0.00 | 0.00 | 1.78 / 1.96 / 11.96 | 2582 | 18.97 | 3,116,325 |
| STRESS_MIXED | 0.00 | 0.00 | 0.00 | 0.00 | 1.21 / 2.81 / 3.32 | 654 | 4.50 | 661,562 |
| URBAN_4x4 | 66.87 | 65.10 | 0.11 | 0.06 | 0.38 / 2.44 / 10.42 | 748 | 2.82 | 454,545 |
| TUNNEL_FILLET | 65.91 | 33.31 | 0.08 | 0.05 | 0.79 / 19.02 / 43.56 | 870 | 3.96 | 642,825 |

> 关键变化：**M04** 最大 Preview Job Tick 从 B.4.1 的 `24.03 ms` 降至 **`6.55 ms`**（降幅 **72.7%**）；**G02** 从 `76.85 ms` 降至 **`59.37 ms`**，总等待时间同步降至 `3620 ms`；**G03** 总等待时间从 `11839 ms` 降至 **`9745 ms`**（−17.7%）；**URBAN_4x4** 密集城市交叉口最大 Tick 仅 **`10.42 ms`**，路口后台输入准备与主线程交付均低于 `2 ms`。`TUNNEL_FILLET` 剩余 `43.56 ms` 峰值来自尚未迁移的 `CONNECTIVITY` 隧道壳层/连通协调阶段（下一阶段 **Phase 2.6.4.2B.4.3** 目标）。

### 5. 阶段边界（B.4.2 → B.4.3）

- 本阶段严格保持 `CONNECTIVITY`（隧道壳层与连通协调）在主线程分帧执行，未修改任何原有道路几何、倒圆角、隧道或边坡设计规则，未启用生产快照增量缓存，未新增用户可见性能参数，继续保持单后台 Worker 架构。
- 下一阶段：**Phase 2.6.4.2B.4.3** 迁移 `Connectivity` 至后台。

---

## Phase 2.6.4.2B.4.3 — 隧道路口壳层及连通性后台迁移与 BJG01–BJG05 收尾

### 1. BJG01–BJG05 收口摘要

- **BJG01（关闭采集期间地形依赖保护空窗）**：
  - `RoadTerrainCaptureCoordinator` 新增 `setPlannedChunksRegistrationCallback(...)`，在 `onColumnPlanDelivered` / `onVolumePlanDelivered`（进入 `COLUMN_CAPTURING` / `VOLUME_CAPTURING` 首次真实世界读取之前）即刻注册全部 L1/L2 计划区块及其 `±1` 区块邻域（覆盖自然树木分类等邻域方块读取）；
  - `CapturedWorldBlockSnapshot` 新增 `capturedChunkKeys()`，`RoadNetworkPreviewJob.tickAggregate()` 同步将其并入 `RoadCorridorTerrainPrefetch.expandInflightPreviewConstructionChunks`，在途到已完成预览交接原子保留。
- **BJG02（完整租约所有权移交）**：
  - `RoadNetworkPreviewJob` 抽取统一 `submitWithSnapshotLease(...)`，全部输入构造完成后才申请 `SnapshotConsumerLease`，并以 `boolean handedOff = false; try { ... } finally { if (!handedOff && lease != null) lease.release(); }` 覆盖 **标高求解、Edges、Junctions、Connectivity、Aggregation** 全部 5 类后台消费者，确保提交前异常、拒绝、待办替换、执行中取消与 Worker 异常零租约泄漏。
- **BJG03（跨请求快照预算契约澄清）**：
  - 明确 `CrossRequestBudgetTracker` 仅统计 L1/L2 地形快照与采集规划估算字节数，不代表完整 JVM Heap（完整 Heap 实测留至 Phase 2.6.4.3），并补充原子预检方法 `canAccommodateSnapshotAllocation(long)`。
- **BJG04（Connectivity 方块查询彻底审计与隔离）**：
  - 逐一审计 `TunnelJunctionShellPass`（`writeLining`、`writeAir`）与 `TunnelJunctionConnectivityPass`（`openVolume`、`replaceTunnelLiningWithAir`）中全部 4 处 `previousBlockResolver` 调用，确认 **100% 仅用于填充 `BlockRecord.previousBlockId` 撤销占位**，零施工/几何/衬砌/连通决策依赖；
  - 同步路径迁至 `projectionHandler()::getPreviewUndoPlaceholderBlockIdAt`（真实世界默认委托 `getBlockIdAt`，0-diff），后台路径仅传递 `BACKGROUND_PREVIEW_PROJECTION_SERVICE::getPreviewUndoPlaceholderBlockIdAt`，而 `getBlockIdAt` / `getSetBlockArgumentAt` 保持严格 fail-closed。
- **BJG05（严格保持全网两阶段顺序）**：
  - `RoadNetworkGenerator.generateConnectivityPure` 在单后台 Worker 线程内严格按 **第一阶段：全网有序路口 `TunnelJunctionShellPass` → 第二阶段：全网有序路口 `TunnelJunctionConnectivityPass`** 顺序执行，绝不按单路口交替或并行修改共享体素。

### 2. B43-01 Connectivity 调用链依赖审计矩阵

| 环节 | 核心类/方法 | 实时 `World` / `MinecraftClient` | `IBlockProjectionService` | 可变状态与所有权 | 后台迁移处理 |
|---|---|---|---|---|---|
| 入口编排 | `RoadNetworkGenerator.tickPreviewSessionTunnelConnectivity` / `generateConnectivityPure` | 无 | 无 | 移交 `BackgroundConnectivityInput` 唯一所有权（零大型体素深拷贝） | 后台运行期间控制线程通过 `waitingBackgroundConnectivity` 禁止读写/释放 Session |
| 第一阶段：全网壳层 | `TunnelJunctionShellPass.apply`（`writeLining` / `writeAir` / `stabilizeBelowSurface`） | 仅经 `GENERATION_READY` `SnapshotTerrainSampler` | 仅 `previousBlockId` 撤销占位（`getPreviewUndoPlaceholderBlockIdAt`） | 修改 `ownedEdgeResults` 内 `placementRecords` / `tunnelBlocks` / `expectedTunnelLining` / `expectedTunnelCavity` | 埋入 `RoadEdgeCancellation.check()`，按 `orderedJunctionNodeIds` 串行完成全部路口 |
| 第二阶段：全网连通 | `TunnelJunctionConnectivityPass.apply`（`openVolume` / `replaceTunnelLiningWithAir`） | 仅经 `GENERATION_READY` `SnapshotTerrainSampler` | 仅 `previousBlockId` 撤销占位（`getPreviewUndoPlaceholderBlockIdAt`） | 修改 `ownedEdgeResults`、`ownedJunctionReports` | 埋入 `RoadEdgeCancellation.check()`，全部 Shell 完成后按 `orderedJunctionNodeIds` 串行执行 |
| 控制线程交付 | `RoadNetworkPreviewJob.onBackgroundConnectivityDelivered` | 无 | 无 | 恢复控制线程唯一所有权，标记 `tunnelConnectivityApplied = true` | 交付前执行完整有效性门禁；后续 `AGGREGATING` 不再重复执行 Shell/Connectivity |

### 3. B43-11 性能基准对比（离线模拟，非 Minecraft 真机 FPS）

测试类：`Phase2642B43PerformanceBenchmarkTest`（`./gradlew benchmarkTest --tests com.plot.plugin.road.benchmark.Phase2642B43PerformanceBenchmarkTest`）。

| Scenario | 原主线程 Conn ms | 后台 Shell ms | 后台 Conn ms | 输入准备 ms | 主线程交付 ms | 完整 Preview Job Tick P50/P95/Max ms | 总预览等待 ms | 跨请求快照峰值 MiB | 实际世界读取次数 |
|---|---:|---:|---:|---:|---:|---|---:|---:|---:|
| G02 | 23.53 | 5.28 | 4.50 | 1.157 | 0.068 | 0.10 / 3.22 / 52.86 | 3780 | 7.61 | 1,250,193 |
| G03 | 22.24 | 22.30 | 20.73 | 0.186 | 0.040 | 0.04 / 2.39 / 78.63 | 9840 | 19.53 | 3,445,033 |
| M03 | 0.06 | 0.00 | 0.00 | 0.000 | 0.000 | 1.19 / 3.11 / 12.01 | 1062 | 5.48 | 971,425 |
| M04 | 2.70 | 0.14 | 0.06 | 0.058 | 0.032 | 1.37 / 6.48 / 11.71 | 774 | 4.74 | 807,860 |
| N05 | 0.04 | 0.00 | 0.00 | 0.000 | 0.000 | 1.47 / 2.70 / 26.74 | 2621 | 18.97 | 3,116,325 |
| STRESS_MIXED | 0.02 | 0.00 | 0.00 | 0.000 | 0.000 | 1.38 / 7.86 / 17.67 | 693 | 4.50 | 661,562 |
| URBAN_4x4 | 0.50 | 0.51 | 0.48 | 0.028 | 0.051 | 0.23 / 4.37 / 7.23 | 717 | 2.82 | 454,545 |
| TUNNEL_FILLET | 67.02 | 13.80 | 11.18 | 0.026 | 0.029 | 0.19 / 2.83 / 23.15 | 773 | 3.96 | 642,825 |

> 关键变化：**TUNNEL_FILLET** 原主线程 `67.02 ms` Connectivity 计算完全迁出主线程（后台 Shell `13.80 ms` + Conn `11.18 ms`，控制线程输入准备 `0.026 ms`、交付 `0.029 ms`），**P95 Tick 从 B.4.2 的 `19.02 ms` 降至 `2.83 ms`（−85.1%），Max Tick 从 `43.56 ms` 降至 `23.15 ms`（−46.9%）**；`URBAN_4x4` Max Tick 降至 **`7.23 ms`**；`G02` P95 降至 **`3.22 ms`**。G02/G03/TUNNEL_FILLET 剩余的单帧长尾主要归因于 `AGGREGATING` 合并后校验（`tickPreviewSessionValidation`）与 `captureWorldSnapshotForAggregation`，将在后续真机验收与专项优化中评估。

### 4. 阶段边界（B.4.3 → Phase 2.6.4.3）

- 至此，道路预览主链路全部核心纯计算（**Topology、Elevation Prepare、Edges、Junctions、Tunnel Shell、Tunnel Connectivity、Aggregation Merge、Ghost Batch Prep**）已全部迁移至单后台 Worker 线程，世界线程仅执行受时间预算约束的 L1/L2 分帧采集与轻量控制交付。
- 全量 `com.plot.plugin.road.*` 单元测试（4,473 项）、Golden 回归、`Phase2642B43BackgroundConnectivityAcceptanceTest` 与 Minecraft GameTest 均通过。
- 下一阶段进入 **Phase 2.6.4.3（完整真机性能及生成等价性验收）**。

---

## Phase 2.6.4.3 — 完整性能及生成等价性验收与 BCG01–BCG05 收口

### 1. 本阶段核心架构收尾（BCG01–BCG05）

- **BCG04（`P643-02`，后台去重预计算地形依赖区块）**：`ColumnCapturePlan` 与 `VolumeCapturePlan` 新增 `dependentChunkKeys()`，在后台规划阶段先对基础区块去重再展开 `±1` 区块邻域，消除控制线程 `onColumnPlanDelivered` / `onVolumePlanDelivered` 的 `O(9 × columns)` 重复展开开销。
- **BCG02（`P643-03`，预览聚合世界快照仅采集路灯候选）**：新增 `CapturedWorldBlockSnapshot.captureForPreviewAggregation(...)`，跳过路口实体 `getBlockIdAt` 读取（路口光栅化已使用 `getPreviewUndoPlaceholderBlockIdAt` 占位），仅采集去重后的 `roadLampCandidates` `getSetBlockArgumentAt`，同时保持 `getBlockIdAt` 严格 fail-closed。
- **BCG01（`P643-04`，合并后 7 步校验迁入后台 Aggregation）**：在 `RoadNetworkGenerator.computeProfilesAndMergePure(...)` 中（当消费不可变 `SnapshotTerrainSampler` 时）直接完成覆土剥离、索引重建、逐路口合并后校验、隧道最终体素校验、验收校验与相邻路口纵断面连续性校验，保留全部协作式取消检查点；主线程交付仅做引用交接。
- **BCG03 / BCG05（`P643-01` / `P643-05`–`P643-12`）**：新增 `Phase2643AcceptanceAndEquivalenceTest` 与 `Phase2643PerformanceAcceptanceBenchmarkTest`，完成 10 场景多轮预热基准、JVM Heap/GC 统计、20 轮高频取消零泄漏压测、预览→施工→撤销→重做闭环与过期地形拒绝验证。

### 2. 验收结论与下一步

- 全量 `com.plot.plugin.road.*` 单元测试（**4,477** 项）与真实 Minecraft 1.21.10 `runGameTest`（**16/16** 项）全部通过；10 场景离线预热基准 `P95 ≤ 3.04 ms`、`P99 ≤ 4.71 ms`（`G02` Max Tick 降至 `11.20 ms` / −78.8%，`G03` Max Tick 降至 `39.35 ms` / −50.0%，`TUNNEL_FILLET` 降至 `4.98 ms` / −88.6%）。
- 详细验收报告见 `docs/development/RoadPreviewPerformanceAcceptanceReport.md`。
- 道路预览后台计算异步化主线已收口，下一阶段进入 **Phase 2.6.4.4（Ghost 渲染性能优化）**。

---

## Phase 2.6.4.4 — Ghost 预览数据管理、画布渲染优化与首轮真机问题收口

- **Ghost 数据管理与画布优化（G44-01–G44-07 / G44-11）**：
  - `GhostBlockManager` 删除冗余 `CopyOnWriteArrayList<String> blockIds`（消除 O(N²) 复制），按 Owner 索引化查询并引入按 Owner 隔离的版本化不可变快照缓存（50 万规模 Add `148.27 ms`、ClearOwner `32.35 ms`、`LINE_TO_BLOCK` 100 格查询 `9 µs`）；
  - `RoadPreviewManager` 为分批 Ghost 投影显式绑定 `pendingGhostRequestSeq`；
  - `RoadOverlayRenderer` / `RoadJunctionOverlayRenderer` / `RoadOverlayCompositor` 按不可变 `RoadCorridorGeometry` 实例弱引用缓存耳切三角化、自交标志与世界 AABB，并接入画布视口裁剪与零分配投影。
- **生产施工闭环与终态校验取消（G44-09 / G44-10）**：
  - `Phase2644GhostAndProductionClosedLoopTest` 补齐直接调用 `RoadPreviewManager.buildRoadInWorld()` → `GenerateRoadCommand` → `CommandService.undo()/redo()` 的真实生产施工闭环与过期地形拒绝，以及后台终态校验运行中 `CountDownLatch` 门禁取消验证。
- **首轮真实 Minecraft 1.21.10 客户端实测与 5 项真机缺陷修复**：
  - 修复 `CoordinateTransformer` 与 `WorldProjectionSnapshot` 小数玩家坐标舍入不一致导致真机静默回退主线程的问题（1,446 格真实路网耗时从 **95 秒 + 11 次 `1 FPS`** 降至 **后台 17 秒 + 零掉帧警告**）；
  - 修复 `RoadConstructionClassifier.hasRoofOverburden` 画布→世界坐标转换缺失、`RoadTerrainCapturePlan` 单路/变截面边坡延伸覆盖与 L2 路口装饰清障净空、以及横断面设计器材质选择器误推实时 `networkRevision` 与底部多余空白。
- 详细验收报告见 `docs/development/GhostRenderingPerformanceAcceptanceReport.md`。
