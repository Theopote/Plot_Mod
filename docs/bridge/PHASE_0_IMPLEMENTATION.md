# Bridge Designer · Phase 0 实施

## 改动范围

- src/main/java/com/plot/core/plugin/PluginManager.java 仅追加一次安装。src/main/resources/assets/plot/lang/{en_us,zh_cn}.json 各新增 45 个键。无其他原有公共文件改动。
- src/main/java/com/plot/plugin/BridgeDesignerPlugin.java 接入宿主。以下类位于同级 bridge 包。BridgeProjectEvents 使用每次启用独立的 owner，关闭后旧回调失效。BridgePanel 依赖 BridgeSession，后者调用 BridgeStore。BridgeProject 与 BridgePlacementPlan 不引用 ImGui、世界和道路。未改服务端入口。
- src/test/java/com/plot/plugin/bridge 下 BridgeFoundationTest 通过 JUnit 5 调用 BridgeChecks 和 BuiltinChecks。两者可独立执行。

## 使用和唯一数据源

1. 路径页创建、选择、复制或二次确认删除。名称与四个世界坐标在提交前暂存。四项同时留空代表草稿。两点不重合且水平长度有限，距离由 hypot 派生，反向不改变长度。未接画布拾取。
2. 设计页输入水平行走面 Y、等分跨数、单带宽及厚度，单位为格。应用修改统一提交两个页面的输入。待提交时不可切换对象或应用模板，可放弃输入。关闭插件或加载项目会清除未应用输入。初始 Y=64 是可编辑设计默认值，不代表采样结果。
3. bridge.beam.slab_v1 重置为单跨、宽 7、厚 2、平滑石和石砖，覆盖已编辑的截面及材质。保留 UUID、名称、路径、标高。构件页只读展示 DECK_SURFACE 和 DECK_BODY 的完整状态字符串。未接材质注册表或材质选择器。
4. 生成页只显示已提交摘要、缺路径阻断和材质待验证提示。无世界写入、预览、地形、撤销或虚构结果。

## 持久化与恢复

BridgeProject 为 schemaVersion=1 与 bridges 列表。Design 保存 id、revision、name、alignment（null 或 WORLD_XZ 加两端坐标）、elevation、section（structure、spanCount、bandWidth、thickness、materials）。嵌套不可变 record 合并手册中的规格类型。修改递增 revision，复制分配新 UUID。选择、缓冲区和计划不入库。

config/plugins/bridge_designer/projects/<UUID>.json 的文件名取项目 ID、NUL 和规范化绝对路径的 UTF-8 名称 UUID。项目改路径后不会自动发现旧文件，需在插件启用时通过 Plot 另存为。已保存项目每次有效提交立即写入。没有项目时不写盘，未保存项目仅留内存，须在切换前保存。保存事件路径不变不重写。另存为仅在同 ID 且目标不存在或一致时复制非空设计，目标有冲突时保留原件并报错。加载事件重新建立选择和会话。

严格 JSON 读取后按模型检查并核对序列化树，拒绝未来版本、异常字段及非法参数。写前比对上次读取内容，使用同目录临时文件，优先原子替换，不支持时回退普通替换。写失败不发布候选对象。首次保存失败可保留临时草稿并重试。先备份并修复异常文件，再重试打开。没有跨进程锁。

## 计划与后续建议

Key 区分项目、桥、revision、世界、维度、会话、投影、地形、材料、算法及建造策略。job 单独匹配。位置按 X/Y/Z 排序，重复拒绝，SHA-256 覆盖位置和完整状态字符串。空列表、阻断项、过期结果拒绝。生产端不构造样例计划。

Phase 1 建议先对接有效投影、世界身份与运行时材质校验，再做直线平板桥。让预览和建造共享同一个不可变计划，验证切换项目和世界后旧计划作废，复用宿主命令历史与调度。
