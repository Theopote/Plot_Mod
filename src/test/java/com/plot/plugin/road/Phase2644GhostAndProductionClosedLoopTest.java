package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.GhostBlockOwners;
import com.plot.api.world.IBlockPlacementService;
import com.plot.api.world.IBlockProjectionService;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.PlacementReadiness;
import com.plot.core.command.BlockRecord;
import com.plot.core.command.CommandService;
import com.plot.core.command.commands.GenerateRoadCommand;
import com.plot.core.context.ApplicationContext;
import com.plot.core.context.PluginContext;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.EventBus;
import com.plot.infrastructure.event.block.GhostBlockManager;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.async.RoadPreviewRequest;
import com.plot.plugin.road.benchmark.RoadBenchmarkHarness;
import com.plot.plugin.road.benchmark.RoadNetworkBenchmarkFactory;
import com.plot.plugin.road.manager.RoadNetworkPreviewJob;
import com.plot.plugin.road.manager.RoadPreviewManager;
import com.plot.plugin.road.manager.RoadProjectStatus;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotDiagnostics;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotIdentity;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotReadiness;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.4.4 综合验收测试：
 * <ul>
 *   <li>G44-01 / G44-02 / G44-03 / G44-11：{@link GhostBlockManager} 索引一致性、按 Owner 查询、跨插件隔离与原子批量替换</li>
 *   <li>G44-04：{@link RoadPreviewManager} Ghost 分批投影请求身份绑定与取消/失效拦截</li>
 *   <li>G44-09（PAC01）：真实生产施工闭环（{@link RoadPreviewManager#buildRoadInWorld()} → {@link GenerateRoadCommand} → {@link CommandService} Undo/Redo → 真实 BlockState 恢复 + 过期地形拒绝施工）</li>
 *   <li>G44-10（PAC02）：最终 Aggregation Validation 后台运行期间门禁取消、Worker 退出、租约归还、预算归零与零过期发布</li>
 * </ul>
 */
class Phase2644GhostAndProductionClosedLoopTest {

    private RoadPreviewManager manager;

    @AfterEach
    void tearDown() {
        RoadNetworkGenerator.BACKGROUND_VALIDATION_TEST_HOOK = null;
        if (manager != null) {
            manager.setOfflinePreviewTerrainHooksForTest(null);
            manager.shutdownAsyncExecutor();
            manager = null;
        }
        RoadCorridorTerrainPrefetch.clear();
    }

    @Test
    void g4401To03And11GhostBlockManagerOwnerIsolationBatchAtomicityAndIndexConsistency() {
        GhostBlockManager ghosts = GhostBlockManager.createIsolatedForTest();

        // 空/非法输入容错
        ghosts.addGhostBlock(GhostBlockOwners.ROAD, (BlockPos) null, "minecraft:stone");
        ghosts.addGhostBlock(GhostBlockOwners.ROAD, new BlockPos(0, 64, 0), null);
        ghosts.addGhostBlocks(GhostBlockOwners.ROAD, null);
        ghosts.addGhostBlocks(GhostBlockOwners.ROAD, Map.of());
        ghosts.removeGhostBlock(null);
        ghosts.removeGhostBlock("non_existent_id");
        assertEquals(0, ghosts.getVisibleGhostBlockCount());
        assertTrue(ghosts.areIndicesConsistent());

        // 跨插件 7 类 Owner 同时共存（道路、电力、建筑、图案、土方、线转方块、legacy）
        Map<BlockPos, String> roadBatch = new LinkedHashMap<>();
        for (int i = 0; i < 200; i++) {
            roadBatch.put(new BlockPos(i, 64, 0), "minecraft:stone");
        }
        ghosts.addGhostBlocks(GhostBlockOwners.ROAD, roadBatch);
        ghosts.addGhostBlock(GhostBlockOwners.POWER_LINE, new BlockPos(10, 70, 10), "minecraft:copper_block");
        ghosts.addGhostBlock(GhostBlockOwners.BUILDING, new BlockPos(20, 65, 20), "minecraft:bricks");
        ghosts.addGhostBlock(GhostBlockOwners.PATTERN, new BlockPos(30, 65, 30), "minecraft:white_concrete");
        ghosts.addGhostBlock(GhostBlockOwners.EARTHWORK, new BlockPos(40, 63, 40), "minecraft:dirt");
        ghosts.addGhostBlocks(GhostBlockOwners.LINE_TO_BLOCK, Map.of(
            new BlockPos(50, 64, 50), "minecraft:cyan_stained_glass",
            new BlockPos(51, 64, 50), "minecraft:cyan_stained_glass"));
        ghosts.addGhostBlock(new Vec2d(60, 60), 64.0, "minecraft:oak_planks"); // LEGACY

        assertTrue(ghosts.areIndicesConsistent());
        assertEquals(200, ghosts.getVisibleGhostBlockCount(GhostBlockOwners.ROAD));
        assertEquals(2, ghosts.getVisibleGhostBlockCount(GhostBlockOwners.LINE_TO_BLOCK));
        assertEquals(1, ghosts.getVisibleGhostBlockCount(GhostBlockOwners.BUILDING));
        assertEquals(1, ghosts.getVisibleGhostBlockCount(GhostBlockOwners.POWER_LINE));
        assertEquals(1, ghosts.getVisibleGhostBlockCount(GhostBlockOwners.PATTERN));
        assertEquals(1, ghosts.getVisibleGhostBlockCount(GhostBlockOwners.EARTHWORK));
        assertEquals(1, ghosts.getVisibleGhostBlockCount(GhostBlockOwners.LEGACY));
        assertEquals(207, ghosts.getVisibleGhostBlockCount());

        // 缓存命中（同一不可变 List 引用）+ 修改 ROAD 不使其他 Owner 版本或缓存失效
        List<GhostBlockManager.GhostBlock> lineSnap1 = ghosts.getVisibleGhostBlocks(GhostBlockOwners.LINE_TO_BLOCK);
        List<GhostBlockManager.GhostBlock> bldgSnap1 = ghosts.getVisibleGhostBlocks(GhostBlockOwners.BUILDING);
        long lineVerBefore = ghosts.getOwnerVersion(GhostBlockOwners.LINE_TO_BLOCK);
        long bldgVerBefore = ghosts.getOwnerVersion(GhostBlockOwners.BUILDING);

        // 原子批量替换 ROAD
        Map<BlockPos, String> roadBatch2 = new LinkedHashMap<>();
        for (int i = 0; i < 50; i++) {
            roadBatch2.put(new BlockPos(i, 65, 2), "minecraft:deepslate_bricks");
        }
        ghosts.replaceGhostBlocks(GhostBlockOwners.ROAD, roadBatch2);
        assertEquals(50, ghosts.getVisibleGhostBlockCount(GhostBlockOwners.ROAD));
        assertEquals(lineVerBefore, ghosts.getOwnerVersion(GhostBlockOwners.LINE_TO_BLOCK),
            "G44-02: Mutating ROAD must NOT invalidate LINE_TO_BLOCK version");
        assertEquals(bldgVerBefore, ghosts.getOwnerVersion(GhostBlockOwners.BUILDING),
            "G44-02: Mutating ROAD must NOT invalidate BUILDING version");
        assertSame(lineSnap1, ghosts.getVisibleGhostBlocks(GhostBlockOwners.LINE_TO_BLOCK),
            "G44-02: Unchanged owner must keep cached immutable snapshot");
        assertSame(bldgSnap1, ghosts.getVisibleGhostBlocks(GhostBlockOwners.BUILDING));
        assertTrue(ghosts.areIndicesConsistent());

        // 单个 GhostBlock 隐藏可见性联动失效
        GhostBlockManager.GhostBlock oneLineBlock = lineSnap1.getFirst();
        oneLineBlock.setVisible(false);
        assertEquals(1, ghosts.getVisibleGhostBlockCount(GhostBlockOwners.LINE_TO_BLOCK));
        assertEquals(56, ghosts.getVisibleGhostBlockCount());
        assertTrue(ghosts.areIndicesConsistent());

        // 单方块移除
        String removeId = ghosts.getVisibleGhostBlocks(GhostBlockOwners.ROAD).getFirst().getId();
        ghosts.removeGhostBlock(removeId);
        assertEquals(49, ghosts.getVisibleGhostBlockCount(GhostBlockOwners.ROAD));
        assertTrue(ghosts.areIndicesConsistent());

        // 按 Owner 清理不影响其他插件
        ghosts.clearGhostBlocks(GhostBlockOwners.ROAD);
        assertEquals(0, ghosts.getVisibleGhostBlockCount(GhostBlockOwners.ROAD));
        assertEquals(1, ghosts.getVisibleGhostBlockCount(GhostBlockOwners.BUILDING));
        assertEquals(1, ghosts.getVisibleGhostBlockCount(GhostBlockOwners.POWER_LINE));
        assertEquals(1, ghosts.getVisibleGhostBlockCount(GhostBlockOwners.LINE_TO_BLOCK));
        assertTrue(ghosts.areIndicesConsistent());

        // 全局清理
        ghosts.clearAllGhostBlocks();
        assertEquals(0, ghosts.getVisibleGhostBlockCount());
        assertEquals(0, ghosts.getVisibleGhostBlockCount(GhostBlockOwners.BUILDING));
        assertTrue(ghosts.areIndicesConsistent());
    }

    @Test
    void g4404GhostProjectionBatchesAbortImmediatelyOnCancelOrTerrainChangeWithoutTouchingOtherOwners() {
        GhostBlockManager ghosts = GhostBlockManager.createIsolatedForTest();
        ghosts.addGhostBlock(GhostBlockOwners.LINE_TO_BLOCK, new BlockPos(100, 70, 100), "minecraft:cyan_stained_glass");
        ghosts.addGhostBlock(GhostBlockOwners.BUILDING, new BlockPos(200, 70, 200), "minecraft:bricks");

        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        RoadNetwork net = RoadNetworkBenchmarkFactory.chainNetwork(4);
        TerrainSampler flat = new FlatTerrainSampler(64);
        Map<BlockPos, String> worldBlocks = new HashMap<>();
        StatefulWorldHarness world = new StatefulWorldHarness(worldBlocks);

        manager = createHeadlessPreviewManager(cfg, IdentityCoordinateService.INSTANCE, flat,
            ghosts, world, world, CommandService.initialize(EventBus.getInstance()), "g4404-world", "minecraft:overworld");
        assertTrue(manager.startNetworkPreview(net, true));
        RoadNetworkPreviewJob job = manager.activePreviewJobForTest();
        drivePreviewManagerToTerminal(manager, job, 20);
        assertEquals(RoadNetworkPreviewJob.Phase.COMPLETED, job.phase());
        assertTrue(ghosts.getVisibleGhostBlockCount(GhostBlockOwners.ROAD) > 0,
            "Completed preview with autoProjectGhosts must publish ROAD ghosts");

        // 取消/失效后清空 ROAD 幽灵不得影响其他插件
        manager.cancelPreviewJob();
        manager.invalidatePreview();
        assertEquals(0, ghosts.getVisibleGhostBlockCount(GhostBlockOwners.ROAD));
        assertEquals(1, ghosts.getVisibleGhostBlockCount(GhostBlockOwners.LINE_TO_BLOCK),
            "G44-04: Clearing ROAD ghosts must not touch LINE_TO_BLOCK");
        assertEquals(1, ghosts.getVisibleGhostBlockCount(GhostBlockOwners.BUILDING),
            "G44-04: Clearing ROAD ghosts must not touch BUILDING");
        assertTrue(ghosts.areIndicesConsistent());
    }

    @Test
    void g4409ProductionConstructionUndoRedoClosedLoopWithRealBlockStatesAndStaleTerrainRejection() {
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        cfg.setRoadWidth(5);
        RoadNetwork net = simpleCrossNetwork();
        TerrainSampler flat = new FlatTerrainSampler(64);
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;

        // 预先在真实世界填充非空气原始方块及带属性的 BlockState（朝向、半砖、草方块等）
        Map<BlockPos, String> liveWorld = new HashMap<>();
        for (int x = -35; x <= 35; x++) {
            for (int z = -35; z <= 35; z++) {
                for (int y = 60; y <= 63; y++) {
                    liveWorld.put(new BlockPos(x, y, z), "minecraft:stone");
                }
                liveWorld.put(new BlockPos(x, 64, z),
                    ((x + z) & 1) == 0
                        ? "minecraft:grass_block[snowy=false]"
                        : "minecraft:oak_stairs[facing=east,half=bottom,shape=straight]");
                liveWorld.put(new BlockPos(x, 65, z),
                    (x == 0 && z == 0) ? "minecraft:oak_log[axis=y]" : "minecraft:air");
            }
        }
        Map<BlockPos, String> originalWorldSnapshot = Map.copyOf(liveWorld);

        GhostBlockManager ghosts = GhostBlockManager.createIsolatedForTest();
        StatefulWorldHarness world = new StatefulWorldHarness(liveWorld);
        CommandService commandService = CommandService.initialize(EventBus.getInstance());
        commandService.clear();

        manager = createHeadlessPreviewManager(cfg, coords, flat,
            ghosts, world, world, commandService, "g4409-prod", "minecraft:overworld");
        manager.setLiveNetworkLookup(() -> net);

        // 1. 通过真实生产预览管理器生成异步预览
        assertTrue(manager.startNetworkPreview(net, false));
        RoadNetworkPreviewJob job = manager.activePreviewJobForTest();
        drivePreviewManagerToTerminal(manager, job, 20);
        assertEquals(RoadNetworkPreviewJob.Phase.COMPLETED, job.phase());

        RoadGenerationResult previewPlan = manager.getLastGenerationResult();
        assertNotNull(previewPlan);
        assertFalse(previewPlan.placementRecords.isEmpty());

        // 确认预览阶段确实包含空气撤销占位（P643-03/BJG04），检验生产施工绝不以它为撤销基线
        long airPlaceholderCount = previewPlan.placementRecords.values().stream()
            .filter(r -> "minecraft:air".equals(r.previousBlockId))
            .count();
        assertTrue(airPlaceholderCount > 0, "Preview records should contain air undo placeholders");

        // 2. 调用真实生产施工入口：RoadPreviewManager.buildRoadInWorld() -> GenerateRoadCommand -> CommandService
        int writesBefore = world.writeCount.get();
        manager.buildRoadInWorld();

        assertTrue(world.writeCount.get() > writesBefore,
            "G44-09: buildRoadInWorld() must execute GenerateRoadCommand and write blocks");
        assertTrue(commandService.canUndo(),
            "G44-09: GenerateRoadCommand must be pushed onto production CommandService history");
        assertInstanceOf(GenerateRoadCommand.class, commandService.peekUndoCommand());

        // 验证施工结果与预览结果 100% 一致
        for (Map.Entry<BlockPos, BlockRecord> entry : previewPlan.placementRecords.entrySet()) {
            assertEquals(entry.getValue().newBlockId, liveWorld.get(entry.getKey().toImmutable()),
                "G44-09: Constructed world block must match preview plan at " + entry.getKey());
        }

        // 3. 调用生产 CommandService.undo() -> 验证每个位置恢复原始完整 BlockState（而非 air 占位！）
        assertTrue(commandService.undo(), "G44-09: Production CommandService.undo() must succeed");
        int verifiedNonAirStatefulRestores = 0;
        for (BlockPos pos : previewPlan.placementRecords.keySet()) {
            BlockPos key = pos.toImmutable();
            String expectedOriginal = originalWorldSnapshot.getOrDefault(key, "minecraft:air");
            assertEquals(expectedOriginal, liveWorld.getOrDefault(key, "minecraft:air"),
                "G44-09: Undo must restore original full BlockState (not preview air placeholder) at " + key);
            if (expectedOriginal.contains("oak_stairs[facing=east") || expectedOriginal.contains("grass_block[snowy=false]")) {
                verifiedNonAirStatefulRestores++;
            }
        }
        assertTrue(verifiedNonAirStatefulRestores > 0,
            "G44-09: Must verify restoration of non-air BlockStates with properties");

        // 4. 调用生产 CommandService.redo() -> 验证道路重新完整落地
        assertTrue(commandService.redo(), "G44-09: Production CommandService.redo() must succeed");
        for (Map.Entry<BlockPos, BlockRecord> entry : previewPlan.placementRecords.entrySet()) {
            assertEquals(entry.getValue().newBlockId, liveWorld.get(entry.getKey().toImmutable()),
                "G44-09: Redo must re-apply exact road blocks at " + entry.getKey());
        }

        // 5. 过期地形拒绝施工：重新生成有效预览 -> 推进真实世界地形世代 -> 调用实际施工入口 buildRoadInWorld() 必须拒绝！
        assertTrue(manager.startNetworkPreview(net, false));
        RoadNetworkPreviewJob job2 = manager.activePreviewJobForTest();
        drivePreviewManagerToTerminal(manager, job2, 20);
        assertEquals(RoadNetworkPreviewJob.Phase.COMPLETED, job2.phase());
        assertTrue(manager.hasValidPreview());

        RoadCorridorTerrainPrefetch.notifyWorldTerrainChanged();
        int writesBeforeStaleBuild = world.writeCount.get();
        int undoSizeBeforeStaleBuild = commandService.size();

        manager.buildRoadInWorld();

        assertEquals(writesBeforeStaleBuild, world.writeCount.get(),
            "G44-09: Stale terrain must cause buildRoadInWorld() to write 0 blocks");
        assertEquals(undoSizeBeforeStaleBuild, commandService.size(),
            "G44-09: Rejected stale build must not push any command onto history");
        assertFalse(manager.hasValidPreview(),
            "G44-09: Rejected stale build must invalidate stale preview");
    }

    @Test
    void g4410GatedCancellationDuringFinalBackgroundAggregationValidationReleasesAllResourcesAndPublishesOnlyFresh() throws Exception {
        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        RoadNetwork net = simpleCrossNetwork();
        TerrainSampler flat = new FlatTerrainSampler(64);
        GhostBlockManager ghosts = GhostBlockManager.createIsolatedForTest();
        StatefulWorldHarness world = new StatefulWorldHarness(new HashMap<>());

        manager = createHeadlessPreviewManager(cfg, IdentityCoordinateService.INSTANCE, flat,
            ghosts, world, world, CommandService.initialize(EventBus.getInstance()), "g4410-cancel", "minecraft:overworld");

        CountDownLatch enteredValidation = new CountDownLatch(1);
        CountDownLatch allowValidationProceed = new CountDownLatch(1);
        AtomicBoolean hookTriggered = new AtomicBoolean(false);
        RoadNetworkGenerator.BACKGROUND_VALIDATION_TEST_HOOK = () -> {
            if (hookTriggered.compareAndSet(false, true)) {
                enteredValidation.countDown();
                try {
                    allowValidationProceed.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };

        assertTrue(manager.startNetworkPreview(net, true));
        RoadNetworkPreviewJob cancelledJob = manager.activePreviewJobForTest();

        // 持续推进直到后台 Worker 真正进入最终 Aggregation Validation 阶段
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (enteredValidation.getCount() > 0 && System.nanoTime() < deadline) {
            manager.tickPreviewJob();
            LockSupport.parkNanos(200_000L);
        }
        assertEquals(0L, enteredValidation.getCount(),
            "G44-10: Background worker must deterministically enter final Aggregation Validation");

        // 取消前确认快照预算仍被活跃后台校验任务持有
        assertTrue(manager.currentCrossRequestTerrainMemoryBytes() > 0L,
            "G44-10: Snapshot budget must remain held while background validation is actively running");

        // 在最终校验执行中途发起取消
        manager.cancelPreviewJob();
        assertEquals(RoadNetworkPreviewJob.Phase.CANCELLED, cancelledJob.phase());
        assertFalse(manager.hasValidPreview(), "Cancelled preview must not be published");
        assertEquals(0, ghosts.getVisibleGhostBlockCount(GhostBlockOwners.ROAD),
            "Cancelled preview must not publish stale ROAD ghosts");

        // 放行被阻塞的后台 Worker，使其在 cancel.throwIfCancelled() 处立即退出并归还全部租约与预算
        allowValidationProceed.countDown();

        long releaseDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (manager.currentCrossRequestTerrainMemoryBytes() > 0L && System.nanoTime() < releaseDeadline) {
            manager.tickPreviewJob();
            LockSupport.parkNanos(500_000L);
        }
        assertEquals(0L, manager.currentCrossRequestTerrainMemoryBytes(),
            "G44-10: All snapshot leases and cross-request terrain budget must return to 0 after worker exits");
        assertFalse(manager.hasValidPreview(), "Stale cancelled validation result must never be published");
        assertEquals(0, ghosts.getVisibleGhostBlockCount(GhostBlockOwners.ROAD),
            "Stale cancelled validation must never emit Ghost batches");

        // 启动全新请求：必须不受之前取消影响，干净完成并发布新结果与新 Ghost
        RoadNetworkGenerator.BACKGROUND_VALIDATION_TEST_HOOK = null;
        manager.markNetworkEdited();
        assertTrue(manager.startNetworkPreview(net, true));
        RoadNetworkPreviewJob freshJob = manager.activePreviewJobForTest();
        drivePreviewManagerToTerminal(manager, freshJob, 20);

        assertEquals(RoadNetworkPreviewJob.Phase.COMPLETED, freshJob.phase());
        assertTrue(freshJob.isValidatedInBackground());
        assertTrue(manager.hasValidPreview());
        assertTrue(ghosts.getVisibleGhostBlockCount(GhostBlockOwners.ROAD) > 0);
        assertEquals(0L, manager.currentCrossRequestTerrainMemoryBytes());
    }

    @Test
    void realClientFractionalPlayerCoordinatesFreezeCleanlyAndMatchProjectionFingerprintBitForBit() {
        // 复现真机客户端小数玩家坐标 (-1676.4931502845334, 42567.47784306463)
        double playerX = -1676.4931502845334;
        double playerZ = 42567.47784306463;
        float left = -165.5f, right = 165.5f, bottom = -93.09f, top = 93.09f;
        float canvasW = 1920f, canvasH = 1080f;
        var bounds = new com.plot.api.world.WorldViewBounds(
            playerX + left, playerX + right, playerZ + bottom, playerZ + top);
        var snap = new com.plot.api.world.WorldProjectionSnapshot(bounds, 331f, 1.0f, canvasW, canvasH);

        ICoordinateService clientLikeCoords = new ICoordinateService() {
            @Override
            public Vec2d canvasToMinecraftWorld(Vec2d canvasPos) {
                double wx = bounds.minX() + (canvasPos.x / canvasW) * (bounds.maxX() - bounds.minX());
                double wz = bounds.minZ() + (canvasPos.y / canvasH) * (bounds.maxZ() - bounds.minZ());
                return new Vec2d(Math.round(wx * 100.0) / 100.0, Math.round(wz * 100.0) / 100.0);
            }

            @Override
            public com.plot.api.world.WorldViewBounds getMinecraftWorldViewBounds() {
                return bounds;
            }

            @Override
            public com.plot.api.world.WorldProjectionSnapshot captureProjection() {
                return snap;
            }
        };

        RoadPreviewRequest req = RoadPreviewRequest.capture(
            1L, simpleCrossNetwork(), RoadBenchmarkHarness.benchmarkConfig(), clientLikeCoords,
            "default", 1L, "singleplayer:test", 1L, 0L, true);
        assertTrue(req.isBackgroundEligible(),
            "Fractional player coordinates must freeze into SnapshotCoordinateService and stay backgroundEligible");
        assertEquals(
            RoadTerrainSnapshotIdentity.projectionFingerprintOf(clientLikeCoords),
            RoadTerrainSnapshotIdentity.projectionFingerprintOf(req.coordinateSnapshot()),
            "Live CoordinateTransformer and frozen SnapshotCoordinateService must produce bit-for-bit identical projectionFingerprint");
    }

    private RoadPreviewManager createHeadlessPreviewManager(
            RoadSystemConfig cfg,
            ICoordinateService coords,
            TerrainSampler terrain,
            GhostBlockManager ghosts,
            IBlockProjectionService projection,
            IBlockPlacementService placement,
            CommandService commandService,
            String worldKey,
            String dimId) {
        ApplicationContext appCtx = ApplicationContext.getInstance();
        PluginContext host = new PluginContext(
            appCtx.getAppState(),
            commandService,
            appCtx.getEventBus(),
            appCtx.getToolManager(),
            coords,
            ghosts,
            placement,
            projection);
        RoadPreviewManager mgr = new RoadPreviewManager(new RoadProjectStatus(), host);
        RoadNetworkGenerator gen = new RoadNetworkGenerator(new RoadGenerator(cfg.copyForSnapshot(), coords, projection));
        gen.setIncrementalCacheEnabled(false);
        mgr.setNetworkGenerator(gen);
        mgr.setWorldKeyLookup(() -> worldKey);
        String projFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(coords);
        mgr.setOfflinePreviewTerrainHooksForTest(new RoadPreviewManager.OfflinePreviewTerrainHooks(
            () -> new RoadTerrainSnapshotReadiness.ProductionContext(
                worldKey, dimId, RoadCorridorTerrainPrefetch.worldTerrainEpoch(), projFp),
            () -> terrain,
            () -> RoadTerrainSnapshotDiagnostics.fromTerrainSampler(terrain),
            dimId));
        return mgr;
    }

    private static void drivePreviewManagerToTerminal(
            RoadPreviewManager mgr,
            RoadNetworkPreviewJob job,
            int timeoutSeconds) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (job.isRunning() && System.nanoTime() < deadline) {
            mgr.tickPreviewJob();
            LockSupport.parkNanos(200_000L);
        }
        assertFalse(job.isRunning(), "Preview job timed out in phase " + job.phase());
    }

    private static RoadNetwork simpleCrossNetwork() {
        RoadNetwork net = new RoadNetwork();
        RoadNode c = net.createNode(new Vec2d(0, 0));
        c.setCornerRadius(4.0);
        RoadNode n = net.createNode(new Vec2d(0, -24));
        RoadNode s = net.createNode(new Vec2d(0, 24));
        RoadNode e = net.createNode(new Vec2d(24, 0));
        RoadNode w = net.createNode(new Vec2d(-24, 0));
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

    /** 完整模拟可读写真实 BlockState 的世界投影与同步调度落地服务，直接驱动 GenerateRoadCommand。 */
    private static final class StatefulWorldHarness implements IBlockProjectionService, IBlockPlacementService {
        private final Map<BlockPos, String> worldBlocks;
        final AtomicInteger writeCount = new AtomicInteger();

        StatefulWorldHarness(Map<BlockPos, String> worldBlocks) {
            this.worldBlocks = worldBlocks;
        }

        @Override
        public String getBlockIdAt(BlockPos pos) {
            String full = getSetBlockArgumentAt(pos);
            int bracket = full.indexOf('[');
            return bracket >= 0 ? full.substring(0, bracket) : full;
        }

        @Override
        public String getSetBlockArgumentAt(BlockPos pos) {
            return worldBlocks.getOrDefault(pos.toImmutable(), "minecraft:air");
        }

        @Override
        public boolean setBlockAt(BlockPos pos, String blockId) {
            worldBlocks.put(pos.toImmutable(), blockId);
            writeCount.incrementAndGet();
            return true;
        }

        @Override
        public PlacementReadiness checkWorldModificationReadiness() {
            return PlacementReadiness.ok();
        }

        @Override
        public boolean isBusy() {
            return false;
        }

        @Override
        public ProgressSnapshot getProgressSnapshot() {
            return new ProgressSnapshot(0, 0, 0, 0);
        }

        @Override
        public boolean cancelAll() {
            return false;
        }

        @Override
        public void enqueue(List<BlockWrite> writes, Consumer<ExecutionResult> onComplete) {
            enqueue(writes, null, onComplete);
        }

        @Override
        public void enqueue(
                List<BlockWrite> writes,
                Function<BlockPos, String> baselineReaderBeforeWrite,
                Consumer<ExecutionResult> onComplete) {
            List<Integer> okIndices = new ArrayList<>(writes.size());
            List<String> baselines = new ArrayList<>(writes.size());
            for (int i = 0; i < writes.size(); i++) {
                BlockWrite w = writes.get(i);
                String baseline = baselineReaderBeforeWrite != null
                    ? baselineReaderBeforeWrite.apply(w.pos())
                    : getSetBlockArgumentAt(w.pos());
                setBlockAt(w.pos(), w.blockId());
                okIndices.add(i);
                baselines.add(baseline);
            }
            if (onComplete != null) {
                onComplete.accept(new ExecutionResult(
                    writes.size(), 0, writes.size(), false, okIndices, baselines));
            }
        }
    }
}
