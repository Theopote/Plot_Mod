package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.IClientWorldAccess;
import com.plot.core.material.MaterialMix;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.benchmark.GenerationResultDigest;
import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadLoopSeam;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.RoadTopologyMode;
import com.plot.plugin.road.model.facility.RoadFacilityKind;
import com.plot.plugin.road.model.facility.RoadFacilitySide;
import com.plot.plugin.road.model.facility.RoadStationFacilities;
import com.plot.plugin.road.model.facility.StationFacilityRun;
import com.plot.plugin.road.pipeline.EdgeGenerationResult;
import com.plot.plugin.road.pipeline.RoadIncrementalGenerationCache;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.station.OrientedRoadSegment;
import com.plot.plugin.road.station.RoadStationing;
import com.plot.plugin.road.station.RoadStationingReadCache;
import com.plot.plugin.road.station.SegmentStation;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.plugin.road.vertical.PointOfVerticalIntersection;
import com.plot.plugin.road.vertical.RoadVerticalAlignment;
import com.plot.test.world.IdentityCoordinateService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.3.3B 专项回归与等价性测试：
 * <ul>
 *   <li>LRB04: 真实 LOOP 内部 seam 拆分 2 片 + 二分桩号解析与线性参考对照</li>
 *   <li>IGA01–IGA03: 实例级单边/局部路口增量缓存、隔离副本防污染、容量上限淘汰</li>
 *   <li>IGA04–IGA05: 全量聚合保留与增量开关 0 差异（GenerationResultDigest）全场景矩阵</li>
 * </ul>
 */
class Phase2633BIncrementalGenerationTest {

    @BeforeEach
    void setUp() {
        RoadCorridorTerrainPrefetch.clear();
        RoadCorridorTerrainPrefetch.installClientWorldAccess(IClientWorldAccess.unavailable());
    }

    @AfterEach
    void tearDown() {
        RoadCorridorTerrainPrefetch.clear();
        RoadCorridorTerrainPrefetch.installClientWorldAccess(IClientWorldAccess.unavailable());
    }

    // =========================================================================
    // LRB04: Real LOOP interior seam (2 slices) & binary-search vs linear scan
    // =========================================================================

    @Test
    void lrb04RealLoopInteriorSeamProducesTwoSlicesAndMatchesUncachedBitForBit() {
        RoadNetwork net = new RoadNetwork();
        Road loop = net.createRoad("loop-interior-seam");
        loop.setTopologyMode(RoadTopologyMode.LOOP);
        RoadNode n0 = net.createNode(new Vec2d(0, 0));
        RoadNode n1 = net.createNode(new Vec2d(40, 0));
        RoadNode n2 = net.createNode(new Vec2d(40, 40));
        RoadNode n3 = net.createNode(new Vec2d(0, 40));
        RoadEdge e0 = net.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), loop.getId());
        RoadEdge e1 = net.createEdge(n1.getId(), n2.getId(), List.of(n1.getPosition(), n2.getPosition()), loop.getId());
        // Reversed storage on e2
        RoadEdge e2 = net.createEdge(n3.getId(), n2.getId(), List.of(n3.getPosition(), n2.getPosition()), loop.getId());
        RoadEdge e3 = net.createEdge(n3.getId(), n0.getId(), List.of(n3.getPosition(), n0.getPosition()), loop.getId());
        // Interior seam at midpoint of e0 -> MUST split e0 into 2 traversal slices!
        loop.setLoopSeam(RoadLoopSeam.onSegment(new Vec2d(20, 0), e0.getId(), 0.5));

        List<OrientedRoadSegment> uncachedSeamEdge = RoadStationing.orientedSegmentsForEdge(net, loop, e0.getId());
        assertEquals(2, uncachedSeamEdge.size(),
            "Real LOOP interior seam must split the seam edge into exactly 2 traversal slices");

        List<RoadEdge> allEdges = List.of(e0, e1, e2, e3);
        List<List<OrientedRoadSegment>> uncachedAll = new ArrayList<>();
        for (RoadEdge e : allEdges) {
            uncachedAll.add(RoadStationing.orientedSegmentsForEdge(net, loop, e.getId()));
        }

        RoadStationingReadCache cache = new RoadStationingReadCache(net);
        try (var ignored = cache.activate()) {
            for (int i = 0; i < allEdges.size(); i++) {
                List<OrientedRoadSegment> cached = RoadStationing.orientedSegmentsForEdge(net, loop, allEdges.get(i).getId());
                assertEquals(uncachedAll.get(i), cached,
                    "Indexed LOOP interior-seam slices must match uncached bit-for-bit");
            }
        }
    }

    @Test
    void lrb04BinarySearchStationResolveMatchesLinearReferenceAcrossBoundariesAndEpsilon() {
        RoadNetwork net = new RoadNetwork();
        Road road = net.createRoad("resolve-boundary-road");
        RoadNode n0 = net.createNode(new Vec2d(0, 0));
        RoadNode n1 = net.createNode(new Vec2d(25, 0));
        RoadNode n2 = net.createNode(new Vec2d(25, 0)); // zero-length edge n1 -> n2
        RoadNode n3 = net.createNode(new Vec2d(60, 0));
        RoadNode n4 = net.createNode(new Vec2d(100, 0));
        net.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), road.getId());
        net.createEdge(n1.getId(), n2.getId(), List.of(n1.getPosition(), n2.getPosition()), road.getId());
        // Reversed storage on n3 -> n2
        net.createEdge(n3.getId(), n2.getId(), List.of(n3.getPosition(), n2.getPosition()), road.getId());
        net.createEdge(n3.getId(), n4.getId(), List.of(n3.getPosition(), n4.getPosition()), road.getId());

        List<OrientedRoadSegment> segs = RoadStationing.orientedSegments(net, road);
        double total = segs.getLast().endStation();
        assertEquals(100.0, total, 1e-6);

        double[] testStations = {
            -1e-4, -1e-7, 0.0, 1e-7,
            25.0 - 1e-5, 25.0 - 1e-7, 25.0, 25.0 + 1e-7, 25.0 + 1e-5,
            60.0 - 1e-5, 60.0 - 1e-7, 60.0, 60.0 + 1e-7, 60.0 + 1e-5,
            100.0 - 1e-7, 100.0, 100.0 + 1e-7, 100.0 + 1e-4
        };

        for (double s : testStations) {
            Optional<SegmentStation> actual = RoadStationing.resolve(net, road, s);
            Optional<SegmentStation> linearRef = linearReferenceResolve(segs, s);
            assertEquals(linearRef.isPresent(), actual.isPresent(), "Presence mismatch at station=" + s);
            if (actual.isPresent()) {
                assertEquals(linearRef.get().segmentId(), actual.get().segmentId(), "Edge mismatch at station=" + s);
                assertEquals(linearRef.get().localDistance(), actual.get().localDistance(), 1e-9,
                    "Local distance mismatch at station=" + s);
            }
        }
    }

    private static Optional<SegmentStation> linearReferenceResolve(List<OrientedRoadSegment> segs, double station) {
        final double eps = 1e-6;
        if (segs.isEmpty() || !Double.isFinite(station)) {
            return Optional.empty();
        }
        double total = segs.getLast().endStation();
        if (station < -eps || station > total + eps) {
            return Optional.empty();
        }
        for (int i = 0; i < segs.size(); i++) {
            OrientedRoadSegment seg = segs.get(i);
            boolean last = i == segs.size() - 1;
            if (station < seg.endStation() - eps || last) {
                OptionalDouble geometryLocal = seg.geometryLocalAtRoadStation(station);
                if (geometryLocal.isEmpty()) {
                    return Optional.empty();
                }
                return Optional.of(new SegmentStation(seg.edgeId(), geometryLocal.getAsDouble()));
            }
        }
        return Optional.empty();
    }

    // =========================================================================
    // IGA01–IGA03: Cache hits, isolation copy protection, LRU eviction
    // =========================================================================

    @Test
    void iga01RepeatGenerationHitsAllEdgesAndJunctionsWithZeroDiffAndIsolationProtection() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        TerrainSampler terrain = new FlatTerrainSampler(64);
        RoadNetwork network = buildThreeByThreeGrid();

        RoadNetworkGenerator incGen = newGenerator(config);
        incGen.setIncrementalCacheEnabled(true);

        // Cold pass
        RoadNetworkGenerator.PreviewResult coldPreview = incGen.generatePreview(network, terrain);
        RoadIncrementalGenerationCache.StatsSnapshot coldStats = incGen.incrementalCache().stats();
        assertEquals(0L, coldStats.edgeHits());
        assertTrue(coldStats.edgeMisses() > 0);
        assertEquals(0L, coldStats.junctionHits());
        assertTrue(coldStats.junctionMisses() > 0);

        // Repeat pass: 100% cache hit on both edges and junctions
        incGen.incrementalCache().resetStats();
        RoadNetworkGenerator.PreviewResult repeatPreview = incGen.generatePreview(network, terrain);
        RoadIncrementalGenerationCache.StatsSnapshot repeatStats = incGen.incrementalCache().stats();
        assertEquals(network.getEdges().size(), repeatStats.edgeHits(),
            "All edges must hit cache on identical repeat (coldStats=" + coldStats + ", repeatStats=" + repeatStats + ")");
        assertEquals(0L, repeatStats.edgeMisses());
        assertTrue(repeatStats.junctionHits() > 0, "Junctions must hit cache on identical repeat");
        assertEquals(0L, repeatStats.junctionMisses());

        // Compare against completely uncached cold generator
        RoadNetworkGenerator uncachedGen = newGenerator(config);
        uncachedGen.setIncrementalCacheEnabled(false);
        RoadNetworkGenerator.PreviewResult uncachedPreview = uncachedGen.generatePreview(network, terrain);

        GenerationResultDigest uncachedDigest = GenerationResultDigest.capture(uncachedPreview);
        assertEquals(List.of(),
            GenerationResultDigest.capture(repeatPreview).diff(uncachedDigest, 20),
            "Incremental cached repeat must match uncached generation with 0 diffs");
        assertEquals(List.of(),
            GenerationResultDigest.capture(coldPreview).diff(uncachedDigest, 20),
            "Cold pass with incremental cache enabled must match uncached generation with 0 diffs");

        // Isolation test: mutate returned aggregate, then repeat again -> cache must remain unpolluted!
        repeatPreview.aggregate().placementRecords.clear();
        RoadNetworkGenerator.PreviewResult afterMutatePreview = incGen.generatePreview(network, terrain);
        assertEquals(List.of(),
            GenerationResultDigest.capture(afterMutatePreview).diff(uncachedDigest, 20),
            "Mutating previous aggregate must not pollute cached edge/junction results");
    }

    @Test
    void iga03BoundedLruCapacityEvictsOldestEntriesAndClearResetsState() {
        RoadIncrementalGenerationCache cache = new RoadIncrementalGenerationCache(2, 2);
        RoadGenerationResult r1 = new RoadGenerationResult(10.0);
        RoadIncrementalGenerationCache.EdgeCacheKey k1 = new RoadIncrementalGenerationCache.EdgeCacheKey("e1", 1L);
        RoadIncrementalGenerationCache.EdgeCacheKey k2 = new RoadIncrementalGenerationCache.EdgeCacheKey("e2", 2L);
        RoadIncrementalGenerationCache.EdgeCacheKey k3 = new RoadIncrementalGenerationCache.EdgeCacheKey("e3", 3L);

        cache.putEdge(k1, EdgeGenerationResult.success(r1));
        cache.putEdge(k2, EdgeGenerationResult.success(r1));
        assertNotNull(cache.getEdge(k1)); // touch k1 so k2 becomes LRU
        cache.putEdge(k3, EdgeGenerationResult.success(r1));

        assertEquals(2, cache.stats().cachedEdgeCount(), "LRU cache must enforce maxEdgeEntries bound");
        assertNotNull(cache.getEdge(k1), "Recently accessed k1 should remain cached");
        assertNull(cache.getEdge(k2), "Least recently used k2 should be evicted");
        assertNotNull(cache.getEdge(k3), "Newly inserted k3 should remain cached");

        cache.clear();
        assertEquals(0, cache.stats().cachedEdgeCount());
        assertEquals(0, cache.stats().cachedJunctionCount());
    }

    // =========================================================================
    // IGA04–IGA05: Full edit-invalidation & 0-diff equivalence matrix
    // =========================================================================

    @Test
    void iga05SingleEdgeMaterialWidthAndCornerRadiusEditsReuseUnaffectedAndMatchColdZeroDiff() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        TerrainSampler terrain = new FlatTerrainSampler(64);
        RoadNetwork network = buildThreeByThreeGrid();

        RoadNetworkGenerator incGen = newGenerator(config);
        incGen.generatePreview(network, terrain); // warm cache

        // 1. Single-road material edit
        Road firstRoad = network.getRoads().values().iterator().next();
        firstRoad.getCrossSection().getCarriageway().setMaterial(MaterialMix.single("minecraft:deepslate_bricks"));
        incGen.incrementalCache().resetStats();
        assertIncrementalMatchesCold(incGen, config, network, terrain, "single-road-material-edit");
        assertTrue(incGen.incrementalCache().stats().edgeHits() > 0, "Unaffected roads must hit edge cache");
        assertTrue(incGen.incrementalCache().stats().edgeMisses() > 0, "Edited road edges must miss cache");

        // 2. Single-road width edit
        firstRoad.getCrossSection().getCarriageway().setLaneCount(2);
        firstRoad.getCrossSection().getCarriageway().syncLaneCount(2);
        incGen.incrementalCache().resetStats();
        assertIncrementalMatchesCold(incGen, config, network, terrain, "single-road-width-edit");
        assertTrue(incGen.incrementalCache().stats().edgeHits() > 0, "Unaffected roads must hit edge cache on width edit");

        // 3. Single-junction corner radius edit (pick a degree-3 border junction so opposite-side junctions are non-adjacent)
        RoadNode borderJunction = network.getNodes().values().stream()
            .filter(n -> n.getDegree() == 3)
            .findFirst()
            .orElseThrow();
        borderJunction.setCornerRadius(6.0);
        incGen.incrementalCache().resetStats();
        assertIncrementalMatchesCold(incGen, config, network, terrain, "single-junction-corner-radius-edit");
        assertTrue(incGen.incrementalCache().stats().edgeHits() > 0, "Non-incident edges must hit cache");
        assertTrue(incGen.incrementalCache().stats().junctionHits() > 0, "Non-adjacent unaffected junctions must hit cache");
    }

    @Test
    void iga05VerticalProfileAddDeleteLoopToggleFacilitiesAndTerrainChangeMatchColdZeroDiff() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        TerrainSampler hillyTerrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d p) {
                return 64 + (int) Math.round(6.0 * Math.sin(p.x * 0.08));
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= 64 + (int) Math.round(6.0 * Math.sin(x * 0.08));
            }

            @Override
            public String incrementalCacheTerrainIdentity() {
                return "test-hilly-sin-0.08";
            }
        };

        RoadNetwork network = buildThreeByThreeGrid();
        RoadNetworkGenerator incGen = newGenerator(config);
        incGen.generatePreview(network, hillyTerrain); // warm cache

        // 4. Vertical profile / manual elevation override (bridge/tunnel/slope trigger)
        RoadNode midNode = network.getNodes().values().stream()
            .filter(n -> n.getDegree() >= 4)
            .findFirst()
            .orElseThrow();
        midNode.setManualElevation(78.0, ManualElevationOrigin.USER);
        assertIncrementalMatchesCold(incGen, config, network, hillyTerrain, "manual-elevation-bridge-override");

        // 5. Explicit RoadVerticalAlignment PVI edit
        Road r0 = network.getRoads().values().iterator().next();
        r0.setVerticalAlignment(new RoadVerticalAlignment(List.of(
            PointOfVerticalIntersection.of(0.0, 68.0),
            PointOfVerticalIntersection.withCurve(40.0, 74.0, 16.0),
            PointOfVerticalIntersection.of(80.0, 66.0)
        )));
        assertIncrementalMatchesCold(incGen, config, network, hillyTerrain, "vertical-alignment-pvi-edit");

        // 6. Add streetlights & guardrail facility
        RoadStationFacilities facilities = new RoadStationFacilities();
        facilities.addRun(new StationFacilityRun(
            4.0, 70.0, RoadFacilityKind.GUARDRAIL, RoadFacilitySide.BOTH, null, null));
        r0.setStationFacilities(facilities);
        r0.getCrossSection().getStreetFurniture().setStreetlightSpacing(16);
        assertIncrementalMatchesCold(incGen, config, network, hillyTerrain, "rail-and-streetlight-added");

        // 7. Add a new road, then delete it -> zero residue
        Road extraRoad = network.createRoad("extra-temp-road");
        RoadNode ex0 = network.createNode(new Vec2d(120, 0));
        RoadNode ex1 = network.createNode(new Vec2d(160, 0));
        RoadEdge exEdge = network.createEdge(ex0.getId(), ex1.getId(), List.of(ex0.getPosition(), ex1.getPosition()), extraRoad.getId());
        assertIncrementalMatchesCold(incGen, config, network, hillyTerrain, "add-new-road");

        network.removeEdge(exEdge.getId());
        network.removeNode(ex0.getId());
        network.removeNode(ex1.getId());
        network.removeRoad(extraRoad.getId());
        assertIncrementalMatchesCold(incGen, config, network, hillyTerrain, "delete-road-zero-residue");

        // 8. OPEN <-> LOOP toggle on a closed cycle
        RoadNetwork loopNet = new RoadNetwork();
        Road loopRoad = loopNet.createRoad("toggle-loop");
        RoadNode l0 = loopNet.createNode(new Vec2d(0, 0));
        RoadNode l1 = loopNet.createNode(new Vec2d(30, 0));
        RoadNode l2 = loopNet.createNode(new Vec2d(30, 30));
        RoadNode l3 = loopNet.createNode(new Vec2d(0, 30));
        loopNet.createEdge(l0.getId(), l1.getId(), List.of(l0.getPosition(), l1.getPosition()), loopRoad.getId());
        loopNet.createEdge(l1.getId(), l2.getId(), List.of(l1.getPosition(), l2.getPosition()), loopRoad.getId());
        loopNet.createEdge(l2.getId(), l3.getId(), List.of(l2.getPosition(), l3.getPosition()), loopRoad.getId());
        loopNet.createEdge(l3.getId(), l0.getId(), List.of(l3.getPosition(), l0.getPosition()), loopRoad.getId());
        incGen.generatePreview(loopNet, hillyTerrain);
        loopRoad.setTopologyMode(RoadTopologyMode.LOOP);
        assertIncrementalMatchesCold(incGen, config, loopNet, hillyTerrain, "open-to-loop-toggle");

        // 9. World session reset invalidates cache completely (worldTerrainEpoch & session nonce advance)
        RoadCorridorTerrainPrefetch.notifyWorldSessionReset();
        incGen.incrementalCache().resetStats();
        assertIncrementalMatchesCold(incGen, config, network, hillyTerrain, "world-session-reset");
        assertEquals(0L, incGen.incrementalCache().stats().edgeHits(),
            "World session reset must invalidate all cached edges");
    }

    private static void assertIncrementalMatchesCold(
            RoadNetworkGenerator incGen,
            RoadSystemConfig config,
            RoadNetwork network,
            TerrainSampler terrain,
            String label) {
        RoadNetworkGenerator.PreviewResult incPreview = incGen.generatePreview(network, terrain);
        RoadNetworkGenerator coldGen = newGenerator(config);
        coldGen.setIncrementalCacheEnabled(false);
        RoadNetworkGenerator.PreviewResult coldPreview = coldGen.generatePreview(network, terrain);
        List<String> diffs = GenerationResultDigest.capture(incPreview)
            .diff(GenerationResultDigest.capture(coldPreview), 20);
        assertEquals(List.of(), diffs, "Incremental vs cold mismatch in scenario [" + label + "]: " + diffs);
    }

    private static RoadNetworkGenerator newGenerator(RoadSystemConfig config) {
        return new RoadNetworkGenerator(new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
    }

    private static RoadNetwork buildThreeByThreeGrid() {
        RoadNetwork net = new RoadNetwork();
        RoadNode[][] grid = new RoadNode[3][3];
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 3; c++) {
                grid[r][c] = net.createNode(new Vec2d(c * 40.0, r * 40.0));
            }
        }
        for (int r = 0; r < 3; r++) {
            Road hRoad = net.createRoad("h-road-" + r);
            for (int c = 0; c < 2; c++) {
                net.createEdge(
                    grid[r][c].getId(),
                    grid[r][c + 1].getId(),
                    List.of(grid[r][c].getPosition(), grid[r][c + 1].getPosition()),
                    hRoad.getId());
            }
        }
        for (int c = 0; c < 3; c++) {
            Road vRoad = net.createRoad("v-road-" + c);
            for (int r = 0; r < 2; r++) {
                net.createEdge(
                    grid[r][c].getId(),
                    grid[r + 1][c].getId(),
                    List.of(grid[r][c].getPosition(), grid[r + 1][c].getPosition()),
                    vRoad.getId());
            }
        }
        return net;
    }
}
