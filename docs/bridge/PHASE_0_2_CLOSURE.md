# Bridge Designer · Phase 0.2 收尾记录

2026-12-12。起始 HEAD 和本地 origin/master 均为 7823fc3c05675a17bd2cbaf0d7e626820164590a，与审查基线一致。初始工作区干净。以下结果针对该基线上的本地改动。未提交、未推送。

**总体 BLOCKED。** BH-01 至 BH-04 离线通过。完整 Gradle 和真机测试未完成，另有独立复现的道路回归。没有进入 Phase 1。

## A–D · 来源、重载与恢复

1. 宿主 Project.saveToFile 在 captureFromAppState 后直接更换目标路径，原 ProjectSavedEvent 只包含 ID 和目标路径。禁用插件已经退订，单靠事件无法恢复。现在只在原子保存成功后向新 Project 附加 transient savedFromPath，记录直接前一条正式路径，同路径再次保存保留该线索。该值不进入快照，不信任磁盘提供的来源信息。
2. ENABLE 在目标桥梁文件缺失时才能利用这条线索。SAVE 使用宿主真实来源并检查身份，不会仅凭相同 UUID 把两个正式项目合并。已有目标不被静默覆盖。草稿保持按 ID 恢复。项目重新载入、应用重启或连续多次另存为后可能没有可用的直接来源，此时不推测迁移链。
3. 显式恢复的操作为打开目标项目，在桥梁设计器展开“从原项目恢复桥梁”，填入原 Plot 项目文件的完整路径并点击“从此路径导入桥梁”。仅在目标桥梁文件不存在时显示。使用目标 ID 和用户指定的路径定位原桥梁数据，并校验来源和目标。已有目标文件即使为空也不会被导入覆盖。源文件查找使用原路径，不读取外部 Plot 文件中的不可信路径。
4. CONTEXT 仅用于常规上下文检查，相同身份复用会话。用户 LOAD 即使路径相同也重新读盘。损坏时不展示旧设计，修复或恢复备份后可重新加载。若该目标仍有未完成迁移，则先验证原快照和目标，不能把重载当作放弃迁移。
5. RETRY 保留来源快照并执行 verifyUnchanged。改动、删除或损坏导致阻断，不能用旧内容写入。用户可选择“使用来源的最新版本迁移”以重新读取并再次执行冲突保护，或“取消迁移并打开目标”以释放该待办、读取目标本身。取消不删除来源、目标或备份。取消记录和待办关系仅在当前插件实例内保留，重启后需重新核对来源。若目标已有不同内容，使用最新来源也不覆盖它。
6. 成功提交或同路径校验恢复后清除过期错误。重试校验成功不会将未应用的输入当成已提交。普通插件切换保留 BridgePanel 和输入，仅取消删除确认。同一项目主动重载、切换项目、另存为导致会话替换及禁用会丢弃尚未应用的输入。编辑时有预告，清除后显示可确认的提示。已应用的设计走原有持久化流程。同步文件 IO、无跨进程锁、路径规范化不解析文件系统别名等限制延续 0.1。

## E · 离线验证

|用例|验证点|结果|
|---|---|---|
|BH-01|禁用后没有来源证据时不推断，提供来源后恢复，同 ID 不同目标独立，跨 ID 拒绝，手动导入、损坏来源修复|通过|
|BH-02|普通上下文保留会话，主动重载读外改，损坏文件阻断，恢复 .bak 后重读|通过|
|BH-03|故障后重新打开并修改来源，原重试失效，显式刷新、目标冲突、取消及重载|通过|
|BH-04|直接写失败、同路径校验失败、修复后重试、直接重新提交成功，检查错误与落盘结果|通过|

额外使用临时 Java 入口调用真实 ApplicationContext、Project.saveToFile、BridgeCoordinator 和 Project.deserialize。保存 A、提交设计、detach、另存 B、再保存 B、重新 ENABLE，验证读取正确设计，反序列化的 B 不包含 savedFromPath。退出码 0。这项检查未启动 Minecraft 客户端。原 11 个 JUnit 入口与断言保留，新增 4 项，15 项均待 JUnit 引擎正式运行。

## F · 道路 CI 独立诊断（未修改道路文件）

测试为 Phase2642B1TerrainSnapshotFoundationsTest.sparseCorridorPlanIsStrictlySparserThanWholeNetworkAabb，第 581 行。使用临时 Probe 提取当前测试方法的构造、规划与断言表达式，打印数据后用等价的本地断言抛出 AssertionError。重编当前 RoadTerrainCapturePlan、RoadSystemConfig、RoadVolumeTerrainSnapshot、RoadConstructionHeuristics、RoadNetwork 和 IdentityCoordinateService。对照组仅将规划器换成 7cc0a787712e6dd7efe94e8335eb5040f46fa7c0 版本，其他类和参数保持一致。当前退出 1，对照退出 0。未执行完整道路 JUnit 类。

两次均为 (0,0) → (200,0) → (200,200)，三个节点 Y=64，恒等坐标，默认预算、无列快照，世界 [-64,320)，路宽 3，最大放坡延伸 32，隧道阈值 4。XZ 两轴均为 [-42,242]，全局 285×285=81,225 列，水平计划 38,383 列。两次预算均 WITHIN_SOFT。

|指标|当前|旧规划器对照|
|---|---:|---:|
|plannedVoxelCount|1,880,767|1,299,789|
|wholeNetworkAabbVoxels|31,190,400|31,190,400|
|uniqueSectionCount|780|585|
|estimatedBytes|6,539,776|4,904,896|
|wholeNetworkAabbEstimatedBytes|65,194,240|65,194,240|
|稀疏计划字节 / AABB 字节|10.031217%|7.523511%|
|AABB 字节 / 稀疏计划字节|9.969 倍|13.292 倍|
|Y 闭区间分布|38,383 列均为 50–98|16,575 列为 58–92，21,808 列为 58–90|

定位到 af6e4a1adc054b23c46bc143943a501d20bb72c1 对 chordSlack 的改动。两端等高时原值 0，新值取最少 8；上限从 16 提到 20，本例未触发上限。桥面下方余量由 6 到 14，上方由 26 到 34。Y 从覆盖区段 3–5 扩大到 3–6，水平区段 195 个不变，多计 195 个三维区段。估算仍为 256 + 区段数 × 8,384。阈值为 6,519,424 字节，当前高 20,352 字节。实际体素比例约 6.03%，不能代替按整区段估算的字节比例。

**结论**：垂直包络扩大触发整区段分配跃迁。未发现水平稀疏规划退化或估算公式变化。新余量可能保护平滑纵断面或立交，单凭此对照无法断定其可安全移除，也不能据此豁免 10 倍要求。建议独立任务验证平直普通路段是否可安全采用更精确的包络，同时检查立交、隧道、坡度和真实查询覆盖；若需改生产代码应独立提交。本轮无道路改动，原断言保留。

## G · 改动清单与验收

|文件（相对仓库根）|内容|
|---|---|
|src/main/java/com/plot/core/model/Project.java|保存成功后的短期来源线索|
|src/main/java/com/plot/plugin/BridgeDesignerPlugin.java|按事件原因打开、面板生命周期、重试和恢复操作|
|src/main/java/com/plot/plugin/bridge/BridgeCoordinator.java|开启原因、来源验证、失效与取消、显式导入|
|src/main/java/com/plot/plugin/bridge/BridgeSession.java|来源校验、同路径恢复及错误清除|
|src/main/java/com/plot/plugin/bridge/BridgePanel.java|编辑状态与过期保存提示|
|src/main/resources/assets/plot/lang/en_us.json、zh_cn.json|各 58 个桥梁键，集合一致|
|src/test/java/com/plot/plugin/bridge/BridgeFoundationTest.java、HardeningChecks.java、ClosureChecks.java|4 个新增入口、原用例改用打开原因、新回归实现|
|docs/bridge/PHASE_0_2_CLOSURE.md、PHASE_0_ACCEPTANCE.md|本次诊断与最终验收|

[验收记录](PHASE_0_ACCEPTANCE.md) 列出五条命令和退出码、CI 证据边界及真机清单。F00–F08 仅离线或代码范围检查通过，F09 真机未运行，F10 阻塞。未改 BridgeProject、BridgePlacementPlan、现有图标或道路算法。
