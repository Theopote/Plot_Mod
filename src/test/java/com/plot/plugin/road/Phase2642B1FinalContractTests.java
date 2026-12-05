package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.api.world.WorldViewBounds;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.benchmark.RoadNetworkBenchmarkFactory;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.terrain.snapshot.IncompleteTerrainSnapshotException;
import com.plot.plugin.road.terrain.snapshot.IncompleteTerrainSnapshotException.Reason;
import com.plot.plugin.road.terrain.snapshot.RoadColumnTerrainSnapshot;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCapturePlan;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.CaptureStatus;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.RequestBudgetSession;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotDiagnostics;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotIdentity;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotReadiness;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotReadiness.ReadinessStatus;
import com.plot.plugin.road.terrain.snapshot.RoadVolumeTerrainSnapshot;
import com.plot.plugin.road.terrain.snapshot.RoadVolumeTerrainSnapshot.ColumnYRange;
import com.plot.plugin.road.terrain.snapshot.SnapshotTerrainSampler;
import com.plot.test.world.IdentityCoordinateService;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.4.2B.1-Final (TSF01–TSF04, TSF06–TSF08, Section 10) 专项安全契约回归测试。
 */
class Phase2642B1FinalContractTests {

    // =========================================================================
    // TSF02: 两级快照共同世界身份校验（跨世界/维度/世代/投影/语义版本必须拒绝）
    // =========================================================================

    @Test
    void tsf02RejectsMismatchedTwoLevelCaptureContextAcrossWorldDimEpochProjectionAndVersion() {
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        ICoordinateService scaled = SnapshotCoordinateService.uniformScale(2.0);
        TerrainSampler flat = new FlatTerrainSampler(64);
        Set<Long> cols = Set.of(RoadColumnTerrainSnapshot.packColumn(0, 0));
        List<ColumnYRange> ranges = List.of(new ColumnYRange(0, 0, 63, 66));

        RoadTerrainSnapshotIdentity baseId = RoadTerrainSnapshotIdentity.of(
            "session-A", "minecraft:overworld", 10L, coords, true, true);
        RoadColumnTerrainSnapshot l1 = RoadColumnTerrainSnapshot.captureFrom(
            flat, coords, cols, baseId, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();

        // 相同上下文但不同内容指纹：允许组合
        RoadVolumeTerrainSnapshot l2Matching = RoadVolumeTerrainSnapshot.captureFrom(
            flat, ranges, baseId, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        assertNotEquals(l1.identity().contentFingerprint(), l2Matching.identity().contentFingerprint());
        assertDoesNotThrow(() -> SnapshotTerrainSampler.of(coords, l1, l2Matching));

        // 跨 worldSessionKey -> 拒绝
        RoadVolumeTerrainSnapshot l2DiffWorld = RoadVolumeTerrainSnapshot.captureFrom(
            flat, ranges, RoadTerrainSnapshotIdentity.of("session-B", "minecraft:overworld", 10L, coords, true, true),
            RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        assertThrows(IllegalArgumentException.class, () -> SnapshotTerrainSampler.of(coords, l1, l2DiffWorld));

        // 跨 dimensionId -> 拒绝
        RoadVolumeTerrainSnapshot l2DiffDim = RoadVolumeTerrainSnapshot.captureFrom(
            flat, ranges, RoadTerrainSnapshotIdentity.of("session-A", "minecraft:the_nether", 10L, coords, true, true),
            RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        assertThrows(IllegalArgumentException.class, () -> SnapshotTerrainSampler.of(coords, l1, l2DiffDim));

        // 跨 terrainEpoch -> 拒绝
        RoadVolumeTerrainSnapshot l2DiffEpoch = RoadVolumeTerrainSnapshot.captureFrom(
            flat, ranges, RoadTerrainSnapshotIdentity.of("session-A", "minecraft:overworld", 11L, coords, true, true),
            RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        assertThrows(IllegalArgumentException.class, () -> SnapshotTerrainSampler.of(coords, l1, l2DiffEpoch));

        // 跨 projectionFingerprint -> 拒绝
        RoadVolumeTerrainSnapshot l2DiffProj = RoadVolumeTerrainSnapshot.captureFrom(
            flat, ranges, RoadTerrainSnapshotIdentity.of("session-A", "minecraft:overworld", 10L, scaled, true, true),
            RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        assertThrows(IllegalArgumentException.class, () -> SnapshotTerrainSampler.of(coords, l1, l2DiffProj));

        // 跨 semanticVersion -> 拒绝
        RoadTerrainSnapshotIdentity v2Id = new RoadTerrainSnapshotIdentity(
            "session-A", "minecraft:overworld", 10L, baseId.projectionFingerprint(),
            true, true, 2, "", false);
        RoadVolumeTerrainSnapshot l2DiffVer = RoadVolumeTerrainSnapshot.captureFrom(
            flat, ranges, v2Id, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        assertThrows(IllegalArgumentException.class, () -> SnapshotTerrainSampler.of(coords, l1, l2DiffVer));
    }

    // =========================================================================
    // TSF03: 确定性全覆盖快照指纹（顺序无关、空气 vs 未捕获 vs 未加载可区分）
    // =========================================================================

    @Test
    void tsf03DeterministicFingerprintsAreOrderIndependentAndDistinguishAirUncapturedAndUnloaded() {
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        TerrainSampler flat = new FlatTerrainSampler(64);
        RoadTerrainSnapshotIdentity id = RoadTerrainSnapshotIdentity.of(
            "fp-session", "minecraft:overworld", 1L, coords, true, true);

        // 1. Level-1 相同列不同采集顺序 -> 指纹完全一致
        List<Long> colList = new ArrayList<>();
        for (int x = -5; x <= 5; x++) {
            for (int z = -2; z <= 2; z++) {
                colList.add(RoadColumnTerrainSnapshot.packColumn(x, z));
            }
        }
        Set<Long> forwardCols = new LinkedHashSet<>(colList);
        Collections.reverse(colList);
        Set<Long> reverseCols = new LinkedHashSet<>(colList);

        RoadColumnTerrainSnapshot l1Fwd = RoadColumnTerrainSnapshot.captureFrom(
            flat, coords, forwardCols, id, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        RoadColumnTerrainSnapshot l1Rev = RoadColumnTerrainSnapshot.captureFrom(
            flat, coords, reverseCols, id, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        assertEquals(l1Fwd.identity().contentFingerprint(), l1Rev.identity().contentFingerprint(),
            "TSF03: Level-1 fingerprint must be independent of column iteration order");

        // 2. Level-2 相同体素不同采集顺序 -> 指纹完全一致
        List<ColumnYRange> rangesFwd = List.of(
            new ColumnYRange(0, 0, 62, 68),
            new ColumnYRange(1, 0, 62, 68),
            new ColumnYRange(2, 0, 62, 68));
        List<ColumnYRange> rangesRev = List.of(
            new ColumnYRange(2, 0, 62, 68),
            new ColumnYRange(0, 0, 62, 68),
            new ColumnYRange(1, 0, 62, 68));

        RoadVolumeTerrainSnapshot l2Fwd = RoadVolumeTerrainSnapshot.captureFrom(
            flat, rangesFwd, id, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        RoadVolumeTerrainSnapshot l2Rev = RoadVolumeTerrainSnapshot.captureFrom(
            flat, rangesRev, id, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        assertEquals(l2Fwd.identity().contentFingerprint(), l2Rev.identity().contentFingerprint(),
            "TSF03: Level-2 fingerprint must be independent of range iteration order");

        // 3. 已捕获空气（y=65..68）vs 未捕获空气（仅 y=62..64）-> 指纹必须不同！
        List<ColumnYRange> partialAirRanges = List.of(
            new ColumnYRange(0, 0, 62, 64),
            new ColumnYRange(1, 0, 62, 64),
            new ColumnYRange(2, 0, 62, 64));
        RoadVolumeTerrainSnapshot l2PartialAir = RoadVolumeTerrainSnapshot.captureFrom(
            flat, partialAirRanges, id, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        assertNotEquals(l2Fwd.identity().contentFingerprint(), l2PartialAir.identity().contentFingerprint(),
            "TSF03: Captured air vs uncaptured region must produce distinct Level-2 fingerprints");

        // 4. 不同世界高度边界 -> 指纹必须不同
        TerrainSampler customBounds = new TerrainSampler() {
            @Override public int worldBottomY() { return -128; }
            @Override public int worldTopExclusiveY() { return 512; }
            @Override public int sampleSurfaceY(Vec2d p) { return 64; }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= 64; }
        };
        RoadVolumeTerrainSnapshot l2CustomBounds = RoadVolumeTerrainSnapshot.captureFrom(
            customBounds, rangesFwd, id, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();
        assertNotEquals(l2Fwd.identity().contentFingerprint(), l2CustomBounds.identity().contentFingerprint(),
            "TSF03: Different world height bounds must produce distinct fingerprints");
    }

    // =========================================================================
    // TSF04: 显式区分采集完成、覆盖完整与 GENERATION_READY 门禁
    // =========================================================================

    @Test
    void tsf04ReadinessGateDistinguishesCaptureFinishedCoverageCompleteAndGenerationReady() {
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        String projFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(coords);
        TerrainSampler partiallyUnloaded = new TerrainSampler() {
            @Override public int sampleSurfaceY(Vec2d p) { return 64; }
            @Override public boolean isChunkLoaded(int x, int z) { return x == 0; }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= 64; }
        };

        Set<Long> cols = Set.of(
            RoadColumnTerrainSnapshot.packColumn(0, 0),
            RoadColumnTerrainSnapshot.packColumn(16, 0));
        List<ColumnYRange> ranges = List.of(
            new ColumnYRange(0, 0, 63, 66),
            new ColumnYRange(16, 0, 63, 66));

        RoadTerrainSnapshotIdentity id = RoadTerrainSnapshotIdentity.of(
            "ready-session", "minecraft:overworld", 5L, coords, true, true);
        RequestBudgetSession session = RoadTerrainMemoryBudget.DEFAULT.newRequestSession();
        var l1Unloaded = RoadColumnTerrainSnapshot.captureFrom(
            partiallyUnloaded, coords, cols, id, session, RoadPreviewCancellationToken.none());
        var l2Unloaded = RoadVolumeTerrainSnapshot.captureFrom(
            partiallyUnloaded, ranges, id, session, RoadPreviewCancellationToken.none());

        // 采集结束了，但覆盖不完整！
        assertTrue(l1Unloaded.isCaptureFinished());
        assertFalse(l1Unloaded.isCoverageComplete());
        assertTrue(l2Unloaded.isCaptureFinished());
        assertFalse(l2Unloaded.isCoverageComplete());

        SnapshotTerrainSampler unloadedSampler = SnapshotTerrainSampler.of(
            coords, l1Unloaded.snapshot(), l2Unloaded.snapshot());
        var evalUnloaded = RoadTerrainSnapshotReadiness.evaluate(
            l1Unloaded, l2Unloaded, unloadedSampler, session, RoadPreviewCancellationToken.none(),
            "ready-session", "minecraft:overworld", 5L, projFp);
        assertFalse(evalUnloaded.isGenerationReady());
        assertEquals(ReadinessStatus.COVERAGE_INCOMPLETE, evalUnloaded.status());

        // 完整快照 -> GENERATION_READY
        TerrainSampler loaded = new FlatTerrainSampler(64);
        RequestBudgetSession okSession = RoadTerrainMemoryBudget.DEFAULT.newRequestSession();
        var l1Ok = RoadColumnTerrainSnapshot.captureFrom(
            loaded, coords, cols, id, okSession, RoadPreviewCancellationToken.none());
        var l2Ok = RoadVolumeTerrainSnapshot.captureFrom(
            loaded, ranges, id, okSession, RoadPreviewCancellationToken.none());
        SnapshotTerrainSampler okSampler = SnapshotTerrainSampler.of(coords, l1Ok.snapshot(), l2Ok.snapshot());

        assertTrue(RoadTerrainSnapshotReadiness.evaluate(
            l1Ok, l2Ok, okSampler, okSession, RoadPreviewCancellationToken.none(),
            "ready-session", "minecraft:overworld", 5L, projFp).isGenerationReady());

        // 地形世代变化 -> TERRAIN_EPOCH_STALE
        assertEquals(ReadinessStatus.TERRAIN_EPOCH_STALE, RoadTerrainSnapshotReadiness.evaluate(
            l1Ok, l2Ok, okSampler, okSession, RoadPreviewCancellationToken.none(),
            "ready-session", "minecraft:overworld", 6L, projFp).status());

        // 投影漂移 -> PROJECTION_STALE
        assertEquals(ReadinessStatus.PROJECTION_STALE, RoadTerrainSnapshotReadiness.evaluate(
            l1Ok, l2Ok, okSampler, okSession, RoadPreviewCancellationToken.none(),
            "ready-session", "minecraft:overworld", 5L, "other-proj").status());

        // 请求取消 -> REQUEST_CANCELLED
        RoadPreviewCancellationToken cancelled = new RoadPreviewCancellationToken();
        cancelled.cancel("user-drag");
        assertEquals(ReadinessStatus.REQUEST_CANCELLED, RoadTerrainSnapshotReadiness.evaluate(
            l1Ok, l2Ok, okSampler, okSession, cancelled,
            "ready-session", "minecraft:overworld", 5L, projFp).status());

        // 快照失效 -> SNAPSHOT_INVALIDATED
        okSampler.invalidate();
        assertEquals(ReadinessStatus.SNAPSHOT_INVALIDATED, RoadTerrainSnapshotReadiness.evaluate(
            l1Ok, l2Ok, okSampler, okSession, RoadPreviewCancellationToken.none(),
            "ready-session", "minecraft:overworld", 5L, projFp).status());
    }

    // =========================================================================
    // TSF06: 统一请求预算（规划期动态终止、L1+L2 共享硬预算、取消即时响应）
    // =========================================================================

    @Test
    void tsf06UnifiedBudgetStopsPlanningEarlyAndEnforcesCombinedL1PlusL2HardLimit() {
        RoadNetwork bigGrid = RoadNetworkBenchmarkFactory.gridNetwork(10, 10);
        RoadSystemConfig cfg = new RoadSystemConfig("tsf06");
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;

        // 极小预算：在 L1 规划阶段就动态终止（无需构建完整计划）
        RoadTerrainMemoryBudget tiny = new RoadTerrainMemoryBudget(16 * 1024L, 32 * 1024L);
        RequestBudgetSession tinySession = tiny.newRequestSession();
        var abortedPlan = RoadTerrainCapturePlan.planColumnsWithBudget(
            bigGrid, coords, cfg, tinySession, RoadPreviewCancellationToken.none());
        assertEquals(CaptureStatus.BUDGET_EXCEEDED, abortedPlan.status());
        assertNull(abortedPlan.snapshot());
        assertTrue(tinySession.isHardBudgetExceeded());

        // 已取消令牌：规划立即响应取消
        RoadPreviewCancellationToken cancelled = new RoadPreviewCancellationToken();
        cancelled.cancel("aborted");
        var cancelledPlan = RoadTerrainCapturePlan.planColumnsWithBudget(
            bigGrid, coords, cfg, RoadTerrainMemoryBudget.DEFAULT.newRequestSession(), cancelled);
        assertEquals(CaptureStatus.CANCELLED, cancelledPlan.status());
        assertNull(cancelledPlan.snapshot());

        // L1 单独能通过（2 tiles + 8KiB 指纹缓冲 < 20,000），但 L1 + L2 合计超出统一硬预算 -> L2 必须被拒绝
        TerrainSampler flat = new FlatTerrainSampler(64);
        RoadTerrainMemoryBudget tightCombined = new RoadTerrainMemoryBudget(18_000L, 20_000L);
        RequestBudgetSession combinedSession = tightCombined.newRequestSession();
        RoadTerrainSnapshotIdentity id = RoadTerrainSnapshotIdentity.of(
            "comb-session", "minecraft:overworld", 1L, coords, true, true);

        // 2 tiles = 2 * 3712 + 256 = 7,680 bytes (< 12,000 -> L1 passes)
        Set<Long> twoTiles = Set.of(
            RoadColumnTerrainSnapshot.packColumn(0, 0),
            RoadColumnTerrainSnapshot.packColumn(16, 0));
        var l1Out = RoadColumnTerrainSnapshot.captureFrom(
            flat, coords, twoTiles, id, combinedSession, RoadPreviewCancellationToken.none());
        assertTrue(l1Out.isCoverageComplete());

        // 1 section = 8,384 + 256 = 8,640 bytes; L1 + L2 = 16,320 > 12,000 -> L2 MUST fail!
        var l2Out = RoadVolumeTerrainSnapshot.captureFrom(
            flat, List.of(new ColumnYRange(0, 0, 60, 68)), id, combinedSession, RoadPreviewCancellationToken.none());
        assertEquals(CaptureStatus.BUDGET_EXCEEDED, l2Out.status());
        assertNull(l2Out.snapshot());
    }

    // =========================================================================
    // TSF07: X22 / Z22 / Y20 完整世界坐标无碰撞编码与越界拒绝
    // =========================================================================

    @Test
    void tsf07SectionEncodingCoversWorldBorderWithoutAliasingAndRejectsOutOfRange() {
        // ±30,000,000 格世界边界附近（sectionXZ = ±1,875,000）无损往返
        int borderSection = 30_000_000 / 16;
        int[] xs = { -borderSection, -1_048_576, -1, 0, 1, 1_048_576, borderSection };
        int[] zs = { -borderSection, -1, 0, borderSection };
        int[] ys = { -64 / 16, -1, 0, 320 / 16, RoadVolumeTerrainSnapshot.MIN_SECTION_Y, RoadVolumeTerrainSnapshot.MAX_SECTION_Y };

        for (int sx : xs) {
            for (int sz : zs) {
                for (int sy : ys) {
                    long key = RoadVolumeTerrainSnapshot.packSection(sx, sy, sz);
                    assertEquals(sx, RoadVolumeTerrainSnapshot.unpackSectionX(key));
                    assertEquals(sy, RoadVolumeTerrainSnapshot.unpackSectionY(key));
                    assertEquals(sz, RoadVolumeTerrainSnapshot.unpackSectionZ(key));
                }
            }
        }

        // 相距 33,554,432 格（2^21 个 section）的坐标绝不产生别名碰撞
        int sNeg = -1_048_576; // -16,777,216 格
        int sPos = +1_048_576; // +16,777,216 格（相距 33,554,432 格）
        assertNotEquals(
            RoadVolumeTerrainSnapshot.packSection(sNeg, 4, 0),
            RoadVolumeTerrainSnapshot.packSection(sPos, 4, 0),
            "TSF07: Coordinates 33,554,432 blocks apart must never alias");

        // 超出 X22/Z22/Y20 范围必须显式抛异常（严禁掩码截断）
        assertThrows(IllegalArgumentException.class, () ->
            RoadVolumeTerrainSnapshot.packSection(RoadVolumeTerrainSnapshot.MAX_SECTION_XZ + 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () ->
            RoadVolumeTerrainSnapshot.packSection(RoadVolumeTerrainSnapshot.MIN_SECTION_XZ - 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () ->
            RoadVolumeTerrainSnapshot.packSection(0, 0, RoadVolumeTerrainSnapshot.MAX_SECTION_XZ + 1));
        assertThrows(IllegalArgumentException.class, () ->
            RoadVolumeTerrainSnapshot.packSection(0, RoadVolumeTerrainSnapshot.MAX_SECTION_Y + 1, 0));
        assertThrows(IllegalArgumentException.class, () ->
            RoadVolumeTerrainSnapshot.packSection(0, RoadVolumeTerrainSnapshot.MIN_SECTION_Y - 1, 0));
    }

    // =========================================================================
    // TSF08: 冻结坐标强制契约与非法/非有限投影排除
    // =========================================================================

    @Test
    void tsf08RejectsUnverifiedLiveCoordinateServiceAndInvalidProjections() {
        ICoordinateService liveMutableCoords = new ICoordinateService() {
            @Override
            public Vec2d canvasToMinecraftWorld(Vec2d canvasPos) {
                return canvasPos;
            }

            @Override
            public WorldViewBounds getMinecraftWorldViewBounds() {
                return null;
            }
        };
        TerrainSampler flat = new FlatTerrainSampler(64);
        RoadTerrainSnapshotIdentity id = RoadTerrainSnapshotIdentity.of(
            "tsf08", "minecraft:overworld", 1L, IdentityCoordinateService.INSTANCE, true, true);
        RoadColumnTerrainSnapshot l1 = RoadColumnTerrainSnapshot.captureFrom(
            flat, IdentityCoordinateService.INSTANCE, Set.of(RoadColumnTerrainSnapshot.packColumn(0, 0)),
            id, RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none()).snapshot();

        // 传入未经验证的实时可变坐标服务必须立刻拒绝
        assertThrows(IllegalArgumentException.class, () ->
            SnapshotTerrainSampler.columnsOnly(liveMutableCoords, l1));
        assertThrows(IllegalArgumentException.class, () ->
            SnapshotTerrainSampler.columnsOnly(null, l1));

        // NaN / Infinity / 退化投影 -> projectionFingerprint 返回 "unavailable" 且禁止进入可信缓存身份
        ICoordinateService nanCoords = new ICoordinateService() {
            @Override public Vec2d canvasToMinecraftWorld(Vec2d p) { return new Vec2d(Double.NaN, 0.0); }
            @Override public WorldViewBounds getMinecraftWorldViewBounds() { return null; }
        };
        assertEquals(RoadTerrainSnapshotIdentity.UNAVAILABLE_PROJECTION,
            RoadTerrainSnapshotIdentity.projectionFingerprintOf(nanCoords));
        RoadTerrainSnapshotIdentity badProjId = RoadTerrainSnapshotIdentity.of(
            "tsf08", "minecraft:overworld", 1L, nanCoords, true, true).withIncrementalCacheOptIn(true);
        assertFalse(badProjId.hasValidWorldIdentity());
        assertFalse(badProjId.isCacheTrusted());
        assertNull(badProjId.incrementalCacheTerrainIdentityOrNull());
    }

    // =========================================================================
    // Section 10: 单次读取 VoxelFlagsReader 减少 6x 底层读取且快照指纹 100% 等价
    // =========================================================================

    @Test
    void section10SingleReadVoxelFlagsReaderReducesUnderlyingReadsSixfoldWithIdenticalFingerprint() {
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        TerrainSampler flat = new FlatTerrainSampler(64);
        RoadTerrainSnapshotIdentity id = RoadTerrainSnapshotIdentity.of(
            "sec10", "minecraft:overworld", 1L, coords, true, true);
        List<ColumnYRange> ranges = List.of(
            new ColumnYRange(0, 0, 60, 68),
            new ColumnYRange(1, 0, 60, 68));

        RoadVolumeTerrainSnapshot snap6x = RoadVolumeTerrainSnapshot.captureFrom(
            flat, ranges, id, RoadTerrainMemoryBudget.DEFAULT.newRequestSession(),
            RoadPreviewCancellationToken.none(),
            RoadTerrainSnapshotDiagnostics.fromTerrainSampler(flat)).snapshot();

        RoadTerrainSnapshotDiagnostics.VoxelFlagsReader singleRead = (wx, y, wz) -> {
            byte f = 0;
            if (flat.isSolidBlock(wx, y, wz)) f |= RoadVolumeTerrainSnapshot.FLAG_ENGINEERING_SOLID;
            if (flat.isConstructionVolumeObstruction(wx, y, wz)) f |= RoadVolumeTerrainSnapshot.FLAG_CONSTRUCTION_OBSTRUCTION;
            if (flat.isWireObstruction(wx, y, wz)) f |= RoadVolumeTerrainSnapshot.FLAG_WIRE_OBSTRUCTION;
            return f;
        };
        RoadVolumeTerrainSnapshot snap1x = RoadVolumeTerrainSnapshot.captureFrom(
            flat, ranges, id, RoadTerrainMemoryBudget.DEFAULT.newRequestSession(),
            RoadPreviewCancellationToken.none(), singleRead).snapshot();

        assertEquals(snap6x.identity().contentFingerprint(), snap1x.identity().contentFingerprint());
        assertEquals(snap6x.underlyingBlockReads(), snap1x.underlyingBlockReads() * 6L);
    }
}
