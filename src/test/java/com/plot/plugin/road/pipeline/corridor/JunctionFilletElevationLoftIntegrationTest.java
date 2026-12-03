package com.plot.plugin.road.pipeline.corridor;

import com.plot.api.geometry.Vec2d;
import com.plot.core.command.BlockRecord;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.FilletArcSweep;
import com.plot.plugin.road.JunctionGeometryResult;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.RoadTerrainClearanceUtils;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.terrain.RoadTerrainStyle;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JunctionFilletElevationLoftIntegrationTest {

    @Test
    void filletGoreLoftsBetweenOwnerScopedCurbElevations() {
        // 正交街角：锐点(2,2)，切点(2,6)/(6,2)，圆心(6,6)
        Vec2d center = new Vec2d(6, 6);
        Vec2d tStart = new Vec2d(2, 6);
        Vec2d tEnd = new Vec2d(6, 2);
        double sweep = FilletArcSweep.resolveShort(center, tStart, tEnd);
        JunctionGeometryResult.FilletCorner fillet = new JunctionGeometryResult.FilletCorner(
            center, tStart, tEnd, 4.0, Math.PI / 2.0, sweep);

        RoadNetwork network = orthogonalApproaches();
        RoadEdge ns = edgeToward(network, new Vec2d(0, 40));
        RoadEdge ew = edgeToward(network, new Vec2d(40, 0));

        // 北向路缘只挂在 NS；东向只挂在 EW —— 禁止串用邻路 ±2 格
        RoadGenerationResult nsResult = new RoadGenerationResult(0);
        for (int z = 2; z <= 14; z++) {
            putRoad(nsResult, 2, z, 64);
        }
        RoadGenerationResult ewResult = new RoadGenerationResult(0);
        for (int x = 2; x <= 14; x++) {
            putRoad(ewResult, x, 2, 72);
        }
        // 污染列：若未按 owner 隔离，北缘会误读到东缘高程
        putRoad(ewResult, 2, 4, 90);
        putRoad(ewResult, 2, 5, 90);
        putRoad(nsResult, 4, 2, 40);
        putRoad(nsResult, 5, 2, 40);

        Map<String, RoadGenerationResult> edgeResults = new HashMap<>();
        edgeResults.put(ns.getId(), nsResult);
        edgeResults.put(ew.getId(), ewResult);

        RoadTerrainClearanceUtils.BlockColumnResolver columns =
            new RoadTerrainClearanceUtils.BlockColumnResolver() {
                @Override
                public int worldX(Vec2d planPoint) {
                    return (int) Math.floor(planPoint.x);
                }

                @Override
                public int worldZ(Vec2d planPoint) {
                    return (int) Math.floor(planPoint.y);
                }
            };

        JunctionFilletElevationLoft loft = JunctionFilletElevationLoft.build(
            List.of(fillet),
            edgeResults,
            List.copyOf(network.getEdges().values()),
            network,
            columns,
            64);

        Vec2d nearNorthCurb = new Vec2d(2.4, 3.5);
        Vec2d nearEastCurb = new Vec2d(3.5, 2.4);
        Vec2d midGore = new Vec2d(2.8, 2.8);

        assertTrue(loft.isFilletGore(nearNorthCurb), "sample must sit in gore");
        assertTrue(loft.isFilletGore(nearEastCurb), "sample must sit in gore");
        assertTrue(loft.isFilletGore(midGore), "mid sample must sit in gore");

        int yN = loft.surfaceY(nearNorthCurb);
        int yE = loft.surfaceY(nearEastCurb);
        int yM = loft.surfaceY(midGore);
        assertTrue(yN <= yM && yM <= yE,
            "loft Y should rise from north curb toward east curb; yN=" + yN + " yM=" + yM + " yE=" + yE);
        assertTrue(yE > yN, "elevation span across fillet should be visible; span=" + (yE - yN));
        assertTrue(yN <= 66, "north curb must not absorb east pollution Y=90; yN=" + yN);
        assertTrue(yE >= 66, "east curb must not absorb north pollution Y=40; yE=" + yE);
        assertEquals(64, loft.surfaceY(new Vec2d(0, 0)), "core/outside gore stays junctionY");
        // Switch only the overlay on every approach anchor. Raised tracks and
        // foreign marking material at the same XZ must never establish a road Y.
        for (var entry : edgeResults.entrySet()) {
            var result = entry.getValue();
            for (var pos : List.copyOf(result.placementRecords.keySet())) {
                result.recordExpectedRoadSurface(new ExpectedRoadSurface(
                    pos, "minecraft:stone", RoadSolidLayer.ROAD, entry.getKey()));
                result.recordPlacementOverride(pos, "minecraft:air", "minecraft:yellow_concrete");
                result.placementLayers.put(pos, RoadSolidLayer.MARKING);
                result.recordSurfaceOverlayAuthorization(new SurfaceOverlayAuthorization(
                    pos, RoadSolidLayer.MARKING, "minecraft:yellow_concrete", entry.getKey(),
                    RoadSolidLayer.ROAD, entry.getKey()));
                result.recordPlacementOverride(pos.up(2), "minecraft:air", "minecraft:rail");
                result.placementLayers.put(pos.up(2), RoadSolidLayer.MARKING);
                int dy = 3;
                for (var layer : List.of(RoadSolidLayer.SIDEWALK, RoadSolidLayer.SHOULDER,
                        RoadSolidLayer.BIKE_LANE, RoadSolidLayer.MEDIAN)) {
                    var foreign = pos.up(dy++);
                    result.recordExpectedRoadSurface(new ExpectedRoadSurface(
                        foreign, "minecraft:stone", layer, entry.getKey()));
                    result.recordPlacementOverride(foreign, "minecraft:air", "minecraft:yellow_concrete");
                    result.placementLayers.put(foreign, RoadSolidLayer.MARKING);
                    result.recordSurfaceOverlayAuthorization(new SurfaceOverlayAuthorization(
                        foreign, RoadSolidLayer.MARKING, "minecraft:yellow_concrete", entry.getKey(), layer, entry.getKey()));
                }
            }
        }
        var marked = JunctionFilletElevationLoft.build(
            List.of(fillet), edgeResults, List.copyOf(network.getEdges().values()), network, columns, 64);
        for (double x = 1.75; x <= 6.5; x += 0.25) {
            for (double z = 1.75; z <= 6.5; z += 0.25) {
                var point = new Vec2d(x, z);
                assertEquals(loft.isFilletGore(point), marked.isFilletGore(point));
                assertEquals(loft.surfaceY(point), marked.surfaceY(point), () -> "overlay at " + point);
            }
        }

    }

    @Test
    void sameHeightApproachesKeepFlatFilletInPreview() {
        RoadSystemConfig config = new RoadSystemConfig("fillet-loft-flat");
        config.setTerrainStyle(RoadTerrainStyle.SMOOTH);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setIncludeSlopeBatter(false);
        config.setDefaultCornerRadius(6.0f);
        config.setRoadWidth(7);
        config.setSelectedMaterial("minecraft:white_concrete");

        RoadNetwork network = new RoadNetwork();
        Road ns = network.createRoad("ns");
        ns.setWidth(7);
        Road ew = network.createRoad("ew");
        ew.setWidth(7);
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setManualElevation(64.0);
        junction.setCornerRadius(6.0);
        for (Vec2d p : List.of(new Vec2d(0, 40), new Vec2d(0, -40), new Vec2d(40, 0), new Vec2d(-40, 0))) {
            RoadNode leaf = network.createNode(p);
            leaf.setManualElevation(64.0);
            Road road = Math.abs(p.x) > Math.abs(p.y) ? ew : ns;
            network.createEdge(junction.getId(), leaf.getId(),
                List.of(junction.getPosition(), leaf.getPosition()), road.getId());
        }

        TerrainSampler flat = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d point) {
                return 64;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= 64;
            }
        };

        RoadNetworkGenerator.PreviewResult preview = new RoadNetworkGenerator(
            new RoadGenerator(config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()))
            .generatePreview(network, flat);

        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;
        int filletCells = 0;
        for (var blocks : preview.networkResult().getJunctionResults().values()) {
            for (var primitive : blocks.getSolids().primitives()) {
                if (primitive.layer() != RoadSolidLayer.ROAD) {
                    continue;
                }
                double x = Math.abs(primitive.planPoint().x);
                double z = Math.abs(primitive.planPoint().y);
                if (x >= 3.0 && z >= 3.0 && x <= 10.0 && z <= 10.0) {
                    filletCells++;
                    minY = Math.min(minY, primitive.elevation());
                    maxY = Math.max(maxY, primitive.elevation());
                }
            }
        }
        assertTrue(filletCells >= 4, "expected curb-return ROAD cells; found=" + filletCells);
        assertEquals(minY, maxY, "same-height approaches keep fillet flat; " + minY + ".." + maxY);
    }

    private static RoadNetwork orthogonalApproaches() {
        RoadNetwork network = new RoadNetwork();
        Road nsRoad = network.createRoad("ns");
        nsRoad.setWidth(7);
        Road ewRoad = network.createRoad("ew");
        ewRoad.setWidth(7);
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        RoadNode north = network.createNode(new Vec2d(0, 40));
        RoadNode east = network.createNode(new Vec2d(40, 0));
        network.createEdge(junction.getId(), north.getId(),
            List.of(junction.getPosition(), north.getPosition()), nsRoad.getId());
        network.createEdge(junction.getId(), east.getId(),
            List.of(junction.getPosition(), east.getPosition()), ewRoad.getId());
        return network;
    }

    private static RoadEdge edgeToward(RoadNetwork network, Vec2d leaf) {
        return network.getEdges().values().stream()
            .filter(edge -> {
                RoadNode start = network.getNode(edge.getStartNodeId());
                RoadNode end = network.getNode(edge.getEndNodeId());
                return (start != null && start.getPosition().distance(leaf) < 1.0)
                    || (end != null && end.getPosition().distance(leaf) < 1.0);
            })
            .findFirst()
            .orElseThrow();
    }

    private static void putRoad(RoadGenerationResult result, int x, int z, int y) {
        BlockPos pos = new BlockPos(x, y, z);
        result.placementRecords.put(pos, new BlockRecord(pos, "minecraft:air", "minecraft:stone"));
        result.placementLayers.put(pos, RoadSolidLayer.ROAD);
    }
}
