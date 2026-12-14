# Phase 1.2B.1 验收记录

2026-12-14。独立源码检查完成。Gradle、工作区对应 CI 和 Minecraft 人工验收未关闭，未标记整体 PASS。

## 基线与构建

开始时 HEAD 为 `b140ecf6986c030e29fbe4aa8c80e1eb1fdd1a3e`，工作区干净。[基线 GitHub Actions](https://github.com/Theopote/Plot_Mod/actions/runs/49243303842) 据用户验收为 5/5 通过。本轮未能独立访问该页面。现有修改未推送，没有对应 CI 结果。

使用 Windows 仓库 Wrapper、Java 21、隔离 Gradle 用户目录及已有的 Wrapper、modules-2、Loom 缓存。

| 实际命令 | 退出码 | 执行情况 |
|---|---:|---|
| `.\gradlew.bat compileJava` | 1 | 依赖解析阻断 |
| `.\gradlew.bat test --tests "com.plot.plugin.bridge.*"` | 1 | JUnit 0 项 |
| `.\gradlew.bat test` | 1 | JUnit 0 项 |
| `.\gradlew.bat build` | 1 | 未打包 |
| `.\gradlew.bat runServerSmoke` | 1 | 服务端未启动 |

共同错误为无法解析 `net.fabricmc.fabric-api:fabric-api-deprecated:0.138.4+1.21.10`，网络报错 `Permission denied: getsockopt`。

## 独立回归

本地 Java 21 javac 对桥梁生产代码、公共地形服务、相关宿主源码和 *Checks.java 编译退出 0。使用本机缓存的映射 Minecraft、Fabric、游戏库和已有宿主编译输出。源码中保留 93 个 JUnit 入口，新增 24 个，共 117 个。下表为 PierChecks 独立 main 的实际结果，与 Gradle 验收分开。

| 检查 | 结果 |
|---|---|
| P301–P302 | 三种原桥型无下部结构、旧格式省略 support、新旧混合保存重读通过 |
| P303–P306 | 100 格期望 24 得 4 跨，站位 25、50、75。96 格手动 3 跨站位 32、64。短桥零采样通过 |
| P307–P312 | 单柱、双柱、薄壁占用及顶底接触、双梁支承、过窄盖梁拒绝通过 |
| P313–P316 | 三桥型与三墩型斜向反转、负坐标、奇偶尺寸、平地及台阶逐列接地通过 |
| P317–P318 | 无地面、未加载、障碍和流体错误传播通过。两柱中间的水体不阻断陆地柱 |
| P319 | 高度、同高材质和施工中途支撑变化通过。旧键失效，未向失效桥墩发送写入 |
| P320–P322 | 过密跨距、竖边相接的斜向双柱、全桥预算、采样列限制、无效墩身及盖梁材质拒绝通过 |
| P323–P324 | 正式计划与隔离 Ghost、模拟写入、撤销和重做一致，分类计数通过 |

P323 使用 48 格水平两跨、双柱、地面方块 Y=48、桥面顶 Y=64。平板桥 734、箱梁桥 1966、双主梁桥 1870 个方块。使用真实 BlockPlacementScheduler 和替身世界，三轮操作均无失败或未确认写入。P319 在 1982 个计划位置的中途改变地面状态，920 个已观察位置进入历史并全部撤销。公共调度器按批轮询取消，同一批中因保护而拒绝的 40 个位置计入失败，另有 1022 个未执行，未确认 0。没有修改调度器的分类口径。

PierChecks、GeometryChecks、GirderChecks、RegressionChecks、HistoryChecks、SlabChecks、PipelineChecks、BridgeChecks、BuiltinChecks、HardeningChecks、ClosureChecks、SafetyChecks、RegistryIsolationChecks 各自独立退出 0。中英文桥梁键各 157 个，集合一致。git diff --check 通过。

## 仍需独立验证

本轮未运行 Minecraft 客户端。地形用例使用可控列数据和公共有界搜索，未实测游戏世界中的区块卸载、方块标签、碰撞体与含水状态。真实注册表检查只覆盖既有稳定整方块策略。

- 在副本存档测试 96 格、期望 24 格，核对 4 跨、3 个编号、横断面和纵向示意、显式应用及重新打开。
- 对三桥型检查正交、斜向、负坐标，重点看柱脚每格、两根主梁与盖梁实际接触、两柱独立性和临界尺寸提示。
- 在草地、坡面、台阶、树木、人工障碍、流水、含水方块、岩浆和卸载区块上验证阻断。天然岩石与玩家放置的相同状态无法仅凭方块状态判别来源。本阶段不清除障碍，普通空气以外的可疑占用保守拒绝。
- 刷新后更换地面、填入障碍或切换世界，核对施工拒绝和错误位置。验证大任务帧耗时、取消、部分成功回滚、重做及恢复记录。远程客户端观察仍无法证明服务器命令归属。

止于陆地桥墩阶段，未实现水下施工。
