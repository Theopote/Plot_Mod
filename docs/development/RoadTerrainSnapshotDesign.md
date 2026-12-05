# Plot_Mod 道路系统不可变地形快照设计文档（Phase 2.6.4.2B.1-Final）

本文档对应 **Phase 2.6.4.2B.1 & Phase 2.6.4.2B.1-Final — 不可变地形快照基础设施、安全契约与真实覆盖收尾**，记录全量 `TerrainSampler` 读取审计矩阵、两级不可变快照数据结构、紧凑 8 位 `VoxelFlags` 语义、TSF01–TSF08 安全收尾契约、真实同步查询覆盖验证（13 类场景 100% 覆盖 + 0-diff）、分阶段性能诊断与单次 `BlockState` 读取评估，以及向 Phase 2.6.4.2B.2 交接的边界。

> **阶段边界声明**：Phase 2.6.4.2B.1-Final 仅完成不可变地形快照安全契约、真实覆盖验证与分阶段性能诊断，**不**迁移生产道路生成流程，**不**修改原有道路几何/施工规则或 `TerrainSampler` 公共接口；世界线程分帧采集与动态失效属于 **Phase 2.6.4.2B.2**。

---

## 1. `TerrainSampler` 全量读取审计矩阵（B.1-01）

通过对 `src/main/java/com/plot/plugin/road/**` 的全量静态审计，道路系统全部 15 个 `TerrainSampler` 方法归类如下：

| 类别 | 方法签名 | 快照层级 | 语义说明 |
|---|---|---|---|
| **世界高度边界** | `worldBottomY()`, `worldTopExclusiveY()` | Level-1 & Level-2 元数据 | 快照捕获时冻结并纳入确定性指纹 |
| **增量缓存身份** | `incrementalCacheTerrainIdentity()` | `RoadTerrainSnapshotIdentity` | **TSF03**: 生产失效契约就绪前默认返回 `null`（`incrementalCacheOptIn = false`） |
| **列级地表/水面/列顶/加载** | `sampleSurfaceY`, `sampleLoadedSurfaceY`, `findExposedWaterSurface`, `sampleColumnTopY`, `isChunkLoaded(int,int)`, `isChunkLoaded(Vec2d)` | **Level-1 (`RoadColumnTerrainSnapshot`)** | 16×16 区块瓦片原始数组存储；严格区分 `KNOWN_GROUND`、`KNOWN_NO_GROUND`、`UNLOADED_CHUNK`、`UNCAPTURED` |
| **横断面地表（默认方法）** | `sampleCrossSectionGroundY`, `sampleLoadedCrossSectionGroundY` | **Level-1** | 委托 `sampleLoadedSurfaceY`/`sampleSurfaceY`，自动继承严格快照与冻结投影 |
| **3D 施工体素标志** | `isSolidBlock`, `isFluidBlock`, `isGravityAffectedBlock`, `isRoadClearableDecoration`, `isConstructionVolumeObstruction`, `isWireObstruction` | **Level-2 (`RoadVolumeTerrainSnapshot`)** | 6 个标志位独立采样、互不推导 |

---

## 2. 两级不可变快照与 X22/Z22/Y20 完整世界编码（B.1-02 / B.1-03 / TSF07）

- **Level-1（`RoadColumnTerrainSnapshot`）**：16×16 区块瓦片（`int[256] groundY/waterY/columnTopY` + `byte[256] state/waterPresent`，估算 3,712 B/瓦片），负坐标统一使用 `Math.floorDiv`/`Math.floorMod`。
- **Level-2（`RoadVolumeTerrainSnapshot`）**：16×16×16 稀疏区块段（`byte[4096] flags` + `byte[4096] coverage`，估算 8,384 B/段），零 `BlockState` / `World` 引用。
- **独立 8 位 `VoxelFlags`**：Bit 0 `ENGINEERING_SOLID`、Bit 1 `FLUID`、Bit 2 `GRAVITY`、Bit 3 `DECORATION`、Bit 4 `CONSTRUCTION_OBSTRUCTION`、Bit 5 `WIRE_OBSTRUCTION`、Bits 6–7 保留。
- **TSF07 完整世界坐标编码**：`packSection(sectionX, sectionY, sectionZ)` 升级为无碰撞 **X22 / Z22 / Y20**（`X/Z ∈ [-2,097,152, +2,097,151]` 区块段 = **±33,554,432 格**，完整覆盖 ±30,000,000 Minecraft 世界边界；`Y ∈ [-524,288, +524,287]` 段）；超范围立即抛 `IllegalArgumentException`，禁止掩码截断产生坐标别名。

---

## 3. TSF01–TSF08 安全收尾契约

| 编号 | 安全契约 | 关键实现 |
|---|---|---|
| **TSF01** | 未加载区块严格 fail-closed | `SnapshotTerrainSampler.isChunkLoaded(...)` 对 `UNLOADED_CHUNK` 返回 `false`；其他所有一/二级查询命中 `UNLOADED_CHUNK` 一律抛出 `IncompleteTerrainSnapshotException(Reason.UNLOADED_CHUNK)`，绝不伪装成海平面、已知空气或无障碍物 |
| **TSF02** | 两级快照共同世界身份校验 | `SnapshotTerrainSampler` 构造器强制校验两级快照的 `worldBottomY`/`worldTopExclusiveY` 以及 `hasSameCaptureContext`（`worldSessionKey`、`dimensionId`、`terrainEpoch`、`projectionFingerprint`、`semanticVersion`），不要求内容指纹相等 |
| **TSF03** | 确定性全覆盖 SHA-256 指纹 + 默认禁用增量缓存 | 按升序 `chunkKey`/`sectionKey` 对世界高度边界、完整坐标、全部覆盖状态（含已捕获空气/未捕获/未加载）与属性数组计算 128 位 SHA-256 指纹，与采集顺序无关；`incrementalCacheOptIn` 默认 `false` |
| **TSF04** | 明确区分采集结束、覆盖完整与生成就绪 | `CaptureOutcome` 区分 `isCaptureFinished()` 与 `isCoverageComplete()`；新增 `RoadTerrainSnapshotReadiness.evaluate(...)` 统一校验采集完成、覆盖完整、共同世界身份、有效投影、未取消、地形世代未变、投影未漂移、预算未超限与未失效 |
| **TSF05** | 真实道路生成地形查询覆盖验证 | 新增 `RecordingTerrainSampler` 与 `Phase2642B1FinalRealQueryCoverageTest` 覆盖 13 类真实场景；依据真实漏采点精准完善 `RoadTerrainCapturePlan`（手动纵断面 PVI 极值、竖曲线弦偏余量、路口/立交 `groundY + 24` 高大植被清障高度），不扩大整网 AABB、不改动生成算法 |
| **TSF06** | 统一请求内存预算 | 新增 `RoadTerrainMemoryBudget.RequestBudgetSession` 统一追踪 `M_peak = max(M_column + M_volume + M_plan_and_temp)`；规划循环内动态检查预算与取消令牌，L1+L2 共享 128 MiB 硬预算，超限立刻终止且不返回截断快照 |
| **TSF07** | X22/Z22/Y20 完整世界编码 | 覆盖 ±30,000,000 格，验证相距 33,554,432 格无别名、超范围显式拒绝 |
| **TSF08** | 冻结坐标强制契约 | 复用 `RoadPreviewRequest.isVerifiedFrozenCoordinateService`；`SnapshotTerrainSampler` 拒绝未经验证的实时可变坐标服务；`projectionFingerprintOf` 排除 `null`/NaN/Infinity/退化矩阵并返回 `unavailable`，禁止进入可信身份 |

---

## 4. TSF05 真实道路生成地形查询覆盖结果

全部 13 类真实场景均达到 **Level-1 0 漏采、Level-2 0 漏采，且严格 fail-closed `SnapshotTerrainSampler` 重跑与同步生成 0-diff 等价**：

- `S01_FLAT_STRAIGHT`（平坦直路）、`S02_S_CURVE`（S 曲线）、`S03_VCS_SMOOTH`（可变横断面）、`S04_MANUAL_PROFILE`（手动 PVI 纵断面）、`S05_LARGE_ELEVATION_DIFF`（大高差坡道）、`S06_SHORT_TUNNEL`（短隧道）、`S07_LONG_TUNNEL`（160m 长隧道）、`S08_TUNNEL_GRAVITY_CROWN`（隧道顶板重力块）、`S09_VALLEY_BRIDGE`（山谷桥梁与桥墩）、`S10_GRADE_SEP_AND_FILLETS`（平交+立交+倒圆角）、`S11_SHARP_TURN_SLOPE`（急转弯边坡）、`S12_RAILWAY_AND_DENSE_LAMPS`（铁路+高密度路灯）、`S13_NEGATIVE_NON_UNIT_SCALE`（负坐标+2× 非单位缩放）。

---

## 5. 分阶段性能诊断、统一峰值内存与单次读取评估（Section 10）

`Phase2642B1TerrainSnapshotMemoryBenchmarkTest` 在 64 MiB 软预算 / 128 MiB 硬预算下的实测拆分结果：

| 场景 | L1 (MiB) | L2 (MiB) | 统一峰值 (MiB) | 整网 AABB (MiB) | L1 规划 (ms) | L1 捕获 (ms) | L1 指纹 (ms) | L2 规划 (ms) | L2 捕获 6× (ms) | L2 捕获 1× (ms) | L2 指纹 (ms) | 底层读取 (6× → 1×) | 预算状态 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| **G02** | 0.59 | 3.91 | **7.61** | 27.63 | 348.3 | 11.7 | 4.4 | 514.9 | 31.7 | 74.7 | 2.4 | 7,095,690 → 1,182,615 | `WITHIN_SOFT` |
| **G03** | 1.43 | 9.52 | **19.53** | 76.76 | 1,044.8 | 12.4 | 2.0 | 2,021.5 | 20.0 | 15.6 | 4.8 | 19,552,890 → 3,258,815 | `WITHIN_SOFT` |
| **M03** | 0.35 | 2.88 | **4.95** | 19.57 | 4.9 | 4.6 | 0.4 | 10.5 | 17.0 | 16.1 | 1.5 | 4,191,474 → 698,579 | `WITHIN_SOFT` |
| **M04** | 0.34 | 2.65 | **4.74** | 25.33 | 15.0 | 1.1 | 0.3 | 41.6 | 5.3 | 4.2 | 1.3 | 4,458,012 → 743,002 | `WITHIN_SOFT` |
| **N05** | 1.46 | 9.74 | **18.97** | 78.29 | 124.6 | 25.3 | 1.3 | 203.9 | 29.4 | 27.5 | 5.2 | 17,687,250 → 2,947,875 | `WITHIN_SOFT` |

### 关键结论（直接指导 Phase 2.6.4.2B.2 架构）
1. **耗时瓶颈定位**：`G03` 上 98%+ 的耗时位于纯 CPU 的 `L1Plan`（1.04s）与 `L2Plan`（2.02s），二者**不依赖实时 `World`**，在 B.2 可完全放入后台线程执行；而真正需要在世界线程执行的捕获与指纹仅需几十毫秒（并可分帧时间预算化）。
2. **单次 `BlockState` 读取可行性**：新增 `RoadTerrainSnapshotDiagnostics.VoxelFlagsReader` 及 `singleReadFromWorld(World)`（复用 `BlockPos.Mutable`，按 `EngineeringTerrainService` 原语义独立派生全部 6 个标志），将底层方块读取次数精确降低 **6×**（如 `G03` 从 1,955 万次降至 326 万次），且快照 SHA-256 指纹 100% 等价。

---

## 6. 向 Phase 2.6.4.2B.2 交接边界

Phase 2.6.4.2B.2 将在本次收尾契约之上实施：
1. 后台执行 `RoadTerrainCapturePlan`（纯几何规划），世界线程仅执行分帧/时间预算化的 `RoadColumnTerrainSnapshot` 与 `RoadVolumeTerrainSnapshot`（基于 `singleReadFromWorld`）采集；
2. 接入 `RoadTerrainSnapshotReadiness.evaluate(...)` 作为唯一 `GENERATION_READY` 门禁，任何未加载区块、地形世代变化或 `BUDGET_EXCEEDED` 均显式拒绝发布可施工预览；
3. 生产环境动态地形失效联动后再逐步开放 `incrementalCacheOptIn`。
