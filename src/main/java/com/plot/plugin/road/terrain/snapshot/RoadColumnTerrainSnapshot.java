package com.plot.plugin.road.terrain.snapshot;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.BudgetStatus;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.CaptureOutcome;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.RequestBudgetSession;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;

/**
 * Phase 2.6.4.2B.1-Final (B.1-02 / TSF03 / TSF04 / TSF06): Level-1 不可变列级地形快照。
 * <p>
 * 按 16×16 区块瓦片（{@link ChunkColumnTile}）以原始数组紧凑存储走廊覆盖列，
 * 采用按排序区块键的确定性 SHA-256 内容指纹（覆盖完整坐标、状态、地表/水面/列顶与世界高度边界，
 * 与输入遍历顺序无关）。
 */
public final class RoadColumnTerrainSnapshot {

    /** 单个 16×16 瓦片的估算堆内存占用（3*int[256] + 2*byte[256] + 对象/Map 条目开销）。 */
    public static final long ESTIMATED_BYTES_PER_TILE = (256L * 4L * 3L) + (256L * 2L) + 192L;
    private static final long BASE_OBJECT_OVERHEAD_BYTES = 256L;

    public enum ColumnState {
        KNOWN_GROUND,
        KNOWN_NO_GROUND,
        UNLOADED_CHUNK,
        UNCAPTURED
    }

    private static final byte STATE_UNCAPTURED = 0;
    private static final byte STATE_KNOWN_GROUND = 1;
    private static final byte STATE_KNOWN_NO_GROUND = 2;
    private static final byte STATE_UNLOADED_CHUNK = 3;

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

    /** 仅对已加载列返回 {@code sampleSurfaceY} 对应值。 */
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
     * 在主线程/安全调用点从实时 {@link TerrainSampler} 一次性捕获 Level-1 不可变列级快照。
     * 共享统一 {@link RequestBudgetSession}；超硬预算时返回显式 {@code BUDGET_EXCEEDED} 且不返回截断快照。
     */
    public static CaptureOutcome<RoadColumnTerrainSnapshot> captureFrom(
            TerrainSampler source,
            ICoordinateService frozenCoordinates,
            Set<Long> worldColumnKeys,
            RoadTerrainSnapshotIdentity baseIdentity,
            RequestBudgetSession budgetSession,
            RoadPreviewCancellationToken cancellationToken) {
        Objects.requireNonNull(source, "source");
        RequestBudgetSession session = budgetSession != null
            ? budgetSession
            : RoadTerrainMemoryBudget.DEFAULT.newRequestSession();
        RoadPreviewCancellationToken cancel = cancellationToken != null
            ? cancellationToken
            : RoadPreviewCancellationToken.none();
        RoadTerrainSnapshotIdentity idBase = baseIdentity != null
            ? baseIdentity
            : RoadTerrainSnapshotIdentity.untrusted(frozenCoordinates);

        if (cancel.isCancelled()) {
            return CaptureOutcome.cancelled(session.currentEstimatedBytes(), cancel.reason());
        }

        long tCaptureStart = System.nanoTime();
        int bottomY = source.worldBottomY();
        int topExclusiveY = source.worldTopExclusiveY();

        if (!session.updateColumnSnapshotBytes(BASE_OBJECT_OVERHEAD_BYTES)) {
            return CaptureOutcome.budgetExceeded(
                session.currentEstimatedBytes(),
                "Level-1 base overhead exceeded unified hard budget (" + session.currentEstimatedBytes()
                    + " > " + session.budget().hardBudgetBytes() + " bytes)");
        }

        if (worldColumnKeys == null || worldColumnKeys.isEmpty()) {
            long captureNs = System.nanoTime() - tCaptureStart;
            long tFp = System.nanoTime();
            String fp = computeDeterministicFingerprint(bottomY, topExclusiveY, Map.of());
            long fpNs = System.nanoTime() - tFp;
            boolean complete = idBase.coverageComplete();
            RoadColumnTerrainSnapshot empty = new RoadColumnTerrainSnapshot(
                bottomY,
                topExclusiveY,
                idBase.withCoverageComplete(complete).withContentFingerprint(fp),
                Map.of(),
                0, 0, 0, 0,
                BASE_OBJECT_OVERHEAD_BYTES,
                captureNs,
                fpNs,
                0L);
            return CaptureOutcome.complete(
                empty, BASE_OBJECT_OVERHEAD_BYTES, session.currentBudgetStatus(), complete);
        }

        AffineInverse inverse = AffineInverse.of(frozenCoordinates);
        Map<Long, ChunkColumnTile> tiles = new HashMap<>();
        long estimatedBytes = BASE_OBJECT_OVERHEAD_BYTES;
        int captured = 0;
        int knownGround = 0;
        int knownNoGround = 0;
        int unloaded = 0;
        long reads = 0L;
        int processed = 0;

        for (long columnKey : worldColumnKeys) {
            if ((++processed & 0xFF) == 0 && cancel.isCancelled()) {
                return CaptureOutcome.cancelled(session.currentEstimatedBytes(), cancel.reason());
            }
            int wx = unpackColumnX(columnKey);
            int wz = unpackColumnZ(columnKey);
            int cx = Math.floorDiv(wx, 16);
            int cz = Math.floorDiv(wz, 16);
            long chunkKey = packChunk(cx, cz);

            ChunkColumnTile tile = tiles.get(chunkKey);
            if (tile == null) {
                long nextBytes = estimatedBytes + ESTIMATED_BYTES_PER_TILE;
                if (!session.updateColumnSnapshotBytes(nextBytes)) {
                    return CaptureOutcome.budgetExceeded(
                        session.currentEstimatedBytes(),
                        "Level-1 column snapshot exceeded unified hard budget (" + session.currentEstimatedBytes()
                            + " > " + session.budget().hardBudgetBytes() + " bytes)");
                }
                tile = new ChunkColumnTile();
                tiles.put(chunkKey, tile);
                estimatedBytes = nextBytes;
            }

            int idx = localIndex(wx, wz);
            if (tile.state[idx] != STATE_UNCAPTURED) {
                continue;
            }

            boolean loaded = source.isChunkLoaded(wx, wz);
            reads++;
            if (!loaded) {
                tile.state[idx] = STATE_UNLOADED_CHUNK;
                tile.groundY[idx] = Integer.MIN_VALUE;
                tile.columnTopY[idx] = Integer.MIN_VALUE;
                tile.waterPresent[idx] = 0;
                tile.waterY[idx] = Integer.MIN_VALUE;
                unloaded++;
                captured++;
                continue;
            }

            Vec2d planPoint = inverse.worldColumnToCanvas(wx, wz);
            OptionalInt ground = source.sampleLoadedSurfaceY(planPoint);
            reads++;
            if (ground.isPresent()) {
                tile.state[idx] = STATE_KNOWN_GROUND;
                tile.groundY[idx] = ground.getAsInt();
                knownGround++;
            } else {
                tile.state[idx] = STATE_KNOWN_NO_GROUND;
                tile.groundY[idx] = source.sampleSurfaceY(planPoint);
                reads++;
                knownNoGround++;
            }

            OptionalInt water = source.findExposedWaterSurface(planPoint);
            reads++;
            if (water.isPresent()) {
                tile.waterPresent[idx] = 1;
                tile.waterY[idx] = water.getAsInt();
            } else {
                tile.waterPresent[idx] = 0;
                tile.waterY[idx] = Integer.MIN_VALUE;
            }

            tile.columnTopY[idx] = source.sampleColumnTopY(planPoint);
            reads++;
            captured++;
        }

        if (cancel.isCancelled()) {
            return CaptureOutcome.cancelled(session.currentEstimatedBytes(), cancel.reason());
        }
        long captureNs = System.nanoTime() - tCaptureStart;

        // TSF03: 确定性顺序全覆盖 SHA-256 指纹（与采集顺序无关）
        long tFp = System.nanoTime();
        String fp = computeDeterministicFingerprint(bottomY, topExclusiveY, tiles);
        long fpNs = System.nanoTime() - tFp;

        boolean complete = idBase.coverageComplete() && unloaded == 0;
        RoadTerrainSnapshotIdentity finalId = idBase
            .withCoverageComplete(complete)
            .withContentFingerprint(fp);

        RoadColumnTerrainSnapshot snapshot = new RoadColumnTerrainSnapshot(
            bottomY,
            topExclusiveY,
            finalId,
            tiles,
            captured,
            knownGround,
            knownNoGround,
            unloaded,
            estimatedBytes,
            captureNs,
            fpNs,
            reads);
        BudgetStatus status = session.currentBudgetStatus();
        return CaptureOutcome.complete(snapshot, estimatedBytes, status, complete);
    }

    /**
     * TSF03: 按升序 chunkKey 确定性哈希世界 Y 边界、完整区块坐标与全部 256 格状态及属性，
     * 严格区分已捕获/未捕获/未加载，并与输入遍历顺序无关。
     */
    private static String computeDeterministicFingerprint(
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

    private static int localIndex(int worldX, int worldZ) {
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

    private static final class ChunkColumnTile {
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

    /**
     * 冻结坐标投影的仿射逆变换，将世界列坐标 {@code (worldX, worldZ)} 反算为画布平面点。
     */
    private static final class AffineInverse {
        private final boolean identity;
        private final double oX;
        private final double oZ;
        private final double inv00;
        private final double inv01;
        private final double inv10;
        private final double inv11;

        private AffineInverse(
                boolean identity,
                double oX, double oZ,
                double inv00, double inv01, double inv10, double inv11) {
            this.identity = identity;
            this.oX = oX;
            this.oZ = oZ;
            this.inv00 = inv00;
            this.inv01 = inv01;
            this.inv10 = inv10;
            this.inv11 = inv11;
        }

        static AffineInverse of(ICoordinateService coordinates) {
            if (coordinates == null) {
                return new AffineInverse(true, 0.0, 0.0, 1.0, 0.0, 0.0, 1.0);
            }
            Vec2d o = coordinates.canvasToMinecraftWorld(new Vec2d(0.0, 0.0));
            Vec2d ux = coordinates.canvasToMinecraftWorld(new Vec2d(1.0, 0.0));
            Vec2d uz = coordinates.canvasToMinecraftWorld(new Vec2d(0.0, 1.0));
            if (o == null || ux == null || uz == null) {
                return new AffineInverse(true, 0.0, 0.0, 1.0, 0.0, 0.0, 1.0);
            }
            double a = ux.x - o.x;
            double b = uz.x - o.x;
            double c = ux.y - o.y;
            double d = uz.y - o.y;
            double det = a * d - b * c;
            if (!Double.isFinite(det) || Math.abs(det) < 1e-12) {
                return new AffineInverse(true, 0.0, 0.0, 1.0, 0.0, 0.0, 1.0);
            }
            return new AffineInverse(
                false, o.x, o.y,
                d / det, -b / det, -c / det, a / det);
        }

        Vec2d worldColumnToCanvas(int worldX, int worldZ) {
            if (identity) {
                return new Vec2d(worldX, worldZ);
            }
            double dx = worldX - oX;
            double dz = worldZ - oZ;
            return new Vec2d(inv00 * dx + inv01 * dz, inv10 * dx + inv11 * dz);
        }
    }
}
