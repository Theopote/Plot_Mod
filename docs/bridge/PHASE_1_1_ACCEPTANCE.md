# Phase 1.1 验收记录

## 2026-12-14 · Phase 1.1.2 最终回归修复

**定向离线验证通过，完整验收待定。** 起始 HEAD 和本地 origin/master 均为 7549cb0fb862bd9ebc087ff6c3a682e7a00bdb33。验收方提供的 [Actions 49227635787](https://github.com/Theopote/Plot_Mod/actions/runs/49227635787) 显示该基线 Ubuntu Java 21、Windows Java 21、Road、Building 和独立服务器五项通过。当前环境无法独立读取运行页，该结果只覆盖基线。下方各旧阶段的本地结果按当时执行情况保留。

### 修改和边界

- Project.captureFromAppState 将仅存在于内存的历史会话标识传给快照。ApplicationContext.setCurrentProject 据此区分会话，AppState 继续转发。普通保存、规范化后同路径保存、首次保存及同会话快照更新保留历史。真正新建和从磁盘加载均产生新会话，同文件主动重载也清空旧历史。另存为不同路径在写入成功后隔离历史，保留 savedFromPath 与原有保存事件，供桥梁 sidecar 迁移使用。
- ProjectSession.save 在关闭画布或客户端时保存 default.json。如果当前正式项目另有路径，只写默认会话副本，不切换活动项目或发布另存为事件。副本不复制具名项目的桥梁 sidecar，重新打开原文件才能使用原绑定。
- 更正前次报告。基线的 PatternActions.buildInWorld 未接入预留，起始工作区已有未提交修复。本次保留并验证了该改动。逐一检查 BuildingActions、EarthworkBuildManager、RoadPreviewManager、PowerLineActions 和 PatternActions 的施工门禁及 schedulePlacement 登记。仅在图案实际写入后登记，保留结果反馈与预览清理。
- Command.supportsHistoryJump 默认允许，CompositeCommand 逐项判断。BuildingGenerateCommand、EarthworkGenerateCommand、GenerateRoadCommand、PatternGenerateCommand 和 PowerLineGenerateCommand 的分帧模式不允许面板批量跨越。CommandService.jumpTo 先检查完整区间，遇到这些命令就拒绝整次跳转，保持原索引。同步命令和桥梁 AsyncReplay 继续使用既有逐步跳转。未改生成算法、桥梁模型、预算或 Ghost。

### 对照测试

新增 FinalRegressionTest.java 与 RegressionChecks.java。Java 21 定向 javac 使用本地映射版 Minecraft、已编译宿主类和缓存依赖。用 git show 提取原提交相关源码到临时目录做对照，未切换工作区。基线 B145、B147、B148、B149、B150 均触发预期断言。修复后独立入口六项通过，退出 0。

| 编号 | 修复后实测 |
| --- | --- |
| B145 | 真实 Project.saveToFile 后保留撤销、重做与代次。替换快照及写入 default.json 副本后，活动路径与历史不变 |
| B146 | 真实 loadFromFile 重载同 UUID 文件时隔离历史。另存为 B 后保留 A 的来源路径 |
| B147 | 实际调度器在首批后执行同项目保存，45/45 模拟写入完成，施工命令仍在历史中 |
| B148 | 实际 PatternActions.buildInWorld 预留历史，写入 1 格、清除预览、登记 1 条并成功撤销 |
| B149 | 其他预留、事务、回放等待及失败恢复状态均未额外写入，保留图案预览 |
| B150 | 实际道路命令、桥梁和同步命令混合，跨越道路的正反向跳转被拒，安全区间内仍可跳转 |

HistoryChecks、SlabChecks、PipelineChecks、BridgeChecks、BuiltinChecks、HardeningChecks、ClosureChecks、SafetyChecks、RegistryIsolationChecks 独立运行均退出 0。测试使用模拟世界和投影，未运行 Minecraft 客户端。

### Windows Wrapper 实测

| 命令 | 退出码 |
| --- | --- |
| `.\gradlew.bat test --tests "com.plot.plugin.bridge.*"` | 1 |
| `.\gradlew.bat test --tests "*CommandServiceTest"` | 1 |
| `.\gradlew.bat test --tests "*BlockPlacementSchedulerTest"` | 1 |
| `.\gradlew.bat test --tests "com.plot.plugin.pattern.*"` | 1 |
| `.\gradlew.bat test` | 1 |
| `.\gradlew.bat build` | 1 |
| `.\gradlew.bat runServerSmoke` | 1 |

使用 Java 21 和本地 Gradle 9.9.3、Loom、模块缓存。七次均在解析 modImplementation 时无法获取 maven.fabricmc.net 的 fabric-api-deprecated 0.138.4+1.21.10 POM，报 Permission denied: getsockopt。静态统计桥梁 64 个入口，含原 58 个，命令服务 12 个、调度器 4 个、图案 107 个。实际 JUnit 执行 0 个，未验证过滤器匹配、完整构建或独立服务器。尚需修复提交对应的 CI。

### 待真机确认

1. 施工中 Ctrl+S、关闭再打开画布、退出后重进、主动重载、另存为及跨项目切换，检查历史归属和 sidecar 迁移。
2. 真实图案预览、施工和部分取消，核对桥梁恢复期间禁止写入和恢复后可再次施工。
3. 实测混合历史面板与快捷键。旧式分帧命令的单步撤销和重做仍沿用旧契约，需等待队列完成。完整 AsyncReplay 适配、人工结束恢复和异常文件索引留作后续独立事项。


## 2026-12-14 公共历史集成复核

Phase 1.1.1 主体通过。验收方提供的 [GitHub Actions 49222946010](https://github.com/Theopote/Plot_Mod/actions/runs/49222946010) 对应 1b24e3f3c3d40102c691296417f94c4c97498796，Ubuntu Java 21、Windows Java 21、Road、Building 和独立服务器共 5/5 通过。本次环境无法直接读取运行页。此前本地 Wrapper 失败的记录仍是当时的实际结果。

**Phase 1.1.2 等待独立验收。** 该工作区尚无对应 CI。离线运行新增 B133–B144 与原有检查通过，Gradle 在解析 Fabric 依赖时受阻，未执行 JUnit。客户端尚未完整验证。详见[公共异步历史集成报告](PHASE_1_1_2_HISTORY_INTEGRATION.md)。

## 早期验收记录


**Phase 1.1 部分通过。** 2026-12-14 验收方提供了基线 e7a7197337ec68c0fc68a9b3383f0238c7c6b428 的 [GitHub Actions 49216342648](https://github.com/Theopote/Plot_Mod/actions/runs/49216342648) 记录。Ubuntu Java 21、Windows Java 21、Road、Building、Dedicated-server smoke 共 5/5 通过。本次环境无法独立打开该链接。客户端验收仍不完整。

该结果只覆盖上述基线。本地 Phase 1.1.1 的取消、历史与分类改动见 [施工安全专项](PHASE_1_1_1_CONSTRUCTION_SAFETY.md)，尚无对应 CI。以下保留 502b4a3ca 阶段的历史执行记录，B117 原先合计的两个异常现分为一个确定失败和一个待确认。

## Windows Wrapper

| 实际命令 | 退出码 |
| --- | --- |
| .\gradlew.bat compileJava | 1 |
| .\gradlew.bat test --tests "com.plot.plugin.bridge.*" | 1 |
| .\gradlew.bat test | 1 |
| .\gradlew.bat build | 1 |
| .\gradlew.bat runServerSmoke | 1 |

本机未发现完整的 9.9.3 Wrapper 缓存。使用临时 GRADLE_USER_HOME 重试，五次均在下载 services.gradle.org/distributions/gradle-9.9.3-bin.zip 时出现 java.net.SocketException Permission denied: getsockopt。任务均未开始，未验证发行包、独立服务器或道路测试。既有道路样例变更保留十倍断言，本次没有修改或屏蔽测试。

## 离线证据

以下来自开发工作区提交前的 Java 21 定向 javac 与独立 main，使用本地已编译类、Loom 映射和缓存依赖。编译退出 0。未通过 Gradle 执行 JUnit，亦未在新 HEAD 下重跑独立 main。新增测试位于 src/test/java/com/plot/plugin/bridge，SlabPipelineTest.java 提供 B101–B119 共 19 个 JUnit 入口。

| 范围 | 实际执行和结果 |
| --- | --- |
| B101–B110 | SlabChecks.java 通过两轴、斜角、反向、负坐标、奇偶宽、窄桥连通、1/2/5 层、材质分配、重复与孔洞检查 |
| B111–B113 | SlabChecks 的模拟现场拒绝非法材质、越界与超预算，整个入口退出 0 |
| B111 补充 | RegistryChecks.java 退出 0。对临时映射副本应用 Fabric PackageAccessFixer 后初始化 Minecraft 注册表。5 种有效状态含横向原木，7 种不稳定或非整块及 3 种非法 ID 或属性均按预期处理 |
| B114 | PipelineChecks.java 使用隔离 GhostBlockManager、实际 BlockPlacementScheduler 和模拟世界。272 个位置的预览与写入逐状态一致，撤销和重做各 272 个 |
| B115–B116 | 设计版本、世界和维度变化使旧计划不可用 |
| B117 | 首批 40 个中模拟 1 个发送失败、1 个未观察到写入。取消后仅 38 个进入历史，撤销恢复写入时读取的原木轴向等状态，重做 38 个。另一个任务 1/1 完成 |
| B118–B119 | 独立 owner、失效和清理检查通过，PipelineChecks 退出 0。覆盖预览组件，不覆盖真实客户端生命周期事件链 |
| B120 | BridgeChecks、BuiltinChecks、HardeningChecks、ClosureChecks 均退出 0，包含三轮订阅和 BH-01–04。原有 JUnit 入口保留 |

## 尚未执行的客户端验收

1. 测试世界选直线和手输端点，核对中英文、四标签、投影缺失、断面与轮廓。
2. 对轴向桥与一格宽斜桥检查 Ghost、原木轴向和铺装高度，建造后逐格比对。确认箱子、未加载区块、越界、无权限和忙碌队列都能阻断。
3. 施工中取消，再通过真实历史面板撤销和重做。检查延迟、断线和部分失败，确认其他插件任务与 Ghost 保留。
4. 更改设计、切项目、换维度、修改投影、停用重启，检查旧结果与资源回收。补测保存迁移、冲突和草稿恢复。

Phase 0 沿用 PHASE_0_ACCEPTANCE.md 的 F00–F10 判定。当时完整 CI、独立服务器与客户端证据仍缺失，未标记 Phase 0 或 Phase 1.1 为 PASS。本次基线 CI 补证不替代 Phase 0 真机验收。
