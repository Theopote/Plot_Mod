package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.alignment.PlanCenterlineSample;
import com.plot.plugin.road.alignment.RoadPlanGeometry;
import com.plot.plugin.road.benchmark.GenerationResultDigest;
import com.plot.plugin.road.benchmark.RoadBenchmarkHarness;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.RoadTopologyMode;
import com.plot.plugin.road.station.OrientedRoadSegment;
import com.plot.plugin.road.station.RoadStationing;
import com.plot.plugin.road.station.RoadStationingReadCache;
import com.plot.test.world.IdentityCoordinateService;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.3.3A 超长道路首次生成优化专项正确性与索引探针验收测试（LRA01–LRA03）。
 */
class Phase2633ALongRoadOptimizationTest {

    @Test
    void lra01EdgeSegmentIndexBuildsOncePerRoadAndVisitsO1EntriesPerLookup() {
        RoadNetwork net = new RoadNetwork();
        Road road = net.createRoad("long-road-200");
        int edgeCount = 200;
        List<RoadEdge> edges = new ArrayList<>(edgeCount);
        RoadNode prev = net.createNode(new Vec2d(0, 0));
        for (int i = 1; i <= edgeCount; i++) {
            RoadNode curr = net.createNode(new Vec2d(i * 10.0, 0));
            edges.add(net.createEdge(prev.getId(), curr.getId(), List.of(prev.getPosition(), curr.getPosition()), road.getId()));
            prev = curr;
        }

        RoadStationingReadCache cache = new RoadStationingReadCache(net);
        try (var ignored = cache.activate()) {
            for (RoadEdge edge : edges) {
                List<OrientedRoadSegment> slices = RoadStationing.orientedSegmentsForEdge(net, road, edge.getId());
                assertEquals(1, slices.size());
                assertEquals(edge.getId(), slices.getFirst().edgeId());
            }
            // Query a second pass to verify zero extra index builds
            for (RoadEdge edge : edges) {
                RoadStationing.orientedSegmentsForEdge(net, road, edge.getId());
            }
        }
        assertEquals(1L, cache.edgeSegmentIndexBuilds(), "Per-road edge-segment index must build EXACTLY once");
        assertEquals(edgeCount * 2L, cache.edgeSegmentLookups(), "Expected 2*N lookups");
        assertEquals(edgeCount * 2L, cache.edgeSegmentEntriesVisited(),
            "Each O(1) lookup must visit only its own slice(s), never scanning all N road segments");
    }

    @Test
    void lra01LoopInteriorSeamAndReversedStorageMatchUncachedBitForBit() {
        RoadNetwork net = new RoadNetwork();
        Road loop = net.createRoad("loop-seam-road");
        loop.setTopologyMode(RoadTopologyMode.LOOP);
        RoadNode n0 = net.createNode(new Vec2d(0, 0));
        RoadNode n1 = net.createNode(new Vec2d(40, 0));
        RoadNode n2 = net.createNode(new Vec2d(40, 40));
        RoadNode n3 = net.createNode(new Vec2d(0, 40));
        RoadEdge e0 = net.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), loop.getId());
        RoadEdge e1 = net.createEdge(n1.getId(), n2.getId(), List.of(n1.getPosition(), n2.getPosition()), loop.getId());
        // Intentionally reversed storage on e2 (n3 -> n2 instead of n2 -> n3)
        RoadEdge e2 = net.createEdge(n3.getId(), n2.getId(), List.of(n3.getPosition(), n2.getPosition()), loop.getId());
        RoadEdge e3 = net.createEdge(n3.getId(), n0.getId(), List.of(n3.getPosition(), n0.getPosition()), loop.getId());

        List<RoadEdge> allEdges = List.of(e0, e1, e2, e3);
        List<List<OrientedRoadSegment>> uncachedSlices = new ArrayList<>();
        for (RoadEdge e : allEdges) {
            uncachedSlices.add(RoadStationing.orientedSegmentsForEdge(net, loop, e.getId()));
        }

        RoadStationingReadCache cache = new RoadStationingReadCache(net);
        try (var ignored = cache.activate()) {
            for (int i = 0; i < allEdges.size(); i++) {
                List<OrientedRoadSegment> cached = RoadStationing.orientedSegmentsForEdge(net, loop, allEdges.get(i).getId());
                assertEquals(uncachedSlices.get(i), cached,
                    "Indexed LOOP slices (including reversed storage) must match uncached exactly");
            }
            assertEquals(1L, cache.edgeSegmentIndexBuilds());
        }
    }

    @Test
    void lra02CenterlineCacheSeparatesDifferentSampleSpacingsAndMatchesUncachedDigest() {
        RoadNetwork net = new RoadNetwork();
        Road road = net.createRoad("centerline-cache-road");
        road.setWidth(9);
        RoadNode prev = net.createNode(new Vec2d(0, 0));
        List<RoadEdge> edges = new ArrayList<>();
        for (int i = 1; i <= 25; i++) {
            RoadNode curr = net.createNode(new Vec2d(i * 12.0, (i % 3) * 4.0));
            edges.add(net.createEdge(prev.getId(), curr.getId(), List.of(prev.getPosition(), curr.getPosition()), road.getId()));
            prev = curr;
        }

        // Verify different sample spacings never collide in RoadStationingReadCache
        RoadStationingReadCache cache = new RoadStationingReadCache(net);
        try (var ignored = cache.activate()) {
            RoadEdge first = edges.getFirst();
            List<PlanCenterlineSample> fine = RoadPlanGeometry.resolveEdgeCenterlineSamples(net, first, 0.5);
            List<PlanCenterlineSample> coarse = RoadPlanGeometry.resolveEdgeCenterlineSamples(net, first, 4.0);
            assertNotEquals(fine.size(), coarse.size(), "Different sample spacings must not share cache entries");
            List<PlanCenterlineSample> fineAgain = RoadPlanGeometry.resolveEdgeCenterlineSamples(net, first, 0.5);
            assertSame(fine, fineAgain, "Identical (edgeId, spacing) must hit session centerline cache");
            assertEquals(1L, cache.centerlineCacheHits());
            assertEquals(2L, cache.centerlineCacheMisses());
        }

        // Verify full preview with LRA01/LRA02 cache ON vs cache OFF produces 0 GenerationResultDigest diffs
        TerrainSampler flat = new FlatTerrainSampler(64);
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        RoadGenerator gen = new RoadGenerator(cfg, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        RoadNetworkGenerator netGen = new RoadNetworkGenerator(gen);

        RoadNetworkGenerator.PreviewResult cachedPreview = netGen.generatePreview(net, flat);
        RoadNetworkPreviewSession uncachedSession = netGen.beginPreviewSession(net, flat);
        uncachedSession.stationingCache().disable();
        netGen.preparePreviewSession(uncachedSession);
        while (uncachedSession.hasMoreEdges()) {
            netGen.tickPreviewSessionEdges(uncachedSession, Integer.MAX_VALUE, Long.MAX_VALUE);
        }
        while (uncachedSession.hasMoreJunctions()) {
            netGen.tickPreviewSessionJunctions(uncachedSession, Integer.MAX_VALUE, Long.MAX_VALUE);
        }
        while (!netGen.tickPreviewSessionTunnelConnectivity(uncachedSession, Long.MAX_VALUE)) {
            // drain
        }
        while (!netGen.tickPreviewSessionAggregation(uncachedSession)) {
            // drain
        }
        RoadNetworkGenerator.PreviewResult uncachedPreview = uncachedSession.completedPreview();
        assertNotNull(uncachedPreview);
        assertEquals(List.of(),
            GenerationResultDigest.capture(cachedPreview).diff(GenerationResultDigest.capture(uncachedPreview), 20),
            "LRA01/LRA02 indexed generation must produce 0 GenerationResultDigest diffs vs uncached");
    }
}
