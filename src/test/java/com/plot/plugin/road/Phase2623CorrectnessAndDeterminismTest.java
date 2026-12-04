package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.core.command.BlockRecord;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.benchmark.GenerationResultDigest;
import com.plot.plugin.road.benchmark.RoadBenchmarkHarness;
import com.plot.plugin.road.benchmark.RoadBenchmarkScenarioCatalog;
import com.plot.plugin.road.benchmark.RoadNetworkBenchmarkFactory;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadJunctionMarkingGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.RoadNetworkPreviewSession;
import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.pipeline.corridor.ColumnKey;
import com.plot.plugin.road.pipeline.corridor.JunctionCorridorTrim;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.station.RoadStationingReadCache;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.6.2.3 正确性遗留回归测试：
 * <ul>
 *   <li>PFC01：{@link GenerationResultDigest} 确定性摘要与具体坐标级 diff；</li>
 *   <li>PFC02：{@link RoadJunctionMarkingGenerator.MarkingSurfaceIndex} 在相连边/结果顺序交换时的确定性；</li>
 *   <li>PFC03：{@link RoadStationingReadCache} 会话级缓存生命周期与不可变隔离。</li>
 * </ul>
 */
class Phase2623CorrectnessAndDeterminismTest {

    @Test
    void pfc01GenerationResultDigestIsDeterministicAndReportsExactCoordDiffs() {
        var spec = RoadBenchmarkScenarioCatalog.findById("G01");
        RoadNetwork fixedNetwork = spec.networkSupplier().get();
        RoadGenerator gen = new RoadGenerator(
            spec.config(), IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        var runA = RoadBenchmarkHarness.generatePreview(fixedNetwork, gen, spec.terrain());
        var runB = RoadBenchmarkHarness.generatePreview(fixedNetwork, gen, spec.terrain());

        GenerationResultDigest digestA = GenerationResultDigest.capture(runA.aggregate());
        GenerationResultDigest digestB = GenerationResultDigest.capture(runB.aggregate());
        assertEquals(digestA.sha256(), digestB.sha256(), "identical inputs must yield identical digest");
        assertTrue(digestA.diff(digestB, 10).isEmpty());

        // Mutate one single block material and confirm exact world coordinate diff is reported.
        BlockPos mutatedPos = runB.aggregate().placementRecords.keySet().iterator().next();
        runB.aggregate().placementRecords.put(
            mutatedPos, new BlockRecord(mutatedPos, "minecraft:air", "minecraft:diamond_block"));
        GenerationResultDigest digestMutated = GenerationResultDigest.capture(runB.aggregate());
        assertNotEquals(digestA.sha256(), digestMutated.sha256());
        List<String> diffs = digestA.diff(digestMutated, 10);
        assertFalse(diffs.isEmpty());
        assertTrue(diffs.getFirst().contains("placement@(" + mutatedPos.getX() + "," + mutatedPos.getY() + "," + mutatedPos.getZ() + ")"),
            "diff must pinpoint exact world BlockPos: " + diffs);
    }

    @Test
    void pfc02MarkingSurfaceIndexIsOrderIndependentAcrossPeerLayersAndMaterials() {
        RoadNetwork network = new RoadNetwork();
        Road rA = network.createRoad("road-A");
        Road rB = network.createRoad("road-B");
        rA.setMaterial("minecraft:gray_concrete");
        rB.setMaterial("minecraft:black_concrete");
        RoadNode c = network.createNode(new Vec2d(0, 0));
        RoadNode n1 = network.createNode(new Vec2d(20, 0));
        RoadNode n2 = network.createNode(new Vec2d(10, 17)); // skewed junction
        RoadEdge edgeA = network.createEdge(c.getId(), n1.getId(), List.of(c.getPosition(), n1.getPosition()), rA.getId());
        RoadEdge edgeB = network.createEdge(c.getId(), n2.getId(), List.of(c.getPosition(), n2.getPosition()), rB.getId());

        BlockPos overlapSidewalkShoulder = new BlockPos(2, 64, 1);
        BlockPos overlapBikeRoad = new BlockPos(3, 64, 0);
        BlockPos overlapSameLayer = new BlockPos(4, 64, 0);
        BlockPos overlapDiffElevationLow = new BlockPos(5, 64, 0);
        BlockPos overlapDiffElevationHigh = new BlockPos(5, 72, 0);

        RoadGenerationResult resA = new RoadGenerationResult(20);
        putSurface(resA, overlapSidewalkShoulder, "minecraft:stone_bricks", RoadSolidLayer.SIDEWALK);
        putSurface(resA, overlapBikeRoad, "minecraft:red_terracotta", RoadSolidLayer.BIKE_LANE);
        putSurface(resA, overlapSameLayer, "minecraft:gray_concrete", RoadSolidLayer.SHOULDER);
        putSurface(resA, overlapDiffElevationLow, "minecraft:gray_concrete", RoadSolidLayer.ROAD);

        RoadGenerationResult resB = new RoadGenerationResult(20);
        putSurface(resB, overlapSidewalkShoulder, "minecraft:coarse_dirt", RoadSolidLayer.SHOULDER);
        putSurface(resB, overlapBikeRoad, "minecraft:black_concrete", RoadSolidLayer.ROAD);
        putSurface(resB, overlapSameLayer, "minecraft:black_concrete", RoadSolidLayer.SHOULDER);
        putSurface(resB, overlapDiffElevationHigh, "minecraft:black_concrete", RoadSolidLayer.ROAD);

        Map<String, RoadGenerationResult> mapAB = new LinkedHashMap<>();
        mapAB.put(edgeA.getId(), resA);
        mapAB.put(edgeB.getId(), resB);

        Map<String, RoadGenerationResult> mapBA = new LinkedHashMap<>();
        mapBA.put(edgeB.getId(), resB);
        mapBA.put(edgeA.getId(), resA);

        RoadGenerator gen = new RoadGenerator(
            RoadBenchmarkHarness.benchmarkConfig(),
            IdentityCoordinateService.INSTANCE,
            BlockProjectionHandler.getInstance());

        var idxAB = RoadJunctionMarkingGenerator.MarkingSurfaceIndex.build(
            null, gen, mapAB, List.of(edgeA, edgeB), true);
        var idxBA = RoadJunctionMarkingGenerator.MarkingSurfaceIndex.build(
            null, gen, mapBA, List.of(edgeB, edgeA), true);

        // Sidewalk vs Shoulder -> Shoulder wins regardless of order
        var s1AB = idxAB.find(new ColumnKey(2, 1), RoadJunctionMarkingGenerator.SurfaceRule.OVERLAY_HOST, 64, null).orElseThrow();
        var s1BA = idxBA.find(new ColumnKey(2, 1), RoadJunctionMarkingGenerator.SurfaceRule.OVERLAY_HOST, 64, null).orElseThrow();
        assertEquals(RoadSolidLayer.SHOULDER, s1AB.layer());
        assertEquals(s1AB.layer(), s1BA.layer());

        // Bike lane vs Road -> Road wins regardless of order
        var s2AB = idxAB.find(new ColumnKey(3, 0), RoadJunctionMarkingGenerator.SurfaceRule.OVERLAY_HOST, 64, null).orElseThrow();
        var s2BA = idxBA.find(new ColumnKey(3, 0), RoadJunctionMarkingGenerator.SurfaceRule.OVERLAY_HOST, 64, null).orElseThrow();
        assertEquals(RoadSolidLayer.ROAD, s2AB.layer());
        assertEquals(s2AB.layer(), s2BA.layer());

        // Same layer overlap -> deterministic regardless of order
        var s3AB = idxAB.find(new ColumnKey(4, 0), RoadJunctionMarkingGenerator.SurfaceRule.OVERLAY_HOST, 64, null).orElseThrow();
        var s3BA = idxBA.find(new ColumnKey(4, 0), RoadJunctionMarkingGenerator.SurfaceRule.OVERLAY_HOST, 64, null).orElseThrow();
        assertEquals(s3AB.layer(), s3BA.layer());
        assertEquals(s3AB.position(), s3BA.position());

        // Different elevations -> preferred Y selects exact level regardless of order
        var s4LowAB = idxAB.find(new ColumnKey(5, 0), RoadJunctionMarkingGenerator.SurfaceRule.ROAD_ONLY, 64, null).orElseThrow();
        var s4LowBA = idxBA.find(new ColumnKey(5, 0), RoadJunctionMarkingGenerator.SurfaceRule.ROAD_ONLY, 64, null).orElseThrow();
        assertEquals(64, s4LowAB.y());
        assertEquals(s4LowAB.y(), s4LowBA.y());

        var s4HighAB = idxAB.find(new ColumnKey(5, 0), RoadJunctionMarkingGenerator.SurfaceRule.ROAD_ONLY, 72, null).orElseThrow();
        var s4HighBA = idxBA.find(new ColumnKey(5, 0), RoadJunctionMarkingGenerator.SurfaceRule.ROAD_ONLY, 72, null).orElseThrow();
        assertEquals(72, s4HighAB.y());
        assertEquals(s4HighAB.y(), s4HighBA.y());
    }

    @Test
    void pfc03SessionCacheIsScopedToSnapshotAndReflectsEditsAcrossSessions() {
        RoadNetwork network = RoadNetworkBenchmarkFactory.gridNetwork(3, 3);
        RoadSystemConfig config = RoadBenchmarkHarness.benchmarkConfig();
        RoadGenerator generator = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        RoadNetworkGenerator networkGenerator = new RoadNetworkGenerator(generator);
        FlatTerrainSampler terrain = new FlatTerrainSampler(64);

        // Session 1: baseline width & corner radius
        RoadNetworkPreviewSession s1 = networkGenerator.beginPreviewSession(network, terrain);
        networkGenerator.preparePreviewSession(s1);
        try (var ignored = s1.stationingCache().activate()) {
            RoadNode junction = RoadNetworkBenchmarkFactory.junctionNodes(s1.generationNetwork(), 3).getFirst();
            RoadEdge edge = s1.generationNetwork().getEdge(junction.getConnectedEdgeIds().iterator().next());
            var section = com.plot.plugin.road.model.RoadModelUtils.resolveCrossSection(
                s1.generationNetwork(), edge, config);
            var trim1 = JunctionCorridorTrim.forEdge(
                s1.generationNetwork(), edge, section, config, 1.0, IdentityCoordinateService.INSTANCE);
            var trim2 = JunctionCorridorTrim.forEdge(
                s1.generationNetwork(), edge, section, config, 1.0, IdentityCoordinateService.INSTANCE);
            assertEquals(trim1.worldFootprint().paveColumns(), trim2.worldFootprint().paveColumns(),
                "same session must return identical cached trim footprint");
        }
        GenerationResultDigest digestBefore = GenerationResultDigest.capture(
            networkGenerator.generatePreview(network, terrain).aggregate());

        // Modify road width & junction corner radius on live network; cancel/abandon s1 and start s2.
        for (Road road : network.getRoads().values()) {
            road.setWidth(9);
        }
        for (RoadNode j : RoadNetworkBenchmarkFactory.junctionNodes(network, 3)) {
            j.setCornerRadius(6.0);
            j.setManualElevation(65.0, ManualElevationOrigin.USER);
        }
        GenerationResultDigest digestAfter = GenerationResultDigest.capture(
            networkGenerator.generatePreview(network, terrain).aggregate());
        assertNotEquals(digestBefore.sha256(), digestAfter.sha256(),
            "new session after width/corner/elevation edits must not reuse stale session cache");
    }

    private static void putSurface(RoadGenerationResult res, BlockPos pos, String blockId, RoadSolidLayer layer) {
        res.placementRecords.put(pos, new BlockRecord(pos, "minecraft:air", blockId));
        res.placementLayers.put(pos, layer);
    }
}
