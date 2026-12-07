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
import com.plot.plugin.road.async.CapturedWorldBlockSnapshot;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.benchmark.RoadBenchmarkHarness;
import com.plot.plugin.road.benchmark.RoadBenchmarkScenarioCatalog;
import com.plot.plugin.road.benchmark.RoadNetworkBenchmarkFactory;
import com.plot.plugin.road.manager.RoadNetworkPreviewJob;
import com.plot.plugin.road.manager.RoadPreviewManager;
import com.plot.plugin.road.manager.RoadProjectStatus;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.plugin.road.terrain.snapshot.RoadColumnTerrainSnapshot;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCapturePlan;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotDiagnostics;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotIdentity;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotReadiness.ProductionContext;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.4.3 综合验收测试：
 * <ul>
 *   <li>P643-02 (BCG04): 后台 CapturePlan 预计算唯一去重依赖区块集合（含负坐标与非单位投影）；</li>
 *   <li>P643-03 (BCG02): 预览聚合快照消除无意义路口 BlockId 采集 + 密集复杂路灯 0-diff；</li>
 *   <li>P643-04 (BCG01): 纯内存终态校验安全并入后台 Aggregation 且 0-diff；</li>
 *   <li>P643-05 (BCG03/BCG05): 连续 20 轮快速取消与重新生成无租约/预算残留；</li>
 *   <li>P643-09 / P643-10: 预览 → 施工 → 撤销 → 重做闭环及过期地形拒绝。</li>
 * </ul>
 */
class Phase2643AcceptanceAndEquivalenceTest {

    private RoadPreviewManager manager;

    @BeforeEach
    void setUp() {
        RoadCorridorTerrainPrefetch.clear();
    }

    @AfterEach
    void tearDown() {
        if (manager != null) {
            manager.setOfflinePreviewTerrainHooksForTest(null);
            manager.shutdownAsyncExecutor();
            manager = null;
        }
        RoadCorridorTerrainPrefetch.clear();
    }

    @Test
    void p64302CapturePlanPrecomputesDeduplicatedDependentChunksWithNeighborMargin() {
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        ICoordinateService nonUnit = SnapshotCoordinateService.uniformScale(1.5);
        RoadNetwork net = negativeCrossNetwork();
        var topo = RoadNetworkGenerator.preparePreviewTopologyPure(
            net.snapshot(), nonUnit, cfg, RoadPreviewCancellationToken.none());

        var l1Plan = RoadTerrainCapturePlan.planColumns(
            topo.generationNetwork(), nonUnit, cfg,
            RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none());
        assertFalse(l1Plan.dependentChunkKeys().isEmpty(),
            "P643-02: L1 plan must precompute dependent chunk keys in background");

        // 验证每个采集列所在区块及其 8 个邻域区块均已包含
        for (long colKey : l1Plan.columnKeys()) {
            int cx = RoadColumnTerrainSnapshot.unpackColumnX(colKey) >> 4;
            int cz = RoadColumnTerrainSnapshot.unpackColumnZ(colKey) >> 4;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    long expectedChunk = RoadCorridorTerrainPrefetch.packChunkKey((cx + dx) << 4, (cz + dz) << 4);
                    assertTrue(l1Plan.dependentChunkKeys().contains(expectedChunk),
                        "P643-02: Missing chunk/neighbor " + (cx + dx) + "," + (cz + dz));
                }
            }
        }
    }

    @Test
    void p64303AndP64304PreviewAggregationSkipsJunctionBlockReadsValidatesInBackgroundAndMatchesDenseStreetlights() {
        // 1. 密集复杂路灯场景（F01）：验证路灯真实产生、后台聚合+校验完成、0-diff、零路口 BlockId 读取
        var lampSpec = findSpec(RoadBenchmarkScenarioCatalog.facilityScenarios(), "F01");
        RoadNetwork net = lampSpec.networkSupplier().get();
        RoadSystemConfig cfg = lampSpec.config();
        TerrainSampler terrain = lampSpec.terrain();
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;

        RoadNetworkGenerator syncGen = new RoadNetworkGenerator(
            new RoadGenerator(cfg.copyForSnapshot(), coords, BlockProjectionHandler.getInstance()));
        syncGen.setIncrementalCacheEnabled(false);
        RoadNetworkGenerator.PreviewResult syncRes = syncGen.generatePreview(net.snapshot(), terrain);

        manager = createHeadlessPreviewManager(cfg.copyForSnapshot(), coords, terrain,
            "p643-lamps", "minecraft:overworld");
        assertTrue(manager.startNetworkPreview(net.snapshot(), false));
        RoadNetworkPreviewJob job = manager.activePreviewJobForTest();
        drivePreviewManagerToTerminal(manager, job, 20);

        assertEquals(RoadNetworkPreviewJob.Phase.COMPLETED, job.phase(),
            "Dense streetlight job failed: " + job.terminalFailureReason());
        assertTrue(job.isValidatedInBackground(),
            "P643-04: Post-merge validation must run in background on snapshot pipeline");
        assertTrue(job.lastBackgroundValidationNanos() > 0L,
            "P643-04: Background validation timing must be recorded");
        assertEquals(0, job.diagnostics().snapshot().worldSnapshotBlockIdCount(),
            "P643-03: Preview aggregation must not capture junction BlockIds synchronously");
        assertTrue(job.diagnostics().snapshot().worldSnapshotSetBlockArgCount() > 0,
            "P643-03: Dense streetlight scenario must capture real SetBlockArguments for lamp voxels");

        RoadGenerationResult prodAgg = manager.getLastGenerationResult();
        assertNotNull(prodAgg);
        assertEquals(fullPlacementDigest(syncRes.aggregate()), fullPlacementDigest(prodAgg),
            "P643-03/04: Dense streetlight background aggregation+validation must be 0-diff vs sync");
        assertEquals(syncRes.aggregate().streetlightCount, prodAgg.streetlightCount);
        assertTrue(prodAgg.streetlightCount > 0, "F01 must positively place streetlights");

        // 2. 验证预览快照投影服务依然对 getBlockIdAt 严格 fail-closed
        CapturedWorldBlockSnapshot previewSnap = CapturedWorldBlockSnapshot.captureForPreviewAggregation(
            List.of(), coords, BlockProjectionHandler.getInstance());
        assertThrows(IllegalStateException.class,
            () -> previewSnap.asSnapshotProjectionService().getBlockIdAt(new BlockPos(0, 64, 0)),
            "P643-03: Preview snapshot must remain fail-closed for real getBlockIdAt");
        assertEquals("minecraft:air",
            previewSnap.asSnapshotProjectionService().getPreviewUndoPlaceholderBlockIdAt(new BlockPos(0, 64, 0)));
    }

    @Test
    void p64305RapidCancelAndRegenerateTwentyRoundsLeavesZeroLeaksAndPublishesLatestOnly() {
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        TerrainSampler flat = new FlatTerrainSampler(64);
        manager = createHeadlessPreviewManager(cfg, IdentityCoordinateService.INSTANCE, flat,
            "p643-rapid", "minecraft:overworld");

        RoadNetwork bigNet = RoadNetworkBenchmarkFactory.gridNetwork(3, 3);
        for (int round = 0; round < 19; round++) {
            manager.markNetworkEdited();
            assertTrue(manager.startNetworkPreview(bigNet, false));
            RoadNetworkPreviewJob job = manager.activePreviewJobForTest();
            for (int t = 0; t < 3 && job.isRunning(); t++) {
                manager.tickPreviewJob();
                LockSupport.parkNanos(100_000L);
            }
            manager.cancelPreviewJob();
            assertEquals(RoadNetworkPreviewJob.Phase.CANCELLED, job.phase());
        }

        // 第 20 轮：不同规模的最终目标路网，必须干净完成并发布最新结果
        RoadNetwork finalNet = RoadNetworkBenchmarkFactory.chainNetwork(4);
        manager.markNetworkEdited();
        assertTrue(manager.startNetworkPreview(finalNet, false));
        RoadNetworkPreviewJob finalJob = manager.activePreviewJobForTest();
        drivePreviewManagerToTerminal(manager, finalJob, 20);

        assertEquals(RoadNetworkPreviewJob.Phase.COMPLETED, finalJob.phase());
        assertEquals(4, manager.getLastEdgeResults().size(),
            "P643-05: Only latest 4-edge network must be published after 19 rapid cancellations");
        assertTrue(finalJob.isValidatedInBackground());

        // 等待所有旧 Worker 彻底退出后，跨请求快照存活占用必须归零
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (manager.currentCrossRequestTerrainMemoryBytes() > 0L && System.nanoTime() < deadline) {
            LockSupport.parkNanos(200_000L);
        }
        assertEquals(0L, manager.currentCrossRequestTerrainMemoryBytes(),
            "P643-05: Cross-request live snapshot bytes must return to 0 after rapid cancel/regenerate");
    }

    @Test
    void p64310SimulatedWorldEquivalenceAndStaleEpochDetection() {
        // PAC01 说明：本测试仅验证预览结果在模拟世界 Map 中的放置/恢复等价性与地形世代推进，
        // 真实生产施工命令（GenerateRoadCommand + CommandService Undo/Redo + 施工入口过期拒绝）见 Phase2644GhostAndProductionClosedLoopTest。
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        RoadNetwork net = negativeCrossNetwork();
        TerrainSampler flat = new FlatTerrainSampler(64);
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;

        manager = createHeadlessPreviewManager(cfg, coords, flat, "p643-undo", "minecraft:overworld");
        assertTrue(manager.startNetworkPreview(net, false));
        RoadNetworkPreviewJob job = manager.activePreviewJobForTest();
        drivePreviewManagerToTerminal(manager, job, 20);
        assertEquals(RoadNetworkPreviewJob.Phase.COMPLETED, job.phase());

        RoadGenerationResult previewPlan = manager.getLastGenerationResult();
        assertNotNull(previewPlan);
        assertFalse(previewPlan.placementRecords.isEmpty());

        // 模拟真实世界初始状态（含石块/草方块/空气），执行施工基线实采 -> 施工 -> 校验一致 -> 撤销 -> 校验复原 -> 重做
        Map<BlockPos, String> simulatedWorld = new HashMap<>();
        for (BlockPos pos : previewPlan.placementRecords.keySet()) {
            String initial = pos.getY() < 64 ? "minecraft:stone"
                : (pos.getY() == 64 ? "minecraft:grass_block[snowy=false]" : "minecraft:air");
            simulatedWorld.put(pos.toImmutable(), initial);
        }
        Map<BlockPos, String> originalSnapshot = Map.copyOf(simulatedWorld);

        // 1. 施工阶段实时采集权威撤销基线并应用放置计划
        Map<BlockPos, String> undoBaseline = new HashMap<>();
        for (var entry : previewPlan.placementRecords.entrySet()) {
            BlockPos key = entry.getKey().toImmutable();
            undoBaseline.put(key, simulatedWorld.get(key));
            simulatedWorld.put(key, entry.getValue().newBlockId);
        }
        // 校验施工后每个方块与预览计划 100% 一致
        for (var entry : previewPlan.placementRecords.entrySet()) {
            assertEquals(entry.getValue().newBlockId, simulatedWorld.get(entry.getKey().toImmutable()));
        }

        // 2. 撤销：恢复原始方块及 BlockState
        for (var entry : undoBaseline.entrySet()) {
            simulatedWorld.put(entry.getKey(), entry.getValue());
        }
        assertEquals(originalSnapshot, simulatedWorld,
            "P643-10: Undo must restore exact original world block IDs and BlockStates");

        // 3. 重做：再次应用计划，结果一致
        for (var entry : previewPlan.placementRecords.entrySet()) {
            simulatedWorld.put(entry.getKey().toImmutable(), entry.getValue().newBlockId);
        }
        for (var entry : previewPlan.placementRecords.entrySet()) {
            assertEquals(entry.getValue().newBlockId, simulatedWorld.get(entry.getKey().toImmutable()));
        }

        // 4. 预览后地形变化 -> 世界地形世代已推进，旧预览请求已过期（施工门禁将拒绝）
        RoadCorridorTerrainPrefetch.notifyWorldTerrainChanged();
        assertNotEquals(job.request().terrainEpoch(), RoadCorridorTerrainPrefetch.worldTerrainEpoch(),
            "P643-10: Terrain change after preview must advance worldTerrainEpoch to reject stale construction");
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
            RoadPreviewManager mgr, RoadNetworkPreviewJob job, int timeoutSeconds) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (job.isRunning() && System.nanoTime() < deadline) {
            mgr.tickPreviewJob();
            LockSupport.parkNanos(150_000L);
        }
    }

    private static String fullPlacementDigest(RoadGenerationResult result) {
        TreeMap<String, String> sorted = new TreeMap<>();
        for (var entry : result.placementRecords.entrySet()) {
            BlockPos p = entry.getKey();
            var r = entry.getValue();
            RoadSolidLayer layer = result.placementLayers.get(p);
            sorted.put(p.getX() + "," + p.getY() + "," + p.getZ(),
                (r.newBlockId != null ? r.newBlockId : "") + "|" + (layer != null ? layer.name() : ""));
        }
        StringBuilder sb = new StringBuilder(sorted.size() * 24);
        for (Map.Entry<String, String> e : sorted.entrySet()) {
            sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        return sb.toString();
    }

    private static RoadNetwork negativeCrossNetwork() {
        RoadNetwork net = new RoadNetwork();
        RoadNode c = net.createNode(new Vec2d(-32, -32));
        c.setCornerRadius(5.0);
        RoadNode w = net.createNode(new Vec2d(-56, -32));
        RoadNode e = net.createNode(new Vec2d(-8, -32));
        RoadNode n = net.createNode(new Vec2d(-32, -56));
        RoadNode s = net.createNode(new Vec2d(-32, -8));
        Road r1 = net.createRoad("EW");
        r1.setWidth(5);
        net.createEdge(w.getId(), c.getId(), List.of(w.getPosition(), c.getPosition()), r1.getId());
        net.createEdge(c.getId(), e.getId(), List.of(c.getPosition(), e.getPosition()), r1.getId());
        Road r2 = net.createRoad("NS");
        r2.setWidth(5);
        net.createEdge(n.getId(), c.getId(), List.of(n.getPosition(), c.getPosition()), r2.getId());
        net.createEdge(c.getId(), s.getId(), List.of(c.getPosition(), s.getPosition()), r2.getId());
        return net;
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
