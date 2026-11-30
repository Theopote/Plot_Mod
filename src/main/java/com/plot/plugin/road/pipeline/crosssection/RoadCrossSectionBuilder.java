package com.plot.plugin.road.pipeline.crosssection;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.RoadConstructionType;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.pipeline.CrossSectionBuildContext;
import com.plot.plugin.road.pipeline.RoadEdgeBuildMetrics;
import com.plot.plugin.road.pipeline.RoadPathStationSampler;
import com.plot.plugin.road.pipeline.RoadGenerationPipelineContext;
import com.plot.plugin.road.pipeline.construction.ConstructionDetection;
import com.plot.plugin.road.pipeline.corridor.ClearanceCell;
import com.plot.plugin.road.pipeline.corridor.ColumnKey;
import com.plot.plugin.road.pipeline.corridor.GradeSeparationBuildContext;
import com.plot.plugin.road.pipeline.corridor.JunctionCorridorBuildContext;
import com.plot.plugin.road.pipeline.corridor.RoadCorridorConstructionMode;
import com.plot.plugin.road.pipeline.corridor.RoadCorridorPlan;
import com.plot.plugin.road.pipeline.corridor.SurfaceCell;
import com.plot.plugin.road.pipeline.facility.StationFacilityJunctionTrim;
import com.plot.plugin.road.pipeline.profile.environment.WaterCrossing;
import com.plot.plugin.road.pipeline.geometry.PathSegment;
import com.plot.plugin.road.pipeline.profile.BuildHeightProfile;
import com.plot.plugin.road.pipeline.profile.DesignElevationSource;
import com.plot.plugin.road.pipeline.profile.SegmentHeightInfo;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidModel;
import com.plot.core.terrain.TerrainSampler;
import net.minecraft.util.math.BlockPos;

import java.util.List;

/**
 * Builds cross-section layers not covered by {@link com.plot.plugin.road.pipeline.corridor.RoadCorridorPlanBuilder}:
 * bridge deck underlays, bridge structures, guardrails, median.
 */
public final class RoadCrossSectionBuilder {
    private RoadCrossSectionBuilder() {
    }

    public static void build(RoadGenerationPipelineContext ctx, RoadGenerationPipelineContext.Host host) {
        CrossSectionBuildContext crossSections = ctx.request().crossSections();
        List<PathSegment> segments = ctx.segments();
        List<SegmentHeightInfo> heightInfos = ctx.heightInfos();
        ConstructionDetection detection = ctx.detection();
        TerrainSampler terrain = ctx.terrain();
        RoadSolidModel solids = ctx.solids();
        RoadEdgeBuildMetrics metrics = ctx.metrics();
        double unitsPerBlock = ctx.unitsPerBlock();
        CrossSectionHost crossSectionHost = CrossSectionHost.from(host, ctx.request().bridgeStructure());
        DesignElevationSource designElevation = ctx.request().designElevation();
        BuildHeightProfile buildProfile = ctx.buildProfile();
        metrics.bridgeCount = detection.runs().isEmpty()
            ? detection.bridges().size()
            : (int) detection.runCount(RoadConstructionType.BRIDGE);
        metrics.tunnelCount = detection.runs().isEmpty()
            ? detection.tunnels().size()
            : (int) detection.runCount(RoadConstructionType.TUNNEL);

        generateBridgeDeckUnderlays(
            crossSectionHost,
            solids,
            terrain,
            ctx.corridorPlan(),
            ctx.request().gradeSeparation());

        generateBridgeStructures(
            crossSectionHost,
            solids,
            detection.constructionTypes(),
            segments,
            heightInfos,
            crossSections,
            terrain,
            unitsPerBlock,
            designElevation,
            buildProfile,
            ctx.request().profileWaterCrossings(),
            ctx.request().gradeSeparation());

        generateBridgeGuardrails(
            crossSectionHost,
            solids,
            detection.constructionTypes(),
            segments,
            heightInfos,
            crossSections,
            unitsPerBlock,
            designElevation,
            buildProfile,
            ctx.request().profileWaterCrossings(),
            ctx.corridorPlan());

        generateMedianBlocks(
            crossSectionHost,
            solids,
            segments,
            heightInfos,
            crossSections,
            unitsPerBlock,
            designElevation,
            buildProfile,
            ctx.corridorPlan(),
            ctx.request().junctionCorridor(),
            ctx.request().gradeSeparation());
    }

    private interface CrossSectionHost {
        BlockPos canvasToBlockPos(Vec2d canvasPos);

        String resolveBlockId(String material);

        int snapEndpointElevation(Vec2d center, int targetY);

        double estimateCanvasUnitsPerBlock(List<Vec2d> pathPoints, List<PathSegment> segments);

        int bridgeThreshold();

        boolean generateBridgePillars();

        double bridgePierSpacingBlocks();

        String bridgePierMaterial();

        com.plot.plugin.road.model.section.BridgePierStyle bridgePierStyle();

        int bridgePierDiameterBlocks();

        int bridgePierOffsetBlocks();

        boolean includeBridgeGuardrail();

        String bridgeGuardrailMaterial();

        int bridgeGuardrailHeightBlocks();

        static CrossSectionHost from(
                RoadGenerationPipelineContext.Host host,
                ResolvedBridgeStructure bridgeStructure) {
            ResolvedBridgeStructure resolved = bridgeStructure != null
                ? bridgeStructure
                : ResolvedBridgeStructure.fromConfig(host.config());
            return new CrossSectionHost() {
                @Override
                public BlockPos canvasToBlockPos(Vec2d canvasPos) {
                    return host.canvasToBlockPos(canvasPos);
                }

                @Override
                public String resolveBlockId(String material) {
                    return host.resolveBlockId(material);
                }

                @Override
                public int snapEndpointElevation(Vec2d center, int targetY) {
                    return host.snapEndpointElevation(center, targetY);
                }

                @Override
                public double estimateCanvasUnitsPerBlock(List<Vec2d> pathPoints, List<PathSegment> segments) {
                    return host.estimateCanvasUnitsPerBlock(pathPoints, segments);
                }

                @Override
                public int bridgeThreshold() {
                    return host.bridgeThreshold();
                }

                @Override
                public boolean generateBridgePillars() {
                    return resolved.generatePillars();
                }

                @Override
                public double bridgePierSpacingBlocks() {
                    return resolved.pierSpacingBlocks();
                }

                @Override
                public String bridgePierMaterial() {
                    return resolved.pierMaterial();
                }

                @Override
                public com.plot.plugin.road.model.section.BridgePierStyle bridgePierStyle() {
                    return resolved.pierStyle();
                }

                @Override
                public int bridgePierDiameterBlocks() {
                    return resolved.pierDiameterBlocks();
                }

                @Override
                public int bridgePierOffsetBlocks() {
                    return resolved.pierOffsetBlocks();
                }

                @Override
                public boolean includeBridgeGuardrail() {
                    return resolved.includeGuardrail();
                }

                @Override
                public String bridgeGuardrailMaterial() {
                    return resolved.guardrailMaterial();
                }

                @Override
                public int bridgeGuardrailHeightBlocks() {
                    return resolved.guardrailHeightBlocks();
                }
            };
        }
    }

    /**
     * GMA01: places bridge deck structure at {@code surfaceY - 1} from the already-rasterized
     * corridor surface mask — not an independent centerline sweep.
     */
    private static void generateBridgeDeckUnderlays(
            CrossSectionHost host,
            RoadSolidModel solids,
            TerrainSampler terrain,
            RoadCorridorPlan corridorPlan,
            GradeSeparationBuildContext gradeSeparation) {
        if (corridorPlan == null || corridorPlan.surfaceMask() == null) {
            return;
        }
        String bridgeStructureBlockId = host.resolveBlockId(BridgeStructureGenerator.DECK_SLAB_MATERIAL);
        boolean elevatedDeckEdge = gradeSeparation != null && gradeSeparation.elevatedRoadEdge();
        for (var entry : corridorPlan.surfaceMask().entries()) {
            SurfaceCell surface = entry.getValue();
            if (surface == null || !isHardDeckSurface(surface.layer())) {
                continue;
            }
            ClearanceCell clearance = corridorPlan.clearanceCell(entry.getKey());
            if (!needsBridgeDeckUnderlay(clearance, elevatedDeckEdge)) {
                continue;
            }
            Vec2d planPoint = surface.planPoint();
            int surfaceY = surface.surfaceY();
            // Never bury a protected underpass volume with deck structure.
            if (gradeSeparation != null && gradeSeparation.protects(planPoint, surfaceY - 1)) {
                continue;
            }
            if (!shouldPlaceDeckUnderlay(surfaceY, terrain.sampleSurfaceY(planPoint))) {
                continue;
            }
            solids.add(planPoint, surfaceY - 1, RoadSolidLayer.BRIDGE, bridgeStructureBlockId);
        }
    }

    private static boolean isHardDeckSurface(RoadSolidLayer layer) {
        return layer == RoadSolidLayer.ROAD
            || layer == RoadSolidLayer.SHOULDER
            || layer == RoadSolidLayer.SIDEWALK
            || layer == RoadSolidLayer.BIKE_LANE;
    }

    private static boolean needsBridgeDeckUnderlay(ClearanceCell clearance, boolean elevatedDeckEdge) {
        if (clearance != null) {
            RoadCorridorConstructionMode mode = clearance.mode();
            if (mode == RoadCorridorConstructionMode.TUNNEL
                    || mode == RoadCorridorConstructionMode.PORTAL
                    || mode == RoadCorridorConstructionMode.SHELTER) {
                return false;
            }
            if (mode == RoadCorridorConstructionMode.BRIDGE) {
                return true;
            }
        }
        // Elevated edges disable open fill — still need a continuous deck slab under hard pavement.
        return elevatedDeckEdge;
    }

    /**
     * 桥段已判定为桥时铺桥面板（含 1 格空隙与同标高桥台）。
     * BRIDGE 支撑校验不认原地形，岸坡桥台也必须有本次生成的承重层。
     */
    static boolean shouldPlaceDeckUnderlay(int targetY, int groundY) {
        return groundY <= targetY;
    }

    private static void generateMedianBlocks(
            CrossSectionHost host,
            RoadSolidModel solids,
            List<PathSegment> segments,
            List<SegmentHeightInfo> heightInfos,
            CrossSectionBuildContext crossSections,
            double unitsPerBlock,
            DesignElevationSource designElevation,
            BuildHeightProfile buildProfile,
            RoadCorridorPlan corridorPlan,
            JunctionCorridorBuildContext junctionCorridor,
            GradeSeparationBuildContext gradeSeparation) {
        StationFacilityJunctionTrim.FacilityEndpointTrim endpointTrim =
            junctionCorridor != null ? junctionCorridor.endpointTrim() : null;
        boolean elevatedContinuous = gradeSeparation != null && gradeSeparation.elevatedRoadEdge();
        // GMA03: force-sample STEP/SMOOTH events like the corridor builder.
        RoadPathStationSampler.forEachLocated(
            segments,
            heightInfos,
            crossSections.samplingOriented().forward(),
            crossSections::chainageAtGeometryLocal,
            unitsPerBlock,
            designElevation,
            buildProfile,
            host::snapEndpointElevation,
            endpointTrim,
            true,
            crossSections.mandatoryGeometryLocals(),
            (center, leftNormal, targetY, chainage, segmentIndex, geometryLocal) -> {
                ResolvedCrossSection crossSection = crossSections.resolve(chainage);
                if (!crossSection.includeMedian || crossSection.medianWidth <= 0
                        || crossSection.medianMaxLateral < crossSection.medianMinLateral) {
                    return;
                }
                String blockId = host.resolveBlockId(crossSection.medianMaterial);
                int height = Math.max(1, crossSection.medianHeight);
                // GM06/GMA04: leftNormal already points to +lateral; do not mirror with *(-1).
                Vec2d lateral = leftNormal.lengthSquared() > 1e-12
                    ? leftNormal.normalize()
                    : new Vec2d(0, 1);
                for (int col = crossSection.medianMinLateral; col <= crossSection.medianMaxLateral; col++) {
                    Vec2d point = center.add(lateral.multiply(col * unitsPerBlock));
                    BlockPos column = host.canvasToBlockPos(point);
                    ColumnKey key = new ColumnKey(column.getX(), column.getZ());
                    // GMA05: at-grade plaza footprint trims median.
                    // Elevated decks share XZ with lower plaza — only skip when this column is not a
                    // BRIDGE/elevated deck surface (endpointTrim still cuts at-grade approaches).
                    if (junctionCorridor != null
                            && junctionCorridor.hasColumnMask()
                            && junctionCorridor.worldFootprint().paveColumns().contains(key)
                            && !isElevatedDeckColumn(corridorPlan, key, elevatedContinuous)) {
                        continue;
                    }
                    int surfaceY = resolveMedianSurfaceY(corridorPlan, key, targetY);
                    if (surfaceY == Integer.MIN_VALUE) {
                        continue;
                    }
                    for (int dy = 1; dy <= height; dy++) {
                        solids.add(point, surfaceY + dy, RoadSolidLayer.MEDIAN, blockId);
                    }
                }
            });
    }

    /**
     * Elevated continuous edges keep median on BRIDGE clearance columns even when the lower
     * plaza footprint overlaps the same XZ; at-grade plaza columns are still trimmed.
     */
    private static boolean isElevatedDeckColumn(
            RoadCorridorPlan corridorPlan,
            ColumnKey key,
            boolean elevatedContinuous) {
        if (!elevatedContinuous || corridorPlan == null) {
            return false;
        }
        ClearanceCell clearance = corridorPlan.clearanceCell(key);
        return clearance != null && clearance.mode() == RoadCorridorConstructionMode.BRIDGE;
    }

    /**
     * GM05: median base is the actual carriageway surface when corridor evidence exists.
     * Returns {@link Integer#MIN_VALUE} when a corridor plan is present but this column has no ROAD.
     */
    private static int resolveMedianSurfaceY(
            RoadCorridorPlan corridorPlan,
            ColumnKey key,
            int fallbackY) {
        if (corridorPlan == null || corridorPlan.surfaceMask() == null) {
            return fallbackY;
        }
        SurfaceCell cell = corridorPlan.surfaceMask().get(key);
        if (cell == null || cell.layer() != RoadSolidLayer.ROAD) {
            return Integer.MIN_VALUE;
        }
        return cell.surfaceY();
    }

    private static void generateBridgeStructures(
            CrossSectionHost host,
            RoadSolidModel solids,
            List<RoadConstructionType> constructionTypes,
            List<PathSegment> segments,
            List<SegmentHeightInfo> heightInfos,
            CrossSectionBuildContext crossSections,
            TerrainSampler terrain,
            double unitsPerBlock,
            DesignElevationSource designElevation,
            BuildHeightProfile buildProfile,
            List<WaterCrossing> profileWaterCrossings,
            com.plot.plugin.road.pipeline.corridor.GradeSeparationBuildContext gradeSeparation) {
        if (!host.generateBridgePillars()) {
            return;
        }
        BridgeStructureGenerator.generate(
            new BridgeStructureGenerator.Host() {
                @Override
                public String resolveBlockId(String material) {
                    return host.resolveBlockId(material);
                }

                @Override
                public int snapEndpointElevation(Vec2d center, int targetY) {
                    return host.snapEndpointElevation(center, targetY);
                }
            },
            solids,
            constructionTypes,
            segments,
            heightInfos,
            crossSections,
            terrain,
            unitsPerBlock,
            designElevation,
            buildProfile,
            profileWaterCrossings,
            gradeSeparation,
            host.bridgePierSpacingBlocks(),
            host.bridgePierMaterial(),
            host.bridgePierStyle(),
            host.bridgePierDiameterBlocks(),
            host.bridgePierOffsetBlocks());
    }

    private static void generateBridgeGuardrails(
            CrossSectionHost host,
            RoadSolidModel solids,
            List<RoadConstructionType> constructionTypes,
            List<PathSegment> segments,
            List<SegmentHeightInfo> heightInfos,
            CrossSectionBuildContext crossSections,
            double unitsPerBlock,
            DesignElevationSource designElevation,
            BuildHeightProfile buildProfile,
            List<com.plot.plugin.road.pipeline.profile.environment.WaterCrossing> profileWaterCrossings,
            RoadCorridorPlan corridorPlan) {
        if (!host.includeBridgeGuardrail()) {
            return;
        }
        BridgeGuardrailGenerator.generate(
            new BridgeGuardrailGenerator.Host() {
                @Override
                public String resolveBlockId(String material) {
                    return host.resolveBlockId(material);
                }

                @Override
                public int snapEndpointElevation(Vec2d center, int targetY) {
                    return host.snapEndpointElevation(center, targetY);
                }

                @Override
                public BlockPos canvasToBlockPos(Vec2d canvasPos) {
                    return host.canvasToBlockPos(canvasPos);
                }
            },
            solids,
            constructionTypes,
            segments,
            heightInfos,
            crossSections,
            unitsPerBlock,
            designElevation,
            buildProfile,
            profileWaterCrossings,
            host.bridgeGuardrailMaterial(),
            host.bridgeGuardrailHeightBlocks(),
            corridorPlan);
    }

}
