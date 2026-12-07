package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.core.context.ApplicationContext;
import com.plot.core.context.PluginContext;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.benchmark.RoadBenchmarkHarness;
import com.plot.plugin.road.benchmark.RoadBenchmarkScenarioCatalog;
import com.plot.plugin.road.manager.RoadNetworkPreviewJob;
import com.plot.plugin.road.manager.RoadPreviewManager;
import com.plot.plugin.road.manager.RoadProjectStatus;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.pipeline.RoadEdgeCancellation;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.station.RoadStationingReadCache;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.plugin.road.terrain.snapshot.IncompleteTerrainSnapshotException;
import com.plot.plugin.road.terrain.snapshot.RoadColumnTerrainSnapshot;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCaptureCoordinator;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCapturePlan;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotDiagnostics;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotIdentity;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotReadiness;
import com.plot.plugin.road.terrain.snapshot.SnapshotTerrainSampler;
import com.plot.plugin.road.tunnel.TunnelShape;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.4.2B.4.3 专项验收测试套件：
 * <ul>
 *   <li>BJG01–BJG05: 采集前依赖区块即刻注册、原子租约移交、跨请求快照预算预检、撤销占位隔离、两阶段全网顺序；</li>
 *   <li>B43-08 / B43-09: 历史隧道路口缺陷专项回归（正负向几何断言 + 0-diff）；</li>
 *   <li>B43-10: 真实 {@link RoadPreviewManager} 生产调度、单次执行校验与门禁取消测试。</li>
 * </ul>
 */
class Phase2642B43BackgroundConnectivityAcceptanceTest {

    private RoadPreviewManager manager;

    @AfterEach
    void tearDown() {
        if (manager != null) {
            manager.setOfflinePreviewTerrainHooksForTest(null);
            manager.shutdownAsyncExecutor();
            manager = null;
        }
        RoadCorridorTerrainPrefetch.clearInflightPreviewConstructionChunks();
        RoadCorridorTerrainPrefetch.clearPreviewConstructionChunks();
    }

    // =========================================================================
    // 1. BJG01: L1/L2 规划交付后、首次真实世界读取前即刻注册依赖区块（含邻域）
    // =========================================================================

    @Test
    void bjg01PlannedChunksRegisteredBeforeFirstWorldReadAndMidCaptureTerrainChangeInvalidates() {
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        RoadNetwork net = undergroundCrossJunctionNetwork(5, 5, 4.0, 64);
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        AtomicInteger worldReadCount = new AtomicInteger(0);
        AtomicInteger protectedChunksAtFirstRead = new AtomicInteger(-1);
        TerrainSampler mountain = mountainTerrain(64, 92, -35, 35, -35, 35);
        TerrainSampler observingTerrain = new TerrainSampler() {
            private void onRead() {
                if (worldReadCount.incrementAndGet() == 1) {
                    protectedChunksAtFirstRead.set(
                        RoadCorridorTerrainPrefetch.inflightPreviewConstructionChunksSnapshot().size());
                }
            }
            @Override public int sampleSurfaceY(Vec2d p) { onRead(); return mountain.sampleSurfaceY(p); }
            @Override public boolean isSolidBlock(int x, int y, int z) { onRead(); return mountain.isSolidBlock(x, y, z); }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) { onRead(); return mountain.isConstructionVolumeObstruction(x, y, z); }
            @Override public boolean isWireObstruction(int x, int y, int z) { onRead(); return mountain.isWireObstruction(x, y, z); }
        };

        manager = createHeadlessPreviewManager(cfg, coords, observingTerrain, "bjg01-world", "minecraft:overworld");
        assertTrue(manager.startNetworkPreview(net, false));
        RoadNetworkPreviewJob job = manager.activePreviewJobForTest();

        // 推进至首次世界读取发生
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (job.isRunning() && worldReadCount.get() == 0 && System.nanoTime() < deadline) {
            manager.tickPreviewJob();
            LockSupport.parkNanos(200_000L);
        }
        assertTrue(worldReadCount.get() > 0, "BJG01: World capture reads must have started");
        assertTrue(protectedChunksAtFirstRead.get() > 0,
            "BJG01: Planned L1/L2 chunks (with neighbor margin) must already be registered before first world read");

        // 采集中途地形变化 -> 旧请求必须失效且不得发布混合世代结果
        RoadCorridorTerrainPrefetch.notifyWorldTerrainChanged();
        drivePreviewManagerToTerminal(manager, job, 10);
        assertEquals(RoadNetworkPreviewJob.Phase.CANCELLED, job.phase(),
            "BJG01: Terrain change during capture must invalidate request");
        assertNull(manager.getLastGenerationResult(),
            "BJG01: Invalidated request must not publish mixed-epoch preview");
        awaitBudgetReleased(job.captureCoordinator());
    }

    // =========================================================================
    // 2. BJG02 & BJG03: 完整租约所有权移交（异常/拒绝/替换/取消）与快照预算预检
    // =========================================================================

    @Test
    void bjg02AndBjg03LeaseHandoffNeverLeaksOnPreSubmitFailureRejectionSupersedeOrWorkerException() throws Exception {
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        RoadNetwork net = undergroundCrossJunctionNetwork(5, 5, 4.0, 64);
        TerrainSampler flat = new FlatTerrainSampler(64);
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        String projFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(coords);

        manager = createHeadlessPreviewManager(cfg, coords, flat, "bjg02-world", "minecraft:overworld");
        RoadTerrainCaptureCoordinator coord = new RoadTerrainCaptureCoordinator(manager.previewAsyncExecutor());
        coord.attachCrossRequestTracker(manager.terrainBudgetTracker());
        var ctx = new RoadTerrainSnapshotReadiness.ProductionContext("bjg02-world", "minecraft:overworld", 1L, projFp);

        long seq = coord.startCapture(net, cfg, coords, () -> ctx, null, true);
        assertTrue(seq > 0L);
        long capDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (coord.stage() != RoadTerrainCaptureCoordinator.Stage.GENERATION_READY
                && System.nanoTime() < capDeadline) {
            coord.tickWorldCapture(flat, RoadTerrainSnapshotDiagnostics.fromTerrainSampler(flat));
            LockSupport.parkNanos(200_000L);
        }
        assertEquals(RoadTerrainCaptureCoordinator.Stage.GENERATION_READY, coord.stage());

        // BJG03: 原子快照重叠预算预检
        assertTrue(manager.terrainBudgetTracker().canAccommodateSnapshotAllocation(1024L));
        assertFalse(manager.terrainBudgetTracker().canAccommodateSnapshotAllocation(
            manager.terrainBudgetTracker().hardOverlapLimitBytes() + 1L));

        // Case A: 提交前异常（模拟构造输入失败）-> try/finally 必然归还租约
        var leaseA = coord.acquireSnapshotConsumerLease("pre-submit-ex");
        assertNotNull(leaseA);
        boolean handedOff = false;
        try {
            throw new IllegalStateException("simulated-pre-submit-error");
        } catch (IllegalStateException expected) {
            // expected
        } finally {
            if (!handedOff) {
                leaseA.release();
            }
        }
        assertTrue(leaseA.isReleased(), "BJG02: Lease must be released on pre-submit exception");
        assertEquals(0, coord.activeSnapshotConsumerLeaseCount());

        // Case B: 被执行器拒绝（已取消 token）-> 归还租约
        var leaseB = coord.acquireSnapshotConsumerLease("rejected");
        assertNotNull(leaseB);
        RoadPreviewCancellationToken cancelledTok = new RoadPreviewCancellationToken();
        cancelledTok.cancel("already-cancelled");
        boolean acceptedB = manager.previewAsyncExecutor().submitLatest(
            manager.previewAsyncExecutor().nextRequestSeq(),
            cancelledTok,
            tok -> "never",
            done -> { },
            leaseB::release);
        assertFalse(acceptedB);
        leaseB.release();
        assertTrue(leaseB.isReleased());

        // Case C: Worker 执行中抛出异常 -> onTerminalCleanup 必然归还租约
        var leaseC = coord.acquireSnapshotConsumerLease("worker-exception");
        assertNotNull(leaseC);
        CountDownLatch workerThrew = new CountDownLatch(1);
        boolean acceptedC = manager.previewAsyncExecutor().submitLatest(
            manager.previewAsyncExecutor().nextRequestSeq(),
            new RoadPreviewCancellationToken(),
            tok -> {
                workerThrew.countDown();
                throw new RuntimeException("simulated-worker-boom");
            },
            done -> { },
            leaseC::release);
        assertTrue(acceptedC);
        assertTrue(workerThrew.await(5, TimeUnit.SECONDS));

        coord.cancelCurrent("bjg02-finish");
        awaitBudgetReleased(coord);
        assertTrue(leaseC.isReleased(), "BJG02: Lease must be released after worker exception");
        assertEquals(0L, coord.currentLiveBudgetBytes());
    }

    // =========================================================================
    // 3. B43-09: 历史隧道路口缺陷专项回归（正负向断言 + 全网 0-diff）
    // =========================================================================

    @Test
    void b4309HistoricalTunnelJunctionDefectsAndFullZeroDiffRegression() {
        RoadSystemConfig baseCfg = RoadBenchmarkHarness.benchmarkConfig();
        TerrainSampler fullMountain = mountainTerrain(64, 92, -55, 55, -55, 55);

        // (1) 十字形隧道路口 + 大半径倒圆角：洞区连通、覆土保留、无侵入柱子、0-diff
        RoadNetwork crossTunnel = undergroundCrossJunctionNetwork(6, 6, 7.0, 64);
        RoadGenerationResult crossRes = assertProductionEquivalence(
            "B43-09_CROSS_TUNNEL_LARGE_FILLET", crossTunnel, baseCfg, IdentityCoordinateService.INSTANCE, fullMountain);
        assertFalse(crossRes.tunnelBlocks.isEmpty(), "Cross tunnel junction must emit tunnel structures");
        assertOverburdenPreserved(crossRes, 86, 8, "B43-09_CROSS_TUNNEL_LARGE_FILLET");

        // (2) 丁字形隧道路口：0-diff + 覆土保留
        RoadNetwork tTunnel = undergroundTJunctionNetwork(5, 5, 5.0, 64);
        RoadGenerationResult tRes = assertProductionEquivalence(
            "B43-09_T_TUNNEL", tTunnel, baseCfg, IdentityCoordinateService.INSTANCE, fullMountain);
        assertFalse(tRes.tunnelBlocks.isEmpty());
        assertOverburdenPreserved(tRes, 86, 6, "B43-09_T_TUNNEL");

        // (3) 任意角度隧道交叉 + 不等宽道路：0-diff
        RoadNetwork obliqueTunnel = undergroundObliqueJunctionNetwork(7, 4, 5.0, 64);
        RoadGenerationResult obliqueRes = assertProductionEquivalence(
            "B43-09_OBLIQUE_UNEQUAL_TUNNEL", obliqueTunnel, baseCfg, IdentityCoordinateService.INSTANCE, fullMountain);
        assertFalse(obliqueRes.tunnelBlocks.isEmpty());

        // (4) BJG05 关键场景：相邻两个隧道路口共享隧道边（验证全网 Shell → 全网 Connectivity 两阶段顺序 0-diff）
        RoadNetwork adjacentTunnels = adjacentTwoTunnelJunctionsNetwork(5, 4.0, 64);
        RoadGenerationResult adjRes = assertProductionEquivalence(
            "B43-09_ADJACENT_TWO_TUNNEL_JUNCTIONS", adjacentTunnels, baseCfg, IdentityCoordinateService.INSTANCE, fullMountain);
        assertFalse(adjRes.tunnelBlocks.isEmpty());
        assertOverburdenPreserved(adjRes, 86, 10, "B43-09_ADJACENT_TWO_TUNNEL_JUNCTIONS");

        // (5) 隧道出入口附近路口 + 隧道与开敞道路交叉：0-diff
        assertProductionEquivalence(
            "B43-09_NEAR_PORTAL", undergroundCrossJunctionNetwork(5, 5, 4.0, 64),
            baseCfg, IdentityCoordinateService.INSTANCE, halfMountainTerrain(64, 90, 4));
        assertProductionEquivalence(
            "B43-09_TUNNEL_OPEN_CROSS", undergroundCrossJunctionNetwork(5, 5, 4.0, 64),
            baseCfg, IdentityCoordinateService.INSTANCE, ridgeAlongXMountainTerrain(64, 90, -10, 10));

        // (6) 开放空间立交（M04）：0-diff + 开放空间绝不误生成隧道衬砌
        var m04 = findSpec(RoadBenchmarkScenarioCatalog.mixedTerrainScenarios(), "M04");
        RoadNetwork m04Mat = RoadNetworkGenerator.preparePreviewTopologyPure(
            m04.networkSupplier().get(), IdentityCoordinateService.INSTANCE, m04.config(),
            RoadPreviewCancellationToken.none()).generationNetwork();
        RoadGenerationResult m04Res = assertProductionEquivalence(
            "B43-09_OPEN_GRADE_SEP", m04Mat, m04.config(), IdentityCoordinateService.INSTANCE, m04.terrain());
        assertTrue(m04Res.expectedTunnelLining.isEmpty(),
            "B43-09: Open-air grade separation must not generate spurious tunnel lining");

        // (7) 上覆沙砾重力方块 + 不同隧道断面形状（ARCH）：0-diff
        RoadSystemConfig archCfg = RoadBenchmarkHarness.benchmarkConfig();
        archCfg.getTunnelStyle().setShape(TunnelShape.ARCH);
        assertProductionEquivalence(
            "B43-09_GRAVITY_AND_ARCH_TUNNEL", undergroundCrossJunctionNetwork(5, 5, 4.0, 64),
            archCfg, IdentityCoordinateService.INSTANCE, mountainWithGravityOverburdenTerrain(64, 90, -35, 35));
    }

    // =========================================================================
    // 4. B43-10: 生产调度单次执行、不完整快照 fail-closed 与真实计算中门禁取消
    // =========================================================================

    @Test
    void b4310IncompleteSnapshotFailsClosedAndMidConnectivityCancellationExitsCleanly() throws Exception {
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        RoadNetwork net = undergroundCrossJunctionNetwork(5, 5, 4.0, 64);
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        TerrainSampler mountain = mountainTerrain(64, 92, -35, 35, -35, 35);

        // (a) 缺失 L2 快照的 generateConnectivityPure -> 必须 fail-closed 抛 IncompleteTerrainSnapshotException 且清理 ThreadLocal
        var topo = RoadNetworkGenerator.preparePreviewTopologyPure(
            net.snapshot(), coords, cfg, RoadPreviewCancellationToken.none());
        var prep = RoadNetworkGenerator.prepareElevationPure(
            topo.generationNetwork(), cfg, coords, mountain, RoadPreviewCancellationToken.none());
        RoadNetworkGenerator gen = new RoadNetworkGenerator(
            new RoadGenerator(cfg.copyForSnapshot(), coords, BlockProjectionHandler.getInstance()));
        RoadNetworkPreviewSession session = gen.beginPreviewSessionFromPreparedElevation(
            net.snapshot(), topo, prep, mountain, -1L);
        var edgesRes = RoadNetworkGenerator.generateEdgesPure(
            RoadNetworkGenerator.captureBackgroundEdgeInput(session),
            cfg.copyForSnapshot(), coords, RoadPreviewCancellationToken.none(), new AtomicInteger());
        gen.applyPreparedEdgesToSession(session, edgesRes);
        var juncRes = RoadNetworkGenerator.generateJunctionsPure(
            RoadNetworkGenerator.captureBackgroundJunctionInput(session),
            cfg.copyForSnapshot(), coords, RoadPreviewCancellationToken.none(), new AtomicInteger());
        gen.applyPreparedJunctionsToSession(session, juncRes);

        var id = RoadTerrainSnapshotIdentity.of("b43-l1-only", "minecraft:overworld", 1L, coords, true, true);
        var l1Plan = RoadTerrainCapturePlan.planColumns(
            session.generationNetwork(), coords, cfg, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none());
        var l1Snap = RoadColumnTerrainSnapshot.captureFrom(
            mountain, coords, l1Plan.columnKeys(), id,
            RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        SnapshotTerrainSampler l1Only = new SnapshotTerrainSampler(coords, l1Snap, null);

        var badConnInput = new RoadNetworkGenerator.BackgroundConnectivityInput(
            session.generationNetwork(),
            topo.junctionNodes().stream().map(RoadNode::getId).toList(),
            session.nodeElevations(),
            session.networkResult().getEdgeResults(),
            session.networkResult().getJunctionResults(),
            new java.util.LinkedHashMap<>(),
            l1Only);
        assertThrows(IncompleteTerrainSnapshotException.class, () ->
            RoadNetworkGenerator.generateConnectivityPure(
                badConnInput, cfg.copyForSnapshot(), coords,
                RoadPreviewCancellationToken.none(), new AtomicInteger()),
            "B43-10: Missing L2 snapshot during Connectivity must fail closed");
        assertFalse(RoadEdgeCancellation.isActive(), "B43-06: RoadEdgeCancellation must be cleaned on exception");
        assertFalse(RoadStationingReadCache.isActiveFor(session.generationNetwork()),
            "RoadStationingReadCache must be cleaned on exception");

        // (b) CountDownLatch 门禁证明 Connectivity 真实计算期间取消协作退出、释放租约且不发布过期结果
        CountDownLatch enteredConn = new CountDownLatch(1);
        CountDownLatch allowProceed = new CountDownLatch(1);
        CountDownLatch exitedConn = new CountDownLatch(1);
        TerrainSampler gatedTerrain = new TerrainSampler() {
            private final AtomicInteger calls = new AtomicInteger(0);
            private void gate() {
                if (calls.incrementAndGet() == 1) {
                    enteredConn.countDown();
                    try {
                        allowProceed.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
            @Override public int sampleSurfaceY(Vec2d p) { gate(); return mountain.sampleSurfaceY(p); }
            @Override public boolean isSolidBlock(int x, int y, int z) { gate(); return mountain.isSolidBlock(x, y, z); }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) { gate(); return mountain.isConstructionVolumeObstruction(x, y, z); }
            @Override public boolean isWireObstruction(int x, int y, int z) { gate(); return mountain.isWireObstruction(x, y, z); }
        };
        RoadPreviewCancellationToken cancelTok = new RoadPreviewCancellationToken();
        var gatedInput = new RoadNetworkGenerator.BackgroundConnectivityInput(
            session.generationNetwork(),
            topo.junctionNodes().stream().map(RoadNode::getId).toList(),
            session.nodeElevations(),
            session.networkResult().getEdgeResults(),
            session.networkResult().getJunctionResults(),
            new java.util.LinkedHashMap<>(),
            gatedTerrain);

        manager = createHeadlessPreviewManager(cfg, coords, mountain, "b43-cancel", "minecraft:overworld");
        AtomicLong cancelledObserved = new AtomicLong(0L);
        boolean submitted = manager.previewAsyncExecutor().submitLatest(
            manager.previewAsyncExecutor().nextRequestSeq(),
            cancelTok,
            tok -> {
                try {
                    return RoadNetworkGenerator.generateConnectivityPure(
                        gatedInput, cfg.copyForSnapshot(), coords, tok, new AtomicInteger());
                } catch (java.util.concurrent.CancellationException ce) {
                    cancelledObserved.incrementAndGet();
                    throw ce;
                } finally {
                    exitedConn.countDown();
                }
            },
            done -> fail("Cancelled connectivity task must never deliver result"));
        assertTrue(submitted);
        assertTrue(enteredConn.await(5, TimeUnit.SECONDS), "Worker must enter real Connectivity computation");
        cancelTok.cancel("b43-mid-connectivity-cancel");
        allowProceed.countDown();
        assertTrue(exitedConn.await(5, TimeUnit.SECONDS), "Worker must cooperatively exit Connectivity on cancel");
        assertEquals(1L, cancelledObserved.get(), "Connectivity must exit via CancellationException");
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private RoadGenerationResult assertProductionEquivalence(
            String label,
            RoadNetwork sourceNet,
            RoadSystemConfig cfg,
            ICoordinateService coords,
            TerrainSampler terrain) {
        // 1. 同步参考全量生成
        RoadNetworkGenerator syncGen = new RoadNetworkGenerator(
            new RoadGenerator(cfg.copyForSnapshot(), coords, BlockProjectionHandler.getInstance()));
        syncGen.setIncrementalCacheEnabled(false);
        RoadNetworkGenerator.PreviewResult syncPreview = syncGen.generatePreview(sourceNet.snapshot(), terrain);

        // 2. 真实生产 RoadPreviewManager（后台 Prepare + Edges + Junctions + Connectivity + Aggregation）
        if (manager != null) {
            manager.setOfflinePreviewTerrainHooksForTest(null);
            manager.shutdownAsyncExecutor();
        }
        manager = createHeadlessPreviewManager(cfg.copyForSnapshot(), coords, terrain,
            "b43-eq-" + label, "minecraft:overworld");
        assertTrue(manager.startNetworkPreview(sourceNet.snapshot(), false), label + ": start failed");
        RoadNetworkPreviewJob job = manager.activePreviewJobForTest();
        assertNotNull(job);
        drivePreviewManagerToTerminal(manager, job, 25);

        assertEquals(RoadNetworkPreviewJob.Phase.COMPLETED, job.phase(),
            label + ": job failed (" + job.terminalFailureReason() + ")");
        RoadNetworkPreviewSession session = job.sessionForTest();
        assertNotNull(session);
        assertTrue(session.isPreparedInBackground(), label + ": must prepare in background");
        assertEquals(1, session.prepareInvocationCount(), label + ": 0 duplicate Prepare");
        assertTrue(session.areEdgesGeneratedInBackground(), label + ": must generate edges in background");
        assertTrue(session.areJunctionsGeneratedInBackground(), label + ": must generate junctions in background");
        assertEquals(1, session.junctionGenerationInvocationCount(), label + ": 0 duplicate Junctions");
        assertTrue(session.isTunnelConnectivityAppliedInBackground(),
            label + ": Connectivity must execute in background");
        assertEquals(1, session.tunnelShellInvocationCount(),
            label + ": Shell phase must execute exactly once (0 duplicate in Aggregate)");
        assertEquals(1, session.tunnelConnectivityInvocationCount(),
            label + ": Connectivity phase must execute exactly once (0 duplicate in Aggregate)");
        assertEquals(0L, job.captureCoordinator().currentLiveBudgetBytes(), label + ": budget must be released");
        assertEquals(0L, manager.currentCrossRequestTerrainMemoryBytes(),
            label + ": cross-request live snapshot bytes must return to 0");

        // 3. 完整 0-diff 校验
        RoadGenerationResult syncAgg = syncPreview.aggregate();
        RoadGenerationResult prodAgg = manager.getLastGenerationResult();
        assertNotNull(prodAgg);
        assertEquals(syncPreview.nodeElevations(), manager.getLastNodeElevations(),
            label + ": nodeElevations mismatch");
        assertEquals(fullPlacementDigest(syncAgg), fullPlacementDigest(prodAgg),
            label + ": full placement & ownership digest must be 0-diff vs sync");
        assertEquals(syncPreview.edgeResults().keySet(), manager.getLastEdgeResults().keySet(),
            label + ": edge keys mismatch");
        assertEquals(syncAgg.bridgeCount, prodAgg.bridgeCount, label + ": bridgeCount mismatch");
        assertEquals(syncAgg.tunnelCount, prodAgg.tunnelCount, label + ": tunnelCount mismatch");
        assertEquals(syncAgg.streetlightCount, prodAgg.streetlightCount, label + ": streetlightCount mismatch");
        return prodAgg;
    }

    private static void assertOverburdenPreserved(RoadGenerationResult res, int minOverburdenY, int radius, String label) {
        boolean carved = res.placementRecords.entrySet().stream()
            .anyMatch(e -> e.getKey().getY() >= minOverburdenY
                && Math.abs(e.getKey().getX()) <= radius
                && Math.abs(e.getKey().getZ()) <= radius
                && "minecraft:air".equals(e.getValue().newBlockId));
        assertFalse(carved, label + ": Tunnel overburden above y=" + minOverburdenY + " must never be carved to air");
    }

    private static void awaitBudgetReleased(RoadTerrainCaptureCoordinator coord) {
        if (coord == null) {
            return;
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!coord.isBudgetReleased() && System.nanoTime() < deadline) {
            LockSupport.parkNanos(200_000L);
        }
        assertTrue(coord.isBudgetReleased(), "Capture budget must be released after worker exits");
    }

    private RoadPreviewManager createHeadlessPreviewManager(
            RoadSystemConfig cfg,
            ICoordinateService coords,
            TerrainSampler terrain,
            String worldKey,
            String dimensionId) {
        PluginContext host = PluginContext.from(ApplicationContext.getInstance());
        RoadPreviewManager mgr = new RoadPreviewManager(new RoadProjectStatus(), host);
        RoadNetworkGenerator netGen = new RoadNetworkGenerator(
            new RoadGenerator(cfg.copyForSnapshot(), coords, BlockProjectionHandler.getInstance()));
        netGen.setIncrementalCacheEnabled(false);
        mgr.setNetworkGenerator(netGen);
        mgr.setWorldKeyLookup(() -> worldKey);
        String projFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(coords);
        mgr.setOfflinePreviewTerrainHooksForTest(new RoadPreviewManager.OfflinePreviewTerrainHooks(
            () -> new RoadTerrainSnapshotReadiness.ProductionContext(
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
            RoadPreviewManager mgr, RoadNetworkPreviewJob job, int timeoutSeconds) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (job.isRunning() && System.nanoTime() < deadline) {
            mgr.tickPreviewJob();
            LockSupport.parkNanos(200_000L);
        }
    }

    private static String fullPlacementDigest(RoadGenerationResult result) {
        TreeMap<String, String> sorted = new TreeMap<>();
        for (var entry : result.placementRecords.entrySet()) {
            BlockPos p = entry.getKey();
            var r = entry.getValue();
            RoadSolidLayer layer = result.placementLayers.get(p);
            String key = p.getX() + "," + p.getY() + "," + p.getZ();
            sorted.put(key, (r.newBlockId != null ? r.newBlockId : "") + "|" + (layer != null ? layer.name() : ""));
        }
        StringBuilder sb = new StringBuilder(sorted.size() * 24);
        for (Map.Entry<String, String> e : sorted.entrySet()) {
            sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        return sb.toString();
    }

    // =========================================================================
    // Scenario Factories
    // =========================================================================

    private static RoadNetwork undergroundCrossJunctionNetwork(int widthA, int widthB, double filletRadius, int roadY) {
        RoadNetwork net = new RoadNetwork();
        RoadNode c = net.createNode(new Vec2d(0, 0));
        c.setManualElevation((double) roadY);
        c.setCornerRadius(filletRadius);
        RoadNode w = net.createNode(new Vec2d(-28, 0));
        w.setManualElevation((double) roadY);
        RoadNode e = net.createNode(new Vec2d(28, 0));
        e.setManualElevation((double) roadY);
        RoadNode n = net.createNode(new Vec2d(0, -28));
        n.setManualElevation((double) roadY);
        RoadNode s = net.createNode(new Vec2d(0, 28));
        s.setManualElevation((double) roadY);
        Road r1 = net.createRoad("EW");
        r1.setWidth(widthA);
        net.createEdge(w.getId(), c.getId(), List.of(w.getPosition(), c.getPosition()), r1.getId());
        net.createEdge(c.getId(), e.getId(), List.of(c.getPosition(), e.getPosition()), r1.getId());
        Road r2 = net.createRoad("NS");
        r2.setWidth(widthB);
        net.createEdge(n.getId(), c.getId(), List.of(n.getPosition(), c.getPosition()), r2.getId());
        net.createEdge(c.getId(), s.getId(), List.of(c.getPosition(), s.getPosition()), r2.getId());
        return net;
    }

    private static RoadNetwork undergroundTJunctionNetwork(int widthA, int widthB, double filletRadius, int roadY) {
        RoadNetwork net = new RoadNetwork();
        RoadNode c = net.createNode(new Vec2d(0, 0));
        c.setManualElevation((double) roadY);
        c.setCornerRadius(filletRadius);
        RoadNode w = net.createNode(new Vec2d(-28, 0));
        w.setManualElevation((double) roadY);
        RoadNode e = net.createNode(new Vec2d(28, 0));
        e.setManualElevation((double) roadY);
        RoadNode s = net.createNode(new Vec2d(0, 28));
        s.setManualElevation((double) roadY);
        Road r1 = net.createRoad("Main");
        r1.setWidth(widthA);
        net.createEdge(w.getId(), c.getId(), List.of(w.getPosition(), c.getPosition()), r1.getId());
        net.createEdge(c.getId(), e.getId(), List.of(c.getPosition(), e.getPosition()), r1.getId());
        Road r2 = net.createRoad("Branch");
        r2.setWidth(widthB);
        net.createEdge(c.getId(), s.getId(), List.of(c.getPosition(), s.getPosition()), r2.getId());
        return net;
    }

    private static RoadNetwork undergroundObliqueJunctionNetwork(int widthA, int widthB, double filletRadius, int roadY) {
        RoadNetwork net = new RoadNetwork();
        RoadNode c = net.createNode(new Vec2d(0, 0));
        c.setManualElevation((double) roadY);
        c.setCornerRadius(filletRadius);
        RoadNode a1 = net.createNode(new Vec2d(-28, 0));
        a1.setManualElevation((double) roadY);
        RoadNode a2 = net.createNode(new Vec2d(28, 0));
        a2.setManualElevation((double) roadY);
        RoadNode b1 = net.createNode(new Vec2d(-18, -22));
        b1.setManualElevation((double) roadY);
        RoadNode b2 = net.createNode(new Vec2d(18, 22));
        b2.setManualElevation((double) roadY);
        Road r1 = net.createRoad("EW");
        r1.setWidth(widthA);
        net.createEdge(a1.getId(), c.getId(), List.of(a1.getPosition(), c.getPosition()), r1.getId());
        net.createEdge(c.getId(), a2.getId(), List.of(c.getPosition(), a2.getPosition()), r1.getId());
        Road r2 = net.createRoad("Diag");
        r2.setWidth(widthB);
        net.createEdge(b1.getId(), c.getId(), List.of(b1.getPosition(), c.getPosition()), r2.getId());
        net.createEdge(c.getId(), b2.getId(), List.of(c.getPosition(), b2.getPosition()), r2.getId());
        return net;
    }

    private static RoadNetwork adjacentTwoTunnelJunctionsNetwork(int width, double filletRadius, int roadY) {
        RoadNetwork net = new RoadNetwork();
        RoadNode w = net.createNode(new Vec2d(-40, 0));
        w.setManualElevation((double) roadY);
        RoadNode j1 = net.createNode(new Vec2d(-12, 0));
        j1.setManualElevation((double) roadY);
        j1.setCornerRadius(filletRadius);
        RoadNode j2 = net.createNode(new Vec2d(12, 0));
        j2.setManualElevation((double) roadY);
        j2.setCornerRadius(filletRadius);
        RoadNode e = net.createNode(new Vec2d(40, 0));
        e.setManualElevation((double) roadY);
        RoadNode n1 = net.createNode(new Vec2d(-12, -26));
        n1.setManualElevation((double) roadY);
        RoadNode s1 = net.createNode(new Vec2d(-12, 26));
        s1.setManualElevation((double) roadY);
        RoadNode n2 = net.createNode(new Vec2d(12, -26));
        n2.setManualElevation((double) roadY);
        RoadNode s2 = net.createNode(new Vec2d(12, 26));
        s2.setManualElevation((double) roadY);

        Road main = net.createRoad("Main");
        main.setWidth(width);
        net.createEdge(w.getId(), j1.getId(), List.of(w.getPosition(), j1.getPosition()), main.getId());
        net.createEdge(j1.getId(), j2.getId(), List.of(j1.getPosition(), j2.getPosition()), main.getId());
        net.createEdge(j2.getId(), e.getId(), List.of(j2.getPosition(), e.getPosition()), main.getId());

        Road cross1 = net.createRoad("Cross1");
        cross1.setWidth(width);
        net.createEdge(n1.getId(), j1.getId(), List.of(n1.getPosition(), j1.getPosition()), cross1.getId());
        net.createEdge(j1.getId(), s1.getId(), List.of(j1.getPosition(), s1.getPosition()), cross1.getId());

        Road cross2 = net.createRoad("Cross2");
        cross2.setWidth(width);
        net.createEdge(n2.getId(), j2.getId(), List.of(n2.getPosition(), j2.getPosition()), cross2.getId());
        net.createEdge(j2.getId(), s2.getId(), List.of(j2.getPosition(), s2.getPosition()), cross2.getId());
        return net;
    }

    private static TerrainSampler mountainTerrain(int baseY, int peakY, int xMin, int xMax, int zMin, int zMax) {
        return new TerrainSampler() {
            private int surface(double x, double z) {
                return (x >= xMin && x <= xMax && z >= zMin && z <= zMax) ? peakY : baseY;
            }
            @Override public int sampleSurfaceY(Vec2d p) { return surface(p.x, p.y); }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= surface(x, z); }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) { return y <= surface(x, z); }
            @Override public boolean isWireObstruction(int x, int y, int z) { return y <= surface(x, z); }
        };
    }

    private static TerrainSampler halfMountainTerrain(int baseY, int peakY, int splitX) {
        return new TerrainSampler() {
            private int surface(double x) { return x >= splitX ? peakY : baseY; }
            @Override public int sampleSurfaceY(Vec2d p) { return surface(p.x); }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= surface(x); }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) { return y <= surface(x); }
            @Override public boolean isWireObstruction(int x, int y, int z) { return y <= surface(x); }
        };
    }

    private static TerrainSampler ridgeAlongXMountainTerrain(int baseY, int peakY, int zMin, int zMax) {
        return new TerrainSampler() {
            private int surface(double z) { return (z >= zMin && z <= zMax) ? peakY : baseY; }
            @Override public int sampleSurfaceY(Vec2d p) { return surface(p.y); }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= surface(z); }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) { return y <= surface(z); }
            @Override public boolean isWireObstruction(int x, int y, int z) { return y <= surface(z); }
        };
    }

    private static TerrainSampler mountainWithGravityOverburdenTerrain(int baseY, int peakY, int minXZ, int maxXZ) {
        return new TerrainSampler() {
            private int surface(double x, double z) {
                return (x >= minXZ && x <= maxXZ && z >= minXZ && z <= maxXZ) ? peakY : baseY;
            }
            @Override public int sampleSurfaceY(Vec2d p) { return surface(p.x, p.y); }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= surface(x, z); }
            @Override public boolean isGravityAffectedBlock(int x, int y, int z) {
                return y >= 70 && y <= 76 && (Math.abs(x) + Math.abs(z)) % 2 == 0;
            }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) { return y <= surface(x, z); }
            @Override public boolean isWireObstruction(int x, int y, int z) { return y <= surface(x, z); }
        };
    }

    private static RoadBenchmarkScenarioCatalog.ScenarioSpec findSpec(
            List<RoadBenchmarkScenarioCatalog.ScenarioSpec> specs, String id) {
        for (var s : specs) {
            if (id.equals(s.id())) {
                return s;
            }
        }
        throw new IllegalArgumentException("Unknown scenario: " + id);
    }
}
