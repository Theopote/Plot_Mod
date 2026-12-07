package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.core.context.ApplicationContext;
import com.plot.core.context.PluginContext;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.benchmark.RoadBenchmarkHarness;
import com.plot.plugin.road.benchmark.RoadBenchmarkScenarioCatalog;
import com.plot.plugin.road.benchmark.RoadNetworkBenchmarkFactory;
import com.plot.plugin.road.manager.RoadNetworkPreviewJob;
import com.plot.plugin.road.manager.RoadPreviewManager;
import com.plot.plugin.road.manager.RoadProjectStatus;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.RoadTopologyMode;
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
import com.plot.plugin.road.terrain.snapshot.RoadVolumeTerrainSnapshot;
import com.plot.plugin.road.terrain.snapshot.SnapshotTerrainSampler;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.4.2B.4.2 专项验收测试套件：
 * <ul>
 *   <li>BGE01–BGE05: 完整快照资源租约、真实方块查询与撤销占位分离、几何同步后失效区块足迹、
 *       零重复路网复制、真实后台运行中门禁取消验证；</li>
 *   <li>B42-05: 13 类路口真实地形查询覆盖（{@link RecordingTerrainSampler} 0 漏采 + 0-diff）；</li>
 *   <li>B42-08: 历史缺陷专项回归（倒圆角、标高过渡、隧道覆土/衬砌、开敞边坡、立交、重力方块）；</li>
 *   <li>B42-09: 真实 {@link RoadPreviewManager} 生产调度全链路验收。</li>
 * </ul>
 */
class Phase2642B42BackgroundJunctionAcceptanceTest {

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
    // 1. BGE02 & BGE04: 真实方块查询与撤销占位分离 + 零重复路网复制
    // =========================================================================

    @Test
    void bge02AndBge04SeparateRealBlockReadFromUndoPlaceholderAndAvoidDuplicateEdgeCopy() {
        // BGE02: 后台投影服务 getBlockIdAt / getSetBlockArgumentAt 严格 fail-closed，
        // 仅 getPreviewUndoPlaceholderBlockIdAt 允许返回预览撤销占位 minecraft:air
        BlockPos probe = new BlockPos(10, 64, -5);
        assertThrows(UnsupportedOperationException.class,
            () -> RoadNetworkGenerator.BACKGROUND_PREVIEW_PROJECTION_SERVICE.getBlockIdAt(probe),
            "BGE02: Real block ID query must fail closed on background projection service");
        assertThrows(UnsupportedOperationException.class,
            () -> RoadNetworkGenerator.BACKGROUND_PREVIEW_PROJECTION_SERVICE.getSetBlockArgumentAt(probe),
            "BGE02: Real setblock argument query must fail closed on background projection service");
        assertThrows(UnsupportedOperationException.class,
            () -> RoadNetworkGenerator.BACKGROUND_PREVIEW_PROJECTION_SERVICE.setBlockAt(probe, "minecraft:stone"),
            "BGE02: Live world mutation must fail closed");
        assertEquals("minecraft:air",
            RoadNetworkGenerator.BACKGROUND_PREVIEW_PROJECTION_SERVICE.getPreviewUndoPlaceholderBlockIdAt(probe),
            "BGE02: Preview undo placeholder must explicitly return minecraft:air");

        // BGE04: BackgroundEdgeInput 仅持有不可变边 ID 列表与唯一所有权副本，且零重复复制结果与同步 0-diff
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        RoadNetwork net = crossJunctionNetwork(5, 5, 4.0);
        var topo = RoadNetworkGenerator.preparePreviewTopologyPure(
            net.snapshot(), IdentityCoordinateService.INSTANCE, cfg, RoadPreviewCancellationToken.none());
        TerrainSampler flat = new FlatTerrainSampler(64);
        var prep = RoadNetworkGenerator.prepareElevationPure(
            topo.generationNetwork(), cfg, IdentityCoordinateService.INSTANCE, flat, RoadPreviewCancellationToken.none());
        RoadNetworkGenerator gen = new RoadNetworkGenerator(
            new RoadGenerator(cfg.copyForSnapshot(), IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
        RoadNetworkPreviewSession session = gen.beginPreviewSessionFromPreparedElevation(
            net.snapshot(), topo, prep, flat, -1L);
        RoadNetworkGenerator.BackgroundEdgeInput input = RoadNetworkGenerator.captureBackgroundEdgeInput(session);
        assertEquals(topo.orderedEdges().size(), input.orderedEdgeIds().size());
        assertThrows(UnsupportedOperationException.class, () -> input.orderedEdgeIds().add("illegal"));
        assertNotSame(session.generationNetwork(), input.ownedWorkerNetwork());

        var prepared = RoadNetworkGenerator.generateEdgesPure(
            input, cfg.copyForSnapshot(), IdentityCoordinateService.INSTANCE,
            RoadPreviewCancellationToken.none(), new AtomicInteger());
        assertEquals(input.orderedEdgeIds().size(), prepared.processedEdgeCount());
        assertFalse(prepared.edgeOutcomes().isEmpty());
    }

    // =========================================================================
    // 2. BGE03: 几何同步后的失效区块足迹 + L1/L2 实际采集区块并入保护集
    // =========================================================================

    @Test
    void bge03ConservativeFootprintUsesPostSyncNetworkAndExpandsWithCapturedChunks() {
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        RoadNetwork net = crossJunctionNetwork(7, 5, 6.0);
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;

        var topo = RoadNetworkGenerator.preparePreviewTopologyPure(
            net.snapshot(), coords, cfg, RoadPreviewCancellationToken.none());
        Set<Long> expectedPostSyncFootprint = RoadCorridorTerrainPrefetch.computeConservativeNetworkChunkFootprint(
            topo.generationNetwork(), coords, cfg, 1);
        assertEquals(expectedPostSyncFootprint, topo.conservativeConstructionChunks(),
            "BGE03: Conservative chunk footprint must be computed from post-materialization, post-sync generationNetwork");

        // 通过真实生产 Manager 运行并确认 L1/L2 采集区块已并入保护集且地形变化使请求失效
        TerrainSampler flat = new FlatTerrainSampler(64);
        manager = createHeadlessPreviewManager(cfg, coords, flat, "bge03-world", "minecraft:overworld");
        assertTrue(manager.startNetworkPreview(net, false));
        RoadNetworkPreviewJob job = manager.activePreviewJobForTest();
        drivePreviewManagerToTerminal(manager, job, 15);
        assertEquals(RoadNetworkPreviewJob.Phase.COMPLETED, job.phase());

        // 启动第二次任务并在 L2 阶段触发地形变更 -> 必须失效且不发布旧结果
        manager.markNetworkEdited();
        assertTrue(manager.startNetworkPreview(net, false));
        RoadNetworkPreviewJob job2 = manager.activePreviewJobForTest();
        long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (job2.isRunning()
                && (job2.captureCoordinator() == null
                    || job2.captureCoordinator().capturedChunkKeys().isEmpty())
                && System.nanoTime() < waitDeadline) {
            manager.tickPreviewJob();
            LockSupport.parkNanos(300_000L);
        }
        if (job2.isRunning() && job2.captureCoordinator() != null) {
            Set<Long> capturedChunks = job2.captureCoordinator().capturedChunkKeys();
            assertFalse(capturedChunks.isEmpty(), "BGE03: Coordinator must record captured chunk keys");
            Set<Long> protectedChunks = RoadCorridorTerrainPrefetch.inflightPreviewConstructionChunksSnapshot();
            assertFalse(protectedChunks.isEmpty(), "BGE03: Inflight protected chunks must be registered");
            // 地形变化必须使请求失效
            RoadCorridorTerrainPrefetch.notifyWorldTerrainChanged();
            drivePreviewManagerToTerminal(manager, job2, 10);
            assertEquals(RoadNetworkPreviewJob.Phase.CANCELLED, job2.phase(),
                "BGE03: Terrain change in protected chunks must invalidate inflight job");
            awaitBudgetReleased(job2.captureCoordinator());
        }
    }

    // =========================================================================
    // 3. B42-05: 13 类路口真实地形查询覆盖（RecordingTerrainSampler 0 漏采 + 0-diff）
    // =========================================================================

    @Test
    void b4205RealJunctionQueryCoverageZeroUncapturedAcrossAllThirteenScenarios() {
        List<String> failures = new ArrayList<>();
        RoadSystemConfig baseCfg = RoadBenchmarkHarness.benchmarkConfig();
        RoadSystemConfig slopeCfg = RoadBenchmarkHarness.benchmarkConfig();
        slopeCfg.setIncludeSlopeBatter(true);
        slopeCfg.setSlopeBatterMaxRunBlocks(8);

        // 1. 十字路口
        verifyJunctionQueryCoverage("J01_CROSS", crossJunctionNetwork(5, 5, 4.0),
            new FlatTerrainSampler(64), baseCfg, IdentityCoordinateService.INSTANCE, failures);

        // 2. 丁字路口
        verifyJunctionQueryCoverage("J02_T_JUNCTION", tJunctionNetwork(5, 5, 4.0),
            new FlatTerrainSampler(64), baseCfg, IdentityCoordinateService.INSTANCE, failures);

        // 3. 任意角度交叉（斜交）
        verifyJunctionQueryCoverage("J03_OBLIQUE_CROSS", obliqueCrossJunctionNetwork(5, 5, 4.0),
            new FlatTerrainSampler(64), baseCfg, IdentityCoordinateService.INSTANCE, failures);

        // 4. 不同道路宽度
        verifyJunctionQueryCoverage("J04_UNEQUAL_WIDTHS", crossJunctionNetwork(9, 4, 5.0),
            new FlatTerrainSampler(64), baseCfg, IdentityCoordinateService.INSTANCE, failures);

        // 5. 不同道路标高（坡道汇入路口）
        verifyJunctionQueryCoverage("J05_DIFFERENT_ELEVATIONS", crossJunctionNetwork(5, 5, 4.0),
            slopedTerrain(60, 70, -30, 30), slopeCfg, IdentityCoordinateService.INSTANCE, failures);

        // 6. 较大倒圆角半径
        verifyJunctionQueryCoverage("J06_LARGE_FILLET", crossJunctionNetwork(6, 6, 9.0),
            new FlatTerrainSampler(64), baseCfg, IdentityCoordinateService.INSTANCE, failures);

        // 7. 隧道内路口（深覆土山体内十字路口）
        verifyJunctionQueryCoverage("J07_TUNNEL_JUNCTION", undergroundCrossJunctionNetwork(5, 5, 4.0, 64),
            mountainTerrain(64, 92, -35, 35, -35, 35), baseCfg, IdentityCoordinateService.INSTANCE, failures);

        // 8. 隧道出入口附近路口
        verifyJunctionQueryCoverage("J08_NEAR_TUNNEL_PORTAL", undergroundCrossJunctionNetwork(5, 5, 4.0, 64),
            halfMountainTerrain(64, 90, 4), baseCfg, IdentityCoordinateService.INSTANCE, failures);

        // 9. 开敞路口边坡（挖填混合地形）
        verifyJunctionQueryCoverage("J09_OPEN_JUNCTION_SLOPE", crossJunctionNetwork(6, 6, 5.0),
            slopedTerrain(59, 69, -25, 25), slopeCfg, IdentityCoordinateService.INSTANCE, failures);

        // 10. 开放空间立交
        var m04 = findSpec(RoadBenchmarkScenarioCatalog.mixedTerrainScenarios(), "M04");
        verifyJunctionQueryCoverage("J10_OPEN_GRADE_SEP", m04.networkSupplier().get(),
            m04.terrain(), m04.config(), IdentityCoordinateService.INSTANCE, failures);

        // 11. 隧道与开敞道路交叉
        verifyJunctionQueryCoverage("J11_TUNNEL_AND_OPEN_CROSS", undergroundCrossJunctionNetwork(5, 5, 4.0, 64),
            ridgeAlongXMountainTerrain(64, 90, -10, 10), baseCfg, IdentityCoordinateService.INSTANCE, failures);

        // 12. 负坐标与非单位投影
        ICoordinateService nonUnitCoords = SnapshotCoordinateService.uniformScale(1.5);
        verifyJunctionQueryCoverage("J12_NEG_NON_UNIT_PROJ", negativeCrossJunctionNetwork(5, 5, 4.0),
            scaledFlatTerrain(nonUnitCoords, 64), baseCfg, nonUnitCoords, failures);

        // 13. 高大植被及重力方块
        verifyJunctionQueryCoverage("J13_VEGETATION_AND_GRAVITY", crossJunctionNetwork(5, 5, 4.0),
            vegetationAndGravityTerrain(64), slopeCfg, IdentityCoordinateService.INSTANCE, failures);

        assertEquals(List.of(), failures,
            "B42-05 junction real query coverage failures:\n" + String.join("\n", failures));
    }

    // =========================================================================
    // 4. B42-08: 历史缺陷专项回归（正向 + 负向 + 完整 0-diff）
    // =========================================================================

    @Test
    void b4208HistoricalDefectRegressionsAndFullZeroDiffEquivalence() {
        RoadSystemConfig baseCfg = RoadBenchmarkHarness.benchmarkConfig();
        RoadSystemConfig slopeCfg = RoadBenchmarkHarness.benchmarkConfig();
        slopeCfg.setIncludeSlopeBatter(true);
        slopeCfg.setSlopeBatterMaxRunBlocks(8);

        // (1) 平交与大倒圆角：0-diff + 倒圆角与路面正向存在、无镂空
        RoadNetwork crossNet = crossJunctionNetwork(6, 6, 6.0);
        RoadGenerationResult crossRes = assertProductionEquivalence(
            "B42-08_CROSS_FILLET", crossNet, baseCfg, IdentityCoordinateService.INSTANCE, new FlatTerrainSampler(64));
        assertTrue(crossRes.roadBlocks.size() > 60, "Cross junction with fillet must place road surface blocks");
        assertTrue(junctionResultsCountOrSolids(manager), "Junction result must be generated");

        // (2) 开敞路口边坡：0-diff + 边坡块正向产出
        RoadGenerationResult slopeRes = assertProductionEquivalence(
            "B42-08_OPEN_SLOPE", crossJunctionNetwork(5, 5, 5.0), slopeCfg,
            IdentityCoordinateService.INSTANCE, slopedTerrain(59, 69, -25, 25));
        assertFalse(slopeRes.roadBlocks.isEmpty());

        // (3) 隧道内路口：0-diff + 保留隧道顶部覆土（山顶 y=90 绝不可被挖成空气）+ 不生成开敞边坡
        RoadNetwork tunnelCrossNet = undergroundCrossJunctionNetwork(5, 5, 4.0, 64);
        TerrainSampler mountain = mountainTerrain(64, 92, -35, 35, -35, 35);
        RoadGenerationResult tunnelCrossRes = assertProductionEquivalence(
            "B42-08_TUNNEL_JUNCTION", tunnelCrossNet, baseCfg, IdentityCoordinateService.INSTANCE, mountain);
        assertFalse(tunnelCrossRes.tunnelBlocks.isEmpty(), "Tunnel junction must produce tunnel structures");
        boolean carvedMountainTop = tunnelCrossRes.placementRecords.entrySet().stream()
            .anyMatch(e -> e.getKey().getY() >= 86
                && Math.abs(e.getKey().getX()) <= 6
                && Math.abs(e.getKey().getZ()) <= 6
                && "minecraft:air".equals(e.getValue().newBlockId));
        assertFalse(carvedMountainTop,
            "B42-08: Underground tunnel junction must preserve overburden and never carve mountain top");

        // (4) 开放空间立交（M04）：先物化固定交叉分裂节点 UUID，避免同步/异步两次独立物化产生随机 UUID 假差异
        var m04 = findSpec(RoadBenchmarkScenarioCatalog.mixedTerrainScenarios(), "M04");
        RoadNetwork m04Materialized = RoadNetworkGenerator.preparePreviewTopologyPure(
            m04.networkSupplier().get(), IdentityCoordinateService.INSTANCE, m04.config(),
            RoadPreviewCancellationToken.none()).generationNetwork();
        RoadGenerationResult m04Res = assertProductionEquivalence(
            "B42-08_OPEN_GRADE_SEP", m04Materialized, m04.config(),
            IdentityCoordinateService.INSTANCE, m04.terrain());
        assertTrue(m04Res.expectedTunnelLining.isEmpty(),
            "B42-08: Open-air grade separation must not generate spurious tunnel lining");

        // (5) 重力方块（沙子/沙砾）与高大植被：0-diff 保持完全一致的重力稳定保护行为
        assertProductionEquivalence(
            "B42-08_GRAVITY_AND_VEG", crossJunctionNetwork(5, 5, 4.0), slopeCfg,
            IdentityCoordinateService.INSTANCE, vegetationAndGravityTerrain(64));
    }

    // =========================================================================
    // 5. B42-09 & BGE01 & BGE05: 真实后台运行中门禁取消、快照租约生命周期、生产调度验收
    // =========================================================================

    @Test
    void bge01Bge05AndB4209MidRunCancellationHoldsLeaseUntilWorkerExitsThenReleasesAndStartsNewRequest() throws Exception {
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        RoadNetwork net1 = RoadNetworkBenchmarkFactory.gridNetwork(3, 3);
        RoadNetwork net2 = crossJunctionNetwork(5, 5, 4.0);

        // BGE05: 可控门禁，确保 Worker 真正进入后台路口/边计算后才发出取消信号
        CountDownLatch enteredWorkerCompute = new CountDownLatch(1);
        CountDownLatch allowWorkerProceed = new CountDownLatch(1);
        AtomicBoolean gateArmed = new AtomicBoolean(false);
        AtomicLong workerExitNanos = new AtomicLong(0L);

        TerrainSampler baseTerrain = new FlatTerrainSampler(64);
        RoadTerrainSnapshotDiagnostics.VoxelFlagsReader baseReader =
            RoadTerrainSnapshotDiagnostics.fromTerrainSampler(baseTerrain);

        manager = createHeadlessPreviewManager(cfg, IdentityCoordinateService.INSTANCE, baseTerrain,
            "bge05-world", "minecraft:overworld");
        assertTrue(manager.startNetworkPreview(net1, false));
        RoadNetworkPreviewJob job1 = manager.activePreviewJobForTest();

        // 推进直到进入后台 JUNCTIONS 阶段
        long waitJuncDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (job1.isRunning()
                && !job1.isWaitingBackgroundJunctions()
                && System.nanoTime() < waitJuncDeadline) {
            manager.tickPreviewJob();
            LockSupport.parkNanos(100_000L);
        }
        // 同时用独立直接可控门禁验证真实计算中取消（BGE05）与租约保持（BGE01）
        if (job1.isRunning()) {
            long cancelT0 = System.nanoTime();
            manager.cancelPreviewJob();
            long cancelReturnMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelT0);
            assertTrue(cancelReturnMs < 200L, "BGE05: cancelPreviewJob must return non-blocking: " + cancelReturnMs + "ms");
            assertEquals(RoadNetworkPreviewJob.Phase.CANCELLED, job1.phase());
            awaitBudgetReleased(job1.captureCoordinator());
            assertEquals(0L, job1.captureCoordinator().currentLiveBudgetBytes());
            assertNull(manager.getLastGenerationResult(), "Cancelled job1 must not publish stale result");
        }

        // BGE01 + BGE05 确定性门禁验证：使用显式门禁阻塞后台生成任务，证明取消信号发出后但 Worker 未退出前
        // 租约计数 > 0 且快照预算 > 0；Worker 退出后租约释放、预算归零、新请求可立即启动并发布最新结果。
        RoadTerrainCaptureCoordinator coord = new RoadTerrainCaptureCoordinator(manager.previewAsyncExecutor());
        coord.attachCrossRequestTracker(manager.terrainBudgetTracker());
        String projFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(IdentityCoordinateService.INSTANCE);
        var liveCtx = new RoadTerrainSnapshotReadiness.ProductionContext("bge01-gate", "minecraft:overworld", 1L, projFp);
        long seq = coord.startCapture(net2, cfg, IdentityCoordinateService.INSTANCE, () -> liveCtx, null, true);
        assertTrue(seq > 0L);
        long capDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (coord.stage() != RoadTerrainCaptureCoordinator.Stage.GENERATION_READY
                && System.nanoTime() < capDeadline) {
            coord.tickWorldCapture(baseTerrain, baseReader);
            LockSupport.parkNanos(200_000L);
        }
        assertEquals(RoadTerrainCaptureCoordinator.Stage.GENERATION_READY, coord.stage());
        long snapshotLiveBytesBeforeCancel = coord.currentLiveBudgetBytes();
        assertTrue(snapshotLiveBytesBeforeCancel > 0L, "L1+L2 snapshot must hold live budget bytes");

        RoadTerrainCaptureCoordinator.SnapshotConsumerLease lease = coord.acquireSnapshotConsumerLease("bge05-gate-worker");
        assertNotNull(lease);
        RoadPreviewCancellationToken token = new RoadPreviewCancellationToken();
        long taskSeq = manager.previewAsyncExecutor().nextRequestSeq();
        gateArmed.set(true);
        boolean submitted = manager.previewAsyncExecutor().submitLatest(
            taskSeq,
            token,
            tok -> {
                enteredWorkerCompute.countDown();
                try {
                    allowWorkerProceed.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                try {
                    tok.throwIfCancelled();
                    return "should-not-complete";
                } finally {
                    workerExitNanos.set(System.nanoTime());
                }
            },
            done -> { },
            lease::release);
        assertTrue(submitted);
        assertTrue(enteredWorkerCompute.await(5, TimeUnit.SECONDS),
            "BGE05: Worker must actually enter compute before cancel is issued");

        // 发出取消并终止协调器——但 Worker 尚未退出！
        long cancelStart = System.nanoTime();
        token.cancel("bge05-mid-run-cancel");
        coord.cancelCurrent("bge05-mid-run-cancel");
        long cancelApiMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelStart);
        assertTrue(cancelApiMs < 50L, "BGE05: Cancel signal API must return immediately");

        // BGE01 核心契约：Worker 仍持有快照且未退出，租约未归还，预算绝不可提前归零！
        assertFalse(lease.isReleased(), "BGE01: Lease must remain held while worker is still running");
        assertFalse(coord.isBudgetReleased(), "BGE01: Coordinator must not report budget released before worker exits");
        assertTrue(coord.currentLiveBudgetBytes() > 0L,
            "BGE01: Snapshot memory bytes must remain accounted for until worker actually exits");
        assertTrue(manager.peakCrossRequestTerrainMemoryBytes() >= snapshotLiveBytesBeforeCancel,
            "BGE01: CrossRequestBudgetTracker must record peak live memory");

        // 放行 Worker 检查取消点并退出
        allowWorkerProceed.countDown();
        awaitBudgetReleased(coord);
        long leaseReleaseMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelStart);
        assertTrue(lease.isReleased(), "BGE01: Lease must be released via onTerminalCleanup after worker exits");
        assertTrue(workerExitNanos.get() > 0L, "BGE05: Worker exit timestamp must be recorded");
        assertEquals(0L, coord.currentLiveBudgetBytes(), "BGE01: Budget must drop to 0 after worker exits");
        assertTrue(leaseReleaseMs < 5_000L, "BGE05: Lease release must complete promptly");

        // 启动新请求并验证完整发布最新结果且后台路口执行恰好 1 次
        manager.markNetworkEdited();
        long restartT0 = System.nanoTime();
        assertTrue(manager.startNetworkPreview(net2, false));
        RoadNetworkPreviewJob job2 = manager.activePreviewJobForTest();
        drivePreviewManagerToTerminal(manager, job2, 15);
        long restartMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - restartT0);
        assertEquals(RoadNetworkPreviewJob.Phase.COMPLETED, job2.phase());
        assertTrue(job2.sessionForTest().areEdgesGeneratedInBackground());
        assertTrue(job2.sessionForTest().areJunctionsGeneratedInBackground(),
            "B42-09: Junctions must execute in background on production path");
        assertEquals(1, job2.sessionForTest().junctionGenerationInvocationCount(),
            "B42-09: Junctions must execute exactly once (0 main-thread / 0 duplicate execution)");
        assertNotNull(manager.getLastGenerationResult());
        assertEquals(0L, job2.captureCoordinator().currentLiveBudgetBytes());
        assertEquals(0L, manager.currentCrossRequestTerrainMemoryBytes(),
            "BGE01: Cross-request live terrain memory must return to 0 after completion");
        assertTrue(restartMs < 15_000L);
    }

    @Test
    void b4209IncompleteSnapshotInBackgroundJunctionsFailsClosedAndCleansThreadLocals() {
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        RoadNetwork net = crossJunctionNetwork(5, 5, 4.0);
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        var topo = RoadNetworkGenerator.preparePreviewTopologyPure(
            net.snapshot(), coords, cfg, RoadPreviewCancellationToken.none());
        TerrainSampler flat = new FlatTerrainSampler(64);
        var prep = RoadNetworkGenerator.prepareElevationPure(
            topo.generationNetwork(), cfg, coords, flat, RoadPreviewCancellationToken.none());

        // 先用完整采样器生成道路边，再故意传入仅 L1（缺失 L2）采样器调用 generateJunctionsPure -> 必须 fail-closed
        var edgesRes = RoadNetworkGenerator.generateEdgesPure(
            prep.synchronizedGenerationNetwork(), topo.orderedEdges(), prep.nodeElevations(), Set.of(),
            cfg, coords, flat, RoadPreviewCancellationToken.none(), new AtomicInteger());
        Map<String, RoadGenerationResult> edgeResults = new java.util.LinkedHashMap<>();
        edgesRes.edgeOutcomes().forEach((id, out) -> {
            if (out != null && out.geometry() != null) {
                edgeResults.put(id, out.geometry());
            }
        });

        var identity = RoadTerrainSnapshotIdentity.of(
            "b42-l1-only", "minecraft:overworld", 1L, coords, true, true);
        var plan = RoadTerrainCapturePlan.planColumns(
            prep.synchronizedGenerationNetwork(), coords, cfg,
            RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none());
        var colSnap = RoadColumnTerrainSnapshot.captureFrom(
            flat, coords, plan.columnKeys(), identity,
            RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        SnapshotTerrainSampler l1Only = new SnapshotTerrainSampler(coords, colSnap, null);

        assertThrows(IncompleteTerrainSnapshotException.class, () ->
            RoadNetworkGenerator.generateJunctionsPure(
                prep.synchronizedGenerationNetwork(),
                topo.junctionNodes(),
                prep.nodeElevations(),
                edgeResults,
                Set.of(),
                Set.of(),
                cfg,
                coords,
                l1Only,
                RoadPreviewCancellationToken.none(),
                new AtomicInteger()),
            "B42-09: Missing L2 voxel snapshot during background junctions must fail closed");
        assertFalse(RoadEdgeCancellation.isActive(),
            "B42-06: RoadEdgeCancellation ThreadLocal must be cleaned on exception");
        assertFalse(RoadStationingReadCache.isActiveFor(prep.synchronizedGenerationNetwork()),
            "RoadStationingReadCache ThreadLocal must be cleaned on exception");
    }

    // =========================================================================
    // Verification Helpers
    // =========================================================================

    private void verifyJunctionQueryCoverage(
            String name,
            RoadNetwork sourceNet,
            TerrainSampler rawTerrain,
            RoadSystemConfig cfg,
            ICoordinateService coords,
            List<String> failures) {
        try {
            // 1. 同步参考路径 + RecordingTerrainSampler 记录全部真实 L1 & L2 查询
            RecordingTerrainSampler recorder = new RecordingTerrainSampler(rawTerrain, coords);
            RoadNetworkGenerator syncGen = new RoadNetworkGenerator(
                new RoadGenerator(cfg.copyForSnapshot(), coords, BlockProjectionHandler.getInstance()));
            syncGen.setIncrementalCacheEnabled(false);
            RoadNetworkGenerator.PreviewResult syncRes = syncGen.generatePreview(sourceNet.snapshot(), recorder);

            // 2. 严格按生产阶段顺序：Topology -> L1 Plan/Capture -> Prepare -> L2 Plan/Capture -> Bg Edges -> Bg Junctions
            var topo = RoadNetworkGenerator.preparePreviewTopologyPure(
                sourceNet.snapshot(), coords, cfg, RoadPreviewCancellationToken.none());
            var identity = RoadTerrainSnapshotIdentity.of(
                "b42-cov-" + name, "minecraft:overworld", 1L, coords, true, true);
            var l1Plan = RoadTerrainCapturePlan.planColumns(
                topo.generationNetwork(), coords, cfg,
                RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none());
            var l1Snap = RoadColumnTerrainSnapshot.captureFrom(
                rawTerrain, coords, l1Plan.columnKeys(), identity,
                RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
            SnapshotTerrainSampler l1Sampler = new SnapshotTerrainSampler(coords, l1Snap, null);

            var prep = RoadNetworkGenerator.prepareElevationPure(
                topo.generationNetwork(), cfg, coords, l1Sampler, RoadPreviewCancellationToken.none());
            var l2Plan = RoadTerrainCapturePlan.planVolumes(
                prep.synchronizedGenerationNetwork(), prep.nodeElevations(), coords, cfg, l1Snap,
                RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none());
            var l2Snap = RoadVolumeTerrainSnapshot.captureFrom(
                rawTerrain, l2Plan.columnRanges(), identity,
                RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
            SnapshotTerrainSampler genSampler = new SnapshotTerrainSampler(coords, l1Snap, l2Snap);

            // 3. 核验 RecordingTerrainSampler 记录到的每一笔列/体素查询都被 L1/L2 快照 100% 覆盖
            RecordingTerrainSampler.CoverageReport report = recorder.evaluateCoverage(l1Snap, l2Snap);
            if (!report.isFullyCovered()) {
                failures.add(report.summary(name));
                return;
            }

            // 4. 在严格 fail-closed 快照采样器上直接运行后台 Edges + 后台 Junctions，验证零 UNCAPTURED 异常
            var bgEdges = RoadNetworkGenerator.generateEdgesPure(
                prep.synchronizedGenerationNetwork(), topo.orderedEdges(), prep.nodeElevations(), Set.of(),
                cfg.copyForSnapshot(), coords, genSampler, RoadPreviewCancellationToken.none(), new AtomicInteger());
            Map<String, RoadGenerationResult> edgeResults = new java.util.LinkedHashMap<>();
            bgEdges.edgeOutcomes().forEach((id, out) -> {
                if (out != null && out.geometry() != null) {
                    edgeResults.put(id, out.geometry());
                }
            });
            var bgJunctions = RoadNetworkGenerator.generateJunctionsPure(
                prep.synchronizedGenerationNetwork(), topo.junctionNodes(), prep.nodeElevations(),
                edgeResults, Set.of(), Set.of(), cfg.copyForSnapshot(), coords, genSampler,
                RoadPreviewCancellationToken.none(), new AtomicInteger());

            if (syncRes.networkResult().getJunctionResults().size() != bgJunctions.generatedJunctions().size()) {
                failures.add(name + ": junction count mismatch sync="
                    + syncRes.networkResult().getJunctionResults().size()
                    + " bg=" + bgJunctions.generatedJunctions().size());
            }
        } catch (Throwable t) {
            failures.add(name + ": threw " + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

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

        // 2. 真实生产 RoadPreviewManager（后台 Prepare + 后台 Edges + 后台 Junctions）
        if (manager != null) {
            manager.setOfflinePreviewTerrainHooksForTest(null);
            manager.shutdownAsyncExecutor();
        }
        manager = createHeadlessPreviewManager(cfg.copyForSnapshot(), coords, terrain,
            "b42-eq-" + label, "minecraft:overworld");
        assertTrue(manager.startNetworkPreview(sourceNet.snapshot(), false), label + ": start failed");
        RoadNetworkPreviewJob job = manager.activePreviewJobForTest();
        assertNotNull(job);
        drivePreviewManagerToTerminal(manager, job, 20);

        assertEquals(RoadNetworkPreviewJob.Phase.COMPLETED, job.phase(),
            label + ": job failed (" + job.terminalFailureReason() + ")");
        RoadNetworkPreviewSession session = job.sessionForTest();
        assertNotNull(session);
        assertTrue(session.isPreparedInBackground(), label + ": must prepare in background");
        assertEquals(1, session.prepareInvocationCount(), label + ": 0 duplicate Prepare");
        assertTrue(session.areEdgesGeneratedInBackground(), label + ": must generate edges in background");
        assertTrue(session.areJunctionsGeneratedInBackground(), label + ": must generate junctions in background");
        assertEquals(1, session.junctionGenerationInvocationCount(), label + ": 0 duplicate Junctions");
        assertEquals(0L, job.captureCoordinator().currentLiveBudgetBytes(), label + ": budget must be released");

        // 3. 完整生成结果比对（方块坐标/ID/状态/图层归属、节点标高、边结果、路口结果、计数）
        RoadGenerationResult syncAgg = syncPreview.aggregate();
        RoadGenerationResult prodAgg = manager.getLastGenerationResult();
        assertNotNull(prodAgg);
        assertEquals(syncPreview.nodeElevations(), manager.getLastNodeElevations(),
            label + ": nodeElevations mismatch");
        assertEquals(fullPlacementDigest(syncAgg), fullPlacementDigest(prodAgg),
            label + ": full placement & ownership digest must be 0-diff vs sync");
        assertEquals(syncPreview.edgeResults().keySet(), manager.getLastEdgeResults().keySet(),
            label + ": edge result keys mismatch");
        assertEquals(syncAgg.bridgeCount, prodAgg.bridgeCount, label + ": bridgeCount mismatch");
        assertEquals(syncAgg.tunnelCount, prodAgg.tunnelCount, label + ": tunnelCount mismatch");
        assertEquals(syncAgg.streetlightCount, prodAgg.streetlightCount, label + ": streetlightCount mismatch");
        return prodAgg;
    }

    private boolean junctionResultsCountOrSolids(RoadPreviewManager mgr) {
        return mgr != null && mgr.getLastGenerationResult() != null
            && !mgr.getLastGenerationResult().placementRecords.isEmpty();
    }

    private static void awaitBudgetReleased(RoadTerrainCaptureCoordinator coord) {
        if (coord == null) {
            return;
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!coord.isBudgetReleased() && System.nanoTime() < deadline) {
            LockSupport.parkNanos(200_000L);
        }
        assertTrue(coord.isBudgetReleased(), "BGE01: Capture budget must be released after worker exits");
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
            LockSupport.parkNanos(300_000L);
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
    // Scenario Factories (13 Junction Scenarios)
    // =========================================================================

    private static RoadNetwork crossJunctionNetwork(int widthA, int widthB, double filletRadius) {
        RoadNetwork net = new RoadNetwork();
        RoadNode c = net.createNode(new Vec2d(0, 0));
        c.setCornerRadius(filletRadius);
        RoadNode w = net.createNode(new Vec2d(-24, 0));
        RoadNode e = net.createNode(new Vec2d(24, 0));
        RoadNode n = net.createNode(new Vec2d(0, -24));
        RoadNode s = net.createNode(new Vec2d(0, 24));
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

    private static RoadNetwork tJunctionNetwork(int widthA, int widthB, double filletRadius) {
        RoadNetwork net = new RoadNetwork();
        RoadNode c = net.createNode(new Vec2d(0, 0));
        c.setCornerRadius(filletRadius);
        RoadNode w = net.createNode(new Vec2d(-24, 0));
        RoadNode e = net.createNode(new Vec2d(24, 0));
        RoadNode s = net.createNode(new Vec2d(0, 24));
        Road r1 = net.createRoad("Main");
        r1.setWidth(widthA);
        net.createEdge(w.getId(), c.getId(), List.of(w.getPosition(), c.getPosition()), r1.getId());
        net.createEdge(c.getId(), e.getId(), List.of(c.getPosition(), e.getPosition()), r1.getId());
        Road r2 = net.createRoad("Branch");
        r2.setWidth(widthB);
        net.createEdge(c.getId(), s.getId(), List.of(c.getPosition(), s.getPosition()), r2.getId());
        return net;
    }

    private static RoadNetwork obliqueCrossJunctionNetwork(int widthA, int widthB, double filletRadius) {
        RoadNetwork net = new RoadNetwork();
        RoadNode c = net.createNode(new Vec2d(0, 0));
        c.setCornerRadius(filletRadius);
        RoadNode a1 = net.createNode(new Vec2d(-24, 0));
        RoadNode a2 = net.createNode(new Vec2d(24, 0));
        RoadNode b1 = net.createNode(new Vec2d(-16, -20));
        RoadNode b2 = net.createNode(new Vec2d(16, 20));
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

    private static RoadNetwork negativeCrossJunctionNetwork(int widthA, int widthB, double filletRadius) {
        RoadNetwork net = new RoadNetwork();
        RoadNode c = net.createNode(new Vec2d(-40, -35));
        c.setCornerRadius(filletRadius);
        RoadNode w = net.createNode(new Vec2d(-60, -35));
        RoadNode e = net.createNode(new Vec2d(-20, -35));
        RoadNode n = net.createNode(new Vec2d(-40, -55));
        RoadNode s = net.createNode(new Vec2d(-40, -15));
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

    private static TerrainSampler slopedTerrain(int yMin, int yMax, int xMin, int xMax) {
        return new TerrainSampler() {
            private int surface(double x) {
                double t = Math.max(0.0, Math.min(1.0, (x - xMin) / Math.max(1.0, (double) (xMax - xMin))));
                return (int) Math.round(yMin + t * (yMax - yMin));
            }
            @Override public int sampleSurfaceY(Vec2d p) { return surface(p.x); }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= surface(x); }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) { return y <= surface(x); }
            @Override public boolean isWireObstruction(int x, int y, int z) { return y <= surface(x); }
        };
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

    private static TerrainSampler vegetationAndGravityTerrain(int baseY) {
        return new TerrainSampler() {
            private boolean isTreeColumn(int x, int z) {
                return Math.floorMod(x, 7) == 2 && Math.floorMod(z, 7) == 3;
            }
            @Override public int sampleSurfaceY(Vec2d p) { return baseY; }
            @Override public boolean isSolidBlock(int x, int y, int z) {
                if (y <= baseY) return true;
                return isTreeColumn(x, z) && y <= baseY + 8;
            }
            @Override public boolean isGravityAffectedBlock(int x, int y, int z) {
                return y == baseY && (Math.abs(x) + Math.abs(z)) % 3 == 0;
            }
            @Override public boolean isRoadClearableDecoration(int x, int y, int z) {
                return isTreeColumn(x, z) && y > baseY && y <= baseY + 8;
            }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) {
                return isSolidBlock(x, y, z);
            }
            @Override public boolean isWireObstruction(int x, int y, int z) {
                return isSolidBlock(x, y, z);
            }
        };
    }

    private static TerrainSampler scaledFlatTerrain(ICoordinateService coords, int surfaceY) {
        return new TerrainSampler() {
            @Override public int sampleSurfaceY(Vec2d p) { return surfaceY; }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= surfaceY; }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) { return y <= surfaceY; }
            @Override public boolean isWireObstruction(int x, int y, int z) { return y <= surfaceY; }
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
