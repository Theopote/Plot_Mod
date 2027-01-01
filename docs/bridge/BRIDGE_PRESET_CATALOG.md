# 桥梁预设目录

BridgeCatalogTest 在模拟场地逐一生成正式计划。直线沿 X 轴，标高 64，泥土地表 Y=48，桥上无遮挡。尺寸是实测示例，换用其他路径、纵断面或地形需重新预览。材料省略 minecraft 命名空间。批次按 BridgeBuild.executionWaves 统计。

设计面板中的侧视示意来自这些计划的 X/Y 投影，沿 Z 轴合并，桥面优先显示。示意只用于选型。实际工程以当前项目的正式计划和施工前复查为准。全部 50 项预设均已通过自动化建造、撤销、重做与回读验证；忽略材料后，50 组方块坐标均互不重复。手动启用或调整轨道的流程见 [使用手册](BRIDGE_USER_GUIDE.md)。

## 路径适用范围

| 注册族 | 适用性和复核项 |
|---|---|
| beam | 平板、箱梁、双梁、道床/铺轨、人行、墙墩、Y 墩与城堡石桥。纵坡和曲线须重新检查内侧净空、梁腔、分带和墩台。实际轨道另限直线正交水平平板。 |
| arch / frame | 仅直线平坡。单跨/多孔拱需匹配净跨与墩台，刚构需复核支点和变截面过渡。 |
| truss | 仅直线平坡。偶数节间、最短节长、上跨净空及腹杆连接共同约束。 |
| stay / suspension | 仅直线平坡。索面需避开通行带，塔底须受托；支持外侧护栏与路灯（自动避让索塔/拉索）。悬索需要三跨与两端锚碇。 |
| trestle | 平坡，允许经检查的曲线，支持 2 格起低矮栈道与无撑杆形式。地层过高、撑杆空间不足或引道冲突会被拒绝。 |
| cover | 基础结构叠加屋面，支持平顶/坡顶、开窗石墙与玻璃穹顶。无自定义分带，内部净空与屋面逐列检查。 |

## 预设清单（50 项）

[真实投影资源](../../src/main/resources/assets/plot/bridge/presets.properties) 与 [生成和一致性测试](../../src/test/java/com/plot/plugin/bridge/BridgeCatalogTest.java) 一一对应。数值为给定长度、标高、地面和预设默认值下的样例，不构成任意路径的可施工承诺。

| 名称 | English | 注册 ID | 长 × 宽 | 写入 | 批次 | 材料 |
|---|---|---|---:|---:|---:|---|
| 平板桥 | Slab bridge | bridge.beam.slab_v1 | 36 × 7 | 504 | 1 | smooth_stone, stone_bricks |
| 公路箱梁桥 | Road box girder | bridge.beam.box_girder_v1 | 36 × 11 | 1440 | 1 | gray_concrete, smooth_stone, stone_bricks |
| 双梁高架桥 | Twin girder viaduct | bridge.beam.twin_girder_v1 | 36 × 11 | 1368 | 1 | gray_concrete, smooth_stone, stone_bricks |
| 铁路高架（仅道床） | Rail viaduct (bed only) | bridge.beam.rail_bed_v1 | 36 × 7 | 662 | 15 | andesite, smooth_stone, stone_bricks |
| 铺轨铁路高架桥 | Tracked rail viaduct | bridge.beam.rail_track_v1 | 36 × 7 | 1928 | 28 | gravel, polished_andesite, rail[shape=east_west,waterlogged=false], stone_brick_wall, stone_bricks |
| 简约步行桥 | Footbridge | bridge.beam.foot_v1 | 36 × 5 | 432 | 2 | oak_planks, stone_bricks |
| 薄壁墩桥 | Wall pier bridge | bridge.beam.wall_v1 | 36 × 9 | 906 | 15 | gray_concrete, smooth_stone, stone_bricks |
| 中世纪城堡石桥 | Medieval castle stone bridge | bridge.beam.castle_v1 | 36 × 9 | 1596 | 28 | cobblestone, deepslate_bricks, polished_deepslate, stone_brick_wall |
| Y 墩公路箱梁高架 | Y-pier box highway viaduct | bridge.beam.highway_viaduct_v1 | 36 × 11 | 2556 | 21 | gray_concrete, iron_bars, light_gray_concrete, sea_lantern, smooth_stone, stone_bricks |
| 阶梯桥台双梁高架 | Stepped-abutment twin viaduct | bridge.beam.twin_stepped_v1 | 36 × 11 | 2718 | 21 | gray_concrete, iron_bars, lantern, smooth_stone, stone_bricks |
| 城堡门楼石桥 | Castle gatehouse stone bridge | bridge.beam.castle_gate_v1 | 36 × 9 | 2392 | 30 | cobblestone, deepslate_bricks, lantern, polished_deepslate, stone_brick_wall |
| 石砌实腹拱 | Stone filled arch | bridge.arch.stone_v1 | 36 × 9 | 2304 | 5 | gray_concrete, smooth_stone, stone_bricks |
| 空腹立柱拱 | Open spandrel arch | bridge.arch.open_v1 | 36 × 9 | 1614 | 5 | gray_concrete, light_gray_concrete, smooth_stone, stone_bricks |
| 双肋混凝土拱 | Twin concrete ribs | bridge.arch.rib_v1 | 36 × 9 | 1226 | 5 | gray_concrete, light_gray_concrete, smooth_stone, stone_bricks |
| 穿越式拱 | Through arch | bridge.arch.through_v1 | 36 × 9 | 1328 | 14 | gray_concrete, light_gray_concrete, smooth_stone, stone_bricks |
| 悬空峡谷拱桥 | Floating canyon arch | bridge.arch.sky_arch | 36 × 7 | 1330 | 1 | deepslate_bricks, polished_deepslate, stone_bricks |
| 罗马多孔石拱高架桥 | Roman stone arch viaduct | bridge.arch.viaduct_v1 | 36 × 9 | 2266 | 13 | polished_deepslate, smooth_stone, stone_bricks |
| 园林人行小拱桥 | Garden arch footbridge | bridge.arch.garden_v1 | 36 × 7 | 1540 | 8 | smooth_stone, spruce_planks, stone_bricks |
| 直柱刚构 | Straight frame | bridge.frame.straight_v1 | 36 × 11 | 1956 | 15 | gray_concrete, light_gray_concrete, smooth_stone, stone_bricks |
| V 形刚构 | V frame | bridge.frame.v_v1 | 36 × 11 | 1982 | 15 | gray_concrete, light_gray_concrete, smooth_stone, stone_bricks |
| 门式刚构 | Portal frame | bridge.frame.portal_v1 | 36 × 11 | 2018 | 15 | gray_concrete, light_gray_concrete, smooth_stone, stone_bricks |
| Warren 下承桁架 | Warren through truss | bridge.truss.warren_v1 | 36 × 11 | 1724 | 13 | deepslate_bricks, gray_concrete, red_terracotta, smooth_stone, stone_bricks |
| Warren 上承桁架 | Warren deck truss | bridge.truss.deck_warren_v1 | 36 × 11 | 1456 | 7 | deepslate_bricks, gray_concrete, smooth_stone, stone_bricks |
| Pratt 下承桁架 | Pratt through truss | bridge.truss.pratt_v1 | 36 × 11 | 1778 | 13 | cyan_terracotta, gray_concrete, light_gray_concrete, smooth_stone, stone_bricks |
| Howe 下承桁架 | Howe through truss | bridge.truss.howe_v1 | 36 × 11 | 1778 | 13 | dark_oak_planks, oak_planks, smooth_stone, spruce_planks, stone_bricks |
| 重型钢铁桁架大桥 | Heavy steel truss bridge | bridge.truss.steel_rail_v1 | 36 × 11 | 1744 | 13 | deepslate_bricks, gray_concrete, polished_blackstone_bricks, smooth_stone, stone_bricks |
| H 形双塔扇形索 | Twin H towers, fan | bridge.stay.fan | 72 × 11 | 3268 | 29 | gray_concrete, iron_bars, light_gray_concrete, smooth_stone, stone_bricks |
| A 形双塔半扇索 | Twin A towers, semi-fan | bridge.stay.semi | 72 × 11 | 3309 | 29 | gray_concrete, iron_bars, light_gray_concrete, smooth_stone, stone_bricks |
| 独柱中央索面 | Single central pylon | bridge.stay.central | 72 × 11 | 2586 | 29 | gray_concrete, iron_bars, light_gray_concrete, smooth_stone, stone_bricks |
| H 形双塔竖琴索 | Twin H towers, harp | bridge.stay.harp | 72 × 11 | 3196 | 29 | gray_concrete, iron_bars, light_gray_concrete, smooth_stone, stone_bricks |
| 跨海斜拉大桥 | Sea cable-stayed bridge | bridge.stay.sea | 72 × 11 | 2481 | 16 | gray_concrete, iron_bars, smooth_stone, stone_bricks, white_concrete |
| 钻石双塔斜拉桥 | Twin diamond-pylon cable-stayed | bridge.stay.diamond | 72 × 11 | 4430 | 31 | gray_concrete, iron_bars, sea_lantern, smooth_stone, stone_bricks, white_concrete |
| 倒 Y 双塔斜拉桥 | Twin inverted-Y cable-stayed | bridge.stay.inverted_y | 72 × 11 | 3608 | 30 | gray_concrete, iron_bars, light_gray_concrete, stone_bricks |
| 独柱人行斜拉桥 | Pedestrian single-pylon stayed | bridge.stay.pedestrian | 72 × 9 | 2287 | 31 | gray_concrete, iron_bars, lantern, oak_fence, oak_planks, spruce_planks, stone_bricks, white_concrete |
| 经典双塔悬索 | Classic twin towers | bridge.suspension.classic | 72 × 13 | 3900 | 30 | black_concrete, chain, gray_concrete, light_gray_concrete, smooth_stone, stone_bricks |
| 轻型公路悬索 | Light road suspension | bridge.suspension.road | 72 × 11 | 3294 | 30 | black_concrete, chain, gray_concrete, light_gray_concrete, stone_bricks |
| 步行悬索 | Suspension footbridge | bridge.suspension.foot | 72 × 9 | 2766 | 30 | chain, deepslate_bricks, gray_concrete, oak_planks, spruce_planks, stone_bricks |
| 经典红塔悬索大桥 | Golden red-tower suspension | bridge.suspension.golden | 72 × 13 | 3938 | 30 | black_concrete, chain, gray_concrete, red_terracotta, stone_bricks |
| 峡谷木板吊桥 | Canyon wooden suspension | bridge.suspension.canyon | 72 × 9 | 2758 | 30 | chain, cobblestone, dark_oak_planks, deepslate_bricks, gray_concrete, spruce_planks, stone_bricks |
| 带护栏步行悬索桥 | Railed suspension footbridge | bridge.suspension.foot_railed | 72 × 9 | 2980 | 32 | chain, deepslate_bricks, gray_concrete, lantern, oak_fence, oak_planks, spruce_planks, stone_bricks |
| 木栈桥 | Timber trestle | bridge.trestle.wood | 36 × 7 | 888 | 8 | oak_planks, spruce_planks |
| 工业高架栈桥 | Industrial trestle | bridge.trestle.industrial | 36 × 9 | 942 | 6 | gray_concrete, light_gray_concrete, smooth_stone |
| 湖畔步道 | Lakeside boardwalk | bridge.trestle.lake | 36 × 7 | 894 | 8 | oak_planks, spruce_planks |
| 低矮亲水木栈道 | Low lakeside boardwalk | bridge.trestle.low_boardwalk | 36 × 7 | 864 | 10 | oak_planks, spruce_planks |
| 木廊桥 | Timber covered bridge | bridge.cover.wood | 36 × 7 | 1000 | 3 | oak_planks, spruce_planks, stone_bricks |
| 石木廊桥 | Stone and timber bridge | bridge.cover.stone | 36 × 9 | 1372 | 3 | smooth_stone, spruce_planks, stone_bricks |
| 现代有盖步行桥 | Modern covered footbridge | bridge.cover.modern | 36 × 7 | 836 | 3 | light_gray_concrete, smooth_stone, stone_bricks |
| 中式木廊桥 | Chinese timber pavilion bridge | bridge.cover.chinese | 36 × 9 | 1532 | 16 | deepslate_tiles, red_concrete, spruce_planks, stone_bricks |
| 现代玻璃天桥 | Modern glass skybridge | bridge.cover.skybridge | 36 × 7 | 1044 | 3 | light_blue_stained_glass_pane, light_gray_concrete, quartz_block, smooth_quartz |
| 全玻璃穹顶天桥 | All-glass atrium skybridge | bridge.cover.glass_atrium | 36 × 7 | 1396 | 16 | light_blue_stained_glass, light_blue_stained_glass_pane, light_gray_concrete, smooth_quartz |
