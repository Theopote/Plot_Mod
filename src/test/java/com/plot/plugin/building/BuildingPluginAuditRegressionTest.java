package com.plot.plugin.building;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.api.world.WorldViewBounds;
import com.plot.core.geometry.polygon.StraightSkeleton;
import com.plot.plugin.building.generation.BuildingCanvasScale;
import com.plot.plugin.building.generation.DistrictOverlapAnalyzer;
import com.plot.plugin.building.model.BuildingFootprint;
import com.plot.plugin.building.site.BuildingSiteAnalysis;
import com.plot.plugin.building.site.BuildingSiteAnalyzer;
import com.plot.plugin.building.site.BuildingSiteColumnSample;
import com.plot.plugin.building.site.SiteIssue;
import com.plot.plugin.building.site.TerrainElevationStrategy;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 建筑轮廓生成器插件审计修复回归测试：
 * 覆盖场地分析未加载区块过滤、片区间距世界坐标换算、
 * 非矩形双坡屋顶垂直屋脊缩放方向、轮廓拾取 Esc 快捷键拦截。
 */
class BuildingPluginAuditRegressionTest {

    @Test
    void siteAnalyzerFiltersOutUnloadedColumns() {
        List<BuildingSiteColumnSample> samples = List.of(
            new BuildingSiteColumnSample(64, 64, OptionalInt.empty(), 0, 0, true),
            new BuildingSiteColumnSample(64, 64, OptionalInt.empty(), 0, 0, true),
            new BuildingSiteColumnSample(65, 65, OptionalInt.empty(), 0, 0, true),
            // 未加载区块占位 -64 不应拉低 minGroundElevation 或触发 SEVERE_STEEP
            new BuildingSiteColumnSample(-64, -64, OptionalInt.empty(), 0, 0, false)
        );

        BuildingSiteAnalysis analysis = BuildingSiteAnalyzer.analyzeSamples(
            samples, TerrainElevationStrategy.BALANCED);

        assertEquals(3, analysis.sampledColumnCount(), "未加载列不应计入有效地面统计");
        assertEquals(64, analysis.minGroundElevation(), "未加载列的 -64 不应污染最低地面标高");
        assertEquals(65, analysis.maxGroundElevation());
        assertEquals(1, analysis.groundElevationRange());
        assertFalse(analysis.issues().contains(SiteIssue.SEVERE_STEEP),
            "未加载列不应引发误报 SEVERE_STEEP");
    }

    @Test
    void districtOverlapTooClosePairsUsesProjectedWorldBlocks() {
        BuildingFootprint a = new BuildingFootprint("a", List.of(
            new Vec2d(0, 0), new Vec2d(4, 0), new Vec2d(4, 4), new Vec2d(0, 4)), false);
        // 画布上距 a 为 2.0 单位
        BuildingFootprint b = new BuildingFootprint("b", List.of(
            new Vec2d(6, 0), new Vec2d(10, 0), new Vec2d(10, 4), new Vec2d(6, 4)), false);

        // 1 canvas unit = 2 blocks -> 实际世界间距 4 blocks > 3.0 -> 不应判过近
        List<DistrictOverlapAnalyzer.ClosePair> farWorld = DistrictOverlapAnalyzer.findTooClosePairs(
            List.of(a, b), 3.0, SnapshotCoordinateService.uniformScale(2.0));
        assertTrue(farWorld.isEmpty(), "2x 投影下画布距离 2 等于世界 4 格，不应误报 <=3 格过近");

        // 1 canvas unit = 0.5 blocks -> 实际世界间距 1 block <= 1.5 -> 应判过近且 gapBlocks≈1.0
        List<DistrictOverlapAnalyzer.ClosePair> closeWorld = DistrictOverlapAnalyzer.findTooClosePairs(
            List.of(a, b), 1.5, SnapshotCoordinateService.uniformScale(0.5));
        assertEquals(1, closeWorld.size());
        assertEquals(1.0, closeWorld.getFirst().gapBlocks(), 1e-3);
    }

    @Test
    void nonRectangleGableRoofScalesEaveDistancePerpendicularToRidge() {
        // 非矩形（五边形，沿 X 较长，屋脊近似沿 +X，因此檐口到屋脊距离沿 Z 方向）
        List<Vec2d> pentagon = List.of(
            new Vec2d(0, 0),
            new Vec2d(10, 0),
            new Vec2d(12, 3),
            new Vec2d(10, 6),
            new Vec2d(0, 6));
        StraightSkeleton.Result skeleton = StraightSkeleton.compute(pentagon);
        assertTrue(skeleton.success());

        // 各向异性投影：X 方向 1 canvas = 1 block，Z 方向 1 canvas = 3 blocks
        ICoordinateService anisotropic = new ICoordinateService() {
            @Override
            public Vec2d canvasToMinecraftWorld(Vec2d canvasPos) {
                return new Vec2d(canvasPos.x, canvasPos.y * 3.0);
            }

            @Override
            public WorldViewBounds getMinecraftWorldViewBounds() {
                return new WorldViewBounds(-1000, 1000, -1000, 1000);
            }
        };
        BuildingCanvasScale scale = BuildingCanvasScale.capture(anisotropic, pentagon);

        Vec2d probe = new Vec2d(5.0, 2.0); // 距 Z=0 檐口 2 canvas 单位 -> 世界 Z 方向应为 ~6 blocks
        double distBlocks = BuildingRoofGenerator.computeGableEaveDistance(
            probe, pentagon, skeleton, null, true, scale);
        assertTrue(distBlocks > 4.5,
            "双坡屋顶檐口距离应按垂直屋脊方向（Z 轴 3x 缩放）换算，实际=" + distBlocks);
    }

    @Test
    void escapeShortcutListenerCancelsFootprintPickAndNotifiesStatus() {
        BuildingFootprintPickSession session = new BuildingFootprintPickSession();
        AtomicReference<String> status = new AtomicReference<>("");
        BuildingPickEscapeShortcutListener listener =
            new BuildingPickEscapeShortcutListener(session, status::set);

        assertFalse(listener.onShortcutTriggered("escape"), "未激活拾取时不应消费 Esc");

        session.begin();
        assertTrue(session.isActive());
        assertTrue(listener.onShortcutTriggered("escape"), "激活拾取时应消费 Esc");
        assertFalse(session.isActive());
        assertFalse(status.get().isEmpty(), "取消拾取后应通知状态栏更新");
    }

    @Test
    void allNineBuildingPresetsApplyAndVoxelizeFor3dPreview() {
        var presets = com.plot.plugin.building.preset.BuildingPresetCatalog.all();
        assertEquals(9, presets.size());
        for (var preset : presets) {
            var sample = preset.createPreviewFootprint();
            assertEquals(preset.id(), sample.getPresetId());
            assertEquals(preset.floors(), sample.getFloors());
            var blocks = com.plot.plugin.building.ui.BuildingOrbitPreviewRenderer.voxelizeForPreview(sample);
            assertFalse(blocks.isEmpty(), "预设 3D 预览应生成有效体素: " + preset.id());
            var culled = com.plot.plugin.building.ui.BuildingOrbitPreviewRenderer.buildCulledParts(blocks);
            assertFalse(culled.isEmpty(), "剔除内部体素后仍应保留可见外立面: " + preset.id());
            assertTrue(culled.size() <= blocks.size());
        }
    }

    @Test
    void buildingPresetBrowserFilteringAndOrbitViewsWork() {
        var residential = com.plot.plugin.building.preset.BuildingPresetCatalog.byCategory(
            com.plot.plugin.building.preset.BuildingPreset.Category.RESIDENTIAL);
        assertEquals(3, residential.size());

        var renderer = new com.plot.plugin.building.ui.BuildingOrbitPreviewRenderer();
        renderer.setFrontView();
        assertEquals(0f, renderer.yawDeg(), 1e-4f);
        assertEquals(0f, renderer.pitchDeg(), 1e-4f);
        renderer.setSideView();
        assertEquals(90f, renderer.yawDeg(), 1e-4f);
        renderer.resetView();
        assertEquals(com.plot.plugin.building.ui.BuildingOrbitPreviewRenderer.DEFAULT_YAW, renderer.yawDeg(), 1e-4f);
    }

    @Test
    void parapetProtrudesAboveFlatRoofAndPersistsWhenDisabled() {
        var b = com.plot.plugin.building.preset.BuildingPresetCatalog.find(
            com.plot.plugin.building.preset.BuildingPresetCatalog.APARTMENT_ID).createPreviewFootprint();
        b.setFloors(2);
        b.setFloorHeight(4);
        b.setParapetEnabled(true);
        b.setParapetHeight(1);
        b.setParapetMaterial("minecraft:gold_block");

        var blocks = com.plot.plugin.building.ui.BuildingOrbitPreviewRenderer.voxelizeForPreview(b);
        int topFloorY = 2 * 4; // manualBaseElevation=0, 2 floors * 4 = 8
        boolean parapetAboveRoof = blocks.entrySet().stream()
            .anyMatch(e -> e.getKey().getY() == topFloorY + 1
                && "minecraft:gold_block".equals(e.getValue().newBlockId));
        assertTrue(parapetAboveRoof, "parapetHeight=1 应高出平顶屋面 1 格 (topFloorY + 1)");

        // 临时关闭女儿墙后 deepCopy 仍应保留自定义高度与材质
        b.setParapetEnabled(false);
        b.setParapetHeight(3);
        var project = new com.plot.plugin.building.model.BuildingProject();
        project.addBuilding(b);
        var copy = com.plot.plugin.building.model.BuildingProject.fromJson(project.toJson()).getBuilding(b.getId());
        assertNotNull(copy);
        assertFalse(copy.isParapetEnabled());
        assertEquals(3, copy.getParapetHeight());
        assertEquals("minecraft:gold_block", copy.getParapetMaterial());
    }

    @Test
    void randomHeightDistributionIsOrderIndependentAndRailingLeavesWallSideOpen() {
        var b1 = new com.plot.plugin.building.model.BuildingFootprint(
            List.of(new Vec2d(0, 0), new Vec2d(10, 0), new Vec2d(10, 10), new Vec2d(0, 10)), false);
        var b2 = new com.plot.plugin.building.model.BuildingFootprint(
            List.of(new Vec2d(20, 0), new Vec2d(30, 0), new Vec2d(30, 10), new Vec2d(20, 10)), false);
        var settings = new com.plot.plugin.building.BuildingHeightDistribution.Settings(
            com.plot.plugin.building.BuildingHeightDistribution.Mode.RANDOM, 2, 12, 123456L);

        int[] forward = com.plot.plugin.building.BuildingHeightDistribution.computeFloors(List.of(b1, b2), settings);
        int[] reversed = com.plot.plugin.building.BuildingHeightDistribution.computeFloors(List.of(b2, b1), settings);
        assertEquals(forward[0], reversed[1], "RANDOM 高度分布不应受列表顺序影响");
        assertEquals(forward[1], reversed[0], "RANDOM 高度分布不应受列表顺序影响");

        // 深度为 2 的阳台栏杆（外法向 +X）：靠墙侧 x=0 中间格不应被栏杆封死
        java.util.Set<net.minecraft.util.math.BlockPos> slab = new java.util.HashSet<>();
        for (int x = 0; x <= 1; x++) {
            for (int z = 0; z <= 2; z++) {
                slab.add(new net.minecraft.util.math.BlockPos(x, 4, z));
            }
        }
        var res = new com.plot.plugin.building.generation.BuildingGenerationResult();
        com.plot.plugin.building.generation.component.WallAttachmentPlacer.placeRailingAround(
            res, slab, 5, "minecraft:oak_fence",
            new com.plot.api.world.IBlockProjectionService() {
                @Override public String getBlockIdAt(net.minecraft.util.math.BlockPos p) { return "minecraft:air"; }
                @Override public boolean setBlockAt(net.minecraft.util.math.BlockPos p, String id) { return true; }
                @Override public com.plot.api.world.PlacementReadiness checkWorldModificationReadiness() {
                    return com.plot.api.world.PlacementReadiness.ok();
                }
            },
            new Vec2d(1, 0));
        assertFalse(res.placementRecords.containsKey(new net.minecraft.util.math.BlockPos(0, 5, 1)),
            "靠墙入口中格不应放置栏杆堵死门窗");
        assertTrue(res.placementRecords.containsKey(new net.minecraft.util.math.BlockPos(1, 5, 1)),
            "外侧临空边应放置栏杆");
    }

    @Test
    void orbitPreviewBoundsExcludeClearedAirAboveBuilding() {
        var b = com.plot.plugin.building.preset.BuildingPresetCatalog.find(
            com.plot.plugin.building.preset.BuildingPresetCatalog.APARTMENT_ID).createPreviewFootprint();
        var blocks = com.plot.plugin.building.ui.BuildingOrbitPreviewRenderer.voxelizeForPreview(b);
        var parts = com.plot.plugin.building.ui.BuildingOrbitPreviewRenderer.buildCulledParts(blocks);
        assertFalse(parts.isEmpty());

        int maxSolidY = blocks.entrySet().stream()
            .filter(e -> !"minecraft:air".equals(e.getValue().newBlockId))
            .mapToInt(e -> e.getKey().getY())
            .max().orElseThrow();
        int minSolidY = blocks.entrySet().stream()
            .filter(e -> !"minecraft:air".equals(e.getValue().newBlockId))
            .mapToInt(e -> e.getKey().getY())
            .min().orElseThrow();

        // 计算可见体素包围盒，不应受上方场地清理空气方块（minecraft:air）拉高
        float partMinY = Float.POSITIVE_INFINITY;
        float partMaxY = Float.NEGATIVE_INFINITY;
        for (var p : parts) {
            partMinY = Math.min(partMinY, p.y0());
            partMaxY = Math.max(partMaxY, p.y1());
        }
        assertEquals(minSolidY, partMinY, 1.0f);
        assertEquals(maxSolidY + 1f, partMaxY, 1.0f);
    }
}
