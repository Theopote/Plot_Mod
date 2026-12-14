# Phase 1.2A 梁式桥上部结构

基线 `9f790ad5008f66a97b5dfc0100fc76865f2cb556`。范围为直线、水平、单跨。所有尺寸以方块计。

## 预设与编辑

| 预设 ID | 桥面宽 × 厚 | 主梁 | 正交每格长度的方块数 |
|---|---|---|---|
| bridge.beam.slab_v1 | 7 × 2 | 无 | 14 |
| bridge.beam.box_girder_v1 | 11 × 2 | 7 × 4，空心壁厚 1 | 40，实心 50 |
| bridge.beam.twin_girder_v1 | 11 × 2 | 中距 6，腹板 1，翼缘 3，高 4 | 38 |

路径页沿用投影拾取和世界坐标输入。设计页切换预设时重置单跨截面与材质，保留 UUID、名称、路径和顶面标高。输入缓冲区实时绘制截面，应用才递增 revision。构件页按角色显示方块选择器。生成页显示已应用桥型及正式计划总数，参数编辑使旧预览失效，刷新时才生成正式计划。

铺装、桥面主体分别默认 smooth_stone、stone_bricks。两种带梁桥增加 MAIN_GIRDER，默认 gray_concrete。所有有效角色均经原注册表、完整状态和稳定整方块白名单验证。

## 数据与文件

沿用 schemaVersion 1。Section 的 box 与 twin 互斥，平板桥仍使用原五字段和两种材质。编码省略未使用的截面对象，保留未指定路径时的显式 null。实心箱梁记录 hollow=false、wall=0。读取不触发迁移写回。严格键及往返检查、未来版本拒绝、写前变化检查、原子替换和备份继续生效。旧客户端无法解释带新枚举的项目，请使用本版本或更新版本打开。

## 从截面到方块

1. 按 X、Z 排序端点，纵向沿规范化路径，横向取单位法向。沿坐标轴时沿用桥面边缘吸附规则。梁组相对桥面边缘的起始偏移整体向下取整，组中心与已吸附桥面中心偏差最多 0.5 格。双梁保持设计中距。
2. 斜桥直接在桥面四角间插值。凸四边形与每条单位 Z 行相交，X 取左端下整至右端上整，右界不含。只扫描相交行。方块中心越出连续横向边界最多 (|nx| + |nz|) / 2 格，n 为单位法向。正反路径相同，斜向栅格不保证逐格镜像。
3. 箱梁两侧各留至少一格悬臂。空心截面的宽、高均须大于两倍壁厚。顶底壁占满梁宽，侧壁只占中段，两端敞开。空腔不检查覆盖、不写空气、不挖地形。双梁翼缘上下各一层，高至少 3，翼缘宽于腹板且同奇偶，中距大于翼缘宽，外缘不超出桥面。
4. 斜向净距须大于 |nx| + |nz| + max(|nx|, |nz|)，即两个共面相邻格的最大法向投影跨度。对两翼缘和箱内净宽都采用该保守限制，建议至少 3 格。可能拒绝个别原本可放置的窄截面。
5. 顶面 Y、桥面宽和厚 T 必须为整数。铺装在 Y−1，主体至 Y−T，主梁从 Y−T−1 至 Y−T−H。各带同层横向分离、上下层不重叠。唯一计划拒绝位置重复，写入摘要包括位置和状态。
6. 先计算扫描数量，再访问世界和分配写入列表。路径长度及扫描行上限 1024，桥面覆盖包含全部梁体，水平上限 4096，全部截面带累计最多 8192 个写入。逐占用段检查高度、边界、区块，逐位置检查可放置性和原方块保护。
7. 计划键包括桥型算法、梁参数、有效材质及设计版本等。施工重新核对预览实例与世界，不重复生成几何。继续使用原有异常记录重叠检查、checked placement、取消和异步历史。

## 文件清单

- 生产目录 `src/main/java/com/plot/plugin/bridge/` 新增 BridgePlanner.java。修改 SlabPlanner.java、BridgeProject.java、BridgeStore.java、BridgeSite.java、BridgeRuntime.java、BridgePanel.java。
- 语言目录 `src/main/resources/assets/plot/lang/` 更新 en_us.json、zh_cn.json。
- 测试目录 `src/test/java/com/plot/plugin/bridge/` 新增 GirderChecks.java、GirderDesignerTest.java，扩展 PipelineChecks.java、RegistryChecks.java。
- 文档目录 `docs/bridge/` 新增 PHASE_1_2A_IMPLEMENTATION.md 和 PHASE_1_2A_ACCEPTANCE.md。

未更改公共命令历史、放置调度器、道路算法、桥梁会话协调器、Ghost 管理或施工恢复实现。未进入桥墩、桥台、基础、曲线或多跨阶段。
