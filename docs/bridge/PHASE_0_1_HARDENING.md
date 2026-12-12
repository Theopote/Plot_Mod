# Phase 0.1 · 基础加固交付

2026-12-12，HEAD 与审查基线均为 a3f2cd23b636fe1099f5e4c5e6b8bb6c6606d90d，起始 git status --short 为空。仓库 origin 为 Theopote/Plot_Mod。保留七个既有生产类，只新增一个会话协调类。没有进入 Phase 1。

**结论为 BLOCKED。** 改动源码离线编译成功，原有 5 组、加固 5 组、六插件初始化和三轮订阅通过。完整构建、JUnit、服务端和客户端证据缺失。详细复现条件和 F00–F10 表见 [验收记录](PHASE_0_ACCEPTANCE.md)，字段、保存位置及生命周期见 [实施说明](PHASE_0_IMPLEMENTATION.md)。

## 修复与风险

|任务|文件与改变|剩余边界|
|---|---|---|
|A|BridgeDesignerPlugin、BridgeCoordinator、BridgeSession、BridgeStore 让已提交草稿独立落盘并按宿主 ID 恢复。禁用期间首次保存后可重新关联。|宿主没有未保存项目统一拦截。新 UUID 不会自动关联旧草稿，未点应用的输入不会持久化。|
|B|BridgeCoordinator 按目标身份保留迁移来源。BridgeSession.savedAs 先检查来源和目标冲突，再写入确认、清理临时文件、切换。区分 LOAD_FAILED、SAVE_FAILED、MIGRATION_FAILED。|冲突不强制覆盖。重启进程丢失正式另存为的内存重试关系，原项目文件仍在。|
|C|ProjectEvent 公开项目 ID。ProjectLoadedEvent 修复路径误作 ID，ProjectSavedEvent 补 FILE_SAVED。BridgeProjectEvents 传递类型、ID、路径。BridgeDesignerPlugin 过滤非当前事件和旧启用轮次。|两参数加载事件首参按宿主实际调用解释为项目 ID，原来源名统一为 ProjectManager。旧单参数事件没有身份，桥梁端不据此迁移。须回归其他事件消费者。|
|D|BridgeStore 复用 AtomicFileWriter 和 BackupManager。增加重复字段、临时文件占用、写前外改和写后确认。|同步 IO，无跨进程互斥；.tmp 需人工核对，.bak 为上一版本，不自动覆盖恢复。|
|E|BridgeProject 加入有限预算和字节长度校验。BridgePlacementPlan 规范状态属性，未明确验证的计划默认不可用。|预算为本轮选择的防护值，超限历史文件不会被覆盖。环境限制和材质注册表仍由未来运行时验证。|
|F|ExtensionPanelIcons、BridgePanel、双语资源和独立 PNG。标签 ID 固定，复制长名称时使用短副本名。|真实字体、布局和语言切换未实测。|

## 回归入口

- BridgeChecks 保留原断言，正向样例显式声明材质已验证。BuiltinChecks 保留重复订阅和关闭断言，增加项目 ID 检查。
- HardeningChecks.recovery 覆盖草稿切换、重新创建协调器、禁用期间首次保存、规范路径与同路径不同 UUID。
- transactions 覆盖两种迁移故障、目标冲突、重试仍需执行迁移、来源保留、成功后 A/B 隔离。
- storage 覆盖外部修改、同路径保存、加载失败、重复字段、修复后重试和 .bak。
- lifecycle 在同一次真实事件发布过程中替换订阅，验证旧快照失效。contracts 覆盖极端参数、UTF-8、材质阻断、属性排序及未知 ID 保留。
- BridgeFoundationTest 连接上述 JUnit 5 测试。离线直接执行三个 Checks 入口返回 0，未运行 JUnit 引擎。

## 构建及最终状态

gradlew.bat compileJava、gradlew.bat test --tests "com.plot.plugin.bridge.*"、gradlew.bat test、gradlew.bat build、gradlew.bat runServerSmoke 均退出 1，下载 Gradle 9.9.3 时网络权限被拒绝。GitHub Actions 最新结果无法核实，附件只记录基线运行中。F00–F08 的离线或范围检查通过，F09 真机 NOT RUN，F10 BLOCKED。游戏内启停、项目恢复、图标和双语交互、原五插件及世界无改动检查仍待独立验收。

## 本轮实际文件清单

- docs/bridge/PHASE_0_ACCEPTANCE.md
- docs/bridge/PHASE_0_IMPLEMENTATION.md
- src/main/java/com/plot/infrastructure/event/project/ProjectEvent.java
- src/main/java/com/plot/infrastructure/event/project/ProjectLoadedEvent.java
- src/main/java/com/plot/infrastructure/event/project/ProjectSavedEvent.java
- src/main/java/com/plot/plugin/BridgeDesignerPlugin.java
- src/main/java/com/plot/plugin/bridge/BridgePanel.java
- src/main/java/com/plot/plugin/bridge/BridgePlacementPlan.java
- src/main/java/com/plot/plugin/bridge/BridgeProject.java
- src/main/java/com/plot/plugin/bridge/BridgeProjectEvents.java
- src/main/java/com/plot/plugin/bridge/BridgeSession.java
- src/main/java/com/plot/plugin/bridge/BridgeStore.java
- src/main/java/com/plot/ui/component/ExtensionPanelIcons.java
- src/main/resources/assets/plot/lang/en_us.json
- src/main/resources/assets/plot/lang/zh_cn.json
- src/test/java/com/plot/plugin/bridge/BridgeChecks.java
- src/test/java/com/plot/plugin/bridge/BridgeFoundationTest.java
- src/test/java/com/plot/plugin/bridge/BuiltinChecks.java
- docs/bridge/PHASE_0_1_HARDENING.md
- src/main/java/com/plot/plugin/bridge/BridgeCoordinator.java
- src/main/resources/assets/plot/textures/gui/extensionpanel/bridge.png
- src/test/java/com/plot/plugin/bridge/HardeningChecks.java
