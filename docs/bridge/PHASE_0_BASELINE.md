# Bridge Designer · Phase 0 基线

2026-12-12，HEAD 9efcdd5d8c4ef008b24aa93af76966395a40ea5c。实际 origin 为 Theopote/masterplanner。移动目录后 Git 报目录所有者不同，检查使用单次 -c safe.directory=C:/Users/ZIA/Desktop/1129dp/plot，未修改全局配置。初始 git status --short 已有 Plot_UI_优化建议.md 和 seam-test-out.txt 两项删除，原样保留。

依据上级目录的 Plot_Bridge_Designer_Architecture_v1.0.md 和 Plot_Bridge_Designer_Phase_0_Master_Prompt.md，结合 README、CONTRIBUTING、build.gradle、gradle.properties。Java 21、MC 1.21.10、Yarn build.3、Fabric Loader 0.18.4、ImGui 1.86.12、JUnit Jupiter 5.11.4。未改版本。默认 Java 路径指向 JRE 8，改用本机 Minecraft runtime-delta 的 Microsoft OpenJDK 21.0.13.1，仅在子进程设置环境。

## 宿主接口核对

以下 Java 路径相对 src/main/java/com/plot。

|位置|行为与取舍|
|---|---|
|core/plugin/PluginManager、plugin/Plugin|registerBuiltinPlugins → installPlugin(plugin,false)，PluginContextFactory.create 注入，initialize 后首次激活才 enable。依赖 Plugin 的启停保护。停用扩展保留已启用会话，禁用时解绑。|
|ui/panel/extension/ExtensionPanel、ui/component/ExtensionPanelIcons|renderPluginIcons 遍历 getPlugins()，注册表为 ConcurrentHashMap，注册顺序不保证等于展示顺序。复用 DEFAULT 图标。|
|plugin/PowerLinePlugin、plugin/powerline/ui/PowerLineUIManager|借鉴 ctx().events()、getDataFolder 和 PluginTabScrollUi。未复制电力线路默认文件、CanvasOverlayRegistry、拾取会话或渲染器。|
|core/model/Project、ProjectSession|loadFromFile 应用项目后发布 ProjectLoadedEvent。saveToFile 保留 ID，写成功并更新 current 后同步发布 ProjectSavedEvent。默认会话也可能保存到 plot/projects/default.json。不能只按名字或 ID 区分另存路径。|
|api/world/ICoordinateService、IBlockProjectionService|canvasToMinecraftWorld、projectedDistance、captureProjection 可供以后接入。共享 pick 包是选择合并与会话快照，未直接提供带世界上下文的两端点输入。当前仅手填世界 XZ。|
|api/world/IGhostBlockService、GhostBlockOwners、infrastructure/event/block/GhostBlockManager|后续按 owner 调用 replaceGhostBlocks、clearGhostBlocks。本阶段未注册 owner 或 overlay。|
|IBlockPlacementService、infrastructure/event/block/BlockPlacementScheduler、core/command/commands/GenerateRoadCommand|已有 enqueue、进度和就绪检查，另有 ctx().commands()。后续需适配状态、历史快照和任务归属，不能调用全局 cancelAll。BlockWrite 依赖 BlockPos 且无完整计划身份，不在纯模型内使用。|

## 构建基线

gradlew.bat tasks --all 和 gradlew.bat compileJava test 均在下载 gradle-9.9.3-bin.zip 时退出 1，java.net.UnknownHostException: services.gradle.org。未进入项目配置或编译，无法得出原回归套件是否通过。无可用全局 Gradle 分发缓存。基线启动检查在插件接入前完成，首次模型文件已写入，未取得纯净 HEAD 的编译结果。仓库已有 build 目录和测试报告不作为本轮通过证据。服务端 smoke 有单独的 EULA 准备任务，本轮未启动。
