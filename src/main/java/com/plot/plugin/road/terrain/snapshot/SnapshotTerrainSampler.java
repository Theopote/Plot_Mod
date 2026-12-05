package com.plot.plugin.road.terrain.snapshot;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.core.geometry.WorldCoordinateUtils;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.road.async.RoadPreviewRequest;
import com.plot.plugin.road.terrain.snapshot.IncompleteTerrainSnapshotException.QueryKind;
import com.plot.plugin.road.terrain.snapshot.IncompleteTerrainSnapshotException.Reason;
import com.plot.plugin.road.terrain.snapshot.RoadColumnTerrainSnapshot.ColumnState;
import com.plot.plugin.road.terrain.snapshot.RoadVolumeTerrainSnapshot.VoxelCoverageState;
import net.minecraft.util.math.BlockPos;

import java.util.Objects;
import java.util.OptionalInt;

/**
 * Phase 2.6.4.2B.2 (B.1-04 / TSF01 / TSF02 / TSF08 / TSF10): 严格不可变快照地形采样器。
 * <p>
 * <ul>
 *   <li>TSF08: 构造器强制校验 {@link RoadPreviewRequest#isVerifiedFrozenCoordinateService}，
 *       拒绝任何实时可变 {@code CoordinateTransformer}。</li>
 *   <li>TSF10: 构造器强制交叉校验传入的冻结坐标服务实际投影指纹与快照身份记录的
 *       {@code projectionFingerprint} 一致（拒绝比例、平移、旋转及组合变换不一致）。</li>
 *   <li>TSF02: 两级快照同时传入时，强制校验世界高度上下界与共同采集上下文
 *       （{@code worldSessionKey / dimensionId / terrainEpoch / projectionFingerprint / semanticVersion}）。</li>
 *   <li>TSF01: {@link #isChunkLoaded} 对未加载区块返回 {@code false}；其他所有一/二级地形查询命中
 *       {@code UNLOADED_CHUNK} 时一律抛出 {@link IncompleteTerrainSnapshotException}（{@code Reason.UNLOADED_CHUNK}）。</li>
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
        if (!RoadPreviewRequest.isVerifiedFrozenCoordinateService(frozenCoordinates)) {
            throw new IllegalArgumentException(
                "TSF08: SnapshotTerrainSampler requires a verified frozen ICoordinateService "
                    + "(SnapshotCoordinateService or IdentityCoordinateService), got: "
                    + (frozenCoordinates == null ? "null" : frozenCoordinates.getClass().getName()));
        }
        this.frozenCoordinates = frozenCoordinates;
        this.columnSnapshot = Objects.requireNonNull(columnSnapshot, "columnSnapshot");
        this.volumeSnapshot = volumeSnapshot;

        // TSF10: 交叉校验冻结坐标服务实际投影指纹与快照采集投影指纹一致
        String actualProjFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(frozenCoordinates);
        String colProjFp = columnSnapshot.identity().projectionFingerprint();
        if (!RoadTerrainSnapshotIdentity.isValidProjectionFingerprint(actualProjFp)
                || !Objects.equals(actualProjFp, colProjFp)) {
            throw new IllegalArgumentException(
                "TSF10: Frozen coordinate projection fingerprint (" + actualProjFp
                    + ") does not match Level-1 snapshot projection fingerprint (" + colProjFp + ")");
        }

        if (volumeSnapshot != null) {
            if (volumeSnapshot.worldBottomY() != columnSnapshot.worldBottomY()
                    || volumeSnapshot.worldTopExclusiveY() != columnSnapshot.worldTopExclusiveY()) {
                throw new IllegalArgumentException(
                    "TSF02: Column and volume snapshot world Y bounds mismatch: column=["
                        + columnSnapshot.worldBottomY() + "," + columnSnapshot.worldTopExclusiveY()
                        + ") vs volume=["
                        + volumeSnapshot.worldBottomY() + "," + volumeSnapshot.worldTopExclusiveY() + ")");
            }
            if (!columnSnapshot.identity().hasSameCaptureContext(volumeSnapshot.identity())) {
                throw new IllegalArgumentException(
                    "TSF02: Column and volume snapshots do not share the same capture context: column="
                        + columnSnapshot.identity() + " vs volume=" + volumeSnapshot.identity());
            }
            if (!Objects.equals(actualProjFp, volumeSnapshot.identity().projectionFingerprint())) {
                throw new IllegalArgumentException(
                    "TSF10: Frozen coordinate projection fingerprint (" + actualProjFp
                        + ") does not match Level-2 snapshot projection fingerprint ("
                        + volumeSnapshot.identity().projectionFingerprint() + ")");
            }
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

    public ICoordinateService frozenCoordinates() {
        return frozenCoordinates;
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
        ColumnState state = requireLoadedColumn(QueryKind.SURFACE_Y, col.getX(), col.getZ());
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
        ColumnState state = requireLoadedColumn(QueryKind.LOADED_SURFACE_Y, col.getX(), col.getZ());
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
        requireLoadedColumn(QueryKind.WATER_SURFACE, col.getX(), col.getZ());
        return columnSnapshot.exposedWaterSurfaceY(col.getX(), col.getZ());
    }

    @Override
    public int sampleColumnTopY(Vec2d planPoint) {
        ensureValid(QueryKind.COLUMN_TOP_Y, 0, 0, 0);
        if (planPoint == null) {
            return DEFAULT_SEA_LEVEL;
        }
        BlockPos col = WorldCoordinateUtils.canvasToBlockXZ(planPoint, frozenCoordinates);
        requireLoadedColumn(QueryKind.COLUMN_TOP_Y, col.getX(), col.getZ());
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
            case UNLOADED_CHUNK -> throw new IncompleteTerrainSnapshotException(
                kind, Reason.UNLOADED_CHUNK, worldX, y, worldZ,
                "TSF01: Chunk is unloaded; unknown 3D voxel must not be disguised as air/obstacle-free");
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

    private ColumnState requireLoadedColumn(QueryKind kind, int worldX, int worldZ) {
        ColumnState state = requireCapturedColumn(kind, worldX, worldZ);
        if (state == ColumnState.UNLOADED_CHUNK) {
            throw new IncompleteTerrainSnapshotException(
                kind, Reason.UNLOADED_CHUNK, worldX, 0, worldZ,
                "TSF01: Chunk is unloaded; unknown column must not be disguised as sea level or known no-water");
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
