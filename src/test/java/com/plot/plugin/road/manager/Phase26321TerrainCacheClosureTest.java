package com.plot.plugin.road.manager;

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
import com.plot.plugin.road.benchmark.GenerationResultDigest;
import com.plot.plugin.road.benchmark.RoadBenchmarkHarness;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.terrain.PrefetchedGroundTerrainSampler;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.3.2.1 地形缓存正确性收尾专项测试（TCB01–TCB05）：
 * <ul>
 *   <li>TCB01: 无预取缓存（多人服/截断尾段/外侧边坡）时，完整预览施工依赖区块仍可触发失效</li>
 *   <li>TCB02: 不可变 {@link PrefetchedGroundTerrainSampler.ColumnSnapshot} 并发一致性与局部修复再变脏防复活</li>
 *   <li>TCB03: 正常 UI 重算链路区分已确认局部修改、纯几何变更与未知来源地表变更</li>
 *   <li>TCB04: 实际 {@link RoadNetworkPreviewJob} 在途取消、PROJECTING 幽灵上传停止、旧任务回调不清除新任务</li>
 *   <li>TCB05: 空世界会话失败关闭 + 同服务器同维度断开重连隔离</li>
 * </ul>
 */
class Phase26321TerrainCacheClosureTest {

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
    // TCB01: Full Preview Construction Dependency Separate From Level-1 Prefetch
    // =========================================================================

    @Test
    void tcb01PreviewConstructionDependencyInvalidatesWithoutPrefetchCacheAndBeyondTruncation() throws Exception {
        // TCC01: Use REAL production MinecraftClientWorldAccess.worldSessionKey() formats!
        assertEquals("minecraft:overworld",
            RoadPreviewManager.extractWorldDimensionKey("minecraft:overworld|save:MyWorld#c1#s1"));
        assertEquals("minecraft:the_nether",
            RoadPreviewManager.extractWorldDimensionKey("minecraft:the_nether|remote:play.example.com:25565#c2"));

        AtomicReference<String> worldKey = new AtomicReference<>("minecraft:overworld|remote:mp.example.com");
        RoadPreviewManager manager = new RoadPreviewManager(
            new RoadProjectStatus(), PluginContext.from(ApplicationContext.getInstance()));
        manager.setWorldKeyLookup(worldKey::get);

        // TCC02: In-flight construction dependency registered at preview START invalidates even before applyPreviewResult
        RoadNetwork inflightNet = buildComplexJunctionNetwork();
        RoadCorridorTerrainPrefetch.registerInflightPreviewConstructionChunks(
            "minecraft:overworld",
            RoadCorridorTerrainPrefetch.computeConservativeNetworkChunkFootprint(
                inflightNet, IdentityCoordinateService.INSTANCE, 1));
        long epochBeforeInflightHit = RoadCorridorTerrainPrefetch.worldTerrainEpoch();
        assertTrue(RoadCorridorTerrainPrefetch.notifyWorldBlockChanged("minecraft:overworld", new BlockPos(0, 64, 0)),
            "In-flight construction dependency must trigger terrain epoch advance even before preview completes");
        assertTrue(RoadCorridorTerrainPrefetch.worldTerrainEpoch() > epochBeforeInflightHit);
        RoadCorridorTerrainPrefetch.clearInflightPreviewConstructionChunks();

        // Apply a preview with placements at chunk (0,0) and chunk (10,0) — NO Level-1 prefetch cache at all!
        RoadGenerationResult agg = new RoadGenerationResult(200);
        agg.placementRecords.put(new BlockPos(4, 65, 4), new BlockRecord(new BlockPos(4, 65, 4), "minecraft:air", "minecraft:stone"));
        agg.placementRecords.put(new BlockPos(164, 65, 4), new BlockRecord(new BlockPos(164, 65, 4), "minecraft:air", "minecraft:stone"));
        applyPreviewViaProductionMethod(manager, new RoadNetwork(), agg);

        assertTrue(manager.isBuildPreviewCurrent(), "Fresh preview must be buildable");

        // 1) Distant block outside ±1 chunk margin does NOT invalidate
        long epoch0 = RoadCorridorTerrainPrefetch.worldTerrainEpoch();
        assertFalse(RoadCorridorTerrainPrefetch.notifyWorldBlockChanged("minecraft:overworld", new BlockPos(900, 64, 900)));
        assertEquals(epoch0, RoadCorridorTerrainPrefetch.worldTerrainEpoch());
        assertTrue(manager.isBuildPreviewCurrent());

        // 2) Block in ±1 margin chunk (11,0) (e.g. outer batter / truncated tail, NO prefetch cache!) MUST invalidate!
        assertTrue(RoadCorridorTerrainPrefetch.notifyWorldBlockChanged("minecraft:overworld", new BlockPos(178, 50, 4)),
            "Block inside conservative construction margin must trigger invalidation even without prefetch cache");
        assertTrue(RoadCorridorTerrainPrefetch.worldTerrainEpoch() > epoch0);
        assertFalse(manager.isBuildPreviewCurrent(), "Completed preview must become stale immediately");
        assertTrue(manager.needsPreviewRecalc());
    }

    // =========================================================================
    // TCB02: Concurrent Immutable Snapshot Consistency
    // =========================================================================

    @Test
    void tcb02ConcurrentSnapshotReadsAndLocalEvictionsNeverTearOrThrowCme() throws Exception {
        PrefetchedGroundTerrainSampler.Builder builder = new PrefetchedGroundTerrainSampler.Builder();
        for (int cx = 0; cx < 16; cx++) {
            for (int x = 0; x < 8; x++) {
                builder.putColumn(cx * 16 + x, 4, OptionalInt.of(64 + cx), x % 2 == 0 ? OptionalInt.of(62) : OptionalInt.empty());
            }
        }
        AtomicReference<PrefetchedGroundTerrainSampler.ColumnSnapshot> published =
            new AtomicReference<>(builder.toImmutableSnapshot());
        Object lock = new Object();
        AtomicBoolean stop = new AtomicBoolean(false);
        CountDownLatch started = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            Future<?> writer = pool.submit(() -> {
                started.countDown();
                for (int cx = 0; cx < 16; cx++) {
                    synchronized (lock) {
                        builder.removeColumnsInChunk(RoadCorridorTerrainPrefetch.packChunkKey(cx * 16, 4));
                        published.set(builder.toImmutableSnapshot());
                    }
                    Thread.yield();
                }
                stop.set(true);
            });

            List<Future<Integer>> readers = new ArrayList<>();
            for (int r = 0; r < 2; r++) {
                readers.add(pool.submit(() -> {
                    started.await();
                    int reads = 0;
                    while (!stop.get() || reads < 50) {
                        PrefetchedGroundTerrainSampler.ColumnSnapshot snap = published.get();
                        assertNotNull(snap);
                        // Invariant: ground and water keys must ALWAYS be a subset of knownColumns (no torn state)
                        assertTrue(snap.knownColumns().containsAll(snap.groundByColumn().keySet()),
                            "Torn snapshot: groundByColumn not subset of knownColumns");
                        assertTrue(snap.knownColumns().containsAll(snap.waterByColumn().keySet()),
                            "Torn snapshot: waterByColumn not subset of knownColumns");
                        // Iterating immutable snapshot must never throw ConcurrentModificationException
                        int count = 0;
                        for (Long ignored : snap.knownColumns()) {
                            count++;
                        }
                        assertEquals(snap.knownCount(), count);
                        reads++;
                        if (stop.get() && reads >= 50) {
                            break;
                        }
                    }
                    return reads;
                }));
            }
            writer.get();
            for (Future<Integer> rf : readers) {
                assertTrue(rf.get() >= 50);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // =========================================================================
    // TCB03: Normal UI Recalculation Preserves Confirmed Local Eviction
    // =========================================================================

    @Test
    void tcb03UiRecalcPreservesLocalEvictionAndDistinguishesGeometryVsUnknownSurfaceChange() {
        RoadPreviewManager manager = new RoadPreviewManager(
            new RoadProjectStatus(), PluginContext.from(ApplicationContext.getInstance()));

        // Initial baseline: geometry=100, surface=200, cacheReady=true -> REUSE_CACHE
        assertEquals(RoadPreviewManager.TerrainResampleDecision.REUSE_CACHE,
            manager.evaluateTerrainResampleDecision(100L, 200L, true));

        // 1) Confirmed local block change (register preview chunk & fire notifyWorldBlockChanged) ->
        // even though surface fingerprint changed (200 -> 201), UI recalc MUST preserve local eviction!
        RoadCorridorTerrainPrefetch.registerPreviewConstructionChunks(
            "minecraft:overworld", Set.of(RoadCorridorTerrainPrefetch.packChunkKey(10, 10)));
        assertTrue(RoadCorridorTerrainPrefetch.notifyWorldBlockChanged("minecraft:overworld", new BlockPos(10, 64, 10)));
        assertEquals(RoadPreviewManager.TerrainResampleDecision.PRESERVE_LOCAL_EVICTION,
            manager.evaluateTerrainResampleDecision(100L, 201L, true),
            "Confirmed local change must NOT trigger full wipe when cache is still usable");

        // 2) Pure road geometry change (100 -> 101) with changed probe stations (201 -> 300) -> GEOMETRY_ONLY!
        assertEquals(RoadPreviewManager.TerrainResampleDecision.GEOMETRY_ONLY,
            manager.evaluateTerrainResampleDecision(101L, 300L, true),
            "Moving road geometry must NOT wipe world terrain epoch");

        // 3) Unknown-source surface change (e.g., /fill: geometry stays 101, no local event, surface 300 -> 400) -> FORCE_FULL_RESAMPLE!
        assertEquals(RoadPreviewManager.TerrainResampleDecision.FORCE_FULL_RESAMPLE,
            manager.evaluateTerrainResampleDecision(101L, 400L, true),
            "Unknown-source surface change must conservatively force full resample");

        // 4) TCC04: Mixed terrain edit (confirmed local block break + unknown change in unaffected chunks) -> FORCE_FULL_RESAMPLE!
        assertTrue(RoadCorridorTerrainPrefetch.notifyWorldBlockChanged("minecraft:overworld", new BlockPos(10, 64, 10)));
        assertEquals(RoadPreviewManager.TerrainResampleDecision.FORCE_FULL_RESAMPLE,
            manager.evaluateTerrainResampleDecision(101L, 401L, true, true),
            "Mixed local + unaffected-area change must conservatively force full resample");
    }

    // =========================================================================
    // TCB04: Real RoadNetworkPreviewJob Cancellation, PROJECTING Stop & Old-Job Guard
    // =========================================================================

    @Test
    void tcb04TerrainChangeCancelsInflightAndProjectingJobWithoutClobberingNewJob() throws Exception {
        AtomicReference<String> worldKey = new AtomicReference<>("save-1|minecraft:overworld");
        RoadPreviewManager manager = new RoadPreviewManager(
            new RoadProjectStatus(), PluginContext.from(ApplicationContext.getInstance()));
        manager.setWorldKeyLookup(worldKey::get);

        // 1) Real RoadNetworkPreviewJob in PROJECTING phase: bumping terrain epoch MUST cancel & clear ghosts
        RoadNetworkPreviewJob job1 = new RoadNetworkPreviewJob(new RoadNetwork(), true, null, manager);
        setField(manager, "previewJob", job1);
        setField(job1, "phase", RoadNetworkPreviewJob.Phase.PROJECTING);
        RoadCorridorTerrainPrefetch.notifyWorldTerrainChanged();
        job1.tick();
        assertEquals(RoadNetworkPreviewJob.Phase.CANCELLED, job1.phase(),
            "Terrain epoch change during PROJECTING must cancel job immediately");
        assertTrue(manager.needsPreviewRecalc());

        // 2) Old job's fail/invalidate callback MUST NOT clobber a newer active job's state
        RoadNetworkPreviewJob oldJob = new RoadNetworkPreviewJob(new RoadNetwork(), false, null, manager);
        RoadNetworkPreviewJob newJob = new RoadNetworkPreviewJob(new RoadNetwork(), false, null, manager);
        setField(manager, "previewJob", newJob);
        RoadGenerationResult freshAgg = new RoadGenerationResult(50);
        freshAgg.placementRecords.put(new BlockPos(1, 65, 1), new BlockRecord(new BlockPos(1, 65, 1), "minecraft:air", "minecraft:stone"));
        setField(manager, "lastGenerationResult", freshAgg);
        setField(manager, "previewWorldKey", worldKey.get());
        setField(manager, "previewWorldTerrainEpoch", RoadCorridorTerrainPrefetch.worldTerrainEpoch());
        setField(manager, "previewNeedsRecalc", false);

        manager.failPreviewJob(oldJob, new RuntimeException("stale failure"));
        manager.invalidateStaleInflightPreviewJob(oldJob);
        assertSame(freshAgg, manager.getLastGenerationResult(),
            "Old job callbacks must NEVER clear results belonging to a newer job");
        assertTrue(manager.hasValidPreview());
    }

    // =========================================================================
    // TCB05: Blank World Session Fail-Closed & Same-Server Reconnect Isolation
    // =========================================================================

    @Test
    void tcb05BlankWorldSessionFailsClosedAndReconnectIsolatesSameServerDimension() {
        // 1) Blank session key must fail closed on pollCompleted
        RoadCorridorTerrainPrefetch.installClientWorldAccess(IClientWorldAccess.unavailable());
        assertFalse(RoadCorridorTerrainPrefetch.pollCompleted(null));

        // 2) Same server + same overworld dimension before vs after disconnect/reconnect
        AtomicReference<String> serverSession = new AtomicReference<>("play.example.com|minecraft:overworld");
        RoadCorridorTerrainPrefetch.installClientWorldAccess(new IClientWorldAccess() {
            @Override public net.minecraft.world.World currentWorld() { return null; }
            @Override public String worldSessionKey() { return serverSession.get(); }
            @Override public boolean runOnIntegratedServer(java.util.function.Consumer<com.plot.api.world.IIntegratedServerScheduler> task) { return false; }
        });

        RoadNetwork net = buildComplexJunctionNetwork();
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        String fpBeforeDisconnect = RoadCorridorTerrainPrefetch.cacheStatus(net, null, cfg, IdentityCoordinateService.INSTANCE).toString();
        assertNotNull(fpBeforeDisconnect);

        long epochBeforeReset = RoadCorridorTerrainPrefetch.worldTerrainEpoch();
        // TCC03: Simulate disconnect & reconnect to the exact same server & dimension!
        String unifiedBefore = RoadCorridorTerrainPrefetch.unifiedWorldSessionKey(serverSession.get());
        RoadCorridorTerrainPrefetch.notifyWorldSessionReset();
        String unifiedAfter = RoadCorridorTerrainPrefetch.unifiedWorldSessionKey(serverSession.get());
        assertNotEquals(unifiedBefore, unifiedAfter, "Session reset must change unified session key");
        assertTrue(RoadCorridorTerrainPrefetch.worldTerrainEpoch() > epochBeforeReset,
            "TCC03: World session reset must also advance worldTerrainEpoch to invalidate previews");
        assertFalse(RoadCorridorTerrainPrefetch.isPrefetchPending());
    }

    // =========================================================================
    // Section 7: Complex Junction + Gravity/Water Terrain Cached vs Uncached Digest
    // =========================================================================

    @Test
    void section7ComplexJunctionWithGravityAndWaterProducesZeroDigestDiffBetweenCachedAndLive() {
        RoadNetwork net = buildComplexJunctionNetwork();
        TerrainSampler live = new TerrainSampler() {
            @Override public int sampleSurfaceY(Vec2d p) { return (p.x > 10 && p.x < 22) ? 60 : 66; }
            @Override public OptionalInt findExposedWaterSurface(Vec2d p) {
                return (p.x > 10 && p.x < 22) ? OptionalInt.of(63) : OptionalInt.empty();
            }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= sampleSurfaceY(new Vec2d(x, z)); }
            @Override public boolean isFluidBlock(int x, int y, int z) { return x > 10 && x < 22 && y > 60 && y <= 63; }
            @Override public boolean isGravityAffectedBlock(int x, int y, int z) { return y == 66 && x < 0; }
        };

        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        PrefetchedGroundTerrainSampler.Builder builder = new PrefetchedGroundTerrainSampler.Builder();
        for (int x = -35; x <= 35; x += 2) {
            for (int z = -35; z <= 35; z += 2) {
                Vec2d pt = new Vec2d(x, z);
                builder.putColumn(x, z, OptionalInt.of(live.sampleSurfaceY(pt)), live.findExposedWaterSurface(pt));
            }
        }
        PrefetchedGroundTerrainSampler cached = new PrefetchedGroundTerrainSampler(
            live, IdentityCoordinateService.INSTANCE, builder.toImmutableSnapshot());

        RoadGenerator gen = new RoadGenerator(cfg, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        RoadNetworkGenerator netGen = new RoadNetworkGenerator(gen);
        GenerationResultDigest liveDigest = GenerationResultDigest.capture(netGen.generatePreview(net, live));
        GenerationResultDigest cachedDigest = GenerationResultDigest.capture(netGen.generatePreview(net, cached));
        assertEquals(List.of(), liveDigest.diff(cachedDigest, 20),
            "Complex junction with water & gravity blocks must have 0 GenerationResultDigest diffs");
        assertTrue(cached.surfaceHitCount() > 0);
        assertTrue(cached.constructionFallbackCount() > 0, "3D gravity/fluid/solid queries must still use live fallback");
    }

    private static RoadNetwork buildComplexJunctionNetwork() {
        RoadNetwork net = new RoadNetwork();
        Road r1 = net.createRoad("ew");
        Road r2 = net.createRoad("ns");
        r1.setWidth(7);
        r2.setWidth(7);
        RoadNode w = net.createNode(new Vec2d(-30, 0));
        RoadNode c = net.createNode(new Vec2d(0, 0));
        RoadNode e = net.createNode(new Vec2d(30, 0));
        RoadNode n = net.createNode(new Vec2d(0, -30));
        RoadNode s = net.createNode(new Vec2d(0, 30));
        net.createEdge(w.getId(), c.getId(), List.of(w.getPosition(), c.getPosition()), r1.getId());
        net.createEdge(c.getId(), e.getId(), List.of(c.getPosition(), e.getPosition()), r1.getId());
        net.createEdge(n.getId(), c.getId(), List.of(n.getPosition(), c.getPosition()), r2.getId());
        net.createEdge(c.getId(), s.getId(), List.of(c.getPosition(), s.getPosition()), r2.getId());
        return net;
    }

    private static void applyPreviewViaProductionMethod(
            RoadPreviewManager manager, RoadNetwork network, RoadGenerationResult agg) throws Exception {
        RoadNetworkGenerator.PreviewResult previewResult = new RoadNetworkGenerator.PreviewResult(
            network, agg, Map.of(), Map.of(), new RoadNetworkGenerator.NetworkGenerationResult(), Map.of());
        Method apply = RoadPreviewManager.class.getDeclaredMethod(
            "applyPreviewResult",
            RoadNetwork.class,
            RoadNetworkGenerator.PreviewResult.class,
            boolean.class,
            boolean.class,
            long.class);
        apply.setAccessible(true);
        try {
            apply.invoke(
                manager,
                network,
                previewResult,
                false,
                false,
                Math.max(1L, RoadCorridorTerrainPrefetch.worldTerrainEpoch()));
        } catch (java.lang.reflect.InvocationTargetException ignored) {
            // Optional UI/status side effects in headless unit tests
        }
    }

    // =========================================================================
    // LRB01–LRB03: Chunk-aware unaffected surface change, continuous footprint, atomic handoff
    // =========================================================================

    @Test
    void lrb01MixedChunkSurfaceChangeTriggersFullResampleWhileDirtyOnlyPreservesLocal() throws Exception {
        RoadNetwork net = new RoadNetwork();
        Road road = net.createRoad("lrb01-road");
        RoadNode n0 = net.createNode(new Vec2d(2, 8));
        RoadNode n1 = net.createNode(new Vec2d(96, 8)); // centered at z=8 inside chunk z=0, spans chunks x=0..6
        net.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), road.getId());
        RoadSystemConfig config = new RoadSystemConfig("test");

        TerrainSampler baseTerrain = new FlatTerrainSampler(64);
        Map<Long, Long> prevByChunk = com.plot.plugin.road.terrain.RoadWorldTerrainProbe
            .surfaceFingerprintsByChunk(net, baseTerrain, config, IdentityCoordinateService.INSTANCE);
        assertTrue(prevByChunk.size() >= 4, "Multi-chunk road must produce per-chunk fingerprints");

        RoadPreviewManager manager = new RoadPreviewManager(
            new RoadProjectStatus(), PluginContext.from(ApplicationContext.getInstance()));

        // Case A: ONLY chunk (0, 0) changed AND chunk (0, 0) is already in locally dirty set
        TerrainSampler onlyDirtyChunkChanged = new TerrainSampler() {
            @Override public int sampleSurfaceY(Vec2d p) { return (p.x >= 0 && p.x < 16) ? 68 : 64; }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= ((x >= 0 && x < 16) ? 68 : 64); }
        };
        Map<Long, Long> currDirtyOnly = com.plot.plugin.road.terrain.RoadWorldTerrainProbe
            .surfaceFingerprintsByChunk(net, onlyDirtyChunkChanged, config, IdentityCoordinateService.INSTANCE);
        long chunk0 = RoadCorridorTerrainPrefetch.packChunkKey(0, 0);
        boolean unaffectedA = RoadPreviewManager.hasUnaffectedChunkSurfaceChange(prevByChunk, currDirtyOnly, Set.of(chunk0));
        assertFalse(unaffectedA, "When only locally-dirty chunk 0 changed, unaffected chunks must report false");
        // Seed baseline & simulate 1 confirmed local invalidation
        manager.evaluateTerrainResampleDecision(100L, 200L, true, false);
        setField(manager, "lastSeenLocalInvalidationCount", RoadCorridorTerrainPrefetch.localInvalidationCount() - 1L);
        assertEquals(
            RoadPreviewManager.TerrainResampleDecision.PRESERVE_LOCAL_EVICTION,
            manager.evaluateTerrainResampleDecision(100L, 201L, true, unaffectedA));

        // Case B: Chunk 0 is locally dirty AND chunk 4 ALSO changed via unnotified /fill
        TerrainSampler mixedTerrain = new TerrainSampler() {
            @Override public int sampleSurfaceY(Vec2d p) {
                if (p.x >= 0 && p.x < 16) return 68;
                if (p.x >= 64 && p.x < 80) return 71;
                return 64;
            }
            @Override public boolean isSolidBlock(int x, int y, int z) {
                int sy = (x >= 0 && x < 16) ? 68 : ((x >= 64 && x < 80) ? 71 : 64);
                return y <= sy;
            }
        };
        Map<Long, Long> currMixed = com.plot.plugin.road.terrain.RoadWorldTerrainProbe
            .surfaceFingerprintsByChunk(net, mixedTerrain, config, IdentityCoordinateService.INSTANCE);
        boolean unaffectedB = RoadPreviewManager.hasUnaffectedChunkSurfaceChange(prevByChunk, currMixed, Set.of(chunk0));
        assertTrue(unaffectedB, "Unnotified surface change in unaffected chunk 4 must be detected");
        setField(manager, "lastSeenLocalInvalidationCount", RoadCorridorTerrainPrefetch.localInvalidationCount() - 1L);
        assertEquals(
            RoadPreviewManager.TerrainResampleDecision.FORCE_FULL_RESAMPLE,
            manager.evaluateTerrainResampleDecision(100L, 202L, true, unaffectedB));
    }

    @Test
    void lrb02ConservativeFootprintCoversLongStraightIntermediateChunksAndWidth() {
        RoadNetwork net = new RoadNetwork();
        Road road = net.createRoad("lrb02-long-straight");
        RoadSystemConfig config = new RoadSystemConfig("test");
        road.getCrossSection().getCarriageway().setLaneCount(4);
        road.getCrossSection().getCarriageway().syncLaneCount(4);
        RoadNode n0 = net.createNode(new Vec2d(0, 0));
        RoadNode n1 = net.createNode(new Vec2d(320, 0)); // 2-endpoint 320-block straight
        net.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), road.getId());

        Set<Long> footprint = RoadCorridorTerrainPrefetch.computeConservativeNetworkChunkFootprint(
            net, IdentityCoordinateService.INSTANCE, config, 1);
        // Every intermediate chunk along x=0..320 (cx = 0..20) must be covered!
        for (int cx = 0; cx <= 20; cx++) {
            assertTrue(footprint.contains(RoadCorridorTerrainPrefetch.packChunkKey(cx, 0)),
                "Missing intermediate chunk cx=" + cx + " along 320-block 2-endpoint straight");
        }
        // Lateral width/slope margin chunks (cz = -1, +1) must also be covered at midpoint cx = 10
        assertTrue(footprint.contains(RoadCorridorTerrainPrefetch.packChunkKey(10, 1)),
            "Missing lateral margin chunk (10, 1)");
        assertTrue(footprint.contains(RoadCorridorTerrainPrefetch.packChunkKey(10, -1)),
            "Missing lateral margin chunk (10, -1)");
    }

    @Test
    void lrb03AtomicInflightToCompletedHandoffHasZeroDetectionGap() {
        long chunkInflight = RoadCorridorTerrainPrefetch.packChunkKey(84, 4);
        long chunkCompleted = RoadCorridorTerrainPrefetch.packChunkKey(84, 4);
        RoadCorridorTerrainPrefetch.registerInflightPreviewConstructionChunks(
            "minecraft:overworld", Set.of(chunkInflight));

        long epochBeforeHandoff = RoadCorridorTerrainPrefetch.worldTerrainEpoch();
        // Atomic handoff from inflight -> completed
        RoadCorridorTerrainPrefetch.promoteInflightToCompletedPreviewConstructionChunks(
            "minecraft:overworld", Set.of(chunkCompleted));

        // Immediately after handoff, a block change in that chunk must still bump worldTerrainEpoch!
        RoadCorridorTerrainPrefetch.notifyWorldBlockChanged("minecraft:overworld", new BlockPos(84, 65, 4));
        assertTrue(RoadCorridorTerrainPrefetch.worldTerrainEpoch() > epochBeforeHandoff,
            "Block change immediately after atomic handoff must still invalidate via completed construction chunks");
        assertTrue(RoadCorridorTerrainPrefetch.dirtyChunkKeysSnapshot().contains(chunkCompleted),
            "LRB01: Confirmed dirty chunk must persist in cumulative baseline snapshot");
        RoadCorridorTerrainPrefetch.clearConfirmedDirtyChunksBaseline();
        assertFalse(RoadCorridorTerrainPrefetch.dirtyChunkKeysSnapshot().contains(chunkCompleted));
    }

    @Test
    void lrb01SimultaneousGeometryAndUnknownSurfaceChangeForcesFullResample() {
        RoadPreviewManager manager = new RoadPreviewManager(
            new RoadProjectStatus(), PluginContext.from(ApplicationContext.getInstance()));
        // Seed baseline (geometry=100, surface=200)
        manager.evaluateTerrainResampleDecision(100L, 200L, true, false);
        // Both geometry (100->101) AND unknown surface (200->205 / unaffectedChanged=true) change simultaneously!
        assertEquals(
            RoadPreviewManager.TerrainResampleDecision.FORCE_FULL_RESAMPLE,
            manager.evaluateTerrainResampleDecision(101L, 205L, true, true),
            "Simultaneous geometry and unknown terrain surface change must NOT be swallowed as GEOMETRY_ONLY");
    }

    @Test
    void lrb02FootprintExpandsForSlopeBatterMaxRunAndCornerRadius() {
        RoadNetwork net = new RoadNetwork();
        Road road = net.createRoad("lrb02-wide-slope");
        RoadSystemConfig config = new RoadSystemConfig("test");
        config.setIncludeSlopeBatter(true);
        config.setSlopeBatterMaxRunBlocks(24);
        RoadNode n0 = net.createNode(new Vec2d(0, 0));
        n0.setCornerRadius(12.0);
        RoadNode n1 = net.createNode(new Vec2d(64, 0));
        net.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), road.getId());

        Set<Long> footprint = RoadCorridorTerrainPrefetch.computeConservativeNetworkChunkFootprint(
            net, IdentityCoordinateService.INSTANCE, config, 0);
        // With 24-block slope run + half-width + 4m margin (> 32 blocks), chunk cz = +2 and -2 at midpoint must be covered!
        assertTrue(footprint.contains(RoadCorridorTerrainPrefetch.packChunkKey(32, 32)),
            "Footprint must cover outer slope batter run at z=+32");
        assertTrue(footprint.contains(RoadCorridorTerrainPrefetch.packChunkKey(32, -32)),
            "Footprint must cover outer slope batter run at z=-32");
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }
}
