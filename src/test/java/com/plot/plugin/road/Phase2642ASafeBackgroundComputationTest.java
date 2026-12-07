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

            // Main-thread World block snapshot capture for APB01 (P643-03: skips junction BlockId reads, captures lamp args only)
            int readsBefore = mainThreadProjectionReads.get();
            CapturedWorldBlockSnapshot worldSnapshot = hybridGen.captureWorldSnapshotForAggregation(session);
            assertTrue(mainThreadProjectionReads.get() > readsBefore,
                "Main thread must actually capture lamp world blocks into snapshot");
            assertEquals(0, worldSnapshot.capturedBlockIdCount(),
                "P643-03: preview aggregation snapshot skips junction getBlockIdAt reads");
            assertTrue(worldSnapshot.capturedSetBlockArgCount() > 0,
                "Preview aggregation snapshot must still capture lamp candidate SetBlockArguments");

            // Fail-closed check on uncaptured pos
            assertThrows(IllegalStateException.class, () ->
                worldSnapshot.asSnapshotProjectionService().getBlockIdAt(new BlockPos(999999, 100, 999999)));

            // Step B+E on background worker (SAME requestSeq, ZERO live projection or World access!)
            var aggRef = runOnWorkerAndDrain(executor, seq, req.cancellationToken(),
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

            // Step A on background worker (SAME requestSeq, full BlockPos -> BlockState content equality!)
            List<Map<BlockPos, String>> batches = runOnWorkerAndDrain(executor, seq, req.cancellationToken(),
                tok -> RoadPreviewAsyncExecutor.buildGhostUploadBatchesPure(hybridRes.aggregate(), 512, tok));
            Map<BlockPos, String> actualGhost = new LinkedHashMap<>();
            for (Map<BlockPos, String> b : batches) {
                actualGhost.putAll(b);
            }
            Map<BlockPos, String> expectedGhost = new LinkedHashMap<>();
            for (var rec : syncRes.aggregate().placementRecords.values()) {
                if (rec != null && rec.pos != null && rec.newBlockId != null) {
                    expectedGhost.put(rec.pos, rec.newBlockId);
                }
            }
            assertEquals(expectedGhost, actualGhost,
                "APB11: Background Ghost batches must match full BlockPos -> BlockState map identically");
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
                var agg = runOnWorkerAndDrain(executor, seq, req.cancellationToken(),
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

    // =========================================================================
    // APB07: 执行器原子状态转移（pending->active->delivery 无空窗、取消已算完未交付任务、shutdown 一致性）
    // =========================================================================

    @Test
    void apb07ExecutorAtomicTransitionsAndZeroFalseIdleWindowWithCountDownLatch() throws Exception {
        RoadPreviewAsyncExecutor executor = new RoadPreviewAsyncExecutor("APB07-Worker");
        try {
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch workerDone = new CountDownLatch(1);

            long seq1 = executor.nextRequestSeq();
            RoadPreviewCancellationToken tok1 = new RoadPreviewCancellationToken();
            AtomicReference<String> delivered = new AtomicReference<>();

            assertTrue(executor.submitLatest(seq1, tok1, tok -> {
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                return "DONE_1";
            }, done -> delivered.set(done.result())));

            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(executor.hasPendingOrActiveWork(), "APB07: Must report active while worker is running");

            // 放行 worker，但主线程暂不 drain；确认 activeSlot -> latestDelivery 交接期间无错误空闲窗口
            release.countDown();
            // 提交一个不会覆盖 seq1 的检查：等待 worker 完成计算后 latestDelivery 仍在，hasPendingOrActiveWork 仍为 true
            long seqProbe = executor.nextRequestSeq();
            // 先不覆盖，轮询一小段让 worker 进入 delivery 槽位，再验证 cancelAll 在交付前取消会彻底拦截回调
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline) {
                assertTrue(executor.hasPendingOrActiveWork(),
                    "APB07: hasPendingOrActiveWork() must NEVER drop to false between activeSlot clear and latestDelivery publish");
                // 一旦 worker 线程离开 activeSlot，cancelAll 会直接清掉 latestDelivery
                // 用另一条任务探测：先保持简单，等 20ms 后检查取消未交付结果
                if (System.nanoTime() - (deadline - TimeUnit.SECONDS.toNanos(5)) > TimeUnit.MILLISECONDS.toNanos(30)) {
                    break;
                }
            }
            // 在主线程尚未 drain 之前取消：回调绝不可执行
            executor.cancelAll("cancel-before-drain");
            assertEquals(0, executor.drainMainThreadDeliveries(),
                "APB07/APB11: Cancelled undelivered result must not be delivered on drain");
            assertNull(delivered.get());

            // 后台异常传播测试（不吞异常、不污染后续任务）
            long seqErr = executor.nextRequestSeq();
            AtomicReference<Throwable> errRef = new AtomicReference<>();
            CountDownLatch errLatch = new CountDownLatch(1);
            assertTrue(executor.submitLatest(seqErr, new RoadPreviewCancellationToken(), tok -> {
                throw new IllegalStateException("simulated-bg-failure");
            }, done -> {
                errRef.set(done.failure());
                errLatch.countDown();
            }));
            long errDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (errLatch.getCount() > 0 && System.nanoTime() < errDeadline) {
                executor.drainMainThreadDeliveries();
                Thread.sleep(2);
            }
            assertTrue(errLatch.await(1, TimeUnit.SECONDS));
            assertInstanceOf(IllegalStateException.class, errRef.get());

            // shutdown 后状态与 submitLatest 一致
            executor.shutdown();
            assertTrue(executor.isShutdown());
            assertFalse(executor.hasPendingOrActiveWork());
            assertFalse(executor.submitLatest(executor.nextRequestSeq(), new RoadPreviewCancellationToken(), tok -> "NO", null));
            workerDone.countDown();
        } finally {
            executor.shutdown();
        }
    }

    // =========================================================================
    // APB08: 严格区分 BlockId 与 SetBlockArgument（含 axis/facing/waterlogged 属性，禁止跨 Map 回退）
    // =========================================================================

    @Test
    void apb08StrictBlockIdVsSetBlockArgumentSeparationWithBlockStateProperties() {
        Thread mainThread = Thread.currentThread();
        IBlockProjectionService statefulProjection = new IBlockProjectionService() {
            @Override
            public String getBlockIdAt(BlockPos pos) {
                assertSame(mainThread, Thread.currentThread());
                if (pos.getY() == 64) return "minecraft:oak_log";
                if (pos.getY() == 65) return "minecraft:oak_stairs";
                return "minecraft:air";
            }

            @Override
            public String getSetBlockArgumentAt(BlockPos pos) {
                assertSame(mainThread, Thread.currentThread());
                if (pos.getY() == 64) return "minecraft:oak_log[axis=x]";
                if (pos.getY() == 65) return "minecraft:oak_stairs[facing=north,waterlogged=true]";
                return "minecraft:air";
            }

            @Override public boolean setBlockAt(BlockPos pos, String blockId) { return false; }
            @Override public PlacementReadiness checkWorldModificationReadiness() { return PlacementReadiness.ok(); }
        };

        RoadSystemConfig cfg = new RoadSystemConfig("apb08");
        cfg.setRoadWidth(7);
        cfg.setStreetlightSpacing(12);
        RoadNetwork net = buildRichFacilityNetwork();
        TerrainSampler flat = new FlatTerrainSampler(64);

        RoadNetworkGenerator gen = new RoadNetworkGenerator(new RoadGenerator(
            cfg, IdentityCoordinateService.INSTANCE, statefulProjection));
        gen.setIncrementalCacheEnabled(false);

        RoadNetworkPreviewSession session = gen.beginPreviewSession(net, flat);
        gen.preparePreviewSession(session);
        while (session.hasMoreEdges()) gen.tickPreviewSessionEdges(session, 16, Long.MAX_VALUE);
        while (session.hasMoreJunctions()) gen.tickPreviewSessionJunctions(session, 8, Long.MAX_VALUE);
        while (!gen.tickPreviewSessionTunnelConnectivity(session, Long.MAX_VALUE)) {}

        CapturedWorldBlockSnapshot snap = CapturedWorldBlockSnapshot.captureForAggregation(
            session.networkResult().getEdgeResults().values(),
            session.networkResult().getJunctionResults(),
            IdentityCoordinateService.INSTANCE,
            statefulProjection);
        assertTrue(snap.capturedBlockIdCount() > 0);
        assertTrue(snap.capturedSetBlockArgCount() > 0);
        assertTrue(snap.totalRawQueryCount() >= snap.capturedBlockIdCount() + snap.capturedSetBlockArgCount());
        assertTrue(snap.captureNanos() >= 0L);

        IBlockProjectionService ro = snap.asSnapshotProjectionService();
        // 找一个仅在路口实体捕获、未在路灯候选捕获的位置，验证 getBlockIdAt 成功而 getSetBlockArgumentAt 严格抛异常（禁止跨 Map 回退）
        BlockPos junctionOnlyPos = null;
        for (var jb : session.networkResult().getJunctionResults().values()) {
            for (var prim : jb.getSolids().primitives()) {
                BlockPos p = com.plot.plugin.road.solid.RoadVoxelRasterizer.toBlockPos(
                    prim.planPoint(), prim.elevation(), IdentityCoordinateService.INSTANCE).toImmutable();
                try {
                    ro.getBlockIdAt(p);
                    try {
                        ro.getSetBlockArgumentAt(p);
                    } catch (IllegalStateException expected) {
                        junctionOnlyPos = p;
                        break;
                    }
                } catch (IllegalStateException ignored) {
                }
            }
            if (junctionOnlyPos != null) break;
        }
        assertNotNull(junctionOnlyPos, "APB08: Must find junction-only pos where getSetBlockArgumentAt strictly fails closed");
        final BlockPos jPos = junctionOnlyPos;
        assertNotNull(ro.getBlockIdAt(jPos));
        assertThrows(IllegalStateException.class, () -> ro.getSetBlockArgumentAt(jPos),
            "APB08: getSetBlockArgumentAt must NEVER silently fall back to blockIdsByPos");

        // 找一个仅在路灯候选捕获的位置，验证 getSetBlockArgumentAt 保留完整属性且 getBlockIdAt 严格抛异常
        BlockPos lampOnlyPos = null;
        for (var er : session.networkResult().getEdgeResults().values()) {
            for (var lamp : er.roadLampCandidates) {
                for (var v : lamp.voxels()) {
                    BlockPos p = v.position().toImmutable();
                    try {
                        ro.getSetBlockArgumentAt(p);
                        try {
                            ro.getBlockIdAt(p);
                        } catch (IllegalStateException expected) {
                            lampOnlyPos = p;
                            break;
                        }
                    } catch (IllegalStateException ignored) {
                    }
                }
                if (lampOnlyPos != null) break;
            }
            if (lampOnlyPos != null) break;
        }
        assertNotNull(lampOnlyPos, "APB08: Must find lamp-only pos where getBlockIdAt strictly fails closed");
        final BlockPos lPos = lampOnlyPos;
        assertNotNull(ro.getSetBlockArgumentAt(lPos));
        assertThrows(IllegalStateException.class, () -> ro.getBlockIdAt(lPos),
            "APB08: getBlockIdAt must NEVER silently fall back to setBlockArgsByPos");

        // 同步 vs 快照聚合 0-diff
        var syncRes = gen.generatePreview(net, flat);
        var bgAgg = gen.computeProfilesAndMergePure(session, snap, RoadPreviewCancellationToken.none());
        gen.applyPreparedAggregationToSession(session, bgAgg);
        while (!gen.tickPreviewSessionAggregation(session, Long.MAX_VALUE)) {}
        assertEquals(List.of(),
            GenerationResultDigest.capture(session.completedPreview()).diff(GenerationResultDigest.capture(syncRes), 20),
            "APB08: Stateful world snapshot aggregation must match sync with 0 diffs");
    }

    // =========================================================================
    // APB09: 内部协作取消检查点（footprint / reconcile / materialize / profiles）与 Worker 停止延迟
    // =========================================================================

    @Test
    void apb09DeepInternalCancellationStopsAllPureStagesAndRecordsWorkerStopLatency() throws Exception {
        RoadNetwork net = buildRichFacilityNetwork();
        RoadSystemConfig cfg = new RoadSystemConfig("apb09");
        RoadPreviewCancellationToken cancelled = new RoadPreviewCancellationToken();
        cancelled.cancel("user-cancelled");

        assertThrows(CancellationException.class, () ->
            RoadCorridorTerrainPrefetch.computeConservativeNetworkChunkFootprint(
                net, IdentityCoordinateService.INSTANCE, cfg, 1, cancelled));
        assertThrows(CancellationException.class, () ->
            com.plot.plugin.road.crossing.RoadCrossingReconciler.reconcileCrossings(net.snapshot(), cancelled));
        assertThrows(CancellationException.class, () ->
            com.plot.plugin.road.crossing.RoadCrossingMaterializer.materializeOwnedWorkingCopyWithReport(net.snapshot(), cancelled));
        assertThrows(CancellationException.class, () ->
            com.plot.plugin.road.profile.RoadProfileSamplingAssembler.assembleAll(net, Map.of(), cfg, cancelled));

        // 确定性验证 Worker 在收到取消后停止并记录 lastWorkerStopLatencyNanos
        RoadPreviewAsyncExecutor executor = new RoadPreviewAsyncExecutor("APB09-CancelLatency");
        try {
            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch cancelledSignal = new CountDownLatch(1);
            long seq = executor.nextRequestSeq();
            RoadPreviewCancellationToken tok = new RoadPreviewCancellationToken();
            assertTrue(executor.submitLatest(seq, tok, t -> {
                started.countDown();
                try {
                    cancelledSignal.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                t.throwIfCancelled();
                return "SHOULD_NOT_COMPLETE";
            }, done -> fail("Cancelled task must never deliver")));

            assertTrue(started.await(5, TimeUnit.SECONDS));
            executor.cancelAll("user-cancel-mid-work");
            cancelledSignal.countDown();

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (executor.hasPendingOrActiveWork() && System.nanoTime() < deadline) {
                Thread.sleep(2);
            }
            assertFalse(executor.hasPendingOrActiveWork());
            assertTrue(executor.lastWorkerStopLatencyNanos() > 0L,
                "APB09: Executor must record worker stop latency after cooperative cancellation");
        } finally {
            executor.shutdown();
        }
    }

    // =========================================================================
    // APB11: 生产入口 RoadPreviewManager 8 维有效性门禁接线验证
    // =========================================================================

    @Test
    void apb11ProductionManagerWiresNetworkEditVersionProjectIdAndInvalidationIntoValidityGate() {
        RoadSystemConfig cfg = new RoadSystemConfig("apb11");
        RoadNetworkGenerator netGen = new RoadNetworkGenerator(new RoadGenerator(
            cfg, SnapshotCoordinateService.uniformScale(1.0), BlockProjectionHandler.getInstance()));
        com.plot.plugin.road.manager.RoadProjectStatus status = new com.plot.plugin.road.manager.RoadProjectStatus();
        com.plot.plugin.road.manager.RoadPreviewManager manager =
            new com.plot.plugin.road.manager.RoadPreviewManager(
                status,
                com.plot.core.context.PluginContext.from(com.plot.core.context.ApplicationContext.getInstance()));
        manager.setNetworkGenerator(netGen);
        manager.setActiveProjectId("project-alpha");

        RoadNetwork net = buildRichFacilityNetwork();
        long editBefore = manager.networkEditVersion();
        RoadPreviewRequest req = RoadPreviewRequest.capture(
            manager.previewAsyncExecutor().nextRequestSeq(),
            net, cfg, SnapshotCoordinateService.uniformScale(1.0),
            "project-alpha", editBefore, "", RoadCorridorTerrainPrefetch.worldTerrainEpoch(),
            netGen.incrementalCache().clearEpoch(), false);

        assertTrue(manager.validatePreviewRequest(req).valid(),
            "APB11: Fresh request matching manager state must pass production validity gate");

        // 1. 生产 invalidatePreview() 必须推进 networkEditVersion 并使旧请求失效
        manager.invalidatePreview();
        assertTrue(manager.networkEditVersion() > editBefore,
            "APB11: invalidatePreview() must increment networkEditVersion");
        assertFalse(manager.validatePreviewRequest(req).valid(),
            "APB11: Old request must be rejected after invalidatePreview()");

        // 2. 切项目 setActiveProjectId() 必须使旧项目请求失效
        RoadPreviewRequest req2 = RoadPreviewRequest.capture(
            manager.previewAsyncExecutor().nextRequestSeq(),
            net, cfg, SnapshotCoordinateService.uniformScale(1.0),
            "project-alpha", manager.networkEditVersion(), "", RoadCorridorTerrainPrefetch.worldTerrainEpoch(),
            netGen.incrementalCache().clearEpoch(), false);
        assertTrue(manager.validatePreviewRequest(req2).valid());
        manager.setActiveProjectId("project-beta");
        assertFalse(manager.validatePreviewRequest(req2).valid(),
            "APB11: Switching project must reject old project's preview request");

        // 3. 修改全局配置必须使旧配置请求失效
        RoadPreviewRequest req3 = RoadPreviewRequest.capture(
            manager.previewAsyncExecutor().nextRequestSeq(),
            net, cfg, SnapshotCoordinateService.uniformScale(1.0),
            "project-beta", manager.networkEditVersion(), "", RoadCorridorTerrainPrefetch.worldTerrainEpoch(),
            netGen.incrementalCache().clearEpoch(), false);
        assertTrue(manager.validatePreviewRequest(req3).valid());
        cfg.setRoadWidth(11);
        assertFalse(manager.validatePreviewRequest(req3).valid(),
            "APB11: Mutating live RoadSystemConfig must reject old preview request");

        manager.shutdownAsyncExecutor();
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
        main.setIncludeSidewalk(true);
        main.setSidewalkWidth(3);
        var lampStyle = com.plot.plugin.road.lamp.RoadLampPresets.ALL.getFirst().style();
        main.getCrossSection().getStreetFurniture().setRoadLampPlacement(
            new com.plot.plugin.road.lamp.RoadLampPlacement(
                lampStyle, com.plot.plugin.road.lamp.RoadLampPlacement.Sides.BOTH, 12, 0, 2, true, false));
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
