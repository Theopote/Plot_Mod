package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.core.geometry.WorldCoordinateUtils;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.road.terrain.snapshot.IncompleteTerrainSnapshotException.QueryKind;
import com.plot.plugin.road.terrain.snapshot.RoadColumnTerrainSnapshot;
import com.plot.plugin.road.terrain.snapshot.RoadVolumeTerrainSnapshot;
import com.plot.plugin.road.terrain.snapshot.RoadVolumeTerrainSnapshot.VoxelCoverageState;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;

/**
 * Phase 2.6.4.2B.1-Final (TSF05): 同步道路生成真实地形查询记录包装器。
 * <p>
 * 包装任意 {@link TerrainSampler}，透明记录同步生成期间发生的每一笔列级与 3D 体素查询，
 * 用于与 {@link com.plot.plugin.road.terrain.snapshot.RoadTerrainCapturePlan} 及快照进行精确覆盖核验。
 */
public final class RecordingTerrainSampler implements TerrainSampler {

    public record ColumnQuery(int worldX, int worldZ, QueryKind kind) {
    }

    public record VoxelQuery(int worldX, int worldY, int worldZ, QueryKind kind) {
    }

    public record CoverageReport(
            int totalColumnQueries,
            int uniqueColumnCount,
            int uncoveredColumnCount,
            List<ColumnQuery> sampleUncoveredColumns,
            int totalVoxelQueries,
            int uniqueVoxelCount,
            int uncoveredVoxelCount,
            List<VoxelQuery> sampleUncoveredVoxels) {

        public boolean isFullyCovered() {
            return uncoveredColumnCount == 0 && uncoveredVoxelCount == 0;
        }

        public String summary(String scenarioId) {
            return String.format(
                "[TSF05 %s] L1 queries=%d (unique=%d, uncovered=%d) | L2 queries=%d (unique=%d, uncovered=%d)%s%s",
                scenarioId,
                totalColumnQueries, uniqueColumnCount, uncoveredColumnCount,
                totalVoxelQueries, uniqueVoxelCount, uncoveredVoxelCount,
                sampleUncoveredColumns.isEmpty() ? "" : " | L1 misses=" + sampleUncoveredColumns,
                sampleUncoveredVoxels.isEmpty() ? "" : " | L2 misses=" + sampleUncoveredVoxels);
        }
    }

    private final TerrainSampler delegate;
    private final ICoordinateService coordinates;
    private final Map<Long, ColumnQuery> uniqueColumns = new LinkedHashMap<>();
    private final Map<BlockPos, VoxelQuery> uniqueVoxels = new LinkedHashMap<>();
    private int totalColumnQueries;
    private int totalVoxelQueries;

    public RecordingTerrainSampler(TerrainSampler delegate, ICoordinateService coordinates) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.coordinates = coordinates;
    }

    public CoverageReport evaluateCoverage(
            RoadColumnTerrainSnapshot columnSnapshot,
            RoadVolumeTerrainSnapshot volumeSnapshot) {
        int uncoveredCols = 0;
        List<ColumnQuery> sampleCols = new ArrayList<>();
        for (ColumnQuery q : uniqueColumns.values()) {
            if (!columnSnapshot.isCaptured(q.worldX(), q.worldZ())) {
                uncoveredCols++;
                if (sampleCols.size() < 8) {
                    sampleCols.add(q);
                }
            }
        }

        int uncoveredVoxels = 0;
        List<VoxelQuery> sampleVoxels = new ArrayList<>();
        for (VoxelQuery q : uniqueVoxels.values()) {
            VoxelCoverageState st = volumeSnapshot.coverageState(q.worldX(), q.worldY(), q.worldZ());
            if (st != VoxelCoverageState.CAPTURED) {
                uncoveredVoxels++;
                if (sampleVoxels.size() < 8) {
                    sampleVoxels.add(q);
                }
            }
        }

        return new CoverageReport(
            totalColumnQueries,
            uniqueColumns.size(),
            uncoveredCols,
            sampleCols,
            totalVoxelQueries,
            uniqueVoxels.size(),
            uncoveredVoxels,
            sampleVoxels);
    }

    private void recordColumn(int wx, int wz, QueryKind kind) {
        totalColumnQueries++;
        long key = RoadColumnTerrainSnapshot.packColumn(wx, wz);
        uniqueColumns.putIfAbsent(key, new ColumnQuery(wx, wz, kind));
    }

    private void recordColumn(Vec2d planPoint, QueryKind kind) {
        if (planPoint == null) {
            return;
        }
        BlockPos bp = WorldCoordinateUtils.canvasToBlockXZ(planPoint, coordinates);
        recordColumn(bp.getX(), bp.getZ(), kind);
    }

    private void recordVoxel(int wx, int y, int wz, QueryKind kind) {
        totalVoxelQueries++;
        BlockPos pos = new BlockPos(wx, y, wz);
        uniqueVoxels.putIfAbsent(pos, new VoxelQuery(wx, y, wz, kind));
    }

    @Override
    public int worldBottomY() {
        return delegate.worldBottomY();
    }

    @Override
    public int worldTopExclusiveY() {
        return delegate.worldTopExclusiveY();
    }

    @Override
    public int sampleSurfaceY(Vec2d planPoint) {
        recordColumn(planPoint, QueryKind.SURFACE_Y);
        return delegate.sampleSurfaceY(planPoint);
    }

    @Override
    public OptionalInt sampleLoadedSurfaceY(Vec2d planPoint) {
        recordColumn(planPoint, QueryKind.LOADED_SURFACE_Y);
        return delegate.sampleLoadedSurfaceY(planPoint);
    }

    @Override
    public OptionalInt findExposedWaterSurface(Vec2d planPoint) {
        recordColumn(planPoint, QueryKind.WATER_SURFACE);
        return delegate.findExposedWaterSurface(planPoint);
    }

    @Override
    public int sampleColumnTopY(Vec2d planPoint) {
        recordColumn(planPoint, QueryKind.COLUMN_TOP_Y);
        return delegate.sampleColumnTopY(planPoint);
    }

    @Override
    public boolean isChunkLoaded(int worldX, int worldZ) {
        recordColumn(worldX, worldZ, QueryKind.CHUNK_LOADED);
        return delegate.isChunkLoaded(worldX, worldZ);
    }

    @Override
    public boolean isChunkLoaded(Vec2d planPoint) {
        recordColumn(planPoint, QueryKind.CHUNK_LOADED);
        return delegate.isChunkLoaded(planPoint);
    }

    @Override
    public boolean isSolidBlock(int worldX, int y, int worldZ) {
        recordVoxel(worldX, y, worldZ, QueryKind.SOLID_BLOCK);
        return delegate.isSolidBlock(worldX, y, worldZ);
    }

    @Override
    public boolean isFluidBlock(int worldX, int y, int worldZ) {
        recordVoxel(worldX, y, worldZ, QueryKind.FLUID_BLOCK);
        return delegate.isFluidBlock(worldX, y, worldZ);
    }

    @Override
    public boolean isGravityAffectedBlock(int worldX, int y, int worldZ) {
        recordVoxel(worldX, y, worldZ, QueryKind.GRAVITY_BLOCK);
        return delegate.isGravityAffectedBlock(worldX, y, worldZ);
    }

    @Override
    public boolean isRoadClearableDecoration(int worldX, int y, int worldZ) {
        recordVoxel(worldX, y, worldZ, QueryKind.CLEARABLE_DECORATION);
        return delegate.isRoadClearableDecoration(worldX, y, worldZ);
    }

    @Override
    public boolean isConstructionVolumeObstruction(int worldX, int y, int worldZ) {
        recordVoxel(worldX, y, worldZ, QueryKind.CONSTRUCTION_OBSTRUCTION);
        return delegate.isConstructionVolumeObstruction(worldX, y, worldZ);
    }

    @Override
    public boolean isWireObstruction(int worldX, int y, int worldZ) {
        recordVoxel(worldX, y, worldZ, QueryKind.WIRE_OBSTRUCTION);
        return delegate.isWireObstruction(worldX, y, worldZ);
    }
}
