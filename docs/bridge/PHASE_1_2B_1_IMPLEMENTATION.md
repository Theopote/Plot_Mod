# Phase 1.2B.1 等跨布局、陆地桥墩和盖梁

基线 `b140ecf6986c030e29fbe4aa8c80e1eb1fdd1a3e`。仅处理水平直线梁桥。没有增加桥台、基础、非等跨、流体恢复或结构计算。

## 设计与保存

在设计页的「桥墩与跨径」中启用中间桥墩。自动模式默认期望跨径 24 格，取消勾选可指定跨数。跨数、墩数和实际跨径的摘要只读。四个标签继续使用原编辑缓冲区，需明确应用改动。选择上部结构类型保留下部配置，重置完整预设会回到无桥墩。

Section 增加可选 SupportSpec。无配置时不写 support 键，保持原 schema v1 三类上部结构的 JSON 形状。未启用的旧多跨设计仍需显式启用布局或重置后建造。原严格解码、原子保存、备份和外部变化检查继续生效。旧版本无法理解新配置，含桥墩的项目请使用新版本打开。

- 自动模式只编辑 preferredSpan，原 spanCount 固定为 1，N = max(1, round(L / preferredSpan))。
- 手动模式只编辑原 spanCount，preferredSpan 固定为 0。实际跨径始终为 L/N。第 i 座内墩在规范化起点后 iL/N 处，i 从 1 到 N−1。
- 单跨不生成任何支承。只有实际存在内墩时，PIER_CAP、PIER 才加入正式材质表和真实注册表检查。下部材质保存在 SupportSpec，默认盖梁为灰色混凝土，墩身为石砖。

| 构件 | 默认横宽 × 纵厚 | 其他参数 |
|---|---|---|
| 单柱 | 3 × 2 | 居中 |
| 双柱 | 每根 1 × 2 | 中距 4 |
| 薄壁 | 5 × 2 | 横宽大于纵厚 |
| 矩形盖梁 | 7 × 2 | 高 1，尺寸上限 64 × 32 × 16，横宽不得超过桥面 |

## 几何与接触

SlabPlanner 复用四轴正面积判定和逐行区间。纵向站位以 i/N 表达，比较时同乘 N，不将各墩中心单独取整。正交桥沿用已吸附的桥轴，斜向使用规范化起终点和同一法向。整数尺寸描述连续矩形，跨格边缘可能增加实际格数。

桥面标高 Y、板厚 T、梁高 H、盖梁高度 C。上部最低层为 B = Y−T−H。盖梁占 [B−C, B)，柱顶方块为 B−C−1。逐座检查盖梁与每个上部最底层截面带的实际 XZ 交集，双主梁两侧都必须接触。所有墩柱格均须被盖梁覆盖。拒绝相邻盖梁重叠或面接触，以及双柱重合、面接触或仅竖边接触。

## 地面、证据与施工

普通画布只画理论站位、编号和盖梁边界。设计页显示示意横截面与立面，不查询世界。明确刷新 Ghost 后，BridgeSite 从 PluginContext 取得当前世界，不对世界 XZ 二次投影。使用 EngineeringTerrainService.findEngineeringGroundY 的有界查询及 isEngineeringTerrain 分类，避免无结果时使用默认标高。

逐个实际墩底格从柱顶向下检查。只允许普通空气作为下部写入空间。首次遇到的非空气方块必须是无流体、无方块实体、非重力的完整天然地面，碰撞体必须完整。地面方块 Y 为 g 时，首个墩身方块 Y 为 g+1，不改动地面。盖梁也逐格验证净空。遇水、含水方块、岩浆、植被、障碍、过高地面或未加载区块会阻断，地形问题显示 XZ。未占用的河面不作为墩位采样。

上限为 256 个墩底列、每列 96 格墩高、每次采样 12288 次下部地形查询（含盖梁净空）。这些是本阶段的保守限制，另有原有世界安全检查与写入前复核。先按最小一层墩身和实际盖梁数量预检，再按逐列高度累计。全桥总上限仍为 8192，桥面水平上限 4096，扫描行上限 1024。

计划保存不可变的站位覆盖、各列地面 Y 和完整状态、分类数量及地形摘要。摘要进入计划键，沿用项目、会话、世界与维度身份。确认施工前重新核验原支撑状态和空置区间，不重算几何。实际下部写入和重做前再次核对净空和支撑。失效时停止发送，沿用 checked placement 回读和部分历史；撤销不受新建造地面门禁限制。所有构件共享同一计划、Ghost owner、调度器和恢复机制。

## 文件

- 生产代码位于 `src/main/java/com/plot/plugin/bridge/`。新增 BridgeSupports.java，修改 BridgeProject.java、BridgeStore.java、SlabPlanner.java、BridgePlanner.java、BridgePlacementPlan.java、BridgeSite.java、BridgeRuntime.java、BridgeBuild.java、BridgePanel.java。
- `src/main/resources/assets/plot/lang/` 更新 en_us.json 和 zh_cn.json。
- `src/test/java/com/plot/plugin/bridge/` 新增 PierChecks.java、PierDesignerTest.java，调整 PipelineChecks.java 的地形键绑定。
- 新增本文件及 PHASE_1_2B_1_ACCEPTANCE.md。未修改公共命令历史、放置调度器或道路代码。
