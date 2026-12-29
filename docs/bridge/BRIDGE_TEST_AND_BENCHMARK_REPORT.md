# 桥梁测试与性能报告

2026-12-29 工作树。以本机 Gradle 输出与 XML 为准。当前工作树无 CI 运行链接。旧基线 [CI 49964436997](https://github.com/Theopote/Plot_Mod/actions/runs/49964436997) 不能代替本轮验证。其他阶段命令、失败和复测见 [开发记录](BRIDGE_DEVELOPMENT_STATUS.md)。

## R9-02 与 R1 施工前预约和跨会话保护（2026-12-29，25501b2b7 加工作树）

[BridgeOwnership](../../src/main/java/com/plot/plugin/bridge/BridgeOwnership.java) 在归属锁内最后读取道路后验证磁盘设计，联合调度在批次边界及结算复查项目。接缝和已满足的回放位置单独记录为 protectedPositions，重启后阻止重叠的施工预约，不作为写入凭据。[BridgeBuild](../../src/main/java/com/plot/plugin/bridge/BridgeBuild.java) 将预约覆盖到施工、撤销和重做，结算日志落盘后才释放。异常退出后保留 PENDING，需人工核对。未开放生产道路接管或挖方。

bridge-scope.log、bridge-reserve.log 和 bridge-reverify.log 通过。新增另一会话保存、保护区跨重启、三种操作首包前阻断测试，补充挖方隔离断言。bridge-reservation-full.log 用时 4 分 51 秒，全仓 8257 通过、2 跳过、0 失败、0 错误，构建、插件包验证、30 项 GameTest 和服务端冒烟通过。另跑 bridge-reservation-perf.log，wide195 的 8190 格规划和发布耗时中位数 4.526 毫秒、P95 6.026 毫秒，wide196 超预算零读取零写入。该测试不测持久化耗时、客户端帧率或网络延迟。

## R9-02 联合施工回执与末批净空（2026-12-29，a77a497f4 加工作树）

[BridgeRoadBatch](../../src/main/java/com/plot/plugin/bridge/BridgeRoadBatch.java) 在批次入口复核阶段边界。写入撤销账本前核对基线读取次数、未变更数、失败数、成功与待确认索引及对应原方块。异常回执保留 PENDING 日志，禁止沿用该批次重试。末批读回后复查接缝净空，冲突时保留已确认记录并记为中断。撤销或重做即使剩余写入为零，也要等净空恢复才能推进历史指针。

[BridgeRoadBatchChecks](../../src/test/java/com/plot/plugin/bridge/BridgeRoadBatchChecks.java) 在双向坡段验证成功和待确认重叠、负数、越界、重复、漏报、伪造全未变更、跨阶段及末批占用。bridge-wrap-target.log 通过。bridge-wrap-full.log 用时 7 分 55 秒，8254 通过、2 跳过、0 失败、0 错误。构建、插件包检查、30 项 GameTest 和独立服务端冒烟通过。仍使用隔离写入器，未开放生产接管和挖方。

## R8-05 正式计划三维查看及旋转按钮修复（2026-12-29，874c39af7 加工作树）

[BridgePlanInspector](../../src/main/java/com/plot/plugin/bridge/BridgePlanInspector.java) 直接筛选已发布计划的实体操作，按角色统计，仅缓存当前计划和当前筛选模型。在整数坐标中先减参考点再转为浮点显示，避免远离原点时相邻方块重合。切换计划重置视角。挖方仍由正式世界轮廓表示。CutEvidenceTest 复核筛选后的坐标、状态和计划哈希。

此前 bridge-m01-isolated.log 在 PlotStyleScope.close 记录 ImGui 颜色栈断言，未能从日志确定触发按钮。修正自动旋转在单帧内改变开关后错误弹栈的路径，预设高亮和画布裁剪也用 finally 恢复。[BridgeImGuiTest](../../src/test/java/com/plot/plugin/bridge/BridgeImGuiTest.java) 使用无窗口原生 ImGui 上下文绘制九帧，验证两次点击、异常恢复及正式计划查看器。bridge-plan-native.log 通过。

bridge-plan-full.log 全仓用时 6 分 23 秒，8254 通过、2 跳过、0 失败、0 错误。正式包检查、构建、30 项 GameTest 及独立服务端冒烟通过。当前双语资源各 595 键。按用户安排，客户端最终验收由用户执行。M01 上次已打开 Plot，但未完成六插件切换，整项未通过。生产挖方和道路接管仍冻结。

## F15 发布包与 F16 双语诊断（2026-12-28，91b5a2d1b 加工作树）

[verifyPluginJar](../../build.gradle) 已接入 check。读取 remapJar 生成的正式包，检查桥梁、道路、建筑、图案、电力、土方六个入口、BridgeBuild 以及中英文资源，拒绝桥梁包中的 CutLifecycleFixture 和名称以 Test 结尾的测试类及其内部类。bridge-f15-package.log 通过。此项检查包内容，不能证明客户端交互正常。

[BridgeRuntime.validationDiagnostic](../../src/main/java/com/plot/plugin/bridge/BridgeRuntime.java) 将已知字段错误映射到专用提示，几何与地形错误使用规划诊断，未知异常使用通用提示。主面板和横断面编辑器共用该入口。bridge-f16-diagnostics.log 验证两种语言各 591 个桥梁键集合相同且非空，检查全部 invalid_ 键及纵坡、路径、锁站、地形、未知异常分支。

bridge-f15-16-full.log 本地用时 4 分 47 秒，8252 通过、2 跳过、0 失败、0 错误。按 com.plot.plugin 下对应包统计，桥梁 514、道路 4582、建筑 394、图案 113、电力 1537、土方 418 项通过，其余为其他包。GoldenBuildingSnapshotGeneratorTest 和 PowerLineGoldenMetricsSnapshotTest 各跳过 1 项。JaCoCo 行覆盖率为 core 36.34%（7327 行）、ui 18.42%（8171 行），两项门槛通过。构建、正式包检查、30 项 GameTest 和独立服务端启动通过。

当前工作树尚未运行远程 CI 五项，M01–M15 未实测，F15/F16 保留待验。下一步从客户端 M01 启动和面板验收继续，保留 M06、M12、M13、M15 的安全门槛。生产挖方和道路接管仍冻结。

## F12 窄面板和 F14 预算边界（2026-12-28，d7f344850 加工作树）

[BridgePanel](../../src/main/java/com/plot/plugin/bridge/BridgePanel.java) 按剩余宽度、当前字体和翻译文字尺寸决定按钮换行，长名称和状态提示换行，双断面图在宽度不足时上下排列。施工部分失败、未确认、归属丢失或日志异常不再显示绿色完成。撤销重做时已匹配全部目标则提示无需重复写入。[BridgeUiAuditRegressionTest](../../src/test/java/com/plot/plugin/bridge/BridgeUiAuditRegressionTest.java) 覆盖 320 像素、字体放大、长标题、状态分支及双语键。bridge-f12-status.log 通过。

[BridgePerformanceTest](../../src/test/java/com/plot/plugin/bridge/BridgePerformanceTest.java) 独立基准 bridge-f12-14-bench.log 通过。Windows 11 amd64，Intel Family 6 Model 183，24 逻辑处理器，JDK 21.0.4，单个测试工作线程。每组预热 5 次。21 格宽、厚 2 的直板桥长 195 格时，20 次规划与发布 8190 格，耗时中位数 9.655 ms、P95 11.815 ms，清理 P95 0.947 ms，线程分配 P95 5903744 字节，采样堆最大 171528296 字节。长 196 格时 20 次均在探测前拒绝，P95 0.023 ms。30 个预设规划发布 P95 15.624 ms。每轮核对清理后桥梁预览为空、道路预览保留和索引一致。采样堆不代表连续峰值。

bridge-f12-14-full.log 全仓用时 7 分 11 秒，8251 通过、2 跳过、0 失败、0 错误。构建、30 项 GameTest 和独立服务端冒烟通过。M01/M10 真实界面、帧率、网络及连续内存峰值仍未验。下一步核对 F15 旧插件回归和 F16 诊断文档。挖方及道路接管继续冻结。

## D907 结构证据与 F12 道路区间同步（2026-12-28，2fefed7e5 加工作树）

bridge-f11-structure-red.log 复现只有隧道方块记录时仍推断普通路基归属。初版拦截所有结构图层，误拦坡道。[RoadSectionSnapshot](../../src/main/java/com/plot/plugin/road/RoadSectionSnapshot.java) 现核对普通净空和边坡开挖的 AIR 用途、被预期路面覆盖的开挖位置，遇隧道洞身、立交净空或不完整结构记录则不推断。BridgeRoadGenerationTest 双向坡道保留原 24 格路基、112 格保护写入的断言，新增八种结构风险情形。

首次全仓 bridge-f11-12-full.log 中 R06 失败，定位到普通坡道同时包含自动桥梁。现核对单段与汇总计划的桥梁数量、位置、图层和目标，保留普通路基证据，桥梁构件不参与省略。[RoadBridgeSnapshotTest](../../src/test/java/com/plot/plugin/road/golden/RoadBridgeSnapshotTest.java) 增加目标篡改拒绝。bridge-f11-combined-final.log 通过，未改道路施工生成器。

F12 导入区间默认采用当前来源起止值。任一端越界时显示已有双语范围提示并隐藏同步，避免切片异常。快照实例更换时撤销旧确认，导入和同步点击后再次核对实例。bridge-f12-range.log 区间、来源与 UI 专项通过。bridge-f11-12-verified.log 全仓用时 5 分 13 秒，8249 通过、2 跳过、0 失败、0 错误。构建、30 项 GameTest 和独立服务端冒烟通过。

D907 客户端联验、F12 的 M01/M10 仍待实测。下一步核对 F12 窄面板布局及失效状态提示，继续 F14 性能证据检查。道路接管和挖方保持冻结。

## F11 归属发布与接缝保护区复核（2026-12-28，0eab3f90c 加工作树）

D905 在 bridge-f11-staging-red2.log 复现最后一次读取道路时宿主历史重置，旧归属仍发布。[BridgeOwnership](../../src/main/java/com/plot/plugin/bridge/BridgeOwnership.java) 在读取后核对快照实例、宿主历史代次及事务状态，覆盖原子替换前的最后一次读取。[BridgeOwnershipTest](../../src/test/java/com/plot/plugin/bridge/BridgeOwnershipTest.java) 验证接管、撤销、重做各自中断后原日志不变、预约已释放，新会话可继续操作。全仓该类 16 项通过。

D906 在同一日志复现批次校验中保护区被占用仍发送道路写入。[BridgeRoadBatch](../../src/main/java/com/plot/plugin/bridge/BridgeRoadBatch.java) 在委托返回和取消检查后复核全部省略清除的坐标及归属。[BridgeRoadBatchChecks](../../src/test/java/com/plot/plugin/bridge/BridgeRoadBatchChecks.java) 用双向坡道计划验证外部金块保留、零新增写入、无未确认位置。首次测试编译的局部变量重名已修复。bridge-f11-staging.log 与 bridge-f11-replay-stage.log 专项通过。

bridge-f11-staging-full.log 全仓用时 8 分 15 秒，8248 通过、2 跳过、0 失败、0 错误，构建、30 项 GameTest 和独立服务端冒烟通过。D905/D906 仍缺生产双侧写入及客户端证据，保持冻结。下一步继续复核 D907 非接管道路回归与交叉结构保护，并推进可独立验证的 F12 界面任务。

## F11 联合施工发出与回读期间的来源变化（2026-12-28，229d4bc5c 加工作树）

[BridgeRoadBatchChecks](../../src/test/java/com/plot/plugin/bridge/BridgeRoadBatchChecks.java) 在双向道路生成用例中加入两个来源变化场景。bridge-f11-read-red2.log 复现回读中来源失效仍确认首格，bridge-f11-send-red.log 复现读取原值后最后的取消检查使来源失效仍发出首格。[BridgeRoadBatch](../../src/main/java/com/plot/plugin/bridge/BridgeRoadBatch.java) 在两个委托返回后均复核当前尝试和归属。发送前失效零写入。回读中失效停止下游，保留已发未确认的原值和目标，历史项为零。重新打开恢复目录后拒绝重叠施工。

测试首次编译修正同名变量，日志断言排除 joint.lock，只读取 JSON。bridge-f11-send.log 道路生成和归属专项通过。bridge-f11-guards-full.log 全仓用时 7 分 10 秒，8245 通过、2 跳过、0 失败、0 错误。构建、30 项 GameTest 和独立服务端冒烟通过。

D908/D909 是隔离调度测试，未启用生产接管。下一步复核 D905 归属提交与 D906 接缝保护区的异常路径。客户端验证及生产双方联动仍待完成，挖方和道路接管继续冻结。

## F11 道路来源失效与 D903（2026-12-28，55f13fb25 加工作树）

bridge-f11-source-red.log 复现逐格查询在同形道路重新生成后仍接受旧记录。[RoadSectionView](../../src/main/java/com/plot/api/world/RoadSectionView.java) 对逐格、整列、路面集合及完整计划统一检查读取器和快照实例，读取期间更换项目读取器则拒绝旧结果。选择道路时若读取器已更换，返回无选择。已保存设计仍按稳定来源身份、修订号和内容核对，不要求重载后沿用旧对象。

[BridgeRoadImportTest](../../src/test/java/com/plot/plugin/bridge/BridgeRoadImportTest.java) 通过 RoadNetworkManager.deleteEdge 删除测试路网内的道路边，核对旧比较与同步拒绝、保存后重载仍可读取且只读。首次测试边缺少所属道路，改用 network.createRoad 绑定。另覆盖几何相同的重新捕获、选择和最终复核期间替换项目读取器。bridge-f11-source.log 专项通过，bridge-f11-source-full.log 全仓用时 6 分 21 秒，8245 通过、2 跳过、0 失败、0 错误，构建、30 项 GameTest 和独立服务端冒烟通过。

D903 自动化通过。项目切换使用测试读取器，客户端 M13/M15 待验。下一步推进 D905–D909 归属事务、接缝与冲突验证。道路接管及挖方仍冻结。

## F10 撤销冲突与 F11 道路同步（2026-12-28，14f24556c 加工作树）

bridge-f10-red.log 复现撤销开始时已恢复的格子在结算前被第三方修改，历史指针仍前移的问题。[BridgeBuild](../../src/main/java/com/plot/plugin/bridge/BridgeBuild.java) 结算前检查当前归属与全部历史目标，包括跳过的格子及之前已确认的波次。撤销按原状态核对，重做额外核对承托。状态读取异常时拒绝结算成功。[HistoryIntegrationTest](../../src/test/java/com/plot/plugin/bridge/HistoryIntegrationTest.java) 验证重复操作被拒绝、外部方块保留、冲突解除后零重发恢复，以及重做中切换项目时停止发送、旧项目 DETACHED 日志与确认数量、新历史隔离。bridge-f10-replay.log 通过。

D904 在 [BridgeRoadImportTest](../../src/test/java/com/plot/plugin/bridge/BridgeRoadImportTest.java) 重载自定义墙墩方案，验证显式同步保留样式、25% 锁定站、70% 可移动站、稳定 ID 和世界禁墩区。道路横移后锁定墩冲突以 span_locked 拒绝，不覆盖存档。bridge-f11-lock.log 通过。只读导入不授予接管权。

bridge-f10-full.log 未取得完成结果，重新运行 bridge-f10-11-full.log 用时 4 分 38 秒，8242 通过、2 跳过、0 失败、0 错误。构建、30 项 GameTest 及独立服务端冒烟通过。M11/M12 待客户端实测。下一步核对 F11 道路来源删除与切换、接缝和归属事务，生产接管及挖方继续冻结。

## F08 回调、混合施工与 F09 预览核对（2026-12-28，ea82925cd 加工作树）

E05 在 bridge-f08-red.log 复现调度器抛出异常后迟到的完成通知覆盖取消结果。[BridgeBuild](../../src/main/java/com/plot/plugin/bridge/BridgeBuild.java) 在提交异常时使本次票号失效，过期观察也返回失败。[CutLedgerTest](../../src/test/java/com/plot/plugin/bridge/CutLedgerTest.java) 验证迟到成功、待切格变为空气或石头、读取不可用均不能推进下层。E06 补齐测试世界桥台地基及空气初值后，组合挖方、铺装、直墙桥台的施工与撤销通过，第三方提前写入目标桥台或铺装均被拒绝。见 bridge-f08-mixed.log 和 bridge-f08-pending.log。

E10 在项目、设计、世界、会话、维度五种身份变更下验证过期发布、清理和旧令牌。E11 的 H544 直接调用 start 和 startOwned，验证零写入、历史栈顶不变、已有预约时优先拒绝 CUT。bridge-f08-identity.log 通过。bridge-f08-callback-full.log 全仓 7 分 34 秒，8239 通过、2 跳过、0 失败、0 错误，构建、30 项 GameTest 及独立服务端冒烟通过。

F09 随后扩展 [CutEvidenceTest](../../src/test/java/com/plot/plugin/bridge/CutEvidenceTest.java)，逐格比对正式 AIR 轮廓及非 CUT 的 XYZ 与状态，核对道路预览材料和索引。bridge-f09-exact.log 专项通过。客户端埋藏轮廓、实际会话与 M06/M12 仍待验证，挖方和道路接管继续冻结。下一步检查 F10 施工历史在异步取消和项目切换时的恢复行为。

## F08 挖方邻接与部分失败回放（2026-12-28，57b0a4776 加工作树）

E08 在 [BridgeUnderwaterGameTest](../../src/gametest/java/com/plot/plugin/bridge/BridgeUnderwaterGameTest.java) 的真实服务端切除层和保留面旁分别放置草、轨道、沙砾、水、熔岩、含水楼梯、箱子、未列入白名单的金块。16 种组合经过 assessCut 检查具体拒绝原因、原方块和方块实体，保留侧挂火把与安全石材对照。bridge-f08-neighbors.log 30 项通过。

E09 在 [CutLedgerTest](../../src/test/java/com/plot/plugin/bridge/CutLedgerTest.java) 通过受控调度器使第二层单格写入失败，检查首批进度、下游停止、正式计划索引、恢复日志回读与部分撤销重做。首次编译误用计划坐标接口，改用 BridgeBuild.writes 后 bridge-f08-ledger2.log 通过。bridge-f08-full.log 用时 5 分 17 秒，8234 通过、2 跳过、0 失败、0 错误，构建、30 项 GameTest 和独立服务端冒烟通过。

F08 仍为 BLOCKED。下一步补 E05 迟到回调、E06 混合结构外部冲突，继续核对 E10/E11 的会话切换及生产入口。M06/M12 和发布批准仍缺，挖方及道路接管继续冻结。

## F06 构件组合与 F07 地形边界（2026-12-28，1eb4dc569 加工作树）

[BridgeUnderwaterGameTest](../../src/gametest/java/com/plot/plugin/bridge/BridgeUnderwaterGameTest.java) 为原有预设补查结构必需角色。pierAndAbutmentHistoryOnSlope 交叉组合单柱、双柱、墙墩与直墙、翼墙、阶梯桥台，在缓坡和四格陡坎上逐一执行施工、撤销、重做、再次撤销。核对墩身、盖梁、桥台的角色和注册材料，跨刻回读方块，最后检查全部原始泥土。

[BridgeSite](../../src/main/java/com/plot/plugin/bridge/BridgeSite.java) 读取地表前检查边界和区块。高度图返回空列时报告 no_ground，真实底层方块仍可识别。terrainReadBoundaries 用受控高度值区分空列与上下限的有效方块，在服务端验证越界、未加载区块和箱子保护。首次 bridge-f06-server.log 的箱顶断言忽略测试场上方已有遮挡，改用放置前后的最高点并独立验证保护分类和方块实体。bridge-f06-server2.log 通过 30 项，随后加强陡坎场景。

bridge-f06-07-full.log 用时 6 分 9 秒，8233 通过、2 跳过、0 失败、0 错误。构建、30 项 GameTest 和独立服务端冒烟通过。客户端 M01–M15 仍未执行。下一步核对 F08 的 E01–E12，挖方和道路接管继续冻结。

## F05 路径、纵断面和支撑验收（2026-12-28，1eb4dc569 加工作树）

[BridgeCurvedGradeTest](../../src/test/java/com/plot/plugin/bridge/BridgeCurvedGradeTest.java) 组合三跨薄壁墩、半径 12 的 S 弯、非等高端点与两个坡度控制点。对比反向写入哈希与角色、平坡覆盖、逐列走面标高和相邻高差，检查 20% 锁定站和 75% 可移动站。禁墩区仅触及墩帽边缘时拒绝，避让保留站点 ID、锁和反向物理位置。另验证急弯、自交、过陡、端点插入和缺失支撑。初次非法路径测试把断言放在构造后，实际构造阶段已拒绝，移至构造入口后 bridge-f05-curves.log 四项通过。

[BridgeUnderwaterGameTest.curvedSweepHistoryBothDirections](../../src/gametest/java/com/plot/plugin/bridge/BridgeUnderwaterGameTest.java) 保留平坡正反向，增加三跨 S 弯纵坡正反向。首次 bridge-f05-server.log 暴露服务端测试仍用统一墩帽高度，建造中断。按列核验后 bridge-f05-stations.log 通过。随后将服务端和生产入口统一到 BridgeSupports.Snapshot.stageReady，检查整批所需的最强支撑条件，防止回放时因首格是墩身而跳过桥面承托。bridge-f05-shared.log 的 28 项 GameTest 通过。每个方向均执行建造、撤销、重做、再撤销和跨刻回读。客户端拖拽、取消和跨世界仍由 M04、M12 单独验收。

bridge-f05-full.log 全仓用时 8 分 47 秒，8233 通过、2 跳过、0 失败、0 错误。构建、28 项 GameTest 和独立服务端冒烟通过。

## F04 几何验收矩阵（2026-12-27，5d07e775d 加工作树）

[BridgeGeometryMatrixTest.referenceSectionsAndAnchors](../../src/test/java/com/plot/plugin/bridge/BridgeGeometryMatrixTest.java) 对 0°、30°、45°、60°、73.6°、90°、145° 各测 10 个设计。平板宽 3/14 格、长 8/96 格，箱梁和双梁长 12/64 格，48 格三跨墙墩采用对称主跨与非对称锁定站点。每组比较原位、反向、平移 (-137,-274) 及平移后反向的全部 XYZ、角色和方块状态，合计 280 份正式计划。另对箱梁和双梁测试中部净空区不改变计划、侵入桥面时拒绝。

独立按分离轴判定单格与梁带的正面积相交，检查逐层覆盖、四邻连通分量、箱梁空腔、双梁间隙和墩帽、墩脚锚点。初次双精度参考计算漏掉 30° 短双梁 Y=58 的 (0,-2) 边角。按实际二进制端点构造 BigDecimal，用 DECIMAL128 计算长度和单位法向量后，严格逐格比对通过。未放宽误差或修改生产几何代码。bridge-f04-precise.log 和扩展后的 bridge-f04-clearance.log 各 7 项通过。曲线另见 BridgeCurveTest 与 curvedSweepHistoryBothDirections。

bridge-f04-full.log 全仓用时 4 分 12 秒，8229 通过、2 跳过、0 失败、0 错误。构建、28 项 GameTest 和独立服务端冒烟通过。

## R8-05 设计撤销与纵断面净空（2026-12-27，0803f8946 加工作树）

在 ad2d347b3 和 0803f8946 的编辑器改动上继续。BridgePanel 在保存成功后才更新设计历史，撤销和重做从目标快照恢复道路来源、纵断面和支撑，并增加设计版本。拒绝覆盖会话内已替换设计，宿主有待处理施工、回放或恢复时禁止编辑。未把设计历史写入世界施工 History。

BridgeRuntime 以当前项目、世界会话、维度、世界对象、投影、路径和宽度检查纵断面地形缓存。BridgeProfileEditor 与 BridgeSchematicRenderer 按地形样点和纵坡控制点的并集计算、显示净空，缺测相邻区间不插值。地形仍为中心线采样，不能证明完整桥下空间安全。

bridge-design-profile.log 联合专项 512 通过，包含 [BridgeDesignHistoryTest](../../src/test/java/com/plot/plugin/bridge/BridgeDesignHistoryTest.java) 的保存失败、道路同步回放、施工互斥和 BridgeUiAuditRegressionTest 的尖峰、低点及缺测。随后增加 40 步历史边界与会话替换测试。M04、M10–M12 仍需客户端操作。

bridge-r10-design-profile.log 首轮仅 PlotLangParityTest 失败。补齐道路与土方的 31 个英文键，新增参数占位符与中文一致。bridge-r10-design-profile-final.log 全仓用时 4 分 33 秒，8222 通过、2 跳过、0 失败、0 错误，含 4 项设计历史测试。构建、28 项 GameTest 和独立服务端冒烟通过。

## F03 正式计划施工准入（2026-12-27，cfcf43b3c 加工作树）

计划构造器原用设计体积限制，已改为复制与排序前按 8192 格正式预算拒绝，计入 AIR。普通施工和联合核对均要求完整角色及匹配的地形摘要。缺角色的兼容快照仍可预览。联合核对额外拒绝未验证材料和正式挖方计划，不改变接管权限。

[BridgeAdmissionTest](../../src/test/java/com/plot/plugin/bridge/BridgeAdmissionTest.java) 覆盖 8192/8193、同位同材与异材、角色缺漏及替换。对 30 个预设注入材质或边界拒绝，验证缺角色、材料未验证和有地形时未绑定的计划无法投递，发送计数与历史项均为零。BridgeRoadGenerationTest 对正反向纵坡复核联合拒绝。BridgeCatalogTest 验证重复计划哈希，CutPlanBoundaryTest 与 CutEvidenceTest 核对 AIR、角色和证据。

[unsafeMaterialsCannotProduceAFormalPlan](../../src/gametest/java/com/plot/plugin/bridge/BridgeUnderwaterGameTest.java) 与生产共用 BridgeSite.verifyMaterial，在真实注册表上拒绝 10 例非法材料，5 tick 后逐格核对见证区未改变。bridge-f03-world.log 专项 501 项和 28 项 GameTest 通过；追加重复目标和角色替换断言后 bridge-f03-full.log 全仓 8195 通过、2 跳过、0 失败、0 错误。构建、28 项 GameTest 和服务端冒烟通过，耗时 4 分 51 秒。F03 通过，F08/F11 保持冻结。

## R8-04 / F13 全部预设的真实施工验证（2026-12-27，35f4c7554 加工作树）

[BridgeCatalogTest](../../src/test/java/com/plot/plugin/bridge/BridgeCatalogTest.java) 验证 8 组共 30 个注册 ID、正式计划、角色、双语和存档往返。新增按相同基准位置比较所有写入的 XYZ 集合，忽略材料后仍有 30 种形状。按正式计划生成的目录行与 [预设矩阵](BRIDGE_PRESET_CATALOG.md) 逐行一致。专项日志 bridge-r8-preset-parity.log。

[BridgeUnderwaterGameTest.x808_familyConstructionAndHistory](../../src/gametest/java/com/plot/plugin/bridge/BridgeUnderwaterGameTest.java) 从 11 个样例扩展到全部 30 个预设及 1 个附加带灯单轨配置。每项先核验绑定地形后的施工标识、批次覆盖、原生方块和坐标唯一性，再在 ServerWorld 中施工、撤销、重做、再次撤销。每个阶段立即和下一游戏刻分别逐格回读，历史只登记一次。S 弯正反向同步采用该检查。首次试验误用绑定地形前的标识，修正测试后 bridge-r8-catalog-bound.log 与 bridge-r8-catalog-ticks.log 均通过。27 项 GameTest 中 X808 是一个参数循环，附加单轨不计入预设数。F13 达到总纲要求。X807 与 M09–M10 客户端体验仍待实测。

bridge-r10-catalog-final.log 全仓回归用时 4 分 53 秒，8192 通过、2 跳过、0 失败、0 错误。构建、27 项 GameTest 与独立服务端冒烟通过。

## R9-02 D906/D908 与 R3-02 独立服务端验收（2026-12-27，faf9004bf 加工作树）

jointRoadReplay 使用 80 格纵坡道路实际网络预览和里程 16 至 64 的导入桥正式计划。规划采用可重复的地形样本，方块读写仅限 bridge_yard。核对两端接缝、共用路面目标、唯一坐标和清空保护。复查后放入金块，首批在到达写入器前拒绝，方块及空账本保持不变。移除测试金块后按阶段施工、撤销、重做、再撤销，每阶段后等待 5 tick，比对 ServerWorld 全部目标状态和保护位置。采用同步测试端口与 BridgeRoadBatch.Attempt，未接入生产 History 或远程客户端。导入计划仍禁止普通建造。

curvedSweepHistoryBothDirections 使用半径 12 的双转向平板桥，在真实服务端按正反方向分别执行建造、撤销、重做、再次撤销和逐格回读。首次编译引用类型错误已更正为 BridgePath.Shape 和 Point。bridge-r9-server-guard.log 26 项通过，bridge-r3-server-curve.log 27 项通过。bridge-r10-server-joint-full.log 构建、27 项 GameTest 和独立服务端冒烟通过，耗时 27 秒。单测任务 UP-TO-DATE，复核原 XML 为 8192 通过、2 跳过、0 失败、0 错误。

## R9-02 D909–D910 道路比较面板失效保护（2026-12-27，47328f7eb 加工作树）

面板显示比较结果时，BridgeOwnership.Watch 每秒最多发起一次后台读取，同一比较最多一个在途读取。只传路径和不可变日志，不访问世界、会话或 UI。另一个会话修改日志、日志损坏或无法读取时，面板清除比较、复查和写入核对结果，并区分需要重新比较与存档异常。选择或预览失效时丢弃旧观察对象。只读轮询存在刷新延迟，不能替代提交时的锁内验证。

bridge-r9-watch.log 联合专项 500 通过，包含语言键一致性、双会话变更、慢读取合并、重建比较和损坏日志保留。D910/M13 客户端尚未执行，未开启接管。

bridge-r10-watch-full.log 全仓回归用时 7 分 40 秒，8192 通过、2 跳过、0 失败、0 错误。构建、25 项 GameTest 与独立服务端冒烟通过。

## R9-02 D908–D909 联合任务归属锁（2026-12-27，76dc3780a 加工作树）

BridgeRoadBatch.History 在建造、撤销、重做和重试前都通过 BridgeOwnership.Reservation 获取归属日志发布锁。要求当前设计唯一匹配、没有竞争或释放记录。锁内核验项目存档、完整日志与道路切片，运行中复核项目对象、道路快照身份、桥梁版本、世界、维度和投影。结算恢复日志后释放归属锁，启动异常也释放。未增加客户端接管入口。

BridgeOwnershipTest 使用两个独立会话，覆盖未接管、竞争释放、同内容换快照、过期日志和已释放。BridgeRoadGenerationTest 正反向纵坡使用临时目录中已提交的归属日志，复用调度器冲突、中断及重复回调场景。bridge-r9-claim-verified.log 联合专项 498 通过。真实客户端写入、跨进程强退和多人世界仍待验证。

首次全仓 bridge-r10-claim-full.log 发现路灯缺 9 个英文键，预设排至 Z=42 超出原场地 Z=24 上界。补齐英文键，lamp_yard 从 49×28×25 扩为 49×28×49，并在放置前断言坐标范围。保留原有邻块更新、支撑与状态检查。bridge-r10-lamp-check.log 语言及 25 项 GameTest 通过。bridge-r10-claim-final.log 全仓用时 5 分 29 秒，8191 通过、2 跳过、0 失败、0 错误。构建、25 项 GameTest 与独立服务端冒烟通过。

## R9-02 D907–D909 路网预览、切换维度与版本失效（2026-12-27，20b320089 加工作树）

RoadBridgeSnapshotTest 通过 RoadNetworkGenerator 生成 R04 十字、R09 隧道、R11 立交与 R06 纵坡。核验无部分失败、无错误、边集齐全、逐边快照不改变施工记录顺序。复杂场景均无单边归属，R06 有归属。首次选用 R01 平路未获得肯定证据，改用 R06。测试用区段元数据，覆盖生成至快照，不含客户端选路或生产接管。

BridgeRoadBatchChecks 对正反向纵坡分别在撤销、重做首批后切换模拟维度。新维度零写入，旧维度同位置被恢复日志保护，游标未移动，切回不能复用失效任务。另在首个原值读取期间改变有效版本，验证零写入、无原值入账、无历史项、宿主可编辑。有效性由测试回调提供，生产归属与客户端生命周期仍待联验。

bridge-r9-world-stale.log 联合专项 497 通过，零跳过、失败或错误。

9109f9df3 对应工作树全仓回归 bridge-r10-world-full.log 用时 5 分 33 秒。8177 通过、2 跳过、0 失败、0 错误，构建、25 项 GameTest 与独立服务端冒烟通过。

## R9-02 D907 历史对照与 D908 重做冲突（2026-12-27，36ad67255 加工作树）

以道路导入提交 1462312c8 的父提交 440d0730e 为对照。通过 git archive 单独导出 src/main/java，用当前构建环境编译旧生产源码。截取 BridgeRoadGenerationTest 的生成及哈希部分，移除桥梁依赖并调整测试包以调用旧版包内施工排序方法。斜向、附属带、纵坡正反向六组与当前固定值全部一致。bridge-r9-historical.log 通过 1 项，未覆盖复杂路网端到端。

BridgeRoadBatchChecks 在重做首批后插入玩家方块，首次冲突与带冲突重试均保留方块、待写序列和历史游标。解除冲突后全部实际发送记录按序与预期逐条相同，无重复。首次测试在调度中读取未结算账本失败，改为观察世界并在停队后核验账本。bridge-r9-redo-retry.log 和增加重复冲突与发送序列断言后的 bridge-r9-redo-exact.log 均通过。仅模拟世界，生产双侧回放与跨世界真机仍待验，接管关闭。上轮全仓结果不含本轮新增测试断言。

## R9-02 D907 普通道路写入回归（2026-12-27，8260dd4b1 加工作树）

BridgeRoadGenerationTest 对斜向、附属带、纵坡正反向共六组真实道路生成结果，在桥梁读取前和解绑后按 GenerateRoadCommand 施工顺序校验 XYZ、可空原状态与完整目标状态。六组 SHA-256 固定值取自本工作树首次读取前，独立复跑通过。单边预览具备归属证据，加入平交或分层自交元数据、隧道衬砌后不再提供单边归属。尚缺历史版本同输入对照和复杂路网端到端验证。D906、D908、D909 生产验证仍待完成，接管关闭。

bridge-r9-road-golden.log 联合专项 493 通过，无失败或跳过。本次仅追加测试，上一轮全仓结果不含这些新增断言。

## R9-02 D906 恢复目录并发与异常记录（2026-12-27，8260dd4b1 加工作树）

BridgeRecovery 在同一目录锁内申请和释放待确认记录，仅允许删除内容完全匹配的 PENDING。拒绝空申请、越界和重复位置。读取时校验整数坐标、状态、原值、目标值和位置唯一性，遇到异常保留文件并阻止准入。BridgeRecoveryReservationTest 覆盖同进程双通道争锁、重复释放、独立记录保留及异常 JSON。跨进程强退与生产双侧回放仍待验，接管保持关闭。

bridge-r9-recovery-lock.log 联合专项 493 通过。bridge-r10-recovery-lock-full.log 全量 8173 通过、2 跳过、0 失败，构建、25 项 GameTest 和独立服务端冒烟通过，用时 7 分 16 秒。

## R9-02 D906 联合任务发送前日志（2026-12-27，8260dd4b1 加工作树）

联合施工、撤销、重做在调度前取得 recovery 目录锁，检查同世界同维度重叠后原子写入 PENDING 并回读验证。只把实际请求写入待确认列表，冲突检查额外覆盖已省略的保护区清空位置。结算先保存异常证据，再核对并移除本次待确认文件。若启动明确未发送则释放。丢失回调时按整份请求保守阻断，空原值不能用于恢复。

双向坡道模拟回调前重开恢复目录。同一目录中换项目或连接仍拒绝重叠，其他维度通过。覆盖保护区旧记录、重复申请、正常结算、撤销和重做窗口。未实际强杀客户端或模拟断电，未自动恢复施工。生产接管仍未开放。

bridge-r9-pending-final.log 联合专项 490 通过。bridge-r10-pending-full.log 全量 8170 通过、2 跳过、0 失败，构建、25 项 GameTest 和独立服务端冒烟通过，用时 8 分 41 秒。

## R9-02 D906 阶段回读与中断日志（2026-12-27，82532d407 加工作树）

WriteGuard.batchSize 限定本批可发送的连续前缀，联合施工、撤销与重做均在道路实体、道路清空和桥梁各依赖阶段边界停下。上阶段回读不足时不进入下一阶段。双向坡道测试将道路第 20 格回读延迟三个 tick，桥梁仍为零发送。保护区变化后终止。

联合历史复用 BridgeRecovery 原子写入异常结算记录，包含联合清单及阶段的摘要、操作方向、原值、已确认与未确认目标。重开日志后验证 40 格已确认与 40 格待确认，拒绝重叠写入和损坏日志。仅在结算时落盘，未覆盖进程在回调前崩溃，也不会自动恢复世界或重建历史。生产接管仍冻结。

桥梁、道路命令及调度器联合专项 490 通过。合并隧道修复后首次全量 8167 通过、3 失败、2 跳过。补齐英文 5 键，并通过 RoadGoldenSnapshotGeneratorTest 对照。以下各列依次为挖方量、隧道方块数和放置总数。

| 隔离构建条件 | R08 | R09 |
|---|---|---|
| 现行隧道逻辑 | 6948 / 1256 / 1586 | 4682 / 2112 / 2518 |
| 仅恢复旧洞门厚度参数 | 7284 / 1604 / 1934 | 4754 / 2252 / 2658 |
| 再恢复旧覆土判定 | 7470 / 1604 / 1934 | 4892 / 2252 / 2658 |

第三行重现原基准。保留生产隧道修复，更新 R08、R09 快照并增加净空受阻、衬砌缺失和桥梁支承缺失均为零的检查。路面、桥梁方块数与结构数量未变。道路基准及语言专项 16 通过。对照日志 bridge-r9-gold-portal-control.log 和 bridge-r9-gold-cavity-control.log。

bridge-r10-stage-verified.log 单测 8170 通过、2 跳过、0 失败。源码打包堆耗尽，终止阻塞的冒烟子进程。bridge-r10-stage-heap.log 使用 -Dorg.gradle.jvmargs=-Xmx3G --no-parallel --max-workers=2，复用单测，重新打包、25 项 GameTest 和独立服务端冒烟通过。未修改 Gradle 默认参数。

## R9-02 D906 完整清单与任务失效（2026-12-26，cd9cb3c92 加工作树）

道路快照保留原始记录迭代顺序，联合历史复用 GenerateRoadCommand.orderForWorldConstruction，随后按 BridgeBuild.executionWaves 展开保留的桥梁写入。启动时逐项核对完整清单并发送冻结副本，拒绝子集、乱序和目标替换。保留批次顺序尚不等同于强制各依赖阶段之间单独等待回读。

双向纵坡联合测试使用完整清单。模拟上下文失效后停止读取新世界作为旧任务的确认依据。前 40 格已确认，后 40 格超时未确认，旧任务无法恢复发送且不在新历史登记。Receipt 仅在任务结算后提供计划键、任务 ID、原值、已应用位置和未确认目标的不可变内存快照。尚未验证真实客户端项目切换、重启后恢复和生产接管。

bridge-r9-detach.log 联合专项 490 通过。bridge-r10-detach-full.log 全量 8164 通过、2 跳过、0 失败，构建、25 项 GameTest 和独立服务端冒烟通过，用时 7 分 19 秒。

## R9-02 D906 联合批次宿主异步历史（2026-12-26，b94ab5908 加工作树）

BridgeRoadBatch.History 实现 CommandService.AsyncReplay。初次发送预留宿主施工窗口，按已确认索引和实际原值组成一条历史。撤销逆序、重做正序，部分回放后仅重试剩余位置。历史代次改变后停止发送。启动异常且未发送时释放预留并允许重试，重复完成回调不再结算。

双向坡道以真实宿主、调度器和内存方块验证 41 格混合任务。撤销 40 格后保护区受阻，指针不动且仅余一格。第一次重试模拟队列拒绝，第二次恢复完成，随后正序重做全部 41 格。另验首次启动异常、重复回调、回放排队后清空历史。仅测试路径注入发送器，未接生产世界、双侧文件事务或重启恢复。

bridge-r9-joint-retry.log 联合专项 490 通过。bridge-r10-joint-history-full.log 全量 8164 通过、2 跳过、0 失败，构建、25 项 GameTest 和独立服务端冒烟通过，用时 6 分 30 秒。

## R9-02 D906 联合批次中断与回放（2026-12-26，b94ab5908 加工作树）

BridgeRoadBatch 在双方写入核对后限定目标坐标和状态，保护区清空目标不进入允许集合。每批通过 WriteGuard.beforeBatch 重读保护区空气状态，保留底层写入守卫和上下文检查。按调度器成功索引、原值及实际回读确认登记可撤销位置。未确认写入使本次联合记录冻结，不允许自动重发或回放。

双向坡道使用真实调度器、模拟世界、20 个道路目标和 21 个桥梁目标。第一批确认 40 格后保护区出现方块，末格停止。保护区恢复后只撤销、重做已确认的 40 格。另验越权清空、外部替换、上下文失效和回读超时。仅测试入口使用联合守卫，未接生产命令、宿主联合历史或跨会话恢复。导入设计仍禁止施工。

bridge-r9-joint-final.log 联合专项 490 通过。bridge-r10-joint-full.log 全量 8164 通过、2 跳过、0 失败，构建、25 项 GameTest 和独立服务端冒烟通过，用时 7 分 3 秒。

## R9-02 D906 逐批原方块校验（2026-12-26，b94ab5908 加工作树）

共用调度器在上一批回读完成后、下一批首次发送前调用 WriteGuard.beforeBatch。桥梁施工、撤销和重做按批读取原状态，拒绝不可读位置、非计划写入、重复坐标和历史预期不符。每格实际发送前再核对本批读数，变化即停止。每批最多 40 格，未更改普通道路的非检查队列。

BridgeDispatchTest 验证第二批第 35 格不可读时仅第一批 40 格可撤销重做。另在首格发送时将第二格改为金块，确认后续写入停止且撤销保留金块。测试使用真实调度器及内存方块。未接入道路接管的联合写入器，清空保护区的双侧约束仍待验。

bridge-r9-batch-drift.log 联合专项 490 通过。bridge-r10-batch-full.log 全量 8164 通过、2 跳过、0 失败，构建、25 项 GameTest 和独立服务端冒烟通过，用时 6 分 41 秒。

## R9-02 D906 共用调度器取消与部分撤销（2026-12-26，b94ab5908 加工作树）

BlockPlacementScheduler 在调度回调内收到取消时先标记停止，读取原方块后再次判断。发送中的写入先计入结果，已发送且等待回读的写入继续确认，后续写入停止。取消只覆盖调用时已有的任务，完成回调新建的任务保留。调度期间拒绝重入 tick。

GenerateRoadCommand 实测第二格读取时取消，仅第一格进入成功记录，撤销恢复第一格的实际原值，第二格后放的金块保持不变。带回读任务验证只确认首格，另测发送中取消和替代任务。使用内存方块写入器，未开放生产接管或更改常规道路计划。双侧保护区逐批校验仍待验。

bridge-r9-shared-road.log 联合专项 488 通过。bridge-r10-shared-full.log 全量 8162 通过、2 跳过、0 失败，构建、25 项 GameTest 和独立服务端冒烟通过，用时 5 分 5 秒。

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
