# 桥梁测试与性能报告

2026-12-22 工作树。以本机 Gradle 输出与 XML 为准。当前工作树无 CI 运行链接。旧基线 [CI 49964436997](https://github.com/Theopote/Plot_Mod/actions/runs/49964436997) 不能代替本轮验证。其他阶段命令、失败和复测见 [开发记录](BRIDGE_DEVELOPMENT_STATUS.md)。

## R9-02 D906 桥梁异步分批保护（2026-12-26，97e5bc254 加工作树）

BridgeBuild 的施工、撤销和重做共享批次入口。每批检查历史代次与取消状态，限定当前批次的坐标及目标状态。读取原方块和地形证据后再次核对任务、世界及权限。停止状态只在新操作开始时复位。已发送写入仍保留回读与历史核对。

BridgeDispatchTest 使用真实 BlockPlacementScheduler 和内存方块记录。首个原方块读取期间取消，零发送且无历史。撤销首格读取期间世界失效，回放失败且不改现场，恢复后重试撤销与重做均成功。仅覆盖桥梁执行路径，未连接道路异步写入器，不开放接管。

bridge-r9-dispatch.log 专项 463 通过。bridge-r10-dispatch-full.log 全量 8158 通过、2 跳过、0 失败，构建、25 项 GameTest 和独立服务端冒烟通过，用时 7 分 12 秒。

## R9-02 D906 宿主施工预留（2026-12-26，97e5bc254 加工作树）

RoadReview 记录宿主历史代次。BridgeRoadWindow.check 使用单次独立凭据预留 CommandService，从重新读取计划到现场复查、写入核对及末次输入校验都在同一个同步窗口内。异常退出按凭据释放，历史重置后拒绝旧结果。未创建可回放历史记录，未提交世界写入。同步预留不覆盖后续异步施工，也不锁定其他进程或玩家。

真实命令服务测试覆盖重做分支保留、预留期间嵌套复查和归属提交拒绝、异常释放、代次过期拒读及重置后新任务预留不被旧任务释放。下一步仍需双侧实际执行时逐批校验和中断保护。

bridge-r9-reserve.log 专项 461 通过。bridge-r10-reserve-full.log 全量 8156 通过、2 跳过、0 失败，构建、25 项 GameTest 和独立服务端冒烟通过，用时 7 分 4 秒。

## R9-02 D906 复查输入绑定（2026-12-26，cd3cff9af 加工作树）

RoadReview 绑定正式桥梁计划实例、预览令牌、项目与道路快照实例、完整归属日志和比较结果。Partition 逐格比较边界分类、覆盖与其他重叠。复查前后分别检查服务可用性和输入一致性，现场读数重新采集。归属过期、竞争或存在重叠区段释放历史时不出具双方核对计数。生产接管仍关闭。

验证相邻区段接管后本桥摘要不变但绑定失效，重新加载同一日志保持一致。双向真实道路样例验证相同输入重新比较仍匹配，替换为同设计新计划即失效。未验证生产双侧提交锁和撤销重做过程。

bridge-r9-binding.log 专项 460 通过。bridge-r10-binding-full.log 全量 8155 通过、2 跳过、0 失败，构建、25 项 GameTest 和独立服务端冒烟通过，用时 7 分 59 秒。

## R9-02 D906 双方写入核对（2026-12-26，47b84d836 加工作树）

RoadSectionSnapshot 检查 BlockRecord.pos 与道路计划索引一致。BridgeRoadAudit 从道路全量快照和 BridgeBuild.writes 的施工输入重算模拟分工，检查共享路面的目标、原图层、接缝归属、双方写入交集和原始坐标覆盖。裁去板体和复查通过的清空位置单独核销。输出仅含计数，不创建命令。存在接缝缺列、台阶、竞争设计、暂扣或未解决冲突时不展示通过计数。

正反向斜交、外侧分带、纵坡验证计数。注入错位道路记录、目标或图层改变、缺失清空目标、末格阻塞均拒绝。仍未验证生产提交、撤销重做期间的双侧原子约束，未开放接管。

bridge-r9-audit-final.log 专项 460 通过。bridge-r10-audit-full.log 全量 8155 通过、2 跳过、0 失败，构建、25 项 GameTest 和独立服务端冒烟通过，用时 8 分 1 秒。

## R9-02 D906 保护区只读复查（2026-12-26，89f7208b8 加工作树）

复查前检查放置服务和命令事务，重新读取候选、覆盖统计、接缝和归属摘要。现场读取前后核对预览令牌、项目对象、道路快照和世界实例。只有所有保护写入都是当前空气目标且没有重复、暂扣、未解决边界或桥梁交集时才返回整组模拟省略坐标。原计划、保护记录和世界均不变。没有接入生产写入器，不能用复查结果授权施工或重做。

双向坡道各 112 个位置模拟全空气、末格占用、末格未知、路基仍重叠、读取前及读取期间失效。全空气时模拟省略 112，末格异常时整组保留。尚待客户端操作与正式写入时的逐次校验。

bridge-r9-recheck.log 专项 460 通过。bridge-r10-recheck-full.log 全量 8155 通过、2 跳过，0 失败，构建、25 项 GameTest 和独立服务端冒烟通过，用时 6 分 33 秒。

## R9-02 D906 清空位置占用检查（2026-12-26，a09cbbf0d 加工作树）

显式比较时只读检查保护区内的空气目标。检查边界、已加载区块和放置可达性，液体和方块实体按占用处理，读取异常归未知。超过 4096 个目标时整组未知且不读取世界。界面显示比较时计数及按 XYZ 排序的首个占用或未知坐标，世界实例变化使结果失效。保留全部保护记录，不授权清空、接管或写入。

双向坡道样例用模拟读数验证 110 空气、1 占用、1 未知和全空气场景。4097 个目标验证零读取。尚需真实客户端验证已加载和卸载区块、现场变化及跨世界切换。施工前仍需独立校验，不能复用比较时读数。

新增 D906 服务端 GameTest 在同一坐标依次读取空气、石头、水、箱子、空气，验证方块状态和方块实体未被读取改变，低于世界底部返回未知。未覆盖真实客户端权限、卸载区块和施工前复查。

bridge-r9-survey.log 专项 460 通过。bridge-r10-survey-full.log 首轮在主代码编译后新增读取方法导致 GameTest 编译失败。89f7208b8 加工作树重新构建，bridge-r10-survey-final.log 全量 8155 通过、2 跳过，0 失败。构建、25 项 GameTest 和独立服务端冒烟通过，用时 7 分 18 秒。

## R9-02 D906 坡道路基逐格核验（2026-12-26，a09cbbf0d 加工作树）

完整网络结果的边键与单边道路必须一致。纵断面复制会清空可选的几何 edgeId，非空且冲突时拒绝。只在单边与合并计划的路基目标、图层、正上方同源预期路面均一致，且桥板恰在已匹配的共用桥面下一格时，从道路候选移出路基并保留原记录。未改动通用道路生成器。双向坡道的单边合并样例各排除 24 个路基重复，仍有 84 个行车净空和 28 个边坡开挖。完整网络预览另验来源标记，不把固定样例数量外推到任意预览。缺失图层、缺失上方路面、隧道衬砌、多边网络和旧读取器均不排除对应路基。

初测混用两次生成的数据被来源校验拒绝，修正合并样例和测试辅助类编译范围后发现可选 edgeId 为空，排除数为零。最终保留普通道路生成行为，以完整网络边键和正上方预期路面复核。专项需包含 com/plot/plugin/road/BridgePreviewFixture.java。bridge-r9-edge-snapshot.log 459 项通过，bridge-r10-edge-full.log 全量 8154 通过、2 跳过、0 失败，构建、24 项 GameTest 和独立服务端冒烟通过，用时 7 分 22 秒。

## R9-02 D906 斜交端部板体（2026-12-22，62e8f729a 加工作树）

双向斜交各保留 12 格端外共用道路表面，只从桥梁候选裁去其下紧邻的 12 格板体。暂扣、重复、未解决和保护区冲突均为零。裁剪记录不可变，合并道路、桥梁、裁剪记录后覆盖原始 XYZ 并集。注入端面清空或下层异源预期路面时对应板体仍暂扣。未修改任一正式计划或世界。坡段每向 24 个路基重叠及 112 个清空仍阻断。

bridge-r9-clip-guards.log 桥梁专项 459 通过。bridge-r10-clip-full.log 全量 8154 通过、2 跳过、0 失败，构建、24 项 GameTest 和独立服务端冒烟通过，耗时 6 分 30 秒。

## R9-02 D906 保护空间清空用途（2026-12-22）

RoadSectionSnapshot 复制最终 placementClearancePurposes。候选按实际 AIR 目标汇总用途，旧读取器缺失用途时归为未知。双向坡道各有 112 个 TUNNEL 层空气目标，其中 84 个为行车净空，28 个为边坡开挖。另有 24 个路基重叠，斜线样例有 12 个片段外板体。所有冲突保留。用途不证明边归属，下一步核对单边与聚合计划、排除其他边和隧道保护，再验证板体边界与双侧正式计划。

bridge-r9-purpose.log 首轮误将 112 个空气目标全计为行车净空，1 项失败。改为核对生成器最终用途和只读计数后，bridge-r9-purpose-check.log 459 项全部通过。中英文各 529 个桥梁词条。bridge-r10-purpose-full.log 全量 8154 通过，2 跳过，0 失败，构建、24 项 GameTest 和独立服务端冒烟通过，用时 5 分 50 秒。

## 2026-12-22 宿主历史回放

JDK 21，bridge-r9-history-guards.log 桥梁 459 项通过，含归属 10 项。bridge-r10-history-full.log 全量 8154 通过、2 跳过、0 失败，构建、服务端冒烟和 24 项 GameTest 通过。未验证生产接管。

## 2026-12-22 设计归属事务

bridge-r10-ownership-full.log 退出 0，耗时 4 分 20 秒。XML 共 8152 项，8150 通过、2 跳过、0 失败、0 错误，包含全部六个归属事务测试。构建、24 项必需 GameTest 和独立服务端冒烟通过。

bf204f39c 加工作树。bridge-r9-ownership.log 453 项通过，bridge-r9-ownership-guards.log 455 项通过。BridgeOwnershipTest 六项在临时目录运行，覆盖竞争、端点相接、释放后重载、旧日志提交、保存失败、快照替换、文件锁竞争、项目切换、同会话编辑、损坏与丢失、同边版本不兼容。故障注入点在暂存文件同步后、原子替换前。未模拟真实进程断电，未验证双方生产写入、宿主 History 或客户端确认。

## 2026-12-22 双侧只读候选

bridge-r10-candidate-full.log 退出 0，耗时 5 分 26 秒。XML 共 8146 项，8144 通过、2 跳过、0 失败、0 错误。构建、24 项 GameTest 和独立服务端冒烟通过。

基线 b8542ec29 加工作树。bridge-r9-candidate.log 和 bridge-r9-candidate-diagnose.log 各 1 通过、1 失败，定位斜交桥面下 12 个 DECK_BODY 越界。暂扣后 bridge-r9-candidate-hold.log 仍有 1 项失败，预期 24 个保护区写入，实测 136。bridge-r9-candidate-space.log 两项通过，确认另有 112 个空气写入。bridge-r9-candidate-final.log 和 bridge-r9-candidate-detail.log 均为 449 通过、0 失败、0 跳过。

- 斜交样例每方向区段外 12 格原路面保留，12 个越界板体进入暂扣集合。按世界坐标核对道路候选、桥梁候选与暂扣集合的并集，没有遗漏原计划的坐标。
- 坡段每方向 24 个 SUBGRADE 粗泥土写入与桥体重复，另有 112 个 TUNNEL 空气目标。两类均保留在道路候选和保护区报告，未执行清空。
- 注入标线覆盖、异源路面、桥下清空及读取过程中内容变化。保留冲突与不可变快照，不一致时拒绝比较。尚未验证跨插件持久化、原子提交和撤销恢复。

## 2026-12-21 斜交外缘与区段端部

bridge-r10-boundary-full.log 退出 0，耗时 4 分 14 秒。XML 共 8145 项，8143 通过、2 跳过、0 失败、0 错误。构建、24 项 GameTest 和独立服务端冒烟通过。

47600ab0a 加工作树。bridge-r9-partition.log 447 项通过，bridge-r9-boundary.log 448 项通过。真实生成器双向斜交样例分别有 464 个桥面格，其中 413 个区段内共用、12 个端外共用、39 个区段内额外桥面。按每个方块中心的整数投影独立断言。坡道另有 24 个非桥面重叠写入。异高、空气目标、跨读取证据不一致和只读保护有独立测试。通过表示预检结果符合期望，双方生产接管尚未验证。

## 2026-12-21 从道路预期路面反查桥面

全量 bridge-r10-reverse-full.log 退出 0，耗时 5 分 25 秒。XML 合计 8144 项，8142 通过、2 跳过、0 失败、0 错误。构建、24 项必需 GameTest 和服务端冒烟通过。

d796875d4 加工作树。bridge-r9-reverse.log 两项真实生成器测试通过，以独立整数投影计算期望集合。斜交正反向各 413 个区段内路面格、组合断面各 768 格、坡道各 384 格均被桥面覆盖。此前发现的 39 格为桥面无对应道路的差异。桥面与道路双向比较采用不同的查询范围。bridge-r9-reverse-all.log 桥梁专项 447 项通过，包含半开区间两端、精确高程、折线等距冲突和同几何快照替换。

## 2026-12-21 双向纵坡、组合分带和斜交

在 bd25278c2 加工作树上，BridgeRoadGenerationTest 使用 80 格道路的里程 16–64。bridge-r9-sections.log 和 bridge-r9-station-grid.log 各两项通过，用于定位差异。补齐逐格断言后 bridge-r9-station-final.log 共 444 项通过。全量 bridge-r10-station-full.log 退出 0，耗时 6 分 54 秒。XML 共 8141 项，8139 通过、2 跳过、0 失败、0 错误。构建、24 个必需 GameTest 和独立服务端冒烟通过。

| 双向样例 | 每方向结果 |
|---|---|
| 人行道、非机动车道、路肩与车道 | 768 格桥面全部匹配，32 列接缝无缺列 |
| 每 16 格升高 1 格 | 384 格桥面全部匹配，修复前反向有 24 格错位。桥下仍有 24 个道路写入，禁止据此接管 |
| 48×64 斜交 | 425 个写入重叠，39 个未匹配桥面格。12 列端部接缝无缺列。测试对照道路期望逐格验证报告及首个缺口，不认定两计划等价 |

## 2026-12-21 真实道路生成器与桥梁计划

此前全量 bridge-r10-generator-full.log 用时 6 分 19 秒，退出 0。XML 8140 项，8138 通过、2 跳过、0 失败、0 错误。含 BridgeRoadGenerationTest，构建、24 项必需 GameTest 和服务端冒烟通过。此前 bridge-r10-review-full.log 为 8137 通过、2 跳过，尚未包括真实生成器用例。

BridgeRoadGenerationTest 采用单位投影、FlatTerrainSampler(64)、64 格道路，无标线或外侧分带。比较 16–48 格的内部桥面。bridge-r9-generator.log 初测 256 格被误判为其他来源。修复边 ID 后 bridge-r9-generator-edge.log 和 bridge-r9-generator-forward.log 各剩 32 格不符。8 格宽道路实际横排为 -3 至 4，原桥面为 -4 至 3。按内部横排校准后 bridge-r9-generator-grid.log 443 项通过。bridge-r9-generator-axes.log 通过 8 个组合，bridge-r9-generator-final.log 共 443 项通过。未执行世界写入。

## 2026-12-21 折线端部与快照失效

基线 05c488499 加工作树。bridge-r9-folded.log 首次 440 通过、1 失败。七格宽直角折线期望两端合计 14 列，半格吸附缺失导致仅 12 列。修复后 bridge-r9-folded-grid.log 441 通过。bridge-r9-review.log 442 通过。新增夹具覆盖标线下的点缀、同列两层人行道、异源障碍和相同几何的快照替换。未运行真实客户端，夹具不证明生产接管。

## 2026-12-21 道路材质、斜交和分层比较

基线 df3b9cc94 加本地工作树。三个专项依次为 bridge-r9-palette.log 438 项、bridge-r9-oblique.log 439 项、bridge-r9-targets.log 440 项，均无失败、无跳过。

- resolvedRoadPalette 从道路解析断面取主材质，核验分带、写入、来源摘要、重载及显式同步。
- diagonalGrade 使用独立 3:4 投影检查正反向斜交桥面标高。diagonalSeam 在 100×100 格内枚举外接列进行集合对照。
- expectedPavement 在道路生成结果夹具中设置标线覆盖、缺失写入、材质不同、其他道路四种情形。桥面材质差异 1、道路目标差异 2、图层差异 2、实际重叠写入 3。没有执行接管。
- 首轮全量 bridge-r10-oblique-full.log 退出 0，用时 6 分 19 秒。8134 通过、2 跳过，24 个 GameTest、服务端冒烟和构建通过。该轮编译不含后加的分层比较。
- 最新 bridge-r10-targets-full.log 退出 0，用时 6 分 21 秒。XML 共 8137 项，8135 通过、2 跳过、0 失败、0 错误，含 BridgeRoadImportTest 全部 14 项。24 个 GameTest、服务端冒烟与构建通过。中英文桥梁键各 509 个且集合相同。33 个本地文档链接有效。

## 2026-12-21 分段坡与全仓库回归

- 6b365c336 加本地变更。bridge-r9-hills.log 435 项通过，bridge-r9-hills-limits.log 436 项通过。新增峰谷样例导入里程 4–36，按两个朝向逐格核对重载后的正式计划。两格间隔和 32 次升降均拒绝。
- bridge-r10-hills-full.log 退出 1，8127 通过、4 失败、2 跳过。服务端冒烟与 24 个 GameTest 通过。PlotLangParityTest 检出 129 个英文键缺失，涉及道路、图案和建筑。补译并按中文核对格式占位符。
- bridge-r10-seam-diag.log 与 bridge-r10-seam-stations.log 均为 31 通过、3 失败。Phase243LoopSeamInvariantTest 的 gen09 在周长 40、移动 5 格时将旧里程 40 的四车道与新里程 35 的单车道比较。闭环横断面以 [0,L) 为准，比较时将精确终点归零。ls07、gen06 在平滑插值将继承的路灯间隔固化时未拒绝，现已加保护。临时诊断输出已移除。
- bridge-r10-seam-repair.log 定向 34 项通过。随后为 gen09 增加 5 个位置的撤销、重做后重载断面对照。

- bridge-r10-hills-recheck.log 全量复验成功，用时 7 分 37 秒。XML 合计 8133 项，8131 通过、2 跳过、0 失败、0 错误。Phase243LoopSeamInvariantTest 27 项通过，构建、24 项 GameTest 与服务端冒烟通过。未运行当前远程 CI 或客户端验收。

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

三项失败涉及 GoldenBuildingRegressionTest 的 B06 凹多边形、PowerLinePathSelectionAnalysisTest.classifiesClosedShapesAsAdoptable 和 PowerLinePathUtilsTest.acceptsOpenBezierAndRejectsClosedBezier。复现只排除了本轮桥梁工作树改动是这些失败的必要条件。后续并行提交 a4f336ff5 更新建筑期望，c1981db5f 修正闭合曲线至少三个锚点的测试输入。本轮新增独立 B06 逐格断言。94e8876f8 修正凹口檐线向两翼的错误延伸后，两翼 Y=72 在 z=4–7、x=0–3 或 8–11 共增加 32 格，屋顶为 128×2+32=288 格。建筑与电力线定向复验通过。

## 续测（通过/失败/跳过）

079a64b56 加本地工作树执行 test build runServerSmoke runGameTest --continue，bridge-r10-recheck.log 退出 0，用时 6 分 14 秒。全量 XML 共 8118 项，8116 通过，0 失败，0 错误。跳过的两项位于 GoldenBuildingSnapshotGeneratorTest 和 PowerLineGoldenMetricsSnapshotTest。24 项必需 GameTest、独立服务端冒烟和打包通过。此前三项失败已关闭。本次不含交互客户端和远程 CI。

- R10 修复前全量 8000/3/2，bridge-r10-final-full.log
- R10 建筑及电力线语义 25/0/0，bridge-r10-semantics.log
- R10 含建筑 golden 37/0/0，bridge-r10-contracts.log
- R9 折线裁切 433/0/0，bridge-r9-polyline.log
- R9 接缝预检 434/0/0，bridge-r9-seams.log
- R10 基准复测 1/0/0，bridge-r10-bench-recheck.log

复测 wall 微秒 p50/p95 为 slab36 2904/6291、wide200 14/35、bend500 185/3147、truss500 14/44、styles30 18918/182157、History20 35239/106154。三个大场景均在预算检查处拒绝，未执行世界写入。

## 初次基准结果

固定几何，无随机数。Test worker 线程。每场景先热身 5 次。单次包含 prepare、模拟 Land、正式计划、隔离 Ghost 发布与 require。clear 单列，数值为微秒 p50/p95。分配为工作线程 p95 字节，堆为每次结束后采样的 JVM 已用堆最大值，包含同进程其他对象。探测为模拟 Land.probe 调用次数，布局为成功返回的 Layout.size，写入为最终唯一目标数，三者取最大值。

| 场景 | 次数 | 墙钟 µs | CPU µs | clear µs | 分配 B | 采样堆 B | 探测 | 布局 | 写入 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 36×7 平板 | 40 | 1691/2480 | 0/15625 | 79/164 | 363272 | 69083168 | 0 | 504 | 504 |
| 200×21 平板 | 30 | 12/25 | 0/0 | 2/3 | 2128 | 70131744 | 0 | 0 | 0 |
| 两段各 250 格、半径 60 的弯道 | 30 | 154/202 | 0/0 | 2/12 | 9272 | 70131744 | 0 | 0 | 0 |
| 500 格桁架 | 30 | 11/18 | 0/0 | 1/3 | 2128 | 71180320 | 0 | 0 | 0 |
| 30 种预设按 ID 切换 | 30 | 4574/13384 | 0/15625 | 95/190 | 3384680 | 136192032 | 3818 | 2372 | 3778 |

中间三个大场景均在地形采样前因 budget 拒绝。布局 0 表示未返回 Layout，不表示没有计算。模拟小桥施工、撤销和重做合计 20 轮，墙钟 p50/p95 为 9778/14113 微秒。CPU 采样粒度约 15.625 ms，0 不表示零 CPU 成本。基准与其他 Gradle 工作可能并发。未测客户端输入帧、网络、实际渲染、在途任务取消和连续内存峰值，不能据此放宽上限。
