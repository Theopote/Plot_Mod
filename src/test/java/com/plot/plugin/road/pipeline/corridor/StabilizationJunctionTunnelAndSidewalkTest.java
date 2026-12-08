package com.plot.plugin.road.pipeline.corridor;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.IBlockProjectionService;
import com.plot.api.world.PlacementReadiness;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidMaterialPriority;
import com.plot.plugin.road.solid.RoadSolidModel;
import com.plot.plugin.road.solid.RoadVoxelRasterizer;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 稳定化回归测试：
 * 1. 路口清障空气不得抹除无广场列的边路 SIDEWALK/BIKE_LANE，且清理广场上方悬空过渡格时同步作废参与边期望；
 * 2. 半露天山地洞口路口允许连通性校验穿过自然无遮挡露天空气，同时真实衬砌/岩柱阻断仍严格报 disconnectedTunnel。
 */
class StabilizationJunctionTunnelAndSidewalkTest {

    private static final IBlockProjectionService AIR_PROJECTION = new IBlockProjectionService() {
        @Override public String getBlockIdAt(BlockPos pos) { return "minecraft:air"; }
        @Override public boolean setBlockAt(BlockPos pos, String blockId) { return true; }
        @Override public PlacementReadiness checkWorldModificationReadiness() { return PlacementReadiness.ok(); }
    };

    @Test
    void junctionClearancePreservesEdgeSidewalkAndRevokesSupersededOverhangAbovePlaza() {
        RoadGenerationResult aggregate = new RoadGenerationResult(0.0);
        BlockPos outerSidewalk = new BlockPos(10, 65, 10);
        BlockPos overhangSidewalk = new BlockPos(11, 66, 10);

        // 模拟边路已合并的 SIDEWALK 铺装与期望
        aggregate.recordPlacementByLayerPriority(
            outerSidewalk, "minecraft:air", "minecraft:stone_brick_slab",
            RoadSolidLayer.SIDEWALK, RoadSolidMaterialPriority.DEFAULT);
        aggregate.recordExpectedRoadSurface(new ExpectedRoadSurface(
            outerSidewalk, "minecraft:stone_brick_slab", RoadSolidLayer.SIDEWALK, "edge-1"));

        aggregate.recordPlacementByLayerPriority(
            overhangSidewalk, "minecraft:air", "minecraft:stone_brick_slab",
            RoadSolidLayer.SIDEWALK, RoadSolidMaterialPriority.DEFAULT);
        aggregate.recordExpectedRoadSurface(new ExpectedRoadSurface(
            overhangSidewalk, "minecraft:stone_brick_slab", RoadSolidLayer.SIDEWALK, "edge-1"));

        // 路口仅在 (11, 65, 10) 铺设广场路面，但在 (10, 65, 10) 与 (11, 66, 10) 均发射 TUNNEL 清障空气
        RoadSolidModel junctionSolids = new RoadSolidModel();
        junctionSolids.add(new Vec2d(11.0, 10.0), 65, RoadSolidLayer.ROAD, "minecraft:gray_concrete");
        junctionSolids.add(new Vec2d(10.0, 10.0), 65, RoadSolidLayer.TUNNEL,
            "minecraft:air", RoadSolidMaterialPriority.CLEARANCE);
        junctionSolids.add(new Vec2d(11.0, 10.0), 66, RoadSolidLayer.TUNNEL,
            "minecraft:air", RoadSolidMaterialPriority.CLEARANCE);

        RoadVoxelRasterizer.flushJunctionSolids(
            aggregate,
            junctionSolids,
            IdentityCoordinateService.INSTANCE,
            AIR_PROJECTION,
            "minecraft:gray_concrete",
            "minecraft:stone_brick_slab",
            "minecraft:white_concrete",
            Set.of(),
            Set.of("edge-1"));

        // 无广场列 (10, 65, 10)：边路人行道完整保留
        assertEquals("minecraft:stone_brick_slab", aggregate.placementRecords.get(outerSidewalk).newBlockId);
        assertEquals(RoadSolidLayer.SIDEWALK, aggregate.placementLayers.get(outerSidewalk));

        // 广场上方悬空列 (11, 66, 10)：被清为空气且参与边陈旧期望已作废
        assertEquals("minecraft:air", aggregate.placementRecords.get(overhangSidewalk).newBlockId);
        assertFalse(aggregate.expectedRoadSurfaces.containsKey(overhangSidewalk));

        FinalPlacementAcceptanceValidator.Report report = FinalPlacementAcceptanceValidator.validate(aggregate);
        assertEquals(0, report.missingRoadSurfaceCount());
        assertEquals(0, report.wrongElevationCount());
        assertEquals(0, report.wrongMaterialOrLayerCount());
    }

    @Test
    void hillsideOpenAirPlazaConnectsTwoTunnelPortalsWhileSolidBlockingWallStillFails() {
        // 路口足迹 [0..4, 0..2]，两端 x=0 和 x=4 为地下隧道洞口（surfaceY=88），中间 x=1..3 为露天广场（surfaceY=76）
        TerrainSampler hillsideTerrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d planPoint) {
                int x = (int) Math.floor(planPoint.x);
                return (x <= 0 || x >= 4) ? 88 : 76;
            }

            @Override
            public boolean isSolidBlock(int worldX, int y, int worldZ) {
                int surf = (worldX <= 0 || worldX >= 4) ? 88 : 76;
                return y <= surf;
            }
        };

        List<Vec2d> footprint = List.of(
            new Vec2d(-0.5, -0.5),
            new Vec2d(4.5, -0.5),
            new Vec2d(4.5, 2.5),
            new Vec2d(-0.5, 2.5));
        TunnelPortalSeed seedA = new TunnelPortalSeed("edge-a", new BlockPos(0, 79, 1));
        TunnelPortalSeed seedB = new TunnelPortalSeed("edge-b", new BlockPos(4, 79, 1));
        JunctionValidationManifest manifest = new JunctionValidationManifest(
            "node-hillside",
            List.of(),
            List.of(),
            List.of(seedA, seedB),
            footprint,
            78,
            null,
            78,
            82);

        RoadGenerationResult aggregate = new RoadGenerationResult(0.0);
        // 仅在地下洞口两端写有 TUNNEL 空气；中间露天广场 x=1..3 保持自然露天（无 TUNNEL 空气写入）
        for (int y = 79; y <= 81; y++) {
            aggregate.recordPlacementByLayerPriority(
                new BlockPos(0, y, 1), "minecraft:stone", "minecraft:air",
                RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.CLEARANCE);
            aggregate.recordPlacementByLayerPriority(
                new BlockPos(4, y, 1), "minecraft:stone", "minecraft:air",
                RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.CLEARANCE);
        }

        PlacementRecordColumnIndex index = PlacementRecordColumnIndex.build(aggregate);
        JunctionFinalVoxelValidator.PostMergeReport openReport = JunctionFinalVoxelValidator.validateNode(
            manifest, aggregate, index, null, IdentityCoordinateService.INSTANCE, hillsideTerrain);
        assertEquals(0, openReport.disconnectedTunnelComponents(),
            "Two tunnel portals separated by unobstructed natural open-air plaza must be connected");

        // 在露天广场中间放置实体阻断墙（x=2, y=78..82, z=0..2）后，必须严格检出 disconnectedTunnel = 1
        for (int z = 0; z <= 2; z++) {
            for (int y = 78; y <= 82; y++) {
                aggregate.recordPlacementOverride(new BlockPos(2, y, z), "minecraft:air", "minecraft:stone_bricks");
                aggregate.placementLayers.put(new BlockPos(2, y, z), RoadSolidLayer.TUNNEL);
            }
        }
        PlacementRecordColumnIndex blockedIndex = PlacementRecordColumnIndex.build(aggregate);
        JunctionFinalVoxelValidator.PostMergeReport blockedReport = JunctionFinalVoxelValidator.validateNode(
            manifest, aggregate, blockedIndex, null, IdentityCoordinateService.INSTANCE, hillsideTerrain);
        assertEquals(1, blockedReport.disconnectedTunnelComponents(),
            "Real solid wall blocking passage between portals must still fail with disconnectedTunnel=1");
    }

    @Test
    void authorizedLiningSurvivesSlopeAirRegardlessOfMergeOrderAndYieldsToConnectedOpenHeadroom() {
        BlockPos liningPos = new BlockPos(20, 74, 20);

        // 1) 反向合并顺序：先合并 SLOPE_EXCAVATION 空气边，再合并授权隧道衬砌边 -> 衬砌必须保留，不得报 missingLining
        RoadGenerationResult slopeEdge = new RoadGenerationResult(0.0);
        slopeEdge.edgeId = "edge-slope";
        slopeEdge.recordPlacementByLayerPriority(
            liningPos, "minecraft:stone", "minecraft:air",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.AIR, ClearancePurpose.SLOPE_EXCAVATION);

        RoadGenerationResult tunnelEdge = new RoadGenerationResult(0.0);
        tunnelEdge.edgeId = "edge-tunnel";
        tunnelEdge.recordPlacementOverride(liningPos, "minecraft:stone", "minecraft:stone_bricks");
        tunnelEdge.placementLayers.put(liningPos, RoadSolidLayer.TUNNEL);
        tunnelEdge.placementMaterialPriorities.put(liningPos, RoadSolidMaterialPriority.STRUCTURAL);
        tunnelEdge.recordExpectedTunnelLining(liningPos);

        RoadGenerationResult aggregateSlopeFirst = new RoadGenerationResult(0.0);
        aggregateSlopeFirst.mergeFrom(slopeEdge);
        aggregateSlopeFirst.mergeFrom(tunnelEdge);
        assertEquals("minecraft:stone_bricks", aggregateSlopeFirst.placementRecords.get(liningPos).newBlockId);
        assertEquals(0, TunnelFinalVoxelValidator.countMissingTunnelLiningExact(aggregateSlopeFirst),
            "Authorized tunnel lining must override prior SLOPE_EXCAVATION air without missingLining");

        // 2) 同路口连通开敞边的 ROAD_HEADROOM 净空切开相邻隧道衬砌 -> 同步注销期望，不得误报 missingLining
        RoadGenerationResult openApproach = new RoadGenerationResult(0.0);
        openApproach.edgeId = "edge-open";
        openApproach.openRoadClearanceTops.put(new BlockPos(20, 70, 20), 75);
        openApproach.recordPlacementByLayerPriority(
            liningPos, "minecraft:stone", "minecraft:air",
            RoadSolidLayer.TUNNEL, RoadSolidMaterialPriority.CLEARANCE, ClearancePurpose.ROAD_HEADROOM);

        RoadGenerationResult aggregateConnected = new RoadGenerationResult(0.0);
        aggregateConnected.sameTopologyScope = (pos, a, b) ->
            ("edge-open".equals(a) && "edge-tunnel".equals(b))
                || ("edge-tunnel".equals(a) && "edge-open".equals(b));
        aggregateConnected.mergeFrom(tunnelEdge);
        aggregateConnected.mergeFrom(openApproach);
        assertEquals("minecraft:air", aggregateConnected.placementRecords.get(liningPos).newBlockId);
        assertEquals(0, TunnelFinalVoxelValidator.countMissingTunnelLiningExact(aggregateConnected),
            "Same-scope open-road headroom clearing portal/junction lining must revoke lining expectation");

        // 3) 非同路口独立道路的 ROAD_HEADROOM 空气打穿他路衬砌 -> 仍须严格检出 missingLining=1
        RoadGenerationResult aggregateUnrelated = new RoadGenerationResult(0.0);
        aggregateUnrelated.sameTopologyScope = (pos, a, b) -> false;
        aggregateUnrelated.mergeFrom(tunnelEdge);
        aggregateUnrelated.mergeFrom(openApproach);
        assertEquals(1, TunnelFinalVoxelValidator.countMissingTunnelLiningExact(aggregateUnrelated),
            "Unrelated road headroom must NOT silently revoke independent tunnel lining expectation");
    }
}
