# Plot_Mod Ghost 预览数据管理、画布渲染性能与生产闭环验收报告（Phase 2.6.4.4）

> **严格口径声明**：
> - 本报告中的 Ghost 数据管理基准数据来自 **离线 JVM 基准测试**（`Phase2644GhostBlockBenchmarkTest`），不代表交互式 Minecraft 客户端 OpenGL 渲染帧率（FPS）；
> - 服务端真实世界等价性来自 **`runGameTest`（16/16 通过）**，不替代交互式客户端渲染验收；
> - **交互式 Minecraft 客户端 FPS / 帧时间 P50/P95/P99 / 1% Low FPS / 鼠标拖动实测（G44-08）当前状态为「未执行（待人工启动本地客户端复核）」**，详见文末未执行人工清单。

---

## 一、开发基准与验证环境

| 项目 | 详情 |
|---|---|
| 验收阶段 | Phase 2.6.4.4 — Ghost 预览数据管理、画布渲染性能及生产闭环收口 |
| 开发基准提交 | `96ec48caa513c9f2686b52f41172bdef0cd9bd69`（Phase 2.6.4.3） |
| JVM / 硬件 | Java `22.0.2` · `24 CPUs` · `MaxHeap = 2048 MiB`（`benchmarkTest` 任务） |
| 单元测试回归 | `com.plot.plugin.road.*` + `com.plot.infrastructure.event.block.*` + `com.plot.core.command.*` + `earthwork` / `pattern` / `powerline` 全部通过 |
| Minecraft GameTest | `runGameTest`（Minecraft `1.21.10` · Fabric Loader `0.18.4`）**16/16** 全部通过（`5.073 s`） |

---

## 二、已确认性能问题与实际修复位置（G44-01 ~ G44-06）

| 编号 | 确认的问题 | 实际修改文件与位置 | 修复措施 |
|---|---|---|---|
| **G44-01** (`PAC04`) | `GhostBlockManager` 维护未曾被任何查询读取的 `CopyOnWriteArrayList<String> blockIds`，批量写入/清理触发 O(N²) 数组复制 | `src/main/java/com/plot/infrastructure/event/block/GhostBlockManager.java` | 直接删除 `blockIds` 及其全部 `add/remove/clear`；保留 `ghostBlocks` 与 `ownerBlockIds` 并在统一 `mutationLock` 下校验索引一致性（`areIndicesConsistent()`） |
| **G44-02** (`PAC05`) | `getVisibleGhostBlocks(ownerId)` 与 `getVisibleGhostBlockCount(ownerId)` 遍历全局 `ghostBlocks.values()`（O(全局方块数)），大型道路预览拖慢 `LINE_TO_BLOCK` 等小 Owner | `src/main/java/com/plot/infrastructure/event/block/GhostBlockManager.java` | 改为仅扫描 `ownerBlockIds.get(resolvedOwner)`（O(owner blocks)），并引入按 Owner 隔离的版本化不可变快照缓存（命中 O(1) 零分配，修改 A Owner 不使 B Owner 缓存失效；`GhostBlock.setVisible` 同步联动失效） |
| **G44-03** | `addGhostBlocks` 逐方块入锁/写日志，`replaceGhostBlocks` 先清后加非原子 | `src/main/java/com/plot/infrastructure/event/block/GhostBlockManager.java` | 单次批次锁内原子更新两套索引与 Owner 版本号，保留 `IGhostBlockService` 公共接口不变 |
| **G44-04** | `RoadPreviewManager` 分批提交 Ghost 时需显式绑定 `requestSeq` 与取消令牌 | `src/main/java/com/plot/plugin/road/manager/RoadPreviewManager.java` | 新增 `pendingGhostRequestSeq`，在 `beginPrebuiltGhostProjection` / `beginGhostProjection` 绑定并在 `tickGhostProjection` 严格校验，取消/失效/换请求立即中止并仅清理 `ROAD` Owner |
| **G44-05** (`PAC06`) | 明确实际渲染通道边界 | `GhostBlockWorldRenderer.java`、`RoadOverlayCompositor.java`、`RoadOverlayRenderer.java`、`RoadJunctionOverlayRenderer.java` | 确认 `GhostBlockWorldRenderer` 仅渲染 `GhostBlockOwners.LINE_TO_BLOCK`（世界线框）；道路预览在画布侧走 `RoadOverlayCompositor` → `RoadOverlayRenderer` / `RoadJunctionOverlayRenderer`，未对道路误建世界 VBO/Mesh |
| **G44-06** | `RoadOverlayRenderer` 每帧对每条走廊重复执行 O(n²) 耳切三角化（`PolygonTriangulator.triangulate` / `RegionTriangulator.bridgeAllHoles`）与 O(n²) 自交检测（`PolygonValidator.hasSelfIntersection`），无视口裁剪且每顶点 `new Vec2d` | `RoadOverlayRenderer.java`、`RoadJunctionOverlayRenderer.java`、`RoadOverlayCompositor.java` | 按不可变 `RoadCorridorGeometry` 实例建立 `WeakHashMap` 渲染缓存（缓存三角化、自交标志与世界 AABB，平移/缩放 100% 命中不重建）；接入画布裁剪矩形视口裁剪（兼容旋转角）；复用 `float[2]` 缓冲区调用 `camera.worldToScreen(double, double, float[])` 消除逐顶点分配 |

---

## 三、GhostBlockManager 性能基准（G44-07，离线 JVM）

测试类：`Phase2644GhostBlockBenchmarkTest`
执行命令：`./gradlew benchmarkTest --tests com.plot.plugin.road.benchmark.Phase2644GhostBlockBenchmarkTest --no-daemon --info`
环境：`Java 22.0.2 | CPUs=24 | MaxHeap=2048 MiB`（1 轮 10,000 规模预热后正式测量）

| Scale | Add (ms) | Replace (ms) | OwnerQuery Miss (ms) | OwnerQuery Hit (µs) | ClearOwner (ms) | ClearAll (ms) | HeapUsed (MiB) | GC (cnt/ms) |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 1,000 | `1.01` | `0.97` | `0.18` | `1.3` | `0.12` | `1.88` | `38` | `0 / 0` |
| 10,000 | `6.71` | `6.00` | `3.23` | `13.6` | `2.38` | `2.03` | `45` | `0 / 0` |
| 50,000 | `14.16` | `16.88` | `7.72` | `9.7` | `5.79` | `4.87` | `94` | `0 / 0` |
| 100,000 | `28.23` | `67.28` | `5.88` | `10.5` | `6.37` | `4.49` | `114` | `2 / 43` |
| 250,000 | `145.10` | `87.98` | `14.74` | `8.7` | `17.04` | `6.84` | `272` | `3 / 79` |
| 500,000 | `148.27` | `224.70` | `36.10` | `7.7` | `32.35` | `16.22` | `629` | `4 / 109` |

### 多 Owner 小型查询隔离（`LINE_TO_BLOCK = 100` 格，与大型 `ROAD` 共存）

| ROAD 规模 | `LINE_TO_BLOCK` 首次查询 Miss (µs) | `LINE_TO_BLOCK` 缓存命中 ×1000 次 (µs) |
|---:|---:|---:|
| 1,000 | `9` | `497` |
| 100,000 | `35` | `100` |
| 500,000 | `9` | `132` |

> 结论：50 万规模写入/替换/清理均为线性耗时，已彻底消除 O(N²) 数组复制；`LINE_TO_BLOCK`（100 格）在 50 万道路 Ghost 并存时首次查询仅 `9 µs`、每帧缓存命中仅 `0.13 µs`，完全不随道路规模增长。

---

## 四、画布渲染优化验证、生产施工闭环与稳定性收口（G44-06 / G44-09 / G44-10 / G44-11）

1. **画布缓存与视口裁剪（`RoadOverlayRenderCacheAndCullingTest`）**：同一 `RoadCorridorGeometry` 连续 100 帧渲染仅计算三角化与自交检测 **1 次**（命中 100 次），视口裁剪在 0° 与 45° 旋转下准确剔除视口外走廊。
2. **真实生产施工/撤销/重做闭环（G44-09 / PAC01，`Phase2644GhostAndProductionClosedLoopTest.g4409...`）**：
   - 在含真实非空气带属性方块（`minecraft:oak_stairs[facing=east,half=bottom,shape=straight]`、`minecraft:grass_block[snowy=false]`、`minecraft:oak_log[axis=y]`）的世界中运行异步预览（确认预览记录含 `"minecraft:air"` 占位）；
   - 直接调用生产入口 **`RoadPreviewManager.buildRoadInWorld()`** → 构造并执行真实 **`GenerateRoadCommand`** → 压入真实 **`CommandService`** 历史栈；
   - 验证施工结果与预览 100% 一致；调用 **`CommandService.undo()`** 验证全部被改位置恢复为**原始完整 BlockState**（而非 `"minecraft:air"` 占位）；调用 **`CommandService.redo()`** 验证道路完整恢复；
   - 触发世界地形变化（`RoadCorridorTerrainPrefetch.notifyWorldTerrainChanged()`）后直接调用 **`RoadPreviewManager.buildRoadInWorld()`**，验证 **0 方块写入、0 命令压栈、旧预览失效**。
3. **最终后台 Aggregation Validation 运行中门禁取消（G44-10 / PAC02，`Phase2644GhostAndProductionClosedLoopTest.g4410...`）**：
   - 通过 `CountDownLatch` 门禁在后台 Worker 实际进入终态 7 步校验中途发起取消；
   - 验证取消前快照预算仍被活跃任务持有，放行后 Worker 在取消检查点立即退出、全部资源租约归还、`currentCrossRequestTerrainMemoryBytes() == 0`、零过期结果与零过期 Ghost 批次发布，随后全新请求正常完成。
   - （注：预算归零仅代表快照与租约管理器归零，不等同于整个 JVM Heap 零泄漏。）
4. **跨插件回归（G44-11）**：验证 `ROAD` / `POWER_LINE` / `BUILDING` / `PATTERN` / `EARTHWORK` / `LINE_TO_BLOCK` / `LEGACY` 7 类 Owner 共存隔离、批量替换、可见性切换与清理，`com.plot.infrastructure.event.block.*`、`com.plot.core.command.*`、`earthwork`、`pattern`、`powerline` 回归全部通过。

---

## 五、交互式 Minecraft 客户端真机首轮实测与发现的问题修复（G44-08 / PAC03）

在本地 Minecraft `1.21.10` 客户端（Fabric `0.18.4`、`NVIDIA OpenGL 3.3.0`、集成服渲染距离 `25 chunks`）加载真实复杂山地路网（`2 条道路 · 3 个路口 · 1,446.34 格 · 91,611 方块 · 15 座桥 · 2 条隧道 · 5 盏路灯`）完成首轮交互式客户端实测，并现场捕获修复了 **5 项仅在真实客户端才会暴露的缺陷**：

| 缺陷编号 | 真实客户端现象 | 根因与修复位置 | 修复效果 |
|---|---|---|---|
| **RC-01** | 1,446 格路网生成在 `[Render thread]` 耗时 **95 秒**，连续触发 **11 次 `1 FPS`** 掉帧警告 | `CoordinateTransformer.canvasToMinecraftWorld` 先对相对坐标舍入到 `0.01` 再叠加未舍入的玩家坐标，而 `WorldProjectionSnapshot.toWorld` 先叠加再舍入，导致小数玩家坐标下偏差 `0.004–0.007 > 1e-4`，触发 `RoadPreviewRequest.freezeCoordinatesStrict` 静默回退主线程。已在 `CoordinateTransformer.java` 对齐位级一致投影公式并在 `RoadNetworkPreviewJob.java` 补充管线进入/回退日志 | 完整进入两级地形快照 + `Plot-RoadPreview-Worker` 后台管线，同一 1,446 格路网总耗时从 **95 秒降至 17 秒（5.6×）**，生成与 91,611 个 Ghost 上传期间 **零掉帧警告** |
| **RC-02** | 进入后台管线后在 `hasRoofOverburden` 触发 `IncompleteTerrainSnapshotException [UNCAPTURED] at (923, 75, 946)` | `RoadConstructionClassifier.hasRoofOverburden` 直接将画布坐标 `(int) Math.round(point.x)` 当作世界坐标传给 `TunnelFeasibilityChecker.measureContinuousCoverAbove`。已改为通过 `columnResolver.worldX/worldZ` 转换 | 消除跨坐标空间误查，同时消除了此前由此引发的 `missingLining=111` 与 `protectedOverburdenViolations` |
| **RC-03** | 高边坡处 `RoadSlopeUtils.computeSlopeProfile` 触发 L1 `UNCAPTURED` | `RoadTerrainCapturePlan` 仅读取全局 `config.isIncludeSlopeBatter()`，忽略单条道路及变截面站点的 `slopeBatterMaxRunBlocks` 覆盖。已新增 `computeMaxEdgeSlopeRun` / `computeMaxNodeSlopeRun` 同步覆盖 L1 与 L2 | 全部 8 条边在后台 Worker 100% 通过 L1/L2 严格快照门禁 |
| **RC-04** | 路口倒圆角延伸列在 `JunctionTerrainClearance.clearFloatingAndDecorationsAbove` 触发 L2 顶部 `UNCAPTURED` | `JunctionTerrainClearance` 平交/填方列也扫描至 `cellY + max(24, tunnelThreshold)`，而边胶囊 `aboveDeckMargin` 未统一纳入该净空。已在 `RoadTerrainCapturePlan.computeAboveDeckMargin` 对齐 | 全部 3 个路口在后台 Worker 100% 完成 |
| **RC-05** | 横断面设计器修改材质后误报「路网已在别处变更，本地修改无法保存」、无法关闭，且底部 5 按钮下方多出 `28px` 空白 | `CrossSectionDraftEditor` 将 `pushHistoryOnPicker()` 路由至实时 `ctx.networkManager().pushHistory()` 推进了全局 `networkRevision`；`RoadFloatingEditorShell.footerReserveHeight` 对已在正文内的冲突横幅重复扣除 `28px`。已新增 `pickerHistoryHook()` 写入设计器会话并移除多余页脚预留 | 设计器改材质可正常撤销/确认/关闭，底部按钮布局恢复正常 |

### 仍待补齐的定量交互式客户端项（明确标记为未执行）

- [ ] **未执行**：在固定测试世界/相机/分辨率/JVM 参数下系统化采集 5 组对比场景（无 Ghost / 小型 / 大型 / 多倒圆角隧道 / 分批发布）的精确平均 FPS、帧时间 P50/P95/P99 与 1% Low FPS 表格；
- [ ] **未执行**：在修复该存档路口 `6778a494-...` 的几何/人行道校验问题后，于客户端内实测「确认施工 → Undo → Redo → 改地形拒绝过期施工」全流程体验；
- [ ] **未执行**：在客户端内切换道路与电力/建筑/图案/土方/线转方块插件，肉眼复核 Ghost 无残留。
