# Phase 2.6.3.1 — 道路缓存归属、失效契约与诊断基线

> **基线提交**：`4307a73`（Phase 2.6.2 条件收口）  
> **目标**：在进入 Phase 2.6.3.2（地形缓存治理）与 Phase 2.6.3.3（边/路口级增量复用）之前，建立现有 16 个道路缓存/会话组件的权威台账、14 类操作失效矩阵、地形缓存专项审计、会话对象隔离规范，以及 N04/N05 冷启动根因诊断证据。  
> **原则**：不引入不必要的全局 `CacheManager`，不新增面向用户的缓存配置参数，不放松铁路/隧道授权约束，不将 Minecraft `World` 读取移入后台线程。

---

## 一、PCA01：现有 16 个道路缓存 / 会话组件清单

| # | 类名 | 缓存内容 | 权威源 | 所有者 | 创建时机 | 生命周期 | 依赖项 / 键 | 失效入口 | 跨线程 | 内存上限与释放 | 陈旧风险评估 |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 1 | `RoadStationingReadCache` (`station/`) | `segments`、`stationable`、`domainMaps`、`seamOffsets`、`haSampleScanCount`、`sessionObjects`（路口排除/几何/边路面 Y） | 冻结的 `generationNetwork` 快照 | `RoadNetworkPreviewSession`（每会话 1 实例） | `beginPreviewSession` 构造会话时 | 单次预览会话；`ThreadLocal ACTIVE` 仅在单 tick `Scope` 内激活 | 对象身份 `cache.network == network` + `(roadId, loopSeam)` / 自定义 record key | `Scope.close()` 清 `ThreadLocal`；会话结束/取消后随对象 GC | 否（单线程主线程 + `ThreadLocal`） | 无显式条数上限，按单次快照边/路口数线性增长；会话丢弃即全量释放 | **低**：严禁用于可编辑 live 路网；仅绑定冻结快照 |
| 2 | `RoadCorridorTerrainPrefetch` (`terrain/`) | 世界走廊地表列快照（`ColumnKey → 表面/水体/重力块信息`）、`lastPrefetchColumnKeys`、`lastPrefetchChunkKeys` | Minecraft `World` 方块状态 | 静态全局单例（`LOCK` 同步） | 预览/纵断面采样调用 `resolve()` / 异步预取请求 | 跨预览复用，直至世界切换、地形世代变更或插件卸载 | `(worldKeyId, geometryFingerprint, WORLD_TERRAIN_EPOCH)` | `notifyWorldTerrainChanged()`、`notifyWorldBlockChanged(worldKey, pos)`、`clear()`（项目切换/`onDisable`） | 是（主线程读 `World` + 锁保护的静态状态，服务端/客户端回写经 `LOCK`） | `MAX_COLUMNS = 24_000`；超出时覆盖/截断；`clear()` 全量清空 | **中高**：放置方块/地下空洞/外侧边坡未全覆盖，需配合探针与用户重算兜底（见第三节） |
| 3 | `RoadWorldTerrainProbe` (`terrain/`) | 无持久缓存状态（纯无状态探针，输出结果存于 `RoadPreviewManager.lastWorldTerrainSampleFingerprint` / `lastRoadGeometryFingerprint`） | Minecraft `World` 地表 Y + `RoadNetwork` 节点/中心线 | 无（工具类；指纹字段归 `RoadPreviewManager`） | `syncWorldTerrainPrefetchEpoch()` / 预览启动前 | 单次调用（指纹值保留在 `RoadPreviewManager`） | 最多 `MAX_PROBE_STATIONS = 512` 站 × 中心与 `±4.0` 格法向偏移 | `forceWorldTerrainResample()` / `invalidatePreview()` 重置指纹为 `0L` | 否（主线程读 `World`） | 临时 `dense` 列表按整网采样分配后再抽稀至 512 | **高**（若被误当成唯一有效性证明）：存在 6 类盲区（见第三节） |
| 4 | `RoadTerrainProfileCache` (`profile/terrain/`) | 每条道路的 Level-1 地形纵断面采样 `RoadTerrainProfileData` | Minecraft `World` 沿线地表采样 | `RoadPreviewManager`（实例字段 `terrainProfileCache`） | 地形采样任务 `RoadTerrainProfileSamplingJob` 完成并校验 live 几何后 `put(data)` | 跨普通建造预览清除保留；直至世界/项目切换、强制刷新或插件卸载 | `TerrainProfileKey`（见 #5） | `invalidate(roadId)`、`clear()`（`clearTerrainProfileCache()`，在项目切换/切离面板/`onDisable` 调用） | 否（主线程读写） | 每 `roadId` 1 条，无总条数上限；`clear()` 清空 | **低**：查询时用 `isFresh(key)` 校验几何、投影、地形世代与间距 |
| 5 | `TerrainProfileKey` (`profile/terrain/`) | Level-1 地形纵断面缓存键（不可变 record） | 世界会话键 + 道路几何 + 坐标变换 + `worldTerrainEpoch` | 值对象（作为 `RoadTerrainProfileData` 字段与查找键） | 每次查询/发起地形采样时构建 | 瞬态/随 `RoadTerrainProfileData` | `(worldId, roadId, geometryFingerprint, transformFingerprint, terrainEpoch, sampleSpacing)` | 值变更即自然失配 | 不可变（线程安全） | 极小（固定 6 字段） | **低**：依赖 `worldTerrainEpoch` 是否及时递增 |
| 6 | `ProfileCompileInputsFingerprint` (`pipeline/profile/`) | 纵断面求解完整输入指纹（不可变 SHA/hash 值对象） | 路网几何、平曲线、交叉口、高程约束、纵断面模式/平高程/最大坡度、地形世代、世界边界、算法版本、编辑源与编辑几何签名 | 值对象（由 `VoxelProfilePreviewKey` 与纵断面编辑器持有） | 触发体素纵断面预览或工作副本校验时 | 瞬态/随 `VoxelProfilePreviewKey` | 全量 12 维输入（含编辑器工作副本 `editedGeometrySignature`，**不依赖** live `networkRevision`） | 任一输入变化即指纹变化 | 不可变（线程安全） | 极小 | **极低**：专门解决编辑器工作副本未 bump 正式 `networkRevision` 的陈旧问题 |
| 7 | `VoxelProfilePreviewKey` (`profile/edit/`) | 纵断面编辑器体素预览键（不可变 record） | `roadId` + `ProfileCompileInputsFingerprint` + 工作副本编辑状态 | `VoxelProfilePreviewSlot` | 编辑器请求体素预览时 | 随槽位替换 | `(roadId, inputsFingerprint, ...)` | 新键替换旧键 | 不可变（线程安全） | 极小 | **低**：与 `ProfileCompileInputsFingerprint` 联动 |
| 8 | `VoxelProfilePreviewSlot` (`profile/edit/`) | 单条道路纵断面编辑器的最新体素预览结果与状态机（`EMPTY/COMPUTING/READY/FAILED`） | 纵断面编辑器工作副本 + 地形采样 | 纵断面编辑器窗口会话 | 打开纵断面编辑器或 PVI 编辑触发重算时 | 纵断面编辑器窗口生命周期 | `VoxelProfilePreviewKey` | 新键提交覆盖、`invalidate()`、窗口关闭/丢弃会话 | 否（主线程） | 仅 1 槽位（固定 O(1)） | **低**：渲染层 `ProfileRenderCache` 键包含槽位 `state.ordinal()` 与 `key.hashCode()` |
| 9 | `ProfileRenderCache` (`profile/`) | 纵断面图静态层缓存（`totalStation`、`staticPlotRange`、`staticMinRaw/MaxRaw`、`intersections`） | `RoadProfileChartData` + 交叉口列表 + 平高程覆盖层 | `VerticalProfileChartCache`（字段 `profileRenderCache`） | 首次渲染纵断面图表或 key 失配时 | 纵断面编辑器生命周期（PVI 拖动不重建） | `computeKey(roadId, networkRevision, terrainRevision, chartFingerprint, voxelStateOrdinal, voxelKeyHash)` | `VerticalProfileChartCache.invalidateRenderCache()` / `clear()` | 否（UI 渲染线程） | 仅 1 条不可变 record | **中低**：依赖 `Objects.hash`（64→32 bit 截断为 `int` 再转 `long`），极端情况下存在哈希碰撞理论风险；且 `networkRevision` 未变时依赖 `voxelKeyHash` 与 `chartFingerprint` 区分工作副本 |
| 10 | `VerticalProfileChartCache` (`ui/profile/`) | `cachedChartData`（overview 合成图 fallback）+ `profileRenderCache` | `RoadPreviewManager.getOverviewChart()` | 纵断面编辑面板 `RoadVerticalProfilePanel` | 每帧 `resolveChartData` / `resolveRenderCache` | 纵断面编辑器生命周期 | `(roadId, networkRevision/windowSession.openRevision, terrainRevision, roadLength ±1e-3)` | `clear()`（切道路/关闭编辑器/丢弃会话）、`invalidateRenderCache()` | 否（UI 渲染线程） | 仅 1 份图表引用 + 1 份 `ProfileRenderCache` | **低**：`matchesChartFallbackIdentity` 校验道路 ID、双修订号与道路长度 |
| 11 | `AutoGradeSeparationRecommendationCache` (`road/`) | 单个立交节点或交叉口的自动立交推荐评估结果 | `RoadGenerator.evaluateGradeSeparation()` + 客户端 `World` 地形 | `RoadGradeSeparationControls`（字段 `autoGradeSeparationCache`） | ImGui 渲染立交属性面板时 | UI 控制器生命周期 | `(networkRevision, "node:"/"crossing:" + id, configVersion, worldVersion(world, terrainRevision))` | `clear()`（**注意**：当前未挂入 `invalidateDiagnosisCaches()`，仅靠 key 失配刷新） | 否（UI 渲染线程） | 仅 1 条（`lastKey` + `lastRecommendation`） | **低**（key 含 `world` identity + `terrainRevision` + `configVersion` + `networkRevision`），但建议后续在 `onDisable`/切项目时显式 `clear()` |
| 12 | `RoadOverlayWarningCache` (`overlay/`) | 画布叠加层警告道路 ID 集合 `Set<String>` | `RoadCenterlineShapeValidator.validate(network)` | `RoadRepairDiagnosisCache` → `RoadUiContext` | 每帧画布叠加层渲染调用 `warnings(network, revision)` | `RoadUiContext` 生命周期 | `(network 对象身份, networkRevision)` | `invalidate()`（经 `RoadRepairDiagnosisCache.invalidate()` → `RoadUIManager.invalidateDiagnosisCaches()`） | 否（UI 渲染线程） | 仅 1 份不可变 `Set<String>` | **低**：双检 `network == cachedNetwork && networkRevision == cachedRevision` |
| 13 | `RoadRepairDiagnosisCache` (`repair/`) | 单条道路的修复诊断问题列表 `List<RoadRepairIssue>`（含 Crossing 注册完整性探测结果） | `RoadCrossingReconciler.probeRegistryCompleteness` + `RoadAutoRepair.diagnose` | `RoadUiContext` | 渲染 Auto Repair 横幅 / Topology Hints 时 | `RoadUiContext` 生命周期 | `(liveNetwork 身份, networkRevision, roadId, adoptPending)`（非 live 网不缓存） | `invalidate()`（项目加载、`onDisable`、`RoadUIManager.invalidateDiagnosisCaches()`） | 否（UI 渲染线程） | 仅 1 条列表 + 内部 `RoadOverlayWarningCache` | **中低**：未将 `configVersion` 纳入键；若仅修改影响 `RoadAutoRepair.diagnose` 的 config 字段而未 bump `networkRevision`，可能短时陈旧 |
| 14 | `RailDesignIndex` (`pipeline/marking/`) | 单次 `RoadGenerationResult` 内铁路设计轨迹空间索引（`railColsByXZ`、`ownerEdgeIdsByPos`、`junctionParticipantEdgesByPos`、按列索引） | 所属 `RoadGenerationResult` 的铁路设计集合 | `RoadGenerationResult`（延迟构建字段 `cachedRailDesignIndex`） | 首次调用 `result.railDesignIndex()` 时 | 随 `RoadGenerationResult`；任一受控铁路集合变更使 `railDesignVersion` 递增即自动重建 | `railDesignVersion == cachedRailDesignVersion`（O(1) 版本检查） | 自动版本失效 + `invalidateRailDesignIndex()`；Phase 2.6.3.1 已封堵跨结果共享与集合旁路修改（PIC01/PIC02） | 否（单线程生成/验证） | 与该结果中铁路格点数线性相关；随 `RoadGenerationResult` 释放 | **极低**（PIC01/PIC02 修复后所有写入口均冻结副本并递增版本） |
| 15 | `RoadPreviewManager` (`manager/`) | `lastGenerationResult`、`lastNetworkGenerationResult`、`lastEdgeResults`、`lastNodeElevations`、`lastRoadProfiles`、`overviewChartCache`、`autoTerrainRequestTokens`、`terrainProfileCache`、`previewJob` | `RoadNetworkGenerator` 完整预览/轻量纵断面采样 + `RoadTerrainProfileCache` | `RoadSystemPlugin`（单实例） | 插件 `onEnable` 创建；各缓存字段在预览/采样完成时写入 | 插件启用期间；`clearPreview()` / `invalidatePreview()` / `clearTerrainProfileCache()` 分层清理 | `previewWorldKey`、`terrainRevision`、`lastRoadGeometryFingerprint`、`lastWorldTerrainSampleFingerprint`、`OverviewChartCacheEntry` | `handleNetworkChanged(RoadChangeKind)`、`invalidatePreview()`、`clearPreview()`、`clearTerrainProfileCache()`、`forceWorldTerrainResample()` | 否（主线程；`previewJob` 分帧 tick） | `lastGenerationResult` 与 `lastEdgeResults` 占主要预览内存；`overviewChartCache` 按道路数线性；`clearPreview()` 释放大对象 | **低**：建造前 `isBuildPreviewCurrent()` 强制核对 `previewNeedsRecalc`、世界键、无运行任务、无挂起编辑 |
| 16 | `RoadNetworkPreviewSession` (`road/`) | `generationNetwork` 快照、`stationingCache`、`networkResult`、`pendingRoadProfiles`、`pendingAggregate`、`completedPreview`、`sharedClearancePermissions`、`validationColumnIndex`、`validationFinalIndex` | `sourceNetwork` 快照 + `TerrainSampler` | `RoadNetworkPreviewJob`（单次预览任务持有） | `RoadNetworkGenerator.beginPreviewSession()` | 单次分帧预览任务；完成/取消/失败后随 `RoadNetworkPreviewJob` 从 `RoadPreviewManager.previewJob` 置空释放 | 快照绑定（不可变拓扑） | `RoadNetworkPreviewJob.cancel()` / 完成 / 失败 → `RoadPreviewManager` 释放 job 引用 | 否（主线程每帧推进） | 持有全网边/路口结果与终态索引；**需确保取消/失败后立刻解除 job 引用** | **低**：跨会话完全隔离，不共享可变状态 |

---

## 二、PCA02：14 类操作缓存失效矩阵

图例：
- **复用**：缓存继续有效，不需重建
- **失效**：必须清除或通过版本/指纹失配触发重建
- **仅显示刷新**：仅影响 UI 展示或标记建造预览过期，底层地形/纵断面采样可保留
- **N/A**：该组件不涉及或仅随单次预览会话存在

| # | 用户 / 世界操作 | `RoadChangeKind` / 触发源 | `RoadStationingReadCache` & `PreviewSession` | `RoadCorridorTerrainPrefetch` | `RoadTerrainProfileCache` | `ProfileCompileInputsFingerprint` / `VoxelProfilePreviewSlot` | `ProfileRenderCache` / `VerticalProfileChartCache` | `AutoGradeSeparationRecCache` | `RoadOverlayWarningCache` & `RepairDiagnosisCache` | `RailDesignIndex` | `RoadPreviewManager` (`lastGenerationResult` / `lastEdgeResults`) |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 1 | 节点平移 / 折线点编辑 / 平曲线调整 | `GEOMETRY`（bump `networkRevision`） | 失效（取消在途会话） | **复用世界世代**（按新几何指纹按需重取，不冲刷 `WORLD_TERRAIN_EPOCH`） | 失效（`geometryFingerprint` 变更） | 失效（几何指纹变更） | 失效（`networkRevision` 变更） | 失效（`networkRevision` 变更） | 失效（`networkRevision` 变更） | N/A（随旧结果丢弃） | 全量失效（`invalidatePreview`） |
| 2 | 新增/删除道路、拆分/合并拓扑 | `GENERAL` / `GEOMETRY`（bump `networkRevision`） | 失效 | 复用世界世代（新几何指纹重取） | 失效（相关道路键失配） | 失效 | 失效 | 失效 | 失效 | N/A | 全量失效（`invalidatePreview`） |
| 3 | 横断面宽度 / 车道 / 材质 / 附属设施修改 | `CROSS_SECTION`（bump `networkRevision`） | 失效（取消在途建造预览） | 复用（地表未变；注：加宽后新走廊边可能超旧预取范围，依赖走廊几何/宽度指纹） | **复用**（中心线地表不变） | 失效（若影响断面/高程编译参数） | 仅显示刷新（`overviewChartCache` 清空） | 失效（`networkRevision` 变更） | 失效 | N/A | **部分失效**：`lastGenerationResult` 失效，`lastEdgeResults` 纵断面采样保留 |
| 4 | 纵断面编辑器工作副本拖动 PVI（**未提交**） | 编辑器本地状态（**不 bump 正式 `networkRevision`**） | N/A（编辑器独立工作副本） | 复用 | 复用 | **失效**（`ProfileCompileInputsFingerprint` 含工作副本 `editedGeometrySignature`，不依赖 live `networkRevision`） | `ProfileRenderCache` 仅在 `voxelKeyHash` / `chartFingerprint` 变更时刷新；**PVI 拖动不重建静态层** | 复用（live 网未变） | 复用（live 网未变） | N/A | 复用（live 预览尚未提交） |
| 5 | 纵断面编辑提交（PVI / 竖曲线 / 纵坡模式） | `VERTICAL_PROFILE`（bump `networkRevision`） | 失效 | 复用 | **复用** | 失效 | 失效（`networkRevision` 变更） | 失效 | 失效 | N/A | **部分失效**：建造预览过期，保留 `lastEdgeResults` |
| 6 | 交叉口 / 立交高程关系修改（上下层/主路/立交模式） | `JUNCTION`（bump `networkRevision`） | 失效 | 复用 | **复用** | 失效（`intersections` 指纹变更） | 失效 | 失效 | 失效 | N/A | **部分失效**：建造预览过期，保留 `lastEdgeResults` |
| 7 | 全局求解参数修改（最大坡度、桥隧阈值、平高程等） | `GENERATION_SETTINGS`（bump `networkRevision` / `configVersion`） | 失效 | 复用 | 复用（地表未变） | 失效（`maxSlope`/`verticalMode` 等变化） | 失效 | 失效（`configVersion` 变更） | **注意**：若未 bump `networkRevision`，`RepairDiagnosisCache` 需同步失效 | N/A | 全量失效（`invalidatePreview`） |
| 8 | Undo / Redo 历史回退 | `HISTORY`（bump `networkRevision`） | 失效 | 复用世界世代（几何若变按指纹重取） | 惰性校验（`geometryFingerprint`） | 失效 | 失效 | 失效 | 失效 | N/A | 标记过期（保留可复用采样；若几何变则由指纹拦截） |
| 9 | 玩家破坏世界方块 | `PlayerBlockBreakEvents.AFTER` → `RoadCorridorWorldBlockListener` | 若有新预览则重采样 | **精确/局部失效**（校验维度与预取列/区块集合，命中则 bump `WORLD_TERRAIN_EPOCH`） | 惰性失效（`terrainEpoch` 递增） | 失效（`terrainRevision` / `terrainEpoch`） | 失效（`terrainRevision` 递增） | 失效（`worldVersion` 变更） | 复用（纯几何拓扑） | N/A | 需重算预览（建造预览若未重算则待刷新） |
| 10 | 玩家放置方块 / 刷子改地 / 外部指令修改地形 | 无直接事件；靠 `RoadWorldTerrainProbe`（地表）+ `forceWorldTerrainResample()`（用户重算兜底） | N/A | **存在盲区**（见第三节）；用户主动重算时强制 `notifyWorldTerrainChanged()` | 同上（依赖 `WORLD_TERRAIN_EPOCH`） | 同上 | 同上 | 同上 | 复用 | N/A | 探针命中或用户主动重算时失效 |
| 11 | 道路正式施工落地（`buildRoadInWorld` 成功应用方块） | `GenerateRoadCommand` 回调 | 失效（`clearPreview`） | **失效**（显式调用 `notifyWorldTerrainChanged()`） | 惰性失效（`terrainEpoch` 递增） | 失效 | 失效 | 失效 | 复用 | N/A | `clearPreview()` 释放结果与虚影 |
| 12 | 切换世界 / 维度 / 存档（同一项目或跨存档） | `worldSessionKey` 变更 / `ProjectLoadedEvent` | 失效 | **失效**（`activeWorldKeyId` 校验或 `clear()`） | **失效**（`worldId` 变更 + `clearTerrainProfileCache()`） | 失效（`worldBounds` / `terrainRevision`） | 失效 | 失效（`world` identity 变更） | 失效（`invalidateDiagnosisCaches`） | N/A | `previewWorldMatchesCurrent()` 拒绝施工并触发 `invalidatePreview()` |
| 13 | 取消预览 / 切换面板 / 切离道路插件（`hideCanvasPreviews` / `onDeactivate`） | UI 生命周期 | **失效**（`cancelPreviewJobSilently` 丢弃会话） | 复用（跨面板返回可继续使用，直至切世界/卸载） | `hideCanvasPreviews` 调用 `clearTerrainProfileCache()` | 浮窗会话 `discardFloatingEditorSessions()` 丢弃 | 清空 | 保留（下次进入按 key 校验） | 保留（按 revision 校验） | N/A | `clearPreview()` 清除大对象与虚影 |
| 14 | 插件卸载 / 禁用（`RoadSystemPlugin.onDisable`） | 插件生命周期 | 失效（取消 job + 丢弃会话） | **全量清空**（`clear()` + `WorldBlockListener.setEnabled(false)`） | **全量清空**（`clearTerrainProfileCache()`） | 随编辑器会话丢弃 | 随 UI 上下文清空 | 建议在 `onDisable` 同步 `clear()` | **全量清空**（`invalidateDiagnosisCaches()`） | N/A | `clearPreview()` + 释放全部引用 |

> **关键设计约束（针对操作 #4）**：纵断面编辑器工作副本编辑**不递增**正式 `networkRevision`。因此任何消费编辑器工作副本的缓存（`VoxelProfilePreviewSlot`、`ProfileRenderCache`）**绝不能**仅以 `networkRevision` 作为唯一版本键，必须使用 `ProfileCompileInputsFingerprint`（含 `editedGeometrySignature`）或 `chartFingerprint` / `voxelKeyHash`。

---

## 三、PCA03：地形缓存专题初步审计

审计对象：`RoadWorldTerrainProbe`、`RoadCorridorTerrainPrefetch`、`RoadCorridorWorldBlockListener`。

### 3.1 `RoadWorldTerrainProbe` 的 6 类盲区

`RoadWorldTerrainProbe` 沿路网中心线最多抽稀至 `MAX_PROBE_STATIONS = 512` 站，每站仅探测中心与 `±LATERAL_PROBE_OFFSET`（`4.0` 格）共 3 个点位的**地表 Y（`terrain.getGroundY`）**。因此存在以下 6 类固有盲区（已在 `Phase2631CacheOwnershipAndInvalidationTest` 中构造负向单测验证）：

1. **地下洞穴 / 隧道内部变更盲区**：隧道顶板以下挖掘空洞或填充方块不改变最顶层地表 Y，探针指纹完全不变。
2. **外侧边坡 / 宽路基盲区（偏移 > 4 格）**：`LATERAL_PROBE_OFFSET = 4.0` 固定写死；宽幅道路（半宽 > 4 格）或高填深挖的放坡边坡区域被改地时，探针完全采不到。
3. **材质 / 水体 / 重力块变化盲区**：同高度将石头替换为水、沙子或沙砾时，地表 Y 不变，探针指纹不变，但桥梁涉水判定与隧道防沙砾/防塌方策略依赖材质。
4. **长路网抽稀漏检盲区**：当全网加密站数超过 `512` 站时，`collectProbeStationsWithNormals` 按步长均匀抽稀，两站之间数十格的中段地形改动不会被探针命中。
5. **路口圆角 / 广场喇叭口盲区**：探针仅沿边中心线采样，不覆盖路口倒圆角广场外扩区域。
6. **方块放置无事件盲区**：`RoadCorridorWorldBlockListener` 有意仅监听 `PlayerBlockBreakEvents.AFTER`（避免右键交互误触），因此玩家放置方块、刷子填土或 `/fill` 指令若落在上述盲区内，无法自动失效 `RoadCorridorTerrainPrefetch`。

### 3.2 `collectProbeStationsWithNormals` 的内存分配与耗时隐患

`RoadWorldTerrainProbe.collectProbeStationsWithNormals()` 当前先为全网所有边按 2 格步长分配完整的 `List<ProbeStation> dense` 列表，若超过 512 站再从 `dense` 中均匀抽取 512 个点。对超长路网（如 5,000 条边、总长 50,000+ 格），每次探针校验都会先分配数万个 `ProbeStation` 对象再丢弃 >98%。**Phase 2.6.3.2 改造建议**：先统计总长/估算总站数，直接按目标步长采样，避免先全量生成再抽稀。

### 3.3 现有世界方块变更失效链路评估

- **已有正向机制**：`RoadCorridorWorldBlockListener` 监听 `PlayerBlockBreakEvents.AFTER`，经维度校验后调用 `RoadCorridorTerrainPrefetch.notifyWorldBlockChanged(worldKey, pos)`，若命中当前预取的列/区块范围则递增 `WORLD_TERRAIN_EPOCH`；`RoadPreviewManager.buildRoadInWorld()` 施工落地后也显式调用 `notifyWorldTerrainChanged()`；用户主动点击重新计算时调用 `forceWorldTerrainResample()` 强制兜底。
- **Phase 2.6.3.2 边界结论**：`RoadWorldTerrainProbe` 仅能作为**轻量快速变更检测（fast-path dirty detector）**，**不能作为地形缓存长期有效性的唯一权威证明**；后续 Phase 2.6.3.2 应围绕“区块/列级失效 + 宽度自适应走廊边界 + 低分配探针 + 显式版本世代”展开，不在此阶段提前重写地形缓存。

---

## 四、PCA04：会话与对象隔离审计结论

1. **`RoadStationingReadCache` 激活边界**：
   - `ACTIVE` 为 `ThreadLocal<RoadStationingReadCache>`，严格经 `try (var scope = cache.activate())` 激活与恢复，异常时亦确保清空/恢复外层 `Scope`。
   - `activeFor(network)` 采用引用身份校验 `cache.network == network`，即使同一线程先后访问不同 `RoadNetwork` 实例，也绝不会跨路网命中。
   - `sessionObject(key, build)` 当前仅有 3 处生产调用：
     - `JunctionCorridorTrim.ExclusionCacheKey(nodeId, canvasScaleBits, identityHashCode(coordinateTransformer))`
     - `JunctionCorridorTrim.GeometryCacheKey(nodeId, cornerRadiusBits, canvasScaleBits)`
     - `JunctionFilletElevationLoft.EdgeSurfaceYCacheKey(edgeId, identityHashCode(result))`
   - 所有 `sessionObjects` 均随 `RoadNetworkPreviewSession` 实例持有并在会话结束后自动 GC，不写入任何静态全局容器。
2. **缓存开关等价性（已实测验证）**：
   - `Phase2631CacheOwnershipAndInvalidationTest` 已构造同一复杂路网在**启用 `RoadStationingReadCache`** 与**禁用缓存**下的完整生成对照，经 `GenerationResultDigest.diff(...)` 验证 `placementCount`、坐标/方块、隧道期望、铁路设计轨迹、路口参与边与汇总摘要 **0 差异**。
3. **会话释放与插件卸载审计**：
   - 预览取消/新建/失败均经 `RoadPreviewManager.cancelPreviewJobSilently()` 将 `previewJob = null`，释放其持有的 `RoadNetworkPreviewSession`（含 `pendingAggregate`、`validationColumnIndex`、`validationFinalIndex`、`stationingCache`）。
   - 插件禁用 `RoadSystemPlugin.onDisable()` 已覆盖 `previewManager.clearPreview()`、`previewManager.clearTerrainProfileCache()`、`RoadCorridorTerrainPrefetch.clear()`、`RoadCorridorWorldBlockListener.setEnabled(false)`、`uiManager.discardFloatingEditorSessions()`、`uiManager.invalidateDiagnosisCaches()`。
   - **唯一轻微待加固项**（记录备查）：`AutoGradeSeparationRecommendationCache` 归 `RoadGradeSeparationControls` 持有，虽已有 `world` identity + `terrainRevision` + `networkRevision` + `configVersion` 四重键防陈旧，建议后续在 `onDisable`/切项目时显式 `clear()` 以更快释放旧对象引用。

---

## 五、PIC04：N04 / N05 冷启动独立诊断结果

使用独立基准类 [`Phase2631ColdStartDiagnosisTest`](../../src/test/java/com/plot/plugin/road/benchmark/Phase2631ColdStartDiagnosisTest.java)（`@Tag("benchmark")`）在 Headless 离线环境（1 次预热 + 2 次实测，附 `RoadEdgeStageProfiler` Top-6 阶段剖析与 `GarbageCollectorMXBean` GC 统计）对比 **单条长路（1 Road × N Edges）** 与 **独立多路（N Independent Roads × 1 Edge）**：

### 5.1 实测对比表（Run 2 稳定态）

| 场景 | 拓扑 | 边数 | 放置方块数 | 总耗时 (ms) | `prepMs` | `edgeGenMs` | 单边均值 (ms) | `mergeMs` | `valMs` | GC 次数 / 耗时 | `cross-section` (ms) | `corridor-plan` (ms) | `04_profile_solve` (ms) |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `N04_1ROAD_2500` | 1 Road × 2,500 Edges | 2,500 | 75,003 | **6,341.65** | 358.78 | **5,105.61** | 2.042 | 579.64 | 140.76 | 17 / 114 ms | **2,653.39** | **1,639.18** | 418.84 |
| `N04_2500ROADS` | 2,500 Roads × 1 Edge | 2,500 | 137,500 | **2,520.93** | 612.49 | **1,396.56** | 0.559 | 185.47 | 172.07 | 37 / 158 ms | **95.36** | **511.94** | 538.92 |
| `N05_1ROAD_5000` | 1 Road × 5,000 Edges | 5,000 | 150,003 | **25,426.64** | 1,248.52 | **23,060.55** | 4.612 | 418.27 | 250.68 | 64 / 242 ms | **13,023.85** | **7,147.58** | 1,811.98 |
| `N05_5000ROADS` | 5,000 Roads × 1 Edge | 5,000 | 275,000 | **7,538.80** | 2,206.69 | **4,062.19** | 0.812 | 445.24 | 383.21 | 69 / 333 ms | **248.77** | **1,055.33** | 2,231.23 |

### 5.2 根因定位结论

1. **排除 GC 抖动假说**：`N05_1ROAD_5000` 总耗时 `25,426.64 ms` 中 GC 仅占 `242 ms`（**< 1%**），并非堆内存或 GC 压力导致。
2. **排除全网聚合/验证退化假说**：`N05_1ROAD_5000` 的 `mergeMs = 418.27 ms`、`valMs = 250.68 ms`，合计不到总耗时的 3%。
3. **确认为单路 $O(E_{\text{road}}^2)$ 算法热点（`cross-section` + `corridor-plan`）**：
   - 从 `N04_1ROAD_2500` → `N05_1ROAD_5000`（单条道路边数 ×2）：
     - `cross-section`：`2,653.39 ms` → `13,023.85 ms`（**4.91×**，占总耗时 **51.2%**）
     - `corridor-plan`：`1,639.18 ms` → `7,147.58 ms`（**4.36×**，占总耗时 **28.1%**）
     - 两阶段合计占 `N05_1ROAD_5000` 总耗时的 **79.3%**，呈现严格的 $O(E_{\text{road}}^2)$ 二次增长。
   - 而在 `N05_5000ROADS`（相同 5,000 条边、方块数反而多出 83% 的 275,000 格，但分散为 5,000 条独立道路）：
     - `cross-section` 仅 `248.77 ms`（**快 52.4×**）；
     - `corridor-plan` 仅 `1,055.33 ms`（**快 6.8×**，且从 2,500 → 5,000 为 **2.06× 严格线性**）。
4. **后续优化指引**：单条超长连续道路上 `cross-section` 与 `corridor-plan` 对整条 `Road` 的桩号/边列表重复线性扫描或按全路重建断面计划是 N05 超线性退化的根因，可在 Phase 2.6.3.3（边级增量复用与单路索引）中一并消除。

---

## 六、Phase 2.6.3.2：地形采样与预取缓存实测与改造摘要

### 6.1 核心改造与契约收口

- **PCB01（铁路权威存储统一）**：[`RoadGenerationResult`](../../src/main/java/com/plot/plugin/road/solid/RoadGenerationResult.java) 移除 `RailVersionedList` / `RailVersionedRunList`（删除 ~320 行自定义集合包装器），以单一 `private final List<RailDesignRun> railDesignRunsStore` 为唯一权威存储；`expectedRailRuns` 与 `expectedRailRunEdgeIds` 改为只读派生 `AbstractList` 视图，所有增/删/替换/排序经显式原子方法执行，彻底杜绝运行线与来源边错位。
- **PCB02（双层铁路正向授权断言）**：[`Phase2631CacheOwnershipAndInvalidationTest`](../../src/test/java/com/plot/plugin/road/Phase2631CacheOwnershipAndInvalidationTest.java) 在 AUTO 与显式高架双层铁路场景中新增按高程层与来源边正向校验 + `RailDesignIndex` 非空归属校验，杜绝空集合假通过。
- **TCA01（地形变化与建造预览失效联动）**：`RoadNetworkPreviewSession`、`RoadNetworkPreviewJob` 与 `RoadPreviewManager` 全链路绑定 `worldTerrainEpoch` 与 `worldSessionKey`；预览期间或预览完成后世界地形世代递增均立即失效预览并拦截 `buildRoadInWorld()`。
- **TCA02（覆盖语义与 3D fallback 显式化）**：`PrefetchedGroundTerrainSampler` 新增 `ColumnLookupState`（`KNOWN_GROUND` / `KNOWN_NO_GROUND` / `UNKNOWN`）、`isKnownNoWater` 与命中/fallback 计数；`PrefetchStatus` 新增 `Readiness`（`NONE` / `SURFACE_PARTIAL` / `SURFACE_COMPLETE`）并恒定声明 `coversConstructionVoxels() == false`。
- **TCA03（世界会话隔离）**：`RoadCorridorTerrainPrefetch.fingerprint()` 与 `CacheEntry` / `InflightJob` 均纳入 `worldSessionKey()`；跨存档同维度（`minecraft:overworld`）延迟完成的旧任务在 `pollCompleted()` 时丢弃并计入 `staleDiscardCount`。
- **TCA04（区块级局部失效）**：已完成缓存与在途预取分别持有空间覆盖；单点方块变更仅驱逐所属区块列并将缓存降级为 `PARTIAL`，在途任务命中脏区块时剥离脏区块防旧覆盖，下次 `resolve()` 仅对脏区块发起增量重采；未知范围/整路施工保留保守全量失效。
- **TCA05（低分配地形探针）**：`RoadWorldTerrainProbe.collectProbeStationsWithNormals()` 改为两遍虚拟索引直接生成目标采样站，与原密化抽稀算法保持位级一致，且安全处理 `maxStations == 1` 边界。

### 6.2 Section 9 地形采样与预取性能实测（`Phase2632TerrainPrefetchBenchmarkTest`）

| 场景 | 边数 | 收集列数 | 24k 截断 | 收集耗时 (ms) | TCA05 探针 (ms / 分配站数) | 原密化探针 (ms / 分配站数) | 地表指纹 (ms) | 单点局部失效驱逐列 / 总列数（保留率） |
|---|---:|---:|---|---:|---:|---:|---:|---:|
| `NORMAL_ROAD_80M` | 1 | 245 | false | 81.78* | 0.03 / 41 | 0.21 / 41 | 0.19 | 32 / 245 (**86.9%**) |
| `WIDE_ROAD_80M_W15` | 1 | 245 | false | 1.14 | 0.03 / 41 | 0.01 / 41 | 0.14 | 32 / 245 (**86.9%**) |
| `COMPLEX_JUNCTION` | 5 | 590 | false | 7.45 | 0.03 / 107 | 0.04 / 107 | 0.16 | 62 / 590 (**89.5%**) |
| `LONG_TUNNEL_200M` | 1 | 605 | false | 1.30 | 0.02 / 101 | 0.02 / 101 | 0.11 | 32 / 605 (**94.7%**) |
| `G02_GRID_10x10` | 180 | 10,094 | false | 87.08 | 0.56 / 512 | 0.74 / 1,980 | 0.92 | 60 / 10,094 (**99.4%**) |
| `G03_GRID_20x20` | 760 | 24,000 | **true** | 33.98 | 1.05 / 512 | 1.74 / 8,360 | 3.86 | 74 / 24,000 (**99.7%**) |
| `N05_CHAIN_5000` | 5,000 | 24,000 | **true** | 8,550.71** | 5.59 / 512 | 7.83 / 30,000 | 9.69 | 8 / 24,000 (**99.97%**) |

> \* 首场景含首次类加载/JIT 冷启动；\*\* `N05_CHAIN_5000` 收集耗时高源于无 `RoadStationingReadCache` 时单条 5,000 边长路重复调用 `resolveEdgeCenterline`，将随 Phase 2.6.3.3 单路重复查询优化一并解决。

### 6.3 Phase 2.6.3.2.1 地形缓存正确性收尾（TCB01–TCB05）

- **TCB01（完整预览施工依赖区块）**：`RoadCorridorTerrainPrefetch` 新增独立于 Level-1 预取的 `previewConstructionChunkKeys`（由 `RoadPreviewManager.applyPreviewResult` 按全部放置坐标 ±1 区块边距保守注册，`clearPreview`/`invalidatePreview` 清空）；无预取缓存（多人服）、>24,000 列截断尾段、外侧边坡/挡墙/桥墩/倒圆角/地下变更均可触发 `worldTerrainEpoch` 递增并失效预览。
- **TCB02（不可变列快照线程安全）**：`PrefetchedGroundTerrainSampler.ColumnSnapshot` 在 `LOCK` 内一次性冻结并由 `CacheEntry.snapshot` (`volatile`) 原子发布；`resolve()` 无锁读取不可变快照，彻底消除与服务端 `removeColumnsInChunk()` 的并发读写竞争；局部修复期间再次修改同区块将剥离脏区块并丢弃旧修复。
- **TCB03（局部失效生产调用链）**：`RoadPreviewManager.evaluateTerrainResampleDecision()` 明确分离 `GEOMETRY_ONLY`、`PRESERVE_LOCAL_EVICTION`、`REUSE_CACHE` 与 `FORCE_FULL_RESAMPLE`，已确认局部方块变更与纯几何移动不再被地表探针误冲刷为全量重采。
- **TCB04（预览状态统一）**：`isFullProfileChartCurrent`、`tickGhostProjection` 与 `RoadNetworkPreviewJob.tick()`（含 `PROJECTING` 阶段）统一校验 `worldTerrainEpoch` 与 `worldSessionKey`；旧任务失败/取消回调通过 `if (previewJob != job) return;` 严格防止覆盖新任务状态。
- **TCB05（空会话失败关闭与重连隔离）**：`currentWorldSessionKey()` 为空串时 `takeReadyEntry`/`promoteCompletedJobLocked` 一律失败关闭；`notifyWorldSessionReset()` 递增 `WORLD_SESSION_NONCE`（挂入 `RoadSystemPlugin` 切项目与 `onDisable`），防止同服务器同维度重连误复用旧缓存。

---

## 七、Phase 2.6.3.3A：TCC01–TCC04 收尾与超长道路首次生成优化实测（LRA01–LRA04）

### 7.1 核心改造

- **TCC01**：`RoadPreviewManager.resolveCurrentWorldDimensionId(World)` 直接读取 `World.getRegistryKey()`；无 `World` 离线回退按真实生产格式 `minecraft:overworld|save:WorldName` / `minecraft:overworld|remote:host` 提取首个 `|` 之前部分。
- **TCC02**：`RoadCorridorTerrainPrefetch` 独立维护 `inflightPreviewConstructionChunkKeys`；`startNetworkPreview` 与同步 `calculateNetworkPreview` 均在生成开始时捕获 `startEpoch`/`startWorldKey` 并注册保守在途施工依赖区块，发布前二次核验。
- **TCC03**：`PlotClient` 注册 `ClientPlayConnectionEvents.JOIN` / `DISCONNECT` → `MinecraftClientWorldAccess.onClientConnectionBoundary()`（递增 `CONNECTION_EPOCH` 并触发 `notifyWorldSessionReset()` 同时递增 `WORLD_TERRAIN_EPOCH`）；`RoadPreviewManager` 与 `RoadCorridorTerrainPrefetch` 共享统一 `unifiedWorldSessionKey(...)`。
- **TCC04**：`evaluateTerrainResampleDecision` 新增 `unaffectedSurfaceChanged` 参数，混合变更（已确认局部修改 + 未受影响区域未知地表变化）保守回退 `FORCE_FULL_RESAMPLE`；明确普通方块放置、外部指令与远程世界修改仍依赖探针与显式重算兜底。
- **LRA01**：`RoadStationingReadCache.segmentsForEdge()` 为每条 Road 仅构建一次 `Map<String, List<OrientedRoadSegment>>`（保留全部 LOOP traversal slice 与反向存储顺序），将 `RoadStationing.orientedSegmentsForEdge` 由 $O(E_{\text{road}})$ 降为 $O(1)$；`RoadStationing.resolve()` 改为二分查找 $O(\log E_{\text{road}})$。
- **LRA02**：`RoadStationingReadCache` 新增 `instanceLength(roadId)`（消除 `stationAt -> isValid -> canonicalLength` 的每次 $O(E_{\text{road}})$ 求和）与 `edgeCenterlineSamples(edgeId, spacingBits)`（按采样间距精确区分，不混用不同精度）。
- **LRA03**：`RoadCorridorTerrainPrefetch.collectProfileSampleColumns`、`baseFingerprint` 与 `RoadWorldTerrainProbe` 在无外层会话缓存时建立短生命周期只读局部 `RoadStationingReadCache` 作用域；`resolve()` 将列收集移出全局 `LOCK`，提交任务前重新校验会话身份与 `WORLD_TERRAIN_EPOCH`。

### 7.2 LRA04 前后实测对照（同环境 Run 2 稳定态）

| 指标 | 优化前 (6a18569) | 优化后 (Phase 2.6.3.3A) | 变化 / 加速比 |
|---|---:|---:|---:|
| `N04_1ROAD_2500` 完整首次生成 | 6,341.65 ms | **894.14 ms** | **7.09×** |
| `N05_1ROAD_5000` 完整首次生成 | 25,426.64 ms | **2,276.61 ms** | **11.17×** |
| `N05_1ROAD_5000` `edgeGenMs` | 23,060.55 ms | **1,212.49 ms** | **19.02×** |
| `N05_1ROAD_5000` `cross-section` | 13,023.85 ms | **112.96 ms** | **115.3×** |
| `N05_1ROAD_5000` `corridor-plan` | 7,147.58 ms | **353.05 ms** | **20.2×** |
| `N05_1ROAD_5000` `04_profile_solve` | 1,811.98 ms | **582.03 ms** | **3.11×** |
| `N05_CHAIN_5000` 地形预取列收集 | 8,550.71 ms | **8.58 ms** | **996.6×** |
| `G02_GRID_10x10` 地形预取列收集 | 87.08 ms | **9.42 ms** | **9.24×** |
| `G03_GRID_20x20` 地形预取列收集 | 33.98 ms | **12.49 ms** | **2.72×** |
| `N04 → N05` `cross-section` 增长倍数 | 4.91× | **2.14×** | 接近严格线性 |
| `N04 → N05` `corridor-plan` 增长倍数 | 4.36× | **2.03×** | 严格线性 |
| `N05_1ROAD_5000` vs `N05_5000ROADS` | 25.43 s vs 7.54 s | **2.28 s vs 4.01 s** | 单长路已按方块比例反超 |

---

## 8. Phase 2.6.3.3B：LRB01–LRB04 收尾与局部增量生成（IGA01–IGA06）

### 8.1 LRB01–LRB04 地形与索引收尾

- **LRB01（混合地形变更真实接入生产调用链）**：`RoadWorldTerrainProbe.surfaceFingerprintsByChunk(...)` 按区块分组计算探针地表指纹；`RoadCorridorTerrainPrefetch.dirtyChunkKeysSnapshot()` 暴露已确认局部失效区块集合；`RoadPreviewManager.syncWorldTerrainPrefetchEpoch(...)` 与 `shouldForceTerrainResampleForPreview(...)` 均调用 `hasUnaffectedChunkSurfaceChange(...)` 实时比对非脏区块指纹，不再硬编码 `false`。
- **LRB02（长直边保守区块足迹连续栅格化）**：`RoadCorridorTerrainPrefetch.computeConservativeNetworkChunkFootprint(network, coordinates, config, extraChunkMargin)` 沿 `RoadPlanGeometry.resolveEdgeCenterline` 按 8 格步长连续栅格化整条线段，并按道路有效半宽 + 8 格边坡/圆角余量扩展区块边界，消除 256+ 格两点长直边中段覆盖空洞。
- **LRB03（在途→已完成施工依赖原子交接 + 预取请求序号保护）**：`RoadCorridorTerrainPrefetch.promoteInflightToCompletedPreviewConstructionChunks(...)` 在同一把 `LOCK` 内完成交接与旧在途清理（无检测空窗）；`startInflightOutsideLock(...)` 引入单调递增 `INFLIGHT_REQUEST_SEQ`，防止旧的慢速列收集覆盖或取消更新的预取任务。
- **LRB04（测试补强）**：新增真实 `RoadLoopSeam.onSegment(...)` 内部 seam 拆分 2 traversal slices 的缓存一致性断言、`RoadStationing.resolve()` 二分 vs 线性参考扫描边界/epsilon/零长边/反向存储对照，以及 `collectProfileSampleColumns` 缓存开关完全一致回归测试。

### 8.2 增量生成缓存契约（IGA01–IGA05）

| 维度 | 契约说明 |
|---|---|
| 实例归属与清理 | `RoadIncrementalGenerationCache` 归属 `RoadNetworkGenerator` 实例（无全局 `CacheManager`，无用户可见缓存配置参数）；`RoadSystemPlugin.onDisable()` 与 `onProjectLoaded()` 经 `RoadPreviewManager.clearIncrementalGenerationCache()` 主动清空。 |
| 容量边界 | 有界 LRU（默认单边 6,000 条、路口 2,000 条；支持单测构造指定容量上限并验证 LRU 淘汰）。 |
| 单边依赖键（`EdgeCacheKey`） | `edgeId` + 完整依赖哈希：世界会话键（含 `WORLD_SESSION_NONCE`）、`worldTerrainEpoch`、全部影响生成的 `RoadSystemConfig` 字段、坐标探针、全网标高模式与统一标高、边原始与派生中心线、所属 `Road` 全部工程属性（横断面/可变断面/设施/平曲线/纵断面 PVI/桥隧/坡度/LOOP seam）与定向切片 `OrientedRoadSegment`、两端协调节点标高与相邻路口/立交上下文、3 点局部地形探针。 |
| 局部路口依赖键（`JunctionCacheKey`） | `nodeId` + 世界会话/地形世代/配置/坐标/标高模式/节点核心属性（圆角半径、广场半径、立交上下层、协调标高）+ 全部参与边排序后的 `EdgeCacheKey.dependencyHash()` 与边结果摘要（placement/tunnel/bridge/rail 计数）+ 节点地表探针。 |
| 隔离与全量聚合（IGA04） | 仅缓存成功、无丢弃实体（`droppedSolidCount == 0`）、非 fail-closed 结果；单边写入与命中均经 `RoadGenerationResult.copyForIncrementalReuse()` 返回完全隔离副本，杜绝 `TunnelJunctionShellPass` / `TunnelJunctionConnectivityPass` / 聚合阶段污染缓存；**完整保留**全网聚合、放置竞争、接缝协调与 `FinalPlacementAcceptanceValidator`，绝不对旧 `placementRecords` 打补丁。 |

### 8.3 IGA06 增量生成性能实测（Headless，0 Digest 差异）

测试入口：`./gradlew benchmarkTest --tests com.plot.plugin.road.benchmark.Phase2633BIncrementalBenchmarkTest`

| 场景 | 规模 | 冷生成 | 同输入重复（加速比） | 单边编辑（边命中/未命中, 路口命中/未命中, 聚合耗时） | 单路口编辑（边命中/未命中, 路口命中/未命中, 聚合耗时） | `GenerationResultDigest` 差异 |
|---|---|---:|---:|---|---|---:|
| **N01** | 100 边（单路链） | 205.74 ms | 35.89 ms (**5.73×**) | 30.42 ms (`E:98/2, J:0/0, M:6.06 ms`) | N/A | **0** |
| **N03** | 1,000 边（单路链） | 717.51 ms | 248.53 ms (**2.89×**) | 213.13 ms (`E:998/2, J:0/0, M:69.30 ms`) | N/A | **0** |
| **N05** | 5,000 边（单路链） | 4,666.67 ms | 2,295.86 ms (**2.03×**) | 2,507.00 ms (`E:4998/2, J:0/0, M:893.87 ms`) | N/A | **0** |
| **G02** | 10×10 网格（180 边 / 96 路口） | 389.99 ms | 50.78 ms (**7.68×**) | 42.42 ms (`E:179/1, J:94/2, M:8.24 ms`) | 52.81 ms (`E:176/4, J:91/5, M:8.37 ms`) | **0** |
| **G03** | 20×20 网格（760 边 / 396 路口） | 678.68 ms | 125.07 ms (**5.43×**) | 112.60 ms (`E:759/1, J:394/2, M:28.01 ms`) | 165.56 ms (`E:756/4, J:391/5, M:34.01 ms`) | **0** |

---

## 9. Phase 2.6.3.3B.1：增量缓存正确性收尾（IGB01–IGB05 & LRB01/LRB02）

### 9.1 生产生成输入 → 缓存依赖键对照表（IGB01–IGB02）

| 生成输入来源 | 纳入缓存键字段 / 解析结果 | 覆盖范围 |
|---|---|---|
| `RoadEdge` | `id`, `roadId`, `sourceRoadId`, `startNodeId`, `endNodeId`, `centerlinePoints`, `RoadPlanGeometry.resolveEdgeCenterline`, `slopeOverrides` (`startDistance`, `endDistance`, `maxSlope`) | 单边几何、坡度覆盖与归属 |
| `Road` | `topologyMode`, `loopSeam`, `styleId`, `themeId`, `maxSlope`, `storedTerrainStyle`, `verticalMode`, `storedProfileSource`, `ResolvedProfileAuthority.kind()`, `bridgeThreshold`, `storedTunnelStyle`, `flatVerticalIntent`, 全部桥墩与护栏覆盖、`crossSection`、VCS、`stationFacilities`、`horizontalAlignment`、`verticalAlignment` (PVI + 竖曲线 + 约束)、`orientedSegmentsForEdge` | 横断面、可变断面、设施、平纵曲线与 LOOP seam |
| `RoadNode`（两端点与路口本体） | `id`, `position`, `degree`, `gradeSeparated`, `elevatedRoadId`, 已解析 AUTO `resolvedElevatedRoadId`, `crossingClearance`, `stackCrossingId`, `stackGradeSeparated`, `stackCrossingClearance`, 排序后 `stackUpperEdgeIds` / `stackLowerEdgeIds`, `stopLines`, `continuedMarkings`, `crosswalks`, `turnArrows`, `railwayJunctionMode`, `cornerRadius`, `plazaRadius`, `effectivePlazaRadius`, `manualElevation`, `manualElevationOrigin`, 协调后 `nodeElevations` | 路口标线开关、铁路交汇、立交/叠层净空与标高 |
| 端点相邻道路局部上下文（IGB02） | 仅针对直接相连边（不递归远处路网）：`edgeId`, `roadId`, 有效宽、靠近该路口端的局部中心线点列（前/后最多 6 点，捕获曲线接入角与 HA 切向）、邻路静态属性哈希（`SessionKeyContext.roadStaticHash`，捕获同宽不同断面/STEP/SMOOTH/铁路切换）、邻边定向切片、对端节点坐标与协调标高 | 局部邻边几何与横断面组成变化 |
| 地形与世界会话（IGB05） | `TerrainSampler.incrementalCacheTerrainIdentity()`（默认 `null` fail-closed；`FlatTerrainSampler` 与显式不可变测试地形声明稳定身份；实时 `MinecraftTerrainSampler` 保守拒绝跨会话复用）+ 会话起始 `terrainEpoch` + 真实非空 `worldSessionKey`（不再将空串拼接 `#n` 伪装为有效键）+ 读写前双重校验 `session.isTerrainSessionStillValid()` | 杜绝稀疏 3 点探针误判、未知世界复用与旧采样器写脏新世代 |

### 9.2 隔离复制与 LRB01/LRB02 收尾（IGB03–IGB04, LRB01–LRB02）

- **IGB03（单边无损纯复制）**：重写 `RoadGenerationResult.copyForIncrementalReuse()` 为逐字段无副作用深拷贝，彻底移除对 `mergeFrom()` 的依赖，修复 `constructionTypes` 2×/4× 重复追加并完整保留 `portalFoundCount` / `portalNotFoundCount` 及全部期望/归属/铁路/路灯/纵断面字段。
- **IGB04（路口深拷贝隔离）**：为 `RoadSolidModel` 与 `JunctionBlocks` 新增 `copyForIncrementalReuse()`，`putJunction` / `getJunction` 双向返回完全隔离副本，并显式拒绝 `failClosed` 或 `droppedDueToLimit > 0` 的路口结果入缓存。
- **LRB01 / LRB02**：`RoadCorridorTerrainPrefetch` 维护跨单次局部重采的累计 `confirmedDirtyChunksSinceBaseline`；`RoadPreviewManager.evaluateTerrainResampleDecision` 在几何变化同时检测到非脏区块地表变化时返回 `FORCE_FULL_RESAMPLE`；`computeConservativeNetworkChunkFootprint` 纳入实际最大断面半宽（含 VCS）、`slopeBatterMaxRunBlocks` 与路口圆角/广场半径。

### 9.3 同进程禁用 vs 启用增量缓存性能复测（Section 9）

测试入口：`./gradlew benchmarkTest --tests com.plot.plugin.road.benchmark.Phase2633BIncrementalBenchmarkTest`

| 场景 | 禁用缓存冷生成 | 启用缓存冷生成 (`Key/WrCopy`) | 重复生成 (`加速比, Key/RdCopy/Merge`) | 单边编辑 (`E:Hit/Miss, J:Hit/Miss, Merge`) | 单路口编辑 (`E:Hit/Miss, J:Hit/Miss, Merge`) | 缓存条目 (`E/J`) | 近似缓存记录 | Digest 差异 |
|---|---:|---:|---|---|---|---|---:|---:|
| **N01** | 195.90 ms | 114.05 ms (`3.12/1.62 ms`) | 32.29 ms (`6.07×, 2.33/1.73/7.25 ms`) | 32.90 ms (`E:98/2, J:0/0, M:6.74 ms`) | N/A | `102/0` | 7,854 | **0** |
| **N03** | 721.89 ms | 689.49 ms (`8.76/9.45 ms`) | 214.36 ms (`3.37×, 3.13/7.70/75.33 ms`) | 191.60 ms (`E:998/2, J:0/0, M:88.52 ms`) | N/A | `1002/0` | 77,154 | **0** |
| **N05** | 4,727.26 ms | 4,997.67 ms (`21.32/36.52 ms`) | 2,757.35 ms (`1.71×, 14.18/65.43/1106.95 ms`) | 3,296.48 ms (`E:4998/2, J:0/0, M:1440.04 ms`) | N/A | `5002/0` | 385,154 | **0** |
| **G02** | 401.27 ms | 213.46 ms (`23.89/2.59 ms`) | 34.20 ms (`11.73×, 4.47/1.31/8.43 ms`) | 47.92 ms (`E:173/7, J:88/8, M:13.56 ms`) | 72.54 ms (`E:176/4, J:91/5, M:7.93 ms`) | `191/109` | 7,435 | **0** |
| **G03** | 614.66 ms | 634.55 ms (`25.27/6.02 ms`) | 133.04 ms (`4.62×, 11.89/4.97/32.09 ms`) | 141.14 ms (`E:754/6, J:389/7, M:38.42 ms`) | 169.42 ms (`E:756/4, J:391/5, M:44.68 ms`) | `770/408` | 29,227 | **0** |

---

## 10. Phase 2.6.3.4：缓存容量、内存预算与生命周期（IGC01–IGC04, MCA01–MCA06）

### 10.1 关键机制升级

- **IGC02（128 位内容指纹，消除 32 位 `String.hashCode()` 压缩）**：`EdgeCacheKey` / `JunctionCacheKey` 升级为双通道 128 位指纹 `(hashHi, hashLo)`，由零分配流式 `Hasher128`（FNV-1a 64-bit + 独立 SplitMix/Murmur 64-bit）直接逐 UTF-16 `char` 与长度混入，已通过 `"Aa"`/`"BB"`、`"FB"`/`"Ea"` 等 32 位同哈希字符串碰撞负向测试。
- **IGC03（按实际影响距离覆盖邻边局部中心线）**：`mixLocalBoundaryPointsByDistance` 按 `max(plazaRadius, cornerRadius) + halfWidth + 12.0` 累计弧长覆盖（至少 6 点、上限 64 点），覆盖细采样间距（0.5m）+ 大半径圆角（10m）下第 6 点之后的局部曲线改动。
- **MCA01–MCA03（加权 LRU + 复制前超重预判 + O(1) 遥测）**：
  - 单边重量 $W_{\text{edge}} = \max(1,\; 2P + 2T + 2R + S)$；路口重量 $W_{\text{junction}} = \max(1,\; 2J_{\text{prim}} + 2J_{\text{tunnel}} + J_{\text{ctx}} + J_{\text{manifest}})$。
  - 默认双重预算：条目上限 `6,000 / 2,000`，重量上限单边 `1,200,000` / 路口 `350,000` / 总重 `1,500,000` / 单条超重拒绝阈值 `150,000`。超重判定在 `copyForIncrementalReuse()` **之前**完成（零浪费大副本分配）。
  - `stats()` 全量 O(1) 增量维护（不再遍历缓存表），新增 `currentEdgeWeight`、`currentJunctionWeight`、`currentTotalWeight`、`peakTotalWeight`、`evictionCount`、`oversizeRejectionCount`、`staleEpochPurgeCount` 与 O(1) `approximateCachedRecords`。
- **MCA04（旧世代主动释放与生命周期边界）**：`RoadNetworkGenerator.preparePreviewSession` 在新会话启动前主动调用 `incrementalCache.purgeStaleEntries(worldSessionKey, terrainEpoch)`，立即释放所有永不再命中的旧地形世代/旧世界会话条目；切项目与插件卸载调用 `clear()`；仅隐藏 Ghost 预览不误清空有效缓存。
- **IGC04（后续 Phase 2.6.4 异步专项契约记录）**：当前 `SessionKeyContext` 缓存了单次会话的配置与坐标探针哈希，后续 Phase 2.6.4 异步预览重构时必须将生成请求、配置版本、坐标转换快照、世界会话、地形世代与取消令牌纳入统一不可变请求快照。

### 10.2 IGC01：真实 Minecraft 增量缓存资格可行性实验

生产状态明确区分：**首次生成桩号/几何索引、地表预取与局部区块失效已在真实 Minecraft 生效；单边/路口完整生成结果增量缓存目前仅在可信固定/离线地形启用，`MinecraftTerrainSampler` 与 `PrefetchedGroundTerrainSampler` 继续保持 fail-closed（禁止仅用 `worldTerrainEpoch` 伪装可信快照）。**

实验入口：`./gradlew benchmarkTest --tests com.plot.plugin.road.benchmark.Phase2634TerrainDependencyFeasibilityTest`

| 场景 | 基线生成 | 带查询记录生成（记录开销） | 总地形查询次数 | 去重地表列 | 去重 3D 方块 | 重放校验耗时 | 离线理论加速 |
|---|---:|---:|---:|---:|---:|---:|---:|
| **G02** | 246.96 ms | 307.88 ms (`+60.92 ms`) | 759,140 | 11,132 | 141,720 | 16.25 ms | 15.19× |
| **M03（长隧道）** | 89.79 ms | 112.19 ms (`+22.40 ms`) | 205,392 | 1,318 | 19,756 | 2.83 ms | 31.70× |
| **M04（桥隧混合）** | 108.48 ms | 43.18 ms (`+0.00 ms`) | 60,928 | 1,359 | 8,970 | 0.61 ms | 178.10× |

**结论**：仅纯记录-重放全部 3D 查询在 G02 会引入 ~14.2 万个 3D 块校验（在真实 Minecraft `World.getBlockState` 下仍具一定开销与内存压力）；只有后续结合区块级可靠变更版本号（仅重放变更区块内的依赖查询）才具备在真实 Minecraft 开放单边/路口增量缓存的工程性价比，本阶段继续保持真实世界 fail-closed。

### 10.3 MCA05：50/100 轮连续编辑内存峰值与释放实测

测试入口：`./gradlew benchmarkTest --tests com.plot.plugin.road.benchmark.Phase2634MemoryAndCapacityBenchmarkTest`（每 25 轮触发一次地形世代递增验证旧世代主动释放）

| 场景 | 轮次 | 平均单轮编辑 | 命中率 | 终态 / 峰值权重 | 淘汰 / 超重 / 旧世代清理 | 堆占用（前 → 峰 → 清空后） | GC（次数 / 耗时） |
|---|---:|---:|---:|---:|---|---|---|
| **G02** | 50 | 62.89 ms | 93.9% | 41,697 / 41,697 | `0 / 0 / 546` | `20.7 → 188.0 → 21.5 MB` | `24 / 76 ms` |
| **G02** | 100 | 42.91 ms | 92.8% | 48,505 / 48,505 | `0 / 0 / 1,684` | `21.6 → 245.2 → 21.5 MB` | `34 / 101 ms` |
| **G03** | 50 | 128.63 ms | 96.9% | 102,757 / 102,757 | `0 / 0 / 1,470` | `22.3 → 449.1 → 22.4 MB` | `48 / 169 ms` |
| **M03（长隧道）** | 50 | 27.48 ms | 80.0% | 192,240 / 230,688 | `0 / 0 / 6` | `21.3 → 331.8 → 21.7 MB` | `11 / 44 ms` |
| **F02（铁路混合）** | 50 | 7.86 ms | 80.0% | 16,270 / 19,524 | `0 / 0 / 6` | `21.5 → 174.5 → 21.9 MB` | `4 / 20 ms` |

---

## 11. Phase 2.6.3.5：增量生成最终等价验收与 Phase 2.6.4 交接（MCB01–MCB05, IEA01–IEA05）

本阶段作为 **Phase 2.6.3 缓存与增量生成专项** 的正式收尾验收，未新增任何新缓存层，未放开真实 Minecraft 世界单边/路口体素级增量缓存，未修改任何道路几何/桥梁/隧道/铁路生成规则。

### 11.1 MCB01–MCB05 遗留收尾项落地

- **MCB01 / MCB02（完整 `TerrainSampler` 委托记录与诚实口径）**：
  - `Phase2634TerrainDependencyFeasibilityTest.RecordingTerrainSampler` 补齐对 `TerrainSampler` 全部查询方法的委托与记录（`sampleSurfaceY`、`sampleColumnTopY`、`findExposedWaterSurface`、`isSolidBlock`、`isWireObstruction`、`isFluidBlock`、`isGravityAffectedBlock`、`isConstructionVolumeObstruction`、`isRoadClearableDecoration`、`isChunkLoaded`、`sampleLoadedSurfaceY` 及世界高度范围），并强制断言委托与记录器生成的 `GenerationResultDigest` 差异数为 **0**。
  - 新增负向失效测试 `verifySubsurfaceFluidDecorationAndChunkLoadInvalidation()`，验证地下实体、流体、可清理装饰、区块加载状态变化均能触发校验失效。
  - 删除误导性的“理论加速比（`SpeedupIfValid`）”列，明确标注 `ReplayValidateMs` 仅代表重放校验耗时而非端到端增量加速比。
  - 实测结果（`./gradlew benchmarkTest --tests com.plot.plugin.road.benchmark.Phase2634TerrainDependencyFeasibilityTest`）：

| 场景 | 基线生成 | 带记录生成 | 总查询次数 | 去重列查询 | 去重 3D 块 | 仅重放校验耗时 | Wrapper Digest 差异 |
|---|---:|---:|---:|---:|---:|---:|---:|
| **G02** | 1,411.70 ms | 1,226.59 ms | 1,101,352 | 29,342 | 141,720 | 55.49 ms | **0** |
| **M03（长隧道）** | 569.38 ms | 374.76 ms | 308,235 | 3,907 | 19,756 | 11.39 ms | **0** |
| **M04（立交桥隧）** | 213.96 ms | 111.34 ms | 90,072 | 3,546 | 8,970 | 3.03 ms | **0** |

- **MCB03 / IEC02（N05 高容量压力、同环境开关对照与淘汰原因分类）**：
  - `Phase2634MemoryAndCapacityBenchmarkTest` 新增 `N05`（5,000 边）同环境缓存关闭基线（1 轮）vs 缓存开启高容量双轮材质切换对照，明确标注堆峰值为 `SampledPeakMB`（轮间采样峰值，非精确瞬时分配峰值）。注意：N05 双轮共产生 10,000 条单边，单边默认条目上限为 6,000，因此该测试触发的 4,000 次淘汰属于**条目数上限淘汰**（保留重量 `1,056,000 / 1,200,000`）；为独立验证重量上限淘汰，`RoadIncrementalGenerationCache.StatsSnapshot` 已拆分 `countEvictionCount` / `domainWeightEvictionCount` / `totalWeightEvictionCount`，并在 `M03_WEIGHT_CAP_ONLY`（条目数远低于 6,000）中正向验证了 `domainWeightEvictionCount > 0` 且 `countEvictionCount == 0`。
  - 实测结果（`./gradlew benchmarkTest --tests com.plot.plugin.road.benchmark.Phase2634MemoryAndCapacityBenchmarkTest`）：

| 场景 | 轮次 | 平均耗时 | 命中率 | 终态 / 峰值权重 | 淘汰 / 超重 / 旧世代清理 | 堆占用（前 → SampledPeakMB → 清空后） | GC（次数 / 耗时） |
|---|---:|---:|---:|---:|---|---|---|
| **G02** | 50 | 137.23 ms | 93.9% | 41,887 / 41,887 | `0 / 0 / 542` | `20.8 → 190.6 → 21.6 MB` | `24 / 130 ms` |
| **G02** | 100 | 73.84 ms | 92.8% | 46,032 / 46,032 | `0 / 0 / 1,673` | `21.7 → 277.3 → 21.6 MB` | `30 / 163 ms` |
| **G03** | 50 | 133.74 ms | 96.9% | 103,114 / 103,114 | `0 / 0 / 1,466` | `22.4 → 370.3 → 22.5 MB` | `54 / 190 ms` |
| **F02（铁路）** | 50 | 11.22 ms | 80.0% | 16,270 / 19,524 | `0 / 0 / 6` | `21.6 → 174.1 → 22.0 MB` | `4 / 30 ms` |
| **N05_OFF_BASELINE** | 1 | 9,224.57 ms | 0.0% | 0 / 0 | `0 / 0 / 0` | `26.3 → 605.8 → 26.7 MB` | — |
| **N05_ON_HIGH_CAP** | 2 | 9,356.52 ms | 0.0% | 1,056,000 / 1,056,000 | **`4,000` / 0 / 0** | `26.7 → 775.1 → 26.8 MB` | `78 / 941 ms` |

- **MCB04（取消 64 点截断风险 + 非单位坐标投影验证）**：
  - `RoadIncrementalGenerationCache.mixLocalBoundaryPointsByDistance` 在 64 点内若仍未达到 `minArcDistance`，自动保守回退到哈希整条邻边中心线（`mixPoints`），彻底消除超细采样 + 大圆角场景下的截断盲区。
  - 在 `Phase2635FinalEquivalenceAcceptanceTest.mcb04Over64PointsWithLargeCornerRadiusAndNonUnitProjectionNeverTruncates` 中覆盖了 >64 点 + `cornerRadius=12.0` + `SnapshotCoordinateService.uniformScale(2.0)` 非单位投影，验证变更后立即 miss 且与全量冷生成 **0 diff**。
- **MCB05（单调 `clearEpoch` 防旧会话回写 + 强制重采主动清理）**：
  - `RoadIncrementalGenerationCache` 新增单调递增 `clearEpoch`（在 `clear()` 以及 `purgeStaleEntries()` 实际清理条目时递增）；`RoadNetworkPreviewSession` 在 `preparePreviewSession` 绑定该世代号，并在单边/路口读缓存与写回缓存前双检 `isIncrementalCacheClearEpochValid(...)`，确保在途旧会话遭遇 `clear()` 或 `purge` 后绝不会把旧结果回写污染缓存。
  - `RoadPreviewManager.forceWorldTerrainResample()` 与 `syncWorldTerrainPrefetchEpoch()` 在 `FORCE_FULL_RESAMPLE` 分支主动调用 `incrementalCache.purgeStaleEntries(...)`；仅隐藏 Ghost 预览仍保持不误清有效缓存。

### 11.2 IEA01–IEA05 最终等价验收矩阵

测试入口：`./gradlew test --tests com.plot.plugin.road.Phase2635FinalEquivalenceAcceptanceTest`

- **IEA01（`GenerationResultDigest` 完整覆盖）**：补齐 `constructionTypes`、`portalFoundCount` / `portalNotFoundCount`、`cutVolume` / `fillVolume` / `bridgeCount` / `tunnelCount` / `droppedSolidCount`、`pathLength` / `bridgeLength` / `tunnelLength` / `normalRoadLength`、全部 5 项边坡诊断计数（`slopeBatterWidthCapCount` / `brokenSlopeSurfaceCount` / `unresolvedSlopeConstructionCount` / `needsRetainingWallCount` / `shoulderTraceGapCount`）、`junctionManifests` 以及 `skippedEdge` / `skippedJunction` / `failClosedJunction` 状态，确保增量复用与冷生成在数据统计、诊断及校验清单维度无任何盲区。
- **IEA02（全 7 种隧道断面 + 全扩展混合场景目录 0 diff）**：
  - 覆盖全部 7 种 `TunnelShape`（交替验证内嵌与凸出照明，并正向断言每项均真实产出隧道、衬砌与照明方块/设计），冷写与二次命中均 **0 diff**。
  - 覆盖 `RoadBenchmarkScenarioCatalog.allExtendedScenarios(false)` 全部扩展复杂混合场景（并正向断言目录覆盖桥梁、隧道与铁路方块），全部场景冷写与二次命中均 **0 diff** 且每场景均达成真实单边缓存命中。
  - *附注（立交物化 UUID 行为）*：`M04` 含未物化的立交交叉，若每次从原始未物化路网调用 `generatePreview`，`RoadCrossingMaterializer` 会为分裂子边分配新的随机 UUID，导致安全缓存未命中（不会错误复用）；固定一次物化拓扑后可稳定命中且全字段 0 diff。
- **IEA03（50 轮固定种子连续编辑等价验证）**：使用固定种子 `Random(20261204L)` 在 3×3 网格路网（配合起伏地形）上执行 50 轮连续随机编辑（材质、车道数、圆角、人行横道、节点手动标高、路灯间距、中央分隔带以及增删独立道路），**全部 50 轮每一步均与全量冷生成 0 diff** 且持续达成真实单边与路口缓存命中。
- **IEA04 / IEA05（容量/淘汰/失效全矩阵 + 真实未验证地形 fail-closed 门禁）**：
  - 覆盖缓存关闭、默认容量、极小容量频繁淘汰、单条超重拒绝、清空重建、地形世代递增与世界会话切换全场景，每一步均与冷生成 **0 diff**。
  - 明确验证真实/未验证地形（`incrementalCacheTerrainIdentity() == null`）始终 **0 写入、0 命中**，且生成结果与冷生成 **0 diff**。

### 11.3 真实 Minecraft 生产状态与离线增量收益边界

| 能力模块 | 真实 Minecraft 生产状态 | 说明 |
|---|---|---|
| 首次生成桩号索引、中心线与实例长度缓存、地表预取与区块级局部失效 | **已生效** | 直接加速真实游戏内首次预览与局部重采 |
| 单边 / 路口生成结果增量缓存（`RoadIncrementalGenerationCache`） | **仅可信固定/离线地形生效；真实世界 fail-closed** | `MinecraftTerrainSampler` 与 `PrefetchedGroundTerrainSampler` 返回 `null` 身份，禁止在缺乏可靠 3D 区块版本号前绕过全量生成 |

### 11.4 移交 Phase 2.6.4（异步预览与取消机制）的关键契约清单

进入 Phase 2.6.4 异步后台预览重构时，需围绕以下现有入口与契约设计线程隔离与取消机制：

1. **统一不可变请求快照**：将 `RoadNetwork` 快照、`RoadSystemConfig` 快照、`ICoordinateService` 不可变投影快照、`worldSessionKey`、`terrainEpoch`、`incrementalCacheClearEpoch` 以及取消令牌（`CancellationToken` / requestSeq）打包为单次请求的不可变快照，禁止后台线程直接读取可变 UI/配置/客户端世界对象。
2. **核心协调边界**：
   - `RoadPreviewManager`：负责 UI/主线程防抖、请求序号递增、旧后台任务取消、以及将已完成的预览结果安全发布到主线程与 Ghost 批量上传（丢弃过期 `requestSeq` 结果）。
   - `RoadNetworkPreviewJob` / `RoadNetworkPreviewSession`：确保准备阶段与单边/路口计算可响应取消并在任意检查点快速退出，不把已取消或过期的会话结果写回 `RoadIncrementalGenerationCache`。
   - `RoadCorridorTerrainPrefetch`：保持所有真实 Minecraft `World` 方块/高度图读取仅在主线程或服务端线程执行，后台预览线程只消费不可变地形快照（`PrefetchedColumnSnapshot`）。
3. **缓存线程安全与发布一致性（IEC01 已落地）**：`RoadIncrementalGenerationCache` 已补充内部互斥锁 `lock` 保护所有 `LinkedHashMap` 读写、重量/统计计数与 `clearEpoch`，并提供原子门禁接口 `getEdgeIfEpochMatches` / `putEdgeIfEpochMatches` / `getJunctionIfEpochMatches` / `putJunctionIfEpochMatches`，在同一临界区内完成世代校验与缓存提交，消除后台写入与主线程 `clear()` / `purgeStaleEntries()` 之间的竞态。Phase 2.6.4.1 同步补充并发清理/读写/旧任务延迟回写压力测试。







