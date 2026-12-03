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
| 2026-12-03 | `0db84fb8` (+Phase 2.6.1) | Phase 2.6.1 | 修正 `previewMs`/`edgeGenMs`/`junctionGenMs` 口径，扩展 G/C/M/F/U 与 PFA03–PFA05 实测基线，输出 TXT/CSV/JSON |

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

## 相关代码

- `RoadBenchmarkHarness` — N 套件及通用场景执行与分阶段统计
- `RoadBenchmarkScenarioCatalog` — G / C / M / F 扩展场景矩阵（PFA02）
- `RoadHotspotAndTickBenchmarks` — U01 交互压力、PFA03 铁路授权、PFA04 路径投影、PFA05 分帧预算实测
- `JunctionBenchmarkHarness` — J 套件执行
- `RoadBenchmarkBaselineRunner` — 离线采集并输出 TXT/CSV/JSON（`roadBenchmarkBaseline` Gradle 任务）
- `RoadNetworkPerformanceBenchmarkTest` / `RoadPhase261BenchmarkSuiteTest` / `JunctionRasterizationBenchmarkTest` — `@Tag("benchmark")` 套件（`benchmarkTest`，非默认 CI）
- `RoadBenchmarkHarnessTest` — 默认 CI 门禁单测（含 PFA01 不重算/口径校验）
- `RoadBenchmarkResult` / `RoadNetworkPreviewSession.StageTimings` — 结果与互斥阶段耗时字段定义
