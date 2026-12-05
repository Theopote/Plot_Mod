package com.plot.plugin.road.terrain.snapshot;

import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.BudgetStatus;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.CaptureOutcome;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Phase 2.6.4.2B.1 (B.1-02 & B.1-03): Level-2 稀疏 3D 施工体素不可变快照。
 * <p>
 * 按 16×16×16 稀疏区块段（{@link ChunkSectionVoxels}）存储紧凑 8 位 {@code VoxelFlags}
 * 与独立覆盖状态，不缓存任意 {@code BlockState} 对象，也不持有任何实时 {@code World} 引用。
 * <ul>
 *   <li>Bit 0 ({@code 0x01}): {@link #FLAG_ENGINEERING_SOLID} ({@code isSolidBlock})</li>
 *   <li>Bit 1 ({@code 0x02}): {@link #FLAG_FLUID} ({@code isFluidBlock})</li>
 *   <li>Bit 2 ({@code 0x04}): {@link #FLAG_GRAVITY} ({@code isGravityAffectedBlock})</li>
 *   <li>Bit 3 ({@code 0x08}): {@link #FLAG_DECORATION} ({@code isRoadClearableDecoration})</li>
 *   <li>Bit 4 ({@code 0x10}): {@link #FLAG_CONSTRUCTION_OBSTRUCTION} ({@code isConstructionVolumeObstruction})</li>
 *   <li>Bit 5 ({@code 0x20}): {@link #FLAG_WIRE_OBSTRUCTION} ({@code isWireObstruction})</li>
 *   <li>Bits 6–7: 保留扩展位</li>
 * </ul>
 * 覆盖状态独立存储，严格区分“已捕获空气（{@code CAPTURED && flags == 0}）”、“未加载区块”、
 * “未捕获”与“越界”。
 */
public final class RoadVolumeTerrainSnapshot {

    public static final byte FLAG_ENGINEERING_SOLID = 1 << 0;
    public static final byte FLAG_FLUID = 1 << 1;
    public static final byte FLAG_GRAVITY = 1 << 2;
    public static final byte FLAG_DECORATION = 1 << 3;
    public static final byte FLAG_CONSTRUCTION_OBSTRUCTION = 1 << 4;
    public static final byte FLAG_WIRE_OBSTRUCTION = 1 << 5;

    /** 单个 16×16×16 稀疏区块段的估算堆内存占用（2 * byte[4096] + 对象/Map 条目开销）。 */
    public static final long ESTIMATED_BYTES_PER_SECTION = (4096L * 2L) + 192L;
    private static final long BASE_OBJECT_OVERHEAD_BYTES = 256L;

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

    private static final byte STATE_UNCAPTURED = 0;
    private static final byte STATE_CAPTURED = 1;
    private static final byte STATE_UNLOADED_CHUNK = 2;

    private final int worldBottomY;
    private final int worldTopExclusiveY;
    private final RoadTerrainSnapshotIdentity identity;
    private final Map<Long, ChunkSectionVoxels> sections;
    private final long capturedVoxelCount;
    private final long unloadedVoxelCount;
    private final long estimatedMemoryBytes;

    private RoadVolumeTerrainSnapshot(
            int worldBottomY,
            int worldTopExclusiveY,
            RoadTerrainSnapshotIdentity identity,
            Map<Long, ChunkSectionVoxels> sections,
            long capturedVoxelCount,
            long unloadedVoxelCount,
            long estimatedMemoryBytes) {
        this.worldBottomY = worldBottomY;
        this.worldTopExclusiveY = worldTopExclusiveY;
        this.identity = Objects.requireNonNull(identity, "identity");
        this.sections = Collections.unmodifiableMap(sections);
        this.capturedVoxelCount = capturedVoxelCount;
        this.unloadedVoxelCount = unloadedVoxelCount;
        this.estimatedMemoryBytes = estimatedMemoryBytes;
    }

    /**
     * 将 3D 区块段坐标打包为 64 位无碰撞键（21 位 X、21 位 Z、22 位 Y，支持 ±16M 格范围）。
     */
    public static long packSection(int sectionX, int sectionY, int sectionZ) {
        long sx = sectionX & 0x1FFFFFL;
        long sz = sectionZ & 0x1FFFFFL;
        long sy = sectionY & 0x3FFFFFL;
        return (sx << 43) | (sz << 22) | sy;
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

    public boolean isInWorldYRange(int y) {
        return y >= worldBottomY && y < worldTopExclusiveY;
    }

    public VoxelCoverageState coverageState(int worldX, int y, int worldZ) {
        if (!isInWorldYRange(y)) {
            return VoxelCoverageState.OUT_OF_RANGE;
        }
        ChunkSectionVoxels section = sectionAt(worldX, y, worldZ);
        if (section == null) {
            return VoxelCoverageState.UNCAPTURED;
        }
        return switch (section.coverage[localIndex(worldX, y, worldZ)]) {
            case STATE_CAPTURED -> VoxelCoverageState.CAPTURED;
            case STATE_UNLOADED_CHUNK -> VoxelCoverageState.UNLOADED_CHUNK;
            default -> VoxelCoverageState.UNCAPTURED;
        };
    }

    /**
     * 读取原始 8 位标志字节（调用方须先确认 {@link #coverageState} 为 {@link VoxelCoverageState#CAPTURED}）。
     */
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

    /**
     * 在主线程/安全调用点从实时 {@link TerrainSampler} 按稀疏列 Y 区间一次性捕获 Level-2 体素快照。
     * 所有 6 个工程标志独立采样，严禁互相推导；超出硬预算时返回显式 {@code BUDGET_EXCEEDED} 且不返回截断快照。
     */
    public static CaptureOutcome<RoadVolumeTerrainSnapshot> captureFrom(
            TerrainSampler source,
            Collection<ColumnYRange> columnRanges,
            RoadTerrainSnapshotIdentity baseIdentity,
            RoadTerrainMemoryBudget budget,
            RoadPreviewCancellationToken cancellationToken) {
        Objects.requireNonNull(source, "source");
        RoadTerrainMemoryBudget effectiveBudget = budget != null ? budget : RoadTerrainMemoryBudget.DEFAULT;
        RoadPreviewCancellationToken cancel = cancellationToken != null
            ? cancellationToken
            : RoadPreviewCancellationToken.none();
        RoadTerrainSnapshotIdentity idBase = baseIdentity != null
            ? baseIdentity
            : RoadTerrainSnapshotIdentity.untrusted(null);

        if (cancel.isCancelled()) {
            return CaptureOutcome.cancelled(0L, cancel.reason());
        }

        int bottomY = source.worldBottomY();
        int topExclusiveY = source.worldTopExclusiveY();
        if (columnRanges == null || columnRanges.isEmpty()) {
            RoadVolumeTerrainSnapshot empty = new RoadVolumeTerrainSnapshot(
                bottomY,
                topExclusiveY,
                idBase.withContentFingerprint("vol:empty"),
                Map.of(),
                0L, 0L,
                BASE_OBJECT_OVERHEAD_BYTES);
            return CaptureOutcome.complete(
                empty, BASE_OBJECT_OVERHEAD_BYTES, effectiveBudget.evaluate(BASE_OBJECT_OVERHEAD_BYTES));
        }

        Map<Long, ChunkSectionVoxels> sections = new HashMap<>();
        long estimatedBytes = BASE_OBJECT_OVERHEAD_BYTES;
        long capturedVoxels = 0L;
        long unloadedVoxels = 0L;
        long fpHi = 0x517CC1B727220A95L;
        long fpLo = 0x9E3779B97F4A7C15L;
        int colCounter = 0;

        for (ColumnYRange range : columnRanges) {
            if (range == null) {
                continue;
            }
            if ((++colCounter & 0x3F) == 0 && cancel.isCancelled()) {
                return CaptureOutcome.cancelled(estimatedBytes, cancel.reason());
            }

            int wx = range.worldX();
            int wz = range.worldZ();
            int clampedMinY = Math.max(bottomY, range.minY());
            int clampedMaxY = Math.min(topExclusiveY - 1, range.maxY());
            if (clampedMaxY < clampedMinY) {
                continue;
            }

            boolean chunkLoaded = source.isChunkLoaded(wx, wz);
            int sx = Math.floorDiv(wx, 16);
            int sz = Math.floorDiv(wz, 16);
            int lx = Math.floorMod(wx, 16);
            int lz = Math.floorMod(wz, 16);

            int currentSy = Integer.MIN_VALUE;
            ChunkSectionVoxels currentSection = null;

            for (int y = clampedMinY; y <= clampedMaxY; y++) {
                int sy = Math.floorDiv(y, 16);
                if (sy != currentSy) {
                    currentSy = sy;
                    long sectionKey = packSection(sx, sy, sz);
                    currentSection = sections.get(sectionKey);
                    if (currentSection == null) {
                        long nextBytes = estimatedBytes + ESTIMATED_BYTES_PER_SECTION;
                        if (effectiveBudget.exceedsHardBudget(nextBytes)) {
                            return CaptureOutcome.budgetExceeded(
                                nextBytes,
                                "Level-2 volume snapshot exceeded hard budget (" + nextBytes
                                    + " > " + effectiveBudget.hardBudgetBytes() + " bytes)");
                        }
                        currentSection = new ChunkSectionVoxels();
                        sections.put(sectionKey, currentSection);
                        estimatedBytes = nextBytes;
                    }
                }

                int ly = Math.floorMod(y, 16);
                int idx = (ly << 8) | (lz << 4) | lx;
                if (currentSection.coverage[idx] != STATE_UNCAPTURED) {
                    continue;
                }

                if (!chunkLoaded) {
                    currentSection.coverage[idx] = STATE_UNLOADED_CHUNK;
                    currentSection.flags[idx] = 0;
                    unloadedVoxels++;
                    continue;
                }

                // B.1-03: 六个工程标志全部独立采样，严禁互相推导
                byte flags = 0;
                if (source.isSolidBlock(wx, y, wz)) {
                    flags |= FLAG_ENGINEERING_SOLID;
                }
                if (source.isFluidBlock(wx, y, wz)) {
                    flags |= FLAG_FLUID;
                }
                if (source.isGravityAffectedBlock(wx, y, wz)) {
                    flags |= FLAG_GRAVITY;
                }
                if (source.isRoadClearableDecoration(wx, y, wz)) {
                    flags |= FLAG_DECORATION;
                }
                if (source.isConstructionVolumeObstruction(wx, y, wz)) {
                    flags |= FLAG_CONSTRUCTION_OBSTRUCTION;
                }
                if (source.isWireObstruction(wx, y, wz)) {
                    flags |= FLAG_WIRE_OBSTRUCTION;
                }

                currentSection.coverage[idx] = STATE_CAPTURED;
                currentSection.flags[idx] = flags;
                capturedVoxels++;

                if (flags != 0) {
                    long voxelHash = (((long) wx) << 40) ^ (((long) wz & 0xFFFFFL) << 20)
                        ^ ((long) y & 0xFFFL) ^ ((long) (flags & 0xFF) << 12);
                    fpHi = mix64(fpHi ^ voxelHash);
                    fpLo = mix64(fpLo + voxelHash + 0x94D049BB133111EBL);
                }
            }
        }

        if (cancel.isCancelled()) {
            return CaptureOutcome.cancelled(estimatedBytes, cancel.reason());
        }

        String fp = String.format("%016x%016x", fpHi, fpLo);
        boolean complete = idBase.coverageComplete() && unloadedVoxels == 0L;
        RoadTerrainSnapshotIdentity finalId = idBase
            .withCoverageComplete(complete)
            .withContentFingerprint(fp);

        RoadVolumeTerrainSnapshot snapshot = new RoadVolumeTerrainSnapshot(
            bottomY,
            topExclusiveY,
            finalId,
            sections,
            capturedVoxels,
            unloadedVoxels,
            estimatedBytes);
        BudgetStatus status = effectiveBudget.evaluate(estimatedBytes);
        return CaptureOutcome.complete(snapshot, estimatedBytes, status);
    }

    private ChunkSectionVoxels sectionAt(int worldX, int y, int worldZ) {
        return sections.get(packSection(
            Math.floorDiv(worldX, 16),
            Math.floorDiv(y, 16),
            Math.floorDiv(worldZ, 16)));
    }

    private static int localIndex(int worldX, int y, int worldZ) {
        int lx = Math.floorMod(worldX, 16);
        int ly = Math.floorMod(y, 16);
        int lz = Math.floorMod(worldZ, 16);
        return (ly << 8) | (lz << 4) | lx;
    }

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static final class ChunkSectionVoxels {
        final byte[] flags = new byte[4096];
        final byte[] coverage = new byte[4096];
    }
}
