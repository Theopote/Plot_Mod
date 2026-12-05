package com.plot.plugin.road.terrain.snapshot;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.core.geometry.WorldCoordinateUtils;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.road.terrain.snapshot.IncompleteTerrainSnapshotException.QueryKind;
import com.plot.plugin.road.terrain.snapshot.IncompleteTerrainSnapshotException.Reason;
import com.plot.plugin.road.terrain.snapshot.RoadColumnTerrainSnapshot.ColumnState;
import com.plot.plugin.road.terrain.snapshot.RoadVolumeTerrainSnapshot.VoxelCoverageState;
import net.minecraft.util.math.BlockPos;

import java.util.Objects;
import java.util.OptionalInt;

/**
 * Phase 2.6.4.2B.1 (B.1-04): 严格不可变快照地形采样器。
 * <p>
 * 仅从冻结的 {@link ICoordinateService}、{@link RoadColumnTerrainSnapshot}（Level-1）与可选的
 * {@link RoadVolumeTerrainSnapshot}（Level-2）回答所有 {@link TerrainSampler} 查询：
 * <ul>
 *   <li>零实时 {@code World} / {@code MinecraftTerrainSampler} / {@code PrefetchedGroundTerrainSampler} 回退；</li>
 *   <li>命中未捕获列、未捕获 3D 体素、Y 越界、缺少 Level-2 快照或快照已失效时，立刻抛出
 *       {@link IncompleteTerrainSnapshotException}（fail-closed）；</li>
 *   <li>仅当快照未失效且底层身份满足完整 + 可信条件时返回非空 {@link #incrementalCacheTerrainIdentity()}。</li>
 * </ul>
 */
public final class SnapshotTerrainSampler implements TerrainSampler {

    private final ICoordinateService frozenCoordinates;
    private final RoadColumnTerrainSnapshot columnSnapshot;
    private final RoadVolumeTerrainSnapshot volumeSnapshot;
    private volatile boolean invalidated;

    public SnapshotTerrainSampler(
            ICoordinateService frozenCoordinates,
            RoadColumnTerrainSnapshot columnSnapshot,
            RoadVolumeTerrainSnapshot volumeSnapshot) {
        this.frozenCoordinates = frozenCoordinates;
        this.columnSnapshot = Objects.requireNonNull(columnSnapshot, "columnSnapshot");
        this.volumeSnapshot = volumeSnapshot;
        if (volumeSnapshot != null
                && (volumeSnapshot.worldBottomY() != columnSnapshot.worldBottomY()
                    || volumeSnapshot.worldTopExclusiveY() != columnSnapshot.worldTopExclusiveY())) {
            throw new IllegalArgumentException(
                "Column and volume snapshot world Y bounds mismatch: column=["
                    + columnSnapshot.worldBottomY() + "," + columnSnapshot.worldTopExclusiveY()
                    + ") vs volume=["
                    + volumeSnapshot.worldBottomY() + "," + volumeSnapshot.worldTopExclusiveY() + ")");
        }
    }

    public static SnapshotTerrainSampler columnsOnly(
            ICoordinateService frozenCoordinates,
            RoadColumnTerrainSnapshot columnSnapshot) {
        return new SnapshotTerrainSampler(frozenCoordinates, columnSnapshot, null);
    }

    public static SnapshotTerrainSampler of(
            ICoordinateService frozenCoordinates,
            RoadColumnTerrainSnapshot columnSnapshot,
            RoadVolumeTerrainSnapshot volumeSnapshot) {
        return new SnapshotTerrainSampler(frozenCoordinates, columnSnapshot, volumeSnapshot);
    }

    public RoadColumnTerrainSnapshot columnSnapshot() {
        return columnSnapshot;
    }

    public RoadVolumeTerrainSnapshot volumeSnapshot() {
        return volumeSnapshot;
    }

    public boolean hasVolumeSnapshot() {
        return volumeSnapshot != null;
    }

    /** 显式将本快照采样器标记为已失效：后续所有查询均 fail-closed 抛异常，缓存身份返回 {@code null}。 */
    public void invalidate() {
        this.invalidated = true;
    }

    public boolean isInvalidated() {
        return invalidated;
    }

    @Override
    public int worldBottomY() {
        return columnSnapshot.worldBottomY();
    }

    @Override
    public int worldTopExclusiveY() {
        return columnSnapshot.worldTopExclusiveY();
    }

    @Override
    public String incrementalCacheTerrainIdentity() {
        if (invalidated) {
            return null;
        }
        String colId = columnSnapshot.identity().incrementalCacheTerrainIdentityOrNull();
        if (colId == null) {
            return null;
        }
        if (volumeSnapshot == null) {
            return colId;
        }
        String volId = volumeSnapshot.identity().incrementalCacheTerrainIdentityOrNull();
        if (volId == null) {
            return null;
        }
        return colId + "+vol(" + volId + ")";
    }

    @Override
    public int sampleSurfaceY(Vec2d planPoint) {
        ensureValid(QueryKind.SURFACE_Y, 0, 0, 0);
        if (planPoint == null) {
            return DEFAULT_SEA_LEVEL;
        }
        BlockPos col = WorldCoordinateUtils.canvasToBlockXZ(planPoint, frozenCoordinates);
        ColumnState state = requireCapturedColumn(QueryKind.SURFACE_Y, col.getX(), col.getZ());
        if (state == ColumnState.KNOWN_GROUND) {
            return columnSnapshot.groundSurfaceY(col.getX(), col.getZ()).orElse(DEFAULT_SEA_LEVEL);
        }
        return columnSnapshot.fallbackSurfaceY(col.getX(), col.getZ());
    }

    @Override
    public OptionalInt sampleLoadedSurfaceY(Vec2d planPoint) {
        ensureValid(QueryKind.LOADED_SURFACE_Y, 0, 0, 0);
        if (planPoint == null) {
            return OptionalInt.empty();
        }
        BlockPos col = WorldCoordinateUtils.canvasToBlockXZ(planPoint, frozenCoordinates);
        ColumnState state = requireCapturedColumn(QueryKind.LOADED_SURFACE_Y, col.getX(), col.getZ());
        if (state == ColumnState.KNOWN_GROUND) {
            return columnSnapshot.groundSurfaceY(col.getX(), col.getZ());
        }
        return OptionalInt.empty();
    }

    @Override
    public OptionalInt findExposedWaterSurface(Vec2d planPoint) {
        ensureValid(QueryKind.WATER_SURFACE, 0, 0, 0);
        if (planPoint == null) {
            return OptionalInt.empty();
        }
        BlockPos col = WorldCoordinateUtils.canvasToBlockXZ(planPoint, frozenCoordinates);
        requireCapturedColumn(QueryKind.WATER_SURFACE, col.getX(), col.getZ());
        return columnSnapshot.exposedWaterSurfaceY(col.getX(), col.getZ());
    }

    @Override
    public int sampleColumnTopY(Vec2d planPoint) {
        ensureValid(QueryKind.COLUMN_TOP_Y, 0, 0, 0);
        if (planPoint == null) {
            return DEFAULT_SEA_LEVEL;
        }
        BlockPos col = WorldCoordinateUtils.canvasToBlockXZ(planPoint, frozenCoordinates);
        requireCapturedColumn(QueryKind.COLUMN_TOP_Y, col.getX(), col.getZ());
        return columnSnapshot.columnTopY(col.getX(), col.getZ());
    }

    @Override
    public boolean isChunkLoaded(int worldX, int worldZ) {
        ensureValid(QueryKind.CHUNK_LOADED, worldX, 0, worldZ);
        ColumnState state = requireCapturedColumn(QueryKind.CHUNK_LOADED, worldX, worldZ);
        return state == ColumnState.KNOWN_GROUND || state == ColumnState.KNOWN_NO_GROUND;
    }

    @Override
    public boolean isChunkLoaded(Vec2d planPoint) {
        ensureValid(QueryKind.CHUNK_LOADED, 0, 0, 0);
        if (planPoint == null) {
            return false;
        }
        BlockPos col = WorldCoordinateUtils.canvasToBlockXZ(planPoint, frozenCoordinates);
        return isChunkLoaded(col.getX(), col.getZ());
    }

    @Override
    public boolean isSolidBlock(int worldX, int y, int worldZ) {
        return queryVoxelFlag(QueryKind.SOLID_BLOCK, worldX, y, worldZ,
            RoadVolumeTerrainSnapshot.FLAG_ENGINEERING_SOLID);
    }

    @Override
    public boolean isFluidBlock(int worldX, int y, int worldZ) {
        return queryVoxelFlag(QueryKind.FLUID_BLOCK, worldX, y, worldZ,
            RoadVolumeTerrainSnapshot.FLAG_FLUID);
    }

    @Override
    public boolean isGravityAffectedBlock(int worldX, int y, int worldZ) {
        return queryVoxelFlag(QueryKind.GRAVITY_BLOCK, worldX, y, worldZ,
            RoadVolumeTerrainSnapshot.FLAG_GRAVITY);
    }

    @Override
    public boolean isRoadClearableDecoration(int worldX, int y, int worldZ) {
        return queryVoxelFlag(QueryKind.CLEARABLE_DECORATION, worldX, y, worldZ,
            RoadVolumeTerrainSnapshot.FLAG_DECORATION);
    }

    @Override
    public boolean isConstructionVolumeObstruction(int worldX, int y, int worldZ) {
        return queryVoxelFlag(QueryKind.CONSTRUCTION_OBSTRUCTION, worldX, y, worldZ,
            RoadVolumeTerrainSnapshot.FLAG_CONSTRUCTION_OBSTRUCTION);
    }

    @Override
    public boolean isWireObstruction(int worldX, int y, int worldZ) {
        return queryVoxelFlag(QueryKind.WIRE_OBSTRUCTION, worldX, y, worldZ,
            RoadVolumeTerrainSnapshot.FLAG_WIRE_OBSTRUCTION);
    }

    private boolean queryVoxelFlag(
            QueryKind kind, int worldX, int y, int worldZ, byte flagMask) {
        ensureValid(kind, worldX, y, worldZ);
        if (volumeSnapshot == null) {
            throw new IncompleteTerrainSnapshotException(
                kind, Reason.VOLUME_SNAPSHOT_MISSING, worldX, y, worldZ,
                "Level-2 volume snapshot is required for 3D voxel query");
        }
        VoxelCoverageState coverage = volumeSnapshot.coverageState(worldX, y, worldZ);
        return switch (coverage) {
            case CAPTURED -> volumeSnapshot.hasFlag(worldX, y, worldZ, flagMask);
            case UNLOADED_CHUNK -> false;
            case OUT_OF_RANGE -> throw new IncompleteTerrainSnapshotException(
                kind, Reason.OUT_OF_RANGE, worldX, y, worldZ,
                "Y outside snapshot world bounds [" + worldBottomY() + ", " + worldTopExclusiveY() + ")");
            case UNCAPTURED -> throw new IncompleteTerrainSnapshotException(
                kind, Reason.UNCAPTURED, worldX, y, worldZ,
                "Voxel was not included in Level-2 terrain snapshot");
        };
    }

    private ColumnState requireCapturedColumn(QueryKind kind, int worldX, int worldZ) {
        ColumnState state = columnSnapshot.columnState(worldX, worldZ);
        if (state == ColumnState.UNCAPTURED) {
            throw new IncompleteTerrainSnapshotException(
                kind, Reason.UNCAPTURED, worldX, 0, worldZ,
                "Column was not included in Level-1 terrain snapshot");
        }
        return state;
    }

    private void ensureValid(QueryKind kind, int worldX, int y, int worldZ) {
        if (invalidated) {
            throw new IncompleteTerrainSnapshotException(
                kind, Reason.INVALIDATED, worldX, y, worldZ,
                "Terrain snapshot has been invalidated");
        }
    }
}
