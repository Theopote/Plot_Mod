# 桥梁测试与性能报告

2026-12-20 工作树。以本机 Gradle 输出与 XML 为准。当前工作树无 CI 运行链接。旧基线 [CI 49964436997](https://github.com/Theopote/Plot_Mod/actions/runs/49964436997) 不能代替本轮验证。其他阶段命令、失败和复测见 [开发记录](BRIDGE_DEVELOPMENT_STATUS.md)。

## 环境和复现

Windows 11 amd64，Intel64 Family 6 Model 183 Stepping 1，24 个逻辑处理器。Temurin 21.0.4+7 LTS，Gradle 9.9.4，Loom 1.15.5，Minecraft 1.21.10。项目根目录采用 JDK 21 的 gradlew.bat。开发机用本地 init 脚本将输出分离至 .gradle/bridge-r3/output 与 full-output，专项只编译桥梁测试，全量不使用该过滤器。隔离脚本与日志不纳入 Git。标准复现命令如下。

~~~powershell
.\gradlew.bat compileJava
.\gradlew.bat test --tests 'com.plot.plugin.bridge.*'
.\gradlew.bat test build runServerSmoke runGameTest --continue
.\gradlew.bat benchmarkTest --tests 'com.plot.plugin.bridge.BridgePerformanceTest'
git diff --check
~~~

| 场景 | 退出码 | 证据 |
|---|---:|---|
| R8 UI、打包、冒烟与服务端 | 0 | bridge-r8-ui.log，426 项单测、24 项 GameTest，PLOT_SERVER_SMOKE_PASS |
| R8 全量 | 1 | bridge-r8-full-retry.log，7991 通过、3 失败、2 跳过 |
| 归档 9c8a566ba 的三组回归 | 1 | bridge-r8-head-baseline.log，18 项中同样 3 项失败 |
| R9 只读比较 | 0 | bridge-r9-compare.log，429 通过 |
| R9 坡度与反向 | 0 | bridge-r9-grade.log，430 通过 |
| R9 全量（比较版） | 1 | bridge-r9-full.log，7997 通过、3 失败、2 跳过，24 项 GameTest 与冒烟通过 |
| R10 分带、斜向来源及打包 | 0 | bridge-r10-package.log，431 通过，assemble 成功 |
| R9 停用快照和超限保护 | 0 | bridge-r9-snapshot.log，432 通过 |
| R10 桥梁基准 | 0 | bridge-r10-bench.log，BridgePerformanceTest XML，1 通过 |

三项失败涉及 GoldenBuildingRegressionTest 的 B06 凹多边形、PowerLinePathSelectionAnalysisTest.classifiesClosedShapesAsAdoptable 和 PowerLinePathUtilsTest.acceptsOpenBezierAndRejectsClosedBezier。复现只排除了本轮桥梁工作树改动是这些失败的必要条件。仍需对应模块修复并重跑全量。

## 基准结果

固定几何，无随机数。Test worker 线程。每场景先热身 5 次。单次包含 prepare、模拟 Land、正式计划、隔离 Ghost 发布与 require。clear 单列，数值为微秒 p50/p95。分配为工作线程 p95 字节，堆为每次结束后采样的 JVM 已用堆最大值，包含同进程其他对象。探测为模拟 Land.probe 调用次数，布局为成功返回的 Layout.size，写入为最终唯一目标数，三者取最大值。

| 场景 | 次数 | 墙钟 µs | CPU µs | clear µs | 分配 B | 采样堆 B | 探测 | 布局 | 写入 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 36×7 平板 | 40 | 1691/2480 | 0/15625 | 79/164 | 363272 | 69083168 | 0 | 504 | 504 |
| 200×21 平板 | 30 | 12/25 | 0/0 | 2/3 | 2128 | 70131744 | 0 | 0 | 0 |
| 两段各 250 格、半径 60 的弯道 | 30 | 154/202 | 0/0 | 2/12 | 9272 | 70131744 | 0 | 0 | 0 |
| 500 格桁架 | 30 | 11/18 | 0/0 | 1/3 | 2128 | 71180320 | 0 | 0 | 0 |
| 30 种预设按 ID 切换 | 30 | 4574/13384 | 0/15625 | 95/190 | 3384680 | 136192032 | 3818 | 2372 | 3778 |

中间三个大场景均在地形采样前因 budget 拒绝。布局 0 表示未返回 Layout，不表示没有计算。模拟小桥施工、撤销和重做合计 20 轮，墙钟 p50/p95 为 9778/14113 微秒。CPU 采样粒度约 15.625 ms，0 不表示零 CPU 成本。基准与其他 Gradle 工作可能并发。未测客户端输入帧、网络、实际渲染、在途任务取消和连续内存峰值，不能据此放宽上限。
