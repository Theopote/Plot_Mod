package com.plot.plugin.building.generation.component;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.building.BuildingGeometryUtils;
import com.plot.plugin.building.generation.BuildingBlockWriter;
import com.plot.plugin.building.generation.BuildingGenerationContext;
import com.plot.plugin.building.generation.BuildingGenerationResult;
import com.plot.plugin.building.generation.massing.FloorPlateGeometryResolver;
import com.plot.plugin.building.generation.massing.FloorPlateGeometryResolver.ResolvedFloorPlate;
import com.plot.plugin.building.generation.facade.FacadeEdgeResolver;
import com.plot.plugin.building.model.spec.BuildingDefinition;
import com.plot.plugin.building.model.spec.CanopySpec;
import com.plot.plugin.building.model.spec.EnvelopeSpec;
import com.plot.plugin.building.model.spec.MassingSpec;
import net.minecraft.util.math.BlockPos;

import java.util.List;
import java.util.Set;

/**
 * 入口雨篷：墙外水平顶板，由净高参数确定标高。
 */
public final class CanopyGenerator {
    private CanopyGenerator() {
    }

    public static void generate(BuildingGenerationContext context, CanopySpec spec) {
        if (spec == null) {
            return;
        }
        BuildingDefinition definition = context.getDefinition();
        MassingSpec massing = definition.massing();
        if (spec.floor() >= massing.floors()) {
            return;
        }

        EnvelopeSpec envelope = definition.envelope();
        ResolvedFloorPlate plate = FloorPlateGeometryResolver.resolve(
            massing.plateForFloor(spec.floor()), envelope.wallThickness(), context.getCanvasScale());
        List<Vec2d> outerPoints = plate.outerPoints();
        int segmentIndex = FacadeEdgeResolver.resolveSegmentIndex(
            definition.facade().edgeScope(),
            spec.wallSegmentIndex(),
            massing.baseOuterPoints(),
            outerPoints);

        int floorBaseY = context.getBaseElevation() + spec.floor() * massing.floorHeight();
        int canopyY = floorBaseY + spec.clearance();
        BuildingGenerationResult result = context.getResult();
        String blockId = BuildingGeometryUtils.resolveBlockId(spec.resolvedMaterial());

        Set<BlockPos> slabPositions = WallAttachmentPlacer.placeHorizontalSlab(
            result,
            outerPoints,
            segmentIndex,
            spec.positionRatio(),
            canopyY,
            spec.width(),
            spec.depth(),
            blockId,
            context.getCanvasScale(),
            context.getCoordinateService(),
            context.getProjectionService());

        Vec2d tangent = BuildingGeometryUtils.wallSegmentTangent(outerPoints, segmentIndex);
        Vec2d outward = BuildingGeometryUtils.outwardNormal(outerPoints, segmentIndex);
        placeSupportPosts(result, slabPositions, floorBaseY, blockId, outward, tangent, context.getProjectionService());
    }

    /** 仅在雨棚最外侧两个角点下方放置单根支撑柱，避免筑成实心墙堵死入口。 */
    private static void placeSupportPosts(
            BuildingGenerationResult result,
            Set<BlockPos> slabPositions,
            int floorBaseY,
            String blockId,
            Vec2d outward,
            Vec2d tangent,
            com.plot.api.world.IBlockProjectionService projectionService) {
        if (slabPositions.isEmpty()) {
            return;
        }
        double maxOutward = Double.NEGATIVE_INFINITY;
        for (BlockPos slab : slabPositions) {
            double proj = slab.getX() * outward.x + slab.getZ() * outward.y;
            maxOutward = Math.max(maxOutward, proj);
        }
        BlockPos leftCorner = null;
        BlockPos rightCorner = null;
        double minTangent = Double.POSITIVE_INFINITY;
        double maxTangent = Double.NEGATIVE_INFINITY;
        for (BlockPos slab : slabPositions) {
            double projOut = slab.getX() * outward.x + slab.getZ() * outward.y;
            if (projOut < maxOutward - 0.5) {
                continue;
            }
            double projTan = slab.getX() * tangent.x + slab.getZ() * tangent.y;
            if (projTan < minTangent) {
                minTangent = projTan;
                leftCorner = slab;
            }
            if (projTan > maxTangent) {
                maxTangent = projTan;
                rightCorner = slab;
            }
        }
        placeSinglePost(result, leftCorner, floorBaseY, blockId, projectionService);
        if (rightCorner != null && !rightCorner.equals(leftCorner)) {
            placeSinglePost(result, rightCorner, floorBaseY, blockId, projectionService);
        }
    }

    private static void placeSinglePost(
            BuildingGenerationResult result,
            BlockPos cornerSlab,
            int floorBaseY,
            String blockId,
            com.plot.api.world.IBlockProjectionService projectionService) {
        if (cornerSlab == null) {
            return;
        }
        for (int y = floorBaseY + 1; y < cornerSlab.getY(); y++) {
            BlockPos post = new BlockPos(cornerSlab.getX(), y, cornerSlab.getZ());
            BuildingBlockWriter.recordBlock(result, post, blockId, projectionService);
        }
    }
}
