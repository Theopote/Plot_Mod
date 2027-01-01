# 桥梁设计器实现架构

2026-12-28 工作树快照，后续增量见开发记录。道路接管仍冻结；挖方施工已在 ce6307740 解除冻结，但客户端/服务端最终验收仍待补。交付边界见 [验收矩阵](BRIDGE_FINAL_ACCEPTANCE.md)。

## 数据与作用域

入口 BridgeDesignerPlugin 通过 BridgeProjectEvents 和 BridgeCoordinator 切换 BridgeSession。会话以项目 ID 和标准化绝对路径隔离。BridgeStore 将身份映射为文件 UUID，未保存工程用 drafts 子目录。先保存后发布会话变更。不能从同名工程猜测来源。保存、另存、异常恢复及迁移应一并审查。

BridgeProject.schemaVersion 为 1。Design 保存 UUID、revision、名称、世界 XZ 路径、行走面 Y、Section、可选 profile、spans 和 source。Design.edit 增加版本，copy 创建新 UUID 并保留来源限制。Section 保存实际展开的结构尺寸、材质、横断面、支撑、桥台、引道、专用结构参数与廊桥。BridgeStore 省略空扩展，保持旧文件默认行为。不能据此推断旧插件可读取新字段。

## 设计历史和地形示意

BridgePanel 对当前桥保留 40 步设计历史。编辑和回放先持久化，再移动历史栈。版本递增，恢复时包含道路来源切片。世界施工仍由共享 CommandService 负责。设计编辑尊重宿主的施工、回放及恢复占用状态。

BridgeRuntime 的纵断面缓存仅供显示，失去项目或世界身份即清除。净空计算对地形和纵坡两条分段直线的所有折点求值，缺测区间不作推断。现场改变后需要重新采样，不允许把示意缓存作为正式地形证据。

## 从草稿到世界

1. BridgePanel 保存未提交输入。BridgePath 处理有方向的中心线，BridgeProfile 计算标高，BridgeSpans 保留人工站点、锁与排除区。BridgePathFit 只调整可适配的尺寸，经过 prepare 后交还草稿。预设卡片由测试场景生成，不作施工证据。
2. BridgePlanner.prepare 计算桥面、构件离散和支撑布局。梁式及栈桥可用的路径组合由实际校验决定。拱、刚构、桁架、斜拉、悬索使用直线平坡约束。BridgeRod 离散杆件，BridgeCrossSection.Partition 分配桥面单元。
3. Layout.finish 经 BridgeSite 验证材质与世界列，BridgeSupports、BridgeApproachPlanner 等共享地形预算。栏杆、灯、轨道与廊桥并入同一批 writes 和角色表。地形快照绑定 key，调用方必须使用最终 plan.key()。每个位置只有一个目标。BridgePlacementPlan 在复制和排序前按 SlabPlanner.MAX_WRITES（当前 65536）检查写入上限，含 AIR。缺失角色的旧快照仅供预览。普通施工与联合核对都要求角色表完整，且有地形快照时 key 必须包含该快照摘要。服务端原生材料回归与客户端共享 BridgeSite.verifyMaterial。写入哈希不替代项目、版本、世界连接、维度、投影、地形、材质、算法和策略校验。
4. BridgePreview 用服务实例和 UUID 限定 Ghost 所有者。过期 token 不得重新发布。AIR 切挖仅显示轮廓。BridgePlacementPlan.isUsableForPreview 与 isEligibleForConstruction 分开；importOnly 不可施工，已准入的正式切挖可随计划施工并撤销。
5. BridgeRuntime.build 再验项目、权限、世界、快照和可达性。BridgeBuild.startOwned 进入共享 History 与 checked placement，按 executionWaves 等待前置确认。BridgeSupports.Snapshot.stageReady 由生产入口和 ServerWorld 测试共用。每列按实际墩帽底部与顶部区分墩身、墩帽和上部。检查整批所需支撑，混合批次含上部时须核验完整承托。基础先于上部，塔和锚先于索，柱先于屋顶，桥面先于栏杆和轨道，灯最后。撤销逆批次，重做复查。只有可确认的成功位置进入可回放范围。BridgeRecovery 保存需核对记录，重叠操作受阻。客户端观察不等同于服务端归属证明。

## 跨插件边界

RoadSystemPlugin 在启用后注册 RoadSectionView.Reader，停用时解除。桥梁无道路 UI 依赖。道路区段视图来自有效预览，携带项目、文件、世界、投影、道路和边 ID、revision、里程、路面 Y 与分带。单条开放中心线支持 2–64 个顶点。RoadSectionView 按累计水平里程插值裁切，在区间内保留折点，BridgePath 校验施工几何。旧直线存档可省略 via，来源带纵坡时对每个桥面坐标验证道路栅格标高。BridgeRoadImport.checked 优先验证原等坡方案。若有不匹配，按每次单格升降在里程前后各 0.75 格放置控制点，控制点采用相对导入区间的百万分比。相邻坡段之间至少留 1.01 格平段以容纳量化误差，最多 62 个控制点。再次调用 BridgePlanner.prepare 比对全部桥面列，失败即拒绝。同步与新建使用同一检查。RoadSectionSnapshot 在停用清除前复制 placementRecords 与 expectedRoadSurfaces，合计多于 32768 条时保留导入、拒绝比较。快照按位置复制聚合计划的 placementClearancePurposes，候选只统计保护空间内实际清空目标的用途。旧读取器按未知处理。道路层名 TUNNEL 不代表隧道洞身，清空用途也不证明道路边归属。RoadPreviewManager 的 lastEdgeResults 可能来自断面采样或完整预览，不能单独证明最终写入归属。捕获后不持有世界或活动计划。重新激活、切换项目、网络改版、地形世代失效或插件卸载均使旧视图不可用。BridgeRoadImport 创建独立只读来源设计，显式同步保留用户断面。除逐点比较外，BridgeRoadSeams 检查桥面下方写入（包括清空）、净空内非空气目标和同源半开里程重叠。对未改线且道路在对应端延伸至少一格的直线或折线，检查外邻列的同道路预期路面及实体写入，缺列、多层或高差超过一格分别告警。斜交接缝取端部外侧四邻列，按列中心投影裁去道路范围外和侧缘列。相同外列只计一次，但与所有相邻桥面比较高差。折线用两端局部切向量投影四邻列，正交段采用正式施工的半宽吸附规则。端点距转点不足两格时跳过该端。没有道路排除、转移所有权、清理旧世界或跨插件事务。

RoadSectionSnapshot.bands 从 ResolvedCrossSection 复制行车道、路肩、自行车道、人行道和中央分隔带的主材质。RoadSectionView.Palette 随来源持久化并参与摘要。没有 palette 的旧存档继续省略该字段，沿用原材质。新建导入时按分带赋值，重新同步仅刷新来源、线位和纵断面。标线、混合点缀和抬高的路缘不做逐格复刻。

道路生成器的 ExpectedRoadSurface.roadId 实际携带边 ID。RoadSectionSnapshot.copy 只把匹配所选边的路面映射到父道路身份，其他边和路口不算匹配。它分别保存 expectedRoadSurfaces 的材质、图层和道路 ID，以及 placementRecords 与 placementLayers 的实际计划目标和图层。BridgeRoadImport.compare 保留全部写入重叠统计，仅在同源预期路面与桥面 XYZ 匹配时计算三类设计差异。缺失写入不等于缺失设计。

RoadSectionSnapshot.alignRaster 在记录预算内核对至少 5 格长的正交直路。去掉两端各一格，要求所有内部横排都由同一边提供、覆盖列集合相同、连续且与断面宽度相符。把最小方块坐标加半宽作为桥梁横向中心，偏移超过一格就保留原线位。Bands.rasterCenter 参与摘要和存档，旧版本缺省不写。导入提示、正式路径与接缝判定共用 BridgeRoadImport.path。原始来源坐标和纵向里程不变。对有纵坡数据且端点为整数的正交段，按各内部横排方块中心距起点的绝对距离向下取整，定位来源高度数组。仅在各排内部标高一致且所有校正量不超过一格时整体采用。首末采样保留。未通过时沿用原纵坡采样。

RoadSectionSnapshot.surfaces 只导出所选边的预期路面坐标，最多 32768 条。RoadSectionView.selectedSurfaces 复核项目来源、版本、摘要和实例。BridgeRoadImport.coverage 以原始道路的最近线段投影、半开里程和精确 XYZ 检查桥面。等距线段对区间归属结论不一致时不输出覆盖统计。未匹配的首格按 X、Y、Z 排序，避免集合遍历顺序影响结果。反查只看区段内预期路面，正查遍历全部桥面。

BridgeRoadImport.Partition 对区段内预期路面与全桥桥面坐标的并集逐格分类。SHARED 与 ROAD_ONLY 分别表示同高共用和道路独有。END_SHARED 与 END_EXTRA 区分端外有无同源路面。区段内未匹配桥面按同列是否有其他高度的道路期望分为 HEIGHT_MISMATCH 与 DECK_EXTRA。otherOverlaps 单列非桥面或非同源路面的实际重叠写入，包括清空。分类与计数在比较时一次性生成。该结果没有写入或排除权限。

BridgeOwnership.Watch 只负责显示失效。比较面板每秒最多启动一次日志读取，已有读取未完成时不再提交。后台只读取路径和不可变归属记录，面板在后续帧消费结果。重新比较后不再消费旧任务的结果。轮询不提供写入许可。

BridgeOwnership.Reservation 只绑定已有归属。BridgeRoadBatch.History 先锁定归属日志并核验完整记录，再申请恢复记录，最后提交调度器。调度结束并处理恢复日志后关闭归属锁通道。重新捕获相同几何的道路也会使旧任务失效。归属锁不限制其他会话保存桥梁项目，因此在最后一次道路读取之后再次核验设计，联合调度每批开始前和结算时检查磁盘版本。该路径没有向客户端授予施工权限。

BridgeBuild 在施工、撤销和重做首次派发前通过 BridgeRecovery.prepare 持久化预约。PENDING 的 unconfirmedWrites 覆盖本次请求，protectedPositions 记录只保护、不发送的坐标，包括联合施工省略的净空和回放中已达到目标的位置。旧日志没有该字段时按空列表读取。两类坐标都阻止同世界同维度内的重叠请求。正常完成后释放预约，中断时先写入实际回执再释放。无法保存或释放时，禁止沿用该任务回放。

BridgeOwnership.History 通过 CommandService 预留提交窗口，按项目、快照、历史代次和完整日志校验回放。撤销与重做追加逆向或正向事件，重新关联在一次发布中替换归属。生产界面仍只读取检查结果。BridgeOwnership 保存设计归属事件，生产比较入口 BridgeRuntime.compareRoad 只读取并显示状态。BridgeSession.ownership 按当前项目身份建立访问端。作用域包含项目 ID、已保存项目路径、世界和维度。每条事件保存桥梁版本、道路边身份、网络版本、投影、来源几何摘要和半开区间。释放必须与活动声明完全一致，保留历史，不删除世界结构。单个日志最多 1024 条事件、4 MiB。

隔离测试调用 commit，在文件锁内比较旧日志与会话存档，复查道路对象身份及切片内容。先同步写入同目录暂存文件，再校验内容并执行 ATOMIC_MOVE。不支持原子替换则失败，不退回普通覆盖。既有锁文件而日志缺失时拒绝读取。该协议只覆盖归属日志，尚不能替代道路文件、桥梁文件和宿主 History 的跨模块事务。两个文件同时被移除、旧全量快照回滚及断电后的目录元数据恢复尚未验证。

BridgeRoadCandidates.derive 将已绑定的桥梁计划与 RoadSectionView.planCells 读取的道路全计划快照投影为不可执行的坐标映射。快照上限 32768，校验来源、修订、摘要、实例和逐格一致性。仅当共用路面的来源、目标、预期材质和可识别的图层一致时，区间内从道路候选去重，区间外从桥梁候选去重。对明确位于区间外且逐格匹配的 END_SHARED，从表面向下只裁连续的 DECK_BODY。遇到其他预期路面、非板体或缺格即停止。裁去的原始写入保留在不可变 clippedBody 中，不计入首个冲突。其余端外桥梁写入暂扣。RoadSectionSnapshot 以完整网络结果中的边键核对单边来源，要求路基目标、图层和上方同边预期路面与总计划一致。遇到路口、交叉、隧道、生成失败或几何边 ID 冲突时不发放匹配标记。只有已去重共用桥面下第一格 DECK_BODY 的同位路基可移入 excludedSubgrade，原写入保留供审计。空气目标不参与。BridgeRuntime.compareRoad 在匹配的世界实例中用 BridgeSite 检查最多 4096 个保护区清空目标。BridgeRoadCandidates.Survey 只保存比较时的空气、占用、未知数量和首个异常位置。超限整组未知。此结果不改变候选集，不能作为施工前置条件的替代。BridgeRoadWindow.check 在同步复查期间预留 CommandService，按命令身份释放。RoadReview 绑定历史代次，重置后失效。该预留不延伸到异步写入。独立桥梁执行器 BridgeBuild 按批核验历史代次、任务和写入集合，并在原方块读取后再次检查取消与访问权限。已发出的写入继续回读以保留部分成功记录。共用 BlockPlacementScheduler 在前一批回读后调用 WriteGuard.beforeBatch。桥梁按批保存最多 40 个原状态，单格派发前复读，发现变化立即中止。未实现此回调的旧守卫保留原行为。BridgeRoadBatch 在隔离验证中组合双侧目标、保护区复读与底层 WriteGuard，仅对成功回读的索引保存撤销原值。回读超时后阻止该记录继续发送。BridgeRoadBatch.History 通过 CommandService.AsyncReplay 预留宿主施工窗口，以一条历史保存确认位置。撤销逆序，重做正序。失败后从剩余位置重试，重置历史后旧代次失效。联合启动按道路原始记录施工排序和桥梁依赖阶段顺序核对完整清单。检测到上下文失效后永久停止该任务，旧任务不能用新世界读数结算。WriteGuard.batchSize 按实体、清空与桥梁依赖阶段切分，前一阶段回读后才能继续。Receipt 只提供内存核对依据。BridgeRecovery.prepare 在同一恢复目录锁内检查计划与保护区，调度前保存并验证 PENDING。异常结算先保存写入证据，再在同一目录锁内按内容和操作 ID 释放待确认记录。读取前核验坐标字段、状态和位置唯一性，损坏记录阻止准入并保留原文件。未收到回调时整个请求保持阻断，重新加载后阻断同世界未确认位置的重叠施工。记录不能授权自动恢复。仅隔离测试注入发送器，生产接管仍关闭。共用 BlockPlacementScheduler 在原方块读取后复查取消标记。发送中取消时先结算本次发送，带回读的任务等待已发送结果。任务队列在取消入口取快照，完成回调新建任务不受上次取消影响。BridgeRuntime.recheckRoad 在复查前后重建比较数据，核对正式计划实例、完整分区、候选、接缝与 BoundReview 中的完整归属日志及摘要，再由 BridgeRoadCandidates.recheck 重新读取占用，前后核验上下文。BridgeRoadAudit 核对道路记录坐标与索引、桥梁正式写入列表、原共用路面、接缝归属、冲突交集及省略坐标。界面展示模拟省略数量与分工计数。写入器不消费这些结果。无法证明归属的写入保留供冲突检查。统计所有剩余 XYZ 交集、桥面下方与净空内的道路写入和未解决边界格。保护区包含空气写入。结果随 RoadReview 失效，不下发宿主命令，不修改任一正式计划。

RoadSectionView.Accent 记录行车道点缀材质和比例，参与来源摘要。旧存档缺省为空。BridgeRoadSeams 根据同源预期路面统计点缀列和净空内抬高的边缘列，不用随机采样重建路面。BridgeRuntime.RoadReview 绑定桥梁预览令牌、项目对象和道路快照实例。生成前后与展示时检查，几何相同的重新捕获也会使旧结果失效。

## 线程与限制

面板、当前道路选择与活动世界读取使用宿主客户端上下文。不得把世界引用交给后台任务。服务端测试用独立结构场地与同步队列，不能代表远程客户端。当前保护线为 SlabPlanner.MAX_WRITES=65536、MAX_COLUMNS=16384、MAX_ROWS=2048，ProbeBudget.READ_LIMIT=65536、MAX_COLUMNS=1024；扩容后的客户端帧率/网络/连续峰值仍待验收。各族示例见 [预设目录](BRIDGE_PRESET_CATALOG.md)。

## 三维预览

设计页与预设浏览器采用平地示例。生成页的 BridgePlanInspector 只读 BridgeRuntime.currentPlan，先按角色筛选正式实体，再交给 BridgeOrbitPreviewRenderer 做表面剔除和限量显示。筛选不产生新计划，不改变世界 Ghost、历史或施工入口。

## 诊断与构建检查

BridgePanel 和 BridgeCrossSectionEditor 通过 BridgeRuntime.validationDiagnostic 选择字段提示或规划错误。未知异常不会直接拼成语言键。BridgeUiAuditRegressionTest 校验双语键和错误映射。Gradle check 依赖 verifyPluginJar，检查重映射后的正式包中六个插件入口及桥梁语言资源，同时排除桥梁测试类和 CutLifecycleFixture。测试专用源码仍只接入 test 和 gametest。

## 源码导航

| 检查入口 | 关键调用和边界 |
|---|---|
| [BridgeDesignerPlugin](../../src/main/java/com/plot/plugin/BridgeDesignerPlugin.java) | onEnable、switchProject、releasePanel、onDisable 管理实例 |
| [BridgeStore](../../src/main/java/com/plot/plugin/bridge/BridgeStore.java) | load、decode、encode、verifyUnchanged、save 保证 schema 往返和并发改动拒绝 |
| [BridgePlanner](../../src/main/java/com/plot/plugin/bridge/BridgePlanner.java) | plan → prepare → Layout.finish，先计算布局再读场地 |
| [BridgeApproachPlanner](../../src/main/java/com/plot/plugin/bridge/BridgeApproachPlanner.java) | assertCutPlanConsistency 对照 AIR、占用与证据 |
| [BridgePlacementPlan](../../src/main/java/com/plot/plugin/bridge/BridgePlacementPlan.java) | isUsableForPreview 与 isEligibleForConstruction，后者额外检查 importOnly 和 hasFormalCuts |
| [BridgePreview](../../src/main/java/com/plot/plugin/bridge/BridgePreview.java) | begin、publish、require、clear 管理 token 和 GhostBlockOwners.BRIDGE |
| [BridgeRuntime](../../src/main/java/com/plot/plugin/bridge/BridgeRuntime.java) | build 现场准入，compareRoad 要求绑定快照的当前计划 |
| [BridgeBuild](../../src/main/java/com/plot/plugin/bridge/BridgeBuild.java) | startOwned、executionWaves、runWave、WriteGuard.baseline、observed 和共享历史 |
| [BridgeRecovery](../../src/main/java/com/plot/plugin/bridge/BridgeRecovery.java) | check、save 保护需人工核对的坐标 |
| [RoadSystemPlugin](../../src/main/java/com/plot/plugin/RoadSystemPlugin.java) | readSelectedSection、captureSection，选择有效性与停用快照 |
| [BridgeRoadImport](../../src/main/java/com/plot/plugin/bridge/BridgeRoadImport.java) | create、resync、checked、compare 仅处理设计与计划数据 |
