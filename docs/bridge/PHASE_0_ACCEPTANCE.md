# Bridge Designer · Phase 0.1 独立验收记录

**BLOCKED** · 2026-12-12。工作基线 a3f2cd23b636fe1099f5e4c5e6b8bb6c6606d90d。完整 Gradle、服务端和真机证据不足。未产生新 JAR。

## F00–F10

|编号|判定|证据与限制|
|---|---|---|
|F00|PASS（离线）|注册入口未改。BuiltinChecks 构造六个入口并初始化，ID 唯一、有图标且均未启用。未在 Fabric UI 中点击。|
|F01|PASS（离线）|真实 EventBus 三轮启停与发布，HardeningChecks.lifecycle 在发布中重启订阅，旧轮不再生效。协调器覆盖 detach 和重建，真机启停待验。|
|F02|PASS（离线）|原设计校验及新增跨度、尺寸、估算体积、名称字节上限。未设路径允许保存，缺路径诊断阻断计划。|
|F03|PASS（离线）|3-4-5 两向长度、单带宽、版本、复制与不可变快照。|
|F04|PASS（离线）|模板重复、错误参数、材质和结构校验，应用后保留路径、ID、标高与名称。|
|F05|PASS（离线）|草稿切换、禁用期间首次保存恢复、同路径不同 UUID、规范化路径、迁移重试、目标冲突、损坏、未来版本、重复字段、外改和备份。|
|F06|PASS（离线）|位置去重、列表隔离、顺序和属性规范化，属性值或位置变化影响摘要。|
|F07|PASS（离线）|逐项更换 11 项身份、job、空计划及诊断。未验证材质默认拒绝。|
|F08|PASS（范围检查）|没有放置调用或生产预览，原五插件源码及道路算法未改。共享事件改动需完整回归。|
|F09|NOT RUN（真机）|JSON 解析成功，两种语言各 47 个有效键且集合相同。独立图标已检查，未运行游戏内四标签交互。|
|F10|BLOCKED|以下五条命令均在 Wrapper 下载阶段退出。未获得完整构建、测试或服务端启动结果。|

## 构建与复核

Windows，当前仓库根目录，子进程使用 Minecraft runtime-delta 的 Java 21 与临时 GRADLE_USER_HOME，不修改系统设置，不动用户正在下载的包。

|实际命令|退出码|结论|
|---|---:|---|
|gradlew.bat compileJava|1|未进入 Java 编译|
|gradlew.bat test --tests "com.plot.plugin.bridge.*"|1|JUnit 未启动|
|gradlew.bat test|1|全量测试未启动|
|gradlew.bat build|1|无新构建产物|
|gradlew.bat runServerSmoke|1|服务端未启动|

两轮均在获取 https://services.gradle.org/distributions/gradle-9.9.3-bin.zip 时出现 java.net.SocketException: Permission denied: getsockopt。用户 .gradle/wrapper/dists 只有锁和未完成的 .zip.part，未发现完整发行包或全局依赖缓存。现有项目 Loom 缓存不能替代发行包。没有本次 Gradle 测试通过、失败、跳过数量，不引用旧报告。

离线使用 javac -proc:none -encoding UTF-8 -cp $cp -d $out 编译桥梁生产源码、Plugin 入口、ExtensionPanelIcons、Project*Event、AtomicFileWriter、BackupManager 和 *Checks.java，最终退出 0。$out 为临时目录，$cp 含该目录、build/classes/java/main、build/processIncludeJars/*、Loom 的 Minecraft 1.21.10 Yarn merged、build/loom-cache/remapped_working/*、Fabric Loader 0.18.4、Gson 2.11.0、SLF4J 2.0.17 与本机 1.21.10 版本清单依赖。此检查依赖已有宿主类，不涵盖干净构建和 JUnit 入口。

|实际命令|退出码|结果|
|---|---:|---|
|java -cp $cp com.plot.plugin.bridge.BridgeChecks|0|原有 5 组通过|
|java -cp $cp com.plot.plugin.bridge.BuiltinChecks|0|6 个入口及 3 轮订阅通过|
|java -cp $cp com.plot.plugin.bridge.HardeningChecks|0|新增 5 组通过|

首次写入故障测试发现宿主清理占位 .tmp 空目录导致 NoSuchFileException。添加写前占用检查，并加强断言要求占位物保留。修复期间一次临时变量重名引起编译错误，改名后以上离线检查全部重跑通过。

## GitHub Actions

本地 origin/master 与 HEAD 相同。附件《构思桥梁设计插件》在 a3f2cd2 检查时记录 CI 运行中。复核 [Actions](https://github.com/Theopote/Plot_Mod/actions) 和 [指定提交的运行记录](https://api.github.com/repos/Theopote/Plot_Mod/actions/runs?head_sha=a3f2cd23b636fe1099f5e4c5e6b8bb6c6606d90d) 未取得实时结果，直接请求超时，搜索无匹配证据。本地 .github/workflows/ci.yml 仅表示工作流配置，历史 failed-9a13730.log 属于其他提交。最新结论未知。本轮未提交或推送，基线 CI 不能证明本地改动通过。

## 尚需独立真机验收

- [ ] 恢复发行包及依赖访问后重跑五条命令，留存 JUnit XML、构建产物、服务端日志和对应提交 CI。
- [ ] Minecraft 客户端检查桥梁图标、四标签及中英文，切换桥梁不重置标签，长中文名无截断，未应用输入有提示。
- [ ] 新建未保存 A/B，交替编辑，禁用后首次保存再启用，退出世界再进入，核对 UUID 和草稿归属。
- [ ] 使用测试副本制造目标冲突、临时文件占用及损坏。核对原件和来源，排除障碍后重试并重新打开，确认保存成功。
- [ ] 反复启停，检查五个现有插件项目加载保存无回归，生成标签没有生产预览或世界变化。
