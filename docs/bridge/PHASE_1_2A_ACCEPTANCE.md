# Phase 1.2A 验收记录

2026-12-14。实现和独立检查完成。完整 Gradle、对应 CI 和客户端仍待验收，整体未标记 PASS。

## Windows Wrapper

使用 Java 21、仓库 Wrapper、隔离的 Gradle 用户目录及本机已有的 Wrapper、modules-2 和 Loom 缓存。最终源码复跑结果如下。

| 命令 | 退出码 | 结果 |
|---|---:|---|
| `.\gradlew.bat compileJava` | 1 | 依赖解析阻断 |
| `.\gradlew.bat test --tests "com.plot.plugin.bridge.*"` | 1 | JUnit 未启动 |
| `.\gradlew.bat test` | 1 | JUnit 未启动 |
| `.\gradlew.bat build` | 1 | 未完成打包 |
| `.\gradlew.bat runServerSmoke` | 1 | 服务端未启动 |

五项均无法解析 `net.fabricmc.fabric-api:fabric-api-deprecated:0.138.4+1.21.10`，网络错误为 `Permission denied: getsockopt`。本机模块缓存未找到该依赖。

[基线 GitHub Actions](https://github.com/Theopote/Plot_Mod/actions/runs/49232979287) 对应 9f790ad。根据用户提供的验收记录，Ubuntu、Windows、Road、Building、dedicated-server smoke 五项通过。本次未能独立读取该运行。当前工作区改动尚无对应 CI 证据。

## 可复核的独立检查

本机 Java 21 javac 对桥梁生产源码、相关宿主源码和 *Checks.java 编译退出 0，使用已有映射 Minecraft、Fabric、宿主编译输出及游戏库。共 84 个桥梁 JUnit 入口（保留 64，新增 20），本次 Gradle 执行 0 个。独立 main 入口结果与完整 JUnit 验收分开记录。

| 独立检查 | 实测结果 |
|---|---|
| GirderChecks G201–G203 | 旧平板桥 140 个位置与状态、手写 v1 文件只读加载及三桥型保存重读、角色及切换属性通过 |
| G204–G208 | X 轴长 10 格，实心 500、空心 400、双梁 380。逐层校验开口、空腔、无空气写入、翼缘与腹板 |
| G209–G213 | X、Z、30°、45°、60°、73.6°、145° 截面层面连通，反向摘要、负小数、奇偶偏移和层间接触通过 |
| G214–G218 | 非法尺寸、净距、合并 8400 写入访问现场前拒绝、最低 Y、无效主梁材质、重复位置检查通过 |
| G219–G220 | 修改梁高使旧预览失效。三种预设逐位置逐状态核对正式计划、隔离 Ghost 和真实调度器模拟世界，撤销恢复空气，重做恢复快照 |
| RegistryIsolationChecks | 真实 Minecraft 注册表隔离检查退出 0，包含 gray_concrete 及原有危险材质拒绝用例 |
| RegressionChecks、HistoryChecks、SlabChecks、PipelineChecks、BridgeChecks、BuiltinChecks、HardeningChecks、ClosureChecks、SafetyChecks | 各独立入口均退出 0 |

GirderChecks 逐项输出 G201 至 G220 passed，退出 0。G220 使用模拟写入器和直接命令回放。公共异步历史另由既有回归覆盖。中英文桥梁翻译键一致，各 122 个。git diff --check 退出 0。

## 客户端待验收

本轮未执行 Minecraft 客户端人工测试。请在测试存档中核对以下项目。

- 旧项目加载和另存为，四标签切换、预设保留路径和标高、方块选择器、实时横断面和脏输入提示。
- 正交与斜向正式 Ghost 对照施工结果。箱内预放方块应保留，端部应敞开，双梁应分离。核验跨区块、世界底界及预算拒绝。
- 施工中取消、项目切换、同路径保存和未命名项目首次保存。检查部分撤销、重做、断线和未确认写入恢复记录。远程客户端观察不能证明服务器执行归属。
- Phase 1.1 遗留的旧插件单步异步回放、人工结束恢复、异常归档和默认副本 sidecar 关联仍单列跟踪。

本轮止于 Phase 1.2A，等待独立验收。
