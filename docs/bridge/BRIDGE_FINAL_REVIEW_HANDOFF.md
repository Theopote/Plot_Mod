# 综合代码审查交接

**审查结论待定，禁止发布或解冻。** 先读 [验收记录](BRIDGE_FINAL_ACCEPTANCE.md)、[测试与性能](BRIDGE_TEST_AND_BENCHMARK_REPORT.md) 和 [开发进度](BRIDGE_DEVELOPMENT_STATUS.md)。功能合同以 [开发总纲](Plot_Bridge_Designer_Complete_Development_v2.0.md) 为准。架构和代码入口见 [实现架构](BRIDGE_ARCHITECTURE_AS_BUILT.md)。

## 审查范围

- 开发基线 630b08ff0c71ec53e0b9b9b5d7818dafb8690e54。复测 HEAD 为 97e5bc254cd72671eac7845cdac083705dae8cf2，另有未提交的代码、资源、测试和文档。没有最终发布 SHA。远程只看 HEAD 会漏掉后续改动。
- 从开发基线到本轮工作树，限定桥梁生产、测试、GameTest 三个 Java 包的已跟踪 diff 为 76 个文件，9204 行新增，402 行删除。新增未跟踪的 BridgeRoadWindow.java 和 BridgeDispatchTest.java、宿主接口、道路插件、语言文件及文档另计。其他开发者的并行提交不应归入桥梁变更。
- 新增道路读取端 [RoadSectionView](../../src/main/java/com/plot/api/world/RoadSectionView.java) 和 [RoadSectionSnapshot](../../src/main/java/com/plot/plugin/road/RoadSectionSnapshot.java)。测试入口为 [BridgeRoadImportTest](../../src/test/java/com/plot/plugin/bridge/BridgeRoadImportTest.java)、[BridgePerformanceTest](../../src/test/java/com/plot/plugin/bridge/BridgePerformanceTest.java) 与 [BridgeUnderwaterGameTest](../../src/gametest/java/com/plot/plugin/bridge/BridgeUnderwaterGameTest.java)。

## 重点复核

| 风险 | 事实和审查重点 | 判定 |
|---|---|---|
| P0 世界挖方 | 从 AIR 角色经证据、轮廓、WriteLedger、重放与 recovery 追到生产入口。确认测试专用路径没有可达的生产旁路。核对真实更新与客户端延迟。 | 保持冻结 |
| P0 道路重复施工 | 来源标记应跨复制、编辑、预设、恢复与序列化保留。核对生成面板、BridgeRuntime.build、BridgePlacementPlan.isEligibleForConstruction 与 BridgeBuild.startOwned。只读比较未覆盖道路专属的相邻空间，禁止用零重叠解锁。 | 保持冻结 |
| P0 世界身份及恢复 | 变更项目、维度、连接或投影后旧任务必须拒绝。对外部替换、部分成功、未确认写入、存储失败和重放冲突逐项注入故障。 | 待客户端 |
| P1 桥型与承托 | 从 [目录](BRIDGE_PRESET_CATALOG.md) 抽取不同桥族比对每一格目标与角色。特别关注塔索顺序、曲线左右反转、轨道邻接和灯下支撑。 | 模拟与同步服务端有证据 |
| P1 道路来源 | 检查切换时捕获顺序、实际道路侧文件、楼层/投影、道路样本方向、分带偏移、失效时机和 32768 条上限。核对无法等价表达的弯道、复合坡与变宽断面不会被误当成准确导入。 | 仅支持受限只读流程 |
| P1 其他插件 | 全量建筑凹多边形、电力线闭合路径三项失败在旧提交复现。复核 a4f336ff5 与 c1981db5f，并保留 B06 全部 288 格屋顶坐标的独立语义断言。 | 定向复验通过 |
| P2 性能和界面 | 测真实窄窗、输入延迟、30 次切换、禁用与恢复、取消、UI 切换内存及组卡片布局。基准数据仅代表本机测试线程。 | 未签收 |

## 2026-12-21 增量审查

以 6b365c336 加工作树复核 BridgeRoadImport.checked。重点检查等坡匹配优先、分段坡控制点量化、反向坡和同步后的逐格核验。BridgeRoadImportTest 补充峰谷与超限拒绝。跨插件语言回归发现 129 个现有中文键缺少英文翻译，补齐道路、图案和建筑资源，未改断言。上文统计为上一轮快照。

道路宿主修复涉及 RoadNetworkManager.loopSeamMigratePhysicallySound 与 RoadStationDataTransforms.rotateSmoothVariableCrossSections。前者仅在横断面比较时规范化闭环精确终点，后者阻止合成关键帧固定继承的路灯间隔。请复核 STEP 断点左右极限、SMOOTH 原关键帧和默认配置变化。未改道路写入器。

### df3b9cc94 后的只读道路协作

审查 RoadSectionSnapshot.bands 和 copy 的材质与来源字段、BridgeStore 的旧版空字段兼容、BridgeRoadSeams 的斜交外列及 BridgeRoadImport.compare 的比较范围。预期路面可以存在而没有对应写入，标线覆盖可能改变图层和目标。只读预检不授予接管。用 BridgeRoadImportTest 的 resolvedRoadPalette、diagonalGrade、diagonalSeam、expectedPavement 四个用例定位。

### 05c488499 后增量

重点检查 RoadReview.matches 对道路快照与项目对象的引用比较。道路插件同次导出持续返回同一实例，重新捕获即废弃旧比较。BridgeRoadSeams.endFrame 只统计未改线、远离转点的折线端部，注意单端覆盖和奇数宽吸附。点缀与抬高列由预期路面识别，不能证明最终写入安全。未变更世界写入和 History。

BridgeRoadGenerationTest 以真实 RoadGenerator 和平坦模拟地形检查两种宽度、两轴及反向。复核路面提供者为边 ID、异源排除以及 RoadSectionSnapshot.alignRaster 的连续性条件。源中心线与桥面栅格中心分开保存，不能将该校准用于修改原道路。该测试未经过 UI 选边或真实世界写入。

### bd25278c2 后的纵坡与斜交复测

复核 RoadSectionSnapshot.alignRaster 的反向采样索引与全排一致性，以及 BridgeRoadImport.Comparison.firstGap。真实道路生成器的斜交样例仍有 39 个桥面格未匹配。不可依据单独的接缝统计判断已能接管。RoadPersistenceManager.saveNetworkFile 和 BridgeStore.save 是分离保存入口，现有单文件写入机制不能保证跨插件事务。

### d796875d4 后的反向核验

RoadSectionView.Reader.surfaces 与 RoadSectionSnapshot.surfaces 提供只读坐标。复核 BridgeRoadImport.inSlice 的近等距判断、半开端部、同列异高与同源筛选。测试通过单独的整数投影公式核对反向结果。道路生产入口 RoadPreviewManager 将记录交给 GenerateRoadCommand，现有比较报告未参与命令、重做或写入调度。双侧事务及持久化恢复仍待开发。

### 47600ab0a 后的区段分区

核对 BridgeRoadImport.partition 的同源证据一致性、区间两端归属和异高重叠。BridgeRoadGenerationTest 逐格对照独立整数投影。BridgeRoadImportTest.partitionSeparatesHeightConflictAndRejectsInconsistentEdgeEvidence 注入异高与来源矛盾。不得把 12 个端外共用格计入桥梁可覆盖范围。当前仅输出预检，未写入世界或改动 History。

### b8542ec29 上的候选分配

检查 BridgeRoadCandidates.derive 是否保留不可证明归属的写入及原始材料。特别检查 END_SHARED 下方 12 格板体、TUNNEL 层空气目标和非所选道路。候选映射不供施工使用，禁止将计数归零作为授权。BridgeRoadGenerationTest 和 candidatesPreserveOverlaysAndForeignClearsAndRefuseChangedEvidence 覆盖真实样例和故障注入。

### bf204f39c 上的归属日志

复核 BridgeOwnership 的作用域、半开区间冲突、同边不同版本、损坏文件、文件锁和提交前复查。BridgeOwnershipTest 在临时目录触发提交与故障。生产仅在比较时读取，界面状态为上次比较快照，不能用作提交凭证。未解决的问题包括既有项目文件与归属日志之间的并发窗口、旧版本重关联、丢失全部记录和宿主撤销重做。提交后尚无世界写入权限。

### R9-02 D906 桥梁异步分批保护（2026-12-26，97e5bc254 加工作树）

BridgeBuild 的施工、撤销和重做共享批次入口。每批检查历史代次与取消状态，限定当前批次的坐标及目标状态。读取原方块和地形证据后再次核对任务、世界及权限。停止状态只在新操作开始时复位。已发送写入仍保留回读与历史核对。

BridgeDispatchTest 使用真实 BlockPlacementScheduler 和内存方块记录。首个原方块读取期间取消，零发送且无历史。撤销首格读取期间世界失效，回放失败且不改现场，恢复后重试撤销与重做均成功。仅覆盖桥梁执行路径，未连接道路异步写入器，不开放接管。

### R9-02 D906 宿主施工预留（2026-12-26，97e5bc254 加工作树）

RoadReview 记录宿主历史代次。BridgeRoadWindow.check 使用单次独立凭据预留 CommandService，从重新读取计划到现场复查、写入核对及末次输入校验都在同一个同步窗口内。异常退出按凭据释放，历史重置后拒绝旧结果。未创建可回放历史记录，未提交世界写入。同步预留不覆盖后续异步施工，也不锁定其他进程或玩家。

真实命令服务测试覆盖重做分支保留、预留期间嵌套复查和归属提交拒绝、异常释放、代次过期拒读及重置后新任务预留不被旧任务释放。下一步仍需双侧实际执行时逐批校验和中断保护。

### R9-02 D906 复查输入绑定（2026-12-26，cd3cff9af 加工作树）

RoadReview 绑定正式桥梁计划实例、预览令牌、项目与道路快照实例、完整归属日志和比较结果。Partition 逐格比较边界分类、覆盖与其他重叠。复查前后分别检查服务可用性和输入一致性，现场读数重新采集。归属过期、竞争或存在重叠区段释放历史时不出具双方核对计数。生产接管仍关闭。

验证相邻区段接管后本桥摘要不变但绑定失效，重新加载同一日志保持一致。双向真实道路样例验证相同输入重新比较仍匹配，替换为同设计新计划即失效。未验证生产双侧提交锁和撤销重做过程。

### R9-02 D906 双方写入核对（2026-12-26，47b84d836 加工作树）

RoadSectionSnapshot 检查 BlockRecord.pos 与道路计划索引一致。BridgeRoadAudit 从道路全量快照和 BridgeBuild.writes 的施工输入重算模拟分工，检查共享路面的目标、原图层、接缝归属、双方写入交集和原始坐标覆盖。裁去板体和复查通过的清空位置单独核销。输出仅含计数，不创建命令。存在接缝缺列、台阶、竞争设计、暂扣或未解决冲突时不展示通过计数。

正反向斜交、外侧分带、纵坡验证计数。注入错位道路记录、目标或图层改变、缺失清空目标、末格阻塞均拒绝。仍未验证生产提交、撤销重做期间的双侧原子约束，未开放接管。

### R9-02 D906 保护区只读复查（2026-12-26，89f7208b8 加工作树）

复查前检查放置服务和命令事务，重新读取候选、覆盖统计、接缝和归属摘要。现场读取前后核对预览令牌、项目对象、道路快照和世界实例。只有所有保护写入都是当前空气目标且没有重复、暂扣、未解决边界或桥梁交集时才返回整组模拟省略坐标。原计划、保护记录和世界均不变。没有接入生产写入器，不能用复查结果授权施工或重做。

双向坡道各 112 个位置模拟全空气、末格占用、末格未知、路基仍重叠、读取前及读取期间失效。全空气时模拟省略 112，末格异常时整组保留。尚待客户端操作与正式写入时的逐次校验。

### R9-02 D906 清空位置占用检查（2026-12-26，a09cbbf0d 加工作树）

显式比较时只读检查保护区内的空气目标。检查边界、已加载区块和放置可达性，液体和方块实体按占用处理，读取异常归未知。超过 4096 个目标时整组未知且不读取世界。界面显示比较时计数及按 XYZ 排序的首个占用或未知坐标，世界实例变化使结果失效。保留全部保护记录，不授权清空、接管或写入。

双向坡道样例用模拟读数验证 110 空气、1 占用、1 未知和全空气场景。4097 个目标验证零读取。新增 D906 服务端 GameTest 在同一坐标依次读取空气、石头、水、箱子、空气，验证方块状态和方块实体未被读取改变，低于世界底部返回未知。未覆盖真实客户端权限、卸载区块和施工前复查。尚需真实客户端验证已加载和卸载区块、现场变化及跨世界切换。施工前仍需独立校验，不能复用比较时读数。

### R9-02 D906 坡道路基逐格核验（2026-12-26，a09cbbf0d 加工作树）

完整网络结果的边键与单边道路必须一致。纵断面复制会清空可选的几何 edgeId，非空且冲突时拒绝。只在单边与合并计划的路基目标、图层、正上方同源预期路面均一致，且桥板恰在已匹配的共用桥面下一格时，从道路候选移出路基并保留原记录。未改动通用道路生成器。双向坡道的单边合并样例各排除 24 个路基重复，仍有 84 个行车净空和 28 个边坡开挖。完整网络预览另验来源标记，不把固定样例数量外推到任意预览。缺失图层、缺失上方路面、隧道衬砌、多边网络和旧读取器均不排除对应路基。

### R9-02 D906 斜交端部板体（2026-12-22，62e8f729a 加工作树）

双向斜交各保留 12 格端外共用道路表面，只从桥梁候选裁去其下紧邻的 12 格板体。暂扣、重复、未解决和保护区冲突均为零。裁剪记录不可变，合并道路、桥梁、裁剪记录后覆盖原始 XYZ 并集。注入端面清空或下层异源预期路面时对应板体仍暂扣。未修改任一正式计划或世界。坡段每向 24 个路基重叠及 112 个清空仍阻断。

### R9-02 D906 保护空间清空用途（2026-12-22）

RoadSectionSnapshot 复制最终 placementClearancePurposes。候选按实际 AIR 目标汇总用途，旧读取器缺失用途时归为未知。双向坡道各有 112 个 TUNNEL 层空气目标，其中 84 个为行车净空，28 个为边坡开挖。另有 24 个路基重叠，斜线样例有 12 个片段外板体。所有冲突保留。用途不证明边归属，下一步核对单边与聚合计划、排除其他边和隧道保护，再验证板体边界与双侧正式计划。

### R9-02 D905 宿主历史（2026-12-22，b5145bdd7 加工作树）

BridgeOwnership.History 使用宿主 CommandService。取得、解除和重新关联各占一步，重新关联在同一次日志替换中解除旧记录并登记新记录。显式同步并提交后可解除或重新关联同桥同边的过期记录。撤销恢复旧记录时仍按过期处理。回放追加反向事件，保留审计轨迹。

10 项归属测试覆盖多步回放、外部发布、项目替换、同形快照重采、保存失败重试、暂存期间重置历史和嵌套提交保护。仅验收独立归属文件与宿主命令联动，尚未接入生产双侧写入，未开放接管或开挖。

## 接续工作

1. 在已保存的测试项目上走 M13 只读部分。核对路面期望、方向、边界、主题和真实断面。扩展区间映射时保留可拒绝路径，避免从一条线推断所有交叉关系。
2. D905–D909 需要双侧规划器和写入器共同消费的持久化归属记录、原子提交/回滚、版本复查和释放后的旧结构保护。已有设计归属日志和测试提交入口，尚无双方生产事务。不要通过删除 importOnly 或修改道路自动架空来模拟接管。
3. 在隔离测试世界按 M01–M15 留存证据。生产解锁需单独发布确认。无法取得真机或 CI 证据时保留 NOT RUN。
4. 核对最新分支提交和未跟踪文件，重跑全量、冒烟、GameTest、基准与差异检查，补齐报告的最新 SHA 与 CI 任务链接。用户未授权发布。
