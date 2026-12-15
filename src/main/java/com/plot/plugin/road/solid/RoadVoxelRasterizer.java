package com.plot.plugin.road.solid;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.IBlockProjectionService;
import com.plot.plugin.road.RoadGeometryUtils;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 将 {@link RoadSolidPrimitive} 栅格化为 Minecraft {@link BlockPos}。
 */
public final class RoadVoxelRasterizer {
    private RoadVoxelRasterizer() {
    }

    public static BlockPos toBlockPos(Vec2d planPoint, int elevation, ICoordinateService transformer) {
        BlockPos base = RoadGeometryUtils.canvasToBlockXZ(planPoint, transformer);
        return new BlockPos(base.getX(), elevation, base.getZ());
    }

    public static List<Vec2d> sampleSpanPoints(Vec2d left, Vec2d right) {
        return sampleConnectedPlanPoints(left, right);
    }

    /**
     * 平面 4-连通折线（每步只走 X 或 Z 一格），斜向路面不会留下对角缺口。
     */
    public static List<Vec2d> sampleConnectedPlanPoints(Vec2d left, Vec2d right) {
        if (left == null || right == null) {
            return List.of();
        }
        int x = (int) Math.round(left.x);
        int z = (int) Math.round(left.y);
        int x1 = (int) Math.round(right.x);
        int z1 = (int) Math.round(right.y);
        int dx = x1 - x;
        int dz = z1 - z;
        int ax = Math.abs(dx);
        int az = Math.abs(dz);
        int sx = Integer.signum(dx);
        int sz = Integer.signum(dz);
        int steps = ax + az;
        if (steps == 0) {
            return List.of(new Vec2d(x, z));
        }
        List<Vec2d> points = new ArrayList<>(steps + 1);
        points.add(new Vec2d(x, z));
        int errX = steps / 2;
        int errZ = steps / 2;
        for (int i = 0; i < steps; i++) {
            errX -= ax;
            errZ -= az;
            if (errX <= errZ) {
                x += sx;
                errX += steps;
            } else {
                z += sz;
                errZ += steps;
            }
            points.add(new Vec2d(x, z));
        }
        return points;
    }

    public static List<BlockPos> rasterize(
            List<RoadSolidPrimitive> primitives,
            ICoordinateService transformer) {
        if (primitives == null || primitives.isEmpty()) {
            return List.of();
        }
        Set<BlockPos> unique = new LinkedHashSet<>();
        for (RoadSolidPrimitive primitive : primitives) {
            unique.add(toBlockPos(primitive.planPoint(), primitive.elevation(), transformer));
        }
        return new ArrayList<>(unique);
    }

    public static List<BlockPos> rasterizeSpan(Vec2d left, Vec2d right, int y, ICoordinateService transformer) {
        if (left == null || right == null) {
            return List.of();
        }
        Set<BlockPos> unique = new LinkedHashSet<>();
        for (Vec2d point : sampleSpanPoints(left, right)) {
            unique.add(toBlockPos(point, y, transformer));
        }
        return new ArrayList<>(unique);
    }

    public static void flushEdgeSolids(
            RoadGenerationResult result,
            RoadSolidModel solids,
            ICoordinateService transformer,
            IBlockProjectionService projectionHandler) {
        if (result == null || solids == null) {
            return;
        }
        if (solids.getDroppedDueToLimit() > 0) {
            result.droppedSolidCount += solids.getDroppedDueToLimit();
        }
        transferTunnelExpectations(result, solids);
        if (solids.isEmpty()) {
            return;
        }
        java.util.Objects.requireNonNull(projectionHandler, "projectionHandler");

        flushSolidsByLayer(result, solids, transformer, projectionHandler,
            RoadVoxelRasterizer::writePlacementRecord);

        result.streetlightCount = result.streetlightBlocks.size();
    }

    private static void transferTunnelExpectations(
            RoadGenerationResult result,
            RoadSolidModel solids) {
        for (BlockPos pos : solids.expectedTunnelCavityPositions()) {
            result.recordExpectedTunnelCavity(pos);
        }
        for (BlockPos pos : solids.expectedTunnelLiningPositions()) {
            result.recordExpectedTunnelLining(pos);
        }
        for (var entry : solids.embeddedTunnelLightDesigns().entrySet()) {
            var design = entry.getValue();
            if (design != null && design.ownerId().isBlank()
                    && result.edgeId != null && !result.edgeId.isBlank()) {
                design = new com.plot.plugin.road.tunnel.EmbeddedTunnelLightDesign(
                    result.edgeId, design.lightMaterial(), design.fallbackLiningMaterial());
            }
            result.recordEmbeddedTunnelLight(entry.getKey(), design);
        }
    }

    /**
     * 路口 solids 落地：按层应用材质覆盖并写入 placement（override 语义）。
     */
    public static void flushJunctionSolids(
            RoadGenerationResult result,
            RoadSolidModel solids,
            ICoordinateService transformer,
            IBlockProjectionService projectionHandler,
            String roadBlockId,
            String sidewalkBlockId,
            String markingBlockId) {
        flushJunctionSolids(result, solids, transformer, projectionHandler,
            roadBlockId, sidewalkBlockId, markingBlockId, Set.of());
    }

    public static void flushJunctionSolids(
            RoadGenerationResult result,
            RoadSolidModel solids,
            ICoordinateService transformer,
            IBlockProjectionService projectionHandler,
            String roadBlockId,
            String sidewalkBlockId,
            String markingBlockId,
            Set<BlockPos> upperPlacements) {
        flushJunctionSolids(result, solids, transformer, projectionHandler,
            roadBlockId, sidewalkBlockId, markingBlockId, upperPlacements, Set.of());
    }

    /**
     * TFB01: accepts the junction's at-grade participant edge IDs so plaza pavement only
     * supersedes tunnel expectations owned by participating approaches, never unrelated tunnels.
     */
    public static void flushJunctionSolids(
            RoadGenerationResult result,
            RoadSolidModel solids,
            ICoordinateService transformer,
            IBlockProjectionService projectionHandler,
            String roadBlockId,
            String sidewalkBlockId,
            String markingBlockId,
            Set<BlockPos> upperPlacements,
            Set<String> participantEdgeIds) {
        if (result == null || solids == null || solids.isEmpty()) {
            return;
        }
        java.util.Objects.requireNonNull(projectionHandler, "projectionHandler");
        if (solids.getDroppedDueToLimit() > 0) {
            result.droppedSolidCount += solids.getDroppedDueToLimit();
            return;
        }
        Set<String> safeParticipants = participantEdgeIds != null ? participantEdgeIds : Set.of();

        Set<BlockPos> protectedPlacements = new LinkedHashSet<>(upperPlacements);
        Map<com.plot.plugin.road.pipeline.corridor.ColumnKey, Integer> junctionPlazaMinYByColumn = new HashMap<>();
        for (var primitive : solids.primitives()) {
            if (isJunctionPlazaSurface(primitive.layer())) {
                BlockPos pos = toBlockPos(primitive.planPoint(), primitive.elevation(), transformer);
                protectedPlacements.add(pos);
                junctionPlazaMinYByColumn.merge(
                    new com.plot.plugin.road.pipeline.corridor.ColumnKey(pos.getX(), pos.getZ()),
                    pos.getY(),
                    Math::min);
            }
        }
        // 提取公共逻辑：先处理非隧道，再处理隧道
        flushSolidsByLayer(result, solids, transformer, projectionHandler,
            (res, prim, trans, handler) ->
                writeJunctionPlacementRecord(res, prim, trans, handler,
                    roadBlockId, sidewalkBlockId, markingBlockId,
                    protectedPlacements, junctionPlazaMinYByColumn, safeParticipants));
    }

    /**
     * 通用的按层刷新逻辑：按固定图层优先级升序写入，高优先级层覆盖低优先级层。
     */
    private static void flushSolidsByLayer(
            RoadGenerationResult result,
            RoadSolidModel solids,
            ICoordinateService transformer,
            IBlockProjectionService projectionHandler,
            SolidWriter writer) {
        List<RoadSolidPrimitive> primitives = solids.primitives();
        // Stable buckets preserve insertion order within each layer without boxing
        // and sorting an index for every voxel in a large preview.
        var buckets = new java.util.TreeMap<Integer, List<RoadSolidPrimitive>>();
        for (var primitive : primitives) {
            buckets.computeIfAbsent(RoadSolidLayerPriority.of(primitive.layer()), ignored -> new ArrayList<>()).add(primitive);
        }
        var layers = new ArrayList<>(buckets.keySet());
        for (var layer : layers) {
            com.plot.plugin.road.pipeline.RoadEdgeCancellation.check();
            List<RoadSolidPrimitive> bucket = buckets.get(layer);
            // Structural shell before clearance air so gravity blocks stabilize before
            // their support is removed (same TUNNEL layer, different materialPriority).
            bucket.sort((a, b) -> Integer.compare(b.materialPriority(), a.materialPriority()));
            int idx = 0;
            for (var primitive : bucket) {
                if ((idx++ & 255) == 0) {
                    com.plot.plugin.road.pipeline.RoadEdgeCancellation.check();
                }
                writer.write(result, primitive, transformer, projectionHandler);
            }
        }
    }

    /**
     * Solid写入器函数式接口
     */
    @FunctionalInterface
    private interface SolidWriter {
        void write(
            RoadGenerationResult result,
            RoadSolidPrimitive primitive,
            ICoordinateService transformer,
            IBlockProjectionService projectionHandler);
    }

    private static void writePlacementRecord(
            RoadGenerationResult result,
            RoadSolidPrimitive primitive,
            ICoordinateService transformer,
            IBlockProjectionService projectionHandler) {
        BlockPos pos = toBlockPos(primitive.planPoint(), primitive.elevation(), transformer);
        appendToResultBucket(result, primitive.layer(), pos);
        if (primitive.materialId() == null) {
            return;
        }
        result.recordPlacementByLayerPriority(
            pos,
            projectionHandler.getPreviewUndoPlaceholderBlockIdAt(pos),
            primitive.materialId(),
            primitive.layer(),
            primitive.materialPriority(),
            primitive.clearancePurpose(), primitive.overlayAuthorization());
    }

    private static void writeJunctionPlacementRecord(
            RoadGenerationResult result,
            RoadSolidPrimitive primitive,
            ICoordinateService transformer,
            IBlockProjectionService projectionHandler,
            String roadBlockId,
            String sidewalkBlockId,
            String markingBlockId,
            Set<BlockPos> protectedPlacements,
            Map<com.plot.plugin.road.pipeline.corridor.ColumnKey, Integer> junctionPlazaMinYByColumn,
            Set<String> participantEdgeIds) {
        // MKC04: explicit MARKING material on the primitive outranks the junction-wide default.
        String blockId = null;
        if (primitive.layer() == RoadSolidLayer.MARKING
                && primitive.materialId() != null
                && !primitive.materialId().isBlank()) {
            blockId = primitive.materialId();
        } else {
            blockId = resolveJunctionMaterialOverride(
                primitive.layer(), roadBlockId, sidewalkBlockId, markingBlockId);
            if (blockId == null) {
                blockId = primitive.materialId();
            }
        }
        if (blockId == null) {
            return;
        }
        BlockPos pos = toBlockPos(primitive.planPoint(), primitive.elevation(), transformer);
        appendToResultBucket(result, primitive.layer(), pos);
        // Plaza surface owns the junction footprint: edge TUNNEL clearance must not
        // outrank ROAD/SIDEWALK via layer priority after edge→aggregate merge.
        if (isJunctionPlazaSurface(primitive.layer())) {
            result.recordPlacementOverride(pos, projectionHandler.getPreviewUndoPlaceholderBlockIdAt(pos), blockId);
            result.placementLayers.put(pos, primitive.layer());
            result.placementMaterialPriorities.put(pos, primitive.materialPriority());
            // Junction plaza is a shared footprint: empty roadId is the carrier id used by
            // junction overlay permits (""), not whatever edgeId lingered on the aggregate.
            result.recordExpectedRoadSurface(new ExpectedRoadSurface(
                pos, blockId, primitive.layer(), ""));
            // TFB01: record participating edges and only revoke tunnel expectations belonging
            // to participating approaches — never silently erase unrelated independent tunnels.
            BlockPos key = pos.toImmutable();
            result.recordJunctionPlazaParticipants(key, participantEdgeIds);
            result.revokeTunnelExpectationIfAuthorized(key, "", participantEdgeIds, false);
            result.revokeTunnelExpectationIfAuthorized(key, "", participantEdgeIds, true);
            return;
        }
        // TFC01/TFC04: when junction clearance air legitimately clears a participating arm's
        // interior lining remnant (preserving vehicle headroom through junctions), revoke only
        // participating-arm lining expectations via multi-owner authority — never unrelated tunnels.
        if ("minecraft:air".equals(blockId)
                && primitive.layer() == RoadSolidLayer.TUNNEL
                && primitive.materialPriority() == RoadSolidMaterialPriority.CLEARANCE
                && result.expectedTunnelLining.contains(pos)
                && !protectedPlacements.contains(pos)) {
            result.revokeTunnelExpectationIfAuthorized(pos, "", participantEdgeIds, false);
        }
        // A sloping upper deck can be below the node's nominal clearance plane.
        // Junction excavation must respect the actual road and bridge placements.
        if (protectedPlacements.contains(pos)
                && ("minecraft:air".equals(blockId)
                    || primitive.layer() == RoadSolidLayer.TUNNEL
                    || primitive.layer() == RoadSolidLayer.SUBGRADE
                    || primitive.layer() == RoadSolidLayer.BRIDGE)) return;

        // 稳定化修复：路口清障空气（TUNNEL/AIR）在未铺设广场的列中不得抹除已有边路结构路面（如人行道/自行车道）；
        // 若本路口确实在同列更低标高铺设了权威广场，则允许清掉上方悬空的参与边过渡格，并同步作废其陈旧期望。
        boolean clearingSupersededApproachSurface = false;
        if ("minecraft:air".equals(blockId)) {
            com.plot.core.command.BlockRecord existingRec = result.placementRecords.get(pos);
            RoadSolidLayer existingLayer = result.placementLayers.get(pos);
            boolean existingEdgeSurface = existingRec != null
                && existingRec.newBlockId != null
                && !"minecraft:air".equals(existingRec.newBlockId)
                && isProtectedEdgeSurfaceLayer(existingLayer);
            if (existingEdgeSurface) {
                Integer plazaY = junctionPlazaMinYByColumn.get(
                    new com.plot.plugin.road.pipeline.corridor.ColumnKey(pos.getX(), pos.getZ()));
                if (plazaY == null || pos.getY() <= plazaY) {
                    return;
                }
                clearingSupersededApproachSurface = true;
            }
        }
        boolean placed = result.recordPlacementByLayerPriority(
            pos,
            projectionHandler.getPreviewUndoPlaceholderBlockIdAt(pos),
            blockId,
            primitive.layer(),
            primitive.materialPriority(),
            primitive.clearancePurpose(), primitive.overlayAuthorization());
        if (placed && clearingSupersededApproachSurface) {
            ExpectedRoadSurface existingExpected = result.expectedRoadSurfaces.get(pos);
            if (existingExpected != null
                    && (participantEdgeIds.isEmpty()
                        || existingExpected.roadId() == null
                        || existingExpected.roadId().isBlank()
                        || participantEdgeIds.contains(existingExpected.roadId()))) {
                result.revokeSurfaceExpectation(pos);
            }
        }
        if (placed
                && primitive.layer() == RoadSolidLayer.MARKING
                && com.plot.plugin.road.pipeline.marking.RoadRailShapeResolver.isRailBlockId(blockId)) {
            result.recordAuthorizedJunctionRail(pos, participantEdgeIds);
        }
    }

    private static boolean isProtectedEdgeSurfaceLayer(RoadSolidLayer layer) {
        return layer == RoadSolidLayer.ROAD
            || layer == RoadSolidLayer.SHOULDER
            || layer == RoadSolidLayer.SIDEWALK
            || layer == RoadSolidLayer.BIKE_LANE
            || layer == RoadSolidLayer.BRIDGE;
    }

    private static boolean isJunctionPlazaSurface(RoadSolidLayer layer) {
        return layer == RoadSolidLayer.ROAD
            || layer == RoadSolidLayer.SIDEWALK
            || layer == RoadSolidLayer.SHOULDER
            || layer == RoadSolidLayer.BIKE_LANE
            || layer == RoadSolidLayer.MEDIAN;
    }

    private static String resolveJunctionMaterialOverride(
            RoadSolidLayer layer,
            String roadBlockId,
            String sidewalkBlockId,
            String markingBlockId) {
        return switch (layer) {
            case ROAD, SHOULDER, BIKE_LANE, MEDIAN -> roadBlockId;
            case SIDEWALK -> sidewalkBlockId;
            case MARKING -> markingBlockId;
            default -> null;
        };
    }

    private static void appendToResultBucket(
            RoadGenerationResult result,
            RoadSolidLayer layer,
            BlockPos pos) {
        switch (layer) {
            case ROAD, MEDIAN, MARKING -> result.roadBlocks.add(pos);
            case SIDEWALK, BIKE_LANE, SHOULDER, GUARDRAIL, RETAINING_WALL, SUBGRADE -> result.sidewalkBlocks.add(pos);
            case BRIDGE -> result.bridgeBlocks.add(pos);
            case TUNNEL -> result.tunnelBlocks.add(pos);
            case STREETLIGHT -> result.streetlightBlocks.add(pos);
        }
    }
}
