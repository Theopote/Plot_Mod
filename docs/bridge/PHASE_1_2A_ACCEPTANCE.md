# Phase 1.2A 验收记录

## Geometry & Preview Hotfix · 2026-12-14

基线 `caccea3b178c8b5d3bd1835dd131084174a5f8b9`，开始前工作区干净。用户提供的[基线 CI](https://github.com/Theopote/Plot_Mod/actions/runs/49237690239)为 5/5 通过。本次无法独立访问运行页面，未推送工作区改动，修复版本暂无 CI 结果。客户端尚未验收。

### 生产方法复现及坐标差异

使用同一 Java 21 驱动程序分别编译基线和修复版 SlabPlanner、BridgePlanner，调用生产 plan，现场校验采用测试替身。按位置比较四组默认梁桥及对应默认宽 7 平板桥。表中均为原来多计的零面积接触，没有新增位置。

| 案例与路径 XZ | 梁桥写入数前 → 后 | 减少的位置 XZ 及高度 | 默认平板桥前 → 后 |
|---|---:|---|---:|
| 箱梁 (1,-2) → (10.5,19) | 1228 → 1226 | (0,-3) Y=58、61 | 404 → 404 |
| 箱梁 (1,-2.5) → (-3,10) | 718 → 716 | (-4,10) Y=58、61 | 236 → 236 |
| 双梁 (-1,-0.75) → (0.5,-2.75) | 186 → 184 | (-5,-3) Y=58、61 | 60 → 60 |
| 箱梁 (0.5,-1.25) → (6,-23.25) | 1184 → 1176 | (3,-25) Y=58–61，另有桥面 (7,-24)、(11,-23) Y=62、63 | 394 → 392 |

第四条路径的默认平板桥去掉了 (3,-25) 的 Y=62、63。该单元只在角点触及端面。结果差异来自端面插值后向外取整，修复不扩大桥面，不事后删梁，也不写空气。其他恰在格线相切的旧路径重新生成时可能出现同类修正。

### 修改范围与规则

- SlabPlanner.java 保留正交吸附。斜桥按 X、Z、纵向、横向四条分离轴严格判定正面积重叠。逐行对线性约束二分求交，端面直接来自规范化路径。使用输入 double 对应的精确 BigDecimal 和带符号平方比较处理根号，不设固定容差。浮点近似只用于初猜格界，随后精确校准。
- BridgePlanner.java 保留 Band、Sweep、Layout 与唯一计划。缓存同一投影带的行区间，校验每段包含在桥面行内，异常整单拒绝。算法键升级至 grid2，预算仍为 1024 行、4096 列、8192 写入。
- BridgeRuntime.java 仅将顶壁或上翼缘投影轮廓叠加到画布。不读取方块或生成 Ghost。正式预览发布时按实际写入 Y 与桥面底界分类，支持相同材质。
- BridgePanel.java、en_us.json、zh_cn.json 分开切换与重置，保留应用和放弃入口。设计页按路径、标高和截面缓存预检，使用宿主分组卡片、横断面尺寸、物品缩略图和分类计数。中英文桥梁键各 124，集合一致。
- 新增 GeometryChecks.java、GeometryHotfixTest.java。原 84 个 JUnit 入口保留，新增 9 个，共 93 个。同步更新本文件和 PHASE_1_2A_IMPLEMENTATION.md。

### 本次验证

Java 21 独立 javac 退出 0。GeometryChecks 的 G221–G229 全部通过。GirderChecks、RegressionChecks、HistoryChecks、SlabChecks、PipelineChecks、BridgeChecks、BuiltinChecks、HardeningChecks、ClosureChecks、SafetyChecks、RegistryIsolationChecks 分别退出 0。使用本机映射游戏库和已有宿主编译输出，独立检查不等同于 Gradle JUnit。

- G221–G222 检查四条路径和主梁包含关系。G223 固定种子 1223 的 256 组设计核对正反向写入、摘要、面连通、分离、空腔、层间接触、去重与整数平移。斜向样本另用独立 Sutherland–Hodgman 裁剪单元格，逐格核对桥面、顶壁或翼缘、侧壁或腹板。
- G224–G226 覆盖平移 (+29000000,-29000000)、近正交、8160 写入、极短桥连通及旧平板基准。G227–G228 使用实际面板编辑缓冲区测试 15 格宽自定义桥面、过窄诊断及重置。G229 对照三种桥型的正式写入统计。
- 客户端待检查画布投影、窄面板分组与缩略图、切换和放弃、净距与预算反馈、四组端面 Ghost 和施工对照、撤销恢复，以及大截面连续编辑时精确运算的响应时间。未进行真机性能测量。未进入 Phase 1.2B。

本轮在 Windows 再次运行下方 Wrapper 表中的五条命令。compileJava、桥梁定向 test、全量 test、build 和 runServerSmoke 退出码均为 1。Fabric API deprecated 0.138.4+1.21.10 依赖解析报 `Permission denied: getsockopt`。JUnit 实际运行 0 项，服务端未启动。完整验收仍开放。

## 原 Phase 1.2A 提交前记录

2026-12-14。实现和独立检查完成。完整 Gradle、对应 CI 和客户端仍待验收，整体未标记 PASS。

### Windows Wrapper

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

### 可复核的独立检查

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

### 客户端待验收

本轮未执行 Minecraft 客户端人工测试。请在测试存档中核对以下项目。

- 旧项目加载和另存为，四标签切换、预设保留路径和标高、方块选择器、实时横断面和脏输入提示。
- 正交与斜向正式 Ghost 对照施工结果。箱内预放方块应保留，端部应敞开，双梁应分离。核验跨区块、世界底界及预算拒绝。
- 施工中取消、项目切换、同路径保存和未命名项目首次保存。检查部分撤销、重做、断线和未确认写入恢复记录。远程客户端观察不能证明服务器执行归属。
- Phase 1.1 遗留的旧插件单步异步回放、人工结束恢复、异常归档和默认副本 sidecar 关联仍单列跟踪。

本轮止于 Phase 1.2A，等待独立验收。
