package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.core.context.ApplicationContext;
import com.plot.core.geometry.WorldCoordinateUtils;
import com.plot.core.context.PluginContext;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.async.RoadPreviewRequest;
import com.plot.plugin.road.async.RoadPreviewRequestValidity;
import com.plot.plugin.road.manager.RoadPreviewManager;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.plugin.road.terrain.snapshot.IncompleteTerrainSnapshotException;
import com.plot.plugin.road.terrain.snapshot.IncompleteTerrainSnapshotException.Reason;
import com.plot.plugin.road.terrain.snapshot.RoadColumnTerrainSnapshot;
import com.plot.plugin.road.terrain.snapshot.RoadColumnTerrainSnapshot.ColumnState;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCapturePlan;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.BudgetStatus;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.CaptureOutcome;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.CaptureStatus;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotIdentity;
import com.plot.plugin.road.terrain.snapshot.RoadVolumeTerrainSnapshot;
import com.plot.plugin.road.terrain.snapshot.RoadVolumeTerrainSnapshot.ColumnYRange;
import com.plot.plugin.road.terrain.snapshot.SnapshotTerrainSampler;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.4.2B.1 (B.1-01–B.1-07 & APB12) 不可变地形快照基础设施与采样契约专项验收测试。
 */
class Phase2642B1TerrainSnapshotFoundationsTest {

    @BeforeEach
    void setUp() {
        RoadCorridorTerrainPrefetch.clear();
    }

    @AfterEach
    void tearDown() {
        RoadCorridorTerrainPrefetch.clear();
    }

    // =========================================================================
    // 1. 全量 TerrainSampler 语义等价 + 独立 8-bit VoxelFlags（流体/含水/重力/装饰/障碍）
    // =========================================================================

    @Test
    void snapshotMatchesAllTerrainSamplerAttributesAndPreservesIndependentVoxelFlags() {
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        SyntheticTerrain source = new SyntheticTerrain(coords, -64, 320);

        // (0, 0): 正常地面 y=64，无水面，柱顶 y=68（树冠）
        source.setColumn(0, 0, true, OptionalInt.of(64), OptionalInt.empty(), 68);
        // (1, 0): 河谷地面 y=58，裸露水面 y=63，柱顶 y=63
        source.setColumn(1, 0, true, OptionalInt.of(58), OptionalInt.of(63), 63);
        // (2, 0): 已知无地面（虚空列，区块已加载）
        source.setColumn(2, 0, true, OptionalInt.empty(), OptionalInt.empty(), 64);
        // (3, 0): 未加载区块
        source.setColumn(3, 0, false, OptionalInt.empty(), OptionalInt.empty(), 64);

        // 独立 6 种 3D 标志组合（验证互不推导）：
        // (0, 64, 0): 实心 + 施工障碍 + 电线障碍
        source.setVoxel(0, 64, 0, true, false, false, false, true, true);
        // (0, 65, 0): 已知空气（全部 false）
        source.setVoxel(0, 65, 0, false, false, false, false, false, false);
        // (0, 66, 0): 可清理自然装饰（非实心、非施工障碍）
        source.setVoxel(0, 66, 0, false, false, false, true, false, false);
        // (0, 67, 0): 重力块（沙子/沙砾，实心 + 重力 + 施工障碍）
        source.setVoxel(0, 67, 0, true, false, true, false, true, false);
        // (1, 62, 0): 纯流体（水，非实心）
        source.setVoxel(1, 62, 0, false, true, false, false, false, false);
        // (1, 63, 0): 含水方块（实心 + 流体同时为 true！）
        source.setVoxel(1, 63, 0, true, true, false, false, true, false);
        // (1, 64, 0): 仅施工体积障碍（非实心、非装饰）
        source.setVoxel(1, 64, 0, false, false, false, false, true, false);
        // (1, 65, 0): 仅电线障碍
        source.setVoxel(1, 65, 0, false, false, false, false, false, true);

        Set<Long> columns = Set.of(
            RoadColumnTerrainSnapshot.packColumn(0, 0),
            RoadColumnTerrainSnapshot.packColumn(1, 0),
            RoadColumnTerrainSnapshot.packColumn(2, 0),
            RoadColumnTerrainSnapshot.packColumn(3, 0));
        List<ColumnYRange> volumeRanges = List.of(
            new ColumnYRange(0, 0, 63, 68),
            new ColumnYRange(1, 0, 61, 66),
            new ColumnYRange(3, 0, 63, 65));

        RoadTerrainSnapshotIdentity id = RoadTerrainSnapshotIdentity.of(
            "session-1", "minecraft:overworld", 42L, coords, true, true);
        CaptureOutcome<RoadColumnTerrainSnapshot> colOut = RoadColumnTerrainSnapshot.captureFrom(
            source, coords, columns, id, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none());
        CaptureOutcome<RoadVolumeTerrainSnapshot> volOut = RoadVolumeTerrainSnapshot.captureFrom(
            source, volumeRanges, id, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none());

        assertTrue(colOut.isComplete());
        assertTrue(volOut.isComplete());
        SnapshotTerrainSampler snap = SnapshotTerrainSampler.of(coords, colOut.snapshot(), volOut.snapshot());

        // 世界高度边界一致
        assertEquals(source.worldBottomY(), snap.worldBottomY());
        assertEquals(source.worldTopExclusiveY(), snap.worldTopExclusiveY());

        // Level-1 列级查询完全等价，且区分 KNOWN_NO_GROUND 与 UNLOADED_CHUNK
        assertEquals(ColumnState.KNOWN_GROUND, colOut.snapshot().columnState(0, 0));
        assertEquals(ColumnState.KNOWN_GROUND, colOut.snapshot().columnState(1, 0));
        assertEquals(ColumnState.KNOWN_NO_GROUND, colOut.snapshot().columnState(2, 0));
        assertEquals(ColumnState.UNLOADED_CHUNK, colOut.snapshot().columnState(3, 0));

        for (int x = 0; x <= 2; x++) {
            Vec2d p = new Vec2d(x, 0);
            assertEquals(source.isChunkLoaded(x, 0), snap.isChunkLoaded(x, 0), "isChunkLoaded x=" + x);
            assertEquals(source.isChunkLoaded(p), snap.isChunkLoaded(p), "isChunkLoaded(Vec2d) x=" + x);
            assertEquals(source.sampleSurfaceY(p), snap.sampleSurfaceY(p), "sampleSurfaceY x=" + x);
            assertEquals(source.sampleLoadedSurfaceY(p), snap.sampleLoadedSurfaceY(p), "sampleLoadedSurfaceY x=" + x);
            assertEquals(source.findExposedWaterSurface(p), snap.findExposedWaterSurface(p), "water x=" + x);
            assertEquals(source.sampleColumnTopY(p), snap.sampleColumnTopY(p), "columnTopY x=" + x);
        }
        // TSF01: 未加载区块 (3, 0) 保留 isChunkLoaded == false，其他查询一律 fail-closed 抛 UNLOADED_CHUNK
        assertFalse(snap.isChunkLoaded(3, 0));
        assertFalse(snap.isChunkLoaded(new Vec2d(3, 0)));
        assertEquals(Reason.UNLOADED_CHUNK,
            assertThrows(IncompleteTerrainSnapshotException.class, () -> snap.sampleSurfaceY(new Vec2d(3, 0))).reason());
        assertEquals(Reason.UNLOADED_CHUNK,
            assertThrows(IncompleteTerrainSnapshotException.class, () -> snap.sampleLoadedSurfaceY(new Vec2d(3, 0))).reason());
        assertEquals(Reason.UNLOADED_CHUNK,
            assertThrows(IncompleteTerrainSnapshotException.class, () -> snap.findExposedWaterSurface(new Vec2d(3, 0))).reason());
        assertEquals(Reason.UNLOADED_CHUNK,
            assertThrows(IncompleteTerrainSnapshotException.class, () -> snap.sampleColumnTopY(new Vec2d(3, 0))).reason());

        // 横断面默认方法也走快照并等价（切向 (0,1) -> 法向 (-1,0)/(+1,0)，探测 (0,0)/(1,0)/(2,0)）
        assertEquals(
            source.sampleCrossSectionGroundY(new Vec2d(1, 0), new Vec2d(0, 1), 1.0),
            snap.sampleCrossSectionGroundY(new Vec2d(1, 0), new Vec2d(0, 1), 1.0));
        assertEquals(
            source.sampleLoadedCrossSectionGroundY(new Vec2d(1, 0), new Vec2d(0, 1), 1.0),
            snap.sampleLoadedCrossSectionGroundY(new Vec2d(1, 0), new Vec2d(0, 1), 1.0));

        // Level-2 六个独立 3D 标志完全等价
        for (int x : new int[] { 0, 1 }) {
            for (int y = 63; y <= 66; y++) {
                assertEquals(source.isSolidBlock(x, y, 0), snap.isSolidBlock(x, y, 0), "solid " + x + "," + y);
                assertEquals(source.isFluidBlock(x, y, 0), snap.isFluidBlock(x, y, 0), "fluid " + x + "," + y);
                assertEquals(source.isGravityAffectedBlock(x, y, 0), snap.isGravityAffectedBlock(x, y, 0), "gravity " + x + "," + y);
                assertEquals(source.isRoadClearableDecoration(x, y, 0), snap.isRoadClearableDecoration(x, y, 0), "deco " + x + "," + y);
                assertEquals(source.isConstructionVolumeObstruction(x, y, 0), snap.isConstructionVolumeObstruction(x, y, 0), "obst " + x + "," + y);
                assertEquals(source.isWireObstruction(x, y, 0), snap.isWireObstruction(x, y, 0), "wire " + x + "," + y);
            }
        }
        // 含水方块（1, 63, 0）同时具备实心与流体
        assertTrue(snap.isSolidBlock(1, 63, 0));
        assertTrue(snap.isFluidBlock(1, 63, 0));
        // 重力块（0, 67, 0）
        assertTrue(snap.isGravityAffectedBlock(0, 67, 0));
        // 已知空气（0, 65, 0）返回 false 且不抛异常
        assertFalse(snap.isSolidBlock(0, 65, 0));
        assertFalse(snap.isFluidBlock(0, 65, 0));
        // TSF01: 未加载区块（3, 64, 0）3D 查询一律抛 UNLOADED_CHUNK（绝不伪装成空气/无障碍），且快照降级为不完整
        assertEquals(Reason.UNLOADED_CHUNK,
            assertThrows(IncompleteTerrainSnapshotException.class, () -> snap.isSolidBlock(3, 64, 0)).reason());
        assertEquals(Reason.UNLOADED_CHUNK,
            assertThrows(IncompleteTerrainSnapshotException.class, () -> snap.isFluidBlock(3, 64, 0)).reason());
        assertEquals(Reason.UNLOADED_CHUNK,
            assertThrows(IncompleteTerrainSnapshotException.class, () -> snap.isGravityAffectedBlock(3, 64, 0)).reason());
        assertEquals(Reason.UNLOADED_CHUNK,
            assertThrows(IncompleteTerrainSnapshotException.class, () -> snap.isConstructionVolumeObstruction(3, 64, 0)).reason());
        assertFalse(colOut.isCoverageComplete());
        assertFalse(volOut.isCoverageComplete());
        assertFalse(colOut.snapshot().identity().coverageComplete());
        assertNull(snap.incrementalCacheTerrainIdentity(),
            "Snapshot containing unloaded chunks must never claim trusted incremental cache identity");
    }

    // =========================================================================
    // 2. Fail-Closed：空气 vs 未捕获 vs Y 越界 vs 缺少 Level-2 vs 失效
    // =========================================================================

    @Test
    void uncapturedOutOfRangeMissingVolumeAndInvalidatedQueriesFailClosed() {
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        SyntheticTerrain source = new SyntheticTerrain(coords, -128, 512);
        source.setColumn(0, 0, true, OptionalInt.of(64), OptionalInt.empty(), 64);
        source.setVoxel(0, 65, 0, false, false, false, false, false, false);

        RoadTerrainSnapshotIdentity id = RoadTerrainSnapshotIdentity.of(
            "session-2", "minecraft:overworld", 7L, coords, true, true).withIncrementalCacheOptIn(true);
        RoadColumnTerrainSnapshot colSnap = RoadColumnTerrainSnapshot.captureFrom(
            source, coords, Set.of(RoadColumnTerrainSnapshot.packColumn(0, 0)),
            id, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        RoadVolumeTerrainSnapshot volSnap = RoadVolumeTerrainSnapshot.captureFrom(
            source, List.of(new ColumnYRange(0, 0, 64, 66)),
            id, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();

        // 自定义非标准世界高度 [-128, 512)
        SnapshotTerrainSampler snap = SnapshotTerrainSampler.of(coords, colSnap, volSnap);
        assertEquals(-128, snap.worldBottomY());
        assertEquals(512, snap.worldTopExclusiveY());

        // 已捕获空气返回 false
        assertFalse(snap.isSolidBlock(0, 65, 0));

        // 未捕获列必须抛 UNCAPTURED（绝不静默返回 DEFAULT_SEA_LEVEL）
        IncompleteTerrainSnapshotException colMiss = assertThrows(
            IncompleteTerrainSnapshotException.class,
            () -> snap.sampleSurfaceY(new Vec2d(99, 99)));
        assertEquals(Reason.UNCAPTURED, colMiss.reason());

        IncompleteTerrainSnapshotException loadedMiss = assertThrows(
            IncompleteTerrainSnapshotException.class,
            () -> snap.isChunkLoaded(99, 99));
        assertEquals(Reason.UNCAPTURED, loadedMiss.reason());

        // 未捕获体素必须抛 UNCAPTURED（区别于已知空气）
        IncompleteTerrainSnapshotException voxMiss = assertThrows(
            IncompleteTerrainSnapshotException.class,
            () -> snap.isSolidBlock(0, 80, 0));
        assertEquals(Reason.UNCAPTURED, voxMiss.reason());

        // 世界高度越界必须抛 OUT_OF_RANGE
        IncompleteTerrainSnapshotException belowBottom = assertThrows(
            IncompleteTerrainSnapshotException.class,
            () -> snap.isSolidBlock(0, -129, 0));
        assertEquals(Reason.OUT_OF_RANGE, belowBottom.reason());

        IncompleteTerrainSnapshotException atTop = assertThrows(
            IncompleteTerrainSnapshotException.class,
            () -> snap.isFluidBlock(0, 512, 0));
        assertEquals(Reason.OUT_OF_RANGE, atTop.reason());

        // 仅 Level-1 时查 3D 体素必须抛 VOLUME_SNAPSHOT_MISSING
        SnapshotTerrainSampler colsOnly = SnapshotTerrainSampler.columnsOnly(coords, colSnap);
        IncompleteTerrainSnapshotException noVol = assertThrows(
            IncompleteTerrainSnapshotException.class,
            () -> colsOnly.isGravityAffectedBlock(0, 65, 0));
        assertEquals(Reason.VOLUME_SNAPSHOT_MISSING, noVol.reason());

        // 显式失效后所有查询均抛 INVALIDATED 且增量缓存身份返回 null
        assertNotNull(snap.incrementalCacheTerrainIdentity());
        snap.invalidate();
        assertNull(snap.incrementalCacheTerrainIdentity());
        IncompleteTerrainSnapshotException afterInvCol = assertThrows(
            IncompleteTerrainSnapshotException.class,
            () -> snap.sampleSurfaceY(new Vec2d(0, 0)));
        assertEquals(Reason.INVALIDATED, afterInvCol.reason());
        IncompleteTerrainSnapshotException afterInvVox = assertThrows(
            IncompleteTerrainSnapshotException.class,
            () -> snap.isSolidBlock(0, 65, 0));
        assertEquals(Reason.INVALIDATED, afterInvVox.reason());
    }

    // =========================================================================
    // 3. 负坐标、跨区块边界、冻结非单位缩放投影、捕获后源变更隔离
    // =========================================================================

    @Test
    void negativeCoordinatesCrossChunkBoundariesNonUnitScaleAndPostCaptureMutationIsolation() {
        // 非单位缩放 2.0：画布 (x, z) -> 世界 (2x, 2z)
        ICoordinateService scaledCoords = SnapshotCoordinateService.uniformScale(2.0);
        SyntheticTerrain source = new SyntheticTerrain(scaledCoords, -64, 320);

        int[] xs = { -33, -17, -16, -1, 0, 15, 16, 31 };
        int[] zs = { -17, -16, -1, 0, 15, 16 };
        Set<Long> colKeys = new LinkedHashSet<>();
        List<ColumnYRange> volRanges = new ArrayList<>();
        for (int wx : xs) {
            for (int wz : zs) {
                int ground = -32 + Math.floorMod(wx * 7 + wz * 3, 96);
                source.setColumn(wx, wz, true, OptionalInt.of(ground), OptionalInt.empty(), ground + 2);
                source.setVoxel(wx, -17, wz, true, false, false, false, true, false);
                source.setVoxel(wx, -16, wz, false, true, false, false, false, false);
                source.setVoxel(wx, -1, wz, false, false, true, false, false, false);
                source.setVoxel(wx, 0, wz, false, false, false, true, false, false);
                colKeys.add(RoadColumnTerrainSnapshot.packColumn(wx, wz));
                volRanges.add(new ColumnYRange(wx, wz, -17, 1));
            }
        }

        RoadTerrainSnapshotIdentity id = RoadTerrainSnapshotIdentity.of(
            "scaled-session", "minecraft:overworld", 9L, scaledCoords, true, true);
        RoadColumnTerrainSnapshot colSnap = RoadColumnTerrainSnapshot.captureFrom(
            source, scaledCoords, colKeys, id, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        RoadVolumeTerrainSnapshot volSnap = RoadVolumeTerrainSnapshot.captureFrom(
            source, volRanges, id, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        SnapshotTerrainSampler snap = SnapshotTerrainSampler.of(scaledCoords, colSnap, volSnap);

        // 捕获后疯狂修改底层源地形：快照结果必须完全不受影响！
        for (int wx : xs) {
            for (int wz : zs) {
                source.setColumn(wx, wz, true, OptionalInt.of(200), OptionalInt.of(205), 210);
                source.setVoxel(wx, -17, wz, false, false, false, false, false, false);
                source.setVoxel(wx, -16, wz, true, false, false, false, false, false);
            }
        }

        for (int wx : xs) {
            for (int wz : zs) {
                int expectedGround = -32 + Math.floorMod(wx * 7 + wz * 3, 96);
                // 含非整数画布坐标：wx/2.0 + 0.1 -> 乘 2.0 为 wx + 0.2 -> Math.round 回 wx
                Vec2d nonIntCanvas = new Vec2d(wx / 2.0 + 0.1, wz / 2.0 - 0.1);
                assertEquals(expectedGround, snap.sampleSurfaceY(nonIntCanvas),
                    "Scaled negative/cross-chunk surface mismatch at (" + wx + "," + wz + ")");
                assertEquals(OptionalInt.of(expectedGround), snap.sampleLoadedSurfaceY(nonIntCanvas));
                assertEquals(expectedGround + 2, snap.sampleColumnTopY(nonIntCanvas));
                assertTrue(snap.isSolidBlock(wx, -17, wz));
                assertTrue(snap.isFluidBlock(wx, -16, wz));
                assertTrue(snap.isGravityAffectedBlock(wx, -1, wz));
                assertTrue(snap.isRoadClearableDecoration(wx, 0, wz));
            }
        }
    }

    // =========================================================================
    // 4. 后台线程零实时 World 读取负向断言
    // =========================================================================

    @Test
    void backgroundWorkerReadsSnapshotWithZeroLiveWorldAccess() throws Exception {
        Thread mainThread = Thread.currentThread();
        AtomicInteger mainThreadSamples = new AtomicInteger();
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;

        TerrainSampler mainThreadOnlySource = new TerrainSampler() {
            private void assertMainThread() {
                assertSame(mainThread, Thread.currentThread(),
                    "Live TerrainSampler must NEVER be accessed from background thread!");
                mainThreadSamples.incrementAndGet();
            }

            @Override
            public int sampleSurfaceY(Vec2d planPoint) {
                assertMainThread();
                return 64;
            }

            @Override
            public OptionalInt sampleLoadedSurfaceY(Vec2d planPoint) {
                assertMainThread();
                return OptionalInt.of(64);
            }

            @Override
            public OptionalInt findExposedWaterSurface(Vec2d planPoint) {
                assertMainThread();
                return OptionalInt.empty();
            }

            @Override
            public int sampleColumnTopY(Vec2d planPoint) {
                assertMainThread();
                return 66;
            }

            @Override
            public boolean isChunkLoaded(int worldX, int worldZ) {
                assertMainThread();
                return true;
            }

            @Override
            public boolean isSolidBlock(int worldX, int y, int worldZ) {
                assertMainThread();
                return y <= 64;
            }

            @Override
            public boolean isFluidBlock(int worldX, int y, int worldZ) {
                assertMainThread();
                return false;
            }

            @Override
            public boolean isGravityAffectedBlock(int worldX, int y, int worldZ) {
                assertMainThread();
                return y == 64;
            }

            @Override
            public boolean isRoadClearableDecoration(int worldX, int y, int worldZ) {
                assertMainThread();
                return y == 65;
            }

            @Override
            public boolean isConstructionVolumeObstruction(int worldX, int y, int worldZ) {
                assertMainThread();
                return y <= 64;
            }

            @Override
            public boolean isWireObstruction(int worldX, int y, int worldZ) {
                assertMainThread();
                return false;
            }
        };

        Set<Long> cols = new LinkedHashSet<>();
        List<ColumnYRange> ranges = new ArrayList<>();
        for (int x = -8; x <= 8; x++) {
            cols.add(RoadColumnTerrainSnapshot.packColumn(x, 0));
            ranges.add(new ColumnYRange(x, 0, 60, 68));
        }

        RoadTerrainSnapshotIdentity id = RoadTerrainSnapshotIdentity.of(
            "worker-session", "minecraft:overworld", 100L, coords, true, true);
        RoadColumnTerrainSnapshot colSnap = RoadColumnTerrainSnapshot.captureFrom(
            mainThreadOnlySource, coords, cols, id, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        RoadVolumeTerrainSnapshot volSnap = RoadVolumeTerrainSnapshot.captureFrom(
            mainThreadOnlySource, ranges, id, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        SnapshotTerrainSampler snap = SnapshotTerrainSampler.of(coords, colSnap, volSnap);

        int countAfterCapture = mainThreadSamples.get();
        assertTrue(countAfterCapture > 0);

        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            Future<?> fut = worker.submit(() -> {
                assertNotSame(mainThread, Thread.currentThread());
                for (int x = -8; x <= 8; x++) {
                    assertEquals(64, snap.sampleSurfaceY(new Vec2d(x, 0)));
                    assertEquals(OptionalInt.of(64), snap.sampleLoadedSurfaceY(new Vec2d(x, 0)));
                    assertTrue(snap.isSolidBlock(x, 64, 0));
                    assertTrue(snap.isGravityAffectedBlock(x, 64, 0));
                    assertTrue(snap.isRoadClearableDecoration(x, 65, 0));
                    assertFalse(snap.isSolidBlock(x, 66, 0));
                }
            });
            fut.get(5, TimeUnit.SECONDS);
        } finally {
            worker.shutdownNow();
        }

        assertEquals(countAfterCapture, mainThreadSamples.get(),
            "Background queries on SnapshotTerrainSampler must perform zero live TerrainSampler reads");
    }

    // =========================================================================
    // 5. 快照身份与增量缓存可信门禁（B.1-06）
    // =========================================================================

    @Test
    void snapshotIdentityTrustContractGatesIncrementalCacheIdentity() {
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        SyntheticTerrain source = new SyntheticTerrain(coords, -64, 320);
        source.setColumn(0, 0, true, OptionalInt.of(64), OptionalInt.empty(), 64);

        RoadTerrainSnapshotIdentity defaultDisabled = RoadTerrainSnapshotIdentity.of(
            "world-A", "minecraft:overworld", 5L, coords, true, true);
        // TSF03: 默认禁用增量缓存身份，除非显式 opt-in
        assertNull(defaultDisabled.incrementalCacheTerrainIdentityOrNull(),
            "TSF03: Incremental cache identity must be disabled by default until production invalidation gate is ready");

        RoadTerrainSnapshotIdentity trustedComplete = defaultDisabled.withIncrementalCacheOptIn(true);
        RoadTerrainSnapshotIdentity incomplete = RoadTerrainSnapshotIdentity.of(
            "world-A", "minecraft:overworld", 5L, coords, false, true).withIncrementalCacheOptIn(true);
        RoadTerrainSnapshotIdentity untrusted = RoadTerrainSnapshotIdentity.of(
            "world-A", "minecraft:overworld", 5L, coords, true, false).withIncrementalCacheOptIn(true);
        RoadTerrainSnapshotIdentity blankSession = RoadTerrainSnapshotIdentity.of(
            "   ", "minecraft:overworld", 5L, coords, true, true).withIncrementalCacheOptIn(true);

        assertNotNull(trustedComplete.incrementalCacheTerrainIdentityOrNull());
        assertNull(incomplete.incrementalCacheTerrainIdentityOrNull());
        assertNull(untrusted.incrementalCacheTerrainIdentityOrNull());
        assertNull(blankSession.incrementalCacheTerrainIdentityOrNull());

        Set<Long> cols = Set.of(RoadColumnTerrainSnapshot.packColumn(0, 0));
        SnapshotTerrainSampler sTrusted = SnapshotTerrainSampler.columnsOnly(coords,
            RoadColumnTerrainSnapshot.captureFrom(source, coords, cols, trustedComplete,
                RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot());
        SnapshotTerrainSampler sIncomplete = SnapshotTerrainSampler.columnsOnly(coords,
            RoadColumnTerrainSnapshot.captureFrom(source, coords, cols, incomplete,
                RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot());
        SnapshotTerrainSampler sUntrusted = SnapshotTerrainSampler.columnsOnly(coords,
            RoadColumnTerrainSnapshot.captureFrom(source, coords, cols, untrusted,
                RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot());

        assertNotNull(sTrusted.incrementalCacheTerrainIdentity());
        assertNull(sIncomplete.incrementalCacheTerrainIdentity());
        assertNull(sUntrusted.incrementalCacheTerrainIdentity());

        // 不同投影指纹必须产生不同缓存身份
        ICoordinateService scaled = SnapshotCoordinateService.uniformScale(2.0);
        RoadTerrainSnapshotIdentity scaledId = RoadTerrainSnapshotIdentity.of(
            "world-A", "minecraft:overworld", 5L, scaled, true, true).withIncrementalCacheOptIn(true);
        assertNotEquals(
            trustedComplete.incrementalCacheTerrainIdentityOrNull(),
            scaledId.incrementalCacheTerrainIdentityOrNull());
    }

    // =========================================================================
    // 6. 硬内存预算超限返回显式 BUDGET_EXCEEDED，绝不静默截断快照（B.1-07）
    // =========================================================================

    @Test
    void hardMemoryBudgetOverflowReturnsBudgetExceededWithoutTruncatedSnapshot() {
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        SyntheticTerrain source = new SyntheticTerrain(coords, -64, 320);

        // 仅允许 1 个瓦片/段的极小预算，强制触发超限
        RoadTerrainMemoryBudget tinyBudget = new RoadTerrainMemoryBudget(4096L, 6000L);
        Set<Long> manyChunkCols = new LinkedHashSet<>();
        List<ColumnYRange> manySections = new ArrayList<>();
        for (int c = 0; c < 10; c++) {
            int wx = c * 16;
            source.setColumn(wx, 0, true, OptionalInt.of(64), OptionalInt.empty(), 64);
            manyChunkCols.add(RoadColumnTerrainSnapshot.packColumn(wx, 0));
            manySections.add(new ColumnYRange(wx, 0, 60, 70));
        }

        RoadTerrainSnapshotIdentity id = RoadTerrainSnapshotIdentity.of(
            "budget-session", "minecraft:overworld", 1L, coords, true, true);

        CaptureOutcome<RoadColumnTerrainSnapshot> colOut = RoadColumnTerrainSnapshot.captureFrom(
            source, coords, manyChunkCols, id, tinyBudget, RoadPreviewCancellationToken.none());
        assertEquals(CaptureStatus.BUDGET_EXCEEDED, colOut.status());
        assertEquals(BudgetStatus.HARD_EXCEEDED, colOut.budgetStatus());
        assertNull(colOut.snapshot(), "BUDGET_EXCEEDED must never return a truncated Level-1 snapshot");
        assertTrue(colOut.estimatedBytes() > tinyBudget.hardBudgetBytes());

        CaptureOutcome<RoadVolumeTerrainSnapshot> volOut = RoadVolumeTerrainSnapshot.captureFrom(
            source, manySections, id, tinyBudget, RoadPreviewCancellationToken.none());
        assertEquals(CaptureStatus.BUDGET_EXCEEDED, volOut.status());
        assertEquals(BudgetStatus.HARD_EXCEEDED, volOut.budgetStatus());
        assertNull(volOut.snapshot(), "BUDGET_EXCEEDED must never return a truncated Level-2 snapshot");
        assertTrue(volOut.estimatedBytes() > tinyBudget.hardBudgetBytes());
    }

    // =========================================================================
    // 7. 稀疏走廊规划器不退化为全局 AABB（B.1-05）
    // =========================================================================

    @Test
    void sparseCorridorPlanIsStrictlySparserThanWholeNetworkAabb() {
        // 构造 L 形长路网：(0,0) -> (320,0) -> (320,320)。臂长需足够大，使 AABB∝L²、走廊∝L
        // 在默认半宽/放坡/结构裕度下仍稳过 10×（200 臂长时稀疏比已贴到 ~9.97×）。
        RoadNetwork net = new RoadNetwork();
        var road = net.createRoad("l-corridor");
        var n0 = net.createNode(new Vec2d(0, 0));
        var n1 = net.createNode(new Vec2d(320, 0));
        var n2 = net.createNode(new Vec2d(320, 320));
        net.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), road.getId());
        net.createEdge(n1.getId(), n2.getId(), List.of(n1.getPosition(), n2.getPosition()), road.getId());

        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        RoadSystemConfig cfg = new RoadSystemConfig("road-system");
        RoadTerrainCapturePlan.ColumnCapturePlan colPlan = RoadTerrainCapturePlan.planColumns(
            net, coords, cfg, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none());

        assertTrue(colPlan.columnCount() > 0);
        assertTrue(colPlan.columnCount() < colPlan.wholeNetworkAabbColumns() / 2,
            "Sparse L-corridor columns (" + colPlan.columnCount()
                + ") must be much smaller than whole-network AABB (" + colPlan.wholeNetworkAabbColumns() + ")");

        RoadTerrainCapturePlan.VolumeCapturePlan volPlan = RoadTerrainCapturePlan.planVolumes(
            net, Map.of(n0.getId(), 64, n1.getId(), 64, n2.getId(), 64),
            coords, cfg, null, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none());

        assertTrue(volPlan.plannedVoxelCount() > 0);
        assertTrue(volPlan.estimatedBytes() * 10L < volPlan.wholeNetworkAabbEstimatedBytes(),
            "Sparse 3D volume bytes (" + volPlan.estimatedBytes()
                + ") must be at least 10x smaller than whole-network AABB ("
                + volPlan.wholeNetworkAabbEstimatedBytes() + ")");
        assertEquals(BudgetStatus.WITHIN_SOFT, volPlan.budgetStatus());
    }

    // =========================================================================
    // 8. APB12: markBuildPreviewStalePreservingProfile 统一推进 networkEditVersion
    // =========================================================================

    @Test
    void apb12MarkBuildPreviewStalePreservingProfileAdvancesNetworkEditVersionAndInvalidatesOldRequest() throws Exception {
        RoadNetwork net = new RoadNetwork();
        RoadSystemConfig cfg = new RoadSystemConfig("road-system");
        RoadPreviewManager manager = new RoadPreviewManager(
            new com.plot.plugin.road.manager.RoadProjectStatus(),
            PluginContext.from(ApplicationContext.getInstance()));

        Field editVersionField = RoadPreviewManager.class.getDeclaredField("networkEditVersion");
        editVersionField.setAccessible(true);
        Field activeReqField = RoadPreviewManager.class.getDeclaredField("activePreviewRequest");
        activeReqField.setAccessible(true);

        long v0 = editVersionField.getLong(manager);
        RoadPreviewRequest oldReq = RoadPreviewRequest.capture(
            1L, net, cfg, SnapshotCoordinateService.uniformScale(1.0),
            "proj-1", v0, "s1", 1L, 0L, false);
        activeReqField.set(manager, oldReq);

        manager.markBuildPreviewStalePreservingProfile();

        long v1 = editVersionField.getLong(manager);
        assertTrue(v1 > v0, "APB12: markBuildPreviewStalePreservingProfile must advance networkEditVersion");
        assertNull(activeReqField.get(manager),
            "APB12: markBuildPreviewStalePreservingProfile must clear activePreviewRequest");
        RoadPreviewRequestValidity.CurrentContext afterCtx = new RoadPreviewRequestValidity.CurrentContext(
            oldReq.requestId(), 1L, "proj-1", v1,
            oldReq.configVersionFingerprint(), oldReq.projectionVersionFingerprint(), "s1", 1L);
        assertFalse(
            RoadPreviewRequestValidity.validate(oldReq, afterCtx).valid(),
            "APB12: old preview request must fail validity check after markBuildPreviewStalePreservingProfile");
    }

    // =========================================================================
    // 合成测试用可变 TerrainSampler（用于全面等价性与变更隔离测试）
    // =========================================================================

    private static final class SyntheticTerrain implements TerrainSampler {
        private final ICoordinateService coords;
        private final int bottomY;
        private final int topExclusiveY;
        private final Map<Long, ColumnRecord> columns = new HashMap<>();
        private final Map<BlockPos, byte[]> voxels = new HashMap<>();

        private record ColumnRecord(boolean loaded, OptionalInt ground, OptionalInt water, int topY) {
        }

        SyntheticTerrain(ICoordinateService coords, int bottomY, int topExclusiveY) {
            this.coords = coords;
            this.bottomY = bottomY;
            this.topExclusiveY = topExclusiveY;
        }

        void setColumn(int wx, int wz, boolean loaded, OptionalInt ground, OptionalInt water, int topY) {
            columns.put(RoadColumnTerrainSnapshot.packColumn(wx, wz), new ColumnRecord(loaded, ground, water, topY));
        }

        void setVoxel(int wx, int y, int wz,
                boolean solid, boolean fluid, boolean gravity, boolean deco, boolean obst, boolean wire) {
            byte flags = 0;
            if (solid) flags |= RoadVolumeTerrainSnapshot.FLAG_ENGINEERING_SOLID;
            if (fluid) flags |= RoadVolumeTerrainSnapshot.FLAG_FLUID;
            if (gravity) flags |= RoadVolumeTerrainSnapshot.FLAG_GRAVITY;
            if (deco) flags |= RoadVolumeTerrainSnapshot.FLAG_DECORATION;
            if (obst) flags |= RoadVolumeTerrainSnapshot.FLAG_CONSTRUCTION_OBSTRUCTION;
            if (wire) flags |= RoadVolumeTerrainSnapshot.FLAG_WIRE_OBSTRUCTION;
            voxels.put(new BlockPos(wx, y, wz), new byte[] { flags });
        }

        private ColumnRecord col(Vec2d planPoint) {
            BlockPos bp = WorldCoordinateUtils.canvasToBlockXZ(planPoint, coords);
            return columns.getOrDefault(
                RoadColumnTerrainSnapshot.packColumn(bp.getX(), bp.getZ()),
                new ColumnRecord(true, OptionalInt.of(64), OptionalInt.empty(), 64));
        }

        private boolean flag(int wx, int y, int wz, byte mask) {
            ColumnRecord c = columns.get(RoadColumnTerrainSnapshot.packColumn(wx, wz));
            if (c != null && !c.loaded()) {
                return false;
            }
            byte[] arr = voxels.get(new BlockPos(wx, y, wz));
            return arr != null && (arr[0] & mask) != 0;
        }

        @Override
        public int worldBottomY() {
            return bottomY;
        }

        @Override
        public int worldTopExclusiveY() {
            return topExclusiveY;
        }

        @Override
        public int sampleSurfaceY(Vec2d planPoint) {
            ColumnRecord c = col(planPoint);
            if (!c.loaded()) return DEFAULT_SEA_LEVEL;
            return c.ground().orElse(DEFAULT_SEA_LEVEL);
        }

        @Override
        public OptionalInt sampleLoadedSurfaceY(Vec2d planPoint) {
            ColumnRecord c = col(planPoint);
            return c.loaded() ? c.ground() : OptionalInt.empty();
        }

        @Override
        public OptionalInt findExposedWaterSurface(Vec2d planPoint) {
            ColumnRecord c = col(planPoint);
            return c.loaded() ? c.water() : OptionalInt.empty();
        }

        @Override
        public int sampleColumnTopY(Vec2d planPoint) {
            ColumnRecord c = col(planPoint);
            return c.loaded() ? c.topY() : DEFAULT_SEA_LEVEL;
        }

        @Override
        public boolean isChunkLoaded(int worldX, int worldZ) {
            ColumnRecord c = columns.get(RoadColumnTerrainSnapshot.packColumn(worldX, worldZ));
            return c == null || c.loaded();
        }

        @Override
        public boolean isChunkLoaded(Vec2d planPoint) {
            BlockPos bp = WorldCoordinateUtils.canvasToBlockXZ(planPoint, coords);
            return isChunkLoaded(bp.getX(), bp.getZ());
        }

        @Override
        public boolean isSolidBlock(int worldX, int y, int worldZ) {
            return flag(worldX, y, worldZ, RoadVolumeTerrainSnapshot.FLAG_ENGINEERING_SOLID);
        }

        @Override
        public boolean isFluidBlock(int worldX, int y, int worldZ) {
            return flag(worldX, y, worldZ, RoadVolumeTerrainSnapshot.FLAG_FLUID);
        }

        @Override
        public boolean isGravityAffectedBlock(int worldX, int y, int worldZ) {
            return flag(worldX, y, worldZ, RoadVolumeTerrainSnapshot.FLAG_GRAVITY);
        }

        @Override
        public boolean isRoadClearableDecoration(int worldX, int y, int worldZ) {
            return flag(worldX, y, worldZ, RoadVolumeTerrainSnapshot.FLAG_DECORATION);
        }

        @Override
        public boolean isConstructionVolumeObstruction(int worldX, int y, int worldZ) {
            return flag(worldX, y, worldZ, RoadVolumeTerrainSnapshot.FLAG_CONSTRUCTION_OBSTRUCTION);
        }

        @Override
        public boolean isWireObstruction(int worldX, int y, int worldZ) {
            return flag(worldX, y, worldZ, RoadVolumeTerrainSnapshot.FLAG_WIRE_OBSTRUCTION);
        }
    }
}
