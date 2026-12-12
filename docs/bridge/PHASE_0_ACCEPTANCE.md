# Phase 0 验收 · BLOCKED

2026-12-12，提交基线 9efcdd5d8c4ef008b24aa93af76966395a40ea5c。离线检查通过，缺少完整构建和真机证据。未产生新模组 JAR。

|编号|判定|证据和边界|
|---|---|---|
|F00|PASS（离线）|PluginManager 第 71–76 行六次 false 注册。BuiltinChecks 实际构造六个入口并初始化，ID 唯一、图标非空、均为 INITIALIZED 且未启用。未启动 Fabric 管理器。|
|F01|PASS（离线）|真实 EventBus 上三轮重复 start、加载、保存、关闭和关闭后发布，回调各一次且无残留。客户端启停待验。|
|F02|PASS|BridgeChecks.design 验证未设路径、非有限值、重合端点、未知空间、无效尺寸、材质及跨数。|
|F03|PASS|3-4-5 正反向长度、单带宽、版本、复制与不可变快照。|
|F04|PASS|同名模板冲突、缺参数、错误结构与缺角色，模板保留 ID、名称、路径、Y。|
|F05|PASS|sessions、protection 在临时目录检查完整设计及草稿往返、首次失败后重试、A/B 路径和不同 ID、已有目标冲突、损坏与未来版本和外部改写保护。|
|F06|PASS|writes 检查列表防御、排序、位置重复、状态属性与坐标对摘要的影响。|
|F07|PASS|identity 逐个改变 11 项身份、job、空计划及阻断诊断。|
|F08|PASS（代码边界）|新增生产入口没有放置、ghost 或计划构造调用。五个旧插件源码无修改。|
|F09|NOT RUN（真机）|两份 JSON 解析成功且桥梁键集合一致，各 45 项。未实际切换语言和四标签。|
|F10|BLOCKED|Wrapper 在下载 Gradle 发行包阶段退出。全量回归、客户端及服务端未运行。|

## 命令与结果

|命令|退出码|结果|
|---|---|---|
|gradlew.bat tasks --all|1|UnknownHostException: services.gradle.org|
|gradlew.bat compileJava test|1|基线同一下载错误|
|gradlew.bat compileJava|1|同上|
|gradlew.bat test --tests com.plot.plugin.bridge.*|1|同上|
|gradlew.bat test|1|同上|
|gradlew.bat build|1|同上|
|javac -proc:none -encoding UTF-8 -cp $cp -d $out （PluginManager、BridgeDesignerPlugin、bridge/*.java）|0|仅编译变更生产源码|
|javac 同参数分别编译 BridgeChecks.java 和 BuiltinChecks.java|0、0|未通过 JUnit 启动|
|java -cp $cp com.plot.plugin.bridge.BridgeChecks|0|5 组通过，0 失败，0 跳过|
|java -cp $cp com.plot.plugin.bridge.BuiltinChecks|0|六入口和三轮订阅通过，0 失败，0 跳过|
|gradlew.bat runServerSmoke、runClient|NOT RUN|未启动|

离线命令的 $out 为临时目录，$cp 包含该目录、已有 build/classes/java/main、build/processIncludeJars/*、Loom 缓存的 1.21.10 Yarn merged、Fabric Loader 0.18.4、Gson 2.11.0 和 slf4j-api 2.0.17。入口检查另加 1.21.10 版本清单的本地库和 build/loom-cache/remapped_working/*。离线入口首次探测缺 FabricBlockView，加上已有 remapped_working 后重跑通过。未读取旧报告作为新结果。JUnit 5.11.4 入口 BridgeFoundationTest 未执行，Gradle 通过、失败、跳过数均无本轮报告。

## 真机核验清单

- [ ] 恢复 Gradle 9.9.3 下载或本机缓存后重跑上表构建测试，在已获许可的环境运行服务端 smoke。
- [ ] runClient 打开扩展，确认原五插件可用、桥梁设计器可按需打开，切换中英文及四个标签。
- [ ] 创建草稿，输入 (0,0) 和 (30,40)，应用后显示 50 格。改 Y 和跨数并应用平板模板，确认 Y 不动。检查重合端点和非法尺寸报错。
- [ ] 保存、重开、切换 A/B、复制及确认删除，反复启停并核对无重复回调、无串档。
- [ ] 检查生成标签仅有说明和摘要，世界无改动，其他扩展预览正常。
