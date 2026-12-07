package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.api.world.WorldProjectionSnapshot;
import com.plot.api.world.WorldViewBounds;
import com.plot.core.command.BlockRecord;
import com.plot.core.context.ApplicationContext;
import com.plot.core.context.PluginContext;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.alignment.HorizontalAlignmentElement;
import com.plot.plugin.road.alignment.RoadHorizontalAlignment;
import com.plot.plugin.road.alignment.TurnDirection;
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
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.pipeline.RoadEdgeCancellation;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.station.RoadStationingReadCache;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.plugin.road.terrain.snapshot.IncompleteTerrainSnapshotException;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCaptureCoordinator;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCapturePlan;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotDiagnostics;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotIdentity;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotReadiness.ProductionContext;
import com.plot.plugin.road.terrain.snapshot.SnapshotTerrainSampler;
import com.plot.test.world.IdentityCoordinateService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.4.2B.4.1 (BEP01–BEP05 & B41-01–B41-08) 单条道路边后台生成与生产预览生命周期专项验收测试。
 */
class Phase2642B41BackgroundEdgeGenerationAcceptanceTest {

    private RoadPreviewManager manager;

    @BeforeEach
    void setUp() {
        RoadCorridorTerrainPrefetch.clearInflightPreviewConstructionChunks();
    }

    @AfterEach
    void tearDown() {
        if (manager != null) {
            manager.setOfflinePreviewTerrainHooksForTest(null);
            manager.shutdownAsyncExecutor();
            manager = null;
        }
        RoadCorridorTerrainPrefetch.clearInflightPreviewConstructionChunks();
    }

    // =========================================================================
    // 1. 全场景生产入口 0-diff 完整摘要等价性（坐标、方块ID/状态、图层归属、边结果、标高、聚合）
    // =========================================================================

    @Test
    void productionBackgroundEdgesMatchSyncFullDigestAcrossAllRoadAndTerrainTypes() {
        RoadSystemConfig baseCfg = RoadBenchmarkHarness.benchmarkConfig();

        // (a) 平坦道路
        assertProductionEquivalence("flat-road",
            RoadNetworkBenchmarkFactory.chainNetwork(4), baseCfg.copyForSnapshot(),
            IdentityCoordinateService.INSTANCE, new FlatTerrainSampler(64));

        // (b) 地形自适应 + 深挖方 + 高填方 + 急转弯边坡
        assertProductionEquivalence("sharp-turn-deep-cut-high-fill",
            buildSharpTurnNetwork(false), baseCfg.copyForSnapshot(),
            IdentityCoordinateService.INSTANCE, quantTerrain(64, 16, 0.055, false));

        // (c) 手动节点标高 + 长桥与桥墩
        RoadSystemConfig bridgeCfg = baseCfg.copyForSnapshot();
        bridgeCfg.setIncludeBridgeGuardrail(true);
        assertProductionEquivalence("manual-elevation-long-bridge",
            buildBridgeValleyNetwork(), bridgeCfg,
            IdentityCoordinateService.INSTANCE, valleyTerrain(64, 18));

        // (d) 隧道 + 重力方块覆土保护 + 复杂路灯
        RoadSystemConfig tunnelLightCfg = baseCfg.copyForSnapshot();
        tunnelLightCfg.setStreetlightSpacing(8);
        assertProductionEquivalence("tunnel-gravity-and-streetlights",
            buildTunnelMountainNetwork(), tunnelLightCfg,
            IdentityCoordinateService.INSTANCE, quantTerrain(64, 20, 0.05, true));

        // (e) 铁路（CenterLineStyle.RAIL）
        RoadSystemConfig railCfg = baseCfg.copyForSnapshot();
        railCfg.setCenterLineStyle(CenterLineStyle.RAIL);
        RoadNetwork railNet = RoadNetworkBenchmarkFactory.chainNetwork(4);
        assertProductionEquivalence("railway-chain",
            railNet, railCfg, IdentityCoordinateService.INSTANCE, new FlatTerrainSampler(64));

        // (f) 负坐标 + 非单位比例尺（2x 投影）
        ICoordinateService scaledNeg = new SnapshotCoordinateService(
            new WorldProjectionSnapshot(new WorldViewBounds(-200.0, -100.0, -160.0, -40.0), 100f, 1f, 800f, 600f));
        assertProductionEquivalence("negative-coords-2x-scale",
            buildNegativeCoordNetwork(), baseCfg.copyForSnapshot(),
            scaledNeg, quantTerrainForCoords(scaledNeg, 68, 10, 0.04, false));
    }

    // =========================================================================
    // 2. BEP01: 派生中心线明显偏移时，L1/L2 与实际生成共享一致几何基准（零 UNCAPTURED、0-diff）
    // =========================================================================

    @Test
    void bep01DerivedCenterlineSyncAlignsL1L2AndBackgroundEdgeCoverage() {
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        RoadHorizontalAlignment ha = new RoadHorizontalAlignment(
            new Vec2d(0, 0),
            0.0,
            List.of(HorizontalAlignmentElement.circularArc(60.0, 60.0, TurnDirection.LEFT)));
        List<Vec2d> trueSamples = com.plot.plugin.road.alignment.HorizontalAlignmentGeometry.sample(ha, 10.0);
        Vec2d arcEnd = trueSamples.getLast();
        // 构造与圆弧总长一致（60.0）且角度平缓的反向偏移旧折线，保证通过预检并触发 DerivedCenterlineSynchronizer 显著几何修正
        double chord = Math.hypot(arcEnd.x, arcEnd.y);
        double h = Math.sqrt(Math.max(1.0, 30.0 * 30.0 - (chord * 0.5) * (chord * 0.5)));
        double nx = -arcEnd.y / chord;
        double ny = arcEnd.x / chord;
        Vec2d oppositeMid = new Vec2d(arcEnd.x * 0.5 - nx * h, arcEnd.y * 0.5 - ny * h);
        List<Vec2d> stalePolyline = List.of(new Vec2d(0, 0), oppositeMid, arcEnd);
        RoadNetwork net = new RoadNetwork();
        Road road = net.createRoad("curved-ha-road");
        RoadNode n0 = net.createNode(new Vec2d(0, 0));
        RoadNode n1 = net.createNode(arcEnd);
        net.createEdge(n0.getId(), n1.getId(), stalePolyline, road.getId());
        road.setHorizontalAlignment(ha);

        TerrainSampler terrain = quantTerrain(64, 8, 0.04, false);
        assertProductionEquivalence("bep01-derived-centerline-shift",
            net, cfg, IdentityCoordinateService.INSTANCE, terrain);
    }

    // =========================================================================
    // 3. B41-05: 长隧道后台生成期间协作取消响应迅速，无陈旧结果发布，内存预算归零
    // =========================================================================

    @Test
    void b4105CancelDuringBackgroundLongTunnelEdgesAbortsPromptlyAndReleasesResources() {
        RoadBenchmarkScenarioCatalog.ScenarioSpec m03 = RoadBenchmarkScenarioCatalog.mixedTerrainScenarios()
            .stream().filter(s -> "M03".equals(s.id())).findFirst().orElseThrow();

        manager = createHeadlessPreviewManager(
            m03.config(), IdentityCoordinateService.INSTANCE, m03.terrain(),
            "b41-cancel-m03", "minecraft:overworld");
        assertTrue(manager.startNetworkPreview(m03.networkSupplier().get(), false));
        RoadNetworkPreviewJob job = manager.activePreviewJobForTest();
        assertNotNull(job);

        // 推进直到进入后台 EDGES 阶段
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!job.isWaitingBackgroundEdges() && job.isRunning() && System.nanoTime() < deadline) {
            manager.tickPreviewJob();
            LockSupport.parkNanos(100_000L);
        }

        // 在后台 EDGES 运行中立即取消
        long cancelStart = System.nanoTime();
        manager.cancelPreviewJob();
        long cancelCallMs = (System.nanoTime() - cancelStart) / 1_000_000L;

        assertEquals(RoadNetworkPreviewJob.Phase.CANCELLED, job.phase());
        assertNull(manager.getLastGenerationResult(), "Cancelled job must never publish preview result");
        assertTrue(cancelCallMs < 100L, "Cancel call must return promptly, took " + cancelCallMs + " ms");

        // 等待 Worker 实际退出并确认预算完全释放（BEP03）
        long releaseDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (job.captureCoordinator() != null
                && !job.captureCoordinator().isBudgetReleased()
                && System.nanoTime() < releaseDeadline) {
            LockSupport.parkNanos(200_000L);
        }
        if (job.captureCoordinator() != null) {
            assertTrue(job.captureCoordinator().isBudgetReleased(),
                "BEP03: Worker must exit and release all budget bytes after cancel");
            assertEquals(0L, job.captureCoordinator().currentLiveBudgetBytes());
        }
    }

    // =========================================================================
    // 4. B41-06: 未加载区块与缺失体素严格 fail-closed，绝不静默跳过或发布残缺预览
    // =========================================================================

    @Test
    void b4106UnloadedChunkAndUncapturedVoxelFailClosedWithoutPartialPreview() {
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        RoadNetwork net = RoadNetworkBenchmarkFactory.chainNetwork(4);

        // (a) 生产入口遇到未加载区块 → 预览失败，不发布任何残缺结果
        TerrainSampler unloadedTerrain = new TerrainSampler() {
            @Override public int sampleSurfaceY(Vec2d p) { return 64; }
            @Override public boolean isChunkLoaded(int worldX, int worldZ) { return worldX < 16; }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= 64; }
            @Override public boolean isFluidBlock(int x, int y, int z) { return false; }
            @Override public boolean isGravityAffectedBlock(int x, int y, int z) { return false; }
            @Override public boolean isRoadClearableDecoration(int x, int y, int z) { return false; }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) { return y <= 64; }
            @Override public boolean isWireObstruction(int x, int y, int z) { return y <= 64; }
        };
        manager = createHeadlessPreviewManager(cfg, IdentityCoordinateService.INSTANCE, unloadedTerrain,
            "b41-unloaded", "minecraft:overworld");
        assertTrue(manager.startNetworkPreview(net, false));
        RoadNetworkPreviewJob job = manager.activePreviewJobForTest();
        drivePreviewManagerToTerminal(manager, job, 15);
        assertEquals(RoadNetworkPreviewJob.Phase.FAILED, job.phase(),
            "B41-06: Unloaded chunk must fail preview closed");
        assertNull(manager.getLastGenerationResult(),
            "B41-06: Failed preview must not publish partial result");
        assertEquals(0L, job.captureCoordinator().currentLiveBudgetBytes(),
            "BEP04: Failed job must release capture budget");

        // (b) 缺失 L2 体素（仅 L1 采样器直接传入 generateEdgesPure）→ 必须抛出 IncompleteTerrainSnapshotException
        RoadNetwork topoNet = RoadNetworkGenerator.preparePreviewTopologyPure(
            net.snapshot(), IdentityCoordinateService.INSTANCE, cfg, RoadPreviewCancellationToken.none())
            .generationNetwork();
        String projFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(IdentityCoordinateService.INSTANCE);
        var identity = RoadTerrainSnapshotIdentity.of(
            "b41-l1-missing", "minecraft:overworld", 1L, IdentityCoordinateService.INSTANCE, true, true);
        var plan = RoadTerrainCapturePlan.planColumns(topoNet, IdentityCoordinateService.INSTANCE, cfg,
            RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none());
        var colSnap = com.plot.plugin.road.terrain.snapshot.RoadColumnTerrainSnapshot.captureFrom(
            new FlatTerrainSampler(64), IdentityCoordinateService.INSTANCE, plan.columnKeys(), identity,
            RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        SnapshotTerrainSampler l1Only = new SnapshotTerrainSampler(IdentityCoordinateService.INSTANCE, colSnap, null);

        assertThrows(IncompleteTerrainSnapshotException.class, () ->
            RoadNetworkGenerator.generateEdgesPure(
                topoNet,
                new ArrayList<>(topoNet.getEdges().values()),
                Map.of(),
                Set.of(),
                cfg,
                IdentityCoordinateService.INSTANCE,
                l1Only,
                RoadPreviewCancellationToken.none(),
                new AtomicInteger()));
        // 确认异常退出后 ThreadLocal 作用域已彻底清理（B41-04）
        assertFalse(RoadEdgeCancellation.isActive(),
            "B41-04: RoadEdgeCancellation ThreadLocal must be cleaned on exception");
        assertFalse(RoadStationingReadCache.isActiveFor(topoNet),
            "B41-04: RoadStationingReadCache ThreadLocal must be cleaned on exception");
    }

    // =========================================================================
    // 5. BEP03 & BEP04: 新请求快速替换旧请求，无过期结果发布，Worker 退出后预算归零
    // =========================================================================

    @Test
    void bep03AndBep04RapidRequestReplacementCancelsStaleJobAndPublishesLatestOnly() {
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        TerrainSampler terrain = new FlatTerrainSampler(64);
        RoadNetwork net1 = RoadNetworkBenchmarkFactory.chainNetwork(12);
        RoadNetwork net2 = RoadNetworkBenchmarkFactory.chainNetwork(3);

        manager = createHeadlessPreviewManager(cfg, IdentityCoordinateService.INSTANCE, terrain,
            "b41-replace", "minecraft:overworld");
        assertTrue(manager.startNetworkPreview(net1, false));
        RoadNetworkPreviewJob job1 = manager.activePreviewJobForTest();
        manager.tickPreviewJob();

        // 立刻用新请求替换旧请求
        manager.markNetworkEdited();
        assertTrue(manager.startNetworkPreview(net2, false));
        RoadNetworkPreviewJob job2 = manager.activePreviewJobForTest();
        assertNotSame(job1, job2);
        assertEquals(RoadNetworkPreviewJob.Phase.CANCELLED, job1.phase(),
            "Superseded job1 must be cancelled immediately");

        drivePreviewManagerToTerminal(manager, job2, 15);
        assertEquals(RoadNetworkPreviewJob.Phase.COMPLETED, job2.phase());
        assertTrue(job2.sessionForTest().areEdgesGeneratedInBackground());
        assertEquals(3, manager.getLastEdgeResults().size(),
            "Only latest request (3 edges) must be published, never stale 12-edge job");
        assertEquals(0L, job2.captureCoordinator().currentLiveBudgetBytes());
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private void assertProductionEquivalence(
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

        // 2. 真实生产 RoadPreviewManager + RoadNetworkPreviewJob（后台 Prepare + 后台 Edges）
        if (manager != null) {
            manager.setOfflinePreviewTerrainHooksForTest(null);
            manager.shutdownAsyncExecutor();
        }
        manager = createHeadlessPreviewManager(cfg.copyForSnapshot(), coords, terrain,
            "b41-eq-" + label, "minecraft:overworld");
        var preflight = RoadNetworkEngineeringValidator.analyzePreGeneration(
            sourceNet, com.plot.plugin.road.validation.RoadElevationBoundsResolver.resolveClientWorld(coords));
        assertTrue(manager.startNetworkPreview(sourceNet.snapshot(), false),
            label + ": start failed (preflight=" + preflight.messages() + ")");
        RoadNetworkPreviewJob job = manager.activePreviewJobForTest();
        assertNotNull(job);
        drivePreviewManagerToTerminal(manager, job, 20);

        assertEquals(RoadNetworkPreviewJob.Phase.COMPLETED, job.phase(),
            label + ": job failed (" + job.terminalFailureReason() + ")");
        RoadNetworkPreviewSession session = job.sessionForTest();
        assertNotNull(session);
        assertTrue(session.isPreparedInBackground(), label + ": must prepare in background");
        assertEquals(1, session.prepareInvocationCount(), label + ": 0 duplicate Prepare solves");
        assertTrue(session.areEdgesGeneratedInBackground(), label + ": must generate edges in background");
        assertEquals(0L, job.captureCoordinator().currentLiveBudgetBytes(),
            label + ": budget must be released after completion");

        // 3. 完整生成结果摘要比对（坐标、方块ID/状态、图层归属、标高、边结果、统计计数）
        RoadGenerationResult syncAgg = syncPreview.aggregate();
        RoadGenerationResult prodAgg = manager.getLastGenerationResult();
        assertNotNull(prodAgg);
        assertEquals(syncPreview.nodeElevations(), manager.getLastNodeElevations(),
            label + ": nodeElevations must match sync");
        assertEquals(fullPlacementDigest(syncAgg), fullPlacementDigest(prodAgg),
            label + ": full placement & ownership digest must be 0-diff vs sync");
        assertEquals(syncPreview.edgeResults().keySet(), manager.getLastEdgeResults().keySet(),
            label + ": edge result keys must match sync");
        assertEquals(syncAgg.bridgeCount, prodAgg.bridgeCount, label + ": bridgeCount mismatch");
        assertEquals(syncAgg.tunnelCount, prodAgg.tunnelCount, label + ": tunnelCount mismatch");
        assertEquals(syncAgg.streetlightCount, prodAgg.streetlightCount, label + ": streetlightCount mismatch");
    }

    private RoadPreviewManager createHeadlessPreviewManager(
            RoadSystemConfig cfg,
            ICoordinateService coords,
            TerrainSampler terrain,
            String worldKey,
            String dimensionId) {
        PluginContext host = PluginContext.from(ApplicationContext.getInstance());
        RoadPreviewManager mgr = new RoadPreviewManager(new RoadProjectStatus(), host);
        RoadNetworkGenerator gen = new RoadNetworkGenerator(
            new RoadGenerator(cfg, coords, BlockProjectionHandler.getInstance()));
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
            RoadPreviewManager mgr, RoadNetworkPreviewJob job, int timeoutSeconds) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (job.isRunning() && System.nanoTime() < deadline) {
            mgr.tickPreviewJob();
            LockSupport.parkNanos(100_000L);
        }
    }

    private static Map<String, String> fullPlacementDigest(RoadGenerationResult result) {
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
            var layer = result.placementLayers.get(r.pos);
            var prio = result.placementMaterialPriorities.get(r.pos);
            map.put(
                r.pos.getX() + "," + r.pos.getY() + "," + r.pos.getZ(),
                r.newBlockId + "|" + (layer != null ? layer.name() : "-") + "|" + (prio != null ? prio : -1));
        }
        return map;
    }

    private static TerrainSampler quantTerrain(int baseY, int amp, double freq, boolean withGravity) {
        return quantTerrainForCoords(IdentityCoordinateService.INSTANCE, baseY, amp, freq, withGravity);
    }

    private static TerrainSampler quantTerrainForCoords(
            ICoordinateService coords, int baseY, int amp, double freq, boolean withGravity) {
        return new TerrainSampler() {
            private int surfaceAtWorld(int wx, int wz) {
                return baseY + (int) Math.round(amp * Math.sin(wx * freq) * Math.cos(wz * freq * 0.5));
            }

            @Override
            public int sampleSurfaceY(Vec2d p) {
                var col = com.plot.core.geometry.WorldCoordinateUtils.canvasToBlockXZ(p, coords);
                return surfaceAtWorld(col.getX(), col.getZ());
            }

            @Override public boolean isChunkLoaded(int x, int z) { return true; }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= surfaceAtWorld(x, z); }
            @Override public boolean isFluidBlock(int x, int y, int z) { return false; }
            @Override public boolean isGravityAffectedBlock(int x, int y, int z) {
                return withGravity && y == surfaceAtWorld(x, z) && ((x + z) & 1) == 0;
            }
            @Override public boolean isRoadClearableDecoration(int x, int y, int z) { return false; }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) { return isSolidBlock(x, y, z); }
            @Override public boolean isWireObstruction(int x, int y, int z) { return isSolidBlock(x, y, z); }
        };
    }

    private static TerrainSampler valleyTerrain(int rimY, int depth) {
        return new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d p) {
                int wx = (int) Math.round(p.x);
                if (wx >= 15 && wx <= 45) {
                    return rimY - depth;
                }
                return rimY;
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

    private static RoadNetwork buildSharpTurnNetwork(boolean manual) {
        RoadNetwork net = new RoadNetwork();
        Road r = net.createRoad("sharp-turn");
        RoadNode n0 = net.createNode(new Vec2d(0, 0));
        RoadNode n1 = net.createNode(new Vec2d(35, 0));
        RoadNode n2 = net.createNode(new Vec2d(35, 35));
        if (manual) {
            n1.setManualElevation(70.0);
        }
        net.createEdge(n0.getId(), n1.getId(), List.of(new Vec2d(0, 0), new Vec2d(35, 0)), r.getId());
        net.createEdge(n1.getId(), n2.getId(), List.of(new Vec2d(35, 0), new Vec2d(35, 35)), r.getId());
        return net;
    }

    private static RoadNetwork buildBridgeValleyNetwork() {
        RoadNetwork net = new RoadNetwork();
        Road r = net.createRoad("valley-bridge");
        RoadNode n0 = net.createNode(new Vec2d(0, 0));
        RoadNode n1 = net.createNode(new Vec2d(60, 0));
        n0.setManualElevation(64.0);
        n1.setManualElevation(64.0);
        net.createEdge(n0.getId(), n1.getId(), List.of(new Vec2d(0, 0), new Vec2d(60, 0)), r.getId());
        return net;
    }

    private static RoadNetwork buildTunnelMountainNetwork() {
        RoadNetwork net = new RoadNetwork();
        Road r = net.createRoad("mountain-tunnel");
        RoadNode n0 = net.createNode(new Vec2d(0, 0));
        RoadNode n1 = net.createNode(new Vec2d(70, 0));
        n0.setManualElevation(64.0);
        n1.setManualElevation(64.0);
        net.createEdge(n0.getId(), n1.getId(), List.of(new Vec2d(0, 0), new Vec2d(70, 0)), r.getId());
        return net;
    }

    private static RoadNetwork buildNegativeCoordNetwork() {
        RoadNetwork net = new RoadNetwork();
        Road r = net.createRoad("neg-road");
        RoadNode n0 = net.createNode(new Vec2d(-160, -80));
        RoadNode n1 = net.createNode(new Vec2d(-120, -80));
        RoadNode n2 = net.createNode(new Vec2d(-120, -40));
        net.createEdge(n0.getId(), n1.getId(), List.of(new Vec2d(-160, -80), new Vec2d(-120, -80)), r.getId());
        net.createEdge(n1.getId(), n2.getId(), List.of(new Vec2d(-120, -80), new Vec2d(-120, -40)), r.getId());
        return net;
    }
}
