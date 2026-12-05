package com.plot.plugin.road.terrain.snapshot;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.BudgetStatus;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.CaptureOutcome;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;

/**
 * Phase 2.6.4.2B.1 (B.1-02): Level-1 不可变列级地形快照。
 * <p>
 * 按 16×16 区块瓦片（{@link ChunkColumnTile}）以原始数组紧凑存储走廊覆盖列的：
 * <ul>
 *   <li>工程地表高程（{@code sampleLoadedSurfaceY} / {@code sampleSurfaceY}）</li>
 *   <li>裸露水面高程（{@code findExposedWaterSurface}）</li>
 *   <li>列顶高程（{@code sampleColumnTopY}）</li>
 *   <li>显式覆盖与加载状态（{@link ColumnState}）：区分已知地面、已知无地面、未加载区块与未捕获</li>
 * </ul>
 * 本快照不持有任何实时 {@code World}、{@code TerrainSampler} 或可变缓存引用，构造后完全不可变，
 * 可安全跨越后台线程并发只读访问。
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

    private RoadColumnTerrainSnapshot(
            int worldBottomY,
            int worldTopExclusiveY,
            RoadTerrainSnapshotIdentity identity,
            Map<Long, ChunkColumnTile> tiles,
            int capturedColumnCount,
            int knownGroundCount,
            int knownNoGroundCount,
            int unloadedColumnCount,
            long estimatedMemoryBytes) {
        this.worldBottomY = worldBottomY;
        this.worldTopExclusiveY = worldTopExclusiveY;
        this.identity = Objects.requireNonNull(identity, "identity");
        this.tiles = Collections.unmodifiableMap(tiles);
        this.capturedColumnCount = capturedColumnCount;
        this.knownGroundCount = knownGroundCount;
        this.knownNoGroundCount = knownNoGroundCount;
        this.unloadedColumnCount = unloadedColumnCount;
        this.estimatedMemoryBytes = estimatedMemoryBytes;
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

    /**
     * 仅对已捕获列返回 {@code sampleSurfaceY} 对应值（{@code KNOWN_NO_GROUND} 返回捕获时的回退高度，
     * {@code UNLOADED_CHUNK} 返回 {@link TerrainSampler#DEFAULT_SEA_LEVEL}）。
     */
    public int fallbackSurfaceY(int worldX, int worldZ) {
        ChunkColumnTile tile = tileAt(worldX, worldZ);
        if (tile == null) {
            return TerrainSampler.DEFAULT_SEA_LEVEL;
        }
        int idx = localIndex(worldX, worldZ);
        return tile.groundY[idx];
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

    /**
     * 在主线程/安全调用点从实时 {@link TerrainSampler} 一次性捕获 Level-1 不可变列级快照。
     * 超出硬预算时立即返回 {@link RoadTerrainMemoryBudget.CaptureStatus#BUDGET_EXCEEDED}，
     * 绝不返回截断快照。
     */
    public static CaptureOutcome<RoadColumnTerrainSnapshot> captureFrom(
            TerrainSampler source,
            ICoordinateService frozenCoordinates,
            Set<Long> worldColumnKeys,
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
            : RoadTerrainSnapshotIdentity.untrusted(frozenCoordinates);

        if (cancel.isCancelled()) {
            return CaptureOutcome.cancelled(0L, cancel.reason());
        }

        int bottomY = source.worldBottomY();
        int topExclusiveY = source.worldTopExclusiveY();
        if (worldColumnKeys == null || worldColumnKeys.isEmpty()) {
            RoadColumnTerrainSnapshot empty = new RoadColumnTerrainSnapshot(
                bottomY,
                topExclusiveY,
                idBase.withContentFingerprint("col:empty"),
                Map.of(),
                0, 0, 0, 0,
                BASE_OBJECT_OVERHEAD_BYTES);
            return CaptureOutcome.complete(
                empty, BASE_OBJECT_OVERHEAD_BYTES, effectiveBudget.evaluate(BASE_OBJECT_OVERHEAD_BYTES));
        }

        AffineInverse inverse = AffineInverse.of(frozenCoordinates);
        Map<Long, ChunkColumnTile> tiles = new HashMap<>();
        long estimatedBytes = BASE_OBJECT_OVERHEAD_BYTES;
        int captured = 0;
        int knownGround = 0;
        int knownNoGround = 0;
        int unloaded = 0;
        long fpHi = 0x9E3779B97F4A7C15L;
        long fpLo = 0xBF58476D1CE4E5B9L;
        int processed = 0;

        for (long columnKey : worldColumnKeys) {
            if ((++processed & 0xFF) == 0 && cancel.isCancelled()) {
                return CaptureOutcome.cancelled(estimatedBytes, cancel.reason());
            }
            int wx = unpackColumnX(columnKey);
            int wz = unpackColumnZ(columnKey);
            int cx = Math.floorDiv(wx, 16);
            int cz = Math.floorDiv(wz, 16);
            long chunkKey = packChunk(cx, cz);

            ChunkColumnTile tile = tiles.get(chunkKey);
            if (tile == null) {
                long nextBytes = estimatedBytes + ESTIMATED_BYTES_PER_TILE;
                if (effectiveBudget.exceedsHardBudget(nextBytes)) {
                    return CaptureOutcome.budgetExceeded(
                        nextBytes,
                        "Level-1 column snapshot exceeded hard budget (" + nextBytes
                            + " > " + effectiveBudget.hardBudgetBytes() + " bytes)");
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
            if (!loaded) {
                tile.state[idx] = STATE_UNLOADED_CHUNK;
                tile.groundY[idx] = TerrainSampler.DEFAULT_SEA_LEVEL;
                tile.columnTopY[idx] = TerrainSampler.DEFAULT_SEA_LEVEL;
                tile.waterPresent[idx] = 0;
                tile.waterY[idx] = Integer.MIN_VALUE;
                unloaded++;
                captured++;
                fpHi = mix64(fpHi ^ columnKey ^ 0x33L);
                continue;
            }

            Vec2d planPoint = inverse.worldColumnToCanvas(wx, wz);
            OptionalInt ground = source.sampleLoadedSurfaceY(planPoint);
            int groundVal;
            if (ground.isPresent()) {
                groundVal = ground.getAsInt();
                tile.state[idx] = STATE_KNOWN_GROUND;
                tile.groundY[idx] = groundVal;
                knownGround++;
            } else {
                groundVal = source.sampleSurfaceY(planPoint);
                tile.state[idx] = STATE_KNOWN_NO_GROUND;
                tile.groundY[idx] = groundVal;
                knownNoGround++;
            }

            OptionalInt water = source.findExposedWaterSurface(planPoint);
            if (water.isPresent()) {
                tile.waterPresent[idx] = 1;
                tile.waterY[idx] = water.getAsInt();
            } else {
                tile.waterPresent[idx] = 0;
                tile.waterY[idx] = Integer.MIN_VALUE;
            }

            int topY = source.sampleColumnTopY(planPoint);
            tile.columnTopY[idx] = topY;
            captured++;

            long sampleHash = columnKey * 31L
                ^ ((long) groundVal << 16)
                ^ ((long) topY << 4)
                ^ (tile.waterPresent[idx] != 0 ? ((long) tile.waterY[idx] << 32) : 0x55AA55AAL)
                ^ tile.state[idx];
            fpHi = mix64(fpHi ^ sampleHash);
            fpLo = mix64(fpLo + sampleHash + 0x94D049BB133111EBL);
        }

        if (cancel.isCancelled()) {
            return CaptureOutcome.cancelled(estimatedBytes, cancel.reason());
        }

        String fp = String.format("%016x%016x", fpHi, fpLo);
        // 含未加载区块时视为覆盖不完整（不能标记为可信增量缓存身份）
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
            estimatedBytes);
        BudgetStatus status = effectiveBudget.evaluate(estimatedBytes);
        return CaptureOutcome.complete(snapshot, estimatedBytes, status);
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

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static final class ChunkColumnTile {
        final int[] groundY = new int[256];
        final int[] waterY = new int[256];
        final int[] columnTopY = new int[256];
        final byte[] state = new byte[256];
        final byte[] waterPresent = new byte[256];

        ChunkColumnTile() {
            Arrays.fill(groundY, TerrainSampler.DEFAULT_SEA_LEVEL);
            Arrays.fill(waterY, Integer.MIN_VALUE);
            Arrays.fill(columnTopY, TerrainSampler.DEFAULT_SEA_LEVEL);
        }
    }

    /**
     * 冻结坐标投影的仿射逆变换，将世界列坐标 {@code (worldX, worldZ)} 反算为画布平面点，
     * 保证在非单位缩放/平移/旋转下仍能通过 {@link TerrainSampler} 的 {@code Vec2d} API 精确采样目标列。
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
            if (Math.abs(det) < 1e-12) {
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
