package com.plot.plugin.building.generation.component;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.plugin.building.BuildingGeometryUtils;
import com.plot.plugin.building.generation.BuildingBlockWriter;
import com.plot.plugin.building.generation.BuildingCanvasScale;
import com.plot.plugin.building.generation.BuildingGenerationResult;
import com.plot.api.world.IBlockProjectionService;
import net.minecraft.util.math.BlockPos;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 沿墙段外挑放置水平构件（阳台板、雨篷等）。
 */
public final class WallAttachmentPlacer {
    private WallAttachmentPlacer() {
    }

    public static Set<BlockPos> placeHorizontalSlab(
            BuildingGenerationResult result,
            List<Vec2d> outerPoints,
            int wallSegmentIndex,
            double positionRatio,
            int floorY,
            int width,
            int depth,
            String blockId,
            BuildingCanvasScale canvasScale,
            ICoordinateService coordinateService,
            IBlockProjectionService projectionService) {
        Set<BlockPos> placed = new LinkedHashSet<>();
        if (result == null || outerPoints == null || outerPoints.size() < 3 || depth <= 0 || width <= 0) {
            return placed;
        }
        BuildingCanvasScale scale = Objects.requireNonNull(canvasScale, "canvasScale");
        ICoordinateService coords = scale.resolveCoordinates(coordinateService);

        Vec2d anchor = BuildingGeometryUtils.pointOnWallSegment(outerPoints, wallSegmentIndex, positionRatio);
        if (anchor == null) {
            return placed;
        }
        Vec2d tangent = BuildingGeometryUtils.wallSegmentTangent(outerPoints, wallSegmentIndex);
        Vec2d outward = BuildingGeometryUtils.outwardNormal(outerPoints, wallSegmentIndex);

        int halfWidth = width / 2;
        for (int w = -halfWidth; w < width - halfWidth; w++) {
            double lateralCanvas = scale.blocksToCanvas(w, anchor, tangent);
            for (int d = 1; d <= depth; d++) {
                double depthCanvas = scale.blocksToCanvas(d, anchor, outward);
                Vec2d center = anchor
                    .add(tangent.multiply(lateralCanvas))
                    .add(outward.multiply(depthCanvas));
                BlockPos column = BuildingGeometryUtils.canvasToBlockXZ(center, coords);
                BlockPos pos = new BlockPos(column.getX(), floorY, column.getZ());
                BuildingBlockWriter.recordBlock(result, pos, blockId, projectionService);
                placed.add(pos);
            }
        }
        return placed;
    }

    public static void placeRailingAround(
            BuildingGenerationResult result,
            Set<BlockPos> slabPositions,
            int railingY,
            String railingBlockId,
            IBlockProjectionService projectionService) {
        placeRailingAround(result, slabPositions, railingY, railingBlockId, projectionService, null);
    }

    /**
     * 在阳台板外围放置栏杆。传入 {@code outwardNormal} 时跳过靠墙一侧，仅围护暴露的 3 侧，避免堵住门窗入口。
     */
    public static void placeRailingAround(
            BuildingGenerationResult result,
            Set<BlockPos> slabPositions,
            int railingY,
            String railingBlockId,
            IBlockProjectionService projectionService,
            Vec2d outwardNormal) {
        if (slabPositions == null || slabPositions.isEmpty()) {
            return;
        }
        int minX = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (BlockPos pos : slabPositions) {
            minX = Math.min(minX, pos.getX());
            maxX = Math.max(maxX, pos.getX());
            minZ = Math.min(minZ, pos.getZ());
            maxZ = Math.max(maxZ, pos.getZ());
        }
        boolean excludeMinX = false, excludeMaxX = false, excludeMinZ = false, excludeMaxZ = false;
        if (outwardNormal != null && (maxX > minX || maxZ > minZ)) {
            if (Math.abs(outwardNormal.x) >= Math.abs(outwardNormal.y)) {
                if (maxX > minX) {
                    excludeMinX = outwardNormal.x > 0;
                    excludeMaxX = outwardNormal.x < 0;
                }
            } else if (maxZ > minZ) {
                excludeMinZ = outwardNormal.y > 0;
                excludeMaxZ = outwardNormal.y < 0;
            }
        }
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                BlockPos slab = new BlockPos(x, railingY - 1, z);
                if (!slabPositions.contains(slab)) {
                    continue;
                }
                boolean onExposedX = (x == minX && !excludeMinX) || (x == maxX && !excludeMaxX);
                boolean onExposedZ = (z == minZ && !excludeMinZ) || (z == maxZ && !excludeMaxZ);
                if (!onExposedX && !onExposedZ) {
                    continue;
                }
                BlockPos railingPos = new BlockPos(x, railingY, z);
                BuildingBlockWriter.recordBlock(result, railingPos, railingBlockId, projectionService);
            }
        }
    }
}
