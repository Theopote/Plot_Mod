# Phase 2.6.4.1 — Async Preview Foundations & Thread Ownership

- **阶段基线**：`899d9b5af1b9e55fd6fd816b3165a44ec0f95bde`
- **阶段目标**：正式结束 Phase 2.6.3 缓存专项（收尾 IEC01–IEC04），建立异步预览的线程访问与所有权清单、深拷贝不可变请求快照、单后台有界工作线程与最新请求优先执行器、协作式取消契约、主线程帧耗时与 Ghost 阶段诊断基线，为 Phase 2.6.4.2 安全迁移后台计算奠定基础。
- **范围约束**：未修改道路几何/桥梁/隧道/边坡/铁路生成规则，未新增缓存层，未放开未经验证的真实世界完整体素增量缓存。

---

## 1. APA01：完整线程访问与所有权清单

分类定义：
- **A（必须客户端主线程执行）**：涉及 UI 状态、`MinecraftClient`、客户端 `ClientWorld` 读取、Ghost 渲染提交与进度条更新。
- **B（必须世界所属线程执行）**：涉及 `ServerWorld` / `ClientWorld` 的实时 `World.getBlockState` / `World.getChunk` / 高度图采样。
- **C（可安全后台执行）**：纯内存计算，不触碰 `World` / `MinecraftClient` / 可变 UI 状态。
- **D（需不可变数据快照后才能后台执行）**：依赖路网、配置、坐标投影或三维/列级地形数据；必须先在主线程/世界线程冻结不可变快照后再交由后台线程执行。

| 类 / 模块 | 关键操作 | 分类 | 隐式依赖与可变状态审计 |
|---|---|---|---|
| `RoadPreviewManager` | `startNetworkPreview` / `tickPreviewJob` / `cancelPreviewJob` / `completePreviewJob` / `applyPreviewResult` / UI 状态更新 | **A** | 直接持有可变 UI `status`、读取 `RoadNetworkGenerator.getClientWorld()`（隐式 `MinecraftClient.getInstance().world`）、调用 `host.ghosts()`。已接入 `RoadPreviewRequest` 与 `RoadPreviewAsyncExecutor`。 |
| `RoadNetworkPreviewJob` | 状态机调度、`tick()` 驱动、进度汇报、结果发布 | **A** | 客户端每帧驱动；持有冻结的 `RoadPreviewRequest`、`RoadPreviewCancellationToken` 与隔离的 `RoadNetworkGenerator`。 |
| `RoadNetworkPreviewSession` | 会话游标、中间结果表、`RoadStationingReadCache`、`releaseIntermediateResults()` | **D** | 非线程安全（单线程独占所有权）；若迁入后台线程，须保证创建后仅由单一后台工作线程独占推进，完成后只读发布回主线程。 |
| `RoadNetworkGenerator` | `beginPreviewSession`（snapshot + reconcile + materialization） | **D**（纯拓扑部分 **C**） | `beginPreviewSession(network, World)` 内部先调用 `prepareTerrainForNetwork(network, world)`（**B/A**）；而纯 `snapshot()` + `RoadCrossingReconciler` + `RoadCrossingMaterializer` 不碰 `World`，拿到不可变 `RoadPreviewRequest` 后可 **C/D** 后台执行。 |
| `RoadNetworkGenerator` | `preparePreviewSession`（派生中心线、纵断面预检、节点标高决议） | **D** | 依赖 `TerrainSampler`（真实世界下走 `MinecraftTerrainSampler` / `PrefetchedGroundTerrainSampler`）与 `RoadStationingReadCache`（`ThreadLocal` 激活，需在同一执行线程内 `try-with-resources` 配对释放）。 |
| `RoadNetworkGenerator` | `tickPreviewSessionEdges` / `tickPreviewSessionJunctions` / `tickPreviewSessionTunnelConnectivity` | **D** | 单边与路口生成通过 `TerrainSampler` 进行大量 3D 方块/流体/重力方块查询；在真实世界下未构造三维不可变地形快照前**严禁直接迁入后台线程**。 |
| `RoadNetworkGenerator` | `tickPreviewSessionAggregation`（纵断面装配、全网 MERGE、终态 VALIDATE） | **D（需世界方块快照）** | **APB01 修正**：`RoadGenerationResultAssembler.aggregateNetwork(...)` **并非**零 World 访问纯计算，内部存在两条隐式世界读取路径：`mergeJunctionForNode → RoadVoxelRasterizer → projectionHandler.getBlockIdAt` 与 `RoadLampPlacementPass.apply → host.projectionHandler()::getSetBlockArgumentAt`。Phase 2.6.4.2A 通过主线程预捕获 `CapturedWorldBlockSnapshot`（仅覆盖路口实体与路灯候选体素，对未捕获坐标 fail-closed 抛异常）隔离后，安全迁移至后台工作线程。 |
| `RoadGenerator` & `RoadGenerationPipeline` | 单边几何采样、构造分类、走廊清障、横断面、标线、家具/铁路、体素光栅化 | **D** | 无 `MinecraftClient` 依赖；通过 `TerrainSampler` 与 `ICoordinateService` 工作；`RoadSystemConfig` 与 `MaterialMix`/`TunnelStyle`/`RoadStyle` 可变，必须通过 `RoadPreviewRequest` 深拷贝隔离。 |
| `RoadGenerationResultAssembler` | `aggregateNetwork`、边/路口合并、接缝清理、下穿封顶、铁路连通校验、路灯放置 | **D（需 `CapturedWorldBlockSnapshot`）** | 除 `mergeJunctionForNode` 与 `RoadLampPlacementPass` 通过 `IBlockProjectionService` 读取原始世界方块外，其余均为内存计算；绑定 `CapturedWorldBlockSnapshot.asSnapshotProjectionService()` 后可安全在后台执行，且支持协作式取消检查点。 |
| `RoadCorridorTerrainPrefetch` | `resolve`、`computeConservativeNetworkChunkFootprint`、区块失效与服务端预取 | **B**（footprint 计算为 **C/D**） | 静态 `ConcurrentHashMap` / `AtomicLong` 维护跨线程状态；真实服务端区块采样必须在服务端线程（**B**）；纯几何足迹 `computeConservativeNetworkChunkFootprint` 仅读路网与坐标快照（**D**）。 |
| `MinecraftTerrainSampler` | 所有 `World` 方块、水面、重力方块、区块加载查询 | **B / A** | 直接持有实时 `World` 与 `EngineeringTerrainService`；**绝对禁止在后台工作线程调用**。 |
| `PrefetchedGroundTerrainSampler` | 列地表/水面查表 + 3D 查询 fallback | **B / A** | 虽持有不可变 `ColumnSnapshot`，但未命中列及所有 3D 方块查询（`isSolidBlock` / `isFluidBlock` / `isGravityAffectedBlock` / `isWireObstruction` / `isRoadClearableDecoration`）仍会回落到实时 `MinecraftTerrainSampler`；**不可假定其后台线程安全**。 |
| `RoadStationingReadCache` | `ThreadLocal<RoadStationingReadCache> ACTIVE` 桩号与中心线缓存 | **D** | 依赖 `ThreadLocal` 绑定到当前执行线程；在单一工作线程内使用 `try (var ignored = session.stationingCache().activate())` 是安全的，禁止跨线程共享同一活跃实例。 |
| `GhostBlockManager` / `IGhostBlockService` | `addGhostBlocks`、`clearGhostBlocks`、`getBlock()`（`Registries.BLOCK.get`） | **A** | **发现严重性能风险（APA05）**：内部 `blockIds` 使用 `CopyOnWriteArrayList`，且 `addGhostBlocks` 与 `clearGhostBlocks` 均在循环中逐个调用 `blockIds.add(id)` / `blockIds.remove(id)`，在大规模路网下退化为 $O(N^2)$ 数组拷贝！需在 Phase 2.6.4.4 批量化改造。 |
| `BlockProjectionHandler` | 单例 `getInstance()`、`checkWorldModificationReadiness()`、方块落地 | **A / B** | 单例懒初始化非同步（`if (INSTANCE == null)`）；落地与权限检查访问 `MinecraftClient` 与 `World`；纯预览生成路径仅持有引用，不触发世界写入。 |
| `RoadIncrementalGenerationCache` | 单边/路口加权 LRU 缓存 | **C（线程安全）** | **IEC01 已修复**：所有 `LinkedHashMap` 读写、重量/统计计数、`clear()`、`purgeStaleEntries()` 与 `clearEpoch` 均由内部互斥锁 `lock` 保护，并通过 `putEdgeIfEpochMatches` / `putJunctionIfEpochMatches` 实现原子世代门禁写入。 |

---

## 2. APA02 / APA06 / APA07：不可变请求、有界单后台线程与协作取消契约

1. **统一不可变请求快照（[RoadPreviewRequest.java](file:///D:/development/PL/plot/src/main/java/com/plot/plugin/road/async/RoadPreviewRequest.java)）**：
   - 包含 `requestId`、`requestSeq`（单调递增）、`RoadNetwork` 深拷贝快照、`RoadSystemConfig.copyForSnapshot()` 深拷贝（覆盖嵌套可变对象 `MaterialMix`、`TunnelStyle`、`laneWidths`、`presets`）、冻结的 `SnapshotCoordinateService` 坐标投影快照、`projectId`、`networkEditVersion`、`worldSessionKey`、`terrainEpoch`、`incrementalCacheClearEpoch`、`showGhost` 与 `RoadPreviewCancellationToken`。
   - 通过 `request.createIsolatedGenerator(...)` 构造与实时 UI/配置/投影完全隔离的生成器实例，同时安全共享线程安全的 `RoadIncrementalGenerationCache`。
2. **单后台有界工作线程执行器（[RoadPreviewAsyncExecutor.java](file:///D:/development/PL/plot/src/main/java/com/plot/plugin/road/async/RoadPreviewAsyncExecutor.java)）**：
   - 仅启动 1 个守护工作线程（`Plot-RoadPreview-Worker`），采用单槽位 `AtomicReference` 实现 **Latest-Request-Wins**（无界队列严格禁止）。
   - 连续提交 A → B → C 时，B 被 C 覆盖取消，A 被标记取消；即使 A 晚于 C 完成，其结果也会在工作线程或主线程 `drainMainThreadDeliveries()` 二次校验中被丢弃，绝不污染新状态。
   - 主线程禁止 `Future.get()` / `join()`，仅在 `RoadPreviewManager.tickPreviewJob()` 中非阻塞排空已完成交付队列。
   - 本阶段先行提供并验证了 100% 线程安全的纯数据转换 `buildGhostUploadBatchesPure(...)`（零 `World` 访问、每 1,024 条记录检查一次取消令牌）。
3. **协作式取消令牌（[RoadPreviewCancellationToken.java](file:///D:/development/PL/plot/src/main/java/com/plot/plugin/road/async/RoadPreviewCancellationToken.java)）**：
   - 向下贯通 `RoadPreviewRequest` → `RoadNetworkPreviewJob` → `RoadNetworkPreviewSession` → `RoadNetworkGenerator`（`preparePreviewSession`、`tickPreviewSessionEdges`、`tickPreviewSessionJunctions`、`tickPreviewSessionAggregation`）与 `buildGhostUploadBatchesPure`。
   - 取消后调用 `session.releaseIntermediateResults()` 立即释放 `pendingAggregate`、纵断面缓存、终态索引与键表，防止旧会话滞留大对象。

---

## 3. APA03 / APA04 / APA05：主线程帧耗时与 Ghost 准备诊断基线

测试入口：`./gradlew benchmarkTest --tests com.plot.plugin.road.benchmark.Phase2641FrameTimeDiagnosticsBenchmarkTest`

- **名义预算**：生成每帧 `8.00 ms`，Ghost 上传每帧 `6.00 ms`（离线无头 JVM，不含 Minecraft 渲染与真实区块 IO）。
- **已落地启动解耦（APA03）**：`RoadCorridorTerrainPrefetch.computeConservativeNetworkChunkFootprint` 已从点击按钮同步路径 `startNetworkPreview()` 迁入 `RoadNetworkPreviewJob.beginSession()`，消除 N05 点击预览后进度条出现前 `632.72 ms` 的同步冻结。

| 场景 | 总生成耗时 | Footprint | Begin | Prepare | 单边最大 | 单路口最大 | 全网 Merge | 单次校验最大 | 总 Tick（超 8ms 数） | 单 Tick P50 / P95 / P99 / Max | Ghost 纯数据转换（方块数） |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|---:|
| **G02** | 656.79 ms | 25.84 ms | 19.12 ms | 15.47 ms | 11.34 ms | 31.81 ms | 32.37 ms | 8.53 ms | `68 (38)` | `8.12 / 16.56 / 36.92 / 36.92 ms` | `1.24 ms (5,756)` |
| **G03** | 1,686.03 ms | 56.70 ms | 34.23 ms | 52.24 ms | 18.51 ms | 30.86 ms | **114.24 ms** | 29.38 ms | `224 (66)` | `6.09 / 9.08 / 34.23 / 116.49 ms` | `5.95 ms (24,116)` |
| **M03（长隧道）** | 238.15 ms | 0.24 ms | 0.22 ms | 13.38 ms | **213.79 ms** | 0.00 ms | 7.70 ms | 2.11 ms | `7 (3)` | `2.11 / 213.89 / 213.89 / 213.89 ms` | `1.46 ms (6,629)` |
| **M04（立交桥隧）** | 272.81 ms | 0.31 ms | **78.54 ms** | 12.27 ms | **72.00 ms** | 15.46 ms | 7.82 ms | 3.16 ms | `14 (10)` | `9.49 / 78.54 / 78.54 / 78.54 ms` | `0.32 ms (1,229)` |
| **N05（5,000 边）** | 9,064.35 ms | **632.72 ms** | **448.41 ms** | **1,577.20 ms** | 13.11 ms | 0.00 ms | **1,583.09 ms** | **251.65 ms** | `654 (81)` | `6.22 / 9.43 / 18.92 / 1,583.96 ms` | `37.07 ms (350,007)` |

### 关键诊断结论

1. **8ms 名义预算无法限制单单元长尾卡顿**：`M03` 单条长隧道边直接阻塞单帧 `213.79 ms`；`M04` `Begin`（交叉协调+物化）单帧 `78.54 ms`、单边最大 `72.00 ms`；`G03` `Merge` 单帧 `114.24 ms`；`N05` `Prepare` 单帧 `1,577.20 ms`、`Merge` 单帧 `1,583.09 ms`。
2. **Ghost 瓶颈定位**：`beginGhostProjection` 在 N05 上纯数据转换需 `37.07 ms`（现已提供纯后台分批转换方法）；更大的真机隐患在于 `GhostBlockManager` 的 `CopyOnWriteArrayList<String> blockIds` 逐条 `add`/`remove`（$O(N^2)$），需在 Phase 2.6.4.4 解决。

---

## 4. 已发现的线程安全风险汇总

1. **已修复（IEC01）**：`RoadIncrementalGenerationCache` 原无锁且 `clearEpoch` 检查与写入分离；现已加内部互斥锁并升级为原子 `get/put*IfEpochMatches`。
2. **待 Phase 2.6.4.2 隔离**：`MinecraftTerrainSampler` 与 `PrefetchedGroundTerrainSampler`（3D fallback 路径）直接读取实时 `World`，严禁直接传入后台线程。
3. **待 Phase 2.6.4.2 注意**：`RoadStationingReadCache` 通过 `ThreadLocal` 激活，迁移到后台线程时必须在工作线程内激活并在 `finally` 退出，避免 `ThreadLocal` 泄漏到下一次任务。
4. **待 Phase 2.6.4.4 优化**：`GhostBlockManager` 内部 `blockIds` 为 `CopyOnWriteArrayList`，批量上传/清空时逐条修改存在 $O(N^2)$ 拷贝与主线程卡顿风险。

---

## 5. Phase 2.6.4.2 实施计划（安全地形读取与后台计算迁移）

按收益与风险从低到高分步迁移，全程保持单后台工作线程 + 0-diff 等价校验：

1. **第一批迁移（零 World 访问、最高收益）**：
   - 将 `AGGREGATING.MERGE`（`RoadGenerationResultAssembler.aggregateNetwork`）与 `AGGREGATING.PROFILES`（`RoadProfileSamplingAssembler.assembleAll`）迁入 `RoadPreviewAsyncExecutor` 后台执行，直接消除 `G03` `114 ms` 与 `N05` `1,583 ms` 单帧主线程尖峰。
   - 将 `PENDING` 中的纯拓扑工作（`RoadCrossingReconciler` + `RoadCrossingMaterializer` + `computeConservativeNetworkChunkFootprint`）迁入后台执行，消除 `M04` `78 ms` 与 `N05` `1,081 ms`（Footprint+Begin）主线程尖峰。
   - 将 `beginGhostProjection` 接入 `RoadPreviewAsyncExecutor.buildGhostUploadBatchesPure` 异步分批准备。
2. **第二批迁移（安全地形快照支撑）**：
   - 为走廊设计不可变三维/列级地形切片快照（在世界所属线程按区块分帧安全采样，生成只读快照后冻结交付后台线程）。
   - 在获得不可变地形快照后，将 `PREPARING`（`N05` `1,577 ms`）、`EDGES`（`M03` `213 ms` 单边长尾）、`JUNCTIONS` 与 `CONNECTIVITY` 整体迁入后台工作线程，并沿途检查 `RoadPreviewCancellationToken`。
3. **验收标准**：所有迁移阶段必须通过 `Phase2635FinalEquivalenceAcceptanceTest`、`Phase2641AsyncPreviewFoundationsTest`、Golden Regression 与全部 15 项 Minecraft GameTest，并复测客户端主线程单帧最大耗时与取消延迟。

---

## 6. Phase 2.6.4.2A 实施收尾与实测对比（APB01–APB06 & A–E 后台迁移）

### 6.1 APB01–APB06 修复摘要

- **APB01（隔离聚合隐式 World 读取）**：新增 [CapturedWorldBlockSnapshot.java](file:///D:/development/PL/plot/src/main/java/com/plot/plugin/road/async/CapturedWorldBlockSnapshot.java)，在主线程精确预捕获路口实体与路灯候选体素对应的真实 `getBlockIdAt` / `getSetBlockArgumentAt` 状态，后台 `computeProfilesAndMergePure` 仅消费只读快照投影服务（未捕获位置立即 fail-closed 抛异常）；撤销用途的完整 BlockState 仍遵循 `GenerateRoadCommand` 施工期捕获契约。
- **APB02（严格快照隔离）**：`RoadPreviewRequest` 移除直接暴露可变引用的 `frozenNetworkView()`；`freezeCoordinatesStrict` 对不可冻结的实时坐标服务标记 `isBackgroundEligible() == false`（禁止静默回退到实时 `CoordinateTransformer`）；`RoadSystemConfig.copyForSnapshot()` 对 `presets` 中每个 `RoadStyle` 调用 `style.copy()` 深拷贝。
- **APB03（统一 8 维请求有效性门禁）**：新增 [RoadPreviewRequestValidity.java](file:///D:/development/PL/plot/src/main/java/com/plot/plugin/road/async/RoadPreviewRequestValidity.java)，统一校验 `requestId`、`requestSeq`、`projectId`、`networkEditVersion`（与 `terrainRevision` 解耦）、`configVersionFingerprint`、`projectionVersionFingerprint`、`worldSessionKey`、`terrainEpoch` 与取消状态，贯通后台交付、结果发布与 Ghost 上传；同时固定请求捕获的 `incrementalCacheClearEpoch`，禁止 `preparePreviewSession()` 延迟覆盖。
- **APB04（统一请求序号源与有界交付）**：`RoadPreviewAsyncExecutor.nextRequestSeq()` 成为唯一序号源，`cancelAll()` 与新请求共享同一单调序列（彻底消除连续取消后新请求被误判过期）；拒绝 `requestSeq < latestAcceptedSeq` 的过期提交；主线程交付收敛为单槽位 `AtomicReference`；`job.cancel()` 仅发取消信号，不再跨线程修改后台正在使用的 `Session`。
- **APB05（足迹注册前保守保护窗口与取消清理修复）**：`RoadCorridorTerrainPrefetch` 新增 `markInflightPreviewDependencyPending(worldKeyId)`，消除点击预览到后台足迹注册完成前的检测空窗；修复 `cancelPreviewJob()` / `cancelPreviewJobSilently()` 因 `isRunning()` 为 `false` 跳过清理在途依赖与执行器的漏洞。
- **APB06（内部协作取消）**：在 `RoadGenerationResultAssembler.aggregateNetwork`、`preparePreviewTopologyPure`、`computeProfilesAndMergePure` 与 `buildGhostUploadBatchesPure` 内部循环加入取消检查点，`RoadNetworkPreviewJob` 显式区分 `CancellationException`（转 `CANCELLED`）与普通异常（转 `FAILED`）。

### 6.2 Phase 2.6.4.2A 实测主线程耗时对比（`MAIN_ONLY` vs `HYBRID_2642A`）

测试入口：`./gradlew benchmarkTest --tests com.plot.plugin.road.benchmark.Phase2641FrameTimeDiagnosticsBenchmarkTest`（离线无头 JVM，不含 Minecraft 渲染与真实区块 IO；`HYBRID_2642A` 已将 A: Ghost 分批转换、B: 纵断面图表装配、C: 交叉协调与物化、D: 施工足迹、E: 隔离快照全网合并迁入单后台工作线程）。

| 场景 | 模式 | 总墙钟耗时 | 主线程累计耗时 | 请求捕获 | 世界快照捕获 | 后台排队 / 计算 | 主线程交付 | Prepare | 最大单边 | 总 Tick（超 8ms） | 主线程 Tick P50 / P95 / Max |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| **G02** | `MAIN_ONLY` | 1,175.21 ms | 1,175.03 ms | 0.00 ms | 0.00 ms | `0.00 / 0.00 ms` | 0.00 ms | 71.92 ms | 66.14 ms | `91 (84)` | `9.11 / 47.80 / 109.12 ms` |
| **G02** | `HYBRID_2642A` | 810.15 ms | **687.21 ms** | 14.44 ms | 1.93 ms | `0.99 / 103.61 ms` | 0.87 ms | 32.03 ms | 39.03 ms | `77 (50)` | `8.58 / 18.70 / 39.07 ms` |
| **G03** | `MAIN_ONLY` | 1,692.71 ms | 1,692.20 ms | 0.00 ms | 0.00 ms | `0.00 / 0.00 ms` | 0.00 ms | 115.78 ms | 11.29 ms | `219 (55)` | `5.80 / 12.06 / 119.91 ms` |
| **G03** | `HYBRID_2642A` | 1,583.99 ms | **1,297.93 ms** | 1.73 ms | 2.62 ms | `0.12 / 280.26 ms` | 1.98 ms | 88.60 ms | 11.00 ms | `217 (35)` | `5.40 / 9.22 / 88.61 ms` |
| **M03** | `MAIN_ONLY` | 638.68 ms | 638.66 ms | 0.00 ms | 0.00 ms | `0.00 / 0.00 ms` | 0.00 ms | 58.14 ms | 552.27 ms | `9 (4)` | `0.74 / 553.51 / 553.51 ms` |
| **M03** | `HYBRID_2642A` | 268.33 ms | **247.21 ms** | 0.29 ms | 0.03 ms | `0.12 / 10.76 ms` | 0.12 ms | 43.48 ms | 198.19 ms | `8 (2)` | `0.11 / 198.23 / 198.23 ms` |
| **M04** | `MAIN_ONLY` | 180.84 ms | 180.82 ms | 0.00 ms | 0.00 ms | `0.00 / 0.00 ms` | 0.00 ms | 9.50 ms | 33.90 ms | `14 (8)` | `8.39 / 39.12 / 39.12 ms` |
| **M04** | `HYBRID_2642A` | 75.56 ms | **55.45 ms** | 0.19 ms | 0.06 ms | `0.12 / 8.29 ms` | 0.14 ms | 6.42 ms | 7.28 ms | `11 (4)` | `1.80 / 14.37 / 14.37 ms` |
| **N05** | `MAIN_ONLY` | 10,463.20 ms | 10,461.44 ms | 0.00 ms | 0.00 ms | `0.00 / 0.00 ms` | 0.00 ms | 1,811.11 ms | 19.35 ms | `681 (249)` | `7.27 / 11.58 / 1,811.12 ms` |
| **N05** | `HYBRID_2642A` | 10,605.37 ms | **7,238.41 ms** | 49.74 ms | 1.86 ms | `0.09 / 3,357.85 ms` | 41.61 ms | 1,809.60 ms | 17.21 ms | `660 (163)` | `6.94 / 10.47 / 1,809.61 ms` |

- **核心收益**：N05 成功将 `3,357.85 ms`（Footprint + 交叉物化 + 纵断面装配 + 全网 MERGE + Ghost 分批转换）迁出主线程，主线程累计耗时减少 **3.22 秒**，超 8ms 帧数由 249 降至 163，而主线程世界快照捕获仅耗 `1.86 ms`；G03 最大单帧由 `119.91 ms` 降至 `88.61 ms`（剩余最大单帧均为 `Prepare` 全网标高求解或 `M03` 单条长隧道边，将在 **Phase 2.6.4.2B** 建立安全地形快照后整体迁入后台）。

### 6.3 Phase 2.6.4.2A-Final 收尾（APB07–APB11）

- **APB07（执行器任务生命周期原子化）**：`RoadPreviewAsyncExecutor` 合并为统一 `stateLock`，在锁内原子完成 `pendingSlot → activeSlot` 所有权转移（重检 `shutdown` / `requestSeq` / `cancellationToken`）与 `activeSlot → latestDelivery` 交付交接，彻底消除取消遗漏窗口与 `hasPendingOrActiveWork()` 短暂错误空闲状态；全程不持锁执行耗时计算，并由 `CountDownLatch` 确定性并发测试覆盖。
- **APB08（严格快照读取语义）**：`CapturedWorldBlockSnapshot.asSnapshotProjectionService()` 严格隔离 `getBlockIdAt`（仅查 `blockIdsByPos`）与 `getSetBlockArgumentAt`（仅查 `setBlockArgsByPos`），移除跨 Map 静默回退；缺失对应类型数据直接 fail-closed 抛异常，并通过含 `axis=x` / `facing=north,waterlogged=true` 的专项测试验证同步与后台聚合 0 diff。
- **APB09（内部协作式取消检查点）**：取消检查已深入 `computeConservativeNetworkChunkFootprint`（节点/边循环）、`RoadCrossingReconciler.reconcileCrossingsDetailed`、`RoadCrossingMaterializer.materializeOwnedWorkingCopyWithReport`、`RoadProfileSamplingAssembler.assembleAll` 与 `RoadGenerationResultAssembler.aggregateNetwork` 内部高成本循环，并在执行器记录 `lastWorkerStopLatencyNanos`。
- **APB10（世界快照采集诊断）**：`CapturedWorldBlockSnapshot` 与 `RoadPreviewFrameDiagnostics` 记录 Block ID 捕获数、完整 SetBlock 参数捕获数、去重前总查询数及主线程读取耗时/最大单次采集耗时。离线基准复测实得：`G02` `2.38 ms (id=1,920/arg=0/raw=1,920)`、`G03` `4.05 ms (id=8,160/arg=0/raw=8,160)`、`M03` `0.03 ms (0/0/0)`、`M04` `0.10 ms (id=96/arg=0/raw=97)`、`N05` `1.98 ms (0/0/0)`（N05 最大单帧由 `2,002.64 ms` 降至 `1,496.61 ms`，剩余为 `Prepare` 阶段，分帧地形快照采集留待 Phase 2.6.4.2B 统一实施）。
- **APB11（生产调度路径测试与门禁接线）**：`RoadPreviewManager.invalidatePreview()` 自动推进 `networkEditVersion`，`buildRoadInWorld()` 接入统一 8 维 `isPreviewRequestStillValid(...)` 门禁；`Phase2642ASafeBackgroundComputationTest`（10/10）覆盖同一 `requestSeq` 顺序三阶段交付（`Topology → Aggregation → Ghost Prep`）、完整 `Map<BlockPos, String>` Ghost 内容等价、取消/替换/异常/`shutdown`/`clearEpoch` 以及真实 `RoadPreviewManager` 门禁接线。


