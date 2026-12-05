package com.plot.plugin.road.terrain.snapshot;

import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.CaptureOutcome;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.RequestBudgetSession;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotDiagnostics.VoxelFlagsReader;
import com.plot.plugin.road.terrain.snapshot.RoadVolumeTerrainSnapshot.ChunkSectionVoxels;
import com.plot.plugin.road.terrain.snapshot.RoadVolumeTerrainSnapshot.ColumnYRange;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * Phase 2.6.4.2B.2 (B2-01 / B2-04 / TSF13): 可暂停、可恢复的世界线程 Level-2 3D 体素分帧采集任务。
 * <p>
 * <ul>
 *   <li>支持按 {@code (rangeIndex, currentY)} 精确游标续扫，即使单个高列也会在时间或工作单元预算耗尽时暂停；</li>
 *   <li>严禁将可变 {@code sections} 暴露给后台线程；完成后调用 {@link #sealForBackgroundFingerprint()}
 *       零拷贝移交唯一所有权，由后台线程安全计算确定性 SHA-256 指纹；</li>
 *   <li>TSF13: 优先读取 {@link VoxelFlagsReader#actualUnderlyingReads()} 统计真实底层方块读取次数。</li>
 * </ul>
 */
public final class RoadVolumeTerrainCaptureJob {

    public static final long DEFAULT_STEP_TIME_BUDGET_NANOS = 3_000_000L;
    public static final int DEFAULT_MAX_VOXELS_PER_STEP = 4096;
    /** B3-06: 自适应工作单元上限，在 3ms 软时间预算内减少高密度路网总采集 Tick 数。 */
    public static final int MAX_ADAPTIVE_VOXELS_PER_STEP = 32_768;
    private static final long FINGERPRINT_TEMP_BUFFER_BYTES = 16_384L;

    /** TSC02: 独立轻量诊断摘要（任务释放后不保留 Job/Sampler/Reader/Range 列表引用）。 */
    public record StepStats(
            long totalVoxels,
            long completedVoxels,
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
            long completedVoxels,
            long totalVoxels,
            int voxelsThisStep,
            long stepNanos,
            boolean overTimeBudget,
            String detail) {
    }

    /**
     * B2-04: 世界线程停止写入后零拷贝移交唯一所有权的冻结体素数据包，可在后台线程安全计算 SHA-256 指纹。
     */
    public static final class FrozenVolumeCaptureData {
        private final int worldBottomY;
        private final int worldTopExclusiveY;
        private final RoadTerrainSnapshotIdentity baseIdentity;
        private final Map<Long, ChunkSectionVoxels> ownedSections;
        private final long capturedVoxels;
        private final long unloadedVoxels;
        private final long estimatedBytes;
        private final long cumulativeCaptureNanos;
        private final long underlyingBlockReads;
        private final RequestBudgetSession budgetSession;
        private final RoadPreviewCancellationToken cancellationToken;

        private FrozenVolumeCaptureData(
                int worldBottomY,
                int worldTopExclusiveY,
                RoadTerrainSnapshotIdentity baseIdentity,
                Map<Long, ChunkSectionVoxels> ownedSections,
                long capturedVoxels,
                long unloadedVoxels,
                long estimatedBytes,
                long cumulativeCaptureNanos,
                long underlyingBlockReads,
                RequestBudgetSession budgetSession,
                RoadPreviewCancellationToken cancellationToken) {
            this.worldBottomY = worldBottomY;
            this.worldTopExclusiveY = worldTopExclusiveY;
            this.baseIdentity = baseIdentity;
            this.ownedSections = ownedSections;
            this.capturedVoxels = capturedVoxels;
            this.unloadedVoxels = unloadedVoxels;
            this.estimatedBytes = estimatedBytes;
            this.cumulativeCaptureNanos = cumulativeCaptureNanos;
            this.underlyingBlockReads = underlyingBlockReads;
            this.budgetSession = budgetSession;
            this.cancellationToken = cancellationToken;
        }

        public CaptureOutcome<RoadVolumeTerrainSnapshot> finalizeSnapshot() {
            if (cancellationToken.isCancelled()) {
                budgetSession.updateL2BuilderBytes(0L);
                return CaptureOutcome.cancelled(budgetSession.currentEstimatedBytes(), cancellationToken.reason());
            }
            if (!budgetSession.updateFingerprintTempBytes(FINGERPRINT_TEMP_BUFFER_BYTES)) {
                budgetSession.releaseFingerprintTempBytes();
                budgetSession.updateL2BuilderBytes(0L);
                return CaptureOutcome.budgetExceeded(
                    budgetSession.peakEstimatedBytes(),
                    "Level-2 fingerprint temp buffer exceeded hard budget");
            }
            long tFp = System.nanoTime();
            String fp;
            try {
                fp = RoadVolumeTerrainSnapshot.computeDeterministicFingerprint(
                    worldBottomY, worldTopExclusiveY, ownedSections);
            } finally {
                budgetSession.releaseFingerprintTempBytes();
            }
            long fpNs = System.nanoTime() - tFp;

            if (cancellationToken.isCancelled()) {
                budgetSession.updateL2BuilderBytes(0L);
                return CaptureOutcome.cancelled(budgetSession.currentEstimatedBytes(), cancellationToken.reason());
            }

            if (!budgetSession.promoteL2BuilderToSnapshot(estimatedBytes)) {
                budgetSession.updateVolumeSnapshotBytes(0L);
                return CaptureOutcome.budgetExceeded(
                    budgetSession.peakEstimatedBytes(),
                    "Level-2 snapshot promotion exceeded hard budget");
            }

            boolean complete = baseIdentity.coverageComplete() && unloadedVoxels == 0L;
            RoadTerrainSnapshotIdentity finalId = baseIdentity
                .withCoverageComplete(complete)
                .withContentFingerprint(fp);

            RoadVolumeTerrainSnapshot snapshot = RoadVolumeTerrainSnapshot.fromFrozenSections(
                worldBottomY,
                worldTopExclusiveY,
                finalId,
                ownedSections,
                capturedVoxels,
                unloadedVoxels,
                estimatedBytes,
                cumulativeCaptureNanos,
                fpNs,
                underlyingBlockReads);
            return CaptureOutcome.complete(snapshot, estimatedBytes, budgetSession.currentBudgetStatus(), complete);
        }
    }

    private TerrainSampler source;
    private VoxelFlagsReader reader;
    private final RoadTerrainSnapshotIdentity baseIdentity;
    private final RequestBudgetSession budgetSession;
    private final RoadPreviewCancellationToken cancellationToken;
    private List<ColumnYRange> ranges;
    private final int worldBottomY;
    private final int worldTopExclusiveY;
    private final long totalPlannedVoxels;
    private int adaptiveVoxelCap = DEFAULT_MAX_VOXELS_PER_STEP;

    private Map<Long, ChunkSectionVoxels> sections;
    private int rangeIndex;
    private int currentY = Integer.MIN_VALUE;
    private int currentMaxY;
    private boolean currentColumnLoaded;
    private long processedVoxels;
    private long capturedVoxels;
    private long unloadedVoxels;
    private long estimatedBytes;
    private long cumulativeCaptureNanos;
    private long fallbackReadCount;
    private final long readerBaselineReads;
    private boolean initialized;
    private boolean sealed;
    private boolean aborted;
    private final List<Long> stepDurationsNanos = new ArrayList<>();
    private int overTimeBudgetStepCount;

    /** TSC03: 直接消费后台预规范化的 {@link RoadTerrainCapturePlan.VolumeCapturePlan}（世界线程 O(1) 初始化）。 */
    public RoadVolumeTerrainCaptureJob(
            TerrainSampler source,
            RoadTerrainCapturePlan.VolumeCapturePlan prebuiltPlan,
            RoadTerrainSnapshotIdentity baseIdentity,
            RequestBudgetSession budgetSession,
            RoadPreviewCancellationToken cancellationToken,
            VoxelFlagsReader flagsReader) {
        this.source = Objects.requireNonNull(source, "source");
        this.reader = flagsReader != null
            ? flagsReader
            : RoadTerrainSnapshotDiagnostics.fromTerrainSampler(source);
        this.baseIdentity = baseIdentity != null
            ? baseIdentity
            : RoadTerrainSnapshotIdentity.untrusted(null);
        this.budgetSession = budgetSession != null
            ? budgetSession
            : RoadTerrainMemoryBudget.DEFAULT.newRequestSession();
        this.cancellationToken = cancellationToken != null
            ? cancellationToken
            : RoadPreviewCancellationToken.none();
        this.worldBottomY = source.worldBottomY();
        this.worldTopExclusiveY = source.worldTopExclusiveY();
        this.readerBaselineReads = Math.max(0L, this.reader.actualUnderlyingReads());
        this.ranges = prebuiltPlan != null ? prebuiltPlan.columnRanges() : List.of();
        this.totalPlannedVoxels = prebuiltPlan != null ? prebuiltPlan.plannedVoxelCount() : 0L;
        this.sections = new HashMap<>();
    }

    public RoadVolumeTerrainCaptureJob(
            TerrainSampler source,
            Collection<ColumnYRange> columnRanges,
            RoadTerrainSnapshotIdentity baseIdentity,
            RequestBudgetSession budgetSession,
            RoadPreviewCancellationToken cancellationToken,
            VoxelFlagsReader flagsReader) {
        this.source = Objects.requireNonNull(source, "source");
        this.reader = flagsReader != null
            ? flagsReader
            : RoadTerrainSnapshotDiagnostics.fromTerrainSampler(source);
        this.baseIdentity = baseIdentity != null
            ? baseIdentity
            : RoadTerrainSnapshotIdentity.untrusted(null);
        this.budgetSession = budgetSession != null
            ? budgetSession
            : RoadTerrainMemoryBudget.DEFAULT.newRequestSession();
        this.cancellationToken = cancellationToken != null
            ? cancellationToken
            : RoadPreviewCancellationToken.none();
        this.worldBottomY = source.worldBottomY();
        this.worldTopExclusiveY = source.worldTopExclusiveY();
        this.readerBaselineReads = Math.max(0L, this.reader.actualUnderlyingReads());

        if (columnRanges == null || columnRanges.isEmpty()) {
            this.ranges = List.of();
            this.totalPlannedVoxels = 0L;
        } else {
            List<ColumnYRange> filtered = new ArrayList<>(columnRanges.size());
            long total = 0L;
            for (ColumnYRange r : columnRanges) {
                if (r == null) {
                    continue;
                }
                int minY = Math.max(worldBottomY, r.minY());
                int maxY = Math.min(worldTopExclusiveY - 1, r.maxY());
                if (maxY >= minY) {
                    filtered.add(new ColumnYRange(r.worldX(), r.worldZ(), minY, maxY));
                    total += (long) (maxY - minY + 1);
                }
            }
            this.ranges = filtered;
            this.totalPlannedVoxels = total;
        }
        this.sections = new HashMap<>();
    }

    public RequestBudgetSession budgetSession() {
        return budgetSession;
    }

    public long totalPlannedVoxels() {
        return totalPlannedVoxels;
    }

    public long processedVoxels() {
        return processedVoxels;
    }

    public long unloadedVoxelCount() {
        return unloadedVoxels;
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
     * 在世界所属线程上推进一步 3D 体素采集（受时间预算、最大体素单元数、取消与有效性检查约束）。
     */
    public StepResult step(
            long timeBudgetNanos,
            int maxVoxelUnits,
            LongSupplier nanoClock,
            BooleanSupplier validityCheck) {
        if (sealed) {
            throw new IllegalStateException("RoadVolumeTerrainCaptureJob is already sealed");
        }
        if (aborted) {
            return new StepResult(StepStatus.CANCELLED, processedVoxels, totalPlannedVoxels, 0, 0L, false, "already aborted");
        }
        LongSupplier clock = nanoClock != null ? nanoClock : System::nanoTime;
        long budgetNs = Math.max(1L, timeBudgetNanos);
        int unitCap = Math.max(1, maxVoxelUnits);
        long tStart = clock.getAsLong();

        if (cancellationToken.isCancelled()) {
            abortAndRelease();
            return new StepResult(StepStatus.CANCELLED, processedVoxels, totalPlannedVoxels, 0, 0L, false,
                cancellationToken.reason());
        }
        if (validityCheck != null && !validityCheck.getAsBoolean()) {
            abortAndRelease();
            return new StepResult(StepStatus.INVALIDATED, processedVoxels, totalPlannedVoxels, 0, 0L, false,
                "world/terrain context invalidated before step");
        }

        if (!initialized) {
            initialized = true;
            estimatedBytes = RoadVolumeTerrainSnapshot.BASE_OBJECT_OVERHEAD_BYTES;
            if (!budgetSession.updateL2BuilderBytes(estimatedBytes)) {
                abortAndRelease();
                return new StepResult(StepStatus.BUDGET_EXCEEDED, processedVoxels, totalPlannedVoxels, 0, 0L, false,
                    "Level-2 base overhead exceeded unified hard budget");
            }
        }

        if (rangeIndex >= ranges.size()) {
            return new StepResult(StepStatus.READY_TO_FREEZE, processedVoxels, totalPlannedVoxels, 0, 0L, false, "");
        }

        int voxelsThisStep = 0;
        int readsPerVoxel = Math.max(1, reader.underlyingReadsPerVoxel());

        while (rangeIndex < ranges.size() && voxelsThisStep < unitCap) {
            ColumnYRange range = ranges.get(rangeIndex);
            int wx = range.worldX();
            int wz = range.worldZ();
            if (currentY == Integer.MIN_VALUE) {
                currentY = range.minY();
                currentMaxY = range.maxY();
                currentColumnLoaded = source.isChunkLoaded(wx, wz);
            }

            int sx = Math.floorDiv(wx, 16);
            int sz = Math.floorDiv(wz, 16);
            int lx = Math.floorMod(wx, 16);
            int lz = Math.floorMod(wz, 16);
            int currentSy = Integer.MIN_VALUE;
            ChunkSectionVoxels currentSection = null;

            while (currentY <= currentMaxY && voxelsThisStep < unitCap) {
                if ((voxelsThisStep & 0xFF) == 0 && voxelsThisStep > 0) {
                    if (cancellationToken.isCancelled()) {
                        long elapsed = Math.max(0L, clock.getAsLong() - tStart);
                        abortAndRelease();
                        return new StepResult(StepStatus.CANCELLED, processedVoxels, totalPlannedVoxels,
                            voxelsThisStep, elapsed, false, cancellationToken.reason());
                    }
                    if (validityCheck != null && !validityCheck.getAsBoolean()) {
                        long elapsed = Math.max(0L, clock.getAsLong() - tStart);
                        abortAndRelease();
                        return new StepResult(StepStatus.INVALIDATED, processedVoxels, totalPlannedVoxels,
                            voxelsThisStep, elapsed, false, "world/terrain context invalidated during capture");
                    }
                }

                int sy = Math.floorDiv(currentY, 16);
                if (sy != currentSy) {
                    currentSy = sy;
                    long sectionKey = RoadVolumeTerrainSnapshot.packSection(sx, sy, sz);
                    currentSection = sections.get(sectionKey);
                    if (currentSection == null) {
                        long nextBytes = estimatedBytes + RoadVolumeTerrainSnapshot.ESTIMATED_BYTES_PER_SECTION;
                        if (!budgetSession.updateL2BuilderBytes(nextBytes)) {
                            long elapsed = Math.max(0L, clock.getAsLong() - tStart);
                            abortAndRelease();
                            return new StepResult(StepStatus.BUDGET_EXCEEDED, processedVoxels, totalPlannedVoxels,
                                voxelsThisStep, elapsed, false,
                                "Level-2 volume snapshot exceeded unified hard budget (" + nextBytes
                                    + " > " + budgetSession.budget().hardBudgetBytes() + " bytes)");
                        }
                        currentSection = new ChunkSectionVoxels();
                        sections.put(sectionKey, currentSection);
                        estimatedBytes = nextBytes;
                    }
                }

                int ly = Math.floorMod(currentY, 16);
                int idx = (ly << 8) | (lz << 4) | lx;
                if (currentSection != null && currentSection.coverage[idx] == RoadVolumeTerrainSnapshot.STATE_UNCAPTURED) {
                    if (!currentColumnLoaded) {
                        currentSection.coverage[idx] = RoadVolumeTerrainSnapshot.STATE_UNLOADED_CHUNK;
                        currentSection.flags[idx] = 0;
                        unloadedVoxels++;
                    } else {
                        byte flags = reader.readVoxelFlags(wx, currentY, wz);
                        fallbackReadCount += readsPerVoxel;
                        currentSection.coverage[idx] = RoadVolumeTerrainSnapshot.STATE_CAPTURED;
                        currentSection.flags[idx] = flags;
                        capturedVoxels++;
                    }
                }

                currentY++;
                processedVoxels++;
                voxelsThisStep++;

                if (budgetNs < Long.MAX_VALUE && (clock.getAsLong() - tStart) >= budgetNs) {
                    break;
                }
            }

            if (currentY > currentMaxY) {
                rangeIndex++;
                currentY = Integer.MIN_VALUE;
            }
            if (budgetNs < Long.MAX_VALUE && (clock.getAsLong() - tStart) >= budgetNs) {
                break;
            }
        }

        long elapsed = Math.max(0L, clock.getAsLong() - tStart);
        cumulativeCaptureNanos += elapsed;
        stepDurationsNanos.add(elapsed);
        boolean overBudget = budgetNs < Long.MAX_VALUE && elapsed > budgetNs;
        if (overBudget) {
            overTimeBudgetStepCount++;
        }

        StepStatus status = rangeIndex >= ranges.size()
            ? StepStatus.READY_TO_FREEZE
            : StepStatus.IN_PROGRESS;
        return new StepResult(status, processedVoxels, totalPlannedVoxels, voxelsThisStep, elapsed, overBudget, "");
    }

    /** B2-04: 停止写入并零拷贝移交唯一所有权，供后台线程安全计算 SHA-256 指纹。 */
    public FrozenVolumeCaptureData sealForBackgroundFingerprint() {
        if (aborted) {
            throw new IllegalStateException("Cannot seal an aborted capture job");
        }
        if (sealed) {
            throw new IllegalStateException("RoadVolumeTerrainCaptureJob already sealed");
        }
        if (rangeIndex < ranges.size()) {
            throw new IllegalStateException("Cannot seal before all voxels are captured ("
                + processedVoxels + "/" + totalPlannedVoxels + ")");
        }
        sealed = true;
        Map<Long, ChunkSectionVoxels> handoff = this.sections;
        this.sections = null;
        long actualReads = reader.actualUnderlyingReads() >= 0L
            ? Math.max(0L, reader.actualUnderlyingReads() - readerBaselineReads)
            : fallbackReadCount;
        return new FrozenVolumeCaptureData(
            worldBottomY,
            worldTopExclusiveY,
            baseIdentity,
            handoff,
            capturedVoxels,
            unloadedVoxels,
            estimatedBytes,
            cumulativeCaptureNanos,
            actualReads,
            budgetSession,
            cancellationToken);
    }

    public StepStats snapshotStats() {
        return new StepStats(totalPlannedVoxels, processedVoxels, cumulativeCaptureNanos, overTimeBudgetStepCount, stepDurationsNanos);
    }

    /** B3-06: 自适应工作单元步进，在时间预算内动态放大/收敛每步体素上限。 */
    public StepResult stepAdaptive(
            long timeBudgetNanos,
            int baseMaxVoxelUnits,
            LongSupplier nanoClock,
            BooleanSupplier validityCheck) {
        int cap = Math.max(Math.max(1, baseMaxVoxelUnits), adaptiveVoxelCap);
        StepResult res = step(timeBudgetNanos, cap, nanoClock, validityCheck);
        if (res.status() == StepStatus.IN_PROGRESS && timeBudgetNanos < Long.MAX_VALUE) {
            if (res.overTimeBudget()) {
                adaptiveVoxelCap = Math.max(Math.max(1, baseMaxVoxelUnits), cap / 2);
            } else if (res.voxelsThisStep() >= cap && res.stepNanos() < (timeBudgetNanos / 2L)) {
                adaptiveVoxelCap = Math.min(MAX_ADAPTIVE_VOXELS_PER_STEP, cap * 2);
            }
        }
        return res;
    }

    /** TSC02: 取消、失效或异常时立即释放 Builder、实时 TerrainSampler、VoxelFlagsReader 与范围列表引用。 */
    public void abortAndRelease() {
        aborted = true;
        if (sections != null) {
            sections.clear();
            sections = null;
        }
        this.source = null;
        this.reader = null;
        this.ranges = List.of();
        budgetSession.updateL2BuilderBytes(0L);
    }
}
