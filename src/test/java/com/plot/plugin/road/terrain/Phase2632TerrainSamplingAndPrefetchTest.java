package com.plot.plugin.road.terrain;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.IClientWorldAccess;
import com.plot.core.command.BlockRecord;
import com.plot.core.context.ApplicationContext;
import com.plot.core.context.PluginContext;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.alignment.RoadPlanGeometry;
import com.plot.plugin.road.benchmark.GenerationResultDigest;
import com.plot.plugin.road.benchmark.RoadBenchmarkHarness;
import com.plot.plugin.road.manager.RoadPreviewManager;
import com.plot.plugin.road.manager.RoadProjectStatus;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.3.2 地形采样与预取缓存专项回归测试：
 * <ul>
 *   <li>TCA01: 世界地形变更与建造预览失效联动（已完成预览、在途预览、地下/水体/重力块、远处无关地形）</li>
 *   <li>TCA02: 预取覆盖状态语义（SURFACE_COMPLETE / SURFACE_PARTIAL / NONE）、UNKNOWN vs KNOWN_NO_GROUND 与 3D fallback、GenerationResultDigest 0 差异</li>
 *   <li>TCA03: 世界会话隔离（同维度不同存档、重连、延迟旧任务丢弃）</li>
 *   <li>TCA04: 局部区块级失效（仅驱逐受影响区块、在途脏区块剥离、增量修复恢复 COMPLETE）</li>
 *   <li>TCA05: 低分配地形探针（0/1/2/512 边界、零长路径、多路、急弯/折返与原密化抽稀算法完全一致）</li>
 * </ul>
 */
class Phase2632TerrainSamplingAndPrefetchTest {

    @BeforeEach
    void setUp() {
        RoadCorridorTerrainPrefetch.clear();
        RoadCorridorTerrainPrefetch.resetMetricsForTest();
        RoadCorridorTerrainPrefetch.installClientWorldAccess(IClientWorldAccess.unavailable());
    }

    @AfterEach
    void tearDown() {
        RoadCorridorTerrainPrefetch.clear();
        RoadCorridorTerrainPrefetch.installClientWorldAccess(IClientWorldAccess.unavailable());
    }

    // =========================================================================
    // TCA01: Terrain Change <-> Build Preview Invalidation Linkage
    // =========================================================================

    @Test
    void tca01TerrainChangesInvalidateCompletedAndInflightPreviewsWhileIgnoringDistantBlocks() throws Exception {
        AtomicReference<String> worldSession = new AtomicReference<>("save-A|minecraft:overworld");
        RoadPreviewManager manager = new RoadPreviewManager(
            new RoadProjectStatus(), PluginContext.from(ApplicationContext.getInstance()));
        manager.setWorldKeyLookup(worldSession::get);

        // Install a 2-chunk corridor cache covering chunk (0,0) and chunk (2,0)
        List<BlockPos> cols = List.of(
            new BlockPos(4, 0, 4), new BlockPos(8, 0, 4),
            new BlockPos(36, 0, 4), new BlockPos(40, 0, 4));
        PrefetchedGroundTerrainSampler.Builder builder = new PrefetchedGroundTerrainSampler.Builder();
        for (BlockPos c : cols) {
            builder.putGround(c.getX(), c.getZ(), 64);
        }
        RoadCorridorTerrainPrefetch.installCacheEntryForTest(
            "base-tca01", worldSession.get(), "minecraft:overworld", cols, builder, false);

        // Seed completed preview bound to current worldSession & current worldTerrainEpoch
        seedCompletedPreview(manager, worldSession.get(), RoadCorridorTerrainPrefetch.worldTerrainEpoch());
        assertTrue(manager.isBuildPreviewCurrent(), "Fresh preview must be buildable");
        assertFalse(manager.needsPreviewRecalc());

        // 1) Unrelated distant block change (chunk (100, 100)) MUST NOT invalidate preview or bump epoch
        long epochBefore = RoadCorridorTerrainPrefetch.worldTerrainEpoch();
        assertFalse(RoadCorridorTerrainPrefetch.notifyWorldBlockChanged(
            "minecraft:overworld", new BlockPos(1600, 64, 1600)));
        assertEquals(epochBefore, RoadCorridorTerrainPrefetch.worldTerrainEpoch());
        assertTrue(manager.isBuildPreviewCurrent(), "Distant unrelated block change must not stale preview");

        // 2) Underground block change (y=20, same surface Y=64) inside corridor chunk (0,0) MUST invalidate preview!
        assertTrue(RoadCorridorTerrainPrefetch.notifyWorldBlockChanged(
            "minecraft:overworld", new BlockPos(4, 20, 4)));
        assertTrue(RoadCorridorTerrainPrefetch.worldTerrainEpoch() > epochBefore);
        assertFalse(manager.isBuildPreviewCurrent(),
            "Underground terrain change in corridor chunk must immediately invalidate completed preview");
        assertTrue(manager.needsPreviewRecalc(),
            "needsPreviewRecalc must flip true when terrain epoch advances");

        // Attempting to build with stale terrain preview must refuse and clear/invalidate preview
        manager.buildRoadInWorld();
        assertFalse(manager.hasValidPreview(),
            "buildRoadInWorld must reject and invalidate stale-terrain preview");

        // 3) Re-seed preview after recalculation; water/gravity block change in chunk (2,0) also invalidates
        seedCompletedPreview(manager, worldSession.get(), RoadCorridorTerrainPrefetch.worldTerrainEpoch());
        assertTrue(manager.isBuildPreviewCurrent());
        assertTrue(RoadCorridorTerrainPrefetch.notifyWorldBlockChanged(
            "minecraft:overworld", new BlockPos(36, 64, 4)));
        assertFalse(manager.isBuildPreviewCurrent(),
            "Water/gravity block change in corridor chunk must invalidate preview");
    }

    // =========================================================================
    // TCA02: Coverage Semantics, Fallback Clarity & Cached vs Uncached Digest
    // =========================================================================

    @Test
    void tca02SamplerDistinguishesUnknownKnownNoGroundKnownNoWaterAndDelegates3DQueries() {
        TerrainSampler liveFallback = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d p) {
                return 70;
            }

            @Override
            public OptionalInt findExposedWaterSurface(Vec2d p) {
                return OptionalInt.of(63);
            }

            @Override
            public boolean isSolidBlock(int wx, int y, int wz) {
                return y <= 70;
            }

            @Override
            public boolean isFluidBlock(int wx, int y, int wz) {
                return y == 63;
            }

            @Override
            public boolean isGravityAffectedBlock(int wx, int y, int wz) {
                return y == 70;
            }
        };

        PrefetchedGroundTerrainSampler.Builder builder = new PrefetchedGroundTerrainSampler.Builder();
        builder.putColumn(10, 10, OptionalInt.of(64), OptionalInt.empty());  // known ground, known no water
        builder.putColumn(11, 10, OptionalInt.empty(), OptionalInt.empty()); // known void (no ground)
        builder.putColumn(12, 10, OptionalInt.of(60), OptionalInt.of(62));   // known ground + water
        // (99, 99) is NOT in builder -> UNKNOWN

        PrefetchedGroundTerrainSampler sampler = builder.build(liveFallback, IdentityCoordinateService.INSTANCE);
        assertEquals(PrefetchedGroundTerrainSampler.ColumnLookupState.KNOWN_GROUND, sampler.columnState(10, 10));
        assertEquals(PrefetchedGroundTerrainSampler.ColumnLookupState.KNOWN_NO_GROUND, sampler.columnState(11, 10));
        assertEquals(PrefetchedGroundTerrainSampler.ColumnLookupState.UNKNOWN, sampler.columnState(99, 99));
        assertTrue(sampler.isKnownNoWater(10, 10));
        assertFalse(sampler.isKnownNoWater(12, 10));
        assertFalse(sampler.isKnownNoWater(99, 99));

        // Surface & water queries
        assertEquals(64, sampler.sampleSurfaceY(new Vec2d(10, 10)));
        assertEquals(OptionalInt.empty(), sampler.findExposedWaterSurface(new Vec2d(10, 10)));
        assertEquals(OptionalInt.of(62), sampler.findExposedWaterSurface(new Vec2d(12, 10)));
        assertEquals(70, sampler.sampleSurfaceY(new Vec2d(99, 99)));
        assertEquals(OptionalInt.of(63), sampler.findExposedWaterSurface(new Vec2d(99, 99)));
        assertTrue(sampler.surfaceHitCount() >= 1);
        assertTrue(sampler.surfaceFallbackCount() >= 1);
        assertTrue(sampler.waterHitCount() >= 2);
        assertTrue(sampler.waterFallbackCount() >= 1);

        // 3D construction queries MUST always delegate to liveFallback
        assertTrue(sampler.isSolidBlock(10, 64, 10));
        assertTrue(sampler.isFluidBlock(10, 63, 10));
        assertTrue(sampler.isGravityAffectedBlock(10, 70, 10));
        assertTrue(sampler.isConstructionVolumeObstruction(10, 64, 10));
        assertFalse(sampler.isRoadClearableDecoration(10, 64, 10));
        assertEquals(70, sampler.sampleColumnTopY(new Vec2d(10, 10)));
        assertEquals(6L, sampler.constructionFallbackCount());

        // PrefetchStatus semantics: truncated or partial coverage NEVER reports COMPLETE or coversConstructionVoxels
        var complete = RoadCorridorTerrainPrefetch.PrefetchStatus.of(
            RoadCorridorTerrainPrefetch.Coverage.COMPLETE, 100, 100, false);
        assertEquals(RoadCorridorTerrainPrefetch.Readiness.SURFACE_COMPLETE, complete.readiness());
        assertFalse(complete.coversConstructionVoxels());

        var truncated = RoadCorridorTerrainPrefetch.PrefetchStatus.of(
            RoadCorridorTerrainPrefetch.Coverage.COMPLETE, 24_000, 24_000, true);
        assertEquals(RoadCorridorTerrainPrefetch.Coverage.PARTIAL, truncated.coverage());
        assertEquals(RoadCorridorTerrainPrefetch.Readiness.SURFACE_PARTIAL, truncated.readiness());
        assertFalse(truncated.coversConstructionVoxels());
    }

    @Test
    void tca02CachedPrefetchedSamplerMatchesUncachedLiveSamplerWithZeroDigestDiff() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("r-digest");
        road.setWidth(9);
        RoadNode n0 = network.createNode(new Vec2d(0, 0));
        RoadNode n1 = network.createNode(new Vec2d(40, 0));
        RoadNode n2 = network.createNode(new Vec2d(40, 30));
        network.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), road.getId());
        network.createEdge(n1.getId(), n2.getId(), List.of(n1.getPosition(), n2.getPosition()), road.getId());

        TerrainSampler liveTerrain = new FlatTerrainSampler(64);
        RoadSystemConfig config = RoadBenchmarkHarness.benchmarkConfig();
        RoadCorridorTerrainPrefetch.ColumnCollectResult collected =
            RoadCorridorTerrainPrefetch.collectProfileSampleColumns(
                network, IdentityCoordinateService.INSTANCE, config, (p, s) -> 1.0);
        PrefetchedGroundTerrainSampler.Builder builder = new PrefetchedGroundTerrainSampler.Builder();
        for (BlockPos col : collected.columns()) {
            builder.putGround(col.getX(), col.getZ(), 64);
        }
        PrefetchedGroundTerrainSampler cachedSampler =
            builder.build(liveTerrain, IdentityCoordinateService.INSTANCE);

        RoadGenerator gen = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        RoadNetworkGenerator netGen = new RoadNetworkGenerator(gen);

        GenerationResultDigest uncached = GenerationResultDigest.capture(netGen.generatePreview(network, liveTerrain));
        GenerationResultDigest cached = GenerationResultDigest.capture(netGen.generatePreview(network, cachedSampler));
        assertEquals(List.of(), uncached.diff(cached, 20),
            "Prefetched ground sampler must produce 0 GenerationResultDigest diffs vs live sampler");
        assertTrue(cachedSampler.surfaceHitCount() > 0, "Expected actual cache hits during generation");
    }

    // =========================================================================
    // TCA03: World Session Isolation & Stale Delayed Job Rejection
    // =========================================================================

    @Test
    void tca03IsolatesSameDimensionDifferentSavesAndDiscardsDelayedStaleJob() {
        AtomicReference<String> session = new AtomicReference<>("save-Alpha|minecraft:overworld");
        RoadCorridorTerrainPrefetch.installClientWorldAccess(sessionOnlyAccess(session));

        RoadNetwork network = singleEdgeNetwork(0, 0, 20, 0);
        RoadSystemConfig config = RoadBenchmarkHarness.benchmarkConfig();
        String fpAlpha = RoadCorridorTerrainPrefetch.fingerprint(
            network, null, config, IdentityCoordinateService.INSTANCE);

        // Switch to save-Beta (same minecraft:overworld dimension!) -> fingerprint MUST differ
        session.set("save-Beta|minecraft:overworld");
        String fpBeta = RoadCorridorTerrainPrefetch.fingerprint(
            network, null, config, IdentityCoordinateService.INSTANCE);
        assertNotEquals(fpAlpha, fpBeta,
            "Same dimension in different saves must produce distinct prefetch fingerprints");

        // Delayed inflight job started in save-Alpha completes after user switched to save-Beta
        List<BlockPos> cols = List.of(new BlockPos(0, 0, 0), new BlockPos(10, 0, 0));
        PrefetchedGroundTerrainSampler.Builder alphaBuilder = new PrefetchedGroundTerrainSampler.Builder();
        alphaBuilder.putGround(0, 0, 64);
        alphaBuilder.putGround(10, 0, 64);
        RoadCorridorTerrainPrefetch.installCompletedInflightForTest(
            "base-alpha", "save-Alpha|minecraft:overworld", "minecraft:overworld",
            cols, alphaBuilder, false, false);

        assertFalse(RoadCorridorTerrainPrefetch.pollCompleted(null),
            "Delayed job from save-Alpha must NOT be promoted when active session is save-Beta");
        assertEquals(0, RoadCorridorTerrainPrefetch.cachedKnownColumnCountForTest());
        assertTrue(RoadCorridorTerrainPrefetch.metricsSnapshot().staleDiscardCount() >= 1,
            "Stale cross-session job must increment staleDiscardCount");

        // TCB05: Same server & same overworld dimension after disconnect/reconnect (notifyWorldSessionReset)
        String beforeReconnect = RoadCorridorTerrainPrefetch.currentWorldSessionKey();
        String fpBeforeReconnect = RoadCorridorTerrainPrefetch.fingerprint(
            network, null, config, IdentityCoordinateService.INSTANCE);
        RoadCorridorTerrainPrefetch.notifyWorldSessionReset();
        String fpAfterReconnect = RoadCorridorTerrainPrefetch.fingerprint(
            network, null, config, IdentityCoordinateService.INSTANCE);
        assertNotEquals(fpBeforeReconnect, fpAfterReconnect,
            "Same server + dimension after reconnect must produce distinct session fingerprint");
        RoadCorridorTerrainPrefetch.installCompletedInflightForTest(
            "base-beta", beforeReconnect, "minecraft:overworld", cols, alphaBuilder, false, false);
        assertFalse(RoadCorridorTerrainPrefetch.pollCompleted(null),
            "Pre-disconnect delayed job must be discarded after reconnect");

        // TCB05: Blank world session identity must fail closed
        session.set("");
        RoadCorridorTerrainPrefetch.installCompletedInflightForTest(
            "base-blank", "", "minecraft:overworld", cols, alphaBuilder, false, false);
        assertFalse(RoadCorridorTerrainPrefetch.pollCompleted(null),
            "Blank world session must fail closed and refuse promotion");
    }

    // =========================================================================
    // TCA04: Local Chunk Invalidation & Separate Inflight Coverage
    // =========================================================================

    @Test
    void tca04LocalChunkInvalidationPreservesUnaffectedChunksAndStripsDirtyInflightChunks() {
        AtomicReference<String> session = new AtomicReference<>("save-city|minecraft:overworld");
        RoadCorridorTerrainPrefetch.installClientWorldAccess(sessionOnlyAccess(session));

        // 4 distinct chunks: (0,0), (1,0), (2,0), (3,0), 2 columns per chunk = 8 columns
        String activeSession = RoadCorridorTerrainPrefetch.currentWorldSessionKey();
        List<BlockPos> cols = List.of(
            new BlockPos(2, 0, 2), new BlockPos(6, 0, 2),     // chunk (0,0)
            new BlockPos(18, 0, 2), new BlockPos(22, 0, 2),   // chunk (1,0)
            new BlockPos(34, 0, 2), new BlockPos(38, 0, 2),   // chunk (2,0)
            new BlockPos(50, 0, 2), new BlockPos(54, 0, 2));  // chunk (3,0)
        PrefetchedGroundTerrainSampler.Builder builder = new PrefetchedGroundTerrainSampler.Builder();
        for (BlockPos c : cols) {
            builder.putGround(c.getX(), c.getZ(), 64);
        }
        RoadCorridorTerrainPrefetch.installCacheEntryForTest(
            "base-city", activeSession, "minecraft:overworld", cols, builder, false);
        assertEquals(8, RoadCorridorTerrainPrefetch.cachedKnownColumnCountForTest());
        assertEquals(RoadCorridorTerrainPrefetch.Coverage.COMPLETE,
            RoadCorridorTerrainPrefetch.currentCacheStatusForTest().coverage());

        // Modify a single block in chunk (1,0) -> ONLY the 2 columns in chunk (1,0) are evicted; 6 remain!
        assertTrue(RoadCorridorTerrainPrefetch.notifyWorldBlockChanged(
            "minecraft:overworld", new BlockPos(20, 64, 5)));
        assertEquals(6, RoadCorridorTerrainPrefetch.cachedKnownColumnCountForTest(),
            "Local chunk invalidation must preserve the 6 columns in unaffected chunks");
        assertEquals(1, RoadCorridorTerrainPrefetch.cachedDirtyChunkCountForTest());
        assertEquals(RoadCorridorTerrainPrefetch.Coverage.PARTIAL,
            RoadCorridorTerrainPrefetch.currentCacheStatusForTest().coverage());
        assertEquals(2L, RoadCorridorTerrainPrefetch.metricsSnapshot().lastLocalEvictedColumns());

        // Incremental repair of ONLY chunk (1,0) merges back and restores COMPLETE!
        List<BlockPos> repairCols = List.of(new BlockPos(18, 0, 2), new BlockPos(22, 0, 2));
        PrefetchedGroundTerrainSampler.Builder repairBuilder = new PrefetchedGroundTerrainSampler.Builder();
        repairBuilder.putGround(18, 2, 66);
        repairBuilder.putGround(22, 2, 66);
        RoadCorridorTerrainPrefetch.installCompletedInflightForTest(
            "base-city", activeSession, "minecraft:overworld", repairCols, repairBuilder, false, true);
        assertTrue(RoadCorridorTerrainPrefetch.pollCompleted(null));
        assertEquals(8, RoadCorridorTerrainPrefetch.cachedKnownColumnCountForTest());
        assertEquals(0, RoadCorridorTerrainPrefetch.cachedDirtyChunkCountForTest());
        assertEquals(RoadCorridorTerrainPrefetch.Coverage.COMPLETE,
            RoadCorridorTerrainPrefetch.currentCacheStatusForTest().coverage());

        // Separate inflight coverage: chunk modified while inflight is running gets stripped before promotion
        RoadCorridorTerrainPrefetch.clear();
        PrefetchedGroundTerrainSampler.Builder inflightBuilder = new PrefetchedGroundTerrainSampler.Builder();
        for (BlockPos c : cols) {
            inflightBuilder.putGround(c.getX(), c.getZ(), 64);
        }
        RoadCorridorTerrainPrefetch.installCompletedInflightForTest(
            "base-inflight", activeSession, "minecraft:overworld", cols, inflightBuilder, false, false);
        assertTrue(RoadCorridorTerrainPrefetch.notifyWorldBlockChanged(
            "minecraft:overworld", new BlockPos(52, 64, 2)), "Must hit inflight chunk (3,0)");
        assertTrue(RoadCorridorTerrainPrefetch.pollCompleted(null));
        assertEquals(6, RoadCorridorTerrainPrefetch.cachedKnownColumnCountForTest(),
            "Dirty inflight chunk (3,0) must be stripped before promotion so stale terrain never overwrites");
        assertEquals(RoadCorridorTerrainPrefetch.Coverage.PARTIAL,
            RoadCorridorTerrainPrefetch.currentCacheStatusForTest().coverage());

        // TCB02: Re-modifying the SAME chunk while dirtyRepair is in-flight prevents stale repair from reviving old data
        PrefetchedGroundTerrainSampler.Builder staleRepair = new PrefetchedGroundTerrainSampler.Builder();
        staleRepair.putGround(50, 2, 64);
        staleRepair.putGround(54, 2, 64);
        RoadCorridorTerrainPrefetch.installCompletedInflightForTest(
            "base-inflight", activeSession, "minecraft:overworld",
            List.of(new BlockPos(50, 0, 2), new BlockPos(54, 0, 2)), staleRepair, false, true);
        assertTrue(RoadCorridorTerrainPrefetch.notifyWorldBlockChanged(
            "minecraft:overworld", new BlockPos(50, 64, 2)), "Must mark in-flight repair chunk dirty");
        assertFalse(RoadCorridorTerrainPrefetch.pollCompleted(null),
            "Re-dirtied repair job must be discarded instead of reviving stale chunk");
        assertEquals(6, RoadCorridorTerrainPrefetch.cachedKnownColumnCountForTest(),
            "Unaffected 6 columns must remain intact while re-dirtied chunk stays evicted");
    }

    // =========================================================================
    // TCA05: Low-Allocation Terrain Probe Exact Equivalence & Edge Boundaries
    // =========================================================================

    @Test
    void tca05LowAllocationProbeMatchesDenseReferenceExactlyAcrossBoundaries() {
        // 1) Empty & zero-length edges
        RoadNetwork empty = new RoadNetwork();
        assertTrue(RoadWorldTerrainProbe.collectProbeStationsWithNormals(empty, 2.0, 512).isEmpty());
        assertTrue(RoadWorldTerrainProbe.collectProbeStationsWithNormals(empty, 2.0, 0).isEmpty());

        RoadNetwork zeroLen = singleEdgeNetwork(5, 5, 5, 5);
        assertTrue(RoadWorldTerrainProbe.collectProbeStationsWithNormals(zeroLen, 2.0, 512).isEmpty());

        // 2) Multi-road with sharp bend, reversal, and long edge (> 512 dense stations)
        RoadNetwork complex = new RoadNetwork();
        Road r1 = complex.createRoad("r-long");
        Road r2 = complex.createRoad("r-bend");
        RoadNode a = complex.createNode(new Vec2d(0, 0));
        RoadNode b = complex.createNode(new Vec2d(1500, 0));
        RoadNode c = complex.createNode(new Vec2d(1500, 200));
        RoadNode d = complex.createNode(new Vec2d(1400, 200)); // reversal
        complex.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), r1.getId());
        complex.createEdge(b.getId(), c.getId(), List.of(b.getPosition(), c.getPosition()), r2.getId());
        complex.createEdge(c.getId(), d.getId(), List.of(c.getPosition(), d.getPosition()), r2.getId());

        // maxStations = 1 boundary (must not divide by zero and must match first dense station!)
        List<RoadWorldTerrainProbe.ProbeStation> one =
            RoadWorldTerrainProbe.collectProbeStationsWithNormals(complex, 2.0, 1);
        assertEquals(1, one.size());
        assertEquals(denseReferenceCollect(complex, 2.0, 2).getFirst(), one.getFirst());

        // maxStations = 2, 17, 512 must match original dense-then-thin reference BIT-FOR-BIT!
        for (int max : new int[]{2, 17, 512}) {
            List<RoadWorldTerrainProbe.ProbeStation> actual =
                RoadWorldTerrainProbe.collectProbeStationsWithNormals(complex, 2.0, max);
            List<RoadWorldTerrainProbe.ProbeStation> expected =
                denseReferenceCollect(complex, 2.0, max);
            assertEquals(expected.size(), actual.size(), "Station count mismatch for max=" + max);
            for (int i = 0; i < expected.size(); i++) {
                assertEquals(expected.get(i).point(), actual.get(i).point(),
                    "Point mismatch at index " + i + " for max=" + max);
                assertEquals(expected.get(i).leftNormal(), actual.get(i).leftNormal(),
                    "Normal mismatch at index " + i + " for max=" + max);
            }
        }
    }

    private static List<RoadWorldTerrainProbe.ProbeStation> denseReferenceCollect(
            RoadNetwork network, double step, int maxStations) {
        double sampleStep = Math.max(0.5, step);
        List<RoadWorldTerrainProbe.ProbeStation> dense = new ArrayList<>();
        List<RoadEdge> edges = new ArrayList<>(network.getEdges().values());
        edges.sort(Comparator.comparing(e -> e != null && e.getId() != null ? e.getId() : ""));
        for (RoadEdge edge : edges) {
            List<Vec2d> path = RoadPlanGeometry.resolveEdgeCenterline(network, edge);
            if (path.size() < 2) {
                continue;
            }
            for (int i = 1; i < path.size(); i++) {
                Vec2d prev = path.get(i - 1);
                Vec2d curr = path.get(i);
                double len = prev.distance(curr);
                if (len < 1e-9) {
                    continue;
                }
                Vec2d tangent = curr.subtract(prev).normalize();
                Vec2d left = new Vec2d(-tangent.y, tangent.x);
                int segments = Math.max(1, (int) Math.ceil(len / sampleStep));
                if (i == 1) {
                    dense.add(new RoadWorldTerrainProbe.ProbeStation(prev, left));
                }
                for (int s = 1; s <= segments; s++) {
                    dense.add(new RoadWorldTerrainProbe.ProbeStation(prev.lerp(curr, (double) s / segments), left));
                }
            }
        }
        if (dense.size() <= maxStations) {
            return dense;
        }
        List<RoadWorldTerrainProbe.ProbeStation> thinned = new ArrayList<>(maxStations);
        double stride = (dense.size() - 1) / (double) (maxStations - 1);
        for (int i = 0; i < maxStations; i++) {
            int idx = Math.min(dense.size() - 1, (int) Math.round(i * stride));
            thinned.add(dense.get(idx));
        }
        return thinned;
    }

    private static IClientWorldAccess sessionOnlyAccess(AtomicReference<String> session) {
        return new IClientWorldAccess() {
            @Override
            public net.minecraft.world.World currentWorld() {
                return null;
            }

            @Override
            public String worldSessionKey() {
                return session.get();
            }

            @Override
            public boolean runOnIntegratedServer(
                    java.util.function.Consumer<com.plot.api.world.IIntegratedServerScheduler> task) {
                return false;
            }
        };
    }

    private static RoadNetwork singleEdgeNetwork(double x0, double z0, double x1, double z1) {
        RoadNetwork net = new RoadNetwork();
        Road road = net.createRoad("r");
        RoadNode a = net.createNode(new Vec2d(x0, z0));
        RoadNode b = net.createNode(new Vec2d(x1, z1));
        net.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());
        return net;
    }

    private static void seedCompletedPreview(
            RoadPreviewManager manager, String worldKey, long terrainEpoch) throws Exception {
        RoadGenerationResult aggregate = new RoadGenerationResult(10);
        BlockPos pos = new BlockPos(4, 65, 4);
        aggregate.placementRecords.put(pos, new BlockRecord(pos, "minecraft:air", "minecraft:stone"));
        setField(manager, "lastGenerationResult", aggregate);
        setField(manager, "previewNeedsRecalc", false);
        setField(manager, "previewWorldKey", worldKey);
        setField(manager, "previewWorldTerrainEpoch", terrainEpoch);
        setField(manager, "previewNetwork", new RoadNetwork());
    }

    @Test
    void lrb04CollectProfileSampleColumnsMatchesExactlyWithStationingReadCacheOnAndOff() {
        RoadNetwork net = new RoadNetwork();
        Road road = net.createRoad("lrb04-profile-cols");
        RoadNode prev = net.createNode(new Vec2d(0, 0));
        for (int i = 1; i <= 12; i++) {
            RoadNode curr = net.createNode(new Vec2d(i * 15.0, (i % 2) * 8.0));
            net.createEdge(prev.getId(), curr.getId(), List.of(prev.getPosition(), curr.getPosition()), road.getId());
            prev = curr;
        }
        RoadSystemConfig config = new RoadSystemConfig("test");

        RoadCorridorTerrainPrefetch.ColumnCollectResult uncached =
            RoadCorridorTerrainPrefetch.collectProfileSampleColumns(
                net, IdentityCoordinateService.INSTANCE, config, null);

        RoadCorridorTerrainPrefetch.ColumnCollectResult cached;
        com.plot.plugin.road.station.RoadStationingReadCache readCache =
            new com.plot.plugin.road.station.RoadStationingReadCache(net);
        try (var ignored = readCache.activate()) {
            cached = RoadCorridorTerrainPrefetch.collectProfileSampleColumns(
                net, IdentityCoordinateService.INSTANCE, config, null);
        }

        assertEquals(uncached.truncated(), cached.truncated(), "Truncation flag must match");
        assertEquals(uncached.columns(), cached.columns(),
            "Profile sample columns with RoadStationingReadCache active must match uncached exactly");
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
