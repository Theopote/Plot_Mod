# Plot Bridge Designer — 连续研发与最终验收跟踪表

> 使用方式：与 Complete_Development_v2.0.md 同时交给 Codex。在仓库中将本模板复制为 docs/bridge/BRIDGE_DEVELOPMENT_STATUS.md，逐项填写实际证据。不要预填 PASS，也不要修改历史验收结果。本文仅用于跟踪，主规范为所有任务的具体行为和门槛。

## 1. 基线

- 文档核对基线：630b08ff0c71ec53e0b9b9b5d7818dafb8690e54
- 实际 checkout HEAD：630b08ff0c71ec53e0b9b9b5d7818dafb8690e54
- branch / 初始 dirty 状态：master，仅启动说明、总纲、跟踪模板未跟踪
- 实际 Java / Minecraft / Fabric / Gradle：Temurin 25.0.4.1 / 1.21.10 / Loader 0.18.4 + API 0.138.4 / 9.9.4，Loom 1.15.5
- 上次继续点：R1-04，见下方工作记录
- 挖方生产状态：本基线冻结
- 道路接管生产状态：本基线尚未实现
- 上次自动化证据：[GitHub CI 49964436997](https://github.com/Theopote/Plot_Mod/actions/runs/49964436997) 五项通过；本地运行见下表。
- 最新确认的阻塞/风险：见主规范 §1.5；记录修复或反证。

状态：NOT STARTED / IN PROGRESS / IMPLEMENTED / PASS / PENDING MANUAL / BLOCKED / FAIL / NOT RUN。PASS 必须带实际证据。变更 commit 可暂记本地 diff，不能伪造 SHA。

## 2. 工作包跟踪

| 包 | 任务 | 基线状态 | 本次状态 | 源码/测试证据 | 未关闭项与下一任务 |
|---|---|---|---|---|---|
| R0 | R0-01..04 最新基线、运行测试、金样和冻结矩阵 | PARTIAL | IMPLEMENTED | [基线](R0_BASELINE.md)，见运行记录 | JDK 25 插桩警告 |
| R1 | R1-01 plan/evidence 不变量 | PARTIAL | IMPLEMENTED | BridgePlacementPlan、BridgeApproachPlanner、BridgeSupports、CutPlanBoundaryTest、CutEvidenceTest | 材料注册表与客户端未验收 |
| R1 | R1-02 真实确认账本与施工生命周期 | PARTIAL | IMPLEMENTED | BridgeWriteLedger、BridgeBuild、CutLedgerTest | 仍需真实客户端、跨项目及延迟回调验收 |
| R1 | R1-03 附着物、流体、材料准入 | PARTIAL | IMPLEMENTED | BridgeSite.sampleExcavation、E08 | 未加载第三方 mod |
| R1 | R1-04 GameTest/生产准入/预览 | PARTIAL | IN PROGRESS | | |
| R2 | R2-01 梁桥接口、角色 | PARTIAL | NOT STARTED | | |
| R2 | R2-02 横断面与用途 | NOT STARTED | NOT STARTED | | |
| R2 | R2-03 墩台/引道组合 | PARTIAL | NOT STARTED | | |
| R2 | R2-04 护栏与六样式 | NOT STARTED | NOT STARTED | | |
| R3 | R3-01 路径与 stationing | PARTIAL（直线已实现） | 待填 | | |
| R3 | R3-02 曲线扫掠 | NOT STARTED | NOT STARTED | | |
| R3 | R3-03 纵断面 | PARTIAL（水平已实现） | 待填 | | |
| R3 | R3-04 主跨/手动/禁墩及净空 | PARTIAL（既有跨数/间距） | 待填 | | |
| R4 | R4-01 拱桥、R4-02 刚构 | NOT STARTED | NOT STARTED | | |
| R5 | R5-01 桁架图与真实体素 | NOT STARTED | NOT STARTED | | |
| R6 | R6-01 斜拉塔/索/桥面 | NOT STARTED | NOT STARTED | | |
| R7 | R7-01 悬索主缆/吊索/锚 | NOT STARTED | NOT STARTED | | |
| R8 | R8-01 栈桥、R8-02 廊桥 | NOT STARTED | NOT STARTED | | |
| R8 | R8-03 附属、R8-04 预设 | NOT STARTED | NOT STARTED | | |
| R8 | R8-05 四标签最终 UI | PARTIAL | NOT STARTED | | |
| R9 | R9-01 只读道路导入 | NOT STARTED | NOT STARTED | | |
| R9 | R9-02 独占归属和接缝 | NOT STARTED | NOT STARTED | | |
| R10 | R10-01..05 性能、故障、回归、真机、交付 | NOT STARTED | NOT STARTED | | |

阶段停止点：R1-04 预览和生产入口
下一最先可执行任务：R1-04 生产入口隔离、Ghost 生命周期和角色统计
安全冻结是否变化：否（证据及确认人，不得提前解除）

### CUT 风险关闭记录

| ID | 修复/反证 | 实际生产测试 | 状态 |
|---|---|---|---|
| CUT-01 | 确认账本，不猜 AIR/need | | 待填 |
| CUT-02 | 完整各阶段校验 | | 待填 |
| CUT-03 | S baseline/支撑复读 | | 待填 |
| CUT-04 | 附着/流体/重力副作用 | | 待填 |
| CUT-05 | 不可变边界 AIR invariant | CutPlanBoundaryTest + H534/H546，尚需注册表材料复核 | IN PROGRESS |
| CUT-06 | GameTest 和生产入口，不存在旁路 | | 待填 |
| CUT-07 | Ghost 会话生命周期和埋藏轮廓 | | 待填 |
| CUT-08 | role 统计 | | 待填 |
| CUT-09 | 全证据 identity/依赖 | cut-v2 纳入邻接、标高与材料，尚需身份变更测试 | IN PROGRESS |
| CUT-10 | 无效标高/计数/UI | | 待填 |

## 3. 分阶段测试覆盖索引

逐项展开主规范测试 ID 并绑定真实 TestClass#method、fixture、结果和证据；下面区间不是单个测试可替代的总数。

| 范围 | 对应工作包 | 实际测试方法/报告 | 状态 |
|---|---|---|---|
| E01–E12 | R1 | | 待填 |
| B201–B210 | R2 | | 待填 |
| P301–P312 | R3 | | 待填 |
| A401–A409 | R4 | | 待填 |
| T501–T509 | R5 | | 待填 |
| C601–C609 | R6 | | 待填 |
| S701–S708 | R7 | | 待填 |
| X801–X809 | R8 | | 待填 |
| D901–D910 | R9 | | 待填 |

实际 CI / JUnit / GameTest 日志（每次运行 append 一行）：

| 日期 | HEAD/本地 diff | 实际命令 | exit code | 通过/失败/跳过 | 日志/报告链接或路径 | 结果 |
|---|---|---|---:|---|---|---|
| 2026-12-17 | 基线 | gradlew.bat --version（沙箱） | 1 | 未运行 | wrapper zip.lck 拒绝访问 | BLOCKED |
| 2026-12-17 | 基线 | gradlew.bat test build runServerSmoke runGameTest --continue | 0 | 7846/0/2，GameTest 19/0/0 | bridge-baseline.log | PASS，JaCoCo 0.8.12 对 JDK 25 部分类插桩报 major 69，不能据此保证覆盖率完整 |
| 2026-12-17 | 本地第一轮 | gradlew.bat test --tests com.plot.plugin.bridge.* | 0 | 342/0/0 | bridge-r1.log | PASS，同样存在插桩警告 |
| 2026-12-17 | 本地第二轮 | gradlew.bat -Dorg.gradle.java.home=JDK21 test --tests com.plot.plugin.bridge.* | 0 | 343/0/0 | bridge-evidence.log | PASS |
| 2026-12-17 | 本地第三轮 | gradlew.bat -Dorg.gradle.java.home=JDK21 test --tests com.plot.plugin.bridge.* | 0 | 344/0/0 | bridge-neighbors.log，build/test-results/test | PASS |
| 2026-12-17 | R1-01 | gradlew.bat -Dorg.gradle.java.home=JDK21 test --tests com.plot.plugin.bridge.* | 0 | 349/0/0 | bridge-support.log | PASS |

| 2026-12-17 | R1-02 | gradlew.bat -Dorg.gradle.java.home=JDK21 test --tests com.plot.plugin.bridge.* | 0 | 349/0/0 | bridge-ledger.log | PASS |
| 2026-12-17 | R1-02 | 同上 | 1 | 352/1/0 | bridge-replay.log | FAIL，部分重做把 CUT 误归为上部结构 |
| 2026-12-17 | R1-02 | 同上 | 0 | 353/0/0 | bridge-replay-fixed.log | PASS，修复 isApproachWrite 与分层分类 |
| 2026-12-17 | R1-02 | 同上 | 0 | 355/0/0 | bridge-phase.log | PASS |

| 2026-12-17 | R1-03 | gradlew.bat -Dorg.gradle.java.home=JDK21 test --tests com.plot.plugin.bridge.* runGameTest --continue | 1 | 353/2/0，GT 19/1/0 | bridge-admission.log | FAIL，铺装相邻变化与 A507 |
| 2026-12-17 | R1-03 | 同上 | 1 | 354/1/0，GT 19/1/0 | bridge-admission-recheck.log | FAIL，邻接桥面目标与 A507 超平坦草层 |
| 2026-12-17 | R1-03 | 同上 | 0 | 355/0/0，GT 20/0/0 | bridge-admission-fixed.log | PASS |
| 2026-12-17 | R1-04 | 同上 | 0 | 355/0/0，GT 22/0/0 | bridge-e07.log | PASS |

JDK21 路径为 C:/Program Files/Eclipse Adoptium/jdk-21.0.4.7-hotspot。日志位于工作区根目录，未纳入 Git。git diff --check 返回 0（换行符提示）。基线全量结果不能替代修改后的全量验收。

### R1-01 本地修改记录

BridgePlacementPlan 构造时校验正式 AIR。BridgeApproachPlanner.Terrain 复制集合，核对 G/W/S/F、SAFE、深度、列与坐标、共用基线、邻接覆盖。邻接空串沿用 Sample.air 表示。未改施工、History、项目注册、其他插件或旧测试。仍须核实真实世界采样、注册表状态、身份及生命周期，不能解冻。

CutPlanBoundaryTest 新增 airRequiresEvidenceEvenWithoutTerrain、matchingKeysCannotMaskInvalidColumns、conflictingNeighborCannotOverrideSupport、neighborCoverageRequiresEverySideAndTop。属于边界单测，未代替 E01–E12。后续继续阅读总纲对应章节和旧阶段记录，真实客户端、benchmark、修改后全量、最终文档均 NOT RUN。

CutEvidenceTest#completeColumnsAndExactSurfaceForPaveAndRetain 覆盖 E01、E02 深度 1–5 与 S/F；preflightChecksBothSupportsAndAllClears 覆盖 E04 逐层改动；unmodifiedBearingMustNotBeCut 覆盖未写入承托；outsideNeighborChangesIdentityWithoutChangingWrites 验证相同 writeHash 与不同地形 key、旧 token；noMeasuredGroundHasNoPredictedCutOrReadyState 验证无地面诊断。铺装复用 S 快照，未测量地面不参与估算。均为 JUnit，非客户端验证。

### R1-02 本地修改记录

BridgeBuild.executionWaves 保留逻辑波次，按 Y 拆分实际调度，反向回放。BridgeWriteLedger 在含 CUT 的计划上记录全部目标及邻接、支撑与净空，依据 successfulWriteIndices 更新，未知发送拒绝继续。回放缺失索引直接拒绝。CutLedgerTest#pendingAirCannotBecomeUnchangedOrConfirmed、confirmedLayerTamperedBeforeNextAcknowledgementStopsDependents、phaseRequiresExactConfirmationAndRechecksSupports、postBuildChecksRetainedFoundationAndNeighbors、cancelledLayerOnlyReplaysConfirmedHistory、neverObservedDispatchBlocksFurtherLayersAndReplay 覆盖 E04/E05/E09 的部分场景。共享 BlockPlacementScheduler 使用测试 writer，真实网络、断线、项目切换、journal 故障及混合结构 E06 仍需验收。

### R1-03、R1-04 真实世界记录

共享 BridgeSite.sampleExcavation 对同一 BlockState 分类、判断可清除性和邻接风险。cut-v3 覆盖 S 水平邻居、完整计划内邻接目标。未知材料默认拒绝。A507 的原场景从相对 y=1 向下超出测试场地，S 邻接读到 y=-61 的草方块；整体抬高至 y=9，未改变原断言。BridgeUnderwaterGameTest#e08_excavationSideEffects 使用实际侧挂火把和注册状态，含液体、重力、植物、轨道、红石、方块实体、结冰类。未运行第三方 mod。

BridgeUnderwaterGameTest#e07_cutPaveAndReplay、e07_cutRetainAndReplay 在 ServerWorld 以正常 flags 3、同步 checked 适配、BridgeBuild 命令验证施工、撤销、重做。第 12/24/36 tick 逐坐标对照见证区原态/目标，检查掉落和下落方块实体。非客户端异步网络及共享 History UI 证明，发布冻结。

性能指标见主规范 R10；硬件、JDK、场景、p50/p95、内存峰值、probe/候选/写入数、取消时间、预算上限均要填写，未运行记录 NOT RUN。

## 4. 最终验收摘要（验收标准见主规范 §15）

| Gate | 结果 | 证据及遗留 |
|---|---|---|
| F01 数据/兼容 | NOT RUN | |
| F02 身份/生命周期 | NOT RUN | |
| F03 正式 plan | NOT RUN | |
| F04 几何 | NOT RUN | |
| F05 路径/纵断面 | NOT RUN | |
| F06 构件 | NOT RUN | |
| F07 地形 | NOT RUN | |
| F08 挖方 | NOT RUN | |
| F09 Ghost | NOT RUN | |
| F10 施工/History | NOT RUN | |
| F11 道路协作 | NOT RUN | |
| F12 UI | NOT RUN | |
| F13 预设 | NOT RUN | |
| F14 性能 | NOT RUN | |
| F15 旧插件/服务端 | NOT RUN | |
| F16 文档/诊断 | NOT RUN | |

手工验收 M01–M15（主规范 §15.5）：目前均为 NOT RUN（此模板不代表后来测试结果）。为每项填写版本、fixture、截图/录屏或复现、预期/实际；无 GUI 不伪造。M06/M12 与挖方解冻相关；M13/M15 与道路接管相关。

## 5. 发布保护线（最后签字）

- [ ] 所有必要 R 包和 F gate 均通过；P0/P1 已关闭，无伪造证据。
- [ ] 挖方 E01–E12、必要客户端 M06/M12 及统一生产入口符合；项目负责人明确批准发布准入。
- [ ] 道路接管 D905–D909、M13/M15 及持久化/双方归属验证通过；项目负责人明确批准。
- [ ] 最终源码 commit 与 CI runs 相同；原插件无回归，真实预设矩阵已提供。
- [ ] 预设目录、as-built、用户手册、测试报告、最终验收及 BRIDGE_FINAL_REVIEW_HANDOFF.md 完成。
- [ ] git diff --check 与状态已记录；无无关修改、无未授权推送或发布。

最终状态：IN PROGRESS，R1 未闭环，R2–R10 未执行  
最终审查 HEAD：待填  
未关闭风险（级别、文件/方法、实际证据、影响、保护及下一步）：待填  
建议审查者优先阅读：待填  






