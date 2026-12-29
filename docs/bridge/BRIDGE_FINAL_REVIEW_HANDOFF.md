# 综合代码审查交接

**审查结论待定，禁止发布或解冻。** 先读 [验收记录](BRIDGE_FINAL_ACCEPTANCE.md)、[测试与性能](BRIDGE_TEST_AND_BENCHMARK_REPORT.md) 和 [开发进度](BRIDGE_DEVELOPMENT_STATUS.md)。功能合同以 [开发总纲](Plot_Bridge_Designer_Complete_Development_v2.0.md) 为准。架构和代码入口见 [实现架构](BRIDGE_ARCHITECTURE_AS_BUILT.md)。

## 审查范围

- 开发基线 630b08ff0c71ec53e0b9b9b5d7818dafb8690e54。本轮预约及恢复复测基于 25501b2b7 和工作树代码、测试及文档变更。没有最终发布 SHA。远程只看 HEAD 会漏掉后续改动。
- 从开发基线到本轮工作树，限定桥梁生产、测试、GameTest 三个 Java 包的已跟踪 diff 为 98 个文件，15153 行新增，619 行删除。共用调度器、宿主接口、道路插件、语言文件及文档另计。其他开发者的并行提交不应归入桥梁变更。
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

### R9-02 与 R1 施工前预约和跨会话保护（2026-12-29，25501b2b7 加工作树）

[BridgeOwnership](../../src/main/java/com/plot/plugin/bridge/BridgeOwnership.java) 在归属锁内最后读取道路后验证磁盘设计，联合调度在批次边界及结算复查项目。接缝和已满足的回放位置单独记录为 protectedPositions，重启后阻止重叠的施工预约，不作为写入凭据。[BridgeBuild](../../src/main/java/com/plot/plugin/bridge/BridgeBuild.java) 将预约覆盖到施工、撤销和重做，结算日志落盘后才释放。异常退出后保留 PENDING，需人工核对。未开放生产道路接管或挖方。

bridge-scope.log、bridge-reserve.log 和 bridge-reverify.log 通过。新增另一会话保存、保护区跨重启、三种操作首包前阻断测试，补充挖方隔离断言。bridge-reservation-full.log 用时 4 分 51 秒，全仓 8257 通过、2 跳过、0 失败、0 错误，构建、插件包验证、30 项 GameTest 和服务端冒烟通过。另跑 bridge-reservation-perf.log，wide195 的 8190 格规划和发布耗时中位数 4.526 毫秒、P95 6.026 毫秒，wide196 超预算零读取零写入。该测试不测持久化耗时、客户端帧率或网络延迟。

### R9-02 联合施工回执与末批净空（2026-12-29，a77a497f4 加工作树）

[BridgeRoadBatch](../../src/main/java/com/plot/plugin/bridge/BridgeRoadBatch.java) 在批次入口复核阶段边界。写入撤销账本前核对基线读取次数、未变更数、失败数、成功与待确认索引及对应原方块。异常回执保留 PENDING 日志，禁止沿用该批次重试。末批读回后复查接缝净空，冲突时保留已确认记录并记为中断。撤销或重做即使剩余写入为零，也要等净空恢复才能推进历史指针。

[BridgeRoadBatchChecks](../../src/test/java/com/plot/plugin/bridge/BridgeRoadBatchChecks.java) 在双向坡段验证成功和待确认重叠、负数、越界、重复、漏报、伪造全未变更、跨阶段及末批占用。bridge-wrap-target.log 通过。bridge-wrap-full.log 用时 7 分 55 秒，8254 通过、2 跳过、0 失败、0 错误。构建、插件包检查、30 项 GameTest 和独立服务端冒烟通过。仍使用隔离写入器，未开放生产接管和挖方。

### R8-05 正式计划三维查看及旋转按钮修复（2026-12-29，874c39af7 加工作树）

[BridgePlanInspector](../../src/main/java/com/plot/plugin/bridge/BridgePlanInspector.java) 直接筛选已发布计划的实体操作，按角色统计，仅缓存当前计划和当前筛选模型。在整数坐标中先减参考点再转为浮点显示，避免远离原点时相邻方块重合。切换计划重置视角。挖方仍由正式世界轮廓表示。CutEvidenceTest 复核筛选后的坐标、状态和计划哈希。

此前 bridge-m01-isolated.log 在 PlotStyleScope.close 记录 ImGui 颜色栈断言，未能从日志确定触发按钮。修正自动旋转在单帧内改变开关后错误弹栈的路径，预设高亮和画布裁剪也用 finally 恢复。[BridgeImGuiTest](../../src/test/java/com/plot/plugin/bridge/BridgeImGuiTest.java) 使用无窗口原生 ImGui 上下文绘制九帧，验证两次点击、异常恢复及正式计划查看器。bridge-plan-native.log 通过。

bridge-plan-full.log 全仓用时 6 分 23 秒，8254 通过、2 跳过、0 失败、0 错误。正式包检查、构建、30 项 GameTest 及独立服务端冒烟通过。当前双语资源各 595 键。按用户安排，客户端最终验收由用户执行。M01 上次已打开 Plot，但未完成六插件切换，整项未通过。生产挖方和道路接管仍冻结。

### F15 发布包与 F16 双语诊断（2026-12-28，91b5a2d1b 加工作树）

[verifyPluginJar](../../build.gradle) 已接入 check。读取 remapJar 生成的正式包，检查桥梁、道路、建筑、图案、电力、土方六个入口、BridgeBuild 以及中英文资源，拒绝桥梁包中的 CutLifecycleFixture 和名称以 Test 结尾的测试类及其内部类。bridge-f15-package.log 通过。此项检查包内容，不能证明客户端交互正常。

[BridgeRuntime.validationDiagnostic](../../src/main/java/com/plot/plugin/bridge/BridgeRuntime.java) 将已知字段错误映射到专用提示，几何与地形错误使用规划诊断，未知异常使用通用提示。主面板和横断面编辑器共用该入口。bridge-f16-diagnostics.log 验证两种语言各 591 个桥梁键集合相同且非空，检查全部 invalid_ 键及纵坡、路径、锁站、地形、未知异常分支。

bridge-f15-16-full.log 本地用时 4 分 47 秒，8252 通过、2 跳过、0 失败、0 错误。按 com.plot.plugin 下对应包统计，桥梁 514、道路 4582、建筑 394、图案 113、电力 1537、土方 418 项通过，其余为其他包。GoldenBuildingSnapshotGeneratorTest 和 PowerLineGoldenMetricsSnapshotTest 各跳过 1 项。JaCoCo 行覆盖率为 core 36.34%（7327 行）、ui 18.42%（8171 行），两项门槛通过。构建、正式包检查、30 项 GameTest 和独立服务端启动通过。

当前工作树尚未运行远程 CI 五项，M01–M15 未实测，F15/F16 保留待验。下一步从客户端 M01 启动和面板验收继续，保留 M06、M12、M13、M15 的安全门槛。生产挖方和道路接管仍冻结。

### F12 窄面板和 F14 预算边界（2026-12-28，d7f344850 加工作树）

[BridgePanel](../../src/main/java/com/plot/plugin/bridge/BridgePanel.java) 按剩余宽度、当前字体和翻译文字尺寸决定按钮换行，长名称和状态提示换行，双断面图在宽度不足时上下排列。施工部分失败、未确认、归属丢失或日志异常不再显示绿色完成。撤销重做时已匹配全部目标则提示无需重复写入。[BridgeUiAuditRegressionTest](../../src/test/java/com/plot/plugin/bridge/BridgeUiAuditRegressionTest.java) 覆盖 320 像素、字体放大、长标题、状态分支及双语键。bridge-f12-status.log 通过。

[BridgePerformanceTest](../../src/test/java/com/plot/plugin/bridge/BridgePerformanceTest.java) 独立基准 bridge-f12-14-bench.log 通过。Windows 11 amd64，Intel Family 6 Model 183，24 逻辑处理器，JDK 21.0.4，单个测试工作线程。每组预热 5 次。21 格宽、厚 2 的直板桥长 195 格时，20 次规划与发布 8190 格，耗时中位数 9.655 ms、P95 11.815 ms，清理 P95 0.947 ms，线程分配 P95 5903744 字节，采样堆最大 171528296 字节。长 196 格时 20 次均在探测前拒绝，P95 0.023 ms。30 个预设规划发布 P95 15.624 ms。每轮核对清理后桥梁预览为空、道路预览保留和索引一致。采样堆不代表连续峰值。

bridge-f12-14-full.log 全仓用时 7 分 11 秒，8251 通过、2 跳过、0 失败、0 错误。构建、30 项 GameTest 和独立服务端冒烟通过。M01/M10 真实界面、帧率、网络及连续内存峰值仍未验。下一步核对 F15 旧插件回归和 F16 诊断文档。挖方及道路接管继续冻结。

### D907 结构证据与 F12 道路区间同步（2026-12-28，2fefed7e5 加工作树）

bridge-f11-structure-red.log 复现只有隧道方块记录时仍推断普通路基归属。初版拦截所有结构图层，误拦坡道。[RoadSectionSnapshot](../../src/main/java/com/plot/plugin/road/RoadSectionSnapshot.java) 现核对普通净空和边坡开挖的 AIR 用途、被预期路面覆盖的开挖位置，遇隧道洞身、立交净空或不完整结构记录则不推断。BridgeRoadGenerationTest 双向坡道保留原 24 格路基、112 格保护写入的断言，新增八种结构风险情形。

首次全仓 bridge-f11-12-full.log 中 R06 失败，定位到普通坡道同时包含自动桥梁。现核对单段与汇总计划的桥梁数量、位置、图层和目标，保留普通路基证据，桥梁构件不参与省略。[RoadBridgeSnapshotTest](../../src/test/java/com/plot/plugin/road/golden/RoadBridgeSnapshotTest.java) 增加目标篡改拒绝。bridge-f11-combined-final.log 通过，未改道路施工生成器。

F12 导入区间默认采用当前来源起止值。任一端越界时显示已有双语范围提示并隐藏同步，避免切片异常。快照实例更换时撤销旧确认，导入和同步点击后再次核对实例。bridge-f12-range.log 区间、来源与 UI 专项通过。bridge-f11-12-verified.log 全仓用时 5 分 13 秒，8249 通过、2 跳过、0 失败、0 错误。构建、30 项 GameTest 和独立服务端冒烟通过。

D907 客户端联验、F12 的 M01/M10 仍待实测。下一步核对 F12 窄面板布局及失效状态提示，继续 F14 性能证据检查。道路接管和挖方保持冻结。

### F11 归属发布与接缝保护区复核（2026-12-28，0eab3f90c 加工作树）

D905 在 bridge-f11-staging-red2.log 复现最后一次读取道路时宿主历史重置，旧归属仍发布。[BridgeOwnership](../../src/main/java/com/plot/plugin/bridge/BridgeOwnership.java) 在读取后核对快照实例、宿主历史代次及事务状态，覆盖原子替换前的最后一次读取。[BridgeOwnershipTest](../../src/test/java/com/plot/plugin/bridge/BridgeOwnershipTest.java) 验证接管、撤销、重做各自中断后原日志不变、预约已释放，新会话可继续操作。全仓该类 16 项通过。

D906 在同一日志复现批次校验中保护区被占用仍发送道路写入。[BridgeRoadBatch](../../src/main/java/com/plot/plugin/bridge/BridgeRoadBatch.java) 在委托返回和取消检查后复核全部省略清除的坐标及归属。[BridgeRoadBatchChecks](../../src/test/java/com/plot/plugin/bridge/BridgeRoadBatchChecks.java) 用双向坡道计划验证外部金块保留、零新增写入、无未确认位置。首次测试编译的局部变量重名已修复。bridge-f11-staging.log 与 bridge-f11-replay-stage.log 专项通过。

bridge-f11-staging-full.log 全仓用时 8 分 15 秒，8248 通过、2 跳过、0 失败、0 错误，构建、30 项 GameTest 和独立服务端冒烟通过。D905/D906 仍缺生产双侧写入及客户端证据，保持冻结。下一步继续复核 D907 非接管道路回归与交叉结构保护，并推进可独立验证的 F12 界面任务。

### F11 联合施工发出与回读期间的来源变化（2026-12-28，229d4bc5c 加工作树）

[BridgeRoadBatchChecks](../../src/test/java/com/plot/plugin/bridge/BridgeRoadBatchChecks.java) 在双向道路生成用例中加入两个来源变化场景。bridge-f11-read-red2.log 复现回读中来源失效仍确认首格，bridge-f11-send-red.log 复现读取原值后最后的取消检查使来源失效仍发出首格。[BridgeRoadBatch](../../src/main/java/com/plot/plugin/bridge/BridgeRoadBatch.java) 在两个委托返回后均复核当前尝试和归属。发送前失效零写入。回读中失效停止下游，保留已发未确认的原值和目标，历史项为零。重新打开恢复目录后拒绝重叠施工。

测试首次编译修正同名变量，日志断言排除 joint.lock，只读取 JSON。bridge-f11-send.log 道路生成和归属专项通过。bridge-f11-guards-full.log 全仓用时 7 分 10 秒，8245 通过、2 跳过、0 失败、0 错误。构建、30 项 GameTest 和独立服务端冒烟通过。

D908/D909 是隔离调度测试，未启用生产接管。下一步复核 D905 归属提交与 D906 接缝保护区的异常路径。客户端验证及生产双方联动仍待完成，挖方和道路接管继续冻结。

### F11 道路来源失效与 D903（2026-12-28，55f13fb25 加工作树）

bridge-f11-source-red.log 复现逐格查询在同形道路重新生成后仍接受旧记录。[RoadSectionView](../../src/main/java/com/plot/api/world/RoadSectionView.java) 对逐格、整列、路面集合及完整计划统一检查读取器和快照实例，读取期间更换项目读取器则拒绝旧结果。选择道路时若读取器已更换，返回无选择。已保存设计仍按稳定来源身份、修订号和内容核对，不要求重载后沿用旧对象。

[BridgeRoadImportTest](../../src/test/java/com/plot/plugin/bridge/BridgeRoadImportTest.java) 通过 RoadNetworkManager.deleteEdge 删除测试路网内的道路边，核对旧比较与同步拒绝、保存后重载仍可读取且只读。首次测试边缺少所属道路，改用 network.createRoad 绑定。另覆盖几何相同的重新捕获、选择和最终复核期间替换项目读取器。bridge-f11-source.log 专项通过，bridge-f11-source-full.log 全仓用时 6 分 21 秒，8245 通过、2 跳过、0 失败、0 错误，构建、30 项 GameTest 和独立服务端冒烟通过。

D903 自动化通过。项目切换使用测试读取器，客户端 M13/M15 待验。下一步推进 D905–D909 归属事务、接缝与冲突验证。道路接管及挖方仍冻结。

### F10 撤销冲突与 F11 道路同步（2026-12-28，14f24556c 加工作树）

bridge-f10-red.log 复现撤销开始时已恢复的格子在结算前被第三方修改，历史指针仍前移的问题。[BridgeBuild](../../src/main/java/com/plot/plugin/bridge/BridgeBuild.java) 结算前检查当前归属与全部历史目标，包括跳过的格子及之前已确认的波次。撤销按原状态核对，重做额外核对承托。状态读取异常时拒绝结算成功。[HistoryIntegrationTest](../../src/test/java/com/plot/plugin/bridge/HistoryIntegrationTest.java) 验证重复操作被拒绝、外部方块保留、冲突解除后零重发恢复，以及重做中切换项目时停止发送、旧项目 DETACHED 日志与确认数量、新历史隔离。bridge-f10-replay.log 通过。

D904 在 [BridgeRoadImportTest](../../src/test/java/com/plot/plugin/bridge/BridgeRoadImportTest.java) 重载自定义墙墩方案，验证显式同步保留样式、25% 锁定站、70% 可移动站、稳定 ID 和世界禁墩区。道路横移后锁定墩冲突以 span_locked 拒绝，不覆盖存档。bridge-f11-lock.log 通过。只读导入不授予接管权。

bridge-f10-full.log 未取得完成结果，重新运行 bridge-f10-11-full.log 用时 4 分 38 秒，8242 通过、2 跳过、0 失败、0 错误。构建、30 项 GameTest 及独立服务端冒烟通过。M11/M12 待客户端实测。下一步核对 F11 道路来源删除与切换、接缝和归属事务，生产接管及挖方继续冻结。

### F08 回调、混合施工与 F09 预览核对（2026-12-28，ea82925cd 加工作树）

E05 在 bridge-f08-red.log 复现调度器抛出异常后迟到的完成通知覆盖取消结果。[BridgeBuild](../../src/main/java/com/plot/plugin/bridge/BridgeBuild.java) 在提交异常时使本次票号失效，过期观察也返回失败。[CutLedgerTest](../../src/test/java/com/plot/plugin/bridge/CutLedgerTest.java) 验证迟到成功、待切格变为空气或石头、读取不可用均不能推进下层。E06 补齐测试世界桥台地基及空气初值后，组合挖方、铺装、直墙桥台的施工与撤销通过，第三方提前写入目标桥台或铺装均被拒绝。见 bridge-f08-mixed.log 和 bridge-f08-pending.log。

E10 在项目、设计、世界、会话、维度五种身份变更下验证过期发布、清理和旧令牌。E11 的 H544 直接调用 start 和 startOwned，验证零写入、历史栈顶不变、已有预约时优先拒绝 CUT。bridge-f08-identity.log 通过。bridge-f08-callback-full.log 全仓 7 分 34 秒，8239 通过、2 跳过、0 失败、0 错误，构建、30 项 GameTest 及独立服务端冒烟通过。

F09 随后扩展 [CutEvidenceTest](../../src/test/java/com/plot/plugin/bridge/CutEvidenceTest.java)，逐格比对正式 AIR 轮廓及非 CUT 的 XYZ 与状态，核对道路预览材料和索引。bridge-f09-exact.log 专项通过。客户端埋藏轮廓、实际会话与 M06/M12 仍待验证，挖方和道路接管继续冻结。下一步检查 F10 施工历史在异步取消和项目切换时的恢复行为。

### F08 挖方邻接与部分失败回放（2026-12-28，57b0a4776 加工作树）

E08 在 [BridgeUnderwaterGameTest](../../src/gametest/java/com/plot/plugin/bridge/BridgeUnderwaterGameTest.java) 的真实服务端切除层和保留面旁分别放置草、轨道、沙砾、水、熔岩、含水楼梯、箱子、未列入白名单的金块。16 种组合经过 assessCut 检查具体拒绝原因、原方块和方块实体，保留侧挂火把与安全石材对照。bridge-f08-neighbors.log 30 项通过。

E09 在 [CutLedgerTest](../../src/test/java/com/plot/plugin/bridge/CutLedgerTest.java) 通过受控调度器使第二层单格写入失败，检查首批进度、下游停止、正式计划索引、恢复日志回读与部分撤销重做。首次编译误用计划坐标接口，改用 BridgeBuild.writes 后 bridge-f08-ledger2.log 通过。bridge-f08-full.log 用时 5 分 17 秒，8234 通过、2 跳过、0 失败、0 错误，构建、30 项 GameTest 和独立服务端冒烟通过。

F08 仍为 BLOCKED。下一步补 E05 迟到回调、E06 混合结构外部冲突，继续核对 E10/E11 的会话切换及生产入口。M06/M12 和发布批准仍缺，挖方及道路接管继续冻结。

### F06 构件组合与 F07 地形边界（2026-12-28，1eb4dc569 加工作树）

[BridgeUnderwaterGameTest](../../src/gametest/java/com/plot/plugin/bridge/BridgeUnderwaterGameTest.java) 为原有预设补查结构必需角色。pierAndAbutmentHistoryOnSlope 交叉组合单柱、双柱、墙墩与直墙、翼墙、阶梯桥台，在缓坡和四格陡坎上逐一执行施工、撤销、重做、再次撤销。核对墩身、盖梁、桥台的角色和注册材料，跨刻回读方块，最后检查全部原始泥土。

[BridgeSite](../../src/main/java/com/plot/plugin/bridge/BridgeSite.java) 读取地表前检查边界和区块。高度图返回空列时报告 no_ground，真实底层方块仍可识别。terrainReadBoundaries 用受控高度值区分空列与上下限的有效方块，在服务端验证越界、未加载区块和箱子保护。首次 bridge-f06-server.log 的箱顶断言忽略测试场上方已有遮挡，改用放置前后的最高点并独立验证保护分类和方块实体。bridge-f06-server2.log 通过 30 项，随后加强陡坎场景。

bridge-f06-07-full.log 用时 6 分 9 秒，8233 通过、2 跳过、0 失败、0 错误。构建、30 项 GameTest 和独立服务端冒烟通过。客户端 M01–M15 仍未执行。下一步核对 F08 的 E01–E12，挖方和道路接管继续冻结。

### F05 路径、纵断面和支撑验收（2026-12-28，1eb4dc569 加工作树）

[BridgeCurvedGradeTest](../../src/test/java/com/plot/plugin/bridge/BridgeCurvedGradeTest.java) 组合三跨薄壁墩、半径 12 的 S 弯、非等高端点与两个坡度控制点。对比反向写入哈希与角色、平坡覆盖、逐列走面标高和相邻高差，检查 20% 锁定站和 75% 可移动站。禁墩区仅触及墩帽边缘时拒绝，避让保留站点 ID、锁和反向物理位置。另验证急弯、自交、过陡、端点插入和缺失支撑。初次非法路径测试把断言放在构造后，实际构造阶段已拒绝，移至构造入口后 bridge-f05-curves.log 四项通过。

[BridgeUnderwaterGameTest.curvedSweepHistoryBothDirections](../../src/gametest/java/com/plot/plugin/bridge/BridgeUnderwaterGameTest.java) 保留平坡正反向，增加三跨 S 弯纵坡正反向。首次 bridge-f05-server.log 暴露服务端测试仍用统一墩帽高度，建造中断。按列核验后 bridge-f05-stations.log 通过。随后将服务端和生产入口统一到 BridgeSupports.Snapshot.stageReady，检查整批所需的最强支撑条件，防止回放时因首格是墩身而跳过桥面承托。bridge-f05-shared.log 的 28 项 GameTest 通过。每个方向均执行建造、撤销、重做、再撤销和跨刻回读。客户端拖拽、取消和跨世界仍由 M04、M12 单独验收。

bridge-f05-full.log 全仓用时 8 分 47 秒，8233 通过、2 跳过、0 失败、0 错误。构建、28 项 GameTest 和独立服务端冒烟通过。

### F04 几何验收矩阵（2026-12-27，5d07e775d 加工作树）

[BridgeGeometryMatrixTest.referenceSectionsAndAnchors](../../src/test/java/com/plot/plugin/bridge/BridgeGeometryMatrixTest.java) 对 0°、30°、45°、60°、73.6°、90°、145° 各测 10 个设计。平板宽 3/14 格、长 8/96 格，箱梁和双梁长 12/64 格，48 格三跨墙墩采用对称主跨与非对称锁定站点。每组比较原位、反向、平移 (-137,-274) 及平移后反向的全部 XYZ、角色和方块状态，合计 280 份正式计划。另对箱梁和双梁测试中部净空区不改变计划、侵入桥面时拒绝。

独立按分离轴判定单格与梁带的正面积相交，检查逐层覆盖、四邻连通分量、箱梁空腔、双梁间隙和墩帽、墩脚锚点。初次双精度参考计算漏掉 30° 短双梁 Y=58 的 (0,-2) 边角。按实际二进制端点构造 BigDecimal，用 DECIMAL128 计算长度和单位法向量后，严格逐格比对通过。未放宽误差或修改生产几何代码。bridge-f04-precise.log 和扩展后的 bridge-f04-clearance.log 各 7 项通过。曲线另见 BridgeCurveTest 与 curvedSweepHistoryBothDirections。

bridge-f04-full.log 全仓用时 4 分 12 秒，8229 通过、2 跳过、0 失败、0 错误。构建、28 项 GameTest 和独立服务端冒烟通过。

### R8-05 设计撤销与纵断面净空（2026-12-27，0803f8946 加工作树）

在 ad2d347b3 和 0803f8946 的编辑器改动上继续。BridgePanel 在保存成功后才更新设计历史，撤销和重做从目标快照恢复道路来源、纵断面和支撑，并增加设计版本。拒绝覆盖会话内已替换设计，宿主有待处理施工、回放或恢复时禁止编辑。未把设计历史写入世界施工 History。

BridgeRuntime 以当前项目、世界会话、维度、世界对象、投影、路径和宽度检查纵断面地形缓存。BridgeProfileEditor 与 BridgeSchematicRenderer 按地形样点和纵坡控制点的并集计算、显示净空，缺测相邻区间不插值。地形仍为中心线采样，不能证明完整桥下空间安全。

bridge-design-profile.log 联合专项 512 通过，包含 [BridgeDesignHistoryTest](../../src/test/java/com/plot/plugin/bridge/BridgeDesignHistoryTest.java) 的保存失败、道路同步回放、施工互斥和 BridgeUiAuditRegressionTest 的尖峰、低点及缺测。随后增加 40 步历史边界与会话替换测试。M04、M10–M12 仍需客户端操作。

bridge-r10-design-profile.log 首轮仅 PlotLangParityTest 失败。补齐道路与土方的 31 个英文键，新增参数占位符与中文一致。bridge-r10-design-profile-final.log 全仓用时 4 分 33 秒，8222 通过、2 跳过、0 失败、0 错误，含 4 项设计历史测试。构建、28 项 GameTest 和独立服务端冒烟通过。

### F03 正式计划施工准入（2026-12-27，cfcf43b3c 加工作树）

计划构造器原用设计体积限制，已改为复制与排序前按 8192 格正式预算拒绝，计入 AIR。普通施工和联合核对均要求完整角色及匹配的地形摘要。缺角色的兼容快照仍可预览。联合核对额外拒绝未验证材料和正式挖方计划，不改变接管权限。

[BridgeAdmissionTest](../../src/test/java/com/plot/plugin/bridge/BridgeAdmissionTest.java) 覆盖 8192/8193、同位同材与异材、角色缺漏及替换。对 30 个预设注入材质或边界拒绝，验证缺角色、材料未验证和有地形时未绑定的计划无法投递，发送计数与历史项均为零。BridgeRoadGenerationTest 对正反向纵坡复核联合拒绝。BridgeCatalogTest 验证重复计划哈希，CutPlanBoundaryTest 与 CutEvidenceTest 核对 AIR、角色和证据。

[unsafeMaterialsCannotProduceAFormalPlan](../../src/gametest/java/com/plot/plugin/bridge/BridgeUnderwaterGameTest.java) 与生产共用 BridgeSite.verifyMaterial，在真实注册表上拒绝 10 例非法材料，5 tick 后逐格核对见证区未改变。bridge-f03-world.log 专项 501 项和 28 项 GameTest 通过；追加重复目标和角色替换断言后 bridge-f03-full.log 全仓 8195 通过、2 跳过、0 失败、0 错误。构建、28 项 GameTest 和服务端冒烟通过，耗时 4 分 51 秒。F03 通过，F08/F11 保持冻结。

### R8-04 / F13 全部预设的真实施工验证（2026-12-27，35f4c7554 加工作树）

[BridgeCatalogTest](../../src/test/java/com/plot/plugin/bridge/BridgeCatalogTest.java) 验证 8 组共 30 个注册 ID、正式计划、角色、双语和存档往返。新增按相同基准位置比较所有写入的 XYZ 集合，忽略材料后仍有 30 种形状。按正式计划生成的目录行与 [预设矩阵](BRIDGE_PRESET_CATALOG.md) 逐行一致。专项日志 bridge-r8-preset-parity.log。

[BridgeUnderwaterGameTest.x808_familyConstructionAndHistory](../../src/gametest/java/com/plot/plugin/bridge/BridgeUnderwaterGameTest.java) 从 11 个样例扩展到全部 30 个预设及 1 个附加带灯单轨配置。每项先核验绑定地形后的施工标识、批次覆盖、原生方块和坐标唯一性，再在 ServerWorld 中施工、撤销、重做、再次撤销。每个阶段立即和下一游戏刻分别逐格回读，历史只登记一次。S 弯正反向同步采用该检查。首次试验误用绑定地形前的标识，修正测试后 bridge-r8-catalog-bound.log 与 bridge-r8-catalog-ticks.log 均通过。27 项 GameTest 中 X808 是一个参数循环，附加单轨不计入预设数。F13 达到总纲要求。X807 与 M09–M10 客户端体验仍待实测。

bridge-r10-catalog-final.log 全仓回归用时 4 分 53 秒，8192 通过、2 跳过、0 失败、0 错误。构建、27 项 GameTest 与独立服务端冒烟通过。

### R9-02 D906/D908 与 R3-02 独立服务端验收（2026-12-27，faf9004bf 加工作树）

jointRoadReplay 使用 80 格纵坡道路实际网络预览和里程 16 至 64 的导入桥正式计划。规划采用可重复的地形样本，方块读写仅限 bridge_yard。核对两端接缝、共用路面目标、唯一坐标和清空保护。复查后放入金块，首批在到达写入器前拒绝，方块及空账本保持不变。移除测试金块后按阶段施工、撤销、重做、再撤销，每阶段后等待 5 tick，比对 ServerWorld 全部目标状态和保护位置。采用同步测试端口与 BridgeRoadBatch.Attempt，未接入生产 History 或远程客户端。导入计划仍禁止普通建造。

curvedSweepHistoryBothDirections 使用半径 12 的双转向平板桥，在真实服务端按正反方向分别执行建造、撤销、重做、再次撤销和逐格回读。首次编译引用类型错误已更正为 BridgePath.Shape 和 Point。bridge-r9-server-guard.log 26 项通过，bridge-r3-server-curve.log 27 项通过。bridge-r10-server-joint-full.log 构建、27 项 GameTest 和独立服务端冒烟通过，耗时 27 秒。单测任务 UP-TO-DATE，复核原 XML 为 8192 通过、2 跳过、0 失败、0 错误。

### R9-02 D909–D910 道路比较面板失效保护（2026-12-27，47328f7eb 加工作树）

面板显示比较结果时，BridgeOwnership.Watch 每秒最多发起一次后台读取，同一比较最多一个在途读取。只传路径和不可变日志，不访问世界、会话或 UI。另一个会话修改日志、日志损坏或无法读取时，面板清除比较、复查和写入核对结果，并区分需要重新比较与存档异常。选择或预览失效时丢弃旧观察对象。只读轮询存在刷新延迟，不能替代提交时的锁内验证。

bridge-r9-watch.log 联合专项 500 通过，包含语言键一致性、双会话变更、慢读取合并、重建比较和损坏日志保留。D910/M13 客户端尚未执行，未开启接管。

bridge-r10-watch-full.log 全仓回归用时 7 分 40 秒，8192 通过、2 跳过、0 失败、0 错误。构建、25 项 GameTest 与独立服务端冒烟通过。

### R9-02 D908–D909 联合任务归属锁（2026-12-27，76dc3780a 加工作树）

BridgeRoadBatch.History 在建造、撤销、重做和重试前都通过 BridgeOwnership.Reservation 获取归属日志发布锁。要求当前设计唯一匹配、没有竞争或释放记录。锁内核验项目存档、完整日志与道路切片，运行中复核项目对象、道路快照身份、桥梁版本、世界、维度和投影。结算恢复日志后释放归属锁，启动异常也释放。未增加客户端接管入口。

BridgeOwnershipTest 使用两个独立会话，覆盖未接管、竞争释放、同内容换快照、过期日志和已释放。BridgeRoadGenerationTest 正反向纵坡使用临时目录中已提交的归属日志，复用调度器冲突、中断及重复回调场景。bridge-r9-claim-verified.log 联合专项 498 通过。真实客户端写入、跨进程强退和多人世界仍待验证。

首次全仓 bridge-r10-claim-full.log 发现路灯缺 9 个英文键，预设排至 Z=42 超出原场地 Z=24 上界。补齐英文键，lamp_yard 从 49×28×25 扩为 49×28×49，并在放置前断言坐标范围。保留原有邻块更新、支撑与状态检查。bridge-r10-lamp-check.log 语言及 25 项 GameTest 通过。bridge-r10-claim-final.log 全仓用时 5 分 29 秒，8191 通过、2 跳过、0 失败、0 错误。构建、25 项 GameTest 与独立服务端冒烟通过。

### R9-02 D907–D909 路网预览、切换维度与版本失效（2026-12-27，20b320089 加工作树）

RoadBridgeSnapshotTest 通过 RoadNetworkGenerator 生成 R04 十字、R09 隧道、R11 立交与 R06 纵坡。核验无部分失败、无错误、边集齐全、逐边快照不改变施工记录顺序。复杂场景均无单边归属，R06 有归属。首次选用 R01 平路未获得肯定证据，改用 R06。测试用区段元数据，覆盖生成至快照，不含客户端选路或生产接管。

BridgeRoadBatchChecks 对正反向纵坡分别在撤销、重做首批后切换模拟维度。新维度零写入，旧维度同位置被恢复日志保护，游标未移动，切回不能复用失效任务。另在首个原值读取期间改变有效版本，验证零写入、无原值入账、无历史项、宿主可编辑。有效性由测试回调提供，生产归属与客户端生命周期仍待联验。

bridge-r9-world-stale.log 联合专项 497 通过，零跳过、失败或错误。

9109f9df3 对应工作树全仓回归 bridge-r10-world-full.log 用时 5 分 33 秒。8177 通过、2 跳过、0 失败、0 错误，构建、25 项 GameTest 与独立服务端冒烟通过。

### R9-02 D907 历史对照与 D908 重做冲突（2026-12-27，36ad67255 加工作树）

以道路导入提交 1462312c8 的父提交 440d0730e 为对照。通过 git archive 单独导出 src/main/java，用当前构建环境编译旧生产源码。截取 BridgeRoadGenerationTest 的生成及哈希部分，移除桥梁依赖并调整测试包以调用旧版包内施工排序方法。斜向、附属带、纵坡正反向六组与当前固定值全部一致。bridge-r9-historical.log 通过 1 项，未覆盖复杂路网端到端。

BridgeRoadBatchChecks 在重做首批后插入玩家方块，首次冲突与带冲突重试均保留方块、待写序列和历史游标。解除冲突后全部实际发送记录按序与预期逐条相同，无重复。首次测试在调度中读取未结算账本失败，改为观察世界并在停队后核验账本。bridge-r9-redo-retry.log 和增加重复冲突与发送序列断言后的 bridge-r9-redo-exact.log 均通过。仅模拟世界，生产双侧回放与跨世界真机仍待验，接管关闭。上轮全仓结果不含本轮新增测试断言。

### R9-02 D907 普通道路写入回归（2026-12-27，8260dd4b1 加工作树）

BridgeRoadGenerationTest 对斜向、附属带、纵坡正反向共六组真实道路生成结果，在桥梁读取前和解绑后按 GenerateRoadCommand 施工顺序校验 XYZ、可空原状态与完整目标状态。六组 SHA-256 固定值取自本工作树首次读取前，独立复跑通过。单边预览具备归属证据，加入平交或分层自交元数据、隧道衬砌后不再提供单边归属。尚缺历史版本同输入对照和复杂路网端到端验证。D906、D908、D909 生产验证仍待完成，接管关闭。

bridge-r9-road-golden.log 联合专项 493 通过，无失败或跳过。本次仅追加测试，上一轮全仓结果不含这些新增断言。

### R9-02 D906 恢复目录并发与异常记录（2026-12-27，8260dd4b1 加工作树）

BridgeRecovery 在同一目录锁内申请和释放待确认记录，仅允许删除内容完全匹配的 PENDING。拒绝空申请、越界和重复位置。读取时校验整数坐标、状态、原值、目标值和位置唯一性，遇到异常保留文件并阻止准入。BridgeRecoveryReservationTest 覆盖同进程双通道争锁、重复释放、独立记录保留及异常 JSON。跨进程强退与生产双侧回放仍待验，接管保持关闭。

### R9-02 D906 联合任务发送前日志（2026-12-27，8260dd4b1 加工作树）

联合施工、撤销、重做在调度前取得 recovery 目录锁，检查同世界同维度重叠后原子写入 PENDING 并回读验证。只把实际请求写入待确认列表，冲突检查额外覆盖已省略的保护区清空位置。结算先保存异常证据，再核对并移除本次待确认文件。若启动明确未发送则释放。丢失回调时按整份请求保守阻断，空原值不能用于恢复。

双向坡道模拟回调前重开恢复目录。同一目录中换项目或连接仍拒绝重叠，其他维度通过。覆盖保护区旧记录、重复申请、正常结算、撤销和重做窗口。未实际强杀客户端或模拟断电，未自动恢复施工。生产接管仍未开放。

### R9-02 D906 阶段回读与中断日志（2026-12-27，82532d407 加工作树）

WriteGuard.batchSize 限定本批可发送的连续前缀，联合施工、撤销与重做均在道路实体、道路清空和桥梁各依赖阶段边界停下。上阶段回读不足时不进入下一阶段。双向坡道测试将道路第 20 格回读延迟三个 tick，桥梁仍为零发送。保护区变化后终止。

联合历史复用 BridgeRecovery 原子写入异常结算记录，包含联合清单及阶段的摘要、操作方向、原值、已确认与未确认目标。重开日志后验证 40 格已确认与 40 格待确认，拒绝重叠写入和损坏日志。仅在结算时落盘，未覆盖进程在回调前崩溃，也不会自动恢复世界或重建历史。生产接管仍冻结。

### R9-02 D906 完整清单与任务失效（2026-12-26，cd9cb3c92 加工作树）

道路快照保留原始记录迭代顺序，联合历史复用 GenerateRoadCommand.orderForWorldConstruction，随后按 BridgeBuild.executionWaves 展开保留的桥梁写入。启动时逐项核对完整清单并发送冻结副本，拒绝子集、乱序和目标替换。保留批次顺序尚不等同于强制各依赖阶段之间单独等待回读。

双向纵坡联合测试使用完整清单。模拟上下文失效后停止读取新世界作为旧任务的确认依据。前 40 格已确认，后 40 格超时未确认，旧任务无法恢复发送且不在新历史登记。Receipt 仅在任务结算后提供计划键、任务 ID、原值、已应用位置和未确认目标的不可变内存快照。尚未验证真实客户端项目切换、重启后恢复和生产接管。

### R9-02 D906 联合批次宿主异步历史（2026-12-26，b94ab5908 加工作树）

BridgeRoadBatch.History 实现 CommandService.AsyncReplay。初次发送预留宿主施工窗口，按已确认索引和实际原值组成一条历史。撤销逆序、重做正序，部分回放后仅重试剩余位置。历史代次改变后停止发送。启动异常且未发送时释放预留并允许重试，重复完成回调不再结算。

双向坡道以真实宿主、调度器和内存方块验证 41 格混合任务。撤销 40 格后保护区受阻，指针不动且仅余一格。第一次重试模拟队列拒绝，第二次恢复完成，随后正序重做全部 41 格。另验首次启动异常、重复回调、回放排队后清空历史。仅测试路径注入发送器，未接生产世界、双侧文件事务或重启恢复。

### R9-02 D906 联合批次中断与回放（2026-12-26，b94ab5908 加工作树）

BridgeRoadBatch 在双方写入核对后限定目标坐标和状态，保护区清空目标不进入允许集合。每批通过 WriteGuard.beforeBatch 重读保护区空气状态，保留底层写入守卫和上下文检查。按调度器成功索引、原值及实际回读确认登记可撤销位置。未确认写入使本次联合记录冻结，不允许自动重发或回放。

双向坡道使用真实调度器、模拟世界、20 个道路目标和 21 个桥梁目标。第一批确认 40 格后保护区出现方块，末格停止。保护区恢复后只撤销、重做已确认的 40 格。另验越权清空、外部替换、上下文失效和回读超时。仅测试入口使用联合守卫，未接生产命令、宿主联合历史或跨会话恢复。导入设计仍禁止施工。

### R9-02 D906 逐批原方块校验（2026-12-26，b94ab5908 加工作树）

共用调度器在上一批回读完成后、下一批首次发送前调用 WriteGuard.beforeBatch。桥梁施工、撤销和重做按批读取原状态，拒绝不可读位置、非计划写入、重复坐标和历史预期不符。每格实际发送前再核对本批读数，变化即停止。每批最多 40 格，未更改普通道路的非检查队列。

BridgeDispatchTest 验证第二批第 35 格不可读时仅第一批 40 格可撤销重做。另在首格发送时将第二格改为金块，确认后续写入停止且撤销保留金块。测试使用真实调度器及内存方块。未接入道路接管的联合写入器，清空保护区的双侧约束仍待验。

### R9-02 D906 共用调度器取消与部分撤销（2026-12-26，b94ab5908 加工作树）

BlockPlacementScheduler 在调度回调内收到取消时先标记停止，读取原方块后再次判断。发送中的写入先计入结果，已发送且等待回读的写入继续确认，后续写入停止。取消只覆盖调用时已有的任务，完成回调新建的任务保留。调度期间拒绝重入 tick。

GenerateRoadCommand 实测第二格读取时取消，仅第一格进入成功记录，撤销恢复第一格的实际原值，第二格后放的金块保持不变。带回读任务验证只确认首格，另测发送中取消和替代任务。使用内存方块写入器，未开放生产接管或更改常规道路计划。双侧保护区逐批校验仍待验。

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
