package com.plot.plugin.road.terrain.snapshot;

import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.CaptureOutcome;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.RequestBudgetSession;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotDiagnostics.VoxelFlagsReader;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;

/**
 * Phase 2.6.4.2B.2 (B.1-02 / B.1-03 / TSF03 / TSF07 / B2-01 / B2-04):
 * Level-2 稀疏 3D 施工体素不可变快照。
 * <p>
 * 同步 {@link #captureFrom} 与分帧 {@link RoadVolumeTerrainCaptureJob} 共享同一采集核心与确定性 SHA-256 指纹实现，
 * 保证分帧采集与同步采集 100% 等价；冻结时零拷贝移交区块段所有权。
 */
public final class RoadVolumeTerrainSnapshot {

    public static final byte FLAG_ENGINEERING_SOLID = 1 << 0;
    public static final byte FLAG_FLUID = 1 << 1;
    public static final byte FLAG_GRAVITY = 1 << 2;
    public static final byte FLAG_DECORATION = 1 << 3;
    public static final byte FLAG_CONSTRUCTION_OBSTRUCTION = 1 << 4;
    public static final byte FLAG_WIRE_OBSTRUCTION = 1 << 5;

    /** TSF07: X22 / Z22 / Y20 有符号区块段坐标合法范围（X/Z 覆盖 ±33,554,432 格）。 */
    public static final int MIN_SECTION_XZ = -(1 << 21);
    public static final int MAX_SECTION_XZ = (1 << 21) - 1;
    public static final int MIN_SECTION_Y = -(1 << 19);
    public static final int MAX_SECTION_Y = (1 << 19) - 1;

    private static final long MASK_22 = (1L << 22) - 1L;
    private static final long MASK_20 = (1L << 20) - 1L;

    /** 单个 16×16×16 稀疏区块段的估算堆内存占用（2 * byte[4096] + 对象/Map 条目开销）。 */
    public static final long ESTIMATED_BYTES_PER_SECTION = (4096L * 2L) + 192L;
    static final long BASE_OBJECT_OVERHEAD_BYTES = 256L;

    public enum VoxelCoverageState {
        CAPTURED,
        UNLOADED_CHUNK,
        UNCAPTURED,
        OUT_OF_RANGE
    }

    /** 单列需要捕获的闭合 Y 区间 {@code [minY, maxY]}。 */
    public record ColumnYRange(int worldX, int worldZ, int minY, int maxY) {
        public ColumnYRange {
            if (maxY < minY) {
                throw new IllegalArgumentException("maxY (" + maxY + ") < minY (" + minY + ")");
            }
        }

        public int height() {
            return maxY - minY + 1;
        }
    }

    static final byte STATE_UNCAPTURED = 0;
    static final byte STATE_CAPTURED = 1;
    static final byte STATE_UNLOADED_CHUNK = 2;

    private final int worldBottomY;
    private final int worldTopExclusiveY;
    private final RoadTerrainSnapshotIdentity identity;
    private final Map<Long, ChunkSectionVoxels> sections;
    private final long capturedVoxelCount;
    private final long unloadedVoxelCount;
    private final long estimatedMemoryBytes;
    private final long captureNanos;
    private final long fingerprintNanos;
    private final long underlyingBlockReads;

    private RoadVolumeTerrainSnapshot(
            int worldBottomY,
            int worldTopExclusiveY,
            RoadTerrainSnapshotIdentity identity,
            Map<Long, ChunkSectionVoxels> sections,
            long capturedVoxelCount,
            long unloadedVoxelCount,
            long estimatedMemoryBytes,
            long captureNanos,
            long fingerprintNanos,
            long underlyingBlockReads) {
        this.worldBottomY = worldBottomY;
        this.worldTopExclusiveY = worldTopExclusiveY;
        this.identity = Objects.requireNonNull(identity, "identity");
        this.sections = Collections.unmodifiableMap(sections);
        this.capturedVoxelCount = capturedVoxelCount;
        this.unloadedVoxelCount = unloadedVoxelCount;
        this.estimatedMemoryBytes = estimatedMemoryBytes;
        this.captureNanos = captureNanos;
        this.fingerprintNanos = fingerprintNanos;
        this.underlyingBlockReads = underlyingBlockReads;
    }

    /** B2-04: 仅由 {@link RoadVolumeTerrainCaptureJob} 冻结所有权后零拷贝构造。 */
    static RoadVolumeTerrainSnapshot fromFrozenSections(
            int worldBottomY,
            int worldTopExclusiveY,
            RoadTerrainSnapshotIdentity identity,
            Map<Long, ChunkSectionVoxels> ownedSections,
            long capturedVoxelCount,
            long unloadedVoxelCount,
            long estimatedMemoryBytes,
            long captureNanos,
            long fingerprintNanos,
            long underlyingBlockReads) {
        return new RoadVolumeTerrainSnapshot(
            worldBottomY, worldTopExclusiveY, identity, ownedSections,
            capturedVoxelCount, unloadedVoxelCount, estimatedMemoryBytes,
            captureNanos, fingerprintNanos, underlyingBlockReads);
    }

    public static long packSection(int sectionX, int sectionY, int sectionZ) {
        if (sectionX < MIN_SECTION_XZ || sectionX > MAX_SECTION_XZ) {
            throw new IllegalArgumentException(
                "sectionX out of X22 range [" + MIN_SECTION_XZ + ", " + MAX_SECTION_XZ + "]: " + sectionX);
        }
        if (sectionZ < MIN_SECTION_XZ || sectionZ > MAX_SECTION_XZ) {
            throw new IllegalArgumentException(
                "sectionZ out of Z22 range [" + MIN_SECTION_XZ + ", " + MAX_SECTION_XZ + "]: " + sectionZ);
        }
        if (sectionY < MIN_SECTION_Y || sectionY > MAX_SECTION_Y) {
            throw new IllegalArgumentException(
                "sectionY out of Y20 range [" + MIN_SECTION_Y + ", " + MAX_SECTION_Y + "]: " + sectionY);
        }
        long sx = sectionX & MASK_22;
        long sz = sectionZ & MASK_22;
        long sy = sectionY & MASK_20;
        return (sx << 42) | (sz << 20) | sy;
    }

    public static int unpackSectionX(long sectionKey) {
        return (int) (sectionKey >> 42);
    }

    public static int unpackSectionZ(long sectionKey) {
        return (int) ((sectionKey << 22) >> 42);
    }

    public static int unpackSectionY(long sectionKey) {
        return (int) ((sectionKey << 44) >> 44);
    }

    public int worldBottomY() {
        return worldBottomY;
    }

    public int worldTopExclusiveY() {
        return worldTopExclusiveY;
    }

    public RoadTerrainSnapshotIdentity identity() {
        return identity;
    }

    public int sectionCount() {
        return sections.size();
    }

    public long capturedVoxelCount() {
        return capturedVoxelCount;
    }

    public long unloadedVoxelCount() {
        return unloadedVoxelCount;
    }

    public long estimatedMemoryBytes() {
        return estimatedMemoryBytes;
    }

    public long captureNanos() {
        return captureNanos;
    }

    public long fingerprintNanos() {
        return fingerprintNanos;
    }

    public long underlyingBlockReads() {
        return underlyingBlockReads;
    }

    public boolean isInWorldYRange(int y) {
        return y >= worldBottomY && y < worldTopExclusiveY;
    }

    public VoxelCoverageState coverageState(int worldX, int y, int worldZ) {
        if (!isInWorldYRange(y)) {
            return VoxelCoverageState.OUT_OF_RANGE;
        }
        int sx = Math.floorDiv(worldX, 16);
        int sy = Math.floorDiv(y, 16);
        int sz = Math.floorDiv(worldZ, 16);
        if (sx < MIN_SECTION_XZ || sx > MAX_SECTION_XZ
                || sz < MIN_SECTION_XZ || sz > MAX_SECTION_XZ
                || sy < MIN_SECTION_Y || sy > MAX_SECTION_Y) {
            return VoxelCoverageState.OUT_OF_RANGE;
        }
        ChunkSectionVoxels section = sections.get(packSection(sx, sy, sz));
        if (section == null) {
            return VoxelCoverageState.UNCAPTURED;
        }
        return switch (section.coverage[localIndex(worldX, y, worldZ)]) {
            case STATE_CAPTURED -> VoxelCoverageState.CAPTURED;
            case STATE_UNLOADED_CHUNK -> VoxelCoverageState.UNLOADED_CHUNK;
            default -> VoxelCoverageState.UNCAPTURED;
        };
    }

    public byte voxelFlags(int worldX, int y, int worldZ) {
        ChunkSectionVoxels section = sectionAt(worldX, y, worldZ);
        if (section == null) {
            return 0;
        }
        return section.flags[localIndex(worldX, y, worldZ)];
    }

    public boolean hasFlag(int worldX, int y, int worldZ, byte flagMask) {
        return (voxelFlags(worldX, y, worldZ) & flagMask) != 0;
    }

    public static CaptureOutcome<RoadVolumeTerrainSnapshot> captureFrom(
            TerrainSampler source,
            Collection<ColumnYRange> columnRanges,
            RoadTerrainSnapshotIdentity baseIdentity,
            RoadTerrainMemoryBudget budget,
            RoadPreviewCancellationToken cancellationToken) {
        RoadTerrainMemoryBudget effectiveBudget = budget != null ? budget : RoadTerrainMemoryBudget.DEFAULT;
        return captureFrom(source, columnRanges, baseIdentity,
            effectiveBudget.newRequestSession(), cancellationToken,
            RoadTerrainSnapshotDiagnostics.fromTerrainSampler(source));
    }

    public static CaptureOutcome<RoadVolumeTerrainSnapshot> captureFrom(
            TerrainSampler source,
            Collection<ColumnYRange> columnRanges,
            RoadTerrainSnapshotIdentity baseIdentity,
            RequestBudgetSession budgetSession,
            RoadPreviewCancellationToken cancellationToken) {
        return captureFrom(source, columnRanges, baseIdentity, budgetSession, cancellationToken,
            RoadTerrainSnapshotDiagnostics.fromTerrainSampler(source));
    }

    /**
     * B2-01: 同步捕获直接委托给 {@link RoadVolumeTerrainCaptureJob}，保证单源语义与指纹 100% 一致。
     */
    public static CaptureOutcome<RoadVolumeTerrainSnapshot> captureFrom(
            TerrainSampler source,
            Collection<ColumnYRange> columnRanges,
            RoadTerrainSnapshotIdentity baseIdentity,
            RequestBudgetSession budgetSession,
            RoadPreviewCancellationToken cancellationToken,
            VoxelFlagsReader flagsReader) {
        RoadVolumeTerrainCaptureJob job = new RoadVolumeTerrainCaptureJob(
            source, columnRanges, baseIdentity, budgetSession, cancellationToken, flagsReader);
        RoadVolumeTerrainCaptureJob.StepResult res = job.step(
            Long.MAX_VALUE, Integer.MAX_VALUE, System::nanoTime, () -> true);
        if (res.status() == RoadVolumeTerrainCaptureJob.StepStatus.BUDGET_EXCEEDED) {
            return CaptureOutcome.budgetExceeded(job.budgetSession().peakEstimatedBytes(), res.detail());
        }
        if (res.status() == RoadVolumeTerrainCaptureJob.StepStatus.CANCELLED
                || res.status() == RoadVolumeTerrainCaptureJob.StepStatus.INVALIDATED) {
            return CaptureOutcome.cancelled(job.budgetSession().currentEstimatedBytes(), res.detail());
        }
        return job.sealForBackgroundFingerprint().finalizeSnapshot();
    }

    /** TSF03: 确定性全覆盖 SHA-256 指纹，严格区分已捕获空气与未捕获/未加载，并与遍历顺序无关。 */
    static String computeDeterministicFingerprint(
            int bottomY, int topExclusiveY, Map<Long, ChunkSectionVoxels> sections) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            ByteBuffer header = ByteBuffer.allocate(16);
            header.putInt(0x4C32564F); // "L2VO"
            header.putInt(bottomY);
            header.putInt(topExclusiveY);
            header.putInt(sections.size());
            md.update(header.array());

            if (!sections.isEmpty()) {
                long[] sortedKeys = new long[sections.size()];
                int k = 0;
                for (Long key : sections.keySet()) {
                    sortedKeys[k++] = key;
                }
                Arrays.sort(sortedKeys);

                ByteBuffer coordBuf = ByteBuffer.allocate(12);
                for (long sectionKey : sortedKeys) {
                    ChunkSectionVoxels sec = sections.get(sectionKey);
                    coordBuf.clear();
                    coordBuf.putInt(unpackSectionX(sectionKey));
                    coordBuf.putInt(unpackSectionY(sectionKey));
                    coordBuf.putInt(unpackSectionZ(sectionKey));
                    md.update(coordBuf.array());
                    md.update(sec.coverage);
                    md.update(sec.flags);
                }
            }
            return toHex128(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String toHex128(byte[] digest) {
        char[] hex = "0123456789abcdef".toCharArray();
        char[] out = new char[32];
        for (int i = 0; i < 16; i++) {
            int v = digest[i] & 0xFF;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 0x0F];
        }
        return new String(out);
    }

    private ChunkSectionVoxels sectionAt(int worldX, int y, int worldZ) {
        return sections.get(packSection(
            Math.floorDiv(worldX, 16),
            Math.floorDiv(y, 16),
            Math.floorDiv(worldZ, 16)));
    }

    static int localIndex(int worldX, int y, int worldZ) {
        int lx = Math.floorMod(worldX, 16);
        int ly = Math.floorMod(y, 16);
        int lz = Math.floorMod(worldZ, 16);
        return (ly << 8) | (lz << 4) | lx;
    }

    static final class ChunkSectionVoxels {
        final byte[] flags = new byte[4096];
        final byte[] coverage = new byte[4096];
    }
}
