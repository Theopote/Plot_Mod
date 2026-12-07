package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.api.world.WorldProjectionSnapshot;
import com.plot.api.world.WorldViewBounds;
import com.plot.core.command.BlockRecord;
import com.plot.core.context.PluginContext;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.async.RoadPreviewAsyncExecutor;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.async.RoadPreviewRequest;
import com.plot.plugin.road.benchmark.RoadBenchmarkHarness;
import com.plot.plugin.road.benchmark.RoadBenchmarkScenarioCatalog;
import com.plot.plugin.road.benchmark.RoadNetworkBenchmarkFactory;
import com.plot.plugin.road.manager.RoadNetworkPreviewJob;
import com.plot.plugin.road.manager.RoadPreviewManager;
import com.plot.plugin.road.manager.RoadProjectStatus;
import com.plot.plugin.road.model.NetworkElevationMode;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.plugin.road.terrain.snapshot.IncompleteTerrainSnapshotException;
import com.plot.plugin.road.terrain.snapshot.RoadColumnTerrainCaptureJob;
import com.plot.plugin.road.terrain.snapshot.RoadColumnTerrainSnapshot;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCaptureCoordinator;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCaptureCoordinator.Stage;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCaptureCoordinator.StepBudgetConfig;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotDiagnostics;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotIdentity;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotReadiness.ProductionContext;
import com.plot.plugin.road.terrain.snapshot.SnapshotTerrainSampler;
import com.plot.plugin.road.vertical.RoadVerticalMode;
import com.plot.test.world.IdentityCoordinateService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.4.2B.3 (TSC01–TSC06 & B3-01–B3-08) 全网标高与纵断面后台求解及生产调度接入专项验收测试。
 */
class Phase2642B3BackgroundElevationAcceptanceTest {

    private RoadPreviewAsyncExecutor executor;
    private RoadPreviewManager manager;

    @BeforeEach
    void setUp() {
        executor = new RoadPreviewAsyncExecutor("Plot-B3-Test-Worker");
        RoadCorridorTerrainPrefetch.clearInflightPreviewConstructionChunks();
    }

    @AfterEach
    void tearDown() {
        if (manager != null) {
            manager.setOfflinePreviewTerrainHooksForTest(null);
            manager.shutdownAsyncExecutor();
            manager = null;
        }
        if (executor != null) {
            executor.shutdown();
            executor = null;
        }
        RoadCorridorTerrainPrefetch.clearInflightPreviewConstructionChunks();
    }

    // =========================================================================
    // 1. 同步 Prepare vs 后台 prepareElevationPure 全场景 100% 等价性
    // =========================================================================

    @Test
    void syncVsBackgroundPrepareElevationMatchesAcrossAllProfileAndTerrainModes() {
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();

        // (a) 自动纵断面 + 大高差起伏山谷/桥梁/隧道
        TerrainSampler steepTerrain = hillyTerrain(64, 18, 0.05);
        assertElevationEquivalence("auto-steep-hills", buildMultiRoadNetwork(false, false), cfg,
            IdentityCoordinateService.INSTANCE, steepTerrain);

        // (b) 人工节点标高（手动锁）+ 起伏地形
        assertElevationEquivalence("manual-node-elevation", buildMultiRoadNetwork(true, false), cfg,
            IdentityCoordinateService.INSTANCE, steepTerrain);

        // (c) 全网统一平路高程
        assertElevationEquivalence("uniform-flat-elevation", buildMultiRoadNetwork(false, true), cfg,
            IdentityCoordinateService.INSTANCE, steepTerrain);

        // (d) 立体交叉 + 平交 + 不同路宽（M04 预物化以隔离随机 crossing UUID）
        RoadBenchmarkScenarioCatalog.ScenarioSpec m04 = RoadBenchmarkScenarioCatalog.mixedTerrainScenarios()
            .stream()
            .filter(s -> "M04".equals(s.id()))
            .findFirst()
            .orElseThrow();
        RoadNetwork m04Materialized = RoadNetworkGenerator.preparePreviewTopologyPure(
            m04.networkSupplier().get().snapshot(),
            IdentityCoordinateService.INSTANCE,
            m04.config(),
            RoadPreviewCancellationToken.none()).generationNetwork();
        assertElevationEquivalence("M04-grade-separated-and-widths", m04Materialized, m04.config(),
            IdentityCoordinateService.INSTANCE, m04.terrain());

        // (e) 负坐标 + 非单位比例尺（2x 缩放）
        ICoordinateService scaledNegativeCoords = new SnapshotCoordinateService(
            new WorldProjectionSnapshot(new WorldViewBounds(-200.0, -100.0, -160.0, -40.0), 100f, 1f, 800f, 600f));
        RoadNetwork negNet = buildNegativeCoordNetwork();
        assertElevationEquivalence("negative-coords-2x-scale", negNet, cfg,
            scaledNegativeCoords, hillyTerrain(70, 12, 0.04));
    }

    private void assertElevationEquivalence(
            String label,
            RoadNetwork sourceNet,
            RoadSystemConfig cfg,
            ICoordinateService coords,
            TerrainSampler terrain) {
        // 1. 同步参考路径
        RoadNetworkGenerator syncGen = new RoadNetworkGenerator(new RoadGenerator(
            cfg, coords, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance()));
        RoadNetworkPreviewSession syncSession = syncGen.beginPreviewSession(sourceNet.snapshot(), terrain);
        syncGen.preparePreviewSession(syncSession);
        Map<String, Integer> syncElevations = Map.copyOf(syncSession.nodeElevations());
        var syncFailedIds = syncSession.networkResult().getFailedEdgeIds();

        // 2. 后台 L1 仅列级快照 + prepareElevationPure
        String projFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(coords);
        ProductionContext ctx = new ProductionContext("b3-eq-" + label, "minecraft:overworld", 1L, projFp);
        RoadTerrainCaptureCoordinator coord = new RoadTerrainCaptureCoordinator(
            executor, RoadTerrainMemoryBudget.DEFAULT, StepBudgetConfig.DEFAULT, System::nanoTime);
        RoadNetwork topoNet = RoadNetworkGenerator.preparePreviewTopologyPure(
            sourceNet.snapshot(), coords, cfg, RoadPreviewCancellationToken.none()).generationNetwork();
        coord.startCapture(topoNet, cfg, coords, () -> ctx, null, false);
        driveCoordinatorToStage(coord, Stage.COLUMN_READY, terrain, null);
        SnapshotTerrainSampler l1Sampler = coord.validatedColumnSamplerOrNull();
        assertNotNull(l1Sampler, label + ": L1 sampler must be COLUMN_READY");

        RoadNetworkGenerator.PreparedElevationResult bgResult = RoadNetworkGenerator.prepareElevationPure(
            topoNet, cfg, coords, l1Sampler, RoadPreviewCancellationToken.none());

        assertEquals(syncElevations, bgResult.nodeElevations(),
            label + ": Background L1 node elevations must match sync Prepare 100%");
        assertEquals(syncFailedIds, bgResult.failedEdgeMessages().keySet(),
            label + ": Background failed edge set must match sync Prepare 100%");
        coord.releaseCompletedSession();
    }

    // =========================================================================
    // 2. 后台求解零 3D 体素读取、零实时 World 读取、Worker-local Stationing 缓存无残留
    // =========================================================================

    @Test
    void backgroundPrepareElevationPerformsZeroVoxelAndZeroLiveWorldReads() {
        Thread mainThread = Thread.currentThread();
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        RoadNetwork net = buildMultiRoadNetwork(false, false);

        TerrainSampler worldThreadOnlyTerrain = new TerrainSampler() {
            private void assertMain() {
                assertSame(mainThread, Thread.currentThread(),
                    "B3-04 VIOLATION: Live TerrainSampler accessed off world thread!");
            }

            @Override public int sampleSurfaceY(Vec2d p) { assertMain(); return 64 + (int) Math.round(8 * Math.sin(p.x * 0.05)); }
            @Override public boolean isChunkLoaded(int x, int z) { assertMain(); return true; }
            @Override public boolean isSolidBlock(int x, int y, int z) { assertMain(); return y <= 64; }
            @Override public boolean isFluidBlock(int x, int y, int z) { assertMain(); return false; }
            @Override public boolean isGravityAffectedBlock(int x, int y, int z) { assertMain(); return false; }
            @Override public boolean isRoadClearableDecoration(int x, int y, int z) { assertMain(); return false; }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) { assertMain(); return y <= 64; }
            @Override public boolean isWireObstruction(int x, int y, int z) { assertMain(); return y <= 64; }
        };

        String projFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(coords);
        ProductionContext ctx = new ProductionContext("b3-l1-only", "minecraft:overworld", 1L, projFp);
        RoadTerrainCaptureCoordinator coord = new RoadTerrainCaptureCoordinator(
            executor, RoadTerrainMemoryBudget.DEFAULT, StepBudgetConfig.DEFAULT, System::nanoTime);
        RoadNetwork topoNet = RoadNetworkGenerator.preparePreviewTopologyPure(
            net.snapshot(), coords, cfg, RoadPreviewCancellationToken.none()).generationNetwork();

        coord.startCapture(topoNet, cfg, coords, () -> ctx, null, false);
        driveCoordinatorToStage(coord, Stage.COLUMN_READY, worldThreadOnlyTerrain, null);
        SnapshotTerrainSampler l1Sampler = coord.validatedColumnSamplerOrNull();
        assertNotNull(l1Sampler);
        // L1-only 采样器访问任意 3D 体素必须抛 IncompleteTerrainSnapshotException
        assertThrows(IncompleteTerrainSnapshotException.class, () -> l1Sampler.isSolidBlock(0, 64, 0));

        // 在后台 Worker 线程执行 prepareElevationPure
        AtomicReference<RoadNetworkGenerator.PreparedElevationResult> bgRef = new AtomicReference<>();
        AtomicReference<Throwable> errRef = new AtomicReference<>();
        AtomicBoolean ranOffMainThread = new AtomicBoolean(false);
        AtomicBoolean stationingCacheLeaked = new AtomicBoolean(true);

        long seq = executor.nextRequestSeq();
        executor.submitLatest(
            seq,
            new RoadPreviewCancellationToken(),
            tok -> {
                ranOffMainThread.set(Thread.currentThread() != mainThread);
                var res = RoadNetworkGenerator.prepareElevationPure(topoNet, cfg, coords, l1Sampler, tok);
                stationingCacheLeaked.set(
                    com.plot.plugin.road.station.RoadStationingReadCache.isActiveFor(topoNet));
                return res;
            },
            done -> {
                if (done.isSuccess()) {
                    bgRef.set(done.result());
                } else {
                    errRef.set(done.failure());
                }
            });

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (bgRef.get() == null && errRef.get() == null && System.nanoTime() < deadline) {
            executor.drainMainThreadDeliveries();
            LockSupport.parkNanos(200_000L);
        }
        assertNull(errRef.get(), "Background prepareElevationPure failed: " + errRef.get());
        assertNotNull(bgRef.get());
        assertTrue(ranOffMainThread.get(), "prepareElevationPure must run on background worker thread");
        assertFalse(stationingCacheLeaked.get(),
            "B3-04: Worker-local RoadStationingReadCache must be closed cleanly with no ThreadLocal leak");
        assertFalse(bgRef.get().nodeElevations().isEmpty());
        coord.releaseCompletedSession();
    }

    // =========================================================================
    // 3. 真实生产入口 RoadPreviewManager + RoadNetworkPreviewJob 全链路验收（零重复 Prepare + 0-diff）
    // =========================================================================

    @Test
    void productionPreviewManagerReusesBackgroundElevationWithZeroDuplicatePrepareAndZeroDiff() {
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        TerrainSampler terrain = hillyTerrain(64, 14, 0.05);
        RoadNetwork net = buildMultiRoadNetwork(false, false);

        // 同步参考生成结果
        RoadNetworkGenerator syncGen = new RoadNetworkGenerator(new RoadGenerator(
            cfg, coords, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance()));
        RoadNetworkGenerator.PreviewResult syncPreview = syncGen.generatePreview(net.snapshot(), terrain);

        // 真实生产 RoadPreviewManager + RoadNetworkPreviewJob 调度路径
        manager = createHeadlessPreviewManager(cfg, coords, terrain, "prod-b3-world", "minecraft:overworld");
        boolean started = manager.startNetworkPreview(net, false);
        assertTrue(started, "RoadPreviewManager.startNetworkPreview should start cleanly");

        RoadNetworkPreviewJob job = manager.activePreviewJobForTest();
        assertNotNull(job);
        drivePreviewManagerToTerminal(manager, job, 15);

        assertEquals(RoadNetworkPreviewJob.Phase.COMPLETED, job.phase(),
            "Production preview job must reach COMPLETED");
        assertTrue(job.isUsingSnapshotPipeline(),
            "B3-03: Production preview job must use two-stage terrain snapshot + background elevation pipeline");
        RoadNetworkPreviewSession session = job.sessionForTest();
        assertNotNull(session);
        assertTrue(session.isPreparedInBackground(),
            "B3-02: Session must be prepared on background thread");
        assertEquals(1, session.prepareInvocationCount(),
            "B3-02/B3-03: Prepare must execute exactly once (0 duplicate Prepare solves)");

        // 验证最终生成结果与同步全量生成 0-diff
        RoadGenerationResult prodAgg = manager.getLastGenerationResult();
        assertNotNull(prodAgg);
        Map<String, String> syncDigest = placementDigest(syncPreview.aggregate());
        Map<String, String> prodDigest = placementDigest(prodAgg);
        if (!syncDigest.equals(prodDigest)) {
            StringBuilder diff = new StringBuilder();
            diff.append("syncSize=").append(syncDigest.size()).append(" prodSize=").append(prodDigest.size()).append(" ");
            int shown = 0;
            for (var e : syncDigest.entrySet()) {
                String pv = prodDigest.get(e.getKey());
                if (!e.getValue().equals(pv)) {
                    diff.append("[sync ").append(e.getKey()).append("=").append(e.getValue()).append(" vs prod=").append(pv).append("] ");
                    if (++shown >= 10) break;
                }
            }
            for (var e : prodDigest.entrySet()) {
                if (!syncDigest.containsKey(e.getKey())) {
                    diff.append("[extra prod ").append(e.getKey()).append("=").append(e.getValue()).append("] ");
                    if (++shown >= 15) break;
                }
            }
            fail("B3-08: Production B.3 preview placement records must be 0-diff vs sync generatePreview: " + diff);
        }

        // 验证完成后地形快照内存预算已彻底释放
        assertEquals(0L, job.captureCoordinator().currentLiveBudgetBytes(),
            "TSC02: Completed preview must release snapshot memory budget to 0");
        assertNotNull(job.captureCoordinator().lastDiagnosticsSnapshot(),
            "TSC02: Lightweight capture diagnostics must remain readable after release");
    }

    // =========================================================================
    // 4. TSC01–TSC06: 统一 requestSeq/CancellationToken、取消/失效彻底释放、TSC04 实时重校验
    // =========================================================================

    @Test
    void unifiedRequestSeqCancelAndTerrainInvalidationReleaseAllResources() {
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        TerrainSampler terrain = new FlatTerrainSampler(64);
        RoadNetwork net = RoadNetworkBenchmarkFactory.chainNetwork(12);

        // (a) 取消路径：验证统一 requestSeq & 取消后彻底释放资源
        manager = createHeadlessPreviewManager(cfg, coords, terrain, "prod-b3-cancel", "minecraft:overworld");
        assertTrue(manager.startNetworkPreview(net, false));
        RoadNetworkPreviewJob job = manager.activePreviewJobForTest();
        assertNotNull(job);

        // 推进直到进入 PREPARING 且 captureCoordinator 已启动
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (job.captureCoordinator() == null && job.isRunning() && System.nanoTime() < deadline) {
            manager.tickPreviewJob();
            LockSupport.parkNanos(200_000L);
        }
        assertNotNull(job.captureCoordinator(), "Capture coordinator must start after topology delivery");
        assertEquals(job.request().requestSeq(), job.captureCoordinator().activeRequestSeq(),
            "TSC01: CaptureCoordinator must reuse the exact RoadPreviewRequest.requestSeq");

        manager.cancelPreviewJob();
        assertEquals(RoadNetworkPreviewJob.Phase.CANCELLED, job.phase());
        assertNull(job.captureCoordinator().activeColumnJobOrNull(), "TSC02: l1Job must be released on cancel");
        assertNull(job.captureCoordinator().activeVolumeJobOrNull(), "TSC02: l2Job must be released on cancel");
        awaitBudgetReleased(job.captureCoordinator());
        assertEquals(0L, job.captureCoordinator().currentLiveBudgetBytes(),
            "TSC02: Budget must return to 0 on cancel");
        assertNotNull(job.captureCoordinator().lastDiagnosticsSnapshot());

        // (b) 地形世代变化失效路径
        assertTrue(manager.startNetworkPreview(net, false));
        RoadNetworkPreviewJob job2 = manager.activePreviewJobForTest();
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (job2.captureCoordinator() == null && job2.isRunning() && System.nanoTime() < deadline) {
            manager.tickPreviewJob();
            LockSupport.parkNanos(200_000L);
        }
        RoadCorridorTerrainPrefetch.notifyWorldTerrainChanged();
        manager.tickPreviewJob();
        assertEquals(RoadNetworkPreviewJob.Phase.CANCELLED, job2.phase(),
            "Terrain epoch bump must invalidate inflight preview job");
        awaitBudgetReleased(job2.captureCoordinator());
        assertEquals(0L, job2.captureCoordinator().currentLiveBudgetBytes(),
            "TSC02: Budget must return to 0 on terrain invalidation");
    }

    @Test
    void tsc04RevalidatesContextBeforeConsumingColumnSamplerAndTsc05ForbidsSyncSolver() {
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        RoadNetwork net = RoadNetworkBenchmarkFactory.chainNetwork(4);
        String projFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(coords);

        AtomicLong epoch = new AtomicLong(10L);
        RoadPreviewRequest req = RoadPreviewRequest.capture(
            executor.nextRequestSeq(), net, cfg, coords, "proj-1", 1L, "w-tsc04", epoch.get(), 0L, false);
        RoadTerrainCaptureCoordinator coord = new RoadTerrainCaptureCoordinator(
            executor, RoadTerrainMemoryBudget.DEFAULT, StepBudgetConfig.DEFAULT, System::nanoTime);

        long seq = coord.startCaptureForRequest(
            req,
            net,
            () -> new ProductionContext("w-tsc04", "minecraft:overworld", epoch.get(), projFp),
            () -> true);
        assertEquals(req.requestSeq(), seq, "TSC01: startCaptureForRequest must preserve requestSeq");

        // TSC05: 生产入口必须停在 COLUMN_READY，不会自动同步执行 nodeElevationSolver 进入 L2
        driveCoordinatorToStage(coord, Stage.COLUMN_READY, new FlatTerrainSampler(64), null);
        assertEquals(Stage.COLUMN_READY, coord.stage());

        // TSC04: 到达 COLUMN_READY 后地形世代推进，再次调用 validatedColumnSamplerOrNull() 必须立即失效
        epoch.incrementAndGet();
        assertNull(coord.validatedColumnSamplerOrNull(),
            "TSC04: validatedColumnSamplerOrNull must re-check real-time context and reject stale epoch");
        assertEquals(Stage.INVALIDATED, coord.stage());
        assertEquals(0L, coord.currentLiveBudgetBytes());
    }

    @Test
    void cooperativeCancellationAbortsPrepareElevationPurePromptly() {
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        RoadNetwork net = RoadNetworkBenchmarkFactory.chainNetwork(12);
        RoadPreviewCancellationToken token = new RoadPreviewCancellationToken();
        token.cancel("pre-cancelled");
        assertThrows(CancellationException.class, () ->
            RoadNetworkGenerator.prepareElevationPure(net, cfg, coords, new FlatTerrainSampler(64), token));
    }

    @Test
    void b306AdaptiveStepBudgetCompletesInFewerTicksThanFixedCap() {
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        RoadNetwork net = RoadNetworkBenchmarkFactory.chainNetwork(16);
        TerrainSampler terrain = new FlatTerrainSampler(64);
        String projFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(coords);
        ProductionContext ctx = new ProductionContext("b3-adaptive", "minecraft:overworld", 1L, projFp);

        // 使用确定性虚拟时钟，避免 CI CPU 负载 / JaCoCo 插桩干扰时间预算判定
        AtomicLong fixedClock = new AtomicLong(1_000_000L);
        RoadTerrainCaptureCoordinator fixedCoord = new RoadTerrainCaptureCoordinator(
            executor, RoadTerrainMemoryBudget.DEFAULT, StepBudgetConfig.DEFAULT,
            () -> fixedClock.addAndGet(500L));
        fixedCoord.startCapture(net, cfg, coords, () -> ctx, null, false);
        int fixedTicks = driveCoordinatorToStageCountingCaptureTicks(fixedCoord, Stage.COLUMN_READY, terrain);
        fixedCoord.releaseCompletedSession();

        // B3-06 自适应步长（同 3ms 虚拟时间预算，允许动态提升至 4096 列/步）
        AtomicLong adaptiveClock = new AtomicLong(1_000_000L);
        RoadPreviewRequest req = RoadPreviewRequest.capture(
            executor.nextRequestSeq(), net, cfg, coords, "proj-adapt", 1L, "b3-adaptive", 1L, 0L, false);
        RoadTerrainCaptureCoordinator adaptiveCoord = new RoadTerrainCaptureCoordinator(
            executor, RoadTerrainMemoryBudget.DEFAULT, StepBudgetConfig.DEFAULT,
            () -> adaptiveClock.addAndGet(500L));
        adaptiveCoord.startCaptureForRequest(req, net, () -> ctx, () -> true);
        int adaptiveTicks = driveCoordinatorToStageCountingCaptureTicks(adaptiveCoord, Stage.COLUMN_READY, terrain);
        adaptiveCoord.releaseCompletedSession();

        assertTrue(adaptiveTicks < fixedTicks,
            "B3-06: Adaptive step budget should require fewer capture ticks ("
                + adaptiveTicks + ") than fixed 512 cap (" + fixedTicks + ")");
    }

    private static void awaitBudgetReleased(RoadTerrainCaptureCoordinator coord) {
        if (coord == null) return;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!coord.isBudgetReleased() && System.nanoTime() < deadline) {
            LockSupport.parkNanos(200_000L);
        }
        assertTrue(coord.isBudgetReleased(), "BEP03: Worker must exit and release capture budget");
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private RoadPreviewManager createHeadlessPreviewManager(
            RoadSystemConfig cfg,
            ICoordinateService coords,
            TerrainSampler terrain,
            String worldKey,
            String dimensionId) {
        PluginContext host = PluginContext.from(com.plot.core.context.ApplicationContext.getInstance());
        RoadPreviewManager mgr = new RoadPreviewManager(new RoadProjectStatus(), host);
        RoadNetworkGenerator gen = new RoadNetworkGenerator(new RoadGenerator(
            cfg, coords, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance()));
        mgr.setNetworkGenerator(gen);
        mgr.setWorldKeyLookup(() -> worldKey);
        String projFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(coords);
        mgr.setOfflinePreviewTerrainHooksForTest(new RoadPreviewManager.OfflinePreviewTerrainHooks(
            () -> new ProductionContext(
                worldKey,
                dimensionId,
                RoadCorridorTerrainPrefetch.worldTerrainEpoch(),
                projFp),
            () -> terrain,
            () -> RoadTerrainSnapshotDiagnostics.fromTerrainSampler(terrain),
            dimensionId));
        return mgr;
    }

    private static void drivePreviewManagerToTerminal(
            RoadPreviewManager mgr,
            RoadNetworkPreviewJob job,
            int timeoutSeconds) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (job.isRunning() && System.nanoTime() < deadline) {
            mgr.tickPreviewJob();
            LockSupport.parkNanos(100_000L);
        }
    }

    private static void driveCoordinatorToStage(
            RoadTerrainCaptureCoordinator coord,
            Stage target,
            TerrainSampler terrain,
            RoadTerrainSnapshotDiagnostics.VoxelFlagsReader reader) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (coord.stage() != target && System.nanoTime() < deadline) {
            Stage s = coord.tickWorldCapture(terrain, reader);
            if (s == Stage.FAILED || s == Stage.CANCELLED || s == Stage.INVALIDATED
                    || s == Stage.BUDGET_EXCEEDED || s == Stage.UNLOADED_CHUNK) {
                fail("Coordinator terminated unexpectedly: " + s + " (" + coord.terminalReason() + ")");
            }
            if (s == Stage.COLUMN_PLANNING || s == Stage.COLUMN_VALIDATING
                    || s == Stage.VOLUME_PLANNING || s == Stage.VOLUME_VALIDATING) {
                LockSupport.parkNanos(100_000L);
            }
        }
        assertEquals(target, coord.stage(), "Coordinator did not reach " + target);
    }

    private static int driveCoordinatorToStageCountingCaptureTicks(
            RoadTerrainCaptureCoordinator coord,
            Stage target,
            TerrainSampler terrain) {
        int captureTicks = 0;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (coord.stage() != target && System.nanoTime() < deadline) {
            Stage before = coord.stage();
            if (before == Stage.COLUMN_CAPTURING || before == Stage.VOLUME_CAPTURING) {
                captureTicks++;
            }
            Stage s = coord.tickWorldCapture(terrain, null);
            if (s == Stage.FAILED || s == Stage.CANCELLED || s == Stage.INVALIDATED
                    || s == Stage.BUDGET_EXCEEDED || s == Stage.UNLOADED_CHUNK) {
                fail("Coordinator terminated unexpectedly: " + s + " (" + coord.terminalReason() + ")");
            }
            if (s == Stage.COLUMN_PLANNING || s == Stage.COLUMN_VALIDATING
                    || s == Stage.VOLUME_PLANNING || s == Stage.VOLUME_VALIDATING) {
                LockSupport.parkNanos(100_000L);
            }
        }
        assertEquals(target, coord.stage());
        return captureTicks;
    }

    private static TerrainSampler hillyTerrain(int baseY, int amplitude, double freq) {
        return new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d p) {
                int wx = (int) Math.round(p.x);
                int wz = (int) Math.round(p.y);
                return baseY + (int) Math.round(amplitude * Math.sin(wx * freq) * Math.cos(wz * freq * 0.5));
            }

            @Override public boolean isChunkLoaded(int x, int z) { return true; }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= sampleSurfaceY(new Vec2d(x, z)); }
            @Override public boolean isFluidBlock(int x, int y, int z) { return false; }
            @Override public boolean isGravityAffectedBlock(int x, int y, int z) { return false; }
            @Override public boolean isRoadClearableDecoration(int x, int y, int z) { return false; }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) { return isSolidBlock(x, y, z); }
            @Override public boolean isWireObstruction(int x, int y, int z) { return isSolidBlock(x, y, z); }
        };
    }

    private static RoadNetwork buildMultiRoadNetwork(boolean withManualElevation, boolean uniformFlat) {
        RoadNetwork net = new RoadNetwork();
        Road rMain = net.createRoad("main-road");
        Road rBranch = net.createRoad("branch-road");
        RoadNode n0 = net.createNode(new Vec2d(0, 0));
        RoadNode n1 = net.createNode(new Vec2d(40, 0));
        RoadNode n2 = net.createNode(new Vec2d(80, 0));
        RoadNode n3 = net.createNode(new Vec2d(40, 40));
        if (withManualElevation) {
            n1.setManualElevation(72.0);
        }
        net.createEdge(n0.getId(), n1.getId(), List.of(new Vec2d(0, 0), new Vec2d(40, 0)), rMain.getId());
        net.createEdge(n1.getId(), n2.getId(), List.of(new Vec2d(40, 0), new Vec2d(80, 0)), rMain.getId());
        net.createEdge(n1.getId(), n3.getId(), List.of(new Vec2d(40, 0), new Vec2d(40, 40)), rBranch.getId());
        if (uniformFlat) {
            net.setElevationMode(NetworkElevationMode.UNIFORM_FLAT);
            net.setUniformElevationY(70);
        }
        return net;
    }

    private static RoadNetwork buildNegativeCoordNetwork() {
        RoadNetwork net = new RoadNetwork();
        Road r1 = net.createRoad("neg-r1");
        Road r2 = net.createRoad("neg-r2");
        RoadNode n0 = net.createNode(new Vec2d(-160, -80));
        RoadNode n1 = net.createNode(new Vec2d(-120, -80));
        RoadNode n2 = net.createNode(new Vec2d(-120, -40));
        net.createEdge(n0.getId(), n1.getId(), List.of(new Vec2d(-160, -80), new Vec2d(-120, -80)), r1.getId());
        net.createEdge(n1.getId(), n2.getId(), List.of(new Vec2d(-120, -80), new Vec2d(-120, -40)), r2.getId());
        return net;
    }

    private static Map<String, String> placementDigest(RoadGenerationResult result) {
        Map<String, String> map = new LinkedHashMap<>();
        List<BlockRecord> sorted = new ArrayList<>(result.placementRecords.values());
        sorted.sort((a, b) -> {
            int cmp = Integer.compare(a.pos.getX(), b.pos.getX());
            if (cmp != 0) return cmp;
            cmp = Integer.compare(a.pos.getY(), b.pos.getY());
            if (cmp != 0) return cmp;
            return Integer.compare(a.pos.getZ(), b.pos.getZ());
        });
        for (BlockRecord r : sorted) {
            map.put(r.pos.getX() + "," + r.pos.getY() + "," + r.pos.getZ(), r.newBlockId);
        }
        return map;
    }
}
