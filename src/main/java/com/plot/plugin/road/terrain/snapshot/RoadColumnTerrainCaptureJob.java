package com.plot.plugin.road.terrain.snapshot;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.terrain.snapshot.RoadColumnTerrainSnapshot.AffineInverse;
import com.plot.plugin.road.terrain.snapshot.RoadColumnTerrainSnapshot.ChunkColumnTile;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.CaptureOutcome;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.RequestBudgetSession;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * Phase 2.6.4.2B.2 (B2-01 / B2-04): 可暂停、可恢复的世界线程 Level-1 列级分帧采集任务。
 * <p>
 * <ul>
 *   <li>每次 {@link #step} 严格受最大时间预算（默认 3 ms）与最大工作单元数（默认 512 列）约束，
 *       从游标 {@code nextIndex} 续扫，绝不重头扫描；</li>
 *   <li>采集中的可变 {@code tiles} 严禁暴露给后台线程；仅在采集完成调用 {@link #sealForBackgroundFingerprint()}
 *       后停止写入并零拷贝移交唯一所有权给 {@link FrozenColumnCaptureData}，供后台安全计算 SHA-256 指纹；</li>
 *   <li>取消、地形失效或超硬预算时立刻释放 Builder 与预算占用。</li>
 * </ul>
 */
public final class RoadColumnTerrainCaptureJob {

    public static final long DEFAULT_STEP_TIME_BUDGET_NANOS = 3_000_000L;
    public static final int DEFAULT_MAX_WORK_UNITS_PER_STEP = 512;
    /** B3-06: 自适应工作单元上限（防止低耗时步数受固定 512 限制拖长总等待时间）。 */
    public static final int MAX_ADAPTIVE_WORK_UNITS_PER_STEP = 4096;
    private static final long FINGERPRINT_TEMP_BUFFER_BYTES = 8192L;

    /** TSC02: 独立轻量诊断摘要（任务释放后不保留 Job/Sampler/数组引用）。 */
    public record StepStats(
            int totalUnits,
            int completedUnits,
            long cumulativeCaptureNanos,
            int overTimeBudgetStepCount,
            List<Long> stepDurationsNanos) {
        public StepStats {
            stepDurationsNanos = stepDurationsNanos != null ? List.copyOf(stepDurationsNanos) : List.of();
        }
    }

    public enum StepStatus {
        IN_PROGRESS,
        READY_TO_FREEZE,
        CANCELLED,
        INVALIDATED,
        BUDGET_EXCEEDED
    }

    public record StepResult(
            StepStatus status,
            int completedUnits,
            int totalUnits,
            int unitsThisStep,
            long stepNanos,
            boolean overTimeBudget,
            String detail) {
    }

    /**
     * B2-04: 世界线程停止写入后零拷贝移交唯一所有权的冻结数据包，可在后台线程安全计算 SHA-256 指纹。
     */
    public static final class FrozenColumnCaptureData {
        private final int worldBottomY;
        private final int worldTopExclusiveY;
        private final RoadTerrainSnapshotIdentity baseIdentity;
        private final Map<Long, ChunkColumnTile> ownedTiles;
        private final int capturedColumns;
        private final int knownGround;
        private final int knownNoGround;
        private final int unloadedColumns;
        private final long estimatedBytes;
        private final long cumulativeCaptureNanos;
        private final long underlyingReads;
        private final RequestBudgetSession budgetSession;
        private final RoadPreviewCancellationToken cancellationToken;

        private FrozenColumnCaptureData(
                int worldBottomY,
                int worldTopExclusiveY,
                RoadTerrainSnapshotIdentity baseIdentity,
                Map<Long, ChunkColumnTile> ownedTiles,
                int capturedColumns,
                int knownGround,
                int knownNoGround,
                int unloadedColumns,
                long estimatedBytes,
                long cumulativeCaptureNanos,
                long underlyingReads,
                RequestBudgetSession budgetSession,
                RoadPreviewCancellationToken cancellationToken) {
            this.worldBottomY = worldBottomY;
            this.worldTopExclusiveY = worldTopExclusiveY;
            this.baseIdentity = baseIdentity;
            this.ownedTiles = ownedTiles;
            this.capturedColumns = capturedColumns;
            this.knownGround = knownGround;
            this.knownNoGround = knownNoGround;
            this.unloadedColumns = unloadedColumns;
            this.estimatedBytes = estimatedBytes;
            this.cumulativeCaptureNanos = cumulativeCaptureNanos;
            this.underlyingReads = underlyingReads;
            this.budgetSession = budgetSession;
            this.cancellationToken = cancellationToken;
        }

        /** 可在后台 Worker 线程安全执行：计算确定性 SHA-256 指纹并零拷贝产出不可变快照。 */
        public CaptureOutcome<RoadColumnTerrainSnapshot> finalizeSnapshot() {
            if (cancellationToken.isCancelled()) {
                budgetSession.updateL1BuilderBytes(0L);
                return CaptureOutcome.cancelled(budgetSession.currentEstimatedBytes(), cancellationToken.reason());
            }
            if (!budgetSession.updateFingerprintTempBytes(FINGERPRINT_TEMP_BUFFER_BYTES)) {
                budgetSession.releaseFingerprintTempBytes();
                budgetSession.updateL1BuilderBytes(0L);
                return CaptureOutcome.budgetExceeded(
                    budgetSession.peakEstimatedBytes(),
                    "Level-1 fingerprint temp buffer exceeded hard budget");
            }
            long tFp = System.nanoTime();
            String fp;
            try {
                fp = RoadColumnTerrainSnapshot.computeDeterministicFingerprint(
                    worldBottomY, worldTopExclusiveY, ownedTiles);
            } finally {
                budgetSession.releaseFingerprintTempBytes();
            }
            long fpNs = System.nanoTime() - tFp;

            if (cancellationToken.isCancelled()) {
                budgetSession.updateL1BuilderBytes(0L);
                return CaptureOutcome.cancelled(budgetSession.currentEstimatedBytes(), cancellationToken.reason());
            }

            if (!budgetSession.promoteL1BuilderToSnapshot(estimatedBytes)) {
                budgetSession.updateColumnSnapshotBytes(0L);
                return CaptureOutcome.budgetExceeded(
                    budgetSession.peakEstimatedBytes(),
                    "Level-1 snapshot promotion exceeded hard budget");
            }

            boolean complete = baseIdentity.coverageComplete() && unloadedColumns == 0;
            RoadTerrainSnapshotIdentity finalId = baseIdentity
                .withCoverageComplete(complete)
                .withContentFingerprint(fp);

            RoadColumnTerrainSnapshot snapshot = RoadColumnTerrainSnapshot.fromFrozenTiles(
                worldBottomY,
                worldTopExclusiveY,
                finalId,
                ownedTiles,
                capturedColumns,
                knownGround,
                knownNoGround,
                unloadedColumns,
                estimatedBytes,
                cumulativeCaptureNanos,
                fpNs,
                underlyingReads);
            return CaptureOutcome.complete(snapshot, estimatedBytes, budgetSession.currentBudgetStatus(), complete);
        }
    }

    private TerrainSampler source;
    private final RoadTerrainSnapshotIdentity baseIdentity;
    private final RequestBudgetSession budgetSession;
    private final RoadPreviewCancellationToken cancellationToken;
    private final AffineInverse inverse;
    private long[] columnKeys;
    private final int totalColumnCount;
    private final int worldBottomY;
    private final int worldTopExclusiveY;
    private int adaptiveUnitCap = DEFAULT_MAX_WORK_UNITS_PER_STEP;

    private Map<Long, ChunkColumnTile> tiles;
    private int nextIndex;
    private int capturedColumns;
    private int knownGround;
    private int knownNoGround;
    private int unloadedColumns;
    private long estimatedBytes;
    private long cumulativeCaptureNanos;
    private long underlyingReads;
    private boolean initialized;
    private boolean sealed;
    private boolean aborted;
    private final List<Long> stepDurationsNanos = new ArrayList<>();
    private int overTimeBudgetStepCount;

    /** TSC03: 直接消费后台预构建的 {@code packedColumnKeys}（世界线程零 O(N) 复制）。 */
    public RoadColumnTerrainCaptureJob(
            TerrainSampler source,
            ICoordinateService frozenCoordinates,
            long[] prebuiltColumnKeys,
            RoadTerrainSnapshotIdentity baseIdentity,
            RequestBudgetSession budgetSession,
            RoadPreviewCancellationToken cancellationToken) {
        this.source = Objects.requireNonNull(source, "source");
        this.baseIdentity = baseIdentity != null
            ? baseIdentity
            : RoadTerrainSnapshotIdentity.untrusted(frozenCoordinates);
        this.budgetSession = budgetSession != null
            ? budgetSession
            : RoadTerrainMemoryBudget.DEFAULT.newRequestSession();
        this.cancellationToken = cancellationToken != null
            ? cancellationToken
            : RoadPreviewCancellationToken.none();
        this.inverse = AffineInverse.of(frozenCoordinates);
        this.worldBottomY = source.worldBottomY();
        this.worldTopExclusiveY = source.worldTopExclusiveY();
        this.columnKeys = prebuiltColumnKeys != null ? prebuiltColumnKeys : new long[0];
        this.totalColumnCount = this.columnKeys.length;
        this.tiles = new HashMap<>();
    }

    public RoadColumnTerrainCaptureJob(
            TerrainSampler source,
            ICoordinateService frozenCoordinates,
            Set<Long> worldColumnKeys,
            RoadTerrainSnapshotIdentity baseIdentity,
            RequestBudgetSession budgetSession,
            RoadPreviewCancellationToken cancellationToken) {
        this(source, frozenCoordinates, toPackedArray(worldColumnKeys), baseIdentity, budgetSession, cancellationToken);
    }

    private static long[] toPackedArray(Set<Long> keys) {
        if (keys == null || keys.isEmpty()) {
            return new long[0];
        }
        long[] arr = new long[keys.size()];
        int i = 0;
        for (Long key : keys) {
            arr[i++] = key;
        }
        return arr;
    }

    public StepStats snapshotStats() {
        return new StepStats(totalColumnCount, nextIndex, cumulativeCaptureNanos, overTimeBudgetStepCount, stepDurationsNanos);
    }

    /** B3-06: 自适应工作单元步进，依据近期单步耗时在 [baseCap, MAX_ADAPTIVE] 区间动态调节吞吐。 */
    public StepResult stepAdaptive(
            long timeBudgetNanos,
            int baseMaxWorkUnits,
            LongSupplier nanoClock,
            BooleanSupplier validityCheck) {
        int cap = Math.max(Math.max(1, baseMaxWorkUnits), adaptiveUnitCap);
        StepResult res = step(timeBudgetNanos, cap, nanoClock, validityCheck);
        if (res.status() == StepStatus.IN_PROGRESS && timeBudgetNanos < Long.MAX_VALUE) {
            if (res.overTimeBudget()) {
                adaptiveUnitCap = Math.max(Math.max(1, baseMaxWorkUnits), cap / 2);
            } else if (res.unitsThisStep() >= cap && res.stepNanos() < (timeBudgetNanos / 2L)) {
                adaptiveUnitCap = Math.min(MAX_ADAPTIVE_WORK_UNITS_PER_STEP, cap * 2);
            }
        }
        return res;
    }

    public RequestBudgetSession budgetSession() {
        return budgetSession;
    }

    public int totalUnits() {
        return totalColumnCount;
    }

    public int completedUnits() {
        return nextIndex;
    }

    public int unloadedColumnCount() {
        return unloadedColumns;
    }

    public long cumulativeCaptureNanos() {
        return cumulativeCaptureNanos;
    }

    public List<Long> stepDurationsNanos() {
        return List.copyOf(stepDurationsNanos);
    }

    public int overTimeBudgetStepCount() {
        return overTimeBudgetStepCount;
    }

    public boolean isSealed() {
        return sealed;
    }

    public boolean isAborted() {
        return aborted;
    }

    /**
     * 在世界所属线程上推进一步采集（受时间预算、最大工作单元数、取消与有效性检查约束）。
     */
    public StepResult step(
            long timeBudgetNanos,
            int maxWorkUnits,
            LongSupplier nanoClock,
            BooleanSupplier validityCheck) {
        if (sealed) {
            throw new IllegalStateException("RoadColumnTerrainCaptureJob is already sealed");
        }
        if (aborted) {
            return new StepResult(StepStatus.CANCELLED, nextIndex, columnKeys.length, 0, 0L, false, "already aborted");
        }
        LongSupplier clock = nanoClock != null ? nanoClock : System::nanoTime;
        long budgetNs = Math.max(1L, timeBudgetNanos);
        int unitCap = Math.max(1, maxWorkUnits);
        long tStart = clock.getAsLong();

        if (cancellationToken.isCancelled()) {
            abortAndRelease();
            return new StepResult(StepStatus.CANCELLED, nextIndex, columnKeys.length, 0, 0L, false,
                cancellationToken.reason());
        }
        if (validityCheck != null && !validityCheck.getAsBoolean()) {
            abortAndRelease();
            return new StepResult(StepStatus.INVALIDATED, nextIndex, columnKeys.length, 0, 0L, false,
                "world/terrain context invalidated before step");
        }

        if (!initialized) {
            initialized = true;
            estimatedBytes = RoadColumnTerrainSnapshot.BASE_OBJECT_OVERHEAD_BYTES;
            if (!budgetSession.updateL1BuilderBytes(estimatedBytes)) {
                abortAndRelease();
                return new StepResult(StepStatus.BUDGET_EXCEEDED, nextIndex, columnKeys.length, 0, 0L, false,
                    "Level-1 base overhead exceeded unified hard budget");
            }
        }

        if (nextIndex >= columnKeys.length) {
            return new StepResult(StepStatus.READY_TO_FREEZE, nextIndex, columnKeys.length, 0, 0L, false, "");
        }

        int unitsThisStep = 0;
        while (nextIndex < columnKeys.length && unitsThisStep < unitCap) {
            if ((unitsThisStep & 0x3F) == 0 && unitsThisStep > 0) {
                if (cancellationToken.isCancelled()) {
                    long elapsed = Math.max(0L, clock.getAsLong() - tStart);
                    abortAndRelease();
                    return new StepResult(StepStatus.CANCELLED, nextIndex, columnKeys.length, unitsThisStep, elapsed, false,
                        cancellationToken.reason());
                }
                if (validityCheck != null && !validityCheck.getAsBoolean()) {
                    long elapsed = Math.max(0L, clock.getAsLong() - tStart);
                    abortAndRelease();
                    return new StepResult(StepStatus.INVALIDATED, nextIndex, columnKeys.length, unitsThisStep, elapsed, false,
                        "world/terrain context invalidated during capture");
                }
            }

            long columnKey = columnKeys[nextIndex++];
            int wx = RoadColumnTerrainSnapshot.unpackColumnX(columnKey);
            int wz = RoadColumnTerrainSnapshot.unpackColumnZ(columnKey);
            long chunkKey = RoadColumnTerrainSnapshot.packChunk(Math.floorDiv(wx, 16), Math.floorDiv(wz, 16));

            ChunkColumnTile tile = tiles.get(chunkKey);
            if (tile == null) {
                long nextBytes = estimatedBytes + RoadColumnTerrainSnapshot.ESTIMATED_BYTES_PER_TILE;
                if (!budgetSession.updateL1BuilderBytes(nextBytes)) {
                    long elapsed = Math.max(0L, clock.getAsLong() - tStart);
                    abortAndRelease();
                    return new StepResult(StepStatus.BUDGET_EXCEEDED, nextIndex - 1, columnKeys.length,
                        unitsThisStep, elapsed, false,
                        "Level-1 column snapshot exceeded unified hard budget (" + nextBytes
                            + " > " + budgetSession.budget().hardBudgetBytes() + " bytes)");
                }
                tile = new ChunkColumnTile();
                tiles.put(chunkKey, tile);
                estimatedBytes = nextBytes;
            }

            int idx = RoadColumnTerrainSnapshot.localIndex(wx, wz);
            if (tile.state[idx] == RoadColumnTerrainSnapshot.STATE_UNCAPTURED) {
                boolean loaded = source.isChunkLoaded(wx, wz);
                underlyingReads++;
                if (!loaded) {
                    tile.state[idx] = RoadColumnTerrainSnapshot.STATE_UNLOADED_CHUNK;
                    tile.groundY[idx] = Integer.MIN_VALUE;
                    tile.columnTopY[idx] = Integer.MIN_VALUE;
                    tile.waterPresent[idx] = 0;
                    tile.waterY[idx] = Integer.MIN_VALUE;
                    unloadedColumns++;
                } else {
                    Vec2d planPoint = inverse.worldColumnToCanvas(wx, wz);
                    OptionalInt ground = source.sampleLoadedSurfaceY(planPoint);
                    underlyingReads++;
                    if (ground.isPresent()) {
                        tile.state[idx] = RoadColumnTerrainSnapshot.STATE_KNOWN_GROUND;
                        tile.groundY[idx] = ground.getAsInt();
                        knownGround++;
                    } else {
                        tile.state[idx] = RoadColumnTerrainSnapshot.STATE_KNOWN_NO_GROUND;
                        tile.groundY[idx] = source.sampleSurfaceY(planPoint);
                        underlyingReads++;
                        knownNoGround++;
                    }

                    OptionalInt water = source.findExposedWaterSurface(planPoint);
                    underlyingReads++;
                    if (water.isPresent()) {
                        tile.waterPresent[idx] = 1;
                        tile.waterY[idx] = water.getAsInt();
                    } else {
                        tile.waterPresent[idx] = 0;
                        tile.waterY[idx] = Integer.MIN_VALUE;
                    }

                    tile.columnTopY[idx] = source.sampleColumnTopY(planPoint);
                    underlyingReads++;
                }
                capturedColumns++;
            }

            unitsThisStep++;
            if (budgetNs < Long.MAX_VALUE && (clock.getAsLong() - tStart) >= budgetNs) {
                break;
            }
        }

        long elapsed = Math.max(0L, clock.getAsLong() - tStart);
        cumulativeCaptureNanos += elapsed;
        stepDurationsNanos.add(elapsed);
        boolean overBudget = elapsed > budgetNs;
        if (overBudget) {
            overTimeBudgetStepCount++;
        }

        StepStatus status = nextIndex >= columnKeys.length
            ? StepStatus.READY_TO_FREEZE
            : StepStatus.IN_PROGRESS;
        return new StepResult(status, nextIndex, columnKeys.length, unitsThisStep, elapsed, overBudget, "");
    }

    /**
     * B2-04: 停止写入并零拷贝移交唯一所有权，供后台线程安全计算 SHA-256 指纹。
     */
    public FrozenColumnCaptureData sealForBackgroundFingerprint() {
        if (aborted) {
            throw new IllegalStateException("Cannot seal an aborted capture job");
        }
        if (sealed) {
            throw new IllegalStateException("RoadColumnTerrainCaptureJob already sealed");
        }
        if (nextIndex < columnKeys.length) {
            throw new IllegalStateException("Cannot seal before all columns are captured ("
                + nextIndex + "/" + columnKeys.length + ")");
        }
        sealed = true;
        Map<Long, ChunkColumnTile> handoff = this.tiles;
        this.tiles = null;
        return new FrozenColumnCaptureData(
            worldBottomY,
            worldTopExclusiveY,
            baseIdentity,
            handoff,
            capturedColumns,
            knownGround,
            knownNoGround,
            unloadedColumns,
            estimatedBytes,
            cumulativeCaptureNanos,
            underlyingReads,
            budgetSession,
            cancellationToken);
    }

    /** TSC02: 取消、失效或异常时立即释放可变 Builder、实时 TerrainSampler 与列数组引用。 */
    public void abortAndRelease() {
        aborted = true;
        if (tiles != null) {
            tiles.clear();
            tiles = null;
        }
        this.source = null;
        this.columnKeys = new long[0];
        budgetSession.updateL1BuilderBytes(0L);
    }
}
