package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.WorldViewBounds;
import com.plot.core.material.MaterialMix;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.async.RoadPreviewAsyncExecutor;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.async.RoadPreviewFrameDiagnostics;
import com.plot.plugin.road.async.RoadPreviewRequest;
import com.plot.plugin.road.benchmark.GenerationResultDigest;
import com.plot.plugin.road.benchmark.RoadBenchmarkScenarioCatalog;
import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.pipeline.EdgeGenerationResult;
import com.plot.plugin.road.pipeline.RoadIncrementalGenerationCache;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.plugin.road.tunnel.TunnelShape;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.4.1 (IEC01–IEC02, APA02, APA06, APA07, APA08) 异步预览基础架构与线程安全回归测试。
 */
class Phase2641AsyncPreviewFoundationsTest {

    @BeforeEach
    void setUp() {
        RoadCorridorTerrainPrefetch.clear();
    }

    @AfterEach
    void tearDown() {
        RoadCorridorTerrainPrefetch.clear();
    }

    // =========================================================================
    // IEC01: 并发 clear / purge / get / putIfEpochMatches 与延迟旧任务回写拦截
    // =========================================================================

    @Test
    void iec01ConcurrentClearPurgeGetPutAndDelayedStaleWorkerNeverPollutesOrThrows() throws Exception {
        RoadIncrementalGenerationCache cache = new RoadIncrementalGenerationCache(
            256, 128, 500_000L, 100_000L, 550_000L, 50_000L);

        // 构造真实轻量边结果用于并发读写
        RoadSystemConfig cfg = new RoadSystemConfig("iec01");
        RoadNetwork net = buildSimpleTwoEdgeNetwork();
        RoadNetworkGenerator gen = new RoadNetworkGenerator(new RoadGenerator(
            cfg, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
        gen.setIncrementalCacheEnabled(false);
        RoadGenerationResult sampleEdge = gen.generatePreview(net, new FlatTerrainSampler(64))
            .networkResult().getEdgeResults().values().iterator().next();
        EdgeGenerationResult sampleOutcome = EdgeGenerationResult.success(sampleEdge);

        // 1. 延迟旧任务回写必须被原子 clearEpoch 门禁拦截
        long oldEpoch = cache.clearEpoch();
        RoadIncrementalGenerationCache.EdgeCacheKey staleKey =
            new RoadIncrementalGenerationCache.EdgeCacheKey("e-stale", 11L, 22L);
        cache.clear(); // 主线程清理 -> clearEpoch 递增
        boolean written = cache.putEdgeIfEpochMatches(staleKey, sampleOutcome, "worldA", 1L, oldEpoch);
        assertFalse(written, "IEC01: Delayed stale worker with old clearEpoch must be atomically rejected");
        assertEquals(0, cache.stats().cachedEdgeCount());
        assertTrue(cache.stats().staleEpochWriteRejectionCount() >= 1L);

        // 2. 多线程并发压测（读/写/stats/clear/purge 同时执行，无 ConcurrentModificationException）
        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<?>> futures = new ArrayList<>();
        AtomicInteger ops = new AtomicInteger();
        for (int t = 0; t < threads; t++) {
            final int tid = t;
            futures.add(pool.submit(() -> {
                for (int i = 0; i < 150; i++) {
                    long ep = cache.clearEpoch();
                    var k = new RoadIncrementalGenerationCache.EdgeCacheKey("e-" + tid + "-" + (i % 12), tid, i);
                    if (tid == 0 && i % 25 == 0) {
                        cache.clear();
                    } else if (tid == 1 && i % 20 == 0) {
                        cache.purgeStaleEntries("worldA", (i / 20) + 1L);
                    } else {
                        cache.putEdgeIfEpochMatches(k, sampleOutcome, "worldA", (i / 20) + 1L, ep);
                        cache.getEdgeIfEpochMatches(k, ep);
                        cache.stats();
                    }
                    ops.incrementAndGet();
                }
            }));
        }
        for (Future<?> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdownNow();
        assertEquals(threads * 150, ops.get());
        cache.clear();
        assertEquals(0, cache.stats().cachedEdgeCount());
        assertEquals(0L, cache.stats().currentTotalWeight());
    }

    // =========================================================================
    // IEC02: 区分条目数淘汰、分域重量淘汰与总重量淘汰
    // =========================================================================

    @Test
    void iec02EvictionCountersDistinguishCountDomainWeightAndTotalWeight() {
        RoadSystemConfig cfg = new RoadSystemConfig("iec02");
        RoadNetwork net = buildSimpleTwoEdgeNetwork();
        RoadNetworkGenerator gen = new RoadNetworkGenerator(new RoadGenerator(
            cfg, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
        gen.setIncrementalCacheEnabled(false);
        RoadGenerationResult sampleEdge = gen.generatePreview(net, new FlatTerrainSampler(64))
            .networkResult().getEdgeResults().values().iterator().next();
        long singleWeight = RoadIncrementalGenerationCache.estimateEdgeWeight(sampleEdge);
        assertTrue(singleWeight > 0L);
        EdgeGenerationResult outcome = EdgeGenerationResult.success(sampleEdge);

        // 1. 仅触发条目数上限淘汰
        RoadIncrementalGenerationCache countCapCache = new RoadIncrementalGenerationCache(
            2, 10, singleWeight * 100L, 100_000L, singleWeight * 200L, singleWeight * 10L);
        for (int i = 0; i < 4; i++) {
            countCapCache.putEdge(new RoadIncrementalGenerationCache.EdgeCacheKey("c" + i, i, i), outcome);
        }
        var stCount = countCapCache.stats();
        assertEquals(2L, stCount.countEvictionCount());
        assertEquals(0L, stCount.domainWeightEvictionCount());
        assertEquals(0L, stCount.totalWeightEvictionCount());

        // 2. 仅触发单边分域重量上限淘汰（条目上限足够大）
        RoadIncrementalGenerationCache domainWeightCache = new RoadIncrementalGenerationCache(
            100, 10, singleWeight * 2L, 100_000L, singleWeight * 100L, singleWeight * 2L);
        for (int i = 0; i < 4; i++) {
            domainWeightCache.putEdge(new RoadIncrementalGenerationCache.EdgeCacheKey("dw" + i, i, i), outcome);
        }
        var stDomain = domainWeightCache.stats();
        assertEquals(0L, stDomain.countEvictionCount());
        assertEquals(2L, stDomain.domainWeightEvictionCount());
        assertEquals(0L, stDomain.totalWeightEvictionCount());

        // 3. 仅触发总重量上限淘汰（条目上限与分域重量上限均大于总重量上限）
        RoadIncrementalGenerationCache totalWeightCache = new RoadIncrementalGenerationCache(
            100, 10, singleWeight * 10L, 100_000L, singleWeight * 2L, singleWeight * 2L);
        for (int i = 0; i < 4; i++) {
            totalWeightCache.putEdge(new RoadIncrementalGenerationCache.EdgeCacheKey("tw" + i, i, i), outcome);
        }
        var stTotal = totalWeightCache.stats();
        assertEquals(0L, stTotal.countEvictionCount());
        assertEquals(0L, stTotal.domainWeightEvictionCount());
        assertEquals(2L, stTotal.totalWeightEvictionCount());
    }

    // =========================================================================
    // APA02: RoadPreviewRequest 真正深拷贝隔离配置、路网与坐标投影
    // =========================================================================

    @Test
    void apa02ImmutableRequestIsolatesLiveRoadConfigAndCoordinateProjectionMutations() {
        RoadNetwork liveNet = buildSimpleTwoEdgeNetwork();
        RoadSystemConfig liveConfig = new RoadSystemConfig("apa02");
        liveConfig.setRoadWidth(7);
        liveConfig.setSelectedMaterial(MaterialMix.single("minecraft:gray_concrete"));
        liveConfig.getTunnelStyle().setShape(TunnelShape.ARCH);

        MutableScaleCoordinateService liveCoords = new MutableScaleCoordinateService(1.0);
        TerrainSampler flat = new FlatTerrainSampler(64);

        // 先捕获基线摘要（修改前）
        RoadNetworkGenerator baselineGen = new RoadNetworkGenerator(new RoadGenerator(
            liveConfig.copyForSnapshot(),
            com.plot.api.world.SnapshotCoordinateService.uniformScale(1.0),
            BlockProjectionHandler.getInstance()));
        baselineGen.setIncrementalCacheEnabled(false);
        GenerationResultDigest baselineDigest = GenerationResultDigest.capture(
            baselineGen.generatePreview(liveNet.snapshot(), flat));

        // 捕获不可变请求
        RoadPreviewRequest request = RoadPreviewRequest.capture(
            1L, liveNet, liveConfig, liveCoords, "proj-1", 1L, "world-1", 1L, 0L, true);

        // 在请求创建后疯狂修改实时对象（路网、配置、嵌套 MaterialMix/TunnelStyle、坐标缩放）
        liveConfig.setRoadWidth(11);
        liveConfig.getSelectedMaterial().setPrimaryMaterial("minecraft:red_concrete");
        liveConfig.getTunnelStyle().setShape(TunnelShape.RECTANGULAR);
        liveNet.getNodes().values().iterator().next().setPosition(new Vec2d(500, 500));
        liveCoords.setScale(2.5);

        // 使用请求隔离生成器执行，结果必须与修改前基线 0 diff
        RoadNetworkGenerator isolatedGen = request.createIsolatedGenerator(
            BlockProjectionHandler.getInstance(), new RoadIncrementalGenerationCache());
        isolatedGen.setIncrementalCacheEnabled(false);
        RoadNetworkGenerator.PreviewResult isolatedRes =
            isolatedGen.generatePreview(request.networkSnapshotCopy(), flat);
        List<String> diffs = GenerationResultDigest.capture(isolatedRes).diff(baselineDigest, 20);
        assertEquals(List.of(), diffs,
            "APA02: Mutating live network/config/MaterialMix/TunnelStyle/coordinates must not affect frozen RoadPreviewRequest");
    }

    // =========================================================================
    // APA06 / APA08: 最新请求优先（A/B/C 连续提交，A 晚于 C 完成被丢弃）
    // =========================================================================

    @Test
    void apa06AndApa08LatestRequestWinsAndLateFinishingAIsDiscarded() throws Exception {
        RoadPreviewAsyncExecutor executor = new RoadPreviewAsyncExecutor("Test-RoadPreview-Worker");
        try {
            CountDownLatch aStarted = new CountDownLatch(1);
            CountDownLatch allowAToFinish = new CountDownLatch(1);
            CountDownLatch cCompleted = new CountDownLatch(1);

            List<String> delivered = new ArrayList<>();
            RoadPreviewCancellationToken tokenA = new RoadPreviewCancellationToken();
            RoadPreviewCancellationToken tokenB = new RoadPreviewCancellationToken();
            RoadPreviewCancellationToken tokenC = new RoadPreviewCancellationToken();

            // 提交 A（慢任务，模拟阻塞）
            executor.submitLatest(1L, tokenA, tok -> {
                aStarted.countDown();
                try {
                    allowAToFinish.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                return "RESULT_A";
            }, res -> delivered.add(res.result()));

            assertTrue(aStarted.await(5, TimeUnit.SECONDS), "Task A should start on worker");

            // 连续提交 B 和 C：B 应被 C 直接覆盖取消，A 应被标记取消
            executor.submitLatest(2L, tokenB, tok -> "RESULT_B", res -> delivered.add(res.result()));
            executor.submitLatest(3L, tokenC, tok -> {
                cCompleted.countDown();
                return "RESULT_C";
            }, res -> delivered.add(res.result()));

            assertTrue(tokenA.isCancelled(), "APA06: Superseded active task A must be cancelled");
            assertTrue(tokenB.isCancelled(), "APA06: Superseded pending task B must be cancelled");
            assertEquals(1L, executor.supersededCount());

            // 放行 A，随后等待 C 执行完毕
            allowAToFinish.countDown();
            assertTrue(cCompleted.await(5, TimeUnit.SECONDS), "Task C must execute on worker");

            // 主线程非阻塞排空（轮询短暂等待回调入队）
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (delivered.isEmpty() && System.nanoTime() < deadline) {
                executor.drainMainThreadDeliveries();
                Thread.sleep(5);
            }
            executor.drainMainThreadDeliveries();

            assertEquals(List.of("RESULT_C"), delivered,
                "APA06/APA08: Only latest request C may be published on main thread; stale A and B must be discarded");
            assertTrue(executor.staleDroppedCount() >= 1L);
        } finally {
            executor.shutdown();
        }
    }

    // =========================================================================
    // APA07: 协作式取消检查点与中间结果及时释放
    // =========================================================================

    @Test
    void apa07CooperativeCancellationStopsSessionReleasesMemoryAndAbortsGhostBatchPrep() {
        RoadBenchmarkScenarioCatalog.ScenarioSpec g02 = RoadBenchmarkScenarioCatalog.findById("G02");
        RoadNetwork net = g02.networkSupplier().get();
        RoadNetworkGenerator gen = new RoadNetworkGenerator(new RoadGenerator(
            g02.config(), IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
        gen.setIncrementalCacheEnabled(false);

        RoadPreviewCancellationToken token = new RoadPreviewCancellationToken();
        RoadNetworkPreviewSession session = gen.beginPreviewSession(net, g02.terrain());
        session.bindCancellationToken(token);
        gen.preparePreviewSession(session);
        assertTrue(session.isPrepared());

        // 处理第一批边后立即取消
        int firstBatch = gen.tickPreviewSessionEdges(session, 5, Long.MAX_VALUE);
        assertTrue(firstBatch > 0);
        token.cancel("user-cancelled-mid-edges");

        int afterCancel = gen.tickPreviewSessionEdges(session, 50, Long.MAX_VALUE);
        assertEquals(0, afterCancel, "APA07: Cancelled session must immediately stop generating edges");
        session.releaseIntermediateResults();
        assertNull(session.completedPreview());

        // Ghost 批次后台转换在取消后应立即抛出 CancellationException
        RoadNetworkGenerator.PreviewResult full = gen.generatePreview(net, g02.terrain());
        assertThrows(CancellationException.class, () ->
            RoadPreviewAsyncExecutor.buildGhostUploadBatchesPure(full.aggregate(), 512, token));
    }

    // =========================================================================
    // APA08: 同步路径、分帧路径与后台 Ghost 批次准备 0-diff 等价性
    // =========================================================================

    @Test
    void apa08SyncFrameSlicedAndBackgroundGhostBatchEquivalenceZeroDiff() throws Exception {
        for (String id : List.of("G02", "M03")) {
            RoadBenchmarkScenarioCatalog.ScenarioSpec spec = RoadBenchmarkScenarioCatalog.findById(id);
            RoadNetwork net = spec.networkSupplier().get();
            TerrainSampler terrain = spec.terrain();
            RoadNetworkGenerator gen = new RoadNetworkGenerator(new RoadGenerator(
                spec.config(), IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
            gen.setIncrementalCacheEnabled(false);

            // 1. 同步路径
            RoadNetworkGenerator.PreviewResult syncRes = gen.generatePreview(net, terrain);

            // 2. 分帧路径 + 诊断采集
            RoadPreviewFrameDiagnostics diag = new RoadPreviewFrameDiagnostics(1L);
            RoadNetworkPreviewSession session = gen.beginPreviewSession(net, terrain);
            session.bindFrameDiagnostics(diag);
            gen.preparePreviewSession(session);
            while (session.hasMoreEdges()) {
                long t0 = System.nanoTime();
                gen.tickPreviewSessionEdges(session, RoadNetworkGenerator.PREVIEW_EDGES_PER_TICK, 8_000_000L);
                diag.recordTick(System.nanoTime() - t0);
            }
            while (session.hasMoreJunctions()) {
                long t0 = System.nanoTime();
                gen.tickPreviewSessionJunctions(session, RoadNetworkGenerator.PREVIEW_JUNCTIONS_PER_TICK, 8_000_000L);
                diag.recordTick(System.nanoTime() - t0);
            }
            while (!gen.tickPreviewSessionTunnelConnectivity(session, 8_000_000L)) {
                // advance
            }
            while (!gen.tickPreviewSessionAggregation(session, 8_000_000L)) {
                // advance
            }
            RoadNetworkGenerator.PreviewResult slicedRes = session.completedPreview();
            assertNotNull(slicedRes);
            assertEquals(List.of(),
                GenerationResultDigest.capture(slicedRes).diff(GenerationResultDigest.capture(syncRes), 20),
                "APA08: Frame-sliced preview must match sync preview with 0 digest diffs on " + id);

            // 3. 后台纯线程安全 Ghost 批次准备
            RoadPreviewAsyncExecutor executor = new RoadPreviewAsyncExecutor("Test-GhostPrep");
            try {
                AtomicReference<List<Map<BlockPos, String>>> batchesRef = new AtomicReference<>();
                CountDownLatch latch = new CountDownLatch(1);
                executor.submitLatest(1L, new RoadPreviewCancellationToken(),
                    tok -> RoadPreviewAsyncExecutor.buildGhostUploadBatchesPure(slicedRes.aggregate(), 512, tok),
                    done -> {
                        batchesRef.set(done.result());
                        latch.countDown();
                    });
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (batchesRef.get() == null && System.nanoTime() < deadline) {
                    executor.drainMainThreadDeliveries();
                    Thread.sleep(5);
                }
                assertTrue(latch.await(1, TimeUnit.SECONDS));
                Map<BlockPos, String> reconstructed = new LinkedHashMap<>();
                for (Map<BlockPos, String> b : batchesRef.get()) {
                    reconstructed.putAll(b);
                }
                assertEquals(slicedRes.aggregate().placementRecords.size(), reconstructed.size(),
                    "APA08: Background Ghost batch prep must preserve every placement record on " + id);
            } finally {
                executor.shutdown();
            }
        }
    }

    private static RoadNetwork buildSimpleTwoEdgeNetwork() {
        RoadNetwork net = new RoadNetwork();
        Road road = net.createRoad("test-road");
        RoadNode n0 = net.createNode(new Vec2d(0, 0));
        RoadNode n1 = net.createNode(new Vec2d(30, 0));
        RoadNode n2 = net.createNode(new Vec2d(60, 0));
        n0.setManualElevation(64.0, ManualElevationOrigin.USER);
        n1.setManualElevation(64.0, ManualElevationOrigin.USER);
        n2.setManualElevation(64.0, ManualElevationOrigin.USER);
        net.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), road.getId());
        net.createEdge(n1.getId(), n2.getId(), List.of(n1.getPosition(), n2.getPosition()), road.getId());
        return net;
    }

    private static final class MutableScaleCoordinateService implements ICoordinateService {
        private double scale;

        MutableScaleCoordinateService(double scale) {
            this.scale = scale;
        }

        void setScale(double scale) {
            this.scale = scale;
        }

        @Override
        public Vec2d canvasToMinecraftWorld(Vec2d canvasPos) {
            return new Vec2d(canvasPos.x * scale, canvasPos.y * scale);
        }

        @Override
        public WorldViewBounds getMinecraftWorldViewBounds() {
            return new WorldViewBounds(0.0, 800.0 * scale, 0.0, 600.0 * scale);
        }

        @Override
        public com.plot.api.world.WorldProjectionSnapshot captureProjection() {
            return new com.plot.api.world.WorldProjectionSnapshot(
                getMinecraftWorldViewBounds(), (float) (100.0 * scale), 1f, 800f, 600f);
        }
    }
}
