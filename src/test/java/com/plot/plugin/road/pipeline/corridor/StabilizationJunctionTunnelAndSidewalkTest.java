package com.plot.plugin.road.pipeline.corridor;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.IBlockProjectionService;
import com.plot.api.world.PlacementReadiness;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidMaterialPriority;
import com.plot.plugin.road.solid.RoadSolidModel;
import com.plot.plugin.road.solid.RoadVoxelRasterizer;
import com.plot.plugin.road.terrain.RoadTerrainStyle;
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

    /**
     * 立交下穿隧道 + 上跨斜坡桥梁：
     * <ul>
     *   <li>下穿隧道的洞腔/衬砌/封顶/灯具必须受立交桥底净空上限约束，不得穿入上跨桥面板与路面标线</li>
     *   <li>上跨桥梁纵坡在交叉区边缘略微下坡（deck = Y-1）时，也不得残留 unclearedCavity / missingLining / disconnectedTunnel</li>
     * </ul>
     */
    @Test
    void gradeSeparatedTunnelUnderSlopingBridgeHasZeroCavityLiningAndConnectivityFailures() {
        RoadSystemConfig config = new RoadSystemConfig("stab-gs-tunnel-bridge");
        config.setTerrainStyle(RoadTerrainStyle.SMOOTH);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setDefaultCrossingClearance(6.0);
        config.setMaxSlope(25.0f);

        RoadNetwork network = new RoadNetwork();
        Road underpass = network.createRoad("underpass");
        Road overpass = network.createRoad("overpass");

        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setManualElevation(91.0);
        RoadNode north = network.createNode(new Vec2d(0, 48));
        north.setManualElevation(91.0);
        RoadNode south = network.createNode(new Vec2d(0, -48));
        south.setManualElevation(91.0);

        RoadNode east = network.createNode(new Vec2d(48, 0));
        east.setManualElevation(90.0);
        RoadNode west = network.createNode(new Vec2d(-48, 0));
        west.setManualElevation(103.0);

        network.createEdge(junction.getId(), north.getId(),
            List.of(junction.getPosition(), north.getPosition()), underpass.getId());
        network.createEdge(junction.getId(), south.getId(),
            List.of(junction.getPosition(), south.getPosition()), underpass.getId());
        network.createEdge(junction.getId(), east.getId(),
            List.of(junction.getPosition(), east.getPosition()), overpass.getId());
        network.createEdge(junction.getId(), west.getId(),
            List.of(junction.getPosition(), west.getPosition()), overpass.getId());
        assertTrue(network.setNodeGradeSeparation(junction.getId(), true, overpass.getId(), 6.0));

        // 模拟山地丘陵：南北下穿路线在山体中（Y=104），交叉口附近东西向坡度使自然地表在 [86, 104] 间变化
        TerrainSampler mountainTerrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d point) {
                if (point == null) {
                    return 91;
                }
                if (point.x > 16.0) {
                    return 86;
                }
                if (point.x < 4.0) {
                    return 103;
                }
                // 中心 (0,0) 地表 Y=103，确保两下穿进口在交叉口处均为 TUNNEL 族，东侧逐渐降至 86
                double t = (point.x - 4.0) / 12.0;
                return (int) Math.round(103.0 - t * 17.0);
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= sampleSurfaceY(new Vec2d(x, z));
            }
        };

        RoadGenerator generator = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        RoadNetworkGenerator networkGenerator = new RoadNetworkGenerator(generator);
        RoadNetworkGenerator.PreviewResult preview = networkGenerator.generatePreview(network, mountainTerrain);
        RoadGenerationResult aggregate = preview.aggregate();
        assertNotNull(aggregate);
        assertFalse(aggregate.expectedTunnelCavity.isEmpty(), "Lower road must actually generate tunnel cavity");
        assertFalse(aggregate.expectedTunnelLining.isEmpty(), "Lower road must actually generate tunnel lining");

        List<String> errors = preview.networkResult().getErrors();
        assertEquals(0, aggregate.unclearedTunnelCavityCount,
            "Grade-separated tunnel under sloping bridge must not leave uncleared cavity; errors=" + errors);
        assertEquals(0, aggregate.missingTunnelLiningCount,
            "Grade-separated tunnel under sloping bridge must not report missing lining; errors=" + errors);
        assertTrue(errors.stream().noneMatch(e -> e.contains("disconnectedTunnel=1")
                || e.contains("missingLining=")),
            "Must have no tunnel connectivity or overburden missingLining errors; errors=" + errors);
    }

    /**
     * 斜交 35° 立交下穿隧道 + 较陡纵坡上跨桥（桥面在交叉边缘跌至 Y=96，桥底板 BRIDGE 落到 Y=95）：
     * 验证下穿隧道洞腔/衬砌既不会穿入上跨桥面，也不会因桥底板局部低 1 格而误报 unclearedCavity / missingLining / disconnectedTunnel。
     */
    @Test
    void skewedGradeSeparatedTunnelUnderSteepSlopingBridgeReconcilesCleanly() {
        RoadSystemConfig config = new RoadSystemConfig("stab-skew-gs-tunnel-bridge");
        config.setTerrainStyle(RoadTerrainStyle.SMOOTH);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setDefaultCrossingClearance(6.0);
        config.setMaxSlope(30.0f);

        RoadNetwork network = new RoadNetwork();
        Road underpass = network.createRoad("underpass");
        Road overpass = network.createRoad("overpass");

        double skew = Math.toRadians(35.0);
        Vec2d pNorth = new Vec2d(0, 48);
        Vec2d pSouth = new Vec2d(0, -48);
        Vec2d pEast = new Vec2d(48 * Math.cos(skew), 48 * Math.sin(skew));
        Vec2d pWest = new Vec2d(-48 * Math.cos(skew), -48 * Math.sin(skew));

        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setManualElevation(91.0);
        RoadNode north = network.createNode(pNorth);
        north.setManualElevation(92.0);
        RoadNode south = network.createNode(pSouth);
        south.setManualElevation(90.0);

        RoadNode east = network.createNode(pEast);
        east.setManualElevation(85.0);
        RoadNode west = network.createNode(pWest);
        west.setManualElevation(109.0);

        network.createEdge(junction.getId(), north.getId(),
            List.of(junction.getPosition(), north.getPosition()), underpass.getId());
        network.createEdge(junction.getId(), south.getId(),
            List.of(junction.getPosition(), south.getPosition()), underpass.getId());
        network.createEdge(junction.getId(), east.getId(),
            List.of(junction.getPosition(), east.getPosition()), overpass.getId());
        network.createEdge(junction.getId(), west.getId(),
            List.of(junction.getPosition(), west.getPosition()), overpass.getId());
        assertTrue(network.setNodeGradeSeparation(junction.getId(), true, overpass.getId(), 6.0));

        // 整个下穿区域覆盖在 Y=103 山体下，东侧桥头落到 Y=84
        TerrainSampler hillTerrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d point) {
                if (point == null) {
                    return 91;
                }
                if (point.x > 18.0) {
                    return 84;
                }
                if (point.x < 6.0) {
                    return 103;
                }
                double t = (point.x - 6.0) / 12.0;
                return (int) Math.round(103.0 - t * 19.0);
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= sampleSurfaceY(new Vec2d(x, z));
            }
        };

        RoadGenerator generator = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        RoadNetworkGenerator networkGenerator = new RoadNetworkGenerator(generator);
        RoadNetworkGenerator.PreviewResult preview = networkGenerator.generatePreview(network, hillTerrain);
        RoadGenerationResult aggregate = preview.aggregate();
        assertNotNull(aggregate);
        assertFalse(aggregate.expectedTunnelCavity.isEmpty(), "Lower road must generate tunnel cavity");
        assertFalse(aggregate.expectedTunnelLining.isEmpty(), "Lower road must generate tunnel lining");

        List<String> errors = preview.networkResult().getErrors();
        assertEquals(0, aggregate.unclearedTunnelCavityCount,
            "Skewed GS tunnel under steep sloping bridge must have 0 unclearedCavity; errors=" + errors);
        List<String> missingSamples = aggregate.expectedTunnelLining.stream()
            .filter(pos -> TunnelFinalVoxelValidator.isMissingLiningHole(aggregate, pos))
            .limit(8)
            .map(pos -> {
                var rec = aggregate.placementRecords.get(pos);
                var layer = aggregate.placementLayers.get(pos);
                var purpose = aggregate.placementClearancePurposes.get(pos);
                var owners = aggregate.expectedTunnelLiningOwners.get(pos);
                return pos.toShortString() + " block=" + (rec != null ? rec.newBlockId : "null")
                    + " layer=" + layer + " purpose=" + purpose + " owners=" + owners;
            })
            .toList();
        assertEquals(0, aggregate.missingTunnelLiningCount,
            "Skewed GS tunnel under steep sloping bridge must have 0 missingLining; samples=" + missingSamples
                + " errors=" + errors);
        assertTrue(errors.stream().noneMatch(e -> e.contains("disconnectedTunnel=1")
                || e.contains("missingLining=")),
            "Skewed GS must have no tunnel connectivity or overburden missingLining errors; errors=" + errors);
    }

    /**
     * 立交斜坡桥底板（y >= underpassY + 3）精确撤销同立交下穿边洞腔/衬砌期望；
     * 过低桥面（y < underpassY + 3）与无关道路碰撞仍严格拦截。
     */
    @Test
    void gradeSeparatedOverpassDeckReconciliationRevokesSlopingDeckOnlyAndKeepsLowOrUnrelatedViolations() {
        RoadNetwork network = new RoadNetwork();
        Road underpass = network.createRoad("underpass");
        Road overpass = network.createRoad("overpass");
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        RoadNode n = network.createNode(new Vec2d(0, 30));
        RoadNode s = network.createNode(new Vec2d(0, -30));
        RoadNode e = network.createNode(new Vec2d(30, 0));
        RoadNode w = network.createNode(new Vec2d(-30, 0));
        var lowerEdge = network.createEdge(junction.getId(), n.getId(), List.of(junction.getPosition(), n.getPosition()), underpass.getId());
        network.createEdge(junction.getId(), s.getId(), List.of(junction.getPosition(), s.getPosition()), underpass.getId());
        var upperEdge = network.createEdge(junction.getId(), e.getId(), List.of(junction.getPosition(), e.getPosition()), overpass.getId());
        network.createEdge(junction.getId(), w.getId(), List.of(junction.getPosition(), w.getPosition()), overpass.getId());
        assertTrue(network.setNodeGradeSeparation(junction.getId(), true, overpass.getId(), 6.0));

        RoadSystemConfig config = new RoadSystemConfig("stab-reconcile-deck");
        RoadGenerator generator = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        var junctionBlocks = new com.plot.plugin.road.RoadJunctionGenerator(generator).generateJunction(
            junction, network, new com.plot.core.terrain.FlatTerrainSampler(91),
            java.util.Map.of(junction.getId(), 91), java.util.Map.of());

        RoadGenerationResult aggregate = new RoadGenerationResult(0.0);
        // 1) 合法斜坡桥底板 Y=95（上方 Y=96 为上跨 ROAD）：保留 3 格净高，应撤销下穿隧道洞腔期望
        BlockPos slopingDeckPos = new BlockPos(4, 95, 0);
        BlockPos slopingRoadPos = new BlockPos(4, 96, 0);
        aggregate.expectedTunnelCavity.add(slopingDeckPos);
        aggregate.expectedTunnelCavityOwners.put(slopingDeckPos, new java.util.LinkedHashSet<>(Set.of(lowerEdge.getId())));
        aggregate.recordExpectedRoadSurface(
            new ExpectedRoadSurface(slopingRoadPos, "minecraft:white_concrete", RoadSolidLayer.ROAD, upperEdge.getId()));
        aggregate.recordPlacementByLayerPriority(
            slopingDeckPos, "minecraft:stone", "minecraft:stone", RoadSolidLayer.BRIDGE, RoadSolidMaterialPriority.STRUCTURAL);

        // 2) 过低桥底板 Y=93（仅留 1 格净高 < 2）：不得撤销，仍须拦截
        BlockPos tooLowDeckPos = new BlockPos(2, 93, 0);
        BlockPos tooLowRoadPos = new BlockPos(2, 94, 0);
        aggregate.expectedTunnelCavity.add(tooLowDeckPos);
        aggregate.expectedTunnelCavityOwners.put(tooLowDeckPos, new java.util.LinkedHashSet<>(Set.of(lowerEdge.getId())));
        aggregate.recordExpectedRoadSurface(
            new ExpectedRoadSurface(tooLowRoadPos, "minecraft:white_concrete", RoadSolidLayer.ROAD, upperEdge.getId()));
        aggregate.recordPlacementByLayerPriority(
            tooLowDeckPos, "minecraft:stone", "minecraft:stone", RoadSolidLayer.BRIDGE, RoadSolidMaterialPriority.STRUCTURAL);

        // 3) 非本立交无关道路桥底板 Y=95：不得撤销，仍须拦截
        BlockPos unrelatedDeckPos = new BlockPos(10, 95, 10);
        BlockPos unrelatedRoadPos = new BlockPos(10, 96, 10);
        aggregate.expectedTunnelCavity.add(unrelatedDeckPos);
        aggregate.expectedTunnelCavityOwners.put(unrelatedDeckPos, new java.util.LinkedHashSet<>(Set.of(lowerEdge.getId())));
        aggregate.recordExpectedRoadSurface(
            new ExpectedRoadSurface(unrelatedRoadPos, "minecraft:white_concrete", RoadSolidLayer.ROAD, "unrelated-edge"));
        aggregate.recordPlacementByLayerPriority(
            unrelatedDeckPos, "minecraft:stone", "minecraft:stone", RoadSolidLayer.BRIDGE, RoadSolidMaterialPriority.STRUCTURAL);

        com.plot.plugin.road.pipeline.RoadGenerationResultAssembler.reconcileGradeSeparatedOverpassDeckExpectations(
            aggregate, network, java.util.Map.of(junction.getId(), junctionBlocks));

        assertFalse(aggregate.expectedTunnelCavity.contains(slopingDeckPos),
            "Sloping grade-separated overpass deck at Y=95 (>= underpassY+3) must reconcile lower tunnel cavity");
        assertTrue(aggregate.expectedTunnelCavity.contains(tooLowDeckPos),
            "Too-low overpass deck at Y=93 (< underpassY+3) must NOT be silently reconciled");
        assertTrue(aggregate.expectedTunnelCavity.contains(unrelatedDeckPos),
            "Unrelated road bridge deck must NOT be silently reconciled");
    }
}
