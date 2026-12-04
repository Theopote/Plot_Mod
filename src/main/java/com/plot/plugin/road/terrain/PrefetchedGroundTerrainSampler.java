package com.plot.plugin.road.terrain;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.core.geometry.WorldCoordinateUtils;
import com.plot.core.terrain.TerrainSampler;
import net.minecraft.util.math.BlockPos;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;

/**
 * 用服务端预取的列快照覆盖客户端采样：地面与裸露水面同源、同有效性，
 * 避免未刷出/空列把纵断面地面拉到世界底界，也避免「地面已预取、水面仍未知」。
 */
public final class PrefetchedGroundTerrainSampler implements TerrainSampler {

    /**
     * TCA02: 明确区分列在预取快照中的状态，避免把“未知/未采样/已局部失效”与“已知无地面”混淆。
     */
    public enum ColumnLookupState {
        /** 服务端已采样且存在工程地表。 */
        KNOWN_GROUND,
        /** 服务端已采样但该列无实心地表（如虚空）。 */
        KNOWN_NO_GROUND,
        /** 未在预取快照中覆盖（含截断、未加载或已局部失效），必须走实时 fallback。 */
        UNKNOWN
    }

    private final TerrainSampler fallback;
    private final ICoordinateService coordinates;
    /** 已在服务端采样过的列（含无地面 / 无水面）。 */
    private final Set<Long> knownColumns;
    private final Map<Long, Integer> groundByColumn;
    private final Map<Long, Integer> waterByColumn;
    private long surfaceHitCount;
    private long surfaceFallbackCount;
    private long waterHitCount;
    private long waterFallbackCount;
    private long constructionFallbackCount;

    /**
     * TCB02: 不可变列快照，在锁内一次性生成后原子发布，供客户端线程无锁构造采样器，
     * 杜绝与服务端局部驱逐并发读取可变 Builder。
     */
    public record ColumnSnapshot(
            Set<Long> knownColumns,
            Map<Long, Integer> groundByColumn,
            Map<Long, Integer> waterByColumn) {
        public ColumnSnapshot {
            knownColumns = knownColumns != null ? Set.copyOf(knownColumns) : Set.of();
            groundByColumn = groundByColumn != null ? Map.copyOf(groundByColumn) : Map.of();
            waterByColumn = waterByColumn != null ? Map.copyOf(waterByColumn) : Map.of();
        }

        public boolean isEmpty() {
            return knownColumns.isEmpty();
        }

        public int knownCount() {
            return knownColumns.size();
        }
    }

    public PrefetchedGroundTerrainSampler(
            TerrainSampler fallback,
            ICoordinateService coordinates,
            ColumnSnapshot snapshot) {
        this.fallback = fallback;
        this.coordinates = coordinates;
        this.knownColumns = snapshot != null ? snapshot.knownColumns() : Set.of();
        this.groundByColumn = snapshot != null ? snapshot.groundByColumn() : Map.of();
        this.waterByColumn = snapshot != null ? snapshot.waterByColumn() : Map.of();
    }

    public PrefetchedGroundTerrainSampler(
            TerrainSampler fallback,
            ICoordinateService coordinates,
            Set<Long> knownColumns,
            Map<Long, Integer> groundByColumn,
            Map<Long, Integer> waterByColumn) {
        this.fallback = fallback;
        this.coordinates = coordinates;
        this.knownColumns = knownColumns != null ? Set.copyOf(knownColumns) : Set.of();
        this.groundByColumn = groundByColumn != null ? Map.copyOf(groundByColumn) : Map.of();
        this.waterByColumn = waterByColumn != null ? Map.copyOf(waterByColumn) : Map.of();
    }

    public static long packColumn(int blockX, int blockZ) {
        return ((long) blockX << 32) ^ (blockZ & 0xffffffffL);
    }

    public int knownColumnCount() {
        return knownColumns.size();
    }

    public int cachedGroundCount() {
        return groundByColumn.size();
    }

    public int cachedWaterCount() {
        return waterByColumn.size();
    }

    public int emptyGroundCount() {
        return Math.max(0, knownColumns.size() - groundByColumn.size());
    }

    /** TCA02: 查询某世界 XZ 列在当前地表预取快照中的确切状态。 */
    public ColumnLookupState columnState(int blockX, int blockZ) {
        long key = packColumn(blockX, blockZ);
        if (!knownColumns.contains(key)) {
            return ColumnLookupState.UNKNOWN;
        }
        return groundByColumn.containsKey(key)
            ? ColumnLookupState.KNOWN_GROUND
            : ColumnLookupState.KNOWN_NO_GROUND;
    }

    /** TCA02: 该列是否已被采样且已知无裸露水面（区别于 UNKNOWN）。 */
    public boolean isKnownNoWater(int blockX, int blockZ) {
        long key = packColumn(blockX, blockZ);
        return knownColumns.contains(key) && !waterByColumn.containsKey(key);
    }

    public long surfaceHitCount() {
        return surfaceHitCount;
    }

    public long surfaceFallbackCount() {
        return surfaceFallbackCount;
    }

    public long waterHitCount() {
        return waterHitCount;
    }

    public long waterFallbackCount() {
        return waterFallbackCount;
    }

    /** 3D 施工依赖（固体/流体/重力块/净空/装饰/列顶）走实时 fallback 的查询次数。 */
    public long constructionFallbackCount() {
        return constructionFallbackCount;
    }

    @Override
    public int worldBottomY() {
        return fallback.worldBottomY();
    }

    @Override
    public int worldTopExclusiveY() {
        return fallback.worldTopExclusiveY();
    }

    @Override
    public int sampleSurfaceY(Vec2d planPoint) {
        OptionalInt loaded = sampleLoadedSurfaceY(planPoint);
        return loaded.orElseGet(() -> fallback.sampleSurfaceY(planPoint));
    }

    @Override
    public OptionalInt findExposedWaterSurface(Vec2d planPoint) {
        if (planPoint == null) {
            return OptionalInt.empty();
        }
        BlockPos column = WorldCoordinateUtils.canvasToBlockXZ(planPoint, coordinates);
        long key = packColumn(column.getX(), column.getZ());
        if (knownColumns.contains(key)) {
            waterHitCount++;
            Integer water = waterByColumn.get(key);
            return water != null ? OptionalInt.of(water) : OptionalInt.empty();
        }
        waterFallbackCount++;
        return fallback.findExposedWaterSurface(planPoint);
    }

    @Override
    public boolean isSolidBlock(int worldX, int y, int worldZ) {
        constructionFallbackCount++;
        return fallback.isSolidBlock(worldX, y, worldZ);
    }

    @Override
    public boolean isWireObstruction(int worldX, int y, int worldZ) {
        constructionFallbackCount++;
        return fallback.isWireObstruction(worldX, y, worldZ);
    }

    @Override
    public int sampleColumnTopY(Vec2d planPoint) {
        constructionFallbackCount++;
        return fallback.sampleColumnTopY(planPoint);
    }

    @Override
    public boolean isRoadClearableDecoration(int worldX, int y, int worldZ) {
        constructionFallbackCount++;
        return fallback.isRoadClearableDecoration(worldX, y, worldZ);
    }

    @Override
    public boolean isConstructionVolumeObstruction(int worldX, int y, int worldZ) {
        constructionFallbackCount++;
        return fallback.isConstructionVolumeObstruction(worldX, y, worldZ);
    }

    @Override
    public boolean isFluidBlock(int worldX, int y, int worldZ) {
        constructionFallbackCount++;
        return fallback.isFluidBlock(worldX, y, worldZ);
    }

    @Override
    public boolean isGravityAffectedBlock(int worldX, int y, int worldZ) {
        constructionFallbackCount++;
        return fallback.isGravityAffectedBlock(worldX, y, worldZ);
    }

    @Override
    public boolean isChunkLoaded(int worldX, int worldZ) {
        long key = packColumn(worldX, worldZ);
        if (knownColumns.contains(key)) {
            return groundByColumn.containsKey(key);
        }
        return fallback.isChunkLoaded(worldX, worldZ);
    }

    @Override
    public boolean isChunkLoaded(Vec2d planPoint) {
        if (planPoint == null) {
            return false;
        }
        BlockPos column = WorldCoordinateUtils.canvasToBlockXZ(planPoint, coordinates);
        return isChunkLoaded(column.getX(), column.getZ());
    }

    @Override
    public OptionalInt sampleLoadedSurfaceY(Vec2d planPoint) {
        if (planPoint == null) {
            return OptionalInt.empty();
        }
        BlockPos column = WorldCoordinateUtils.canvasToBlockXZ(planPoint, coordinates);
        long key = packColumn(column.getX(), column.getZ());
        if (knownColumns.contains(key)) {
            surfaceHitCount++;
            Integer cached = groundByColumn.get(key);
            return cached != null ? OptionalInt.of(cached) : OptionalInt.empty();
        }
        surfaceFallbackCount++;
        return fallback.sampleLoadedSurfaceY(planPoint);
    }

    public static int unpackBlockX(long packed) {
        return (int) (packed >> 32);
    }

    public static int unpackBlockZ(long packed) {
        return (int) packed;
    }

    /** 可变构建器，供预取阶段填充与局部区块失效。 */
    public static final class Builder {
        private final Set<Long> knownColumns = new HashSet<>();
        private final Map<Long, Integer> groundByColumn = new HashMap<>();
        private final Map<Long, Integer> waterByColumn = new HashMap<>();

        public void putColumn(int blockX, int blockZ, OptionalInt ground, OptionalInt water) {
            long key = packColumn(blockX, blockZ);
            knownColumns.add(key);
            if (ground != null && ground.isPresent()) {
                groundByColumn.put(key, ground.getAsInt());
            } else {
                groundByColumn.remove(key);
            }
            if (water != null && water.isPresent()) {
                waterByColumn.put(key, water.getAsInt());
            } else {
                waterByColumn.remove(key);
            }
        }

        public void putGround(int blockX, int blockZ, int groundY) {
            putColumn(blockX, blockZ, OptionalInt.of(groundY), OptionalInt.empty());
        }

        public void putEmpty(int blockX, int blockZ) {
            putColumn(blockX, blockZ, OptionalInt.empty(), OptionalInt.empty());
        }

        /** TCA04: 局部移除单个区块内的全部已缓存列，返回实际移除列数。 */
        public int removeColumnsInChunk(long packedChunkKey) {
            int removed = 0;
            var it = knownColumns.iterator();
            while (it.hasNext()) {
                long colKey = it.next();
                int bx = unpackBlockX(colKey);
                int bz = unpackBlockZ(colKey);
                if (RoadCorridorTerrainPrefetch.packChunkKey(bx, bz) == packedChunkKey) {
                    it.remove();
                    groundByColumn.remove(colKey);
                    waterByColumn.remove(colKey);
                    removed++;
                }
            }
            return removed;
        }

        /** TCA04: 将增量重采结果合并入现有构建器（仅覆盖提供的列）。 */
        public void mergeFrom(Builder other) {
            if (other == null || other.knownColumns.isEmpty()) {
                return;
            }
            for (long key : other.knownColumns) {
                knownColumns.add(key);
                Integer g = other.groundByColumn.get(key);
                if (g != null) {
                    groundByColumn.put(key, g);
                } else {
                    groundByColumn.remove(key);
                }
                Integer w = other.waterByColumn.get(key);
                if (w != null) {
                    waterByColumn.put(key, w);
                } else {
                    waterByColumn.remove(key);
                }
            }
        }

        public boolean isEmpty() {
            return knownColumns.isEmpty();
        }

        public int knownCount() {
            return knownColumns.size();
        }

        /** TCB02: 生成一致性不可变快照（调用方须持有外部同步锁）。 */
        public ColumnSnapshot toImmutableSnapshot() {
            return new ColumnSnapshot(knownColumns, groundByColumn, waterByColumn);
        }

        public PrefetchedGroundTerrainSampler build(
                TerrainSampler fallback,
                ICoordinateService coordinates) {
            return new PrefetchedGroundTerrainSampler(
                fallback,
                coordinates,
                toImmutableSnapshot());
        }
    }
}
