package com.plot.plugin.road.terrain.snapshot;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.CaptureOutcome;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.RequestBudgetSession;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;

/**
 * Phase 2.6.4.2B.2 (B.1-02 / TSF03 / B2-01 / B2-04): Level-1 不可变列级地形快照。
 * <p>
 * 同步 {@link #captureFrom} 与分帧 {@link RoadColumnTerrainCaptureJob} 共享同一采集核心与确定性 SHA-256 指纹实现，
 * 保证分帧采集与同步采集 100% 等价；冻结时零拷贝移交瓦片所有权。
 */
public final class RoadColumnTerrainSnapshot {

    /** 单个 16×16 瓦片的估算堆内存占用（3*int[256] + 2*byte[256] + 对象/Map 条目开销）。 */
    public static final long ESTIMATED_BYTES_PER_TILE = (256L * 4L * 3L) + (256L * 2L) + 192L;
    static final long BASE_OBJECT_OVERHEAD_BYTES = 256L;

    public enum ColumnState {
        KNOWN_GROUND,
        KNOWN_NO_GROUND,
        UNLOADED_CHUNK,
        UNCAPTURED
    }

    static final byte STATE_UNCAPTURED = 0;
    static final byte STATE_KNOWN_GROUND = 1;
    static final byte STATE_KNOWN_NO_GROUND = 2;
    static final byte STATE_UNLOADED_CHUNK = 3;

    private final int worldBottomY;
    private final int worldTopExclusiveY;
    private final RoadTerrainSnapshotIdentity identity;
    private final Map<Long, ChunkColumnTile> tiles;
    private final int capturedColumnCount;
    private final int knownGroundCount;
    private final int knownNoGroundCount;
    private final int unloadedColumnCount;
    private final long estimatedMemoryBytes;
    private final long captureNanos;
    private final long fingerprintNanos;
    private final long underlyingReads;

    private RoadColumnTerrainSnapshot(
            int worldBottomY,
            int worldTopExclusiveY,
            RoadTerrainSnapshotIdentity identity,
            Map<Long, ChunkColumnTile> tiles,
            int capturedColumnCount,
            int knownGroundCount,
            int knownNoGroundCount,
            int unloadedColumnCount,
            long estimatedMemoryBytes,
            long captureNanos,
            long fingerprintNanos,
            long underlyingReads) {
        this.worldBottomY = worldBottomY;
        this.worldTopExclusiveY = worldTopExclusiveY;
        this.identity = Objects.requireNonNull(identity, "identity");
        this.tiles = Collections.unmodifiableMap(tiles);
        this.capturedColumnCount = capturedColumnCount;
        this.knownGroundCount = knownGroundCount;
        this.knownNoGroundCount = knownNoGroundCount;
        this.unloadedColumnCount = unloadedColumnCount;
        this.estimatedMemoryBytes = estimatedMemoryBytes;
        this.captureNanos = captureNanos;
        this.fingerprintNanos = fingerprintNanos;
        this.underlyingReads = underlyingReads;
    }

    /** B2-04: 仅由 {@link RoadColumnTerrainCaptureJob} 冻结所有权后零拷贝构造。 */
    static RoadColumnTerrainSnapshot fromFrozenTiles(
            int worldBottomY,
            int worldTopExclusiveY,
            RoadTerrainSnapshotIdentity identity,
            Map<Long, ChunkColumnTile> ownedTiles,
            int capturedColumnCount,
            int knownGroundCount,
            int knownNoGroundCount,
            int unloadedColumnCount,
            long estimatedMemoryBytes,
            long captureNanos,
            long fingerprintNanos,
            long underlyingReads) {
        return new RoadColumnTerrainSnapshot(
            worldBottomY, worldTopExclusiveY, identity, ownedTiles,
            capturedColumnCount, knownGroundCount, knownNoGroundCount, unloadedColumnCount,
            estimatedMemoryBytes, captureNanos, fingerprintNanos, underlyingReads);
    }

    public static long packColumn(int worldX, int worldZ) {
        return ((long) worldX << 32) ^ (worldZ & 0xffffffffL);
    }

    public static int unpackColumnX(long columnKey) {
        return (int) (columnKey >> 32);
    }

    public static int unpackColumnZ(long columnKey) {
        return (int) columnKey;
    }

    public static long packChunk(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) ^ (chunkZ & 0xffffffffL);
    }

    public static int unpackChunkX(long chunkKey) {
        return (int) (chunkKey >> 32);
    }

    public static int unpackChunkZ(long chunkKey) {
        return (int) chunkKey;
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

    public int tileCount() {
        return tiles.size();
    }

    public int capturedColumnCount() {
        return capturedColumnCount;
    }

    public int knownGroundCount() {
        return knownGroundCount;
    }

    public int knownNoGroundCount() {
        return knownNoGroundCount;
    }

    public int unloadedColumnCount() {
        return unloadedColumnCount;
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

    public long underlyingReads() {
        return underlyingReads;
    }

    public boolean isCaptured(int worldX, int worldZ) {
        return columnState(worldX, worldZ) != ColumnState.UNCAPTURED;
    }

    public ColumnState columnState(int worldX, int worldZ) {
        ChunkColumnTile tile = tileAt(worldX, worldZ);
        if (tile == null) {
            return ColumnState.UNCAPTURED;
        }
        return decodeState(tile.state[localIndex(worldX, worldZ)]);
    }

    public boolean isChunkLoaded(int worldX, int worldZ) {
        ColumnState state = columnState(worldX, worldZ);
        return state == ColumnState.KNOWN_GROUND || state == ColumnState.KNOWN_NO_GROUND;
    }

    public OptionalInt groundSurfaceY(int worldX, int worldZ) {
        ChunkColumnTile tile = tileAt(worldX, worldZ);
        if (tile == null) {
            return OptionalInt.empty();
        }
        int idx = localIndex(worldX, worldZ);
        if (tile.state[idx] == STATE_KNOWN_GROUND) {
            return OptionalInt.of(tile.groundY[idx]);
        }
        return OptionalInt.empty();
    }

    public int fallbackSurfaceY(int worldX, int worldZ) {
        ChunkColumnTile tile = tileAt(worldX, worldZ);
        if (tile == null) {
            return TerrainSampler.DEFAULT_SEA_LEVEL;
        }
        return tile.groundY[localIndex(worldX, worldZ)];
    }

    public OptionalInt exposedWaterSurfaceY(int worldX, int worldZ) {
        ChunkColumnTile tile = tileAt(worldX, worldZ);
        if (tile == null) {
            return OptionalInt.empty();
        }
        int idx = localIndex(worldX, worldZ);
        byte st = tile.state[idx];
        if ((st == STATE_KNOWN_GROUND || st == STATE_KNOWN_NO_GROUND) && tile.waterPresent[idx] != 0) {
            return OptionalInt.of(tile.waterY[idx]);
        }
        return OptionalInt.empty();
    }

    public int columnTopY(int worldX, int worldZ) {
        ChunkColumnTile tile = tileAt(worldX, worldZ);
        if (tile == null) {
            return TerrainSampler.DEFAULT_SEA_LEVEL;
        }
        return tile.columnTopY[localIndex(worldX, worldZ)];
    }

    public static CaptureOutcome<RoadColumnTerrainSnapshot> captureFrom(
            TerrainSampler source,
            ICoordinateService frozenCoordinates,
            Set<Long> worldColumnKeys,
            RoadTerrainSnapshotIdentity baseIdentity,
            RoadTerrainMemoryBudget budget,
            RoadPreviewCancellationToken cancellationToken) {
        RoadTerrainMemoryBudget effectiveBudget = budget != null ? budget : RoadTerrainMemoryBudget.DEFAULT;
        return captureFrom(source, frozenCoordinates, worldColumnKeys, baseIdentity,
            effectiveBudget.newRequestSession(), cancellationToken);
    }

    /**
     * B2-01: 同步捕获直接委托给 {@link RoadColumnTerrainCaptureJob}，保证单源语义与指纹 100% 一致。
     */
    public static CaptureOutcome<RoadColumnTerrainSnapshot> captureFrom(
            TerrainSampler source,
            ICoordinateService frozenCoordinates,
            Set<Long> worldColumnKeys,
            RoadTerrainSnapshotIdentity baseIdentity,
            RequestBudgetSession budgetSession,
            RoadPreviewCancellationToken cancellationToken) {
        RoadColumnTerrainCaptureJob job = new RoadColumnTerrainCaptureJob(
            source, frozenCoordinates, worldColumnKeys, baseIdentity, budgetSession, cancellationToken);
        RoadColumnTerrainCaptureJob.StepResult res = job.step(
            Long.MAX_VALUE, Integer.MAX_VALUE, System::nanoTime, () -> true);
        if (res.status() == RoadColumnTerrainCaptureJob.StepStatus.BUDGET_EXCEEDED) {
            return CaptureOutcome.budgetExceeded(job.budgetSession().peakEstimatedBytes(), res.detail());
        }
        if (res.status() == RoadColumnTerrainCaptureJob.StepStatus.CANCELLED
                || res.status() == RoadColumnTerrainCaptureJob.StepStatus.INVALIDATED) {
            return CaptureOutcome.cancelled(job.budgetSession().currentEstimatedBytes(), res.detail());
        }
        return job.sealForBackgroundFingerprint().finalizeSnapshot();
    }

    /** TSF03: 按升序 chunkKey 确定性哈希世界 Y 边界、完整区块坐标与全部 256 格状态及属性。 */
    static String computeDeterministicFingerprint(
            int bottomY, int topExclusiveY, Map<Long, ChunkColumnTile> tiles) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            ByteBuffer header = ByteBuffer.allocate(16);
            header.putInt(0x4C31434F); // "L1CO"
            header.putInt(bottomY);
            header.putInt(topExclusiveY);
            header.putInt(tiles.size());
            md.update(header.array());

            if (!tiles.isEmpty()) {
                long[] sortedKeys = new long[tiles.size()];
                int k = 0;
                for (Long key : tiles.keySet()) {
                    sortedKeys[k++] = key;
                }
                Arrays.sort(sortedKeys);

                ByteBuffer tileBuf = ByteBuffer.allocate(8 + 256 * 2 + 256 * 4 * 3);
                for (long chunkKey : sortedKeys) {
                    ChunkColumnTile tile = tiles.get(chunkKey);
                    tileBuf.clear();
                    tileBuf.putInt(unpackChunkX(chunkKey));
                    tileBuf.putInt(unpackChunkZ(chunkKey));
                    tileBuf.put(tile.state);
                    tileBuf.put(tile.waterPresent);
                    for (int i = 0; i < 256; i++) {
                        tileBuf.putInt(tile.groundY[i]);
                    }
                    for (int i = 0; i < 256; i++) {
                        tileBuf.putInt(tile.waterY[i]);
                    }
                    for (int i = 0; i < 256; i++) {
                        tileBuf.putInt(tile.columnTopY[i]);
                    }
                    md.update(tileBuf.array());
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

    private ChunkColumnTile tileAt(int worldX, int worldZ) {
        return tiles.get(packChunk(Math.floorDiv(worldX, 16), Math.floorDiv(worldZ, 16)));
    }

    static int localIndex(int worldX, int worldZ) {
        return (Math.floorMod(worldZ, 16) << 4) | Math.floorMod(worldX, 16);
    }

    private static ColumnState decodeState(byte raw) {
        return switch (raw) {
            case STATE_KNOWN_GROUND -> ColumnState.KNOWN_GROUND;
            case STATE_KNOWN_NO_GROUND -> ColumnState.KNOWN_NO_GROUND;
            case STATE_UNLOADED_CHUNK -> ColumnState.UNLOADED_CHUNK;
            default -> ColumnState.UNCAPTURED;
        };
    }

    static final class ChunkColumnTile {
        final int[] groundY = new int[256];
        final int[] waterY = new int[256];
        final int[] columnTopY = new int[256];
        final byte[] state = new byte[256];
        final byte[] waterPresent = new byte[256];

        ChunkColumnTile() {
            Arrays.fill(groundY, Integer.MIN_VALUE);
            Arrays.fill(waterY, Integer.MIN_VALUE);
            Arrays.fill(columnTopY, Integer.MIN_VALUE);
        }
    }

    static final class AffineInverse {
        private final boolean identity;
        private final com.plot.api.world.WorldProjectionSnapshot exactProjection;
        private final double oX;
        private final double oZ;
        private final double inv00;
        private final double inv01;
        private final double inv10;
        private final double inv11;

        private AffineInverse(
                boolean identity,
                com.plot.api.world.WorldProjectionSnapshot exactProjection,
                double oX, double oZ,
                double inv00, double inv01, double inv10, double inv11) {
            this.identity = identity;
            this.exactProjection = exactProjection;
            this.oX = oX;
            this.oZ = oZ;
            this.inv00 = inv00;
            this.inv01 = inv01;
            this.inv10 = inv10;
            this.inv11 = inv11;
        }

        static AffineInverse of(ICoordinateService coordinates) {
            if (coordinates == null) {
                return new AffineInverse(true, null, 0.0, 0.0, 1.0, 0.0, 0.0, 1.0);
            }
            var captured = coordinates.captureProjection();
            if (captured != null && captured.isValid()) {
                return new AffineInverse(false, captured, 0.0, 0.0, 1.0, 0.0, 0.0, 1.0);
            }
            double step = 1000.0;
            Vec2d o = coordinates.canvasToMinecraftWorld(new Vec2d(0.0, 0.0));
            Vec2d ux = coordinates.canvasToMinecraftWorld(new Vec2d(step, 0.0));
            Vec2d uz = coordinates.canvasToMinecraftWorld(new Vec2d(0.0, step));
            if (o == null || ux == null || uz == null) {
                return new AffineInverse(true, null, 0.0, 0.0, 1.0, 0.0, 0.0, 1.0);
            }
            double a = (ux.x - o.x) / step;
            double b = (uz.x - o.x) / step;
            double c = (ux.y - o.y) / step;
            double d = (uz.y - o.y) / step;
            double det = a * d - b * c;
            if (!Double.isFinite(det) || Math.abs(det) < 1e-12) {
                return new AffineInverse(true, null, 0.0, 0.0, 1.0, 0.0, 0.0, 1.0);
            }
            return new AffineInverse(
                false, null, o.x, o.y,
                d / det, -b / det, -c / det, a / det);
        }

        Vec2d worldColumnToCanvas(int worldX, int worldZ) {
            if (exactProjection != null) {
                return exactProjection.toCanvas(new Vec2d(worldX, worldZ));
            }
            if (identity) {
                return new Vec2d(worldX, worldZ);
            }
            double dx = worldX - oX;
            double dz = worldZ - oZ;
            return new Vec2d(inv00 * dx + inv01 * dz, inv10 * dx + inv11 * dz);
        }
    }
}
