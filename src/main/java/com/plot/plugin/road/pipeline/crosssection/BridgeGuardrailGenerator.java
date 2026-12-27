package com.plot.plugin.road.pipeline.crosssection;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.RoadConstructionType;
import com.plot.plugin.road.RoadDimensionUtils;
import com.plot.plugin.road.RoadParameterLimits;
import com.plot.plugin.road.geometry.RoadCorridorWidth;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.pipeline.CrossSectionBuildContext;
import com.plot.plugin.road.pipeline.RoadPathStationSampler;
import com.plot.plugin.road.pipeline.construction.RoadConstructionClassifier;
import com.plot.plugin.road.pipeline.construction.WaterCrossingConstructionResolver;
import com.plot.plugin.road.pipeline.corridor.ColumnKey;
import com.plot.plugin.road.pipeline.corridor.RoadCorridorPlan;
import com.plot.plugin.road.pipeline.corridor.RoadPavementSupportMaterials;
import com.plot.plugin.road.pipeline.corridor.SurfaceCell;
import com.plot.plugin.road.pipeline.geometry.PathSegment;
import com.plot.plugin.road.pipeline.profile.BuildHeightProfile;
import com.plot.plugin.road.pipeline.profile.DesignElevationSource;
import com.plot.plugin.road.pipeline.profile.SegmentHeightInfo;
import com.plot.plugin.road.pipeline.profile.environment.WaterCrossing;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidModel;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Places simple bridge guardrails along bridge deck edges (Minecraft fence style).
 */
public final class BridgeGuardrailGenerator {

    static final String DEFAULT_MATERIAL = ResolvedBridgeStructure.DEFAULT_GUARDRAIL_MATERIAL;

    private BridgeGuardrailGenerator() {
    }

    interface Host {
        String resolveBlockId(String material);

        int snapEndpointElevation(Vec2d center, int targetY);

        /** Plan-space to world column; used when corridor surface evidence is available. */
        default BlockPos canvasToBlockPos(Vec2d canvasPos) {
            return new BlockPos(
                (int) Math.round(canvasPos.x),
                0,
                (int) Math.round(canvasPos.y));
        }
    }

    static void generate(
            Host host,
            RoadSolidModel solids,
            List<RoadConstructionType> constructionTypes,
            List<PathSegment> segments,
            List<SegmentHeightInfo> heightInfos,
            CrossSectionBuildContext crossSections,
            double unitsPerBlock,
            DesignElevationSource designElevation,
            BuildHeightProfile buildProfile,
            List<WaterCrossing> profileWaterCrossings,
            String guardrailMaterial) {
        generate(
            host,
            solids,
            constructionTypes,
            segments,
            heightInfos,
            crossSections,
            unitsPerBlock,
            designElevation,
            buildProfile,
            profileWaterCrossings,
            guardrailMaterial,
            RoadParameterLimits.DEFAULT_BRIDGE_GUARDRAIL_HEIGHT_BLOCKS,
            null);
    }

    static void generate(
            Host host,
            RoadSolidModel solids,
            List<RoadConstructionType> constructionTypes,
            List<PathSegment> segments,
            List<SegmentHeightInfo> heightInfos,
            CrossSectionBuildContext crossSections,
            double unitsPerBlock,
            DesignElevationSource designElevation,
            BuildHeightProfile buildProfile,
            List<WaterCrossing> profileWaterCrossings,
            String guardrailMaterial,
            int guardrailHeightBlocks) {
        generate(
            host,
            solids,
            constructionTypes,
            segments,
            heightInfos,
            crossSections,
            unitsPerBlock,
            designElevation,
            buildProfile,
            profileWaterCrossings,
            guardrailMaterial,
            guardrailHeightBlocks,
            null);
    }

    static void generate(
            Host host,
            RoadSolidModel solids,
            List<RoadConstructionType> constructionTypes,
            List<PathSegment> segments,
            List<SegmentHeightInfo> heightInfos,
            CrossSectionBuildContext crossSections,
            double unitsPerBlock,
            DesignElevationSource designElevation,
            BuildHeightProfile buildProfile,
            List<WaterCrossing> profileWaterCrossings,
            String guardrailMaterial,
            int guardrailHeightBlocks,
            RoadCorridorPlan corridorPlan) {
        boolean hasDeck = corridorPlan != null ? corridorPlan.hasBridgeDeckColumns()
            : constructionTypes.stream().anyMatch(RoadConstructionType::isBridgeFamily);
        if (!hasDeck) {
            return;
        }
        String blockId = host.resolveBlockId(
            guardrailMaterial == null || guardrailMaterial.isBlank()
                ? DEFAULT_MATERIAL
                : guardrailMaterial);
        int height = RoadParameterLimits.clampBridgeGuardrailHeightBlocks(guardrailHeightBlocks);
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        var left = new RailSide(corridorPlan, solids, height, blockId);
        var right = new RailSide(corridorPlan, solids, height, blockId);
        // GMA03: force-sample STEP/SMOOTH events like the corridor builder.
        RoadPathStationSampler.forEachLocated(
            segments,
            heightInfos,
            crossSections.samplingOriented().forward(),
            crossSections::sectionStationAtGeometryLocal,
            unitsPerBlock,
            designElevation,
            buildProfile,
            host::snapEndpointElevation,
            null,
            false,
            crossSections.mandatoryGeometryLocals(),
            (center, leftNormal, designY, chainage, segmentIndex, geometryLocal) -> {
                boolean bridgeStation = RoadConstructionClassifier.constructionTypeAt(
                    constructionTypes, segmentIndex).isBridgeFamily();
                double worldStation = geometryLocal / scale;
                boolean waterCrossingReject = corridorPlan == null
                    && !WaterCrossingConstructionResolver.isBridgeDeckStation(profileWaterCrossings, worldStation);
                if ((corridorPlan == null && !bridgeStation) || waterCrossingReject) {
                    left.reset();
                    right.reset();
                    return;
                }
                ResolvedCrossSection section = crossSections.resolve(chainage);
                int width = RoadCorridorWidth.bridgeDeckWidthBlocks(section);
                Vec2d normal = leftNormal.lengthSquared() > 1e-12
                    ? leftNormal.normalize() : new Vec2d(0, 1);
                Edge leftEdge = findEdge(host, center, normal, designY, scale, corridorPlan,
                    RoadDimensionUtils.maxLateralOffset(width));
                Edge rightEdge = findEdge(host, center, normal.multiply(-1), designY, scale, corridorPlan,
                    Math.abs(RoadDimensionUtils.minLateralOffset(width)));
                if (corridorPlan != null && leftEdge == null && rightEdge == null
                        && !corridorPlan.isBridgeDeckColumn(column(host.canvasToBlockPos(center)))) {
                    left.reset();
                    right.reset();
                    return;
                }
                left.accept(leftEdge);
                right.accept(rightEdge);
            });
    }

    private record Edge(ColumnKey column, Vec2d point, int y, Vec2d outward) {}

    private static Edge findEdge(
            Host host, Vec2d center, Vec2d outward, int designY, double scale,
            RoadCorridorPlan plan, int outerSteps) {
        if (plan == null) {
            return new Edge(null, center.add(outward.multiply(outerSteps * scale)), designY, outward);
        }
        ColumnKey origin = column(host.canvasToBlockPos(center));
        ColumnKey outside = column(host.canvasToBlockPos(center.add(outward.multiply(8 * scale))));
        Vec2d worldOutward = new Vec2d(outside.worldX() - origin.worldX(), outside.worldZ() - origin.worldZ());
        Edge last = null;
        for (int step = 0; step <= outerSteps + 4; step++) {
            Vec2d point = center.add(outward.multiply(step * scale));
            ColumnKey key = column(host.canvasToBlockPos(point));
            SurfaceCell cell = plan.surfaceMask().get(key);
            if (cell == null) {
                return isOutwardRim(plan, last, worldOutward) ? last : null;
            }
            if (last == null && !isSupportedDeck(plan, key, cell)) {
                // 中心线可能是隔离带或浅土坎，继续向外扫描以命中真正的桥面边缘。
                if (cell.layer() == RoadSolidLayer.MEDIAN || isHardDeckLayer(cell.layer())) {
                    continue;
                }
                return null;
            }
            if (!isSupportedDeck(plan, key, cell) || Math.abs(cell.surfaceY() - designY) > 1) {
                return isOutwardRim(plan, last, worldOutward) ? last : null;
            }
            last = new Edge(key, cell.planPoint(), cell.surfaceY(), worldOutward);
        }
        // 射线在 outerSteps + 4 格内未离开路面（常见于尖角折转重叠区或路口广场内部），禁止把护栏插进路中。
        return null;
    }

    private static boolean isOutwardRim(RoadCorridorPlan plan, Edge edge, Vec2d outward) {
        if (plan == null || edge == null || edge.column() == null) {
            return false;
        }
        ColumnKey key = edge.column();
        int[][] cardinal = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] step : cardinal) {
            if (step[0] * outward.x + step[1] * outward.y >= -1e-6
                    && plan.surfaceMask().get(new ColumnKey(key.worldX() + step[0], key.worldZ() + step[1])) == null) {
                return true;
            }
        }
        return false;
    }

    private static boolean isInsideAnyWaterCrossing(List<WaterCrossing> crossings, double worldStation) {
        if (crossings == null || crossings.isEmpty()) {
            return false;
        }
        for (WaterCrossing crossing : crossings) {
            if (crossing != null
                    && worldStation >= crossing.approachStartStation() - 1e-6
                    && worldStation <= crossing.exitEndStation() + 1e-6) {
                return true;
            }
        }
        return false;
    }

    private static ColumnKey column(BlockPos pos) {
        return new ColumnKey(pos.getX(), pos.getZ());
    }

    private static boolean isSupportedDeck(RoadCorridorPlan plan, ColumnKey key, SurfaceCell cell) {
        return cell != null && plan.isBridgeDeckColumn(key) && isHardDeckLayer(cell.layer())
            && RoadPavementSupportMaterials.isGeneratedStructuralSupport(cell.layer(), cell.materialId());
    }

    /** Connect consecutive rays on one side using the rasterized outline, including width steps. */
    private static final class RailSide {
        private static final int[][] NEIGHBORS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        private static final int OUTLINE_SEARCH_MARGIN = 8;

        private final RoadCorridorPlan plan;
        private final RoadSolidModel solids;
        private final int height;
        private final String material;
        private Edge previous;
        private int missedRays;

        private RailSide(RoadCorridorPlan plan, RoadSolidModel solids, int height, String material) {
            this.plan = plan;
            this.solids = solids;
            this.height = height;
            this.material = material;
        }

        private void reset() {
            previous = null;
            missedRays = 0;
        }

        private void accept(Edge edge) {
            if (edge == null) {
                // A raster corner can hide the rim from a few consecutive rays while
                // the deck under the centerline remains continuous.
                if (++missedRays > 3) {
                    reset();
                }
                return;
            }
            if (previous != null && edge.column() != null && !edge.column().equals(previous.column())) {
                connect(previous, edge);
            }
            stackGuardrail(solids, edge.point(), edge.y(), height, material);
            previous = edge;
            missedRays = 0;
        }

        private void connect(Edge start, Edge end) {
            ColumnKey first = start.column();
            ColumnKey last = end.column();
            int minX = Math.min(first.worldX(), last.worldX()) - OUTLINE_SEARCH_MARGIN;
            int maxX = Math.max(first.worldX(), last.worldX()) + OUTLINE_SEARCH_MARGIN;
            int minZ = Math.min(first.worldZ(), last.worldZ()) - OUTLINE_SEARCH_MARGIN;
            int maxZ = Math.max(first.worldZ(), last.worldZ()) + OUTLINE_SEARCH_MARGIN;
            Vec2d outward = start.outward().add(end.outward());
            var queue = new ArrayDeque<ColumnKey>();
            Map<ColumnKey, ColumnKey> previousColumn = new HashMap<>();
            queue.add(first);
            previousColumn.put(first, first);
            while (!queue.isEmpty()) {
                ColumnKey from = queue.remove();
                if (from.equals(last)) {
                    for (ColumnKey key = previousColumn.get(last); !key.equals(first); key = previousColumn.get(key)) {
                        SurfaceCell cell = plan.surfaceMask().get(key);
                        stackGuardrail(solids, cell.planPoint(), cell.surfaceY(), height, material);
                    }
                    return;
                }
                int y = plan.surfaceMask().get(from).surfaceY();
                for (int[] step : NEIGHBORS) {
                    int x = from.worldX() + step[0];
                    int z = from.worldZ() + step[1];
                    if (x < minX || x > maxX || z < minZ || z > maxZ) {
                        continue;
                    }
                    ColumnKey key = new ColumnKey(x, z);
                    SurfaceCell cell = plan.surfaceMask().get(key);
                    if (!previousColumn.containsKey(key) && isSupportedDeck(plan, key, cell)
                            && Math.abs(cell.surfaceY() - y) <= 1
                            && (key.equals(last) || isSideBoundary(key, outward))) {
                        previousColumn.put(key, from);
                        queue.add(key);
                    }
                }
            }
        }

        private boolean isSideBoundary(ColumnKey key, Vec2d outward) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if ((dx != 0 || dz != 0) && dx * outward.x + dz * outward.y >= 0
                            && plan.surfaceMask().get(new ColumnKey(key.worldX() + dx, key.worldZ() + dz)) == null) {
                        return true;
                    }
                }
            }
            return false;
        }
    }

    private static void stackGuardrail(
            RoadSolidModel solids,
            Vec2d point,
            int deckY,
            int heightBlocks,
            String blockId) {
        for (int level = 1; level <= heightBlocks; level++) {
            solids.add(point, deckY + level, RoadSolidLayer.GUARDRAIL, blockId);
        }
    }

    private static boolean isHardDeckLayer(RoadSolidLayer layer) {
        return layer == RoadSolidLayer.ROAD
            || layer == RoadSolidLayer.SHOULDER
            || layer == RoadSolidLayer.SIDEWALK
            || layer == RoadSolidLayer.BIKE_LANE;
    }
}
