package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.IClientWorldAccess;
import com.plot.core.command.BlockRecord;
import com.plot.core.material.MaterialMix;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.benchmark.GenerationResultDigest;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.pipeline.EdgeGenerationResult;
import com.plot.plugin.road.pipeline.RoadIncrementalGenerationCache;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidPrimitive;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.3.4 缓存容量、内存预算、生命周期与淘汰等价性专项测试：
 * <ul>
 *   <li>IGC02: 相同 32 位 String.hashCode() 不同内容的 128 位缓存键碰撞负向测试</li>
 *   <li>IGC03: 超过 6 个采样点的细采样长曲线 + 大半径倒圆角在路口影响范围内的局部几何变更</li>
 *   <li>MCA01–MCA03: 数据重量估算、有界加权 LRU、复制前超重预判、同键替换与 O(1) 统计一致性</li>
 *   <li>MCA04: 旧地形世代主动清理、世界会话重置、禁用/重启用与过期会话防写回</li>
 *   <li>MCA06: 缓存禁用 / 正常容量 / 极小容量频繁淘汰 / 强制清空重填 全量 GenerationResultDigest 0 差异</li>
 * </ul>
 */
class Phase2634CacheCapacityAndLifecycleTest {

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
    // IGC02: Same String.hashCode() collision negative test (128-bit fingerprint)
    // =========================================================================

    @Test
    void igc02DifferentStringsWithIdenticalJavaHashCodeProduceDistinct128BitCacheKeys() {
        // Classic Java 32-bit String.hashCode() collisions:
        assertEquals("Aa".hashCode(), "BB".hashCode(), "Sanity check: 'Aa' and 'BB' collide in 32-bit String.hashCode()");
        assertEquals("FB".hashCode(), "Ea".hashCode(), "Sanity check: 'FB' and 'Ea' collide in 32-bit String.hashCode()");

        RoadSystemConfig config = new RoadSystemConfig("test");
        TerrainSampler flat = new FlatTerrainSampler(64);
        RoadNetwork netA = buildSingleEdgeNetwork("Aa", "minecraft:stone_Aa");
        RoadNetwork netB = buildSingleEdgeNetwork("BB", "minecraft:stone_BB");

        RoadEdge eA = netA.getEdges().values().iterator().next();
        RoadEdge eB = netB.getEdges().values().iterator().next();

        RoadIncrementalGenerationCache.EdgeCacheKey keyA = RoadIncrementalGenerationCache.computeEdgeKey(
            netA, eA, netA.getNode(eA.getStartNodeId()), netA.getNode(eA.getEndNodeId()),
            config, IdentityCoordinateService.INSTANCE, flat, Map.of(), "session-1", 1L);
        RoadIncrementalGenerationCache.EdgeCacheKey keyB = RoadIncrementalGenerationCache.computeEdgeKey(
            netB, eB, netB.getNode(eB.getStartNodeId()), netB.getNode(eB.getEndNodeId()),
            config, IdentityCoordinateService.INSTANCE, flat, Map.of(), "session-1", 1L);

        assertNotNull(keyA);
        assertNotNull(keyB);
        assertNotEquals(keyA, keyB,
            "Different strings with identical 32-bit String.hashCode() MUST produce distinct 128-bit EdgeCacheKeys");
        assertTrue(keyA.hashHi() != keyB.hashHi() || keyA.hashLo() != keyB.hashLo());

        // Same edgeId, colliding themeId ("FB" vs "Ea")
        netA.getRoad(eA.getRoadId()).setThemeId("FB");
        var keyFB = RoadIncrementalGenerationCache.computeEdgeKey(
            netA, eA, netA.getNode(eA.getStartNodeId()), netA.getNode(eA.getEndNodeId()),
            config, IdentityCoordinateService.INSTANCE, flat, Map.of(), "session-1", 1L);
        netA.getRoad(eA.getRoadId()).setThemeId("Ea");
        var keyEa = RoadIncrementalGenerationCache.computeEdgeKey(
            netA, eA, netA.getNode(eA.getStartNodeId()), netA.getNode(eA.getEndNodeId()),
            config, IdentityCoordinateService.INSTANCE, flat, Map.of(), "session-1", 1L);
        assertNotEquals(keyFB, keyEa,
            "Same edgeId with 32-bit-colliding themeId ('FB' vs 'Ea') MUST produce distinct 128-bit keys");
    }

    // =========================================================================
    // IGC03: >6 centerline points at fine spacing + large corner radius
    // =========================================================================

    @Test
    void igc03FineSpacedCurveBeyondSixPointsWithinLargeCornerRadiusInvalidatesAndMatchesCold() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        config.setPathSampleDistance(0.5);
        TerrainSampler flat = new FlatTerrainSampler(64);

        RoadNetwork net = new RoadNetwork();
        Road hRoad = net.createRoad("h-road");
        Road vRoad = net.createRoad("v-road");
        RoadNode center = net.createNode(new Vec2d(0, 0));
        center.setCornerRadius(10.0);
        RoadNode w = net.createNode(new Vec2d(-30, 0));
        RoadNode e = net.createNode(new Vec2d(30, 0));
        RoadNode s = net.createNode(new Vec2d(0, -30));
        RoadNode n = net.createNode(new Vec2d(0, 30));

        net.createEdge(w.getId(), center.getId(), List.of(w.getPosition(), center.getPosition()), hRoad.getId());
        net.createEdge(center.getId(), e.getId(), List.of(center.getPosition(), e.getPosition()), hRoad.getId());
        net.createEdge(s.getId(), center.getId(), List.of(s.getPosition(), center.getPosition()), vRoad.getId());

        // Build north edge with 20 fine-spaced points (1m apart): points 0..6 are straight (y=0..6),
        // point 8 (y=8, INSIDE 10m corner radius!) bends laterally when edited!
        List<Vec2d> northPts = new ArrayList<>();
        for (int i = 0; i <= 20; i++) {
            northPts.add(new Vec2d(0.0, i * 1.5));
        }
        RoadEdge northEdge = net.createEdge(center.getId(), n.getId(), northPts, vRoad.getId());

        RoadNetworkGenerator incGen = newGenerator(config);
        incGen.generatePreview(net, flat); // warm cache

        // Perturb points 7..11 (beyond index 6, still inside 10m corner radius influence zone!)
        List<Vec2d> curvedPts = new ArrayList<>(northPts);
        curvedPts.set(7, new Vec2d(3.0, 10.5));
        curvedPts.set(8, new Vec2d(5.0, 12.0));
        curvedPts.set(9, new Vec2d(4.0, 13.5));
        northEdge.setCenterlinePoints(curvedPts);

        incGen.incrementalCache().resetStats();
        RoadNetworkGenerator.PreviewResult after = incGen.generatePreview(net, flat);
        assertEquals(4L, incGen.incrementalCache().stats().edgeMisses(),
            "Curve modification beyond 6th point inside large corner radius must invalidate incident edges");

        RoadNetworkGenerator coldGen = newGenerator(config);
        coldGen.setIncrementalCacheEnabled(false);
        RoadNetworkGenerator.PreviewResult expected = coldGen.generatePreview(net, flat);
        assertEquals(List.of(),
            GenerationResultDigest.capture(after).diff(GenerationResultDigest.capture(expected), 20),
            "Incremental result after curve edit beyond 6th point must match cold with 0 diffs");
    }

    // =========================================================================
    // MCA01–MCA03: Weight estimation, weighted LRU, pre-copy oversize rejection, O(1) stats
    // =========================================================================

    @Test
    void mca01To03WeightedLruEvictionOversizeRejectionAndO1StatsConsistency() {
        // Weight budget: maxEdgeWeight=50, maxJunctionWeight=30, maxTotalWeight=60, maxSingleEntryWeight=40
        RoadIncrementalGenerationCache cache = new RoadIncrementalGenerationCache(100, 100, 50L, 30L, 60L, 40L);

        // 1. Oversize single entry (weight > 40) MUST be rejected BEFORE copy (cacheWriteCopyNanos == 0!)
        RoadGenerationResult huge = syntheticEdgeResult(25); // weight = 2 * 25 = 50 > maxSingleEntryWeight(40)
        assertEquals(50L, RoadIncrementalGenerationCache.estimateEdgeWeight(huge));
        var kHuge = new RoadIncrementalGenerationCache.EdgeCacheKey("huge", 1L, 1L);
        cache.putEdge(kHuge, EdgeGenerationResult.success(huge), "s1", 1L);
        RoadIncrementalGenerationCache.StatsSnapshot afterHuge = cache.stats();
        assertEquals(0, afterHuge.cachedEdgeCount(), "Oversize entry must not be stored");
        assertEquals(1L, afterHuge.oversizeRejectionCount());
        assertEquals(0L, afterHuge.cacheWriteCopyNanos(),
            "Oversize rejection must happen BEFORE copyForIncrementalReuse() (zero copy time)");

        // 2. Insert 3 normal edges of weight 20 each (10 placements -> weight 20):
        //    e1 (20) + e2 (20) = 40 <= 50; inserting e3 (20) -> 60 > 50 -> evicts LRU e1!
        RoadGenerationResult r10 = syntheticEdgeResult(10); // weight 20
        var k1 = new RoadIncrementalGenerationCache.EdgeCacheKey("e1", 10L, 1L);
        var k2 = new RoadIncrementalGenerationCache.EdgeCacheKey("e2", 20L, 2L);
        var k3 = new RoadIncrementalGenerationCache.EdgeCacheKey("e3", 30L, 3L);
        cache.putEdge(k1, EdgeGenerationResult.success(r10), "s1", 1L);
        cache.putEdge(k2, EdgeGenerationResult.success(r10), "s1", 1L);
        assertNotNull(cache.getEdge(k1)); // touch k1 so k2 is LRU
        cache.putEdge(k3, EdgeGenerationResult.success(r10), "s1", 1L);

        var st = cache.stats();
        assertEquals(2, st.cachedEdgeCount());
        assertEquals(40L, st.currentEdgeWeight());
        assertEquals(20L, st.approximateCachedRecords());
        assertEquals(1L, st.evictionCount());
        assertNull(cache.getEdge(k2), "LRU entry k2 should be evicted by weight budget");
        assertNotNull(cache.getEdge(k1));
        assertNotNull(cache.getEdge(k3));

        // 3. Same-key replacement updates weight accurately without drifting
        RoadGenerationResult r5 = syntheticEdgeResult(5); // weight 10
        cache.putEdge(k1, EdgeGenerationResult.success(r5), "s1", 1L);
        assertEquals(30L, cache.stats().currentEdgeWeight(), "Replacing k1 (20 -> 10) must reduce weight to 30");
        assertEquals(15L, cache.stats().approximateCachedRecords());

        // 4. Junction weight + total weight budget enforcement (edgeWeight=30, adding junction weight 26 -> 56 <= 60;
        //    adding second junction weight 20 -> junctionWeight=46 > 30 -> evicts oldest junction!)
        JunctionBlocks j1 = syntheticJunctionBlocks(13); // weight 26
        JunctionBlocks j2 = syntheticJunctionBlocks(10); // weight 20
        var jk1 = new RoadIncrementalGenerationCache.JunctionCacheKey("j1", 1L, 1L);
        var jk2 = new RoadIncrementalGenerationCache.JunctionCacheKey("j2", 2L, 2L);
        cache.putJunction(jk1, j1, "s1", 1L);
        assertEquals(56L, cache.stats().currentTotalWeight());
        assertTrue(cache.stats().peakTotalWeight() >= 56L);
        cache.putJunction(jk2, j2, "s1", 1L);
        assertEquals(1, cache.stats().cachedJunctionCount());
        assertEquals(20L, cache.stats().currentJunctionWeight());
        assertNull(cache.getJunction(jk1), "Oldest junction j1 should be evicted by junction weight budget");
        assertNotNull(cache.getJunction(jk2));
    }

    // =========================================================================
    // MCA04: Active stale-epoch purge, session reset, disable/re-enable
    // =========================================================================

    @Test
    void mca04ActiveStaleEpochPurgeSessionResetAndDisableReenableLifecycle() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        TerrainSampler flat = new FlatTerrainSampler(64);
        RoadNetwork net = buildThreeByThreeGrid();
        RoadNetworkGenerator gen = newGenerator(config);

        // Cold pass populates 12 edges + 5 junctions
        gen.generatePreview(net, flat);
        assertEquals(12, gen.incrementalCache().stats().cachedEdgeCount());
        assertEquals(5, gen.incrementalCache().stats().cachedJunctionCount());
        assertTrue(gen.incrementalCache().stats().currentTotalWeight() > 0L);

        // Terrain epoch advances -> next session's preparePreviewSession MUST actively purge all 17 stale entries!
        RoadCorridorTerrainPrefetch.notifyWorldTerrainChanged();
        gen.incrementalCache().resetStats();
        RoadNetworkPreviewSession session = gen.beginPreviewSession(net, flat);
        gen.preparePreviewSession(session);
        assertEquals(17L, gen.incrementalCache().stats().staleEpochPurgeCount(),
            "All 17 permanently-stale old-epoch entries must be actively purged on new session prepare");
        assertEquals(0, gen.incrementalCache().stats().cachedEdgeCount());
        assertEquals(0, gen.incrementalCache().stats().cachedJunctionCount());
        assertEquals(0L, gen.incrementalCache().stats().currentTotalWeight());

        // Complete generation, then disable -> must not write or hit; re-enable -> works cleanly
        gen.generatePreview(net, flat);
        int populatedEdges = gen.incrementalCache().stats().cachedEdgeCount();
        assertEquals(12, populatedEdges);
        gen.setIncrementalCacheEnabled(false);
        gen.incrementalCache().resetStats();
        gen.generatePreview(net, flat);
        assertEquals(0L, gen.incrementalCache().stats().edgeHits());

        gen.setIncrementalCacheEnabled(true);
        gen.incrementalCache().resetStats();
        gen.generatePreview(net, flat);
        assertEquals(12L, gen.incrementalCache().stats().edgeHits(),
            "Re-enabling cache on unchanged epoch/session should cleanly resume hits");

        // World session reset + next preview purges all old-session entries
        RoadCorridorTerrainPrefetch.notifyWorldSessionReset();
        gen.incrementalCache().resetStats();
        gen.generatePreview(net, flat);
        assertEquals(17L, gen.incrementalCache().stats().staleEpochPurgeCount());
    }

    // =========================================================================
    // MCA06: Eviction equivalence (OFF vs normal vs tiny budget vs clear-and-refill)
    // =========================================================================

    @Test
    void mca06FrequentWeightedEvictionAndClearRefillMatchUncachedColdWithZeroDiffs() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        TerrainSampler flat = new FlatTerrainSampler(64);
        RoadNetwork net = buildThreeByThreeGrid();

        // Reference: cache OFF
        RoadNetworkGenerator offGen = newGenerator(config);
        offGen.setIncrementalCacheEnabled(false);
        GenerationResultDigest expected1 = GenerationResultDigest.capture(offGen.generatePreview(net, flat));

        // 1. Normal budget
        RoadNetworkGenerator normalGen = newGenerator(config);
        assertEquals(List.of(),
            GenerationResultDigest.capture(normalGen.generatePreview(net, flat)).diff(expected1, 20));

        // 2. Tiny budget (forces constant eviction of edges AND junctions during a single 3x3 preview!)
        RoadNetworkGenerator tinyGen = newGenerator(config);
        tinyGen.replaceIncrementalCacheForTest(
            new RoadIncrementalGenerationCache(3, 2, 1_500L, 1_500L, 2_500L, 1_200L));
        RoadNetworkGenerator.PreviewResult tinyPass1 = tinyGen.generatePreview(net, flat);
        assertTrue(tinyGen.incrementalCache().stats().evictionCount() > 0,
            "Tiny budget must actively trigger evictions during generation");
        assertEquals(List.of(),
            GenerationResultDigest.capture(tinyPass1).diff(expected1, 20),
            "Tiny-budget generation with active evictions must match uncached cold with 0 diffs");

        // 3. Repeat under tiny budget (mix of hits + misses + evictions)
        RoadNetworkGenerator.PreviewResult tinyPass2 = tinyGen.generatePreview(net, flat);
        assertEquals(List.of(),
            GenerationResultDigest.capture(tinyPass2).diff(expected1, 20),
            "Repeated tiny-budget generation must match uncached cold with 0 diffs");

        // 4. Forced clear & refill after material edit
        tinyGen.clearIncrementalCache();
        Road r0 = net.getRoads().values().iterator().next();
        r0.getCrossSection().getCarriageway().setMaterial(MaterialMix.single("minecraft:deepslate_bricks"));
        GenerationResultDigest expected2 = GenerationResultDigest.capture(offGen.generatePreview(net, flat));
        assertEquals(List.of(),
            GenerationResultDigest.capture(tinyGen.generatePreview(net, flat)).diff(expected2, 20),
            "Forced clear-and-refill after edit must match uncached cold with 0 diffs");
    }

    private static RoadGenerationResult syntheticEdgeResult(int placementCount) {
        RoadGenerationResult r = new RoadGenerationResult(10.0);
        for (int i = 0; i < placementCount; i++) {
            BlockPos p = new BlockPos(i, 64, 0);
            r.placementRecords.put(p, new BlockRecord(p, "minecraft:air", "minecraft:stone"));
        }
        return r;
    }

    private static JunctionBlocks syntheticJunctionBlocks(int primitiveCount) {
        JunctionBlocks jb = new JunctionBlocks();
        for (int i = 0; i < primitiveCount; i++) {
            jb.getSolids().add(new RoadSolidPrimitive(new Vec2d(i, 0), 64, RoadSolidLayer.ROAD, "minecraft:stone"));
        }
        return jb;
    }

    private static RoadNetwork buildSingleEdgeNetwork(String roadId, String material) {
        RoadNetwork net = new RoadNetwork();
        Road road = net.createRoad(roadId);
        road.getCrossSection().getCarriageway().setMaterial(MaterialMix.single(material));
        RoadNode a = net.createNode(new Vec2d(0, 0));
        RoadNode b = net.createNode(new Vec2d(20, 0));
        net.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());
        return net;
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
