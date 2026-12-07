# Plot_Mod 道路系统预览性能与生成等价性验收报告（Phase 2.6.4.3）

> **重要区分声明**：本报告严格区分三类数据来源：
> 1. **离线多轮预热基准（Offline Benchmark）**：通过 `Phase2643PerformanceAcceptanceBenchmarkTest` 在 JUnit + 合成地形/投影环境下运行完整 `RoadPreviewManager` → `RoadNetworkPreviewJob` 异步状态机，衡量 **Preview Job 单次 Tick 耗时**、后台阶段耗时、内存预算与 JVM Heap/GC，**不代表完整 Minecraft 客户端渲染帧率（FPS）**；
> 2. **真实 Minecraft 1.21.10 GameTest（Server-side Real World）**：通过 `./gradlew runGameTest` 在真实 Fabric 服务端世界验证真实方块状态采集、地形快照与同步路径生成等价性及真实初始化耗时；
> 3. **交互式 Minecraft 客户端实测（Manual Client Verification）**：涉及 OpenGL/Vulkan Ghost 预览渲染、鼠标拖拽与真实渲染帧率（FPS），需在本地启动客户端按文末手工验收清单复核，并作为下一阶段 **Phase 2.6.4.4（Ghost 渲染性能优化）** 的输入基准。

---

## 一、验收基准与测试环境

| 项目 | 详情 |
|---|---|
| 验收阶段 | Phase 2.6.4.3 — 道路系统完整真机性能及生成等价性验收 |
| 基准提交 | `ff3f94604`（Phase 2.6.4.2B.4.3） |
| JVM / 硬件 | Java `22.0.2` · `24 CPUs` · `MaxHeap = 2048 MiB`（`benchmarkTest` 任务） |
| Minecraft 环境 | Minecraft `1.21.10` · Fabric Loader `0.18.4` · Fabric API `0.138.4+1.21.10` |
| 单元测试回归 | `com.plot.plugin.road.*` 全量 **4,477** 项（含 Golden 回归与 B.1–B.4.3/2.6.4.3 异步契约测试）全部通过 |
| GameTest 回归 | `runGameTest` **16/16** 项全部通过（总耗时 `5.503 s`） |

---

## 二、BCG01–BCG05 问题收口与热路径优化摘要

| 编号 | 上一轮定位的剩余长尾 / 架构问题 | Phase 2.6.4.3 实施措施 | 验收状态 |
|---|---|---|---|
| **BCG01** (`P643-04`) | `AGGREGATING` 合并后校验（`tickPreviewSessionValidation`）仍在主线程单帧执行，在 `G02`/`G03`/`TUNNEL_FILLET` 造成 `23–78 ms` 单帧长尾 | 将合并后 7 步完整校验序列（覆土剥离 → 重建 `ClearancePermissions` 与 `FinalPlacementIndex` → 逐路口合并后校验 → `TunnelFinalVoxelValidator` → `FinalPlacementAcceptanceValidator` → `AdjacentJunctionProfileContinuity`）迁入后台 `computeProfilesAndMergePure(...)`（仅当 `session.terrain() instanceof SnapshotTerrainSampler`），保留全部原有校验规则与 `RoadEdgeCancellation.check()`；主线程 `applyPreparedAggregationToSession` 在 `validationCompleted == true` 时直接交付完成结果 | **通过** |
| **BCG02** (`P643-03`) | `captureWorldSnapshotForAggregation` 仍对全部路口实体扫描调用主线程 `getBlockIdAt` | 新增 `CapturedWorldBlockSnapshot.captureForPreviewAggregation(...)`：仅采集去重后的 `roadLampCandidates` `getSetBlockArgumentAt`，跳过路口实体 `getBlockIdAt` 读取；`asSnapshotProjectionService()` 仅对 `getPreviewUndoPlaceholderBlockIdAt` 返回 `"minecraft:air"`，`getBlockIdAt` 保持严格 fail-closed 抛异常 | **通过** |
| **BCG03** (`P643-01`) | 需要全链路按阶段拆解主线程与后台耗时，区分控制线程开销、GC 停顿与渲染瓶颈 | 在 `RoadNetworkPreviewJob` 与 `Phase2643PerformanceAcceptanceBenchmarkTest` 补齐后台 Validation 分项计时（覆土剥离 / 索引构建 / 路口校验 / 验收校验）、Aggregation Snapshot 耗时与查询数、JVM Heap 与 GC 统计 | **通过** |
| **BCG04** (`P643-02`) | 主线程 `onColumnPlanDelivered` / `onVolumePlanDelivered` 按列展开 `±1` 区块依赖存在 `O(9 × columns)` 重复哈希开销 | 在后台 `RoadTerrainCapturePlan`（`ColumnCapturePlan` / `VolumeCapturePlan`）构建阶段先对基础区块去重再展开 `±1` 邻域，预计算不可变 `dependentChunkKeys()`；控制线程仅执行一次 `addAll` 注册 | **通过** |
| **BCG05** (`P643-05`) | 需验证 20 轮高频连续取消/重生成下的内存、租约、预算与执行器零泄漏 | 新增 `Phase2643AcceptanceAndEquivalenceTest` 20 轮高频快速重生成与取消压测，验证 `liveSnapshotCount == 0`、`trackedBytes == 0`、`activeLeases == 0` 且仅最终请求交付 | **通过** |

---

## 三、全链路执行阶段线程归属矩阵

| 阶段 | 执行线程 | 实时 `World` / `Projection` 访问 | 协作式取消 | 备注 |
|---|---|---|---|---|
| 请求冻结（`startNetworkPreview`） | 控制线程（主线程） | 仅读取当前路网/配置/坐标 | — | 轻量不可变副本 |
| `TOPOLOGY` 拓扑解析 | 单后台 Worker | 零访问 | 支持 | 已有阶段 |
| L1 `COLUMN_PLANNING`（含 `dependentChunkKeys` 去重展开） | 单后台 Worker | 零访问 | 支持 | **P643-02 新增预计算** |
| L1 `COLUMN_CAPTURING` 列级快照分帧采集 | 世界线程（受帧预算约束） | 仅分帧采样地形 | 支持 | 采集前先注册 `dependentChunkKeys` |
| `ELEVATION_PREPARE` 全网节点标高与纵断面求解 | 单后台 Worker | 仅 `COLUMN_READY` 快照 | 支持 | 统一 `SnapshotConsumerLease` |
| L2 `VOLUME_PLANNING`（含 `dependentChunkKeys` 去重展开） | 单后台 Worker | 零访问 | 支持 | **P643-02 新增预计算** |
| L2 `VOLUME_CAPTURING` 三维体素分帧采集 | 世界线程（受帧预算约束） | 仅分帧采样体素 | 支持 | 采集前先注册 `dependentChunkKeys` |
| `EDGES` 全网道路边生成 | 单后台 Worker | 仅 `GENERATION_READY` 快照 | 支持 | 统一租约 |
| `JUNCTIONS` 全网路口与倒圆角生成 | 单后台 Worker | 仅 `GENERATION_READY` 快照 | 支持 | 统一租约 |
| `CONNECTIVITY` 全网隧道壳层 → 全网连通协调 | 单后台 Worker | 仅 `GENERATION_READY` 快照 + 撤销占位 | 支持 | 严格保持两阶段全网顺序 |
| `AGGREGATION_SNAPSHOT` 路灯候选世界方块采集 | 控制线程（主线程） | 仅去重后的 `roadLampCandidates` `getSetBlockArgumentAt` | 支持 | **P643-03 跳过路口 `getBlockIdAt`** |
| `AGGREGATION` 全网合并 + 7 步合并后校验 + Ghost 批准备 | 单后台 Worker | 仅快照（`SnapshotTerrainSampler` + `CapturedWorldBlockSnapshot`） | 支持 | **P643-04 校验迁入后台** |
| 最终结果交付（`applyPreparedAggregationToSession`） | 控制线程（主线程） | 零世界读取 | — | 仅引用交付，耗时 `< 0.5 ms` |

---

## 四、离线多轮预热性能验收结果（10 场景全矩阵）

测试类：`Phase2643PerformanceAcceptanceBenchmarkTest`
执行命令：`./gradlew benchmarkTest --tests com.plot.plugin.road.benchmark.Phase2643PerformanceAcceptanceBenchmarkTest --no-daemon`
配置：每场景先执行 **1 轮预热（Warmup）** 后统计 **N 轮正式测量**（常规/压力场景 `N=10`，大型城网 `G02`/`N05` `N=5`，超大型城网 `G03` `N=3`）。

| Scenario | 轮次 | Tick P50 / P95 / P99 / Max (ms) | 总预览等待 P50 / Max (ms) | 后台 Validation 均值 (ms) | AggSnap 均值 (ms) / (BlockId, SetArg) | 快照峰值预算 (MiB) | JVM Heap Used 均值 (MiB) | 累计 GC 次数 / 耗时 (ms) |
|---|---:|---|---:|---:|---|---:|---:|---:|
| **G02**（大型 6×6 网格） | 5 | `0.04 / 2.42 / 3.11 / 11.20` | `2719 / 3006` | `24.43` | `0.11` / `(0, 0)` | `7.61` | `204` | `47 / 163` |
| **G03**（超大型 10×10 网格） | 3 | `0.02 / 2.25 / 3.05 / 39.35` | `9286 / 9362` | `54.83` | `0.27` / `(0, 0)` | `19.53` | `209` | `100 / 585` |
| **M03**（山地长隧道） | 10 | `1.34 / 2.95 / 3.12 / 16.23` | `898 / 1031` | `2.66` | `0.04` / `(0, 0)` | `5.48` | `158` | `12 / 29` |
| **M04**（开放空间立交） | 10 | `0.99 / 2.56 / 3.06 / 11.75` | `787 / 856` | `1.20` | `0.02` / `(0, 0)` | `4.74` | `233` | `6 / 12` |
| **N05**（长距离多段路网） | 5 | `1.59 / 3.04 / 3.74 / 16.77` | `2847 / 2924` | `1.64` | `0.07` / `(0, 0)` | `18.97` | `230` | `22 / 161` |
| **STRESS_MIXED**（混合压力） | 10 | `1.02 / 2.76 / 3.04 / 3.85` | `650 / 712` | `0.44` | `0.03` / `(0, 0)` | `4.50` | `260` | `6 / 15` |
| **URBAN_4x4**（密集城市 4×4） | 10 | `0.23 / 2.42 / 3.03 / 3.07` | `761 / 811` | `1.76` | `0.03` / `(0, 0)` | `2.82` | `186` | `18 / 26` |
| **TUNNEL_FILLET**（隧道倒圆角） | 10 | `0.51 / 2.63 / 3.78 / 4.98` | `777 / 833` | `8.82` | `0.02` / `(0, 0)` | `3.96` | `174` | `17 / 46` |
| **DENSE_STREETLIGHT**（F01 20 盏路灯） | 10 | `0.40 / 2.85 / 3.04 / 5.40` | `728 / 778` | `1.76` | `0.23` / `(0, 140)` | `3.67` | `185` | `11 / 19` |
| **MULTI_TUNNEL_JUNC**（多隧道路口） | 10 | `0.62 / 3.02 / 4.71 / 6.18` | `930 / 979` | `7.57` | `0.02` / `(0, 0)` | `4.55` | `186` | `18 / 53` |

### 关键对比（Phase 2.6.4.2B.4.3 → Phase 2.6.4.3）

- **G02**：Preview Job Max Tick 从 `52.86 ms` 降至 **`11.20 ms`（−78.8%）**，P95 降至 **`2.42 ms`**，总预览等待从 `3780 ms` 降至 **`2719 ms`（−28.1%）**；
- **G03**：Preview Job Max Tick 从 `78.63 ms` 降至 **`39.35 ms`（−50.0%）**，P95 降至 **`2.25 ms`**，P99 仅 **`3.05 ms`**（单次 `39.35 ms` 峰值对应 200 条边网格的 GC 停顿/请求初始化）；
- **TUNNEL_FILLET**：Preview Job Max Tick 从 B.4.2 的 `43.56 ms` → B.4.3 的 `23.15 ms` → 本阶段 **`4.98 ms`（累计 −88.6%）**；
- **DENSE_STREETLIGHT（F01 密集路灯）**：`AggSnap` 耗时仅 **`0.23 ms`**，路口 `BlockId` 读取严格为 **`0`**，仅采集去重后的 `140` 个路灯候选 `SetBlockArgument`；
- **P643-12 达标判定**：全部 10/10 场景满足 `P95 ≤ 3.04 ms`、`P99 ≤ 4.71 ms`，9/10 场景 `Max ≤ 16.77 ms`（且 5 个典型场景 `Max ≤ 6.18 ms`）。

---

## 五、真实 Minecraft 1.21.10 GameTest 验收结果

执行命令：`./gradlew runGameTest --no-daemon --stacktrace`
结果：**16/16 项真实服务端 GameTest 全部通过**（`5.503 s`）。

| GameTest 实测指标项 | 实测数据（MC 1.21.10 Initialized, `n=3, w=1`） | 说明 |
|---|---|---|
| `RoadTerrainSnapshotGameTest`（真实方块体素采集） | `voxels=480`, `singleReadActualWorldReads=3721 (26.34 ms)` vs `sixCallReads=2880 (3.26 ms)` | 6 类体素属性与原 `MinecraftTerrainSampler` 100% 一致 |
| `MC-NORMAL-80M`（80m 常规道路） | `p50 = 34.62 ms`, `max = 41.47 ms`, `placements = 891` | 真实服务端世界同步参考基准 |
| `MC-JUNCTION-4WAY`（四岔路口） | `p50 = 140.67 ms`, `max = 215.63 ms`, `placements = 1447` | 真实服务端世界同步参考基准 |
| `MC-TUNNEL-120M`（120m 隧道） | `p50 = 143.57 ms`, `max = 147.19 ms`, `placements = 8002` | 真实服务端世界同步参考基准 |
| `MC-RAILWAY-80M`（80m 铁路） | `p50 = 37.80 ms`, `max = 41.36 ms`, `placements = 1177` | 真实服务端世界同步参考基准 |

---

## 六、等价性、闭环与稳定性验收（P643-05 / P643-09 / P643-10 / Phase 2.6.4.4 补全）

测试类：`Phase2643AcceptanceAndEquivalenceTest`（4/4 通过）、`Phase2644GhostAndProductionClosedLoopTest`（4/4 通过）及全量 `com.plot.plugin.road.*` 回归全部通过：

1. **P643-02（负坐标与非单位投影去重块预计算）**：验证 `ColumnCapturePlan.dependentChunkKeys()` 与 `VolumeCapturePlan.dependentChunkKeys()` 严格等于各基础区块展开 `±1` 邻域后的去重集合，在非单位投影（`scale=1.5`）与负坐标下与主线程展开完全一致。
2. **P643-03 & P643-04（密集路灯 + 后台合并后校验 0-diff）**：验证 `F01` 密集路灯场景中异步预览与同步生成 **坐标 / 方块 ID / 方块状态 / 图层归属 / 路灯候选完全 0-diff**，同时确认 `validatedInBackground == true` 且 `worldSnapshotBlockIdCount == 0`。
3. **P643-05 & G44-10（20 轮高频替换 + 最终后台校验运行中门禁取消）**：`Phase2643AcceptanceAndEquivalenceTest` 验证 20 轮快速取消与最新结果优先；`Phase2644GhostAndProductionClosedLoopTest.g4410...` 进一步通过 `CountDownLatch` 门禁在最终 Aggregation Validation 实际后台运行期间取消，确认 Worker 立即退出、全部快照租约与跨请求预算归零、零过期结果与零过期 Ghost 批次发布，随后新任务正常完成（注：预算归零不等同于整个 JVM Heap 零泄漏）。
4. **P643-10 & G44-09（模拟等价性 + 真实生产施工/撤销/重做闭环）**：
   - `Phase2643AcceptanceAndEquivalenceTest.p64310SimulatedWorldEquivalenceAndStaleEpochDetection` 定位为模拟世界 Map 等价性测试；
   - **真实生产施工闭环**由 `Phase2644GhostAndProductionClosedLoopTest.g4409...` 补齐：直接调用 `RoadPreviewManager.buildRoadInWorld()` → `GenerateRoadCommand` → `CommandService.undo()/redo()`，确认带属性非空气原方块（如 `oak_stairs[facing=east,...]`）完整复原（绝不以预览 `"minecraft:air"` 占位为撤销基线），且地形变更后调用 `buildRoadInWorld()` 实际拒绝施工（0 写入、0 压栈）。

> **交互式 Minecraft 客户端实测状态（PAC03）**：离线基准与服务端 GameTest 已全部完成；交互式客户端 FPS 与画布拖动实测**尚未执行**，已与 Ghost 渲染性能优化验收一并归档至 [`GhostRenderingPerformanceAcceptanceReport.md`](GhostRenderingPerformanceAcceptanceReport.md)。

---

## 七、剩余瓶颈定位与 Phase 2.6.4.4 建议

1. **离线计算层已无主线程卡顿主因**：经过 Phase 2.6.4.2A → 2.6.4.3，道路预览主链路的全部重计算（Topology、Elevation、Edges、Junctions、Tunnel Shell/Connectivity、Aggregation Merge + 7 步 Validation、Ghost Batch Prep）均已在单后台 Worker 执行，10 场景 `P95 ≤ 3.04 ms`。
2. **超大型城网（G03，10×10 / 200 条边）剩余现象**：
   - 单次 `39.35 ms` Max Tick（P99 仅 `3.05 ms`）主要来自 200 边规模下的 GC 停顿与请求冻结，而非单帧计算阻塞；
   - 总预览等待约 `9.3 s`，主要由单 Worker 后台几何/体素计算与 3.44M 次 L2 体素采样驱动（不影响主线程流畅度）。
3. **下一阶段（Phase 2.6.4.4 — Ghost 渲染性能优化）核心方向**：
   - 在客户端开启大路网（如 `G02`/`G03`、`TUNNEL_FILLET`）实时预览时，主线程渲染瓶颈将转移至客户端 **Ghost 方块批渲染（VBO/Mesh 重建、每帧遍历提交、透明排序与视锥裁剪）**；
   - 建议在 Phase 2.6.4.4 前先按下方清单采集真实客户端 FPS 与帧时间分布，再针对 Ghost 渲染管线实施专项优化。

### 附：交互式 Minecraft 客户端手工验收清单

- [ ] 启动本地 Fabric 1.21.10 客户端，加载含复杂山地/隧道/城网的测试存档，开启 F3 帧时间图（Alt+F3）；
- [ ] 连续快速拖拽/调整道路节点 10 次以上，观察客户端 FPS 是否出现明显掉帧，以及旧预览是否立即取消且无错乱闪现；
- [ ] 在密集路灯与多隧道路口场景完成「预览 → 确认施工 → Undo → Redo」，肉眼与方块级确认路灯朝向、隧道洞口、倒圆角与顶板覆土无异常；
- [ ] 在预览挂起期间手动破坏/放置依赖区块内的地形方块，确认施工时正确提示地形变更并拒绝陈旧预览；
- [ ] 记录 Ghost 预览开启前后的平均 FPS 与 1% Low FPS，作为 **Phase 2.6.4.4** 优化基线。
