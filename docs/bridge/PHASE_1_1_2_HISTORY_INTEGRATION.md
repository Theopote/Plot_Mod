# Phase 1.1.2 公共异步历史集成

2026-12-14。起始工作区干净，HEAD 为 1b24e3f3c3d40102c691296417f94c4c97498796。结论为**定向离线检查通过，完整验收待定**。验收方报告[基线 CI](https://github.com/Theopote/Plot_Mod/actions/runs/49222946010) 的 Ubuntu、Windows、Road、Building、独立服务器五项通过。当前环境无法独立读取该页。本轮本地修改未提交，尚无对应的 Actions 结果。

## 使用与状态

1. 点击历史条目后，同步命令连续执行，异步命令等待回读。面板显示实际索引。等待期间不能重复跳转。
2. 回放部分失败后，历史保留原命令和索引，禁止新增编辑、开启事务或沿反方向越过未恢复的命令。核对世界后点击重试，或再次执行原方向的撤销或重做。重试只完成中断的这一步，用户可重新选择后续目标。
3. 施工期间允许查看其他插件、调整视图或编辑未提交参数。共享历史暂时预留给施工命令。为兼容原调用，允许打开空事务，但不能提交冲突编辑，施工记录独立于该事务。
4. 普通插件切换只隐藏预览。主动停止或禁用会停止新发送并结算。同一项目、世界、维度和历史代次下，确认修改仍能登记。更换项目对象时清空旧历史并作废剩余跳转及票据。世界或连接失效时停止后续写入，不能跨世界回放。清空历史不等同于还原世界。

## 异常核对

插件数据目录的 `projects/recovery/<operationId>.json` 只在异常结算时生成。记录操作 UUID、项目身份、世界、维度、会话、桥梁 UUID、原计划 SHA-256、操作类型、时间、恢复状态以及确认和待确认位置的前后完整 BlockState。INTERRUPTED 表示未完整完成，UNCONFIRMED 表示存在未确认发送，DETACHED 表示原归属失效。正常完成、全量无需修改时不产生文件。

新建造前检查同一世界和维度的待确认位置。连接计数变化、换项目或换桥不能绕过重叠检查。回放中遇到未知位置仅核对，不盲目补发。记录损坏或目录不可读时停止建造。写入失败时报告错误并保留日志，在当前进程阻止该目录继续施工。

先备份并核对原项目和世界，对照坐标、before 和 target 查看实际状态。若出现第三方状态或无法排除迟到命令，保持记录并停止覆盖。只有人工确认整个异常任务已处理后，才可将对应文件移出扫描目录另存归档。文件提供核对依据，不会自动导入历史或执行写入。服务器地址或单机存档显示名可能重名，保守匹配可能误阻断。客户端观察无法证明服务器写入归属。

## 文件清单

生产路径相对 src/main/java/com/plot。

- core/command/CommandService.java 扩展 AsyncReplay，增加原方向恢复、逐项跳转、预留和旧施工回调登记。core/context/ApplicationContext.java 在项目对象替换时使旧历史失效。
- infrastructure/event/block/BlockPlacementScheduler.java 在受检任务结算回调前释放已完成任务，使相邻异步命令可以继续排队。保留旧入口完成顺序。
- ui/panel/HistoryPanel.java 移除循环发事件，增加等待和重试反馈。ui/panel/layer/LayerPanel.java 暂停冲突编辑，LayerEditHistory.java 为已应用的颜色、线型、属性和结构变更调用原撤销逻辑。
- plugin/bridge/BridgeBuild.java、BridgeRuntime.java、BridgePanel.java、BridgeSession.java 和新增 BridgeRecovery.java 接入预留、同归属停用、异常保存、读取、重叠检查与提示。沿用 AtomicFileWriter，不改变设计 schema。
- plugin/building/ui/BuildingActions.java、plugin/earthwork/manager/EarthworkBuildManager.java、plugin/pattern/ui/PatternActions.java、plugin/powerline/ui/PowerLineActions.java、plugin/road/manager/RoadPreviewManager.java 只改施工准入和历史登记。旧命令仍按原条件判断是否有实际修改。未改道路生成或桥面几何。
- src/main/resources/assets/plot/lang 下 en_us.json、zh_cn.json 增加双语反馈。src/test/java/com/plot/plugin/bridge 下 SafetyChecks.java 复用夹具，新增 HistoryChecks.java 和 HistoryIntegrationTest.java。更新 PHASE_1_1_ACCEPTANCE.md 并新增本文。

## 实测

Java 21 定向 javac 使用已编译宿主类、映射版 Minecraft 1.21.10、Fabric Loader 及本地依赖，变更生产源码和独立检查编译退出 0。HistoryChecks 用真实 ApplicationContext、CommandService、BlockPlacementScheduler、图层管理器与模拟世界，退出 0。

| 编号 | 离线检查结果 |
| --- | --- |
| B133–134 | 部分重做和撤销失败后，普通新命令不能破坏分支，重试原方向恢复 |
| B135–136 | 混合同步和异步双向跳转、重复点击拒绝、失败停步、相邻两次异步撤销通过 |
| B137 | 实际图层颜色、锁定、线型回滚后与原状态一致，历史未增加 |
| B138–139 | 旧入口模拟完成回调可正常撤销，施工期间禁止冲突操作，空事务回滚不带走施工记录 |
| B140 | 切换项目和清空历史后旧回调不推进跳转 |
| B141–142 | 读取异常 JSON 验证归属、摘要、39 个确认及 1 个待确认位置，新任务拒绝重复发送 |
| B143–144 | 同项目释放面板后首批 40 格可正常撤销，成功施工和双向跳转没有生成异常文件 |

SlabChecks、PipelineChecks、BridgeChecks、BuiltinChecks、HardeningChecks、ClosureChecks、SafetyChecks、RegistryIsolationChecks 均退出 0。SafetyChecks 中的 unconfirmed 拒绝是预期保护。双语键集合对应，git diff --check 通过。

| Windows Wrapper 命令 | 退出码 |
| --- | --- |
| `.\gradlew.bat test --tests "com.plot.plugin.bridge.*"` | 1 |
| `.\gradlew.bat test --tests "*CommandServiceTest"` | 1 |
| `.\gradlew.bat test --tests "*BlockPlacementSchedulerTest"` | 1 |
| `.\gradlew.bat test` | 1 |
| `.\gradlew.bat build` | 1 |
| `.\gradlew.bat runServerSmoke` | 1 |

已复用 Gradle 9.9.3、模块与 Loom 缓存。六项均在 modImplementation 配置解析时访问 maven.fabricmc.net 的 fabric-api-deprecated 0.138.4+1.21.10 POM 失败，Permission denied: getsockopt。源码静态计数为桥梁 58 个入口（原 46 加 12）、命令服务 12 个、调度器 4 个。**实际 JUnit 执行 0 个**，过滤器匹配数未能由 Gradle 验证。

## 剩余风险与真机验收

- 尚未运行客户端。需验证历史面板真实点击、图层拖动中断与弹窗、五个旧插件各自施工及快捷键、视图平移缩放、同项目禁用与跨项目切换。B138 检查共用登记路径，未运行五种旧插件的完整施工。旧命令未统一改写为 AsyncReplay。
- 测试单机和远程延迟、断线、维度切换、重启重新核对 JSON、第三方修改以及磁盘故障。记录在结算时生成，进程提前退出仍可能缺失。异常 JSON 数量较多时，同步扫描和写入可能增加客户端帧耗时。
- 需取得当前改动对应的完整 CI、构建与独立服务器结果。未进入 Phase 1.2。
