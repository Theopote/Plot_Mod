# Bridge Designer · Phase 0.2 最终验收记录

**BLOCKED，等待独立验收。** 2026-12-12。HEAD 与本地 origin/master 为 7823fc3c05675a17bd2cbaf0d7e626820164590a。工作区包含本轮未提交变更。历史记录见 [0.1 加固报告](PHASE_0_1_HARDENING.md)，本次实现和道路数据见 [0.2 收尾报告](PHASE_0_2_CLOSURE.md)。未进入 Phase 1。

## F00–F10 最终判定

|编号|状态|实际证据与未覆盖项|
|---|---|---|
|F00|PASS（离线）|BuiltinChecks 初始化 6 个插件，ID 唯一、有图标、保持未启用。客户端点击待验。|
|F01|PASS（离线）|三轮事件订阅和旧回调失效，协调器启用、断开、项目切换、真实宿主保存探针。完整插件生命周期仍需真机验证。|
|F02|PASS（离线）|草稿、非有限量、重合端点、未知坐标、尺寸、估算预算、名称字节上限。|
|F03|PASS（离线）|长度和单带宽派生、版本、复制隔离、不可变快照。|
|F04|PASS（离线）|预设约束、应用后保留桥梁身份、名称、路径及标高。|
|F05|PASS（离线）|原持久化保护及 BH-01 至 BH-04：正式另存恢复、同项目重读、来源过期、目标保护、取消及错误清除。|
|F06|PASS（离线）|写入快照、重复位置拒绝、属性规范化与摘要确定性。|
|F07|PASS（离线）|身份、job、空计划、缺路径及未验证材质判定。|
|F08|PASS（代码范围）|无生成或放置入口。道路源码、测试和原断言无修改，未创建建造功能。|
|F09|NOT RUN（真机）|中英文 JSON 可解析，桥梁键各 58 项且一致。标签稳定、编辑提示、独立图标尚未实机操作。|
|F10|BLOCKED|Wrapper 获取发行包失败。道路第 581 行在独立探针中复现失败。完整 JUnit、构建和服务端均未执行到任务阶段。|

## 实际运行

在 Windows 仓库根目录使用 Minecraft runtime-delta 的 Java 21 和隔离的临时 GRADLE_USER_HOME，未触碰用户目录下的未完成下载。两轮命令结果一致。

|命令|退出码|结果|
|---|---:|---|
|gradlew.bat test --tests "com.plot.plugin.bridge.*"|1|下载阶段阻塞|
|gradlew.bat test --tests "com.plot.plugin.road.Phase2642B1TerrainSnapshotFoundationsTest"|1|下载阶段阻塞|
|gradlew.bat test|1|下载阶段阻塞|
|gradlew.bat build|1|下载阶段阻塞|
|gradlew.bat runServerSmoke|1|下载阶段阻塞，服务端未启动|

Wrapper 请求 https://services.gradle.org/distributions/gradle-9.9.3-bin.zip 时均出现 java.net.SocketException: Permission denied: getsockopt。检查用户 .gradle/wrapper/dists 仅见未完成 .zip.part 和锁，未发现可用的完整发行包或全局依赖缓存。没有本轮 JUnit XML、通过/失败/跳过统计或新 JAR。现有 11 个入口保留，加 4 个，共 15 个，未以离线结果替代 JUnit。

## 离线补充证据

javac -proc:none -encoding UTF-8 -cp $cp -d $out 编译当前桥梁生产源码、BridgeDesignerPlugin、Project、ExtensionPanelIcons、Project*Event、AtomicFileWriter、BackupManager 和 *Checks.java，退出 0。依赖临时输出、build/classes/java/main、build/processIncludeJars/*、Loom 1.21.10 merged、build/loom-cache/remapped_working/*、Fabric Loader 0.18.4、Gson 2.11.0、SLF4J 2.0.17 及本地 Minecraft 1.21.10 清单依赖。部分宿主类复用已有产物，不能证明从空目录完整构建成功。

|命令或临时探针|退出码|结果|
|---|---:|---|
|java -cp $cp com.plot.plugin.bridge.BridgeChecks|0|原 5 组通过|
|java -cp $cp com.plot.plugin.bridge.BuiltinChecks|0|六入口及三轮订阅通过|
|java -cp $cp com.plot.plugin.bridge.HardeningChecks|0|原 5 组加固通过|
|java -cp $cp com.plot.plugin.bridge.ClosureChecks|0|BH-01 至 BH-04 通过|
|HostTest 临时入口|0|真实 Project.saveToFile 保存 A、断开、另存 B、重复保存、重新关联及反序列化检查|
|Probe 当前道路规划器|1|同一测试构造下 6,539,776 / 65,194,240 = 10.031217%，原 10 倍条件不成立|
|Probe 仅换旧规划器|0|4,904,896 / 65,194,240 = 7.523511%，仅用于归因|

道路 Probe 提取原测试中的构造和断言表达式，以独立 Java 比较器执行。原测试文件未改。对照定位为等高边 chordSlack 从 0 到 8，Y 包络扩大，三维区段 585 增至 780。原 10 倍要求保留，修复另立任务。

## GitHub Actions

已尝试读取[指定运行 48966222719](https://github.com/Theopote/Plot_Mod/actions/runs/48966222719)、[基线提交检查页](https://github.com/Theopote/Plot_Mod/commit/7823fc3c05675a17bd2cbaf0d7e626820164590a/checks)和按 SHA 查询的 API。页面不可访问，直接请求 API 超时，搜索无匹配记录。未能独立核实运行的 head_sha、状态和最终结论。用户提供的历史失败线索与本地道路复现分开记录。本轮未提交或推送，无法用基线 CI 为当前工作区背书。

## 独立验收待办

- [ ] 恢复 Gradle 9.9.3 和依赖访问后重跑五条命令，保存 JUnit XML、打包产物、服务端日志，核对提交 SHA 与 CI 结论。
- [ ] 启动 Minecraft 客户端检查原五个插件及桥梁图标，中英文、四标签和长桥名。普通切换扩展应保留输入，主动重载、换项目和禁用应明确提示丢弃。
- [ ] 在测试副本中验证禁用期间 A 另存 B、再次保存、启用、重启后手动导入。验证目标已存在时不覆盖，A/B 独立。
- [ ] 外部替换同项目文件并重载，测试损坏文件、恢复 .bak、修改待迁移来源、选择最新版本、取消和重试。确认恢复成功后错误提示消失。
- [ ] 核对临时项目首次保存、退出世界和重复启停，无重复事件，无真实世界写入。
- [ ] 独立调查并处理道路 CI 回归，未经证据不得放松 10 倍条件。
