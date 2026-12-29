# 桥梁设计器最终验收记录（未通过）

2026-12-29 工作树。**不可发布**。生产挖方与道路接管继续冻结。R1、R9 和跨插件回归为高风险未闭环项。此文件记录当前证据，不能作为解锁授权。

[测试报告](BRIDGE_TEST_AND_BENCHMARK_REPORT.md) · [逐阶段证据](BRIDGE_DEVELOPMENT_STATUS.md) · [代码交接](BRIDGE_FINAL_REVIEW_HANDOFF.md)

## 综合门禁

| 编号 | 状态 | 实现、证据与缺口 |
|---|---|---|
| F01 数据/兼容 | PARTIAL | BridgeFoundationTest、BridgeRoadImportTest，M02 待验 |
| F02 身份/生命周期 | PARTIAL | BridgePreview、BridgeRuntime、BridgeSession，M12 待验 |
| F03 正式 plan | PASS | [BridgeAdmissionTest](../../src/test/java/com/plot/plugin/bridge/BridgeAdmissionTest.java)、BridgeCatalogTest、CutPlanBoundaryTest、CutEvidenceTest 与 unsafeMaterialsCannotProduceAFormalPlan。全预设、预算、角色、重复、AIR、非法材料与越界零写入。bridge-f03-full.log |
| F04 几何 | PASS | [BridgeGeometryMatrixTest](../../src/test/java/com/plot/plugin/bridge/BridgeGeometryMatrixTest.java) 七角度、70 组、四种方向与位置组合。逐层截面、连通、净空和多跨锚点通过，详见 bridge-f04-clearance.log 与 BridgeCurveTest |
| F05 路径/纵断面 | PASS | [BridgeCurvedGradeTest](../../src/test/java/com/plot/plugin/bridge/BridgeCurvedGradeTest.java)、BridgeSpansTest、BridgeProfileTest 和 curvedSweepHistoryBothDirections 覆盖三跨 S 弯非等高、反向、锁定避让、急弯及自交拒绝。bridge-f05-full.log，客户端交互另验 |
| F06 构件 | PASS | 30 个预设、带灯单轨、BridgeCatalogTest 和 pierAndAbutmentHistoryOnSlope 九种墩台组合，客户端 M03、M07–M09 另验 |
| F07 地形 | PASS | BridgeUnderwaterGameTest 平地、缓坡、陡坎、水下与流动水，terrainReadBoundaries 覆盖空列、世界上下限、未知区块和箱子保护。客户端区块与保护另验 |
| F08 挖方 | BLOCKED | E05/E06 迟到回调和混合施工、E07/E08 服务端、E09 部分恢复、E10 身份和 E11 预约专项通过。M06/M12 及发布批准待验，生产冻结 |
| F09 Ghost | PARTIAL | bridge-f09-exact.log 逐格核对实体、AIR 轮廓和其他 owner，实际渲染待验 |
| F10 施工/History | PARTIAL | HistoryIntegrationTest 覆盖施工、撤销、重做首包前预约、撤销冲突恢复和重做切换项目日志验证，X808、BridgeRecovery、BridgeDesignHistoryTest 回归通过，M11–M12 待验 |
| F11 道路协作 | BLOCKED | 只读导入、坐标预检、隔离联合调度及回执异常测试通过，生产双侧事务和客户端验证待完成，D905–D910 未闭环 |
| F12 UI | PENDING MANUAL | 四标签与双语资源、道路同步保护、窄面板、正式计划三维筛选和旋转按钮无窗口测试通过，M01、M10 待验 |
| F13 预设 | PASS | [30 项矩阵](BRIDGE_PRESET_CATALOG.md) 与正式计划一致，8 组 30 种不同坐标集合，全部通过 ServerWorld 施工和回放。bridge-r8-preset-parity.log、bridge-r8-catalog-ticks.log |
| F14 性能 | PARTIAL | BridgePerformanceTest 8190 格发布、越界零探测及预览清理通过，缺客户端帧、网络与连续峰值 |
| F15 旧插件/服务端 | PENDING MANUAL | bridge-reservation-full.log 本地 8257 通过、2 跳过，服务端冒烟和 GameTest 30 通过，当前 CI 和手动未验 |
| F16 文档/诊断 | PARTIAL | 六份交付快照、595 个双语键和编辑诊断回归，最终版本与客户端证据待补 |

## 阶段对应

IMPLEMENTED 表示代码存在，未代替手动验收。具体测试及失败重跑见开发记录。

| 任务 | 进度 | 证据 | 备注 |
|---|---|---|---|
| R0-01..04 最新基线、运行测试、金样和冻结矩阵 | IMPLEMENTED | [基线](R0_BASELINE.md)，见运行记录 | JDK 25 插桩警告 |
| R1-01 plan/evidence 不变量 | IMPLEMENTED | BridgePlacementPlan、BridgeApproachPlanner、BridgeSupports、CutPlanBoundaryTest、CutEvidenceTest | 材料注册表与客户端未验收 |
| R1-02 真实确认账本与施工生命周期 | IMPLEMENTED | BridgeWriteLedger、BridgeBuild、CutLedgerTest | 仍需真实客户端、跨项目及延迟回调验收 |
| R1-03 附着物、流体、材料准入 | IMPLEMENTED | BridgeSite.sampleExcavation、E08 | 未加载第三方 mod |
| R1-04 GameTest/生产准入/预览 | PENDING MANUAL | E07/E08、CutEvidenceTest、BridgePreview、BridgeCutOutlineRenderer | 埋藏轮廓、客户端会话、真实异步和最终发布门禁未通过 |
| R2-01 梁桥接口、角色 | IMPLEMENTED | BeamLevels、BeamSectionTest#originalPresetsHaveStableWrites、identicalMaterialsDoNotMergeRoles | B201/B202，359 项通过 |
| R2-02 横断面与用途 | IMPLEMENTED | BridgeCrossSection、BridgeCrossSectionEditor、CrossSectionTest | 弹窗真机待测，铁路是视觉道床 |
| R2-03 墩台/引道组合 | IMPLEMENTED | ApproachTransitionTest 与既有墩台回归 | 保留 CUSTOM，TAPERED 显式启用居中渐变 |
| R2-04 护栏与六样式 | IMPLEMENTED | RailingTest、BridgeRailings、BridgeBuild | 真机待测 |
| R3-01 路径与 stationing | IMPLEMENTED | BridgePathTest、BridgeCurveTest | 客户端待测 |
| R3-02 曲线扫掠 | IMPLEMENTED | BridgeCurvedLayout、BridgeCurveTest | curvedSweepHistoryBothDirections 正反向 ServerWorld 施工及历史回放通过 |
| R3-03 纵断面 | IMPLEMENTED | BridgeProfileTest、RailingTest | 真机待验 |
| R3-04 主跨/手动/禁墩及净空 | IMPLEMENTED | BridgeSpansTest | 真机待验 |
| R4-01 拱桥、R4-02 刚构 | IMPLEMENTED | BridgeArchTest、BridgeFrameTest、RailingTest | 真机待验 |
| R5-01 桁架图与真实体素 | IMPLEMENTED | BridgeTrussTest、RailingTest | 真机待验 |
| R6-01 斜拉塔/索/桥面 | IMPLEMENTED | BridgeStayTest、RailingTest | 见工作记录 |
| R7-01 悬索主缆/吊索/锚 | IMPLEMENTED | BridgeSuspensionTest、RailingTest | 见工作记录 |
| R8-01 栈桥、R8-02 廊桥 | IN PROGRESS | BridgeTrestleTest、BridgeCoverTest、RailingTest | 已实现栈桥、廊桥，客户端待验 |
| R8-03 附属、R8-04 预设 | IN PROGRESS | RailingTest、BridgeCatalogTest | 30 项服务端建造和回放通过，附加正交平坡带灯单轨通过 |
| R8-05 四标签最终 UI | IN PROGRESS | | |
| R9-01 只读道路导入 | IN PROGRESS | BridgeRoadImportTest | 有效预览、已保存项目、2–64 点开放中心线，含逐格匹配的等坡及分段坡 |
| R9-02 独占归属和接缝 | IN PROGRESS | BridgeRoadImportTest | 双侧候选、保护区与端部暂扣预检，未接管 |
| R10-01..05 性能、故障、回归、真机、交付 | IN PROGRESS | BridgePerformanceTest 与交付文档 | 本地全量通过，真机与当前 CI 待验 |

## 道路协作证据

以下为 BridgeRoadImportTest 的本机结果。测试方法名按前缀列出。只读检查不构成双侧写入验证。

| 编号 | 状态 | 证据和缺口 |
|---|---|---|
| D901 | PARTIAL | 独立桥施工回归通过，待实机禁用道路插件后施工 |
| D902 | PARTIAL | polylineSlice、diagonalSlice、gradedSources、isolatedCrestAndDip 覆盖裁切、方向、等坡和峰谷重载。resolvedRoadPalette、diagonalGrade 验证主材质与双向斜交标高。BridgeRoadGenerationTest 使用真实生成器验证 X/Z 正反向各 5、8 格宽平路内部 32 格及两端。diagonalGradeAndOuterBandsUseGeneratedSurfaces 双向组合分带和纵坡逐格匹配，斜交每向 413 格区段内道路均有桥面，另有 39 格桥面无同源路面，D902 保持部分完成 |
| D903 | PASS | BridgeRoadImportTest 覆盖修订变化、道路管理器删除边、读期间切换项目读取器、同形重新捕获和保存重载。客户端 M13 另验 |
| D904 | PASS | sliceAndResync 和 resyncKeepsStyleStationLocksAndWorldExclusionsAfterReload 验证重载、样式、站点锁、禁墩区及冲突拒绝 |
| D905 | PARTIAL | BridgeOwnershipTest 16 项验证日志、宿主历史、重新关联和回滚，覆盖提交、撤销、重做最后读取期间历史重置。隔离验证，尚未联动真实生产双侧写入器 |
| D906 | BLOCKED | 双向坡道批次校验期间保护区被占用时零施工写入。reportsSeams 检查 30 列，识别一处缺列、一处高差、桥下及净空各一处。diagonalSeam 核对双向斜交接缝外列。expectedPavement 验证原设计与写入图层差异。foldedSource 验证折线两端 14 列、点缀与抬高列。反查覆盖半开边界、上下层和折线等距拒绝。Partition 按 XYZ 核验正反向各 413 区段内共用、12 端外共用、39 区段内额外桥面。只读候选保留 12 格端外道路、裁去并记录 12 格连续板体，端面清空或下层存在异源预期路面时仍暂扣。单边合并的双向坡段样例各在候选中排除 24 个重复路基，保留 112 个空气写入（84 行车净空、28 边坡开挖）。比较时占用分类与超限拒读通过模拟测试。只读复查验证末格占用、未知和读取期间失效时无法整组省略。新增 D906 服务端 GameTest 在同一坐标依次读取空气、石头、水、箱子、空气，验证方块状态和方块实体未被读取改变，低于世界底部返回未知。未覆盖真实客户端权限、卸载区块和施工前复查。双方施工输入的只读核对覆盖斜交、分带与坡道，错位、图层或目标改变、缺格均拒绝。只读复查绑定计划实例、分区和完整归属日志，验证摘要相同的日志变更与计划替换。同步复查预留已验嵌套拒绝、重做分支保留、异常释放和历史重置。桥梁执行器已验读取期间取消零发送、撤销失效后重试。共用调度器已验取消时保留在途回读、道路部分撤销不覆盖未发送位置。独立桥梁已验批次原值不可读及发送前变化时停止，部分撤销保留外部改动。隔离联合批次已验保护区中断、仅回放确认位置和超时冻结。宿主联合历史已通过模拟世界部分撤销、队列拒绝重试、重复回调与代次失效验证。联合历史已验完整清单、模拟上下文失效和内存中断记录。阶段间等待、异常结算日志重载及未确认位置阻断已验。回调前重开 PENDING 日志已验跨连接、跨项目重叠阻断和维度隔离。同进程多通道锁冲突、重复释放及异常记录保留已验。jointRoadReplay 在 ServerWorld 验证保护区拦截、联合写入及两轮撤销逐格回读。真实客户端异常退出及双侧生产提交与回放仍待验 |
| D907 | PARTIAL | 斜向、附属带、纵坡正反向六组施工顺序哈希在桥梁读取前后相同。平交、分层自交元数据与隧道衬砌均阻断单边归属。440d0730e 同输入六组全部匹配，R04/R09/R11 生成至快照均拒绝单边归属，R06 自动桥梁与普通路基共存正例、桥梁目标不一致和八种结构风险拒绝通过，待客户端联验 |
| D908 | BLOCKED | 模拟世界中重做遇玩家改动、重复冲突、恢复后逐条发送无重复已验。模拟撤销与重做途中切换维度均停止，返回后旧任务拒绝重试。回读中来源变化时保留未确认日志，重开后重叠施工被拒绝。未启用接管，已建重叠区的生产双方 History 仍待验 |
| D909 | BLOCKED | exactCellComparison、importNeverGrants 验证过期拒绝与导入禁建。模拟首个原值读取或发送前最后一次取消检查期间来源失效，零写入且无历史项。联合 History 已在实际归属日志锁内复查，持锁期间第二会话不能解除归属。双方生产写入器尚未接入 |
| D910 | NOT RUN | M13 仅可执行只读步骤。双会话日志变化与异常的后台检测已自动验证，界面提示和清除结果待真机确认 |

## 客户端脚本

按顺序在可回滚的测试世界执行。先记录版本、项目、维度、服务器和屏幕缩放。每项保留截图、游戏日志、计划哈希、操作前后坐标与实际变化。挖方及接管只核对生产拒绝，完整正向操作需受控验证环境。未执行项不能勾选通过。

| 编号 | 操作 | 预期 | 本轮 |
|---|---|---|---|
| M01 | 打开 Plot，启用/切换桥梁；原五插件分别浏览 | 独立注册正常、四标签可用、无其他 Ghost 被误清 | NOT RUN |
| M02 | 新建两桥、重命名/复制、保存重开、另存为 A→B、加载损坏/备份 | 项目隔离、ID 与参数一致、恢复提示、无误覆盖 | NOT RUN |
| M03 | 正交平板、斜向箱梁、双梁，多跨/水中；比较轴测/Ghost/实际世界 | 主体一致、空腔不填实、桥面连续、墩台完整 | NOT RUN |
| M04 | S 弯曲线、纵断面拖拽/取消/确定、坡度、支撑锁定和禁止区 | 轻量实时示意，不跳标高/不漏块，拒绝非法路径 | NOT RUN |
| M05 | 三种桥台、两端不同引道、低地填方、提升/降低桥头 | 支撑和铺装无空洞，AUTO/MANUAL 连贯 | NOT RUN |
| M06 | 有限挖方：可见轮廓埋入地面，变更地形/邻接，合法 CUT，撤销重做、拒绝危险材料 | 轮廓位置准确，不碰计划外方块；全部可恢复，冻结/解冻语义正确 | NOT RUN |
| M07 | 拱桥实腹/空腹/穿越、V 刚构，调整参数从小到大 | 拱洞、拱脚/梁腿连接和净空，无假结构 | NOT RUN |
| M08 | Warren/Pratt/Howe、左右索面、斜拉/悬索三类样式 | 细杆/索可辨，锚点准确，非实体填满 | NOT RUN |
| M09 | 栈桥、廊桥、护栏/灯、轨道（合法组合） | 支撑、屋顶、入口、附属物好看且不穿通行区 | NOT RUN |
| M10 | 快速切预设、调整宽度、高 DPI/320px 窄面板、双语、方块选择 | 紧凑、布局可操作、无卡顿和裸键 | NOT RUN |
| M11 | 构造中取消、重开面板、重复点击、Ctrl+Z/Y、History 多步跳转、外部改方块冲突 | 正确进度/取消/历史，其他插件操作不受影响 | NOT RUN |
| M12 | 预览后换维度、切项目、断开连接、退出重进；施工中切换 | 已确认记录/异常 journal 正确，轮廓与任务不串 | NOT RUN |
| M13 | 选道路区段、导入、编辑桥、来源变化；受控接管和解除 | 源过期提示，两端接缝完整，独占责任，不自动拆世界 | NOT RUN |
| M14 | 代表 50/200/500 格或超预算场景，多次取消/刷新 | 合法大小可响应，超限早拒、无崩溃/泄漏 | NOT RUN |
| M15 | 原有道路纵断面、交叉口/隧道/边坡，建筑/图案/电力/土方各生成与撤销 | 无非桥梁功能回归；History 不混乱 | NOT RUN |

放行前需要核验最新 CI、补齐接管事务和双侧计划验证、完成客户端验收并取得最终发布确认。当前无需逐阶段签字。
