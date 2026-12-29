# Plot Bridge Designer — 连续研发与最终验收跟踪表

> 使用方式：与 Complete_Development_v2.0.md 同时交给 Codex。在仓库中将本模板复制为 docs/bridge/BRIDGE_DEVELOPMENT_STATUS.md，逐项填写实际证据。不要预填 PASS，也不要修改历史验收结果。本文仅用于跟踪，主规范为所有任务的具体行为和门槛。

## 1. 基线

- 文档核对基线：630b08ff0c71ec53e0b9b9b5d7818dafb8690e54
- 实际 checkout HEAD：630b08ff0c71ec53e0b9b9b5d7818dafb8690e54
- branch / 初始 dirty 状态：master，仅启动说明、总纲、跟踪模板未跟踪
- 实际 Java / Minecraft / Fabric / Gradle：Temurin 25.0.4.1 / 1.21.10 / Loader 0.18.4 + API 0.138.4 / 9.9.4，Loom 1.15.5
- 上次继续点：R9-01/02，见下方工作记录
- 挖方生产状态：本基线冻结
- 道路接管生产状态：只读导入与比较，生产接管冻结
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
| R1 | R1-04 GameTest/生产准入/预览 | PARTIAL | PENDING MANUAL | E07/E08、CutEvidenceTest、BridgePreview、BridgeCutOutlineRenderer | 埋藏轮廓、客户端会话、真实异步和最终发布门禁未通过 |
| R2 | R2-01 梁桥接口、角色 | PARTIAL | IMPLEMENTED | BeamLevels、BeamSectionTest#originalPresetsHaveStableWrites、identicalMaterialsDoNotMergeRoles | B201/B202，359 项通过 |
| R2 | R2-02 横断面与用途 | NOT STARTED | IMPLEMENTED | BridgeCrossSection、BridgeCrossSectionEditor、CrossSectionTest | 弹窗真机待测，铁路是视觉道床 |
| R2 | R2-03 墩台/引道组合 | PARTIAL | IMPLEMENTED | ApproachTransitionTest 与既有墩台回归 | 保留 CUSTOM，TAPERED 显式启用居中渐变 |
| R2 | R2-04 护栏与六样式 | NOT STARTED | IMPLEMENTED | RailingTest、BridgeRailings、BridgeBuild | 真机待测 |
| R3 | R3-01 路径与 stationing | PARTIAL（直线已实现） | IMPLEMENTED | BridgePathTest、BridgeCurveTest | 客户端待测 |
| R3 | R3-02 曲线扫掠 | NOT STARTED | IMPLEMENTED | BridgeCurvedLayout、BridgeCurveTest | 见工作记录 |
| R3 | R3-03 纵断面 | PARTIAL（水平已实现） | IMPLEMENTED | BridgeProfileTest、RailingTest | 真机待验 |
| R3 | R3-04 主跨/手动/禁墩及净空 | PARTIAL（既有跨数/间距） | IMPLEMENTED | BridgeSpansTest | 真机待验 |
| R4 | R4-01 拱桥、R4-02 刚构 | NOT STARTED | IMPLEMENTED | BridgeArchTest、BridgeFrameTest、RailingTest | 真机待验 |
| R5 | R5-01 桁架图与真实体素 | NOT STARTED | IMPLEMENTED | BridgeTrussTest、RailingTest | 真机待验 |
| R6 | R6-01 斜拉塔/索/桥面 | NOT STARTED | IMPLEMENTED | BridgeStayTest、RailingTest | 见工作记录 |
| R7 | R7-01 悬索主缆/吊索/锚 | NOT STARTED | IMPLEMENTED | BridgeSuspensionTest、RailingTest | 见工作记录 |
| R8 | R8-01 栈桥、R8-02 廊桥 | NOT STARTED | IN PROGRESS | BridgeTrestleTest、BridgeCoverTest、RailingTest | 已实现栈桥、廊桥，客户端待验 |
| R8 | R8-03 附属、R8-04 预设 | PARTIAL | IN PROGRESS | RailingTest、BridgeCatalogTest | 30 项服务端建造和回放通过，附加正交平坡带灯单轨通过 |
| R8 | R8-05 四标签最终 UI | PARTIAL | PENDING MANUAL | BridgeImGuiTest、BridgeUiAuditRegressionTest、CutEvidenceTest | 正式计划三维筛选与样式栈已验，实机验收由用户执行 |
| R9 | R9-01 只读道路导入 | PARTIAL | IN PROGRESS | BridgeRoadImportTest | 有效预览、已保存项目、2–64 点开放中心线，含逐格匹配的等坡及分段坡 |
| R9 | R9-02 独占归属和接缝 | PARTIAL | IN PROGRESS | BridgeRoadImportTest | 只读 XYZ、桥下、净空、同源重叠及正交、斜交与折线端部预检，未接管 |
| R10 | R10-01..05 性能、故障、回归、真机、交付 | PARTIAL | IN PROGRESS | BridgePerformanceTest 与交付文档 | 本地全量通过，真机与当前 CI 待验 |

阶段停止点：R9 只读导入与预检
下一最先可执行任务：R9-02 D906 复核双侧正式计划与生产准入条件，接续 D908–D909 客户端归属与回放联验及 D910 客户端只读步骤，保留生产准入限制，R8-05 客户端验收，保留 R3-02 扩展验收项。R1 客户端与发布准入继续冻结。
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
| P301–P312 | R3 | BeamSectionTest、BridgePathTest、BridgeCurveTest、RailingTest | PARTIAL |
| A401–A409 | R4 | BridgeArchTest、RailingTest | PARTIAL |
| T501–T509 | R5 | BridgeTrussTest、RailingTest | PARTIAL |
| C601–C609 | R6 | BridgeStayTest、RailingTest | PARTIAL |
| S701–S708 | R7 | BridgeSuspensionTest、RailingTest | PARTIAL |
| X801–X809 | R8 | BridgeTrestleTest、BridgeCoverTest、RailingTest、BridgeCatalogTest、BridgeUnderwaterGameTest | X807 客户端待验，X808 见下方 |
| D901–D910 | R9 | BridgeRoadImportTest | D903、D904 自动化通过，D902 和 D909 部分，事务、真实接缝、手动待验 |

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
| 2026-12-17 | R1-04 | gradlew.bat -Dorg.gradle.java.home=JDK21 test --tests com.plot.plugin.bridge.* runGameTest --continue | 0 | 355/0/0，GT 22/0/0 | bridge-policy.log | PASS |
| 2026-12-17 | R1 修改后 | gradlew.bat -Dorg.gradle.java.home=JDK21 test build runGameTest runServerSmoke --continue | 日志成功，进程句柄已失效 | 7863/0/2，GT 22/0/0 | bridge-r1-regression.log，PLOT_SERVER_SMOKE_PASS | PASS |
| 2026-12-17 | 3be4df535 | gradlew.bat -Dorg.gradle.java.home=JDK21 test --tests com.plot.plugin.bridge.BeamSectionTest | 0 | 1/0/0 | bridge-beam-golden.log | PASS，记录旧三种梁桥哈希 |
| 2026-12-17 | R2-01 | gradlew.bat -Dorg.gradle.java.home=JDK21 test --tests com.plot.plugin.bridge.* | 0 | 359/0/0 | bridge-r2-beam.log | PASS |
| 2026-12-17 | R2-02 | gradlew.bat -Dorg.gradle.java.home=JDK21 test --tests com.plot.plugin.bridge.* | 0 | 363/0/0 | bridge-r2-cross.log | PASS |
| 2026-12-17 | R2-03 | gradlew.bat -Dorg.gradle.java.home=JDK21 test --tests com.plot.plugin.bridge.* | 1 | 365/1/0 | bridge-r2-transition.log | FAIL，最低一级台阶埋地 |
| 2026-12-17 | R2-03 | 同上 | 0 | 366/0/0 | bridge-r2-transition-fixed.log | PASS，保留 G59 拒绝，G55 合法 |
| 2026-12-17 | R2-04 | gradlew.bat -Dorg.gradle.java.home=JDK21 test --tests com.plot.plugin.bridge.* | 1 | 未执行 | bridge-r2-rails.log | FAIL，测试 Kind 导入歧义 |
| 2026-12-17 | R2-04 | 同上 | 0 | 370/0/0 | bridge-r2-rails-fixed.log | PASS，显式导入 |
| 2026-12-17 | R2-04 最终 | gradlew.bat -Dorg.gradle.java.home=JDK21 test build runServerSmoke runGameTest --continue | 0 | 7878/0/2，GT 22/0/0 | bridge-r2-regression.log | PASS，含冒烟 |

| 2026-12-17 | R3-01 里程 | JDK21 test --tests com.plot.plugin.bridge.BridgePathTest | 0 | 3/0/0 | bridge-r3-stations.log | PASS |
| 2026-12-18 | R3-01 编辑器 | JDK21 test --tests com.plot.plugin.bridge.* | 0 | 未单独留存计数 | bridge-r3-editor.log | PASS |
| 2026-12-18 | R3-02 梁带 | JDK21 test --tests com.plot.plugin.bridge.* | 0 | 377/0/0 | bridge-r3-curve.log | PASS |
| 2026-12-18 | R3-02 端部 | JDK21 test --tests com.plot.plugin.bridge.* | 0 | 379/0/0 | bridge-r3-ends.log | PASS |
| 2026-12-18 | R3-02 画布与折点 | JDK21 test --tests com.plot.plugin.bridge.* | 1 | 未运行 | bridge-r3-overlay.log | 道路模块 CrossingGradeClassifier:272 调用不存在的 station() |
| 2026-12-18 | R3-02 隔离诊断 | JDK21 -I build/bridge-check/isolated.gradle test --tests com.plot.plugin.bridge.* | 1 | 未运行 | bridge-r3-isolated.log | 试用 HEAD 道路分类器，测试编译缺 Vec2d 等类型 |
| 2026-12-18 | R3-02 独立输出 | 同上，独立 buildDirectory | 1 | 未运行 | bridge-r3-private.log | HEAD 分类器与本地新增道路测试不匹配，停止使用替换源 |
| 2026-12-18 | R3-02 当前源码 | JDK21 test --tests com.plot.plugin.bridge.* | 1 | 未运行 | bridge-r3-current.log | FlatProfileCompilerTest:207 缺 setTunnelClearHeight |
| 2026-12-18 | R3-02 桥梁测试源码 | JDK21 -I build/bridge-check/bridge.gradle test --tests com.plot.plugin.bridge.* | 1 | 380/1/0 | bridge-r3-scope.log | 全生产源码、仅编译桥梁测试，S 弯反向分带差异 |

| 2026-12-18 | R3-02 修复反向 | JDK21 test --tests com.plot.plugin.bridge.* | 1 | 无可靠计数 | bridge-r3-reverse.log | test 任务 EOFException |
| 2026-12-18 | R3-02 独立输出 | JDK21 -I build/bridge-check/full.gradle test --tests com.plot.plugin.bridge.* | 1 | 未运行 | bridge-r3-verified.log | 编译道路测试期间 build 下多个 class 消失 |
| 2026-12-18 | R3-02 反向复验 | JDK21 -I .gradle/bridge-r3/init.gradle test --tests com.plot.plugin.bridge.* | 0 | 381/0/0 | bridge-r3-check.log | PASS，当前全部生产源码，独立输出，仅编译桥梁测试 |

| 2026-12-18 | R3-02 正交吸附 | JDK21 -I .gradle/bridge-r3/init.gradle test --tests com.plot.plugin.bridge.* | 1 | 发现阶段失败 | bridge-r3-snap.log | 运行时主类文件缺失 |
| 2026-12-18 | R3-02 隔离项目缓存 | 同上加 --project-cache-dir .gradle/bridge-r3/cache | 1 | 383/1/0 | bridge-r3-snap-cache.log | 奇宽桥面接偶宽引道占 28 格，应为 24 格 |
| 2026-12-18 | R3-02 修正引道奇偶 | 同上 | 0 | 384/0/0 | bridge-r3-parity.log | PASS |

| 2026-12-18 | R3-02 全量 | JDK21 --project-cache-dir .gradle/bridge-r3/full-cache -I .gradle/bridge-r3/all.gradle test --continue | 1 | 7906/2/2 | bridge-r3-sweep-all.log | 道路 Phase2531 曲线护栏两个配置均仅连通 9/11 列 |
| 2026-12-18 | R3-03 模型、编辑器 | R3 隔离桥梁测试 | 0 | 387/0/0 | bridge-r3-profile.log、bridge-r3-profile-editor.log | PASS |
| 2026-12-18 | R3-03 道路复验 | 全量参数加 --tests com.plot.plugin.road.pipeline.e2e.Phase2531BridgeFacilityJointAcceptanceTest | 0 | 14/0/0 | bridge-r3-road-recheck.log | 道路工作区更新后 PASS，未改道路源码 |
| 2026-12-18 | R3-03 梁带 | R3 隔离桥梁测试 | 0 | 388/0/0 | bridge-r3-grade-beams.log | PASS |
| 2026-12-18 | R3-03 桥墩 | R3 隔离桥梁测试 | 0 | 390/0/0 | bridge-r3-grade-piers.log | PASS |
| 2026-12-18 | R3-03 桥台引道 | R3 隔离桥梁测试 | 0 | 392/0/0 | bridge-r3-grade-ends.log | PASS |

| 2026-12-18 | R3-03 全量 | JDK21 --project-cache-dir .gradle/bridge-r3/full-cache -I .gradle/bridge-r3/all.gradle test --continue | 0 | 7918/0/2 | bridge-r3-profile-full.log | PASS |
| 2026-12-18 | R3-04 跨径模型 | R3 隔离桥梁测试 | 0 | 395/0/0 | bridge-r3-spans.log | PASS |
| 2026-12-18 | R3-04 编辑器 | R3 隔离桥梁测试 | 0 | 395/0/0 | bridge-r3-spans-ui.log | PASS |

| 2026-12-18 | R3 回归 | JDK21 --project-cache-dir .gradle/bridge-r3/full-cache -I .gradle/bridge-r3/all.gradle test build runServerSmoke runGameTest --continue | 0 | 7921/0/2，GT 22/0/0 | bridge-r3-acceptance.log | PASS，含冒烟 |
| 2026-12-18 | R4-01 首编 | R3 隔离桥梁测试 | 1 | 未运行 | bridge-r4-compile.log | BridgePanel 角色配色缺少分支，已补齐 |
| 2026-12-18 | R4-01 四种拱桥 | R3 隔离桥梁测试 | 0 | 399/0/0 | bridge-r4-arches.log | PASS |

| 2026-12-18 | R4-02 变高度实腹刚构 | R3 隔离桥梁测试 | 0 | 403/0/0 | bridge-r4-frame.log | PASS |

| 2026-12-18 | R4 全量 | JDK21 R3 回归同命令 | 0 | 7929/0/2，GT 22/0/0 | bridge-r4-full.log | PASS，含冒烟 |
| 2026-12-18 | R5 图与正式计划 | R3 隔离桥梁测试 | 0 | 408/0/0 | bridge-r5-graph.log | PASS |
| 2026-12-18 | R5 全量 | JDK21 R3 回归同命令 | 0 | 7935/0/2，GT 22/0/0 | bridge-r5-full.log | PASS，含冒烟 |
| 2026-12-18 | R6 四预设 | R3 隔离桥梁测试 | 0 | 411/0/0 | bridge-r6-stays.log | PASS |

| 2026-12-18 | R6 施工批次 | R3 隔离桥梁测试 | 0 | 411/0/0 | bridge-r6-waves.log | PASS |
| 2026-12-18 | R6 塔失败 | R3 隔离桥梁测试 | 0 | 412/0/0 | bridge-r6-interrupt.log | PASS |
| 2026-12-18 | R6 全量 | JDK21 R3 回归同命令 | 0 | 7938/0/2，GT 22/0/0 | bridge-r6-full.log | PASS，含冒烟 |
| 2026-12-18 | R7 三预设 | R3 隔离桥梁测试 | 0 | 415/0/0 | bridge-r7-cables.log | PASS |
| 2026-12-18 | R7 主缆失败 | R3 隔离桥梁测试 | 0 | 416/0/0 | bridge-r7-interrupt.log | PASS |

| 2026-12-18 | R7 全量（扩展锚碇前） | JDK21 R3 回归同命令 | 0 | 7942/0/2，GT 22/0/0 | bridge-r7-full.log | PASS，含冒烟 |
| 2026-12-18 | R7 锚碇宽深 | R3 隔离桥梁测试 | 0 | 416/0/0 | bridge-r7-anchor.log | PASS |
| 2026-12-18 | R8-01 栈桥 | R3 隔离桥梁测试 | 0 | 418/0/0 | bridge-r8-trestle.log | PASS |
| 2026-12-18 | R8-02 廊桥 | R3 隔离桥梁测试 | 0 | 420/0/0 | bridge-r8-cover.log | PASS |
| 2026-12-20 | R8-04 预设全表 | R3 隔离桥梁测试 | 0 | 421/0/0 | bridge-r8-catalog-retry.log | PASS |
| 2026-12-20 | R8-03 栏顶灯 | R3 隔离桥梁测试 | 0 | 422/0/0 | bridge-r8-lights.log | PASS |
| 2026-12-20 | R8-04 侧视图生成 | R3 隔离桥梁测试 | 0 | 422/0/0 | bridge-r8-view.log | PASS |
| 2026-12-20 | R8 网格初次编译 | 全量 | 1 | 未执行 | bridge-r8-full.log | FAIL，修复 design 局部变量重名 |
| 2026-12-20 | R8 网格、曲坡灯、反向 | 隔离桥梁 | 0 | 423/0/0 | bridge-r8-grid.log | PASS |
| 2026-12-20 | R8 灯具分侧索引 | 隔离桥梁 | 0 | 423/0/0 | bridge-r8-light-index.log | PASS |
| 2026-12-20 | R8 网格全量（轨道接入前） | test build runServerSmoke runGameTest --continue | 1 | 7991/3/2 | bridge-r8-full-retry.log | FAIL，GT 23 和 smoke 通过 |
| 2026-12-20 | 9c8a566ba 原始归档 | 失败所在三个类 | 1 | 15/3/0 | bridge-r8-head-baseline.log | 同名失败，详见下文 |
| 2026-12-20 | R8 原生轨道、灯 | GameTest、smoke | 0 | 23/0/0 | bridge-r8-gt.log | PASS |
| 2026-12-20 | R8 正交轨道 | 隔离桥梁 | 0 | 424/0/0 | bridge-r8-track.log | PASS |
| 2026-12-20 | R8 宿主参数、承托撤销 | 隔离桥梁、GameTest、smoke、assemble | 0 | 424/0/0 | bridge-r8-track-gt.log | PASS，GT 23 |
| 2026-12-20 | R8 多族服务端初测 | GameTest | 1 | 23/1/0 | bridge-r8-family.log | FAIL，测试需使用绑定地形后的 plan.key() |
| 2026-12-20 | R8 X808 多族服务端复测 | GameTest | 0 | 24/0/0 | bridge-r8-family-retry.log | PASS |
| 2026-12-20 | R8-04 路径适配 | 隔离桥梁 | 0 | 425/0/0 | bridge-r8-fit.log | PASS |
| 2026-12-20 | R8-05 标签与锁定点 | 隔离桥梁、GameTest、smoke、assemble | 0 | 426/0/0 | bridge-r8-ui.log | PASS，GT 24，客户端 NOT RUN |
| 2026-12-20 | R9 导入标记初测 | 隔离桥梁 | 1 | 425/1/0 | bridge-r9-source.log | FAIL，改用正式计划独立 importOnly 标记，保留旧诊断约束 |
| 2026-12-20 | R9 导入存取与拒绝写入 | 隔离桥梁 | 0 | 428/0/0 | bridge-r9-import.log | PASS |
| 2026-12-20 | R9 分带 | 隔离桥梁 | 1 | 427/1/0 | bridge-r9-bands.log | FAIL，应用双梁后应保留双梁断面，原导入检查在应用前执行 |
| 2026-12-20 | R9 比较、项目隔离 | 隔离桥梁 | 0 | 429/0/0 | bridge-r9-compare.log | PASS |
| 2026-12-20 | R9 等坡正反向、拒绝无法逐列匹配的纵断面 | 隔离桥梁 | 0 | 430/0/0 | bridge-r9-grade.log | PASS |
| 2026-12-20 | R10 场景与预算 | benchmarkTest --tests com.plot.plugin.bridge.BridgePerformanceTest | 0 | 1/0/0 | bridge-r10-bench.log | PASS，数据见测试报告 |
| 2026-12-20 | R9 比较版全量 | test build runServerSmoke runGameTest --continue | 1 | 7997/3/2 | bridge-r9-full.log | FAIL，冒烟与 GameTest 24 通过 |
| 2026-12-20 | R10 分带、斜向及 assemble | test 定向 | 0 | 431/0/0 | bridge-r10-package.log | PASS |
| 2026-12-20 | R9 快照 | test 定向 | 0 | 432/0/0 | bridge-r9-snapshot.log | PASS |
| 2026-12-20 | R10 修复前全量 | test build runServerSmoke runGameTest --continue | 1 | 8000/3/2 | bridge-r10-final-full.log | FAIL，冒烟与 GameTest 24 通过 |
| 2026-12-20 | R10 建筑及电力线语义 | test 定向 | 0 | 25/0/0 | bridge-r10-semantics.log | PASS |
| 2026-12-20 | R10 含建筑 golden | test 定向 | 0 | 37/0/0 | bridge-r10-contracts.log | PASS |
| 2026-12-20 | R9 折线裁切 | test 定向 | 0 | 433/0/0 | bridge-r9-polyline.log | PASS |
| 2026-12-20 | R9 接缝预检 | test 定向 | 0 | 434/0/0 | bridge-r9-seams.log | PASS |
| 2026-12-20 | R10 基准复测 | benchmarkTest | 0 | 1/0/0 | bridge-r10-bench-recheck.log | PASS |
| 2026-12-20 | 079a64b56 + 道路预检与 B06 语义测试 | JDK21 -I .gradle/bridge-r3/all.gradle test build runServerSmoke runGameTest --continue | 0 | 8116/0/2 | bridge-r10-recheck.log | PASS，24 GameTest 与冒烟通过 |
| 2026-12-21 | 6b365c336 + R9 分段坡 | 隔离桥梁 test | 0 | 435/0/0 | bridge-r9-hills.log | PASS |
| 2026-12-21 | R9 坡变间隔与控制点预算 | 隔离桥梁 test | 0 | 436/0/0 | bridge-r9-hills-limits.log | PASS |
| 2026-12-21 | R10 分段坡首轮全量 | test build runServerSmoke runGameTest --continue | 1 | 8127/4/2 | bridge-r10-hills-full.log | FAIL，语言键与道路闭环，24 GameTest 与冒烟通过 |
| 2026-12-21 | R10 补译后定位闭环 | Phase243LoopSeamInvariantTest、PlotLangParityTest、CrossSectionAuditRegressionTest | 1 | 31/3/0 | bridge-r10-seam-diag.log、bridge-r10-seam-stations.log | FAIL，闭环 3 项 |
| 2026-12-21 | R10 闭环修复 | 同上 | 0 | 34/0/0 | bridge-r10-seam-repair.log | PASS |
| 2026-12-21 | 6b365c336 + 本地分段坡、闭环、语言资源与重载验证 | test build runServerSmoke runGameTest --continue | 0 | 8131/0/2 | bridge-r10-hills-recheck.log | PASS，24 GameTest 与冒烟通过 |
| 2026-12-21 | df3b9cc94 + 分带主材质及斜交坡道 | 隔离桥梁 test | 0 | 438/0/0 | bridge-r9-palette.log | PASS |
| 2026-12-21 | 斜交接缝与双向边界 | 隔离桥梁 test | 0 | 439/0/0 | bridge-r9-oblique.log | PASS |
| 2026-12-21 | 道路预期材质、最终目标与图层 | 隔离桥梁 test | 0 | 440/0/0 | bridge-r9-targets.log | PASS |
| 2026-12-21 | 斜交接缝版 | test build runServerSmoke runGameTest --continue | 0 | 8134/0/2 | bridge-r10-oblique-full.log | PASS，24 GameTest 与冒烟通过 |
| 2026-12-21 | df3b9cc94 + 分层比较版 | test build runServerSmoke runGameTest --continue | 0 | 8135/0/2 | bridge-r10-targets-full.log | PASS，24 GameTest 与冒烟通过 |
| 2026-12-21 | 折线端部初测 | 隔离桥梁 test | 1 | 440/1/0 | bridge-r9-folded.log | FAIL，奇数宽 14 列仅识别 12 |
| 2026-12-21 | 端部半格吸附及点缀摘要 | 隔离桥梁 test | 0 | 441/0/0 | bridge-r9-folded-grid.log | PASS |
| 2026-12-21 | 05c488499 + 道路比较快照过期 | 隔离桥梁 test | 0 | 442/0/0 | bridge-r9-review.log | PASS |
| 2026-12-21 | 折线与快照版 | test build runServerSmoke runGameTest --continue | 0 | 8137/0/2 | bridge-r10-review-full.log | PASS，24 GameTest 和冒烟通过 |
| 2026-12-21 | 生产道路生成器初测 | 隔离桥梁 test | 1 | 442/1/0 | bridge-r9-generator.log | FAIL，256 格来源误判 |
| 2026-12-21 | 修正边 ID 后双向诊断 | BridgeRoadGenerationTest | 1、1 | 各 0/1/0 | bridge-r9-generator-edge.log、bridge-r9-generator-forward.log | FAIL，各差 32 格 |
| 2026-12-21 | 栅格中心线校准 | 隔离桥梁 test | 0 | 443/0/0 | bridge-r9-generator-grid.log | PASS |
| 2026-12-21 | 双轴正反向、奇偶宽及缺列 | BridgeRoadGenerationTest | 0 | 1/0/0 | bridge-r9-generator-axes.log | PASS，8 组合 |
| 2026-12-21 | 实际生成器与桥梁专项 | 隔离桥梁 test | 0 | 443/0/0 | bridge-r9-generator-final.log | PASS |
| 2026-12-21 | 05c488499 + 实际生成器校准版 | test build runServerSmoke runGameTest --continue | 0 | 8138/0/2 | bridge-r10-generator-full.log | PASS，24 GameTest 和冒烟通过 |
| 2026-12-21 | 双向斜交、组合分带、坡段探测 | BridgeRoadGenerationTest | 0 | 2/0/0 | bridge-r9-sections.log | 诊断，反向坡道 24 格差异，斜交 39 格差异 |
| 2026-12-21 | 纵坡按排校准 | BridgeRoadGenerationTest | 0 | 2/0/0 | bridge-r9-station-grid.log | 反向坡道未匹配归零 |
| 2026-12-21 | bd25278c2 + 逐格断言及缺口坐标 | 隔离桥梁 test | 0 | 444/0/0 | bridge-r9-station-final.log | PASS，斜交差异已检出 |
| 2026-12-21 | bd25278c2 + 纵坡校准与缺口提示 | test build runServerSmoke runGameTest --continue | 0 | 8139/0/2 | bridge-r10-station-full.log | PASS，24 GameTest 和冒烟通过 |
| 2026-12-21 | 道路反向核对 | BridgeRoadGenerationTest | 0 | 2/0/0 | bridge-r9-reverse.log | PASS，双向斜交各 413 格、组合各 768 格、坡段各 384 格 |
| 2026-12-21 | d796875d4 + 反查与边界 | 隔离桥梁 test | 0 | 447/0/0 | bridge-r9-reverse-all.log | PASS |
| 2026-12-21 | d796875d4 + 道路反向核验 | test build runServerSmoke runGameTest --continue | 0 | 8142/0/2 | bridge-r10-reverse-full.log | PASS，24 GameTest 和冒烟通过 |
| 2026-12-21 | 斜交逐格分类初测 | 隔离桥梁 test | 0 | 447/0/0 | bridge-r9-partition.log | PASS |
| 2026-12-21 | 47600ab0a + 区段端部、异高与证据冲突 | 隔离桥梁 test | 0 | 448/0/0 | bridge-r9-boundary.log | PASS |
| 2026-12-21 | 47600ab0a + 逐格分区 | test build runServerSmoke runGameTest --continue | 0 | 8143/0/2 | bridge-r10-boundary-full.log | PASS，24 GameTest 和冒烟通过 |
| 2026-12-21 | 双侧候选初测与定位 | BridgeRoadGenerationTest | 1、1 | 各 1/1/0 | bridge-r9-candidate.log、bridge-r9-candidate-diagnose.log | FAIL，斜交板体 12 格越界 |
| 2026-12-21 | 端部暂扣 | BridgeRoadGenerationTest | 1 | 1/1/0 | bridge-r9-candidate-hold.log | FAIL，保护区 136 格，原断言遗漏清空 |
| 2026-12-21 | 保护区目标分解 | BridgeRoadGenerationTest | 0 | 2/0/0 | bridge-r9-candidate-space.log | PASS |
| 2026-12-22 | b8542ec29 + 双侧只读候选 | 隔离桥梁 test | 0 | 449/0/0 | bridge-r9-candidate-final.log | PASS |
| 2026-12-22 | 保护区清空和首个冲突定位 | 隔离桥梁 test | 0 | 449/0/0 | bridge-r9-candidate-detail.log | PASS |
| 2026-12-22 | b8542ec29 + 双侧候选明细 | test build runServerSmoke runGameTest --continue | 0 | 8144/0/2 | bridge-r10-candidate-full.log | PASS，24 GameTest 和冒烟通过 |
| 2026-12-22 | 归属日志抢占与回滚初测 | 隔离桥梁 test | 0 | 453/0/0 | bridge-r9-ownership.log | PASS |
| 2026-12-22 | bf204f39c + 归属日志丢失、项目变化与同边版本冲突 | 隔离桥梁 test | 0 | 455/0/0 | bridge-r9-ownership-guards.log | PASS，含 6 项 BridgeOwnershipTest |
| 2026-12-22 | bf204f39c + 归属日志 | test build runServerSmoke runGameTest --continue | 0 | 8150/0/2 | bridge-r10-ownership-full.log | PASS，24 GameTest 和冒烟通过 |
| 2026-12-22 | b5145bdd7 + 宿主历史 | 桥梁专项 | 0 | 459/0/0 | bridge-r9-history-guards.log | PASS |
| 2026-12-22 | b5145bdd7 + 宿主历史 | test build runServerSmoke runGameTest --continue | 0 | 8154/0/2 | bridge-r10-history-full.log | PASS，24 GameTest 和冒烟通过 |
| 2026-12-22 | b5145bdd7 + 清空用途 | 桥梁专项 | 1 | 458/1/0 | bridge-r9-purpose.log | 坡道用途假设错误 |
| 2026-12-22 | b5145bdd7 + 清空用途 | 桥梁专项 | 0 | 459/0/0 | bridge-r9-purpose-check.log | PASS |
| 2026-12-22 | b5145bdd7 + 清空用途 | test build runServerSmoke runGameTest --continue | 0 | 8154/0/2 | bridge-r10-purpose-full.log | PASS，24 GameTest 和冒烟通过 |
| 2026-12-22 | 62e8f729a + 斜交裁剪 | 桥梁专项 | 0 | 459/0/0 | bridge-r9-clip-guards.log | PASS |
| 2026-12-26 | a09cbbf0d + 快照来源 | 桥梁专项 | 0 | 459/0/0 | bridge-r9-edge-snapshot.log | PASS |
| 2026-12-26 | a09cbbf0d + 占用检查 | 桥梁专项 | 0 | 460/0/0 | bridge-r9-survey.log | PASS |
| 2026-12-26 | 89f7208b8 + 只读复查 | 桥梁专项 | 0 | 460/0/0 | bridge-r9-recheck.log | PASS |
| 2026-12-26 | 47b84d836 + 双方写入核对 | 桥梁专项 | 0 | 460/0/0 | bridge-r9-audit-final.log | PASS |
| 2026-12-26 | cd3cff9af + 输入绑定 | 桥梁专项 | 0 | 460/0/0 | bridge-r9-binding.log | PASS |
| 2026-12-26 | 97e5bc254 + 施工预留 | 桥梁专项 | 0 | 461/0/0 | bridge-r9-reserve.log | PASS |
| 2026-12-26 | 97e5bc254 + 批次保护 | 桥梁专项 | 0 | 463/0/0 | bridge-r9-dispatch.log | PASS |
| 2026-12-26 | b94ab5908 + 共用取消 | 桥梁、调度器、道路命令 | 0 | 488/0/0 | bridge-r9-shared-road.log | PASS |
| 2026-12-26 | b94ab5908 + 批次原值 | 桥梁、调度器、道路命令 | 0 | 490/0/0 | bridge-r9-batch-drift.log | PASS |
| 2026-12-26 | b94ab5908 + 联合批次 | 桥梁、调度器、道路命令 | 0 | 490/0/0 | bridge-r9-joint-final.log | PASS |
| 2026-12-26 | b94ab5908 + 联合历史 | 桥梁、调度器、道路命令 | 0 | 490/0/0 | bridge-r9-joint-retry.log | PASS |
| 2026-12-26 | cd9cb3c92 + 完整清单 | 桥梁、调度器、道路命令 | 0 | 490/0/0 | bridge-r9-detach.log | PASS |
| 2026-12-27 | 82532d407 + 阶段校验 | 桥梁、调度器、道路命令 | 0 | 490/0/0 | bridge-r9-stages-final.log | PASS |
| 2026-12-27 | 8260dd4b1 + 发送前日志 | 桥梁、调度器、道路命令 | 0 | 490/0/0 | bridge-r9-pending-final.log | PASS |
| 2026-12-27 | 8260dd4b1 + 发送前日志 | test build runServerSmoke runGameTest --continue | 0 | 8170/0/2 | bridge-r10-pending-full.log | PASS，25 GameTest 和冒烟通过 |
| 2026-12-27 | 8260dd4b1 + 恢复目录保护 | 桥梁、调度器、道路命令 | 0 | 493/0/0 | bridge-r9-recovery-lock.log | PASS |
| 2026-12-27 | 8260dd4b1 + D907 道路基准 | 桥梁、调度器、道路命令 | 0 | 493/0/0 | bridge-r9-road-golden.log | PASS |
| 2026-12-27 | 440d0730e | 导入前六组施工哈希 | 0 | 1/0/0 | bridge-r9-historical.log | PASS |
| 2026-12-27 | 36ad67255 + D908 | 桥梁、调度器、道路命令 | 0 | 493/0/0 | bridge-r9-redo-exact.log | PASS |
| 2026-12-27 | 20b320089 + D907–D909 | 路网快照、桥梁、调度器、道路命令 | 0 | 497/0/0 | bridge-r9-world-stale.log | PASS |
| 2026-12-27 | 76dc3780a + 归属锁 | 路网快照、桥梁、调度器、道路命令 | 0 | 498/0/0 | bridge-r9-claim-verified.log | PASS |
| 2026-12-27 | 47328f7eb + 面板失效保护 | 桥梁、道路、调度器和语言 | 0 | 500/0/0 | bridge-r9-watch.log | PASS |
| 2026-12-27 | 47328f7eb + 面板失效保护 | test build runServerSmoke runGameTest --continue | 0 | 8192/0/2 | bridge-r10-watch-full.log | PASS，25 GameTest 和冒烟通过 |
| 2026-12-27 | faf9004bf + 联合与曲线场地 | test build runServerSmoke runGameTest --continue | 0 | 8192/0/2 | bridge-r10-server-joint-full.log | 单测复用，27 GameTest 和冒烟通过 |
| 2026-12-27 | 35f4c7554 + 全预设施工与目录校验 | test build runServerSmoke runGameTest --continue | 0 | 8192/0/2 | bridge-r10-catalog-final.log | PASS，27 GameTest 和冒烟通过 |
| 2026-12-27 | cfcf43b3c + F03 | test build runServerSmoke runGameTest --continue | 0 | 8195/0/2 | bridge-f03-full.log | PASS，28 GameTest 和冒烟通过 |
| 2026-12-27 | 0803f8946 + 设计历史及净空 | 首轮全仓 | 1 | 8221/1/2 | bridge-r10-design-profile.log | 道路和土方缺英文键，已修复 |
| 2026-12-27 | 0803f8946 + 设计历史、净空及语言 | test build runServerSmoke runGameTest --continue | 0 | 8222/0/2 | bridge-r10-design-profile-final.log | PASS，28 GameTest 和冒烟通过 |
| 2026-12-27 | 5d07e775d + F04 几何矩阵 | test build runServerSmoke runGameTest --continue | 0 | 8229/0/2 | bridge-f04-full.log | PASS，28 GameTest 和冒烟通过 |
| 2026-12-28 | 1eb4dc569 + F05 曲坡与支撑 | test build runServerSmoke runGameTest --continue | 0 | 8233/0/2 | bridge-f05-full.log | PASS，28 GameTest 和冒烟通过 |
| 2026-12-28 | 1eb4dc569 + F06/F07 | test build runServerSmoke runGameTest --continue | 0 | 8233/0/2 | bridge-f06-07-full.log | PASS，30 GameTest 和冒烟通过 |
| 2026-12-28 | 57b0a4776 + F08 邻接与失败回放 | test build runServerSmoke runGameTest --continue | 0 | 8234/0/2 | bridge-f08-full.log | PASS，30 GameTest 和冒烟通过 |
| 2026-12-28 | ea82925cd + F08 回调与混合施工 | test build runServerSmoke runGameTest --continue | 0 | 8239/0/2 | bridge-f08-callback-full.log | PASS，30 GameTest 和冒烟通过 |
| 2026-12-28 | 14f24556c + F10/F11 | test build runServerSmoke runGameTest --continue | 0 | 8242/0/2 | bridge-f10-11-full.log | PASS，30 GameTest 和冒烟通过 |
| 2026-12-28 | 55f13fb25 + F11 D903 | test build runServerSmoke runGameTest --continue | 0 | 8245/0/2 | bridge-f11-source-full.log | PASS，30 GameTest 和冒烟通过 |
| 2026-12-28 | 229d4bc5c + D908/D909 | test build runServerSmoke runGameTest --continue | 0 | 8245/0/2 | bridge-f11-guards-full.log | PASS，30 GameTest 和冒烟通过 |
| 2026-12-28 | 0eab3f90c + D905/D906 | test build runServerSmoke runGameTest --continue | 0 | 8248/0/2 | bridge-f11-staging-full.log | PASS，30 GameTest 和冒烟通过 |
| 2026-12-28 | 2fefed7e5 + D907/F12 | test build runServerSmoke runGameTest --continue | 0 | 8249/0/2 | bridge-f11-12-verified.log | PASS，30 GameTest 和冒烟通过 |
| 2026-12-28 | d7f344850 + F12/F14 | test build runServerSmoke runGameTest --continue | 0 | 8251/0/2 | bridge-f12-14-full.log | PASS，30 GameTest 和冒烟通过 |
| 2026-12-28 | 91b5a2d1b + F15/F16 | test jacocoTestReport jacocoCoreUiCoverageReport jacocoCoreCoverageVerification jacocoUiCoverageVerification build runServerSmoke runGameTest --continue | 0 | 8252/0/2 | bridge-f15-16-full.log | PASS，覆盖率、正式包、30 GameTest 和冒烟通过 |
| 2026-12-29 | 874c39af7 + R8-05 | test build runServerSmoke runGameTest --continue | 0 | 8254/0/2 | bridge-plan-full.log | PASS，正式包、30 GameTest 和冒烟通过 |
| 2026-12-29 | a77a497f4 + R9-02 | test build runServerSmoke runGameTest --continue | 0 | 8254/0/2 | bridge-wrap-full.log | PASS，联合回执与末批净空，正式包、30 GameTest 和冒烟通过 |
| 2026-12-29 | 25501b2b7 + R9/R1 | test build runServerSmoke runGameTest --continue | 0 | 8257/0/2 | bridge-reservation-full.log | PASS，正式包、30 GameTest 和冒烟通过 |
| 2026-12-27 | 76dc3780a + 归属锁 | 全仓首次 | 1 | 8190/1/2 | bridge-r10-claim-full.log | 路灯语言键和场地越界，已修复 |
| 2026-12-27 | 76dc3780a + 归属锁与路灯修复 | test build runServerSmoke runGameTest --continue | 0 | 8191/0/2 | bridge-r10-claim-final.log | PASS，25 GameTest 和冒烟通过 |
| 2026-12-27 | 9109f9df3 | test build runServerSmoke runGameTest --continue | 0 | 8177/0/2 | bridge-r10-world-full.log | PASS，25 GameTest 和冒烟通过 |
| 2026-12-27 | 8260dd4b1 + 恢复目录保护 | test build runServerSmoke runGameTest --continue | 0 | 8173/0/2 | bridge-r10-recovery-lock-full.log | PASS，25 GameTest 和冒烟通过 |
| 2026-12-27 | 82532d407 + 阶段校验 | 全量首次 | 1 | 8167/3/2 | bridge-r10-stages-full.log | 英文缺键及 R08、R09 隧道基准差异 |
| 2026-12-27 | 82532d407 + 回归修复 | 道路基准及语言 | 0 | 16/0/0 | bridge-r9-gold-verified.log | PASS |
| 2026-12-27 | 82532d407 + 阶段回读 | 全量测试 | 1 | 8170/0/2 | bridge-r10-stage-verified.log | 测试通过，1 GB 堆打包耗尽，冒烟进程终止 |
| 2026-12-27 | 82532d407 + 阶段回读 | test build runServerSmoke runGameTest --continue | 0 | 8170/0/2 | bridge-r10-stage-heap.log | 3 GB 堆，复用单测，重新打包、25 GameTest 和冒烟通过 |
| 2026-12-26 | cd9cb3c92 + 完整清单 | test build runServerSmoke runGameTest --continue | 0 | 8164/0/2 | bridge-r10-detach-full.log | PASS，25 GameTest 和冒烟通过 |
| 2026-12-26 | b94ab5908 + 联合历史 | test build runServerSmoke runGameTest --continue | 0 | 8164/0/2 | bridge-r10-joint-history-full.log | PASS，25 GameTest 和冒烟通过 |
| 2026-12-26 | b94ab5908 + 联合批次 | test build runServerSmoke runGameTest --continue | 0 | 8164/0/2 | bridge-r10-joint-full.log | PASS，25 GameTest 和冒烟通过 |
| 2026-12-26 | b94ab5908 + 批次原值 | test build runServerSmoke runGameTest --continue | 0 | 8164/0/2 | bridge-r10-batch-full.log | PASS，25 GameTest 和冒烟通过 |
| 2026-12-26 | b94ab5908 + 共用取消 | test build runServerSmoke runGameTest --continue | 0 | 8162/0/2 | bridge-r10-shared-full.log | PASS，25 GameTest 和冒烟通过 |
| 2026-12-26 | 97e5bc254 + 批次保护 | test build runServerSmoke runGameTest --continue | 0 | 8158/0/2 | bridge-r10-dispatch-full.log | PASS，25 GameTest 和冒烟通过 |
| 2026-12-26 | 97e5bc254 + 施工预留 | test build runServerSmoke runGameTest --continue | 0 | 8156/0/2 | bridge-r10-reserve-full.log | PASS，25 GameTest 和冒烟通过 |
| 2026-12-26 | cd3cff9af + 输入绑定 | test build runServerSmoke runGameTest --continue | 0 | 8155/0/2 | bridge-r10-binding-full.log | PASS，25 GameTest 和冒烟通过 |
| 2026-12-26 | 47b84d836 + 双方写入核对 | test build runServerSmoke runGameTest --continue | 0 | 8155/0/2 | bridge-r10-audit-full.log | PASS，25 GameTest 和冒烟通过 |
| 2026-12-26 | 89f7208b8 + 只读复查 | test build runServerSmoke runGameTest --continue | 0 | 8155/0/2 | bridge-r10-recheck-full.log | PASS，25 GameTest 和冒烟通过 |
| 2026-12-26 | 89f7208b8 + 占用检查 | test build runServerSmoke runGameTest --continue | 0 | 8155/0/2 | bridge-r10-survey-final.log | PASS，25 GameTest 和冒烟通过 |
| 2026-12-26 | a09cbbf0d + 快照来源 | test build runServerSmoke runGameTest --continue | 0 | 8154/0/2 | bridge-r10-edge-full.log | PASS，24 GameTest 和冒烟通过 |
| 2026-12-22 | 62e8f729a + 斜交裁剪 | test build runServerSmoke runGameTest --continue | 0 | 8154/0/2 | bridge-r10-clip-full.log | PASS，24 GameTest 和冒烟通过 |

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

### R1-04 续作核验

重入时 master HEAD 3be4df53502773e87e3e19961750f144d993ea02 已含前述实现。初始仅 bridge.png 有用户修改，保留不动。jar tf build/libs/plot-1.0.0.jar 查到 BridgeWriteLedger，未含 CutLifecycleFixture 或 CutLedgerTest。CutEvidenceTest#stalePreviewCannotPublishOrClearItsSuccessor 与 roleCoverageAndCutCountsAreExact 已纳入全量。生产挖方与道路接管仍不可用。客户端渲染仍使用 DebugRenderer，无法据此证明埋藏可见。E06 混合结构、迟到回调与全会话切换待补强，不将自动化结果当作 R1 发布批准。

### R2-01 / R2-02

BeamLevels 统一行走面、桥面底、承托面。旧三预设哈希取自 3be4df535，坐标 (-10,-5)→(10,-5)，W=64。CrossSectionTest#cardinalWidthAndDirection、partitionPreservesTheDeckAtEveryAngle、invalidBandsAndUnverifiedMaterialAreRejectedBeforeProbing、roundTripKeepsLegacySchemaAndExplicitBands 对应 B203/B204/B209/B210 的分带子集。显式分带以有向路径正法线一侧为第一带，单次划分桥面；旧单带不新增 JSON 字段。ImGui 用临时副本编辑，点击确认后仍需设计面板应用。B208 与客户端验收待补。

### R2-03 / R2-04

ApproachTransitionTest#centeredTransitionHasDeckAndOuterWidthsAndIsReversible、everyAbutmentSharesTheFormalWalkProfile、diagonalAutomaticTargetUsesTheSameSamples 验证渐变首尾、反向、三类桥台和斜向 AUTO 与正式标高。保持旧 CUSTOM 固定宽度以保护旧文件。新增 TAPERED 显式居中渐变，每站每侧最多一格。

RailingTest#sixStylesWithRealRoleCoverageAndSeparateRailWaves、railingNeverStealsWalkwayOrReversesSides、guardedConstructionAndHistoryCoverTheExactPlan、blockedEdgeFailsBeforeSubmission 验证 B207/B208/B210 子集。首带在有向 XZ 正法线一侧，护栏只能占边缘带最外一格。实体栏杆在桥面确认后单独调度，回放反序。新增铁路道床、步行、薄壁墩样式。既有三样式参数未变。仅视觉道床，无轨道通车承诺。

### 2026-12-18 · R3-01 / R3-02

- 续接 e69e5aa27。复核已有 BridgePath、BridgePathEditor、BridgePanel、BridgeStore 及旧直线构造器。保留直线扫描和旧存档格式。路径可保存、反向，圆弧按外缘弦误差 0.15 采样，正法向为 (-tz, tx)。客户端拖动、拾取、取消和投影异常待实机。
- BridgeCurvedLayout 按共享 frame 的相邻四边形求逐行覆盖，按层检验梁带间隔和写入上限，复用 BridgePlanner.assemble、正式计划及既有安全检查。桥墩按里程切向，折点取角平分线。桥台、引道阶带、站号投影改用端部局部方向。曲线画布显示梁带、盖梁与端部。未改道路源码或解冻生产挖方。
- BridgeCurveTest 对照独立 Path2D 相交、四邻接、三类梁反向、存档、桥墩与端部。RailingTest 以受守卫调度队列比对曲线正式计划、施工、撤销和重做的最终方块。新增 S 弯单侧护栏用例发现等距弦段反向后归属不同，改为按固定端点顺序投影再镜像横向坐标。复验 381 项桥梁测试全部通过，包含 S 弯反向和 P312 模拟世界施工、撤销及重做。临时 init.gradle 仅设置 layout.buildDirectory 为 .gradle/bridge-r3/output 并将 compileTestJava 限定为 com/plot/plugin/bridge/**，不替换任何生产源码。尚未通过 R3 全插件回归。还需核对奇数宽正交段吸附、近正交及大坐标边界、更多非对称分带反向、空腔与宽度统计、复杂桥台引道和真实客户端。未完成 R3 验收。

### 2026-12-18 · R3-02 施工路径吸附

续接 311d81edb。BridgePath.construction 在计算圆角之前仅吸附正交边的横向坐标，保留原控制点，若吸附导致退化或反向则拒绝生成。曲线算法键升级为 curve-v2。自动跨数、盖梁、端部、横断面、画布、长度显示使用施工路径，奇偶宽度不同的正交桥台及引道沿用 abutLateral。BridgeCurveTest 新增四种宽度、近正交大坐标、短边退化与反向检查。复杂桥台组合、宽度统计和客户端联调仍需验收。

### R3-03 · 纵断面与支承

复核 ea544cba8，续接 1130e04b2。旧水平设计省略 profile。起点使用原 elevation，终点与控制点按全长百万分比保存，反向为 1000000−s。打开编辑器按已加载地形采样至多 129 点，未知断开，拖动仅改私有缓冲。正式计划按每列中心投影、线性插值、整数离散、四邻接校验。箱梁和双梁在高侧补连接，保留空腔。盖梁按实际支承面分列定高，底部水平。施工、复验和历史沿用同一 Layout。桥台柱顶与实际梁底接触，端部引道使用各自设计高程。修正高端桥台在变标高布局中的检查顺序，加入分析缓存纵断面身份校验与桥面引道接缝检查。

R3 隔离桥梁测试使用 JDK21 gradlew.bat --project-cache-dir .gradle/bridge-r3/cache -I .gradle/bridge-r3/init.gradle test --tests com.plot.plugin.bridge.*。BridgeProfileTest、RailingTest 覆盖不同墩高、桥台引道、反向、施工和 History。厚度小于 2 格、无足够梁腔过渡空间、盖梁内高差超过 1 格时拒绝。真机编辑、跨世界重入与超限操作待验。

### R3-04 · 跨径与支撑避让

BridgeSpans 保留旧 AUTO/MANUAL 跨数，独立保存可反向的比例站点、UUID、锁定及世界坐标区域。主跨采用奇数跨对称方案。编辑器拖动仅改缓冲，点击试算按半格步长逐墩从近到远搜索，严格锁定，不超过 2048 次候选，定稿前再过正式几何验证。当前为局部确定性避让，不能保证全局最佳。禁墩区按盖梁完整足迹检查，墩脚必须被盖梁包含。三维净空盒按正式写入坐标拒绝交叠，不清除已有地形。BridgeSpansTest 覆盖 P309/P310，客户端交互待验。

### R4-01 · 公共构件与拱桥

BridgeMembers 以既有直线精确轮廓为局部坐标原点，按原扫描器生成带状构件。BridgeArchPlanner 对单跨拱圈采用逐覆盖格解析求高、相邻高差补面，拱脚使用两端全宽桥台。开放式立柱、实腹墙、双肋、穿越式吊杆同属正式计划。穿越式禁止引道及自定义横断面，检查中部通行净空。形状、材料与设计参数可存档。BridgeArchTest 覆盖曲线参照、正交及斜交、反向、面连通、空腔、基础与阻挡。RailingTest 验证四种样式完整施工和撤销重做。仅自动化验证，未做客户端视觉验收。

### R4-02 · 实腹刚构

BridgeFramePlanner 通过支点距离和 smoothstep 加厚主梁，按局部高度连接直柱、V 形或门式支腿。底层必须被盖梁完整包含，邻层面接触，顶层接实际梁底。桥台顶标高取各列梁底，沿用正式地形、保护与历史。拒绝弯坡、无中间支承、过短跨径或无法表达的支腿。BridgeFrameTest、RailingTest 验证三种预设、反向、斜交、接触、存档及完整施工历史。仅支持实腹主梁及全宽直墙桥台。客户端显示和取消中途扰动仍待验。

### R5-01 · 桁架

复核 31f8061cb 包含 BridgeTruss、BridgeRod、BridgeTrussPlanner 及编辑器。节点按面板序号、左右、上下标识，共用端柱。按规范方向排序后 Warren 交替、Pratt 前半下降后半上升、Howe 相反。杆件采用面连通最短格线，弦杆优先占有公共节点。BridgeTrussTest、RailingTest 覆盖反向、同材质角色、存档、多跨接口及四样式施工历史。客户端可视效果、取消扰动待验。

### R6-01 · 斜拉桥

BridgeStay 由已验证的支撑布局确定塔站，H/A 双侧使用边带，独柱使用中央分隔带。扇形、半扇和竖琴锚点直接取自塔身，索端取实际桥面列。生成前校验盖梁承托、端部、索间距和通行带。四预设的塔高、索数、索型可编辑。BridgeStayTest、RailingTest 验证斜交与反向、净空、过短跨度拒绝、存档和施工历史。尚需验证中途失败、索面复杂交叠、真机外观及全插件回归。

### R6 补验与 R7-01 悬索桥

桥塔写入失败后不下发斜拉索，已写入部分可撤销。BridgeSuspension 使用双塔三跨与两端桥台，主跨按抛物线和吊索站点共同细分，端部直线缆接桥台上方锚碇。主缆和吊索共用离散节点。施工按原基础、桥面、塔和锚碇、主缆、吊索顺序，失败时停止后续批次。BridgeSuspensionTest、RailingTest 验证三种样式、斜交与反向、存档、主缆中点、吊索接触、施工撤销重做及主缆失败后的部分撤销。当前锚碇为单列，高度可调，塔形限定 H，宽深参数和样式外观待完善。

### R7 锚碇补验与 R8-01 栈桥

锚碇宽深可调，沿端部桥台实际覆盖格选列，检查边带及桥台承托。BridgeTrestle 使用双柱、下盖梁、排架柱和上横梁，在实际两柱中心间生成横向单斜撑或交叉斜撑。木栈桥、工业高架、湖畔步道复用原地形和水源准入。BridgeTrestleTest、RailingTest 验证正交与弯道、反向、存档、正式批次、施工撤销重做。首版固定一格斜撑，仅水平且不带桥台引道，低墩拒绝而不自动简化。锚碇扩展和栈桥之后需再跑全量。

### R8-02 至 R8-04（2026-12-20 续）

- BridgeCover 在直线平坡的兼容桥面按柱距、墙体和屋面轮廓检查柱廊及内部空间，柱与屋面分批施工。旧工程缺省无廊桥。曲坡、自定义分带等不兼容组合拒绝。
- BridgeCrossSection.Lights 采用单块海晶灯，依托指定侧已建护栏，可双侧或交错。使用规范方向里程，按实际护栏 Y 贴合。施工与重做复查 AIR 和下方承托，沿用同一计划、队列和历史。旧工程不写空 lights。
- BridgeCatalogTest 核验 30 个 ID、双语、正式 plan 角色与批次覆盖、重复写入哈希及项目存取。见 BRIDGE_PRESET_CATALOG.md。侧视图由计划实际写入投影，不能替代当前工程预览。更改预设后从测试输出 VIEW 行移除前缀更新 assets/plot/bridge/presets.properties，并同步目录表格。
- 铁路预设保留原道床。横断面可显式改为 RAIL_TRACK，限直线正交水平平板桥，奇数宽至少 5，中央行车带，无引道。只允许隔离单轨。对相邻列上下各一格做空域检查，复查护栏、轨道和灯的承托，独立批次，撤销前复核上方。仅在计划中的轨道坐标读取匹配状态，未扩大通用 stable/restorable。GameTest 对两个方向检查宿主规范化及原生更新。真实客户端延迟、混合邻接与异常恢复仍需验收。
- 全量的 GoldenBuildingRegressionTest B06、PowerLinePathSelectionAnalysisTest.classifiesClosedShapesAsAdoptable、PowerLinePathUtilsTest.acceptsOpenBezierAndRejectsClosedBezier 在隔离的 git archive 9c8a566ba 中全部复现。未改建筑、电力线、共享几何或其断言。全量门禁仍为 FAIL。

- X808 独立 bridge_yard 中实测平板、箱梁、双梁、拱、刚构、桁架、斜拉、悬索、栈桥、廊桥及轨道带灯共 11 种配置。以正式 plan.key() 进入 BridgeBuild，使用同步 ServerWorld 写入与正常更新，逐格比对施工、撤销、重做、再次撤销。此项不覆盖客户端异步延迟或外部编辑竞态。
- R8-04 设计面板按族筛选和真实投影卡片；适配按钮对适用结构计算拱高、面板数、塔索/吊杆、柱距、变截面过渡或等跨数，保留路径、断面、纵断面、材质与锁定点，prepare 失败不应用。不替代正式预览。R8-05 标高及纵断面在路径页，横断面、支撑、桥台、附属与材质在构件页。客户端窄窗、弹窗取消和双语手动未验。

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

### R9-02 D905 设计归属日志（2026-12-22，bf204f39c 加工作树）

- BridgeOwnership 将项目文件、项目 ID、世界与维度绑定到单一归属文件。每次 TAKE/RELEASE 保存桥梁 ID 和版本、道路和边、来源版本、投影、摘要及半开里程。比较页仅读取本桥、竞争和历史释放信息。
- 测试使用隔离临时目录。文件互斥锁、预期日志比对、会话项目和道路快照复查、同步暂存、原子替换验证通过。故障前原归属保留。日志损坏或建立锁文件后丢失时拒绝读取。拒绝同边版本混用、重叠抢占与跨项目使用。
- D905 仍为 PARTIAL。生产未调用提交方法，尚无双方写入器复查或宿主 History 事务。旧记录重新关联、进程崩溃恢复、已建结构与红线场景待补。不得开启接管或挖方。

### R9-02 双侧候选计划（2026-12-22，b8542ec29 加工作树）

- BridgeRoadCandidates 保存全道路、桥梁及暂扣写入，检查重复、保护区和未解决的边界。RoadSectionSnapshot.planCells 导出有界不可变映射。BridgePanel 显示只读统计、清空数量和首个冲突坐标。
- 真实斜交每向保留道路端部 12 个表面格，桥梁候选暂扣 12 个越界板体。坡段每向 24 个路基写入与桥体重叠，另有 112 个净空清空写入，全部保留并提示。标线、异源道路和状态不一致时不擅自剔除。候选并集加暂扣集合覆盖原始 XYZ 并集。
- 只读检查已接入，正式计划及世界写入不变。D905 事务与 D906 保护区排除尚未通过。归属记录需关联项目、世界、来源版本、双方设计和历史，故障后不得默认恢复任一方写入。

### R9-02 端部与外缘逐格预检（47600ab0a 加工作树）

- BridgeRoadImport.Partition 保留不可变 XYZ 分类和其他写入重叠集合，界面读取预先统计的数量。只有道路逐点读取和全边期望一致才返回分类，数据冲突拒绝比较。
- 真实生成器 48×64 正反向各 464 个桥面格，其中区段内共用 413、端外共用 12、区段内额外桥面 39。区段外道路必须保留，这 12 格尚不能重复写入。坡段另有 24 格非桥面重叠。测试按独立整数投影验证各位置。未改变任一方正式计划，未开放接管。
- 后续 D905–D909 仍需双方计划消费同一归属记录、持久化事务、过期拒绝与世界恢复验证。

### R9-01/02 道路预期路面反查（d796875d4 加工作树）

- 读取所选边的完整预期路面坐标，含没有写入的设计格。按原路源中心线与半开区间筛选，以 XYZ 和 DECK_SURFACE 判定桥面覆盖，按 XYZ 排序给出首个缺失格。缺少读取能力或等距折线归属冲突时显示不可核验。快照替换立即拒绝。
- 真实生成器斜交两向各 413 个区段内道路格均有桥面。桥面另有 39 格没有同源路面，425 个重叠写入中包含区间外位置，不能直接相减。组合断面与坡道分别为 768 和 384 个道路格，均无遗漏。后续仍需核对斜交外缘与端部归属，不能用覆盖计数放行世界写入。

### R9-01 纵坡与组合断面（bd25278c2 加工作树）

真实生成器的 80 格试段截取 16–64。组合断面两向各 768 个桥面格、坡道各 384 个桥面格同源匹配。反向坡道此前有 24 个高度错位，改用完整内部横排中心采样后消除。坡下另有 24 个不同写入目标，保留冲突。斜交两向各 425 个写入重叠、39 格未匹配，界面显示首个缺口。未裁掉桥面或改动道路生成。D902、D905–D909 未完成。

### R9-01 真实道路生成器验证（2026-12-21）

- 真实生成器揭示 ExpectedRoadSurface.roadId 保存边 ID。仅所选边匹配，不能让同父道路的相邻边接替。8 格宽直路期望横排 -3 至 4，原桥面 -4 至 3，导致每排缺一格。新增有连续完整内排证据的正交直路校准，保留原始来源和里程。未修改道路生成器。
- 新增 BridgeRoadGenerationTest.java。X/Z 正反、5/8 格宽共八组合，对比里程 16–48 路面目标、材质、图层与接缝。移除一个内部期望格后拒绝推断中心。下一步验证斜交、坡段、组合分带与 D905 双侧原子归属。

### R9-01/02 折线、混合材质与快照（2026-12-21，05c488499 加工作树）

- 点缀配置随来源保存并参与摘要，对同源预期路面统计点缀和抬高列。未把标线、抬高路缘或混合点缀直接变成桥面写入。折线端部用局部方向和施工吸附，邻近转点暂跳过。
- 同几何重新捕获、项目增添竞争设计、预览替换或道路失效均使旧比较不可展示。新增用例 foldedSourceUsesEachEndTangentAndCountsOnlyItsOwnDetails 和 comparisonExpiresOnRecaptureOrCompetingDesignEvenWithSameGeometry。
- 继续核验 D902 实际生成计划与 D905–D909 双侧归属、撤销和故障恢复。仍禁止生产道路接管。

### R9-01/02 道路主材质与斜交（2026-12-21，df3b9cc94 加工作树）

- RoadSectionSnapshot.bands 复用道路解析断面，复制五类主材质。存档保留旧来源兼容性。重新同步不覆盖桥梁断面。来源主材质变化会改变摘要。
- BridgeRoadImportTest 通过独立的 3:4 方向投影逐格验证双向斜交峰谷坡。独立枚举整个道路包围区域验证两端外列集合与去重。仅直线路源，四邻接。接缝结果不授予施工权。
- 已按同源 XYZ 分别统计桥面材质与预期道路材质差异、道路实际目标与图层差异。expectedPavement 用 RoadGenerationResult 夹具覆盖标线、无写入和其他道路。下一步核对混合材质、抬高路缘和折线端部，继续保留 D905–D909 冻结。

### R9-01 分段纵坡（2026-12-21）

BridgeRoadImport.checked 在等坡未匹配时为分离的单格升降生成成对控制点，正式计划逐格复核。isolatedCrestAndDipMatchEveryColumnAfterSyncAndReload 验证正反向各 32 列、重同步、存档和禁建。refusesCrowdedAndOverBudgetChangesWithoutFlattening 验证间隔 2 格与 32 次升降明确拒绝。未放宽世界写入、History 或接管权限。尚未验证真实道路插件斜交坡道的全部横断面。

### R9-01/02 复测（079a64b56 加工作树）

- 中心线按累计里程裁切，最多保留 62 个内部转点。旧直线存档兼容。按最近投影逐格验证等坡，拒绝无法复现的标高。仅导入，禁止施工。
- BridgeRoadSeams 只读检查桥下、净空及同源区间冲突。接缝只核验原正交直线有外延的端部。斜交、转弯及无外延端没有完整接缝证据。下一步补足斜交边界和纵断面校验，继续保留双侧归属门禁。

### R9-01/02 初版（2026-12-20，基于 440d0730e）

- RoadSystemPlugin 注册可解除的 RoadSectionView 读取端。只读选中单边，要求当前可建预览、项目文件、世界和投影一致。暂限两点直线，含能逐列精确复现的线性纵坡，排除变宽、复杂路口与立交。导入里程区间、道路表面 Y+1、分带宽度、主题与源身份。材质为桥梁默认映射，非道路全量材质复刻。道路未启用时独立桥正常使用。
- 路径页显式导入，变化提示和二次确认同步。保留设计 ID、样式、材料与跨径，另存/切换后身份不匹配不能同步。导入来源随 Design 编辑和复制保留，旧 JSON 无来源字段。BridgePlacementPlan.importOnly 与运行时、UI 共同阻断施工，不授予道路排除权限。
- 生成页按当前正式计划查道路最终 placementRecords 和 expectedRoadSurfaces，报告相同 XYZ 双写、目标差异、未匹配路面及首处角色。仅检查桥计划覆盖的坐标，未证明外部接缝、保护空间或建成结构安全。尚无双方原子持久化、撤销与真正接管，D905–D909 不满足，生产接管保持冻结。真实客户端 D910 未执行。不可宣称 R9 完成。

性能指标见主规范 R10；硬件、JDK、场景、p50/p95、内存峰值、probe/候选/写入数、取消时间、预算上限均要填写，未运行记录 NOT RUN。

## 4. 最终验收摘要（验收标准见主规范 §15）

| Gate | 结果 | 证据及遗留 |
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

手工验收 M01–M15（主规范 §15.5）：目前均为 NOT RUN（此模板不代表后来测试结果）。为每项填写版本、fixture、截图/录屏或复现、预期/实际；无 GUI 不伪造。M06/M12 与挖方解冻相关；M13/M15 与道路接管相关。

## 5. 发布保护线（最后签字）

- [ ] 所有必要 R 包和 F gate 均通过；P0/P1 已关闭，无伪造证据。
- [ ] 挖方 E01–E12、必要客户端 M06/M12 及统一生产入口符合；项目负责人明确批准发布准入。
- [ ] 道路接管 D905–D909、M13/M15 及持久化/双方归属验证通过；项目负责人明确批准。
- [ ] 最终源码 commit 与 CI runs 相同；原插件无回归，真实预设矩阵已提供。
- [ ] 预设目录、as-built、用户手册、测试报告、最终验收及 BRIDGE_FINAL_REVIEW_HANDOFF.md 完成。
- [ ] git diff --check 与状态已记录；无无关修改、无未授权推送或发布。

最终状态：IN PROGRESS，R1 未闭环，R2 本地自动化通过，R8 栈桥、廊桥、栏顶灯与预设专项通过，客户端待验，R8–R10 未完成
最终审查 HEAD：待填  
未关闭风险（级别、文件/方法、实际证据、影响、保护及下一步）：待填  
建议审查者优先阅读：待填
