# Phase 1.2B.2 水下桥墩与施工安全收尾

基线桥梁专项 `dacd551` / 仓库验收参考 `4167218`。仅处理独立桥梁设计器。没有桥台、扩大基础、护栏、曲线桥、非等跨或道路算法改动。预算上限保持 8192 / 256 列 / 96 高 / 12288 采样。

## 陆地施工安全

- `BridgePlacementPlan` 在存在地形快照时按 `PIER → PIER_CAP → 上部` 排序，层内仍为世界 XYZ。算法键升级为 `land-1.2b2`（水下为 `water-1`）。
- `Snapshot.safe` 校验柱体连续性：柱身写入要求下方已是墩身材质；盖梁写入要求全部柱脚连续。缺失时停止后续发送，保留已确认历史。
- `BridgeBuild.replay` 在完整/部分重做前调用 `admitRedo`；已等于目标态的位置跳过；撤销不走新建地形门禁。
- 1.2B.2.1：删除 `BridgeSupports.Batch`；施工按依赖 wave 发送（见 `PHASE_1_2B_2_1_HOTFIX.md`）。

## 地形列分类

`Land.probe` 返回 `AIR` / `WATER_SOURCE` / `FLOWING_WATER` / `SUPPORT_GROUND` / `PROTECTED` / `UNAVAILABLE`。合法 `CAVE_AIR` 视为空气；`VOID_AIR`、未加载、岩浆、含水方块、方块实体、重力块为保护或不可用。不再用 `null` 兼表空气与流体。

## 水下墩身

- `SupportSpec.allowWater` 默认 `false`；旧 JSON 缺省兼容，编码时省略 `false`。
- 启用水下后，柱脚列穿过静止水源继续寻找河床；水面不作支撑；流水/保护块/无河床拒绝。
- 仅墩身计划格可覆盖已记录的静止水源；盖梁遇水明确拒绝；不放宽全局 `restorable()`。
- Snapshot 保存河床、水体原始状态、策略与 digest；正式预览与施工共用同一计划。
- `baseline(pos, snapshot)` 对计划内水源格捕获完整状态，撤销按确认写入恢复，不清理邻水。

## UI

Design 页分为上部结构、桥墩与跨径、盖梁；水下选项默认关闭。Generate 显示陆地/涉水列、水体覆盖数、各墩高度范围（来自快照）及占用区域需先撤销的提示。

## 文件

- 生产：`BridgeSupports`、`BridgeSite`、`BridgePlacementPlan`、`BridgeBuild`、`BridgeRuntime`、`BridgePlanner`、`BridgeProject`、`BridgeStore`、`BridgePanel`、i18n。
- 测试：`WaterPierChecks` / `WaterPierDesignerTest`（W325–W343），`BridgeUnderwaterGameTest`（W344）。
- 文档：本文件与 `PHASE_1_2B_2_ACCEPTANCE.md`。
