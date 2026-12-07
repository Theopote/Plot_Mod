package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.api.world.WorldProjectionSnapshot;
import com.plot.api.world.WorldViewBounds;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.async.RoadPreviewAsyncExecutor;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.benchmark.RoadNetworkBenchmarkFactory;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.terrain.snapshot.RoadColumnTerrainCaptureJob;
import com.plot.plugin.road.terrain.snapshot.RoadColumnTerrainSnapshot;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCaptureCoordinator;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCaptureCoordinator.Stage;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCaptureCoordinator.StepBudgetConfig;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.CaptureOutcome;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotIdentity;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotReadiness;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotReadiness.ProductionContext;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotReadiness.ReadinessStatus;
import com.plot.plugin.road.terrain.snapshot.RoadVolumeTerrainCaptureJob;
import com.plot.plugin.road.terrain.snapshot.RoadVolumeTerrainSnapshot;
import com.plot.plugin.road.terrain.snapshot.RoadVolumeTerrainSnapshot.ColumnYRange;
import com.plot.plugin.road.terrain.snapshot.SnapshotTerrainSampler;
import com.plot.test.world.IdentityCoordinateService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.4.2B.2 (TSF09–TSF11 & B2-01–B2-09) 世界线程分帧地形采集、动态失效与生命周期专项测试。
 * <p>
 * 全程采用确定性虚拟时钟与确定性调度步进，不依赖随机 {@code Thread.sleep}。
 */
class Phase2642B2TerrainCaptureSchedulingTest {

    private RoadPreviewAsyncExecutor executor;

    @BeforeEach
    void setUp() {
        executor = new RoadPreviewAsyncExecutor("Plot-B2-Test-Worker");
    }

    @AfterEach
    void tearDown() {
        if (executor != null) {
            executor.shutdown();
        }
    }

    // =========================================================================
    // 1. 多 Tick 分帧采集 vs 同步采集指纹 100% 一致 + 后台零实时 World 读取
    // =========================================================================

    @Test
    void multiTickCaptureMatchesSyncFingerprintsAndPerformsZeroBackgroundWorldReads() {
        Thread worldThread = Thread.currentThread();
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        String projFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(coords);

        TerrainSampler worldThreadOnlyTerrain = new TerrainSampler() {
            private void assertWorldThread() {
                assertSame(worldThread, Thread.currentThread(),
                    "B2-02 VIOLATION: Live TerrainSampler accessed off world thread!");
            }

            @Override public int sampleSurfaceY(Vec2d p) { assertWorldThread(); return 64; }
            @Override public boolean isChunkLoaded(int x, int z) { assertWorldThread(); return true; }
            @Override public boolean isSolidBlock(int x, int y, int z) { assertWorldThread(); return y <= 64; }
            @Override public boolean isFluidBlock(int x, int y, int z) { assertWorldThread(); return y == 65 && (x & 3) == 0; }
            @Override public boolean isGravityAffectedBlock(int x, int y, int z) { assertWorldThread(); return y == 64 && (x & 1) == 0; }
            @Override public boolean isRoadClearableDecoration(int x, int y, int z) { assertWorldThread(); return y == 66 && (z & 1) == 0; }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) { assertWorldThread(); return y <= 64; }
            @Override public boolean isWireObstruction(int x, int y, int z) { assertWorldThread(); return y <= 64; }
        };

        RoadNetwork net = RoadNetworkBenchmarkFactory.chainNetwork(6);
        RoadSystemConfig cfg = new RoadSystemConfig("b2-multitick");

        // 确定性虚拟时钟 + 极小每步单元上限，强制拆分为多个 Tick
        AtomicLong fakeClock = new AtomicLong(1_000_000L);
        StepBudgetConfig tinySteps = new StepBudgetConfig(3_000_000L, 128, 3_000_000L, 1024);
        RoadTerrainCaptureCoordinator coordinator = new RoadTerrainCaptureCoordinator(
            executor, RoadTerrainMemoryBudget.DEFAULT, tinySteps, fakeClock::get);

        ProductionContext ctx = new ProductionContext("world-1", "minecraft:overworld", 7L, projFp);
        coordinator.startCapture(net, cfg, coords, () -> ctx, sampler -> Map.of(), true);

        int l1CaptureTicks = 0;
        int l2CaptureTicks = 0;
        long deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        for (int i = 0; i < 50_000 && coordinator.stage() != Stage.GENERATION_READY; i++) {
            Stage before = coordinator.stage();
            if (before == Stage.COLUMN_CAPTURING) l1CaptureTicks++;
            if (before == Stage.VOLUME_CAPTURING) l2CaptureTicks++;
            coordinator.tickWorldCapture(worldThreadOnlyTerrain, null);
            fakeClock.addAndGet(1_000_000L);
            awaitBackgroundProgress(coordinator, before, deadlineNs);
        }

        assertEquals(Stage.GENERATION_READY, coordinator.stage(),
            "Capture should reach GENERATION_READY, got: " + coordinator.stage() + " (" + coordinator.terminalReason() + ")");
        assertTrue(l1CaptureTicks >= 2, "Level-1 capture must span multiple ticks (ticks=" + l1CaptureTicks + ")");
        assertTrue(l2CaptureTicks >= 2, "Level-2 capture must span multiple ticks (ticks=" + l2CaptureTicks + ")");

        SnapshotTerrainSampler stagedSampler = coordinator.validatedGenerationSamplerOrNull();
        assertNotNull(stagedSampler);

        // 对照同步一次性采集，验证指纹与 6 种体素属性 100% 等价
        var syncId = RoadTerrainSnapshotIdentity.of("world-1", "minecraft:overworld", 7L, coords, true, true);
        var syncL1Plan = com.plot.plugin.road.terrain.snapshot.RoadTerrainCapturePlan.planColumns(
            net, coords, cfg, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none());
        var syncL1 = RoadColumnTerrainSnapshot.captureFrom(
            worldThreadOnlyTerrain, coords, syncL1Plan.columnKeys(), syncId,
            RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        var syncL2Plan = com.plot.plugin.road.terrain.snapshot.RoadTerrainCapturePlan.planVolumes(
            net, Map.of(), coords, cfg, syncL1, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none());
        var syncL2 = RoadVolumeTerrainSnapshot.captureFrom(
            worldThreadOnlyTerrain, syncL2Plan.columnRanges(), syncId,
            RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();

        assertEquals(syncL1.identity().contentFingerprint(),
            stagedSampler.columnSnapshot().identity().contentFingerprint(),
            "B2-09: Multi-tick L1 fingerprint must match synchronous capture bit-for-bit");
        assertEquals(syncL2.identity().contentFingerprint(),
            stagedSampler.volumeSnapshot().identity().contentFingerprint(),
            "B2-09: Multi-tick L2 fingerprint must match synchronous capture bit-for-bit");

        // 校验冻结后不可再次推进或重复 seal
        assertThrows(IllegalStateException.class, () ->
            coordinator.activeColumnJobOrNull().sealForBackgroundFingerprint());
        assertThrows(IllegalStateException.class, () ->
            coordinator.activeVolumeJobOrNull().sealForBackgroundFingerprint());
    }

    // =========================================================================
    // 2. 采集过程中动态地形失效、世界/维度切换、区块卸载与取消内存释放
    // =========================================================================

    @Test
    void midCaptureInvalidationWorldSwitchUnloadedChunkAndCancellationReleaseAllMemory() {
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        String projFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(coords);
        RoadNetwork net = RoadNetworkBenchmarkFactory.chainNetwork(4);
        RoadSystemConfig cfg = new RoadSystemConfig("b2-inv");
        TerrainSampler flat = new FlatTerrainSampler(64);
        StepBudgetConfig tinySteps = new StepBudgetConfig(3_000_000L, 64, 3_000_000L, 512);

        // A. 采集中地形世代变化 -> 立即 INVALIDATED 且释放全部预算内存
        AtomicReference<ProductionContext> liveCtx = new AtomicReference<>(
            new ProductionContext("w1", "minecraft:overworld", 10L, projFp));
        RoadTerrainCaptureCoordinator c1 = new RoadTerrainCaptureCoordinator(
            executor, RoadTerrainMemoryBudget.DEFAULT, tinySteps, System::nanoTime);
        c1.startCapture(net, cfg, coords, liveCtx::get, null, true);
        waitUntilStage(c1, flat, Stage.COLUMN_CAPTURING);
        c1.tickWorldCapture(flat, null);
        // 模拟方块破坏导致 terrainEpoch 递增
        liveCtx.set(new ProductionContext("w1", "minecraft:overworld", 11L, projFp));
        c1.tickWorldCapture(flat, null);
        assertEquals(Stage.INVALIDATED, c1.stage());
        assertEquals("地形已变化，请重新生成", c1.userStatusMessage());
        assertNull(c1.validatedGenerationSamplerOrNull());
        assertEquals(0L, c1.activeBudgetSessionOrNull().currentEstimatedBytes(),
            "B2-06: Invalidated capture must release all live budget bytes");

        // B. 采集中维度切换 -> 立即 INVALIDATED
        liveCtx.set(new ProductionContext("w1", "minecraft:overworld", 20L, projFp));
        RoadTerrainCaptureCoordinator c2 = new RoadTerrainCaptureCoordinator(
            executor, RoadTerrainMemoryBudget.DEFAULT, tinySteps, System::nanoTime);
        c2.startCapture(net, cfg, coords, liveCtx::get, null, true);
        waitUntilStage(c2, flat, Stage.COLUMN_CAPTURING);
        liveCtx.set(new ProductionContext("w1", "minecraft:the_nether", 20L, projFp));
        c2.tickWorldCapture(flat, null);
        assertEquals(Stage.INVALIDATED, c2.stage());
        assertNull(c2.validatedGenerationSamplerOrNull());

        // C. 存在未加载区块 -> UNLOADED_CHUNK 终态，绝不发布生成就绪采样器
        TerrainSampler unloadedHalf = new TerrainSampler() {
            @Override public int sampleSurfaceY(Vec2d p) { return 64; }
            @Override public boolean isChunkLoaded(int x, int z) { return x < 16; }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= 64; }
        };
        liveCtx.set(new ProductionContext("w1", "minecraft:overworld", 30L, projFp));
        RoadTerrainCaptureCoordinator c3 = new RoadTerrainCaptureCoordinator(
            executor, RoadTerrainMemoryBudget.DEFAULT, tinySteps, System::nanoTime);
        c3.startCapture(net, cfg, coords, liveCtx::get, null, true);
        driveToTerminalOrReady(c3, unloadedHalf);
        assertEquals(Stage.UNLOADED_CHUNK, c3.stage());
        assertEquals("存在尚未加载的区块", c3.userStatusMessage());
        assertNull(c3.validatedGenerationSamplerOrNull());
        assertEquals(0L, c3.activeBudgetSessionOrNull().currentEstimatedBytes());

        // D. 采集中用户取消 & 新请求替换旧请求
        RoadTerrainCaptureCoordinator c4 = new RoadTerrainCaptureCoordinator(
            executor, RoadTerrainMemoryBudget.DEFAULT, tinySteps, System::nanoTime);
        long seq1 = c4.startCapture(net, cfg, coords, liveCtx::get, null, true);
        waitUntilStage(c4, flat, Stage.COLUMN_CAPTURING);
        long seq2 = c4.startCapture(net, cfg, coords, liveCtx::get, null, true);
        assertTrue(seq2 > seq1);
        c4.cancelCurrent("user-stop");
        assertEquals(Stage.CANCELLED, c4.stage());
        // BEP03: 等待后台 Worker 实际退出并释放计划临时内存后，预算才真正归零
        long c4Deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!c4.isBudgetReleased() && System.nanoTime() < c4Deadline) {
            LockSupport.parkNanos(200_000L);
        }
        assertTrue(c4.isBudgetReleased(), "BEP03: Cancelled capture must release budget after worker exits");
        assertEquals(0L, c4.activeBudgetSessionOrNull().currentEstimatedBytes());

        // E. 超硬预算 -> BUDGET_EXCEEDED + 最小用户反馈文案
        RoadTerrainMemoryBudget tinyBudget = new RoadTerrainMemoryBudget(8_192L, 16_384L);
        RoadTerrainCaptureCoordinator c5 = new RoadTerrainCaptureCoordinator(
            executor, tinyBudget, tinySteps, System::nanoTime);
        c5.startCapture(net, cfg, coords, liveCtx::get, null, true);
        driveToTerminalOrReady(c5, flat);
        assertEquals(Stage.BUDGET_EXCEEDED, c5.stage());
        assertEquals("道路范围过大", c5.userStatusMessage());
        assertNull(c5.validatedGenerationSamplerOrNull());
        assertEquals(0L, c5.activeBudgetSessionOrNull().currentEstimatedBytes());
    }

    // =========================================================================
    // 3. TSF09 / TSF10 / TSF11: 对象同一性、投影交叉校验、COLUMN_READY 专用门禁与严格上下文
    // =========================================================================

    @Test
    void tsf09Tsf10Tsf11EnforceSamplerOwnershipProjectionCrossCheckAndTwoLevelReadiness() {
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        String projFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(coords);
        TerrainSampler flat = new FlatTerrainSampler(64);
        Set<Long> cols = Set.of(RoadColumnTerrainSnapshot.packColumn(0, 0));
        List<ColumnYRange> ranges = List.of(new ColumnYRange(0, 0, 62, 66));

        RoadTerrainSnapshotIdentity idA = RoadTerrainSnapshotIdentity.of(
            "s-A", "minecraft:overworld", 1L, coords, true, true);
        CaptureOutcome<RoadColumnTerrainSnapshot> l1A = RoadColumnTerrainSnapshot.captureFrom(
            flat, coords, cols, idA, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none());
        CaptureOutcome<RoadVolumeTerrainSnapshot> l2A = RoadVolumeTerrainSnapshot.captureFrom(
            flat, ranges, idA, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none());

        // 另一份独立快照实例 B
        CaptureOutcome<RoadColumnTerrainSnapshot> l1B = RoadColumnTerrainSnapshot.captureFrom(
            flat, coords, cols, idA, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none());
        CaptureOutcome<RoadVolumeTerrainSnapshot> l2B = RoadVolumeTerrainSnapshot.captureFrom(
            flat, ranges, idA, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none());

        // TSF09: 校验 Outcome A 但传入持有快照 B 的 Sampler -> 必须拒绝！
        SnapshotTerrainSampler samplerB = SnapshotTerrainSampler.of(coords, l1B.snapshot(), l2B.snapshot());
        ProductionContext validCtx = new ProductionContext("s-A", "minecraft:overworld", 1L, projFp);
        var tsf09Gen = RoadTerrainSnapshotReadiness.evaluateGenerationReady(
            l1A, l2A, samplerB, null, RoadPreviewCancellationToken.none(), validCtx);
        assertFalse(tsf09Gen.isGenerationReady());
        assertEquals(ReadinessStatus.IDENTITY_MISMATCH, tsf09Gen.status());

        var tsf09Col = RoadTerrainSnapshotReadiness.evaluateColumnReady(
            l1A, SnapshotTerrainSampler.columnsOnly(coords, l1B.snapshot()),
            null, RoadPreviewCancellationToken.none(), validCtx);
        assertFalse(tsf09Col.isColumnReady());
        assertEquals(ReadinessStatus.IDENTITY_MISMATCH, tsf09Col.status());

        // TSF10: 快照在 1:1 投影采集，采样器传入 2:1 / 平移投影 -> 构造器必须立即拒绝！
        ICoordinateService scaled2x = SnapshotCoordinateService.uniformScale(2.0);
        assertThrows(IllegalArgumentException.class, () ->
            SnapshotTerrainSampler.columnsOnly(scaled2x, l1A.snapshot()),
            "TSF10: Scale mismatch between frozen coords and snapshot identity must be rejected");
        ICoordinateService translated = new SnapshotCoordinateService(
            new WorldProjectionSnapshot(new WorldViewBounds(100.0, 200.0, 50.0, 150.0), 100f, 1f, 800f, 600f));
        assertThrows(IllegalArgumentException.class, () ->
            SnapshotTerrainSampler.of(translated, l1A.snapshot(), l2A.snapshot()),
            "TSF10: Translation/scale mismatch between frozen coords and snapshot identity must be rejected");

        // TSF11: ProductionContext 不允许 null、空会话或 terrainEpoch <= 0 跳过校验
        SnapshotTerrainSampler samplerA = SnapshotTerrainSampler.of(coords, l1A.snapshot(), l2A.snapshot());
        assertEquals(ReadinessStatus.WORLD_IDENTITY_INVALID,
            RoadTerrainSnapshotReadiness.evaluateGenerationReady(
                l1A, l2A, samplerA, null, RoadPreviewCancellationToken.none(), null).status());
        assertEquals(ReadinessStatus.WORLD_IDENTITY_INVALID,
            RoadTerrainSnapshotReadiness.evaluateGenerationReady(
                l1A, l2A, samplerA, null, RoadPreviewCancellationToken.none(),
                new ProductionContext("s-A", "minecraft:overworld", 0L, projFp)).status());
        assertEquals(ReadinessStatus.PROJECTION_INVALID,
            RoadTerrainSnapshotReadiness.evaluateColumnReady(
                l1A, SnapshotTerrainSampler.columnsOnly(coords, l1A.snapshot()),
                null, RoadPreviewCancellationToken.none(),
                new ProductionContext("s-A", "minecraft:overworld", 1L, "unavailable")).status());

        // TSF11: Coordinator 两级门禁暂停在 COLUMN_READY，显式 beginVolumeStage 后才推进到 GENERATION_READY
        RoadNetwork net = RoadNetworkBenchmarkFactory.chainNetwork(2);
        RoadSystemConfig cfg = new RoadSystemConfig("tsf11");
        RoadTerrainCaptureCoordinator twoStage = new RoadTerrainCaptureCoordinator(executor);
        twoStage.startCapture(net, cfg, coords, () -> validCtx, null, false);
        waitUntilStage(twoStage, flat, Stage.COLUMN_READY);
        assertEquals(Stage.COLUMN_READY, twoStage.stage());
        assertNotNull(twoStage.validatedColumnSamplerOrNull());
        assertNull(twoStage.validatedGenerationSamplerOrNull());

        assertTrue(twoStage.beginVolumeStage(Map.of()));
        driveToTerminalOrReady(twoStage, flat);
        assertEquals(Stage.GENERATION_READY, twoStage.stage());
        assertNotNull(twoStage.validatedGenerationSamplerOrNull());
    }

    private static void waitUntilStage(
            RoadTerrainCaptureCoordinator coordinator, TerrainSampler worldSampler, Stage target) {
        long deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        for (int i = 0; i < 50_000 && coordinator.stage() != target; i++) {
            Stage before = coordinator.stage();
            coordinator.tickWorldCapture(worldSampler, null);
            awaitBackgroundProgress(coordinator, before, deadlineNs);
        }
        assertEquals(target, coordinator.stage(),
            "Expected stage " + target + ", got " + coordinator.stage() + " (" + coordinator.terminalReason() + ")");
    }

    private static void driveToTerminalOrReady(
            RoadTerrainCaptureCoordinator coordinator, TerrainSampler worldSampler) {
        long deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        for (int i = 0; i < 50_000; i++) {
            Stage before = coordinator.stage();
            Stage s = coordinator.tickWorldCapture(worldSampler, null);
            if (s == Stage.GENERATION_READY || s == Stage.CANCELLED || s == Stage.INVALIDATED
                    || s == Stage.UNLOADED_CHUNK || s == Stage.BUDGET_EXCEEDED || s == Stage.FAILED) {
                return;
            }
            awaitBackgroundProgress(coordinator, before, deadlineNs);
        }
    }

    /**
     * Background L1/L2 planning runs on the async worker. Under parallel Gradle forks,
     * {@link Thread#yield()} alone can burn the wait loop before the worker finishes.
     * Park briefly while still in a planning/validating stage so deliveries can arrive.
     */
    private static void awaitBackgroundProgress(
            RoadTerrainCaptureCoordinator coordinator, Stage before, long deadlineNs) {
        if (System.nanoTime() > deadlineNs) {
            return;
        }
        Stage after = coordinator.stage();
        if (after != before) {
            return;
        }
        if (after == Stage.COLUMN_PLANNING
                || after == Stage.COLUMN_VALIDATING
                || after == Stage.VOLUME_PLANNING
                || after == Stage.VOLUME_VALIDATING
                || after == Stage.PENDING) {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(2));
        } else {
            Thread.yield();
        }
    }
}
