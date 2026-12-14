# Phase 1.1.1 施工安全与异步历史一致性

2026-12-14，起始 HEAD 为 e7a7197337ec68c0fc68a9b3383f0238c7c6b428，工作区干净。**源码修改和定向离线验证完成，正式验收待定。** 验收方报告[基线 CI](https://github.com/Theopote/Plot_Mod/actions/runs/49216342648) 五项通过。本次未能独立访问页面，本地改动未提交，不能沿用基线结论。

## 修改清单与行为

以下 Java 路径相对 src/main/java/com/plot。

- core/command/CommandService.java 增加可选 AsyncReplay。undo 和 redo 返回 true 表示请求被接受。由客户端回调确认整次回放成功后才改变索引。等待期间拒绝重复撤销、重做、执行、外部登记与开启事务。clear 作废票据并递增历史代次。同步 Command 保留原路径。
- api/world/IBlockPlacementService.java 保留原构造入口并扩展 ExecutionResult、ProgressSnapshot。infrastructure/event/block/BlockPlacementScheduler.java 保留 legacy 立即取消。受检任务的本地取消或全局取消都停止新批次，在途位置继续回读。100 tick 后仍无结果的保留索引和写入前完整状态。每批仍限 40。
- plugin/bridge/BridgeBuild.java 保存成功子集、完整原状态和操作归属。已满足目标的方块没有写入和撤销记录。失败或取消保留原游标和原始清单，重试检查期望状态，跳过已恢复位置。超时回放位置仅允许核对，迟到结果出现前拒绝重发。原任务独立登记，不进入后来开启的事务。原项目、世界或历史代次失效时不向新历史登记。
- plugin/bridge/BridgeRuntime.java、plugin/BridgeDesignerPlugin.java 区分隐藏预览与释放项目。普通切换只清 Ghost 和确认状态。设计输入使预览失效，已提交的设计版本或投影改变会在批次检查时停发。释放、停用、切换世界或断线时停止后续施工并保留结算。面板可跟踪历史中较早的桥梁回放。
- plugin/bridge/BridgePanel.java 和 src/main/resources/assets/plot/lang 下 en_us.json、zh_cn.json 显示操作、计划、发送、回读、无需修改、确定失败、待确认和未执行，以及恢复提示。两种语言各 98 个桥梁键。
- src/test/java/com/plot/plugin/bridge 新增 ConstructionSafetyTest.java、SafetyChecks.java、RegistryIsolationChecks.java。PipelineChecks.java 保留 B117 的两个异常总数，并分别断言失败 1、待确认 1 及具体索引。原 34 个入口保留，新增 12 个。同步更新 PHASE_1_1_ACCEPTANCE.md 并新增本文。

未改 SlabPlanner、设计存储、几何预算、道路算法和五个旧插件的生成命令。检查了 Building、Earthwork、Road、Pattern、PowerLine 的队列使用，未把旧命令直接转换成新的异步契约。

## 结果和核对方法

已发送包含回读确认与待确认。计划数等于确认修改、无需修改、失败、待确认与未执行之和。重试时计划数指本次待处理清单。旧 B117 的 272 个计划位置中发送 39 个，回读 38 个，待确认 1 个，另有 1 个发送失败，232 个未执行。撤销和重做各只处理 38 个。

在游戏日志中搜索 `Bridge recovery`。UNCONFIRMED 标明未确认的位置，DETACHED 标明脱离原历史的已观察写入。按项目、世界、维度、会话、操作、坐标、before 和 target 对照原世界。先备份，再核对实际状态。存在第三种状态或无法确认归属时不要覆盖。回放失败请先重试同一方向，避免新建命令截断重做分支。原建造超时的位置不会因迟到自动进入撤销。若需保留证据，日志轮换前保存副本。

IClientWorldAccess.runOnIntegratedServer 可调度服务端世界读取，但接口不提供与具体 /setblock 绑定的回执或命令序号。服务端读到目标值也不能排除并发同值修改。当前使用客户端后续观察，不声称取得服务器归属确认。断线后仍需客户端 tick 完成结算。进程骤停、日志轮换、迟到命令和多人并发仍有风险，未提供跨进程事务恢复。旧插件在异步回放期间调用 pushExecuted 或 beginTransaction 会收到冲突异常，需联机检查交互。

## Windows Wrapper 实测

| 命令 | 退出码 |
| --- | --- |
| `.\gradlew.bat test --tests "com.plot.plugin.bridge.*"` | 1 |
| `.\gradlew.bat test --tests "*BlockPlacementSchedulerTest"` | 1 |
| `.\gradlew.bat test --tests "*CommandServiceTest"` | 1 |
| `.\gradlew.bat test` | 1 |
| `.\gradlew.bat build` | 1 |
| `.\gradlew.bat runServerSmoke` | 1 |

使用 Java 21 和临时 Gradle 用户目录，复用本地 Gradle 9.9.3、模块及 Minecraft 缓存。首次卡在 Loom 配置，补入 fabric-loom 缓存重试后六项均在解析 modImplementation 时无法从 maven.fabricmc.net 获取 fabric-api-deprecated 0.138.4+1.21.10 的 POM，报 Permission denied: getsockopt。源码中桥梁、调度器、命令服务分别找到 46、4、12 个测试入口。Gradle 未进入测试任务，JUnit 实际执行数为零。没有构建或服务端通过证据。

## 离线验证

Java 21 javac 定向编译变更生产源码和独立检查，使用本地编译类、映射版 Minecraft 1.21.10、Fabric Loader 0.18.4 及缓存依赖，退出 0。下表由独立 main 执行，未执行 JUnit 包装类。SafetyChecks 使用真实 ApplicationContext、CommandService 和 BlockPlacementScheduler，世界写入、身份与断线条件由测试夹具提供。

| 编号 | 离线结果 |
| --- | --- |
| B121、B122 | 45 格中已有 1 格时仅改动并撤销 44 格。全部相符时发送 0、历史 0 |
| B123 | 全局取消后等待迟到回读，确认 40、未发 5，恢复全部 40 格。旧入口仍同步取消 |
| B124 | 超时保持 39 已确认、1 待确认、0 失败，迟到位置不被自动撤销 |
| B125 | 等待期间索引不变、拒绝重复操作，完成后移动。清空历史使旧回调失效 |
| B126、B127 | 撤销和重做各模拟 1 个失败，游标保留，重试仅补 1 格。额外模拟超时撤销，拒绝重复发送，迟到后仅补未发的 5 格 |
| B128、B129 | 更换项目后旧回调不入新历史，其他事务回滚不带走桥梁，另测同步事务撤销与重做 |
| B130、B131 | 隐藏后完成 45 格，释放时停止回放。断线保留 40 个待确认、5 个未执行 |
| B132 | RegistryIsolationChecks 使用 Fabric PackageAccessFixer 在独立加载器运行真实注册表断言，退出 0。已接入 JUnit 入口 |

SafetyChecks、SlabChecks、PipelineChecks、BridgeChecks、BuiltinChecks、HardeningChecks、ClosureChecks 均退出 0。超时用例中的 Replay rejected / unconfirmed 为预期拒绝。上述结果不能替代完整构建。

## 尚未执行的人工验收

1. 在备份世界分别进行全新建造、重复建造、预置同材质和不同轴向原木，验证真实历史面板、取消、撤销和重做。
2. 在批次之间隐藏预览、停用、切换项目和维度，检查其他插件 Ghost、任务与历史不受误操作。
3. 分别在单机及远程服务器模拟高延迟、断线、区块卸载、权限变更与其他玩家改动，核对日志和待确认数量。
4. 检查双语布局、历史冲突提示、旧插件并发行为。补跑完整 Gradle 和对应提交 CI。保持 Phase 0 遗留真机项开放，停止于 Phase 1.1.1。
