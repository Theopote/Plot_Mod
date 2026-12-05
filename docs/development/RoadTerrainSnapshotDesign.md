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
