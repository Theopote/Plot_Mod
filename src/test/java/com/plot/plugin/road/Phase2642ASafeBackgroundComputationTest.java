package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.IBlockProjectionService;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.PlacementReadiness;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.api.world.WorldProjectionSnapshot;
import com.plot.api.world.WorldViewBounds;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.async.CapturedWorldBlockSnapshot;
import com.plot.plugin.road.async.RoadPreviewAsyncExecutor;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.async.RoadPreviewRequest;
import com.plot.plugin.road.async.RoadPreviewRequestValidity;
import com.plot.plugin.road.benchmark.GenerationResultDigest;
import com.plot.plugin.road.benchmark.RoadBenchmarkScenarioCatalog;
import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.pipeline.RoadGenerationPipelineHost;
import com.plot.plugin.road.pipeline.RoadGenerationResultAssembler;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.4.2A (APB01–APB06 & Sections 8–11) 安全后台计算、线程归属负向断言与等价性验收测试。
 */
class Phase2642ASafeBackgroundComputationTest {

    @BeforeEach
    void setUp() {
        RoadCorridorTerrainPrefetch.clear();
    }

    @AfterEach
    void tearDown() {
        RoadCorridorTerrainPrefetch.clear();
    }

    // =========================================================================
    // APB01 + Section 9: 线程归属负向断言（含路口体素、路灯、桥梁、隧道、铁路、圆角）
    // =========================================================================

    @Test
    void apb01BackgroundTopologyMergeAndGhostPrepNeverTouchLiveWorldOrProjectionAndMatchSyncZeroDiff() throws Exception {
        Thread mainThread = Thread.currentThread();
        AtomicInteger mainThreadProjectionReads = new AtomicInteger();

        // 线程归属断言投影服务：若后台线程调用任何 getBlockIdAt / getSetBlockArgumentAt 立即抛 AssertionError！
        IBlockProjectionService threadGuardedProjection = new IBlockProjectionService() {
            @Override
            public String getBlockIdAt(BlockPos pos) {
                assertSame(mainThread, Thread.currentThread(),
                    "APB01 VIOLATION: getBlockIdAt called off main thread on " + Thread.currentThread().getName());
                mainThreadProjectionReads.incrementAndGet();
                return pos.getY() <= 64 ? "minecraft:grass_block" : "minecraft:air";
            }

            @Override
            public String getSetBlockArgumentAt(BlockPos pos) {
                assertSame(mainThread, Thread.currentThread(),
                    "APB01 VIOLATION: getSetBlockArgumentAt called off main thread on " + Thread.currentThread().getName());
                mainThreadProjectionReads.incrementAndGet();
                return pos.getY() <= 64 ? "minecraft:grass_block[snowy=false]" : "minecraft:air";
            }

            @Override
            public boolean setBlockAt(BlockPos pos, String blockId) {
                fail("Preview must never call setBlockAt");
                return false;
            }

            @Override
            public PlacementReadiness checkWorldModificationReadiness() {
                return PlacementReadiness.ok();
            }
        };

        // 线程归属断言地形采样器：后台线程绝不可触碰实时地形
        TerrainSampler baseTerrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d p) {
                assertSame(mainThread, Thread.currentThread(), "TerrainSampler accessed off main thread!");
                if (p.x >= 40 && p.x <= 80) return 82; // 山体 -> 隧道
                if (p.x >= -70 && p.x <= -30) return 52; // 山谷 -> 桥梁
                return 64;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                assertSame(mainThread, Thread.currentThread(), "TerrainSampler.isSolidBlock accessed off main thread!");
                int surf = (x >= 40 && x <= 80) ? 82 : ((x >= -70 && x <= -30) ? 52 : 64);
                return y <= surf;
            }
        };

        RoadSystemConfig cfg = new RoadSystemConfig("apb01-rich");
        cfg.setRoadWidth(7);
        cfg.setCenterLineStyle(CenterLineStyle.RAIL);
        cfg.setStreetlightSpacing(12);
        cfg.setIncludeBridgeGuardrail(true);
        RoadNetwork richNet = buildRichFacilityNetwork();

        // 1. 同步基线（主线程全量）
        RoadNetworkGenerator syncGen = new RoadNetworkGenerator(new RoadGenerator(
            cfg.copyForSnapshot(), IdentityCoordinateService.INSTANCE, threadGuardedProjection));
        syncGen.setIncrementalCacheEnabled(false);
        RoadNetworkGenerator.PreviewResult syncRes = syncGen.generatePreview(richNet.snapshot(), baseTerrain);
        assertTrue(syncRes.aggregate().bridgeCount > 0, "Rich network must produce bridges");
        assertTrue(syncRes.aggregate().tunnelCount > 0, "Rich network must produce tunnels");
        assertFalse(syncRes.networkResult().getJunctionResults().isEmpty(), "Rich network must produce junctions");

        // 2. 混合后台路径：C+D（后台）-> 边/路口（主线程）-> B+E（后台，经 CapturedWorldBlockSnapshot 隔离）-> A（后台 Ghost）
        RoadPreviewAsyncExecutor executor = new RoadPreviewAsyncExecutor("APB01-Worker");
        try {
            long seq = executor.nextRequestSeq();
            RoadPreviewRequest req = RoadPreviewRequest.capture(
                seq, richNet, cfg, IdentityCoordinateService.INSTANCE,
                "proj-apb01", 1L, "world-1", 1L, 0L, true);
            assertTrue(req.isBackgroundEligible());

            // Step C+D on background worker
            var topoRef = runOnWorkerAndDrain(executor, seq, req.cancellationToken(),
                tok -> RoadNetworkGenerator.preparePreviewTopologyPure(
                    req.networkSnapshotCopy(), req.coordinateSnapshot(), req.configSnapshotCopy(), tok));
            assertFalse(topoRef.conservativeConstructionChunks().isEmpty());

            // Main-thread session + prepare + edges + junctions + connectivity
            RoadNetworkGenerator hybridGen = req.createIsolatedGenerator(threadGuardedProjection, null);
            hybridGen.setIncrementalCacheEnabled(false);
            RoadNetworkPreviewSession session = hybridGen.beginPreviewSessionFromPreparedTopology(
                req.networkSnapshotCopy(), topoRef, baseTerrain, req.incrementalCacheClearEpoch());
            session.bindCancellationToken(req.cancellationToken());
            hybridGen.preparePreviewSession(session);
            while (session.hasMoreEdges()) {
                hybridGen.tickPreviewSessionEdges(session, 8, Long.MAX_VALUE);
            }
            while (session.hasMoreJunctions()) {
                hybridGen.tickPreviewSessionJunctions(session, 4, Long.MAX_VALUE);
            }
            while (!hybridGen.tickPreviewSessionTunnelConnectivity(session, Long.MAX_VALUE)) {
                // advance
            }

            // Main-thread World block snapshot capture for APB01
            int readsBefore = mainThreadProjectionReads.get();
            CapturedWorldBlockSnapshot worldSnapshot = hybridGen.captureWorldSnapshotForAggregation(session);
            assertTrue(mainThreadProjectionReads.get() > readsBefore,
                "Main thread must actually capture junction/lamp world blocks into snapshot");
            assertTrue(worldSnapshot.capturedBlockIdCount() > 0);

            // Fail-closed check on uncaptured pos
            assertThrows(IllegalStateException.class, () ->
                worldSnapshot.asSnapshotProjectionService().getBlockIdAt(new BlockPos(999999, 100, 999999)));

            // Step B+E on background worker (ZERO live projection or World access!)
            long seq2 = executor.nextRequestSeq();
            var aggRef = runOnWorkerAndDrain(executor, seq2, req.cancellationToken(),
                tok -> hybridGen.computeProfilesAndMergePure(session, worldSnapshot, tok));
            hybridGen.applyPreparedAggregationToSession(session, aggRef);

            // Main-thread VALIDATE
            while (!hybridGen.tickPreviewSessionAggregation(session, Long.MAX_VALUE)) {
                // advance
            }
            RoadNetworkGenerator.PreviewResult hybridRes = session.completedPreview();
            assertNotNull(hybridRes);

            // 0-diff equivalence against sync!
            List<String> diffs = GenerationResultDigest.capture(hybridRes)
                .diff(GenerationResultDigest.capture(syncRes), 20);
            assertEquals(List.of(), diffs,
                "APB01: Hybrid background topology+merge must match sync with 0 digest diffs");

            // Step A on background worker (Ghost pure batch prep)
            long seq3 = executor.nextRequestSeq();
            List<Map<BlockPos, String>> batches = runOnWorkerAndDrain(executor, seq3, req.cancellationToken(),
                tok -> RoadPreviewAsyncExecutor.buildGhostUploadBatchesPure(hybridRes.aggregate(), 512, tok));
            Map<BlockPos, String> flatGhost = new LinkedHashMap<>();
            for (Map<BlockPos, String> b : batches) {
                flatGhost.putAll(b);
            }
            assertEquals(hybridRes.aggregate().placementRecords.size(), flatGhost.size());
        } finally {
            executor.shutdown();
        }
    }

    // =========================================================================
    // APB02: 不可冻结坐标服务禁止后台资格 + presets RoadStyle 深拷贝
    // =========================================================================

    @Test
    void apb02UnfreezableCoordinatesAreNotBackgroundEligibleAndPresetsAreDeepCopied() {
        RoadNetwork net = buildRichFacilityNetwork();
        RoadSystemConfig cfg = new RoadSystemConfig("apb02");
        assertNotNull(cfg.getStyles());
        assertFalse(cfg.getStyles().isEmpty());
        String originalPresetMat = cfg.getStyles().get(0).roadMaterial;

        ICoordinateService unfreezableLiveCoords = new ICoordinateService() {
            @Override public Vec2d canvasToMinecraftWorld(Vec2d p) { return p; }
            @Override public WorldViewBounds getMinecraftWorldViewBounds() { return null; }
            @Override public WorldProjectionSnapshot captureProjection() { return WorldProjectionSnapshot.UNKNOWN; }
        };

        RoadPreviewRequest liveReq = RoadPreviewRequest.capture(
            1L, net, cfg, unfreezableLiveCoords, "p1", 1L, "w1", 1L, 0L, false);
        assertFalse(liveReq.isBackgroundEligible(),
            "APB02: Unfreezable coordinate service must NEVER be marked backgroundEligible");

        // Mutate live RoadStyle inside presets after snapshot capture
        cfg.getStyles().get(0).roadMaterial = "minecraft:gold_block";
        assertEquals(originalPresetMat, liveReq.configSnapshotCopy().getStyles().get(0).roadMaterial,
            "APB02: Presets RoadStyle must be deep-copied via RoadStyle.copy()");

        // Frozen SnapshotCoordinateService IS background eligible
        RoadPreviewRequest frozenReq = RoadPreviewRequest.capture(
            2L, net, cfg, SnapshotCoordinateService.uniformScale(1.0), "p1", 1L, "w1", 1L, 0L, false);
        assertTrue(frozenReq.isBackgroundEligible());
    }

    // =========================================================================
    // APB03: 统一 8 维请求有效性门禁 + pre-bound incrementalCacheClearEpoch 不可被覆盖
    // =========================================================================

    @Test
    void apb03UnifiedValidityGateRejectsAllStaleDimensionsAndClearEpochCannotBeOverwritten() {
        RoadNetwork net = buildRichFacilityNetwork();
        RoadSystemConfig cfg = new RoadSystemConfig("apb03");
        ICoordinateService coords = SnapshotCoordinateService.uniformScale(1.0);
        RoadPreviewRequest req = RoadPreviewRequest.capture(
            5L, net, cfg, coords, "proj-A", 10L, "world-1", 3L, 7L, true);

        RoadPreviewRequestValidity.CurrentContext matching = new RoadPreviewRequestValidity.CurrentContext(
            req.requestId(), 5L, "proj-A", 10L,
            req.configVersionFingerprint(), req.projectionVersionFingerprint(), "world-1", 3L);
        assertTrue(RoadPreviewRequestValidity.validate(req, matching).valid());

        // Each mismatch must be rejected
        assertFalse(RoadPreviewRequestValidity.validate(req, new RoadPreviewRequestValidity.CurrentContext(
            UUID.randomUUID(), 5L, "proj-A", 10L, req.configVersionFingerprint(), req.projectionVersionFingerprint(), "world-1", 3L)).valid());
        assertFalse(RoadPreviewRequestValidity.validate(req, new RoadPreviewRequestValidity.CurrentContext(
            req.requestId(), 6L, "proj-A", 10L, req.configVersionFingerprint(), req.projectionVersionFingerprint(), "world-1", 3L)).valid());
        assertFalse(RoadPreviewRequestValidity.validate(req, new RoadPreviewRequestValidity.CurrentContext(
            req.requestId(), 5L, "proj-B", 10L, req.configVersionFingerprint(), req.projectionVersionFingerprint(), "world-1", 3L)).valid());
        assertFalse(RoadPreviewRequestValidity.validate(req, new RoadPreviewRequestValidity.CurrentContext(
            req.requestId(), 5L, "proj-A", 11L, req.configVersionFingerprint(), req.projectionVersionFingerprint(), "world-1", 3L)).valid());
        assertFalse(RoadPreviewRequestValidity.validate(req, new RoadPreviewRequestValidity.CurrentContext(
            req.requestId(), 5L, "proj-A", 10L, req.configVersionFingerprint() + 1L, req.projectionVersionFingerprint(), "world-1", 3L)).valid());
        assertFalse(RoadPreviewRequestValidity.validate(req, new RoadPreviewRequestValidity.CurrentContext(
            req.requestId(), 5L, "proj-A", 10L, req.configVersionFingerprint(), req.projectionVersionFingerprint() + 1L, "world-1", 3L)).valid());
        assertFalse(RoadPreviewRequestValidity.validate(req, new RoadPreviewRequestValidity.CurrentContext(
            req.requestId(), 5L, "proj-A", 10L, req.configVersionFingerprint(), req.projectionVersionFingerprint(), "world-2", 3L)).valid());
        assertFalse(RoadPreviewRequestValidity.validate(req, new RoadPreviewRequestValidity.CurrentContext(
            req.requestId(), 5L, "proj-A", 10L, req.configVersionFingerprint(), req.projectionVersionFingerprint(), "world-1", 4L)).valid());

        // Pre-bound incrementalCacheClearEpoch must NOT be overwritten when preparePreviewSession runs after clear()
        RoadNetworkGenerator gen = new RoadNetworkGenerator(new RoadGenerator(
            cfg, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
        long capturedEpoch = gen.incrementalCache().clearEpoch();
        var topo = RoadNetworkGenerator.preparePreviewTopologyPure(
            net.snapshot(), IdentityCoordinateService.INSTANCE, cfg, RoadPreviewCancellationToken.none());
        RoadNetworkPreviewSession session = gen.beginPreviewSessionFromPreparedTopology(
            net, topo, new FlatTerrainSampler(64), capturedEpoch);
        gen.clearIncrementalCache(); // clearEpoch increments!
        gen.preparePreviewSession(session);
        assertEquals(capturedEpoch, session.incrementalCacheClearEpoch(),
            "APB03: preparePreviewSession must never overwrite a pre-bound request incrementalCacheClearEpoch");
        while (session.hasMoreEdges()) {
            gen.tickPreviewSessionEdges(session, 16, Long.MAX_VALUE);
        }
        assertEquals(0, gen.incrementalCache().stats().cachedEdgeCount(),
            "APB03: Stale request delayed into preparePreviewSession must not write back to cleared cache");
    }

    // =========================================================================
    // APB04: 统一请求序号源（连续取消后新请求不被误判过期，旧提交被拒绝）
    // =========================================================================

    @Test
    void apb04ConsecutiveCancelsNeverInvalidateNextRequestAndStaleSubmissionIsRejected() throws Exception {
        RoadPreviewAsyncExecutor executor = new RoadPreviewAsyncExecutor("APB04-Worker");
        try {
            executor.cancelAll("c1");
            executor.cancelAll("c2");
            executor.cancelAll("c3");

            long freshSeq = executor.nextRequestSeq();
            String res = runOnWorkerAndDrain(executor, freshSeq, new RoadPreviewCancellationToken(), tok -> "OK-" + freshSeq);
            assertEquals("OK-" + freshSeq, res,
                "APB04: Next request after multiple cancelAll() calls must be accepted and delivered");

            // Stale submission behind freshSeq must be rejected
            RoadPreviewCancellationToken staleToken = new RoadPreviewCancellationToken();
            boolean accepted = executor.submitLatest(freshSeq - 1L, staleToken, tok -> "STALE", done -> fail("Must not deliver stale"));
            assertFalse(accepted, "APB04: Stale submission with seq < latestSeq must be rejected");
            assertTrue(staleToken.isCancelled());
        } finally {
            executor.shutdown();
        }
    }

    // =========================================================================
    // APB05: 足迹注册前保守保护窗口无漏检 + APB06 内部协作取消区分 CancellationException
    // =========================================================================

    @Test
    void apb05PendingFootprintGuardPreventsDetectionGapAndApb06MergeCancellationThrowsCancellationException() {
        long epochBefore = RoadCorridorTerrainPrefetch.worldTerrainEpoch();
        RoadCorridorTerrainPrefetch.markInflightPreviewDependencyPending("minecraft:overworld");
        assertTrue(RoadCorridorTerrainPrefetch.isInflightPreviewDependencyPending());

        // Block modification anywhere in dimension during pending window MUST bump worldTerrainEpoch
        boolean hit = RoadCorridorTerrainPrefetch.notifyWorldBlockChanged(
            "minecraft:overworld", new BlockPos(12345, 64, -6789));
        assertTrue(hit, "APB05: Pending footprint guard must catch block changes before detailed footprint is registered");
        assertTrue(RoadCorridorTerrainPrefetch.worldTerrainEpoch() > epochBefore);

        // Once detailed footprint is registered, pending guard clears
        RoadCorridorTerrainPrefetch.registerInflightPreviewConstructionChunks("minecraft:overworld", Set.of(0L));
        assertFalse(RoadCorridorTerrainPrefetch.isInflightPreviewDependencyPending());

        // APB06: Cancelled token inside aggregateNetwork throws CancellationException
        RoadPreviewCancellationToken cancelled = new RoadPreviewCancellationToken();
        cancelled.cancel("user-cancelled");
        RoadGenerationPipelineHost host = new RoadGenerationPipelineHost(
            new RoadSystemConfig("apb06"), IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        assertThrows(CancellationException.class, () ->
            RoadGenerationResultAssembler.aggregateNetwork(
                new RoadNetwork(), List.of(), Map.of(), host, false, cancelled));
    }

    // =========================================================================
    // Section 10: G02 / M03 / M04 同步 vs 后台混合路径 0-diff 等价性
    // =========================================================================

    @Test
    void section10CatalogScenariosMatchSyncZeroDiffUnderHybridBackgroundPipeline() throws Exception {
        RoadPreviewAsyncExecutor executor = new RoadPreviewAsyncExecutor("Sec10-Worker");
        try {
            for (String id : List.of("G02", "M03", "M04")) {
                RoadBenchmarkScenarioCatalog.ScenarioSpec spec = RoadBenchmarkScenarioCatalog.findById(id);
                RoadSystemConfig cfg = spec.config();
                TerrainSampler terrain = spec.terrain();
                RoadNetworkGenerator seedGen = new RoadNetworkGenerator(new RoadGenerator(
                    cfg, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
                seedGen.setIncrementalCacheEnabled(false);
                // 固定一次物化拓扑以消除 M04 随机分裂 UUID 假差异
                RoadNetwork net = seedGen.beginPreviewSession(spec.networkSupplier().get(), terrain).generationNetwork();

                RoadNetworkGenerator.PreviewResult syncRes = seedGen.generatePreview(net, terrain);

                long seq = executor.nextRequestSeq();
                RoadPreviewRequest req = RoadPreviewRequest.capture(
                    seq, net, cfg, IdentityCoordinateService.INSTANCE, "proj", 1L, "w", 1L, 0L, false);
                var topo = runOnWorkerAndDrain(executor, seq, req.cancellationToken(),
                    tok -> RoadNetworkGenerator.preparePreviewTopologyPure(
                        req.networkSnapshotCopy(), req.coordinateSnapshot(), req.configSnapshotCopy(), tok));

                RoadNetworkGenerator hybridGen = req.createIsolatedGenerator(BlockProjectionHandler.getInstance(), null);
                hybridGen.setIncrementalCacheEnabled(false);
                RoadNetworkPreviewSession session = hybridGen.beginPreviewSessionFromPreparedTopology(
                    req.networkSnapshotCopy(), topo, terrain, req.incrementalCacheClearEpoch());
                hybridGen.preparePreviewSession(session);
                while (session.hasMoreEdges()) hybridGen.tickPreviewSessionEdges(session, 8, Long.MAX_VALUE);
                while (session.hasMoreJunctions()) hybridGen.tickPreviewSessionJunctions(session, 4, Long.MAX_VALUE);
                while (!hybridGen.tickPreviewSessionTunnelConnectivity(session, Long.MAX_VALUE)) {}

                CapturedWorldBlockSnapshot worldSnap = hybridGen.captureWorldSnapshotForAggregation(session);
                long seq2 = executor.nextRequestSeq();
                var agg = runOnWorkerAndDrain(executor, seq2, req.cancellationToken(),
                    tok -> hybridGen.computeProfilesAndMergePure(session, worldSnap, tok));
                hybridGen.applyPreparedAggregationToSession(session, agg);
                while (!hybridGen.tickPreviewSessionAggregation(session, Long.MAX_VALUE)) {}

                List<String> diffs = GenerationResultDigest.capture(session.completedPreview())
                    .diff(GenerationResultDigest.capture(syncRes), 20);
                assertEquals(List.of(), diffs, "Section 10: Hybrid background mismatch on " + id);
            }
        } finally {
            executor.shutdown();
        }
    }

    private static <T> T runOnWorkerAndDrain(
            RoadPreviewAsyncExecutor executor,
            long seq,
            RoadPreviewCancellationToken token,
            java.util.function.Function<RoadPreviewCancellationToken, T> work) throws Exception {
        AtomicReference<RoadPreviewAsyncExecutor.CompletedTask<T>> out = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        assertTrue(executor.submitLatest(seq, token, work, done -> {
            out.set(done);
            latch.countDown();
        }));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (latch.getCount() > 0 && System.nanoTime() < deadline) {
            executor.drainMainThreadDeliveries();
            Thread.sleep(2);
        }
        assertTrue(latch.await(1, TimeUnit.SECONDS), "Background worker task timed out");
        var completed = out.get();
        assertNotNull(completed);
        if (completed.failure() != null) {
            if (completed.failure() instanceof Error e) throw e;
            if (completed.failure() instanceof Exception ex) throw ex;
            throw new RuntimeException(completed.failure());
        }
        assertTrue(completed.isSuccess(), "Background task did not succeed");
        return completed.result();
    }

    private static RoadNetwork buildRichFacilityNetwork() {
        RoadNetwork net = new RoadNetwork();
        Road main = net.createRoad("apb01-main");
        Road branch = net.createRoad("apb01-branch");

        RoadNode w = net.createNode(new Vec2d(-80, 0));
        RoadNode j = net.createNode(new Vec2d(0, 0));
        RoadNode e = net.createNode(new Vec2d(90, 0));
        RoadNode n = net.createNode(new Vec2d(0, 45));
        w.setManualElevation(64.0, ManualElevationOrigin.USER);
        j.setManualElevation(64.0, ManualElevationOrigin.USER);
        e.setManualElevation(64.0, ManualElevationOrigin.USER);
        n.setManualElevation(64.0, ManualElevationOrigin.USER);
        j.setCornerRadius(6.0);

        net.createEdge(w.getId(), j.getId(), List.of(w.getPosition(), j.getPosition()), main.getId());
        net.createEdge(j.getId(), e.getId(), List.of(j.getPosition(), e.getPosition()), main.getId());
        net.createEdge(j.getId(), n.getId(), List.of(j.getPosition(), n.getPosition()), branch.getId());
        return net;
    }
}
