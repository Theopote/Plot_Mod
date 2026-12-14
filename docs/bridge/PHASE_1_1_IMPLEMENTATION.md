# Phase 1.1 直线平板桥实现

审查基线 b60d27b4707e7e3bfacb9a5050baf41f43446825。开始时工作区干净，HEAD 为 fb0c8789e，较基线多一次道路样例调整。恢复工作区后桥梁代码已在 502b4a3ca，未改道路或持久化 schema。

## 操作范围

路径页输入世界 XZ 或读取画布选中的单条直线。检查长度与方向后，在设计页指定水平顶面、宽度和总厚度，在构件页设置铺装与主体。应用后在生成页刷新方块预览，核对数量和位置，再确认建造。可取消桥梁任务，完成后使用 Plot 历史撤销和重做。确认会替换桥体位置允许恢复的方块，建议先在测试世界使用。

只生成 bridge.beam.slab_v1 单跨。BridgeProject.Design 继续保存设计，多跨可保留但阻断生成。未加入曲线、坡度、下部结构、附属物、地形清理或道路联动。

## 修改与公共服务

Java 路径相对 src/main/java/com/plot。参考 Building、PowerLine、Pattern、Road 的宿主服务用法，不依赖道路业务状态。

- plugin/BridgeDesignerPlugin.java 管理 CanvasOverlayRegistry 与生命周期。plugin/bridge/BridgePanel.java 实现四标签、截面、公共方块选择器、确认和进度。src/main/resources/assets/plot/lang 下 en_us.json 和 zh_cn.json 各有 92 个桥梁键。
- 同包 BridgeRuntime.java 从 PluginContext 获取选择、ICoordinateService、世界与历史服务。单个 LineShape 的两端通过 canvasToMinecraftWorld 转换，投影无效时拒绝拾取。轻量轮廓反投影到画布，正式计划按需同步生成。
- SlabPlanner.java 计算覆盖列。BridgeSite.java 通过 IClientWorldAccess 和 IBlockProjectionService 校验世界、权限、范围、区块、高度、边界与原状态。api/world/IBlockProjectionService.java 新增默认拒绝的 canPlaceAt，由 infrastructure/event/block/BlockProjectionHandler.java 复用宿主范围检查。
- BridgePreview.java 通过 IGhostBlockService 使用 api/world/GhostBlockOwners.java 的独立 bridge_designer。修改、切换、停用使旧计划失效，仅清理自身 Ghost。
- BridgeBuild.java 通过 api/world/IBlockPlacementService.java 和 infrastructure/event/block/BlockPlacementScheduler.java 的可选受检队列分批写入，保留旧入口。CommandService.pushExecuted 记录已核验的成功子集。

## 栅格化和预算

尺寸以方块计，长度取 XZ 欧氏距离。正式生成拒绝小数宽度、厚度 T 和顶面 Y。铺装位于 Y−1，主体占 Y−T 到 Y−2，T=1 只有铺装。所有层共享同一覆盖范围。

按 X、Z 排序端点，沿法向两侧各偏移半宽。轴向桥横向下界取 floor(中心−半宽+0.5)，保证奇偶宽度，最多偏移半格。其余坐标保留小数。逐单位 Z 条带求凸矩形交集的横向极值，枚举 [floor(minX), ceil(maxX))。仅触边不扩展到邻格。负数向下取整。斜桥含有面积交叠的边缘格，实际外缘可能比设计宽，以保持窄桥面连接。无需遍历整个外包矩形。

长度与扫描行数各限 1024，最多 4096 列、8192 次写入。先检查面积和厚度，再逐行计数、核验现场，最后分配写入集合。超限整体拒绝。每批 40 个，满预算至少 205 批，还需等待回读。这是限制同步检查、Ghost 和历史占用的保守上限，尚未真机标定。

## 材质与历史安全

BlockSpec、注册表和属性解析验证两种材料，补全并规范化状态。只允许稳定实心的普通 Block 和 PillarBlock，拒绝重力、流体、空气、方块实体等。白名单也会拒绝部分可用材料。原位置必须可恢复。

确认时重验项目、设计与 revision、世界实例、连接、维度、投影、材料、令牌及逐位置条件，直接使用预览计划。发送前读取完整原状态，回读匹配后才计入历史。取消停止后续批次，已发部分等待核验，最多 100 tick。撤销与重做保留初始成功清单，检查预期状态，跳过已达目标的位置。

客户端回读不能证明服务器操作归属。断线、外部全局取消、迟到的命令或并发同值写入可能造成历史与服务器不一致。历史游标与异步完成也非原子操作。撤销不涵盖相邻方块的物理更新。
