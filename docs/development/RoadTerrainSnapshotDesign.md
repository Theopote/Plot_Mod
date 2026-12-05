# Plot_Mod 道路系统不可变地形快照设计文档（Phase 2.6.4.2B.1）

本文档对应 **Phase 2.6.4.2B.1 — 不可变地形快照基础设施与采样契约**，记录全量 `TerrainSampler` 读取审计矩阵、两级不可变快照数据结构、紧凑 8 位 `VoxelFlags` 语义、严格 fail-closed `SnapshotTerrainSampler` 契约、稀疏走廊捕获规划、增量缓存可信门禁、内存软/硬预算基准数据，以及向 Phase 2.6.4.2B.2 交接的边界。

> **阶段边界声明**：Phase 2.6.4.2B.1 仅构建不可变地形快照基础设施、契约与专项测试/基准，**不**在生产主流程中切换整条道路生成到后台线程（Phase 2.6.4.2A 生产工作流保持不变）；生产主线程分帧捕获编排与整条道路后台生成迁移属于 **Phase 2.6.4.2B.2**。

---

## 1. `TerrainSampler` 全量读取审计矩阵（B.1-01）

通过对 `src/main/java/com/plot/plugin/road/**` 的全量静态审计，道路系统所有地形查询归纳为以下 5 类（共 15 个 `TerrainSampler` 接口方法），并确认不存在未登记的绕过路径：

| 类别 | 方法签名 | 主要调用点（`com.plot.plugin.road.*`） | 快照层级 | 语义说明 |
|---|---|---|---|---|
| **世界高度边界** | `worldBottomY()`, `worldTopExclusiveY()` | `RoadLampPlanner`, `RoadWorldElevationBounds` | Level-1 & Level-2 元数据 | 快照捕获时冻结，非标准高度世界同样等价 |
| **增量缓存身份** | `incrementalCacheTerrainIdentity()` | `RoadIncrementalGenerationCache`, `RoadNetworkGenerator` | `RoadTerrainSnapshotIdentity` | 仅完整且来源可信且未失效时返回非空 |
| **列级地表/水面/列顶/加载** | `sampleSurfaceY(Vec2d)`, `sampleLoadedSurfaceY(Vec2d)`, `findExposedWaterSurface(Vec2d)`, `sampleColumnTopY(Vec2d)`, `isChunkLoaded(int,int)`, `isChunkLoaded(Vec2d)` | `RoadJunctionGenerator`, `RoadNodeElevationUtils`, `RoadRoadbedGradingUtils`, `LocalDaylightCut`, `RoadConstructionClassifier`, `JunctionConstructionContext`, `JunctionCrossSectionFill`, `JunctionProtectedOverburdenValidator`, `JunctionTerrainClearance`, `RoadCorridorClearancePass`, `RoadCorridorPlanBuilder`, `RoadCorridorSolidEmitter`, `RoadGenerationIntegrityValidator`, `SlopeBandRasterizer`, `SlopeEnvelopeClearancePass`, `SlopeShoulderTerrainTraceValidator`, `SlopeSurfaceConsolidator`, `TunnelInteriorClearancePass`, `TunnelJunctionConnectivityPass`, `TunnelJunctionShellPass`, `TunnelPortalBackfillPass`, `BridgeStructureGenerator`, `RoadCrossSectionBuilder`, `TunnelStructureGenerator`, `RoadStationFacilityGenerator`, `NetworkNodeElevationResolver`, `RoadTerrainProfileSampler`, `RoadWorldTerrainProbe`, `TunnelColumnConstruction`, `TunnelRoofGapSealer` | **Level-1 (`RoadColumnTerrainSnapshot`)** | 按 16×16 区块瓦片紧凑存储；严格区分 `KNOWN_GROUND`、`KNOWN_NO_GROUND`、`UNLOADED_CHUNK`、`UNCAPTURED` |
| **横断面地表（默认方法）** | `sampleCrossSectionGroundY(...)`, `sampleLoadedCrossSectionGroundY(...)` | `RoadUniformElevationUtils`, `NodeGroundHeightResolver`, `ProfileGroundSampler`, `ProfileEnvironmentSampler`, `FlatElevationOptimizer` | **Level-1**（委托 `sampleLoadedSurfaceY`/`sampleSurfaceY`） | 无需重复存储，自动继承严格快照与冻结投影 |
| **3D 施工体素标志** | `isSolidBlock`, `isFluidBlock`, `isGravityAffectedBlock`, `isRoadClearableDecoration`, `isConstructionVolumeObstruction`, `isWireObstruction` | `RoadRoadbedGradingUtils`, `RoadTerrainClearanceUtils`, `RoadConstructionClassifier`, `JunctionTerrainClearance`, `RoadCorridorClearancePass`, `RoadCorridorPlanBuilder`, `RoadGenerationIntegrityValidator`, `TunnelFinalVoxelValidator`, `TunnelInteriorClearancePass`, `TunnelJunctionShellPass`, `TunnelStructureGenerator`, `RoadStationFacilityGenerator`, `TunnelFeasibilityChecker`, `TunnelOverburdenPolicy`, `TunnelRoofGapSealer` | **Level-2 (`RoadVolumeTerrainSnapshot`)** | 6 个标志位全部**独立采样**、互不推导 |

### 绕过路径核查
- **实时 `IBlockProjectionService` 读取**（路口体素合并、路灯候选冲突检测）：已在 Phase 2.6.4.2A 中由 `CapturedWorldBlockSnapshot` 隔离并严格 fail-closed，后台线程零实时调用。
- **服务端地形预取**：`RoadCorridorTerrainPrefetch` 仅运行于集成服主线程，产生不可变 `ColumnSnapshot`；`PrefetchedGroundTerrainSampler` 与 `MinecraftTerrainSampler` **严禁**直接传入后台工作线程。

---

## 2. 两级不可变快照与 8 位 `VoxelFlags` 设计（B.1-02 / B.1-03）

新增包 `com.plot.plugin.road.terrain.snapshot` 包含以下不可变组件：

### 2.1 Level-1：`RoadColumnTerrainSnapshot`
- **存储结构**：按 16×16 区块瓦片（`ChunkColumnTile`）组织，内部全部使用原始数组（`int[256] groundY`、`int[256] waterY`、`int[256] columnTopY`、`byte[256] state`、`byte[256] waterPresent`），单瓦片估算内存约 **3,712 bytes**（满密度 ~14.5 B/列，无逐列装箱对象）。
- **负坐标与跨区块安全**：统一使用 `Math.floorDiv(coord, 16)` 与 `Math.floorMod(coord, 16)`，杜绝 Java `/`、`%` 对负坐标的截断偏差。
- **非单位缩放投影兼容**：捕获阶段通过冻结 `ICoordinateService` 的三点仿射逆变换将世界列 `(wx, wz)` 反算为画布 `Vec2d`，保证在非单位缩放/平移/旋转下与 `WorldCoordinateUtils.canvasToBlockXZ` 100% 闭环对齐。
- **显式列状态机**：`KNOWN_GROUND`、`KNOWN_NO_GROUND`（已加载虚空列）、`UNLOADED_CHUNK`（未加载区块，且自动将快照 `coverageComplete` 降级为 `false`）、`UNCAPTURED`。

### 2.2 Level-2：`RoadVolumeTerrainSnapshot`
- **存储结构**：按 16×16×16 稀疏区块段（`ChunkSectionVoxels`）组织，每段仅含 `byte[4096] flags` 与 `byte[4096] coverage`（单段估算内存 **8,320 bytes**，满密度 ~2.03 B/体素，零 `BlockState` 引用、零实时 `World` 引用）。
- **独立 8 位 `VoxelFlags` 编码**：

| Bit | 掩码 | 常量 | 对应 `TerrainSampler` 方法 |
|---:|---|---|---|
| 0 | `0x01` | `FLAG_ENGINEERING_SOLID` | `isSolidBlock(x, y, z)` |
| 1 | `0x02` | `FLAG_FLUID` | `isFluidBlock(x, y, z)` |
| 2 | `0x04` | `FLAG_GRAVITY` | `isGravityAffectedBlock(x, y, z)` |
| 3 | `0x08` | `FLAG_DECORATION` | `isRoadClearableDecoration(x, y, z)` |
| 4 | `0x10` | `FLAG_CONSTRUCTION_OBSTRUCTION` | `isConstructionVolumeObstruction(x, y, z)` |
| 5 | `0x20` | `FLAG_WIRE_OBSTRUCTION` | `isWireObstruction(x, y, z)` |
| 6–7 | `0x40`/`0x80` | 保留 | 未来扩展 |

- **独立覆盖状态机**：单独存储在 `coverage[4096]` 中，严格区分：
  - `CAPTURED`（当 `flags == 0` 时即为**已知空气**，返回 `false`）
  - `UNLOADED_CHUNK`（未加载区块，返回 `false` 且快照标记 `coverageComplete = false`）
  - `UNCAPTURED`（未在捕获计划中覆盖，查询直接 fail-closed）
  - `OUT_OF_RANGE`（`y < worldBottomY || y >= worldTopExclusiveY`，查询直接 fail-closed）

---

## 3. 严格 fail-closed `SnapshotTerrainSampler`（B.1-04）

- 仅持有冻结 `ICoordinateService`、`RoadColumnTerrainSnapshot`、可选 `RoadVolumeTerrainSnapshot` 与 `volatile boolean invalidated`，**零实时 `World`/`TerrainSampler` 回退**。
- 当查询命中以下任一条件时立刻抛出 `IncompleteTerrainSnapshotException`（附带 `QueryKind`、`Reason` 与 `(worldX, worldY, worldZ)`）：
  - `UNCAPTURED`：列或 3D 体素未包含在快照内；
  - `OUT_OF_RANGE`：Y 超出 `[worldBottomY, worldTopExclusiveY)`；
  - `VOLUME_SNAPSHOT_MISSING`：仅提供 Level-1 快照却执行 3D 体素查询；
  - `INVALIDATED`：快照已显式调用 `invalidate()`。

---

## 4. 稀疏走廊捕获规划（B.1-05）

`RoadTerrainCapturePlan` 严禁按整网全局 AABB 做 3D 捕获，改为两阶段稀疏走廊扫描：

1. **`planColumns(...)`（Level-1）**：沿每条边解析中心线（含 VCS 最大半宽）与每个节点（取 `max(plazaRadius, cornerRadius)`），叠加坡脚最大水平跑距 `slopeBatterMaxRunBlocks` 与 4 格结构外缘余量，生成稀疏走廊 XZ 列集合。
2. **`planVolumes(...)`（Level-2）**：结合已求解节点高程（或 Level-1 地表高程），为每个走廊列计算紧凑 Y 区间 `[min(roadY - 4, groundY - 4), max(roadY + aboveDeckMargin, groundY + 4)]`（`aboveDeckMargin` 自动纳入隧道净高 + 衬砌/顶板重力块检查余量），仅分配与实际走廊 Y 区间相交的 16×16×16 区块段。

---

## 5. 快照身份与增量缓存可信契约（B.1-06）

`RoadTerrainSnapshotIdentity` 记录 `worldSessionKey`、`dimensionId`、`terrainEpoch`、`projectionFingerprint`、`coverageComplete`、`trustedSource`、`semanticVersion` 与 128 位 `contentFingerprint`：

- `isCacheTrusted()` 仅在 `coverageComplete && trustedSource && !worldSessionKey.isBlank() && !dimensionId.isBlank() && terrainEpoch > 0` 时为 `true`；
- 任何未加载区块、不完整覆盖、不可信来源、空会话键或已 `invalidate()` 的快照，其 `incrementalCacheTerrainIdentity()` 一律返回 `null`，强制增量缓存走冷计算路径，绝不污染缓存。

---

## 6. 内存预算与实测基准（B.1-07）

`RoadTerrainMemoryBudget` 默认采用 **64 MiB 软预算 / 128 MiB 硬预算**。捕获阶段在每次新分配瓦片/区块段前校验硬预算：一旦超限立即返回 `CaptureOutcome`（`status == BUDGET_EXCEEDED` 且 `snapshot == null`），**绝不静默截断快照后继续生成**。

### 五大代表性场景实测数据（`Phase2642B1TerrainSnapshotMemoryBenchmarkTest`）

| 场景 | L1 列数 | L1 瓦片 | L1 内存 (MiB) | L2 体素数 | L2 区块段 | L2 内存 (MiB) | 合计 (MiB) | 整网 AABB 对照 (MiB) | 节省倍数 | 预算状态 | 规划+捕获耗时 (ms) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|---:|
| **G02**（10×10 城市网格） | 33,789 | 163 | 0.59 | 574,413 | 326 | 2.61 | **3.19** | 27.63 | **8.7×** | `WITHIN_SOFT` | 1,332 |
| **G03**（20×20 城市网格） | 93,109 | 397 | 1.43 | 1,582,853 | 794 | 6.35 | **7.78** | 76.76 | **9.9×** | `WITHIN_SOFT` | 4,530 |
| **M03**（160m 长隧道） | 18,613 | 98 | 0.35 | 552,041 | 328 | 2.62 | **2.98** | 19.57 | **6.6×** | `WITHIN_SOFT` | 89 |
| **M04**（立体交叉与圆角） | 18,950 | 93 | 0.34 | 411,102 | 239 | 1.91 | **2.25** | 25.33 | **11.3×** | `WITHIN_SOFT` | 68 |
| **N05**（1000m 百边长链） | 84,225 | 406 | 1.46 | 1,431,825 | 812 | 6.49 | **7.95** | 78.29 | **9.8×** | `WITHIN_SOFT` | 667 |

> 可见在 `G03` 与 `N05` 上，若采用整网 AABB 全高度捕获将分别达到 **76.76 MiB** 与 **78.29 MiB**（直接突破 64 MiB 软预算），而稀疏两级快照均稳定控制在 **8 MiB 以内**（节省 ~10×，远低于软/硬预算）。

---

## 7. APB12 / APB13 轻量收尾记录

- **APB12**：`RoadPreviewManager` 抽离统一 `invalidateRequestIdentity()`，使 `markBuildPreviewStalePreservingProfile()` 与 `invalidatePreview()` 均递增 `networkEditVersion` 并清空 `activePreviewRequest` / `lastPublishedPreviewRequest`，防止旧请求绕过有效性门禁。
- **APB13**：`RoadPreviewAsyncExecutor` 类注释已明确客户端控制线程所有权契约（`submitLatest`、`cancelAll`、`shutdown`、`drainMainThreadDeliveries` 均由客户端控制线程协调，外部线程失效通过 `WORLD_TERRAIN_EPOCH` 与 `RoadPreviewRequestValidity` 传达）。

---

## 8. 向 Phase 2.6.4.2B.2 交接边界

Phase 2.6.4.2B.2 将在本次不可变基础设施之上推进：
1. 主线程分帧/时间预算化地形快照捕获编排（`RoadColumnTerrainSnapshot` → 后台纵断面/高程求解 → `RoadVolumeTerrainSnapshot` 捕获）；
2. 将单边与路口完整道路生成迁移至后台线程，仅接收 `SnapshotTerrainSampler` 与 `CapturedWorldBlockSnapshot`；
3. 捕获中途地形失效、未加载区块与 `BUDGET_EXCEEDED` 的显式用户状态反馈与降级策略；
4. 真实 `World` / 集成服环境下的后台快照生成与同步生成 0-diff 回归与 GameTest 验证。
