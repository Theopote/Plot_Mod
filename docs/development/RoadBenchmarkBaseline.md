# Road Benchmark Baseline

> **用途**：记录 N01–N05 / J01–J05 的固定基线，供回归对比与优化决策。  
> **原则**：有数据再优化；无 baseline 不引入 snapshot / junction 重写。  
> **Harness**：`com.plot.plugin.road.benchmark.*`（无 Minecraft World，FlatTerrainSampler Y=64）

---

## 运行方式

| 套件 | 默认 `test` / CI 门禁 | 专用任务 | 全档位 |
|------|----------------------|----------|--------|
| **N01–N03** | ❌（`@Tag("benchmark")`） | ✅ `./gradlew benchmarkTest` | — |
| **N04–N05** | ❌ | 同上 + flag | `-Dplot.road.benchmark=full` 或 `PLOT_ROAD_BENCHMARK=full` |
| **J01–J05** | ❌ | ✅ `./gradlew benchmarkTest` | 同上 |
| **Harness 单测** | ✅ `RoadBenchmarkHarnessTest` | — | — |

```bash
# 性能基准（N01–N03 + J01–J05；不进默认 test / CI）
./gradlew benchmarkTest

# 含 N04(2500 edges) / N05(5000 edges) — Linux/macOS
./gradlew benchmarkTest -Dplot.road.benchmark=full

# Windows PowerShell（Gradle 对 -D 解析不稳定时可改用环境变量）
$env:PLOT_ROAD_BENCHMARK = "full"
./gradlew benchmarkTest

# 推荐：离线跑全档位并写入 build/road-benchmark-baseline.txt（不经 JUnit，约 12 分钟）
./gradlew roadBenchmarkBaseline
```

日志关键字：`[RoadNetworkBenchmark]`、`[JunctionRasterBenchmark]`，或 Logger `Plot/RoadNetworkBenchmark`、`Plot/JunctionRasterBenchmark`。

---

## 环境记录（每次填一行）

| 字段 | 值 |
|------|-----|
| **日期** | 2026-09-24 |
| **Git** | `ced58f28` |
| **OS / JDK** | Windows 11 / JDK 22.0.2 |
| **Gradle** | 9.2.0 |
| **plot.road.benchmark** | `full`（`roadBenchmarkBaseline` 任务） |
| **备注** | ROAD-FINAL-07 首版 baseline；N04/N05 validation 含 centerline 校验 |

---

## N01–N05 路网基准

**场景**：单链路网 `RoadNetworkBenchmarkFactory.chainNetwork(edges)`，无 sidewalk/shoulder，maxSlope=12%。

| ID | Edges | createMs | snapshotMs | jsonChars | validationMs | previewMs | junctionMs | placements | memKB |
|----|------:|---------:|-----------:|----------:|-------------:|----------:|-----------:|-----------:|------:|
| **N01** | 100 | 52 | 68 | 71883 | 30 | 142 | 142 | 5005 | 79610 |
| **N02** | 500 | 51 | 120 | 358283 | 114 | 1718 | 1718 | 25005 | 146668 |
| **N03** | 1000 | 178 | 508 | 716285 | 491 | 7095 | 7095 | 50005 | 213625 |
| **N04** | 2500 | 1026 | 3323 | 1794785 | 3401 | 50761 | 50761 | 125005 | 372577 |
| **N05** | 5000 | 4871 | 15995 | 3592285 | 15473 | 283893 | 283893 | 250005 | 518584 |

**列说明**

| 列 | 含义 |
|----|------|
| createMs | 构建链式路网 |
| snapshotMs | `toJson()` + `parseSnapshot()` 往返 |
| jsonChars | 序列化 JSON 字符数 |
| validationMs | `RoadNetworkEngineeringValidator.analyze` + `blocksBuild()` |
| previewMs | 全边生成 + 路口 + `aggregateNetwork`（第二次计时） |
| junctionMs | 路口栅格化累计（含在 preview 流程内） |
| placements | `placementRecords` 数量 |
| memKB | snapshot 前后堆增量近似值（`Runtime`，仅供参考） |

**原始 log 行**（`ced58f28` / 2026-09-24）：

```text
[RoadNetworkBenchmark] N01 roads=1 edges=100 nodes=101 createMs=52 snapshotMs=68 jsonChars=71883 validationMs=30 previewMs=142 genMs=142 junctionMs=142 placements=5005 memKB=79610
[RoadNetworkBenchmark] N02 roads=1 edges=500 nodes=501 createMs=51 snapshotMs=120 jsonChars=358283 validationMs=114 previewMs=1718 genMs=1718 junctionMs=1718 placements=25005 memKB=146668
[RoadNetworkBenchmark] N03 roads=1 edges=1000 nodes=1001 createMs=178 snapshotMs=508 jsonChars=716285 validationMs=491 previewMs=7095 genMs=7095 junctionMs=7095 placements=50005 memKB=213625
[RoadNetworkBenchmark] N04 roads=1 edges=2500 nodes=2501 createMs=1026 snapshotMs=3323 jsonChars=1794785 validationMs=3401 previewMs=50761 genMs=50761 junctionMs=50761 placements=125005 memKB=372577
[RoadNetworkBenchmark] N05 roads=1 edges=5000 nodes=5001 createMs=4871 snapshotMs=15995 jsonChars=3592285 validationMs=15473 previewMs=283893 genMs=283893 junctionMs=283893 placements=250005 memKB=518584
```

> **注意**：链式单 Road 场景下 preview 流程会触发 `Intersection splitting aborted: edge count … exceeds limit 2000`（无实际路口，可忽略）。`junctionMs` 在此 harness 中与 `previewMs` 相同（整段生成计时，非单独路口累计）。

---

## J01–J05 路口栅格化基准

| ID | 拓扑 | minDegree | junctions | vertices | bboxArea | rasterMs | cells |
|----|------|----------:|----------:|---------:|---------:|---------:|------:|
| **J01** | T 字 | 3 | 1 | 6 | 56 | 23 | 165 |
| **J02** | 十字 | 4 | 1 | 8 | 64 | 2 | 199 |
| **J03** | 五岔 | 5 | 1 | 10 | 80 | 2 | 253 |
| **J04** | 八岔 | 8 | 1 | 16 | 98 | 2 | 348 |
| **J05** | 宽路 T | 3 | 1 | 6 | 56 | 1 | 165 |

**列说明**

| 列 | 含义 |
|----|------|
| junctions | 满足 minDegree 的节点数 |
| vertices | `buildJunctionFillPolygon` 顶点合计 |
| bboxArea | 各路口 polygon 包围盒面积之和（plan 单位²） |
| rasterMs | polygon 构建 + `generateJunction` 总耗时 |
| cells | 路口 solid primitives 数量 |

**原始 log 行**（`ced58f28` / 2026-09-24）：

```text
[JunctionRasterBenchmark] J01 junctions=1 vertices=6 bboxArea=56 rasterMs=23 cells=165
[JunctionRasterBenchmark] J02 junctions=1 vertices=8 bboxArea=64 rasterMs=2 cells=199
[JunctionRasterBenchmark] J03 junctions=1 vertices=10 bboxArea=80 rasterMs=2 cells=253
[JunctionRasterBenchmark] J04 junctions=1 vertices=16 bboxArea=98 rasterMs=2 cells=348
[JunctionRasterBenchmark] J05 junctions=1 vertices=6 bboxArea=56 rasterMs=1 cells=165
```

---

## 回归判定（建议）

在未改 harness 场景的前提下：

| 变化 | 建议 |
|------|------|
| snapshotMs / jsonChars | > **+20%** → 调查序列化或模型膨胀 |
| previewMs / junctionMs | > **+25%** → 调查生成或栅格化热点 |
| placements / cells | 显著偏离（非预期） → 行为回归，非纯性能 |
| memKB | 仅作趋势参考，不做 hard gate |

---

## 历史记录

| 日期 | Git | 记录人 | 说明 |
|------|-----|--------|------|
| 2026-09-24 | `ced58f28` | ROAD-FINAL-07 | 首版 baseline（N01–N05 + J01–J05）；`./gradlew roadBenchmarkBaseline` |
| 2026-12-03 | `1d1d8a79` | Phase 2.6.1 | 修正 `previewMs`/`edgeGenMs`/`junctionGenMs` 口径，扩展 G/C/M/F/U 与 PFA03–PFA05 实测基线，输出 TXT/CSV/JSON（标准档不含 N04/N05/G03） |
| 2026-12-03 | Phase 2.6.2.1 | Phase 2.6.2.1 | PFB01 单边 14 阶段剖析 + JFR + A–F 对照实验 + 3 项低风险定点优化 + PFB02–PFB04 基准修正；`edgeGenMs` 提升 9.8×–75.4× |
| 2026-12-03 | Phase 2.6.2.2 | Phase 2.6.2.2 | 消除 `JunctionFilletElevationLoft` 与 `MarkingSurfaceIndex` 的 $O(J \times E \times P)$ 全网边扫描并延迟非冲突列中心线距离计算；`G02 juncGenMs` 1389.70 → 89.04 ms（15.6×），`G02` 总预览 445.31 ms |
| 2026-12-03 | Phase 2.6.2.3 | Phase 2.6.2.3 | PGA01/02/03 准备与聚合优化 + PFC01–PFC04 正确性门禁；`N03` 501.53 ms（`prepMs` 37.72 ms、`mergeMs` 14.88 ms），`G02` 156.18 ms，`PFA05-N01/G01/G02/F02` 全程 0 帧超 8 ms |

---

## Phase 2.6.1 性能基线（2026-12-03 / 基于 `0db84fb8`）

### 环境与口径说明

| 字段 | 值 |
|------|-----|
| **日期** | 2026-12-03 |
| **基准提交** | `0db84fb8`（Phase 2.5.3.5 铁路联合验收收口后，Phase 2.6.1 仅加计时与探针，未改动任何几何/放置/授权逻辑） |
| **OS / CPU** | Windows 11 10.0 (`amd64`), 24 logical cores |
| **JDK / JVM** | JDK 22.0.2 (Java HotSpot(TM) 64-Bit Server VM), `-Xmx` 16344 MB |
| **Gradle / Minecraft** | Gradle 9.2.0 / Fabric Loom 1.15.5 / Minecraft 1.21.10 |
| **采样参数** | Warmup `w=1`；重复次数 `n=3`（N01/N02/G01/G02/M）、`n=5`（C/F）、`n=1`（N03） |
| **机器可读输出** | `build/road-benchmark-baseline.txt`、`build/road-benchmark-baseline.csv`、`build/road-benchmark-baseline.json` |

**口径约定（PFA01）**：
- `previewP50Ms / p95 / max` 为 `RoadNetworkGenerator.generatePreviewTimed(...)` 完整父阶段墙钟耗时，**不与子阶段重复累加**。
- 顶层 8 个互斥阶段：`beginMs`（快照+交叉协调+物化+排序）+ `prepMs`（纵断权威+派生中心线+标高决议）+ `edgeGenMs`（全部边生成）+ `juncGenMs`（全部路口生成）+ `tunnelConnMs`（隧道路口壳+连通）+ `profileMs`（纵断面装配）+ `mergeMs`（汇总合并）+ `validateMs`（覆土修复+共享索引+逐路口校验+隧道/终态验收）≤ `previewP50Ms`。
- `mergeMs` 括号内（`e / j / seam / clr / seal / rail`）与 `validateMs` 括号内（`acc`）为对应父阶段的内部细项，不另行加总。
- `approxHeapDeltaKB` 为 `Runtime.totalMemory() - freeMemory()` 的近似堆内存增量，**不等于峰值内存（peak heap）**。

---

### 1. N01–N03 链式路网与分阶段耗时（ms）

| ID | Edges | previewP50 | previewP95 | begin | prep | **edgeGen** | juncGen | tunnelConn | profile | mergeTotal | validateTotal | placements | approxHeapDeltaKB |
|----|------:|-----------:|-----------:|------:|-----:|------------:|--------:|-----------:|--------:|-----------:|--------------:|-----------:|------------------:|
| **N01** | 100 | 970.72 | 1049.68 | 2.44 | 29.75 | **917.12 (94.5%)** | 0.00 | 0.07 | 1.61 | 10.23 | 6.39 | 3003 | 112393 |
| **N02** | 500 | 11058.52 | 13611.64 | 19.47 | 292.16 | **10678.37 (96.6%)** | 0.00 | 0.17 | 5.47 | 38.06 | 23.10 | 15003 | 136453 |
| **N03** | 1000 | 27295.24 | 27295.24 | 19.49 | 637.12 | **26549.19 (97.3%)** | 0.00 | 0.35 | 8.27 | 50.77 | 28.65 | 30003 | 251252 |

> 对比 `ced58f28`（2026-09-24）：N01 从 142 ms 增至 971 ms、N02 从 1.72 s 增至 11.06 s、N03 从 7.10 s 增至 27.30 s，增长几乎全部集中在 `edgeGenMs`（单边生成内部）与 `prepMs`。且 `juncGenMs` 现已正确分离为 `0.00 ms`（旧版错误沿用 `previewMs`）。

### 2. J01–J05 路口栅格化基准

| ID | junctions | vertices | bboxArea | rasterMs | cells |
|----|----------:|---------:|---------:|---------:|------:|
| **J01** | 1 | 18 | 154 | 93 | 9 |
| **J02** | 1 | 20 | 196 | 91 | 9 |
| **J03** | 1 | 15 | 126 | 125 | 47 |
| **J04** | 1 | 24 | 210 | 181 | 53 |
| **J05** | 1 | 18 | 154 | 20 | 9 |

### 3. G / C / M 扩展场景矩阵（PFA02）

| ID | 家族 | 场景 | Edges | Juncs | previewP50 | previewP95 | prep | edgeGen | juncGen | tunnelConn | profile | mergeTotal (`mergeJunc`) | validateTotal | placements |
|----|------|------|------:|------:|-----------:|-----------:|-----:|--------:|--------:|-----------:|--------:|-------------------------:|--------------:|-----------:|
| **G01** | G | 城市网格 5×5 | 40 | 21 | 3064.46 | 3072.34 | 33.40 | 1836.99 | 1032.34 | 30.72 | 49.21 | 76.70 (`73.68`) | 2.18 | 1301 |
| **G02** | G | 城市网格 10×10 | 180 | 96 | 13386.65 | 14220.66 | 109.63 | 8301.15 | 4035.17 | 163.69 | 210.02 | 549.20 (`538.28`) | 8.92 | 5756 |
| **C01** | C | 多段 S 弯 | 1 | 0 | 824.18 | 850.60 | 2.89 | 819.54 | 0.00 | 0.02 | 0.07 | 0.66 (`0.00`) | 0.28 | 737 |
| **C02** | C | 闭环 `LOOP` | 16 | 0 | 563.45 | 589.71 | 8.64 | 552.15 | 0.00 | 0.03 | 0.37 | 0.62 (`0.00`) | 0.25 | 566 |
| **C03** | C | 自接近 U 形折返 | 1 | 0 | 348.27 | 367.38 | 2.21 | 344.20 | 0.00 | 0.02 | 0.09 | 0.48 (`0.00`) | 0.21 | 439 |
| **C04_STEP** | C | 可变断面 `STEP` | 1 | 0 | 1471.91 | 1507.28 | 4.51 | 1457.75 | 0.00 | 0.02 | 0.11 | 6.65 (`0.00`) | 1.61 | 1717 |
| **C04_SMOOTH** | C | 可变断面 `SMOOTH` | 1 | 0 | 1485.30 | 1647.09 | 2.59 | 1478.17 | 0.00 | 0.02 | 0.12 | 3.01 (`0.00`) | 0.80 | 1676 |
| **M01** | M | 坡道+深谷桥梁 | 1 | 0 | 335.02 | 369.48 | 7.31 | 324.93 | 0.00 | 0.03 | 0.08 | 1.30 (`0.00`) | 0.41 | 946 |
| **M02** | M | 短隧道 40m | 1 | 0 | 166.65 | 228.92 | 5.32 | 155.09 | 0.00 | 0.03 | 0.08 | 3.48 (`0.00`) | 0.95 | 1866 |
| **M03** | M | 长隧道 160m | 1 | 0 | 370.11 | 391.18 | 12.28 | 344.93 | 0.00 | 0.03 | 0.10 | 8.59 (`0.00`) | 3.21 | 6629 |
| **M04** | M | 立交+圆角 T 口 | 4 | 2 | 924.56 | 1026.76 | 10.69 | 681.22 | 212.11 | 5.02 | 2.29 | 9.99 (`8.28`) | 1.62 | 1229 |

### 4. F 设施压力对照（增量耗时与放置量）

| ID | 设施配置 | previewP50 (ms) | 相对基准增量 (ms) | placements | 相对基准放置增量 |
|----|----------|----------------:|------------------:|-----------:|-----------------:|
| **F00** | 120m 缓曲线基础道路 | 968.73 | — | 971 | — |
| **F01** | + 路灯（spacing=10） | 982.23 | +13.50 (+1.4%) | 971 | 0 |
| **F02** | + 铁路与轨枕（`RAIL`） | 1143.86 | **+175.13 (+18.1%)** | 1247 | +276 |
| **F04** | + 护栏（双侧全段） | 932.25 | -36.48 (噪声内) | 1226 | +255 |
| **F05** | + 挡土墙（侧坡地形） | 1006.61 | +37.88 (+3.9%) | 3359 | +2388 |
| **F03_BASE** | 100m 隧道（无灯） | 177.19 | — | 3453 | — |
| **F03** | 100m 隧道（嵌入式顶灯） | 198.77 | **+21.58 (+12.2%)** | 3453 | 0 |

### 5. U01 交互式 UI 连续编辑压力（5×5 网格，12 次连续编辑）

- `edits=12`, `jobsCreated=12`, `jobsCancelled=11`, `staleDiscarded=0`, **`staleOverwrites=0`**
- 单 tick 耗时：`ticks=104`, `tickP50=45.66 ms`, `tickP95=101.96 ms`, `tickMax=234.53 ms`, `over8ms=90 / 104`, `cancelStopMaxMs=0.00 ms`, `finalPlacements=1600`

### 6. PFA03 铁路授权热点量化（`hasAuthorizedRailDesignForCavity` & `isAuthorizedRailAt`）

| 规模（railPositions） | runs | queries | tunnelEntriesVisited | tunnelMs | seamEntriesVisited | seamMs | railPlacementPassMs |
|----------------------:|-----:|--------:|---------------------:|---------:|-------------------:|-------:|--------------------:|
| **100** | 4 | 100 | 5,050 | 0.61 | 5,050 | 0.52 | 0.19 |
| **500** | 20 | 500 | 125,250 | 2.26 | 125,250 | 1.61 | 0.83 |
| **1000** | 20 | 1000 | 500,500 | 6.44 | 500,500 | 6.66 | 1.79 |
| **2500** | 20 | 2500 | 3,126,250 | 45.40 | 3,126,250 | 20.26 | 6.49 |
| **5000** | 20 | 5000 | **12,502,500** | 25.22 | **12,502,500** | 27.29 | 9.22 |

> 实测确认精确 $O(N^2)$ 扫描复杂度：规模放大 50 倍（100 → 5000），访问记录数放大 **2,476 倍**（5,050 → 12,502,500）。

### 7. PFA04 路径投影热点量化（`RoadMarkingGenerator.projectOntoSegmentsLocal`）

| 用例 | segs | calls | traversed | inWindow | 窗口内有效率 | elapsedMs |
|------|-----:|------:|----------:|---------:|-------------:|----------:|
| **PFA04-LONG-200** | 200 | 200 | 40,000 | 3,849 | 9.6% | 1.92 |
| **PFA04-LONG-500** | 500 | 500 | 250,000 | 9,768 | 3.9% | 6.23 |
| **PFA04-LONG-1000** | 1000 | 1000 | 1,000,000 | 19,608 | **2.0%** | 21.75 |
| **PFA04-UTURN-300** | 300 | 300 | 90,000 | 4,988 | 5.5% | 0.32 |
| **PFA04-LOOP-300** | 300 | 300 | 90,000 | 5,028 | 5.6% | 0.32 |
| **PFA04-REVERSE-300** | 300 | 300 | 90,000 | 5,810 | 6.5% | 0.33 |
| **PFA04-NONUNIT-300** | 300 | 300 | 90,000 | 5,810 | 6.5% | 0.33 |
| **PFA04-REAL-F02** | 真实生成 | 153 | 22,032 | 4,160 | 18.9% | 0.12 |
| **PFA04-REAL-C04S** | 真实生成 | 280 | 60,480 | 7,773 | 12.9% | 0.28 |

### 8. PFA05 主线程 8 ms 帧预算分帧预览实测

| 场景 | totalTicks | wallMs | maxTickMs | over8ms | 超预算主要阶段（maxTickMs） |
|------|-----------:|-------:|----------:|--------:|-----------------------------|
| **N01** | 108 | 3074.01 | 73.24 | 101 | `PREPARING` (73.24), `EDGES` (100/100 帧超标, p50=26.96, max=55.44) |
| **G01** | 71 | 2879.78 | 171.22 | 67 | `AGG_MERGE` (171.22), `JUNCTIONS` (55.28), `EDGES` (54.08), `AGG_PROFILES` (42.27), `PREPARING` (23.61) |
| **G02** | 307 | 13611.92 | **437.25** | 301 | `AGG_MERGE` (437.25), `AGG_PROFILES` (216.39), `JUNCTIONS` (151.17), `EDGES` (150.73), `PREPARING` (121.71) |
| **M03** | 10 | 301.26 | 282.51 | 2 | `EDGES` (单边 282.51), `PREPARING` (9.60) |
| **F02** | 8 | 994.73 | **989.07** | 1 | `EDGES` (单边 989.07) |

---

### Top 5 实测热点排序（指导 Phase 2.6.2 优化优先级）

1. **#1 单边生成 `edgeGenMs`（占全路网预览 62%–99% 耗时，且长链呈现超线性恶化）**
   - 实测：`N01=917 ms (94.5%)`、`N02=10,678 ms (96.6%)`、`N03=26,549 ms (97.3%)`、`G02=8,301 ms (62.0%)`、`C04_SMOOTH=1,478 ms (99.5%)`、`F02=1,138 ms (99.5%)`。
   - 直接导致 `EDGES` 阶段 100% 单帧超过 8 ms 预算（单条长弯边高达 989 ms）。Phase 2.6.2 首要目标是剖析并拆解单边生成热路径与重复计算。
2. **#2 路口生成 `junctionGenMs`（占城市网格总耗时 30%–34%，单路口 42–181 ms）**
   - 实测：`G01=1,032 ms (33.7%)`、`G02=4,035 ms (30.1%)`、`J04=181 ms`；`PFA05-G02` 中 96/96 个 `JUNCTIONS` tick 全部超过 8 ms（max 151.17 ms）。
3. **#3 主线程同步单帧卡顿点：`AGG_MERGE`（尤其 `mergeJunctionsMs`）+ `AGG_PROFILES` + `PREPARING`**
   - 实测：`G02` 上 `AGG_MERGE` 单帧高达 **437–549 ms**（其中 `mergeJunctionsMs=538.28 ms` 占 98%），`AGG_PROFILES` 单帧 **216 ms**，`PREPARING` 在 `G02/N03` 上单帧 **122–637 ms**，是 UI 交互卡顿尖峰来源（`U01` maxTick=234.53 ms）。
4. **#4 铁路授权线性扫描 $O(N^2)$（`TunnelFinalVoxelValidator.hasAuthorizedRailDesignForCavity` & `JunctionSeamReconciliationPass.isAuthorizedRailAt`）**
   - 实测：5,000 铁轨格即产生 **1,250 万次**遍历（单次 25–27 ms）；虽在小型路网中占比不高，但随规模平方增长，Phase 2.6.2 应以位置索引（按 `(x,z)` / `y±1` 桶）降为 $O(1)$ 并严守 RFC01–RFC04 回归断言。
5. **#5 路径投影线性扫描 `RoadMarkingGenerator.projectOntoSegmentsLocal`（90%–98% 为窗口外无效遍历）**
   - 实测：1,000 段路径产生 100 万次遍历（仅 2.0% 在窗口内，耗时 21.75 ms）；在 120 m 实际道路（`F02`/`C04S`）上当前仅占 0.12–0.28 ms，应作为低风险前缀和二分优化项，**排在 #1–#3 核心瓶颈之后**。

---

## Phase 2.6.2.1 单边生成剖析与定点优化（2026-12-03 / 基于 `1d1d8a79`）

### 1. PFB01 剖析、A–F 对照实验与 JFR 证据

- **环境**：Windows 11 10.0 (`amd64`), 24 cores, JDK 22.0.2, `-Xmx 16344 MB`，标准档未执行重型 `N04`/`N05`/`G03`（`skipHeavy=true`）。
- **单边内部耗时（优化前）**：在 `N01`/`N02`/`C04_SMOOTH`/`F02` 中，`corridor-plan` + `open-clearance` + `surface-validate` 三项合计占 `edgeGenMs` 的 **90%–98%**；在 `G02` 中 `05_edge_request_contexts`（`JunctionCorridorTrim`）占 **47.0%**（4,760.49 ms）。
- **A–F 对照实验结论**：
  - **A vs B**（1 条 Road 含 50/100 边 vs 50/100 条 Road 各 1 边）：`edgeGenMs` 完全一致（50 边：1426.45 vs 1420.60 ms；100 边：2949.98 vs 2931.18 ms），**证伪了「Road 级桩号/断面重复计算主导 N01–N02」的假设**（`02_road_section_station` 仅占 1.7%–2.2%）。
  - **C（长度 40/120/240 m）**：107.5 → 314.1 → 641.8 ms，严格随几何长度与列数线性增长。
  - **D（固定 120 m，1/20/60/120 段）**：316.0 → 316.2 → 330.8 → 318.7 ms，与输入折线段数基本无关。
  - **E（固定断面 vs STEP vs SMOOTH）**：814.7 → 1764.7 → 1695.2 ms，宽断面列数翻倍导致耗时翻倍。
- **JFR 证据**（`build/road-edge-profile.jfr`）：
  - `jdk.ObjectAllocationSample` Top 1：`java.lang.Throwable.fillInStackTrace()`（680 样本）← `RoadMaterialUtils.isRegisteredBlock()`（286 样本）← `RoadMaterialUtils.resolveBlockId()`。原因：`resolveBlockId` 先调 `isRegisteredBlock` 访问 `Registries.BLOCK`，但无论真假最终均返回 `normalized`；无 Minecraft bootstrap 时每列高频抛出 `ExceptionInInitializerError`/`NoClassDefFoundError` 并构造完整栈回溯，即使在真实 Minecraft 中也对每列重复构造 `Identifier` 并查注册表。
  - `RoadCorridorClearancePass.clearColumn` 与 `RoadGenerationIntegrityValidator.clearanceYsToValidate` 在逐列循环内重复调用 `ResolvedCrossSection.fromConfig(host.config())`，且后者还逐列重建 `PortalTransitionGuard.from(plan)`（$O(C^2)$ 扫描）。
  - `JunctionCorridorTrim` 对同一路口的 3–4 条连接边重复计算相同 `resolveJunctionGeometry` 与 `ExclusionBundle`。

### 2. 三项定点优化（不改变几何、体素、设计期望与授权）

1. **`RoadMaterialUtils.resolveBlockId` 快速路径与注册表可用性标记**：移除 `resolveBlockId` 内冗余的 `isRegisteredBlock` 调用（返回值对全部输入严格等价），并在 `getDisplayName`/`resolveBlock` 中缓存 `registryUnavailable`。
2. **循环外提（Hoist）**：将 `RoadCorridorClearancePass` 中的 `defaultRoadHalfWidth` 以及 `RoadGenerationIntegrityValidator` 中的 `PortalTransitionGuard.from(plan)` + `defaultEnvelopeWidth` + `defaultRoadHalfWidth` 提升到 `plan.clearanceEntries()` 循环外（$O(C^2) \to O(C)$）。
3. **会话级路口排除几何记忆化**：复用 `RoadStationingReadCache`（严格限定当前预览会话快照生命周期，不引入全局缓存）记忆化 `JunctionCorridorTrim.resolveJunctionGeometry` 与 `exclusionBundle`。

### 3. 优化前后同环境实测对照（2026-12-03）

| 场景 | 指标 | 优化前 (`1d1d8a79`) | 优化后 (2.6.2.1) | 加速倍数 | placements（严格一致） |
|------|------|--------------------:|-----------------:|---------:|-----------------------:|
| **N01** (100 边) | previewP50 / edgeGen | 970.72 / 917.12 ms | **114.04 / 75.63 ms** | **8.5× / 12.1×** | 3003 → 3003 |
| **N02** (500 边) | previewP50 / edgeGen | 11058.52 / 10678.37 ms | **518.78 / 353.34 ms** | **21.3× / 30.2×** | 15003 → 15003 |
| **N03** (1000 边, n=1) | previewP50 / edgeGen | 27295.24 / 26549.19 ms | **1146.70 / 897.28 ms** | **23.8× / 29.6×** | 30003 → 30003 |
| **G01** (5×5, n=3) | previewP50 / edgeGen | 3064.46 / 1836.99 ms | **118.02 / 52.13 ms** | **26.0× / 35.2×** | 1301 → 1301 |
| **G02** (10×10, n=1) | previewP50 / edgeGen | 13386.65 / 8301.15 ms | **1588.40 / 122.43 ms** | **8.4× / 67.8×** | 5756 → 5756 |
| **C04_SMOOTH** (n=5) | previewP50 / edgeGen | 1485.30 / 1478.17 ms | **40.99 / 32.91 ms** | **36.2× / 44.9×** | 1676 → 1676 |
| **M03** (160m 隧道, n=3) | previewP50 / edgeGen | 370.11 / 344.93 ms | **115.65 / 88.87 ms** | **3.2× / 3.9×** | 6629 → 6629 |
| **F02** (120m 铁路, n=3) | previewP50 / edgeGen | 1143.86 / 1137.76 ms | **21.78 / 13.42 ms** | **52.5× / 84.8×** | 1247 → 1247 |
| **PFA05-N01** (8ms 预算) | maxTick / over8ms | 73.24 ms / 101 帧 | **7.24 ms / 0 帧** | **10.1×** | 3003 → 3003 |
| **PFA05-G01** (8ms 预算) | maxTick / over8ms | 171.22 ms / 67 帧 | **7.13 ms / 0 帧** | **24.0×** | 1301 → 1301 |
| **PFA05-G02** (8ms 预算) | maxTick / over8ms | 437.25 ms / 301 帧 | **17.01 ms / 18 帧** | **25.7×** | 5756 → 5756 |
| **PFA05-F02** (8ms 预算) | maxTick / over8ms | 989.07 ms / 1 帧 | **9.80 ms / 1 帧** | **100.9×** | 1247 → 1247 |
| **U01 [SIMULATED]** | tickP50 / tickMax | 45.66 / 234.53 ms | **4.54 / 13.08 ms** | **10.1× / 17.9×** | 模拟指标（真生产见 2.6.4） |

- **PFB02–PFB04 基准修正**：
  - `U01` 已显式标注 `[SIMULATED-HEADLESS]` 与 `simCancelStopMaxMs` / `simStaleOverwrites`；
  - `F01` 增加同人行道对照组 `F01_BASE`（1719 → 1859 格，+140 真实路灯体素，49.69 → 54.64 ms），`F05` 增加同侧坡地形对照组 `F05_BASE`（4563 → 3359 格，54.81 → 38.86 ms），并对 `F01`–`F05` 增加真实设施存在性断言；
  - `RoadBenchmarkHarness` 不再跨迭代保留完整 `PreviewRun` 对象，仅保留轻量统计摘要；
  - 明确当前标准采集未执行 `N04`/`N05`/`G03`（`skipHeavy=true`）。

### 4. 下一阶段（Phase 2.6.2.2）真实热点排序

1. **#1 路口生成 `juncGenMs`**：在 `G02` 上占总预览 **87.5%**（1,389.70 / 1,588.40 ms），在预热后的 `PFA05-G02` 中仍占 203.80 ms（15/25 帧超 8 ms，而 `EDGES` 已全部降至 0/23 帧超标）。
2. **#2 隧道结构与宽可变断面**：`M03` 中 `TunnelStructureGenerator`（33.54 ms）与 `C04_SMOOTH` 中 `corridor-plan`（68.94 ms）。
3. **#3 大链式路网准备与聚合**：`N03` 中 `prepMs`（151.12 ms）、`N02` 中 `cross-section`（132.25 ms）与 `mergeMs`（46–56 ms）。

---

## Phase 2.6.2.2 路口生成性能优化（2026-12-03）

### 1. 实测定位与定点优化（零行为变化）

JFR 采样显示 `JunctionFilletElevationLoft.build` / `indexRoadSurfaceYByEdge` 为路口生成头号热点：
1. **`JunctionFilletElevationLoft.indexRoadSurfaceYByEdge`**：原先对每个路口遍历全网 `edgeResults.entrySet()` 的所有 `placementRecords`（$O(J \times E \times P)$，10×10 网格中 96 路口 × 180 边 = 17,280 次边扫描）。现仅索引本路口相连边 `connectedEdges`（3–4 条），并在活跃 `RoadStationingReadCache` 会话内按 `(edgeId, resultIdentity)` 记忆化单边路面标高表（每条边全会话仅扫 1 次）。
2. **`JunctionFilletElevationLoft.mergeApproachRoadY`**：原先对每条连接边的每一列都调用 `distanceColumnToCenterline`（按 0.5 步长全段采样）。现改为仅当同一 `ColumnKey` 存在 $\ge 2$ 条竞争进口边时才计算中心线距离，单边独占列直接采用其标高（数学严格等价）。
3. **`RoadJunctionMarkingGenerator.MarkingSurfaceIndex.build`**：相连边集合非空时直接按 `edgeId` 查表 `edgeResults.get(edgeId)`（$O(\text{deg})$ 替代 $O(E)$ 全网遍历）。

### 2. 优化前后同环境实测对照

| 场景 | 指标 | 2.6.1 基线 | 2.6.2.1 优化后 | **2.6.2.2 优化后** | 相对 2.6.2.1 加速 | placements |
|------|------|-----------:|---------------:|-------------------:|------------------:|-----------:|
| **G02** (10×10, 96 路口) | `juncGenMs` | 4035.17 ms | 1389.70 ms | **89.04 ms** | **15.6×**（累计 45.3×） | 5756 → 5756 |
| **G02** (10×10, 96 路口) | `previewMs` | 13386.65 ms | 1588.40 ms | **445.31 ms** | **3.6×**（累计 30.1×） | 5756 → 5756 |
| **PFA05-G02** (8ms 预算) | `JUNCTIONS` total / p50 / over8ms | 4570.37 / 47.40 / 96 帧 | 203.80 / 8.31 / 15 帧 | **126.24 / 4.15 / 4 帧** | **1.6×**（超标降 73%） | 5756 → 5756 |
| **PFA05-G01** (8ms 预算) | `JUNCTIONS` total / p50 / over8ms | 827.33 / 43.57 / 21 帧 | 31.53 / 5.79 / 0 帧 | **21.89 / 4.12 / 0 帧** | **1.4×**（0 帧超标） | 1301 → 1301 |

### 3. 下一阶段（Phase 2.6.2.3 / 2.6.2.4）热点

- **Phase 2.6.2.3（准备与聚合）**：`N03` `prepMs`（151–194 ms）、`G02` `prepMs`（146 ms）、`N03` `mergeMs`（46–73 ms）与 `PFA05-G02` `AGG_MERGE`（17–33 ms）。
- **Phase 2.6.2.4（铁路授权与路径投影索引）**：消除已量化的 $O(N^2)$ 铁路授权扫描（5,000 格 1,250 万次访问）与 `projectOntoSegmentsLocal` 90%–98% 窗口外遍历。

---

## Phase 2.6.2.3 路网准备、聚合与纵断面装配优化（2026-12-03 / 基于 `5c9446e6`）

### 1. 剖析发现与定点优化（零行为变化）

- **PGA01（`preparePreviewSession`）**：剖析确认 95%–100% 耗时集中在 `prep_05_resolve_node_elevations`（`NetworkNodeElevationResolver`）；优化前第二遍 `collectNaturalHeightsWithPinnedJunctions` 对全网所有边重跑 `samplePath` + `solveEdgeProfile`。现复用第一遍已采样 `segments` / 设计端点，并在两端点均已达成一致共识（`spread == 0`）且决议标高与第一遍完全一致、非立交节点时直接复用第一遍结果。
- **PGA02（聚合阶段独立计时）**：将 `RoadGenerationResult.assembleRailPassNanos` 拆分为纯铁路（`assembleRailPassNanos`）、路灯（`assembleLampPassNanos`）、隧道灯消毒（`assembleTunnelLightSanitizeNanos`）与清障用途表 scrub（`assembleClearanceScrubNanos`），不再混计。
- **PGA03（聚合零铁轨快路径与减分配）**：
  - `RoadRailConnectivityValidator.validate` 在无铁轨且无 `expectedRailRuns` 时直接返回，跳过全网 4 个 `HashSet<Long>` 构造与逐格支撑分类；
  - `RoadSurfacePlacementPass.clearIntrudingFill` 使用单层 `singlePavementY` + 仅对叠层列懒创建 `TreeSet` 替代每列分配 `TreeSet`，并在 `clearShaftColumn` 中复用 `BlockPos.Mutable` 消除约 20 万次临时 `BlockPos` 分配。
- **PGA04（纵断面装配）**：实测 `AGG_PROFILES` 在 `N01`/`N02`/`N03`/`G02` 上分别为 `0.60 / 2.72 / 3.23 / 2.51 ms`，已非主要瓶颈，未做侵入式改动。

### 2. 优化前后同环境实测对照（Headless 离线基准）

> **PFC04 口径说明**：下表为 Headless 离线基准（无 Minecraft World 渲染与区块 IO），用于衡量算法复杂度与确定性回归；离线加速倍数不可直接等同于真实客户端 FPS 提升。真实已初始化 Minecraft 服务端 14 项 GameTest 实测耗时另行记录。

| 场景 | 指标 | 2.6.2.2 (`5c9446e6`) | **2.6.2.3 优化后** | 相对 2.6.2.2 加速 | placements |
|------|------|---------------------:|-------------------:|------------------:|-----------:|
| **N01** (100 边) | previewP50 / prep / merge | 203.83 / 36.95 / 9.99 ms | **61.71 / 4.92 / 3.47 ms** | **3.3× / 7.5× / 2.9×** | 3003 → 3003 |
| **N02** (500 边) | previewP50 / prep / merge | 551.64 / 78.29 / 49.95 ms | **246.90 / 20.28 / 17.27 ms** | **2.2× / 3.9× / 2.9×** | 15003 → 15003 |
| **N03** (1000 边) | previewP50 / prep / merge | 1361.85 / 194.33 / 72.57 ms | **501.53 / 37.72 / 14.88 ms** | **2.7× / 5.2× / 4.9×** | 30003 → 30003 |
| **G01** (5×5) | previewP50 / prep / merge | 220.14 / 17.00 / 10.52 ms | **40.89 / 1.17 / 2.25 ms** | **5.4× / 14.5× / 4.7×** | 1301 → 1301 |
| **G02** (10×10) | previewP50 / prep / merge | 445.31 / 146.32 / 18.78 ms | **156.18 / 3.44 / 8.08 ms** | **2.9× / 42.5× / 2.3×** | 5756 → 5756 |
| **C04_SMOOTH** | previewP50 | 59.29 ms | **19.10 ms** | **3.1×** | 1676 → 1676 |
| **M03** (160m 隧道) | previewP50 | 134.23 ms | **57.54 ms** | **2.3×** | 6629 → 6629 |
| **F02** (120m 铁路) | previewP50 | 35.34 ms | **12.19 ms** | **2.9×** | 1247 → 1247 |
| **PFA05-N01 / G01** | maxTick / over8ms | 13.87 (1帧) / 9.16 (4帧) | **2.19 (0帧) / 5.29 (0帧)** | **全 0 帧超 8ms** | 严格一致 |
| **PFA05-G02** | maxTick / over8ms | 33.48 ms / 13 帧 | **7.53 ms / 0 帧** | **4.4×（0 帧超 8ms）** | 5756 → 5756 |
| **PFA05-F02** | maxTick / over8ms | 12.98 ms / 1 帧 | **5.12 ms / 0 帧** | **2.5×（0 帧超 8ms）** | 1247 → 1247 |
| **PFA05-M03** | maxTick / over8ms | 52.42 ms / 2 帧 | **27.86 ms / 1 帧** | **1.9×** | 6629 → 6629 |

### 3. PFC01–PFC03 正确性门禁补齐

- **PFC01**：新增 `GenerationResultDigest`，对放置坐标/材质、图层、同层材质优先级、清障用途、路面期望、隧道洞腔/衬砌及归属、嵌入式灯具、铁路运行线、路口铁轨授权、路灯与终态验收计数做规范化 SHA-256 摘要，差异时精确输出首批世界 `BlockPos`。
- **PFC02**：`RoadJunctionMarkingGenerator.MarkingSurfaceIndex.preferSurface` 引入确定性图层优先级（`ROAD > BIKE_LANE > SHOULDER > SIDEWALK > BRIDGE > MEDIAN`）及字典序 `minOwnerEdgeId` 并列裁决，并补齐斜交/人行道-路肩/自行车道-车行道/不同标高顺序交换单测。
- **PFC03**：补齐 `RoadStationingReadCache` 会话内复用与跨会话修改路宽/圆角/标高不残留旧缓存回归测试（`Phase2623CorrectnessAndDeterminismTest`）。

### 4. 下一阶段（Phase 2.6.2.4）明确目标

- 消除已量化的 $O(N^2)$ 铁路授权线性扫描（`TunnelFinalVoxelValidator.hasAuthorizedRailDesignForCavity` & `JunctionSeamReconciliationPass.isAuthorizedRailAt`，5,000 格 1,250 万次访问）与 `RoadMarkingGenerator.projectOntoSegmentsLocal` 的 90%–98% 窗口外遍历。

---

## Phase 2.6.2.4 — 铁路授权索引、路径投影索引与 PGC01–PGC04 回归（PHA01–PHA04）

> 基线提交：`5146b3e993163d07894d5d2c334a417ccb5589dd`；本阶段聚焦消除两处已量化的 $O(N^2)$ 复杂度热点，同时补齐铁路授权遗留边界与 PGC01–PGC04 正确性门禁。

### 1. 实施改动（PHA01–PHA03 & PGC01–PGC04）

- **PHA01（统一阶段级 `RailDesignIndex`）**：
  - 新增 `RailDesignIndex`（不可变阶段快照，按 `BlockPos.asLong` 与 `(x, z)` 柱建索引），缓存于 `RoadGenerationResult.railDesignIndex()`（底层设计列表或路口授权变更时自动失效重建，避免逐格重建）。
  - `RoadRailDesignAdjacency`、`RoadRailPlacementPass`、`RoadRailConnectivityValidator`、`TunnelFinalVoxelValidator.hasAuthorizedRailDesignForCavity` 与 `JunctionSeamReconciliationPass.isAuthorizedRailAt` 共用底层查询索引，但各自保留独立模块授权语义。
- **PHA02（铁路授权正确性收口）**：
  - 移除 `TunnelFinalVoxelValidator.hasAuthorizedRailDesignForCavity` 中 `railOwner.isBlank()` 自动放行漏洞；空来源边 ID 不再豁免有归属的隧道洞腔。
  - `RoadVoxelRasterizer` 写入 `authorizedJunctionRails` 时同步记录参与边集合（`authorizedJunctionRailParticipants`）；隧道洞腔与接缝校验均验证当前胜出放置记录仍为 `MARKING` 层铁轨（过滤过期路口授权）且参与边覆盖全部隧道所有者。
  - `Y±1` 偏移查找统一走 `RailDesignIndex.isAuthorizedBedRemap` 与 `isSharedEndpointJoin`，禁止跨道路 `Y±1` 借用道床或无关铁路静默豁免多所有者隧道期望。
- **PHA03（`PathProjectionIndex` 局部路径投影二分索引）**：
  - 在 `RoadMarkingGenerator` 新增一次性构建的 `PathProjectionIndex`（原始 `double[]` 预计算起止桩号、线段向量与长度），在 `generateLaneMarkings` 入口构建一次并贯穿整条边复用。
  - 通过下界二分查找直接定位 `[hint - window, hint + window]` 窗口起点，严格保持累计长度定义、边界包含规则、距离并列裁决、`NaN` hint 全范围回退及零长/空片段行为。
- **PGC01（节点标高快速求解回归）**：
  - `NetworkNodeElevationResolver` 快速路径补齐 `!isStackGradeSeparated()` 排除，并新增 `resolveDetailedReferenceTwoPass` 原始两遍对照入口，覆盖平坦、起伏、跨水、等高固定端点（`STRICT_MANUAL`）、AUTO/STACK 立交与短陡不可行边 7 类场景。
- **PGC02（多层铺装承重封口顺序无关化）**：
  - `RoadSurfacePlacementPass.clearIntrudingFill` 中记录本轮新封底板集合，使 `resolveElevatedDeckSupportMaterial` 仅从封口前已存在的 `BRIDGE` 承重层继承材质，在保留单层 `Integer` 索引与 `BlockPos.Mutable` 零回归的前提下，保证 2/3 层混合材质桥面完全不依赖列遍历顺序。
- **PGC03（`GenerationResultDigest` 补全与跨 SHA 导出）**：
  - 补齐 `surfaceOverlayAuthorizations`、`junctionPlazaParticipantEdges`、`expectedBridgeDeckSurfaces`、`openRoadClearanceTops`、`acceptedRoadLamps`、节点标高、失败边、权威纵断面与桥/分隔带验收指标，并提供 `writeToFile` 与 `diffCanonicalFiles` 跨 Git SHA 规范化文件比对入口（供 Phase 2.6.2.5 使用）。
- **PGC04（已知行为修正说明）**：
  - 保留 `RoadJunctionMarkingGenerator.MarkingSurfaceIndex` 的显式确定性图层优先级（`ROAD > BIKE_LANE > SHOULDER > SIDEWALK > BRIDGE > MEDIAN` + 字典序 `minOwnerEdgeId`），并新增真实生产路口生成顺序交换回归测试；该项作为已知确定性行为修正记录，供 Phase 2.6.2.5 跨版本比对时核对。

### 2. PHA04 微基准复测（Headless 离线基准）

> **口径区分**：以下为微基准（Micro-benchmark）复杂度收益，直接衡量索引构建、累计查询耗时、实际访问量与内存开销；**不可等同于完整道路生成管线的整体加速倍数**（在 `F02` / `C04_SMOOTH` 等真实管线中，路径投影本就仅占整体预览耗时的一小部分，端到端变化主要体现于长曲线铁路与大规模铁路隧道混合场景）。

#### 2.1 PFA03 铁路授权索引（100 / 500 / 1000 / 2500 / 5000 设计位置）

| 规模（设计轨格） | 索引构建耗时 | 估算内存 | 旧版扫描访问量 | **索引访问量（Tunnel / Seam）** | **累计查询耗时（Tunnel / Seam）** | 访问量降幅 |
|---:|---:|---:|---:|---:|---:|---:|
| 100 | 0.135 ms | ~12 KB | 5,050 | **100 / 100** | 0.33 / 0.11 ms | **50.5×** |
| 500 | 0.335 ms | ~62 KB | 125,250 | **500 / 500** | 0.71 / 0.28 ms | **250.5×** |
| 1,000 | 0.784 ms | ~125 KB | 500,500 | **1,000 / 1,000** | 0.42 / 0.22 ms | **500.5×** |
| 2,500 | 1.879 ms | ~312 KB | 3,126,250 | **2,500 / 2,500** | 1.21 / 0.60 ms | **1,250.5×** |
| 5,000 | 4.054 ms | ~625 KB | 12,502,500 | **5,000 / 5,000** | 3.62 / 1.57 ms | **2,500.5×** |

#### 2.2 PFA04 局部路径投影索引（100 / 500 / 1000 / 2500 / 5000 片段 + 拓扑变体 + 真实管线）

| 用例 | 片段数 | 查询数 | 索引构建耗时 | 估算内存 | 遍历片段数 | 窗口内命中比 | 累计查询耗时 |
|---|---:|---:|---:|---:|---:|---:|---:|
| `PFA04-LONG-100` | 100 | 100 | 0.014 ms | ~6 KB | 1,893 | **1.000** | 0.04 ms |
| `PFA04-LONG-500` | 500 | 500 | 0.238 ms | ~31 KB | 9,768 | **1.000** | 0.46 ms |
| `PFA04-LONG-1000` | 1,000 | 1,000 | 0.119 ms | ~62 KB | 19,608 | **1.000** | 0.88 ms |
| `PFA04-LONG-2500` | 2,500 | 2,500 | 0.304 ms | ~156 KB | 49,137 | **1.000** | 1.01 ms |
| `PFA04-LONG-5000` | 5,000 | 5,000 | 0.601 ms | ~312 KB | 98,395 | **1.000** | 2.67 ms |
| `PFA04-UTURN-300` | 300 | 300 | 0.041 ms | ~18 KB | 4,988 | **1.000** | 0.10 ms |
| `PFA04-LOOP-300` | 300 | 300 | 0.034 ms | ~18 KB | 5,028 | **1.000** | 0.07 ms |
| `PFA04-REVERSE-300` | 300 | 300 | 0.037 ms | ~18 KB | 5,810 | **1.000** | 0.08 ms |
| `PFA04-NONUNIT-300` | 300 | 300 | 0.044 ms | ~18 KB | 5,810 | **1.000** | 0.09 ms |
| `PFA04-REAL-F02`（真实管线） | — | 153 | 含于单边生成 | — | 4,160 | **1.000** | 0.06 ms |
| `PFA04-REAL-C04S`（真实管线） | — | 280 | 含于单边生成 | — | 7,773 | **1.000** | 0.12 ms |

- 全部合成用例均在基准内执行了线性参考实现 vs 索引实现结果等价性校验（误差 $\le 10^{-12}$），并在 `Phase2624IndexAndCorrectnessTest` 中补齐退化/零长/NaN/U 形/S 形/LOOP/STEP/SMOOTH/反向/非单位比例回归。

---

## Phase 2.6.2.5 — 全量性能、跨版本等价性与 Phase 2.6.2 最终收尾报告

> 验收基线：`51eeea0a71100f14a7cd0d2b0dacdb3416f15b26`（工作区 `dirty`，含 PHB01–PHB04 与 PGC01 最终补强）
> 运行环境：`Windows 11 10.0 (amd64)`，`Java 22.0.2 (HotSpot 64-Bit Server VM)`，`24 CPU cores`，`JVM Max Heap 16,344 MB`
> 采集时间：`2026-12-04T06:10:12Z`（输出文件：`build/road-benchmark-baseline.{txt,csv,json}`）

### 1. PHB01–PHB04 与 PGC01 收尾项

- **PHB01（铁路索引版本化生命周期与真不可变性）**：`RoadGenerationResult` 中的 `expectedRailRuns`、`expectedRailRunEdgeIds`、`authorizedJunctionRails`、`authorizedJunctionRailParticipants` 全部替换为 O(1) 版本追踪集合，任何同规模坐标/边 ID/路口授权替换、中间运行线修改、参与边集合内部修改及 `mergeFrom` 均自动递增 `railDesignVersion`；`railDesignIndex()` 仅凭 O(1) 版本号命中缓存（重复查询不重建），且 `RailDesignIndex.exactEntriesAt` / `columnEntriesAt` 返回 `List.copyOf` 不可变列表。
- **PHB02（胜出放置记录严格绑定路口铁轨授权）**：`recordPlacementOverride`、`recordPlacementByLayerPriority`、`clearPlacement` 及 `mergeFrom` 均将 `authorizedJunctionRails` 与参与边集合严格绑定到最终胜出记录（败选铁轨与被覆盖铁轨不再泄露参与边）；`JunctionBlocks` 显式保存 AUTO 立交解析出的 `resolvedElevatedRoadId`，供 `RoadGenerationResultAssembler.collectAtGradeParticipantEdgeIds` 与 `sharesSameGradeTopology` 精确隔离上下层参与边。
- **PHB03（路口物理邻接回退作用域过滤）**：专项测试复现了相邻（1 格）独立铁路路口在物理回退下产生虚假 `shapeDiscontinuities=1` 的问题；已在 `RoadRailDesignAdjacency.scopedJunctionFallbackNeighbors` 中对有参与边记录的路口授权铁轨过滤无关邻轨，回归后 `shapeDiscontinuities=0` 且保留合法道岔/装饰性交汇。
- **PHB04（摘要补齐与负向门禁）**：`GenerationResultDigest` 补齐 `SurfaceOverlayAuthorization.permittedSurfaceOwners()`、同坐标多条 `expectedBridgeDeckSurfaces` 声明、完整铁路诊断计数、`profileDistances` 与 `networkErrors`，新增方块数不变但授权变化的负向测试。
- **PGC01（最终补强）**：`NetworkNodeElevationResolver` 新增 `lastPass2FastPathHits()` 命中计数，补充平坦链式命中断言与完整 `EDITED` 手动纵断面（含 `EditedProfileGeometry.signature`）+ 起伏地形两遍对照测试。

### 2. 跨 Git SHA 规范化等价性验收（独立 Git worktree）

使用统一导出器 `CrossShaEquivalenceExporter` 在独立临时 worktree 上对 `1d1d8a7`（Phase 2.6.1）、`5c9446e`（单边+路口）、`5146b3e`（准备+聚合）与当前工作区运行 5 个固定场景，逐坐标比对全部 `placementRecords`、`placementLayers`、`placementMaterialPriorities`、`placementClearancePurposes`、`expectedTunnelCavity/Lining`、`streetlightBlocks`、节点标高与验收计数：

| 对比组合 | `N01` (3,003) | `G01` (1,301) | `C04_SMOOTH` (1,676) | `M03` (6,629) | `F02` (1,247) |
|---|---|---|---|---|---|
| `1d1d8a7` vs 当前 | **0 差异（EXACT SHA-256）** | **0 差异（EXACT SHA-256）** | **0 差异（EXACT SHA-256）** | **0 差异（EXACT SHA-256）** | **0 差异（EXACT SHA-256）** |
| `5c9446e` vs 当前 | **0 差异（EXACT SHA-256）** | **0 差异（EXACT SHA-256）** | **0 差异（EXACT SHA-256）** | **0 差异（EXACT SHA-256）** | **0 差异（EXACT SHA-256）** |
| `5146b3e` vs 当前 | **0 差异（EXACT SHA-256）** | **0 差异（EXACT SHA-256）** | **0 差异（EXACT SHA-256）** | **0 差异（EXACT SHA-256）** | **0 差异（EXACT SHA-256）** |

> 兼容口径说明：旧提交缺失 `authorizedJunctionRailParticipants` 等新增字段，因此跨 SHA 对比仅统计 4 个版本共有的落地与验收字段（不将旧版缺失字段默认为相等）；新增字段与已知行为修正（PGC04 确定性图层优先级、PGC02 承重底板顺序无关化、PHA02/PHB02/PHB03 非法铁路授权拒绝）由 `Phase2623` / `Phase2624` / `Phase2625` 专项回归测试独立把关。

### 3. 全量离线性能基准（含 N04 / N05 / G03）

> **Headless 离线基准**（合成桩世界，无 Minecraft 客户端渲染与区块 IO）；压力档 `N04` / `N05` / `G02` / `G03` 为 `n=1, w=1`（单次正式采样，不解读 P95）。

| 场景 | 规模 | 样本 (`n / w`) | `previewP50` | `prep` | `edgeGen` | `juncGen` | `merge` | `validate` | `placements` | `approxHeapDelta` |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `N01` | 100 边 | 5 / 1 | **58.98 ms** | 7.20 ms | 39.39 ms | 0.00 ms | 5.40 ms | 3.33 ms | 3,003 | 132 MB |
| `N02` | 500 边 | 5 / 1 | **231.37 ms** | 23.95 ms | 182.22 ms | 0.00 ms | 11.24 ms | 7.49 ms | 15,003 | 89 MB |
| `N03` | 1,000 边 | 3 / 1 | **541.61 ms** | 47.35 ms | 452.09 ms | 0.00 ms | 18.22 ms | 12.13 ms | 30,003 | 86 MB |
| `N04` | 2,500 边 | 1 / 1 | **3,043.65 ms** | 266.81 ms | 2,628.38 ms | 0.00 ms | 65.87 ms | 36.29 ms | 75,003 | 482 MB |
| `N05` | 5,000 边 | 1 / 1 | **22,172.87 ms** | 2,150.27 ms | 19,155.11 ms | 0.00 ms | 415.04 ms | 144.65 ms | 150,003 | 489 MB |
| `G01` | 5×5 (21 路口) | 3 / 1 | **95.46 ms** | 2.07 ms | 33.34 ms | 44.13 ms | 4.91 ms | 3.08 ms | 1,301 | 87 MB |
| `G02` | 10×10 (96 路口) | 1 / 1 | **287.88 ms** | 9.03 ms | 110.46 ms | 119.11 ms | 16.57 ms | 11.16 ms | 5,756 | 63 MB |
| `G03` | 20×20 (396 路口) | 1 / 1 | **1,068.30 ms** | 60.23 ms | 521.04 ms | 297.98 ms | 70.14 ms | 57.41 ms | 24,116 | 292 MB |
| `C04_SMOOTH` | 可变断面+铁路 | 5 / 1 | **41.88 ms** | 2.01 ms | 32.27 ms | 0.00 ms | 4.67 ms | 1.62 ms | 1,676 | 109 MB |
| `M03` | 160m 长隧道 | 3 / 1 | **118.61 ms** | 10.76 ms | 89.56 ms | 0.00 ms | 14.33 ms | 2.72 ms | 6,629 | 20 MB |
| `F02` | 120m 曲线铁路 | 3 / 1 | **26.67 ms** | 0.86 ms | 18.67 ms | 0.00 ms | 4.61 ms | 1.37 ms | 1,247 | 7 MB |

- **PFA03 / PFA04**：`N=5000` 铁路授权访问量 `12,502,500 → 5,000`（构建 `6.213 ms`，Tunnel 查询 `2.68 ms`，Seam 查询 `1.73 ms`）；`5000` 片段路径投影遍历量 `25,000,000 → 98,395`（命中比 `1.000`，构建 `0.790 ms`，查询 `2.11 ms`）。
- **PFA05 8 ms 分帧（离线模拟）**：`N01` (`0/21` 超预算，`max=5.21 ms`)、`G01` (`0/18` 超预算，`max=7.02 ms`)、`G02` (`3/57` 超预算，`max=16.66 ms`)、`M03` (`2/10` 超预算，`max=51.78 ms`)、`F02` (`1/8` 超预算，`max=9.91 ms`)。

### 4. Minecraft 1.21.10 已初始化环境实测（与离线基准严格区分）

> 在 Fabric GameTest 已初始化的 Minecraft 1.21.10 服务端内执行（真实 `Registries.BLOCK` / `BlockState` / `ServerWorld` 加载，采用确定性 `TerrainSampler`，**不含客户端主线程渲染与区块网络同步**；实机客户端交互与渲染留待 Phase 2.6.4 / 2.6.6）。

| 场景 | 描述 | 样本 (`n / w`) | `p50Ms` | `maxMs` | `placements` |
|---|---|---:|---:|---:|---:|
| `MC-NORMAL-80M` | 80m 普通道路 | 3 / 1 | **40.98 ms** | 41.37 ms | 891 |
| `MC-JUNCTION-4WAY` | 4 向复杂路口（人行道+圆角） | 3 / 1 | **139.23 ms** | 151.46 ms | 1,447 |
| `MC-TUNNEL-120M` | 120m 嵌入式灯光长隧道 | 3 / 1 | **124.48 ms** | 132.76 ms | 8,002 |
| `MC-RAILWAY-80M` | 80m 折线铁路（含轨枕） | 3 / 1 | **38.72 ms** | 132.10 ms | 1,177 |

### 5. 未解决风险与后续阶段交接（进入 Phase 2.6.3）

1. **极限规模 `N05`（5,000 边单链）超线性增长**：`N04 (2,500 边, 3.04s) → N05 (5,000 边, 22.17s)` 中 `edgeGen` 占 86%，需在 **Phase 2.6.3（缓存与局部增量失效）** 中消除未改动边的全量重算。
2. **长隧道单边阻塞（`M03` 单边 ~52 ms）**：单条 160m 长隧道仍超过 8 ms 单帧预算，留待 **Phase 2.6.4（异步预览与取消机制）** 移出主线程。
3. **真实客户端渲染与交互压测**：当前 U01 与 GameTest 均未包含客户端渲染与 Ghost 批量上传压测，留待 **Phase 2.6.4 / 2.6.6** 完成。

---

## 相关代码

- `RoadBenchmarkHarness` — N 套件及通用场景执行与分阶段统计
- `RoadBenchmarkScenarioCatalog` — G / C / M / F 扩展场景矩阵（PFA02）
- `RoadHotspotAndTickBenchmarks` — U01 交互压力、PFA03 铁路授权、PFA04 路径投影、PFA05 分帧预算实测
- `JunctionBenchmarkHarness` — J 套件执行
- `RoadBenchmarkBaselineRunner` — 离线采集并输出 TXT/CSV/JSON（`roadBenchmarkBaseline` Gradle 任务）
- `RoadNetworkPerformanceBenchmarkTest` / `RoadPhase261BenchmarkSuiteTest` / `JunctionRasterizationBenchmarkTest` — `@Tag("benchmark")` 套件（`benchmarkTest`，非默认 CI）
- `RoadBenchmarkHarnessTest` — 默认 CI 门禁单测（含 PFA01 不重算/口径校验）
- `RoadBenchmarkResult` / `RoadNetworkPreviewSession.StageTimings` — 结果与互斥阶段耗时字段定义
