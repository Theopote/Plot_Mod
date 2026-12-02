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
        int bridgeThreshold = host.bridgeThreshold();
        for (var entry : corridorPlan.surfaceMask().entries()) {
            SurfaceCell surface = entry.getValue();
            if (surface == null || !isHardDeckSurface(surface.layer())) {
                continue;
            }
            ClearanceCell clearance = corridorPlan.clearanceCell(entry.getKey());
            Vec2d planPoint = surface.planPoint();
            int surfaceY = surface.surfaceY();
            int groundY = terrain.sampleSurfaceY(planPoint);
            if (!needsBridgeDeckUnderlay(
                    clearance, elevatedDeckEdge, surfaceY, groundY, bridgeThreshold)) {
                continue;
            }
            int underlayY = surfaceY - 1;
            // GMC01: use independent grade-sep elevated pavement (zone.floorY), matching
            // RoadSurfacePlacementPass clear-to = floorY - SUPPORT_DEPTH - 1. Do not short-circuit
            // on underlayY >= surfaceY - 1 (always true when SUPPORT_DEPTH == 1).
            if (intrudesUnderpassBelowDeckSupport(gradeSeparation, planPoint, surfaceY, underlayY)) {
                continue;
            }
            if (!shouldPlaceDeckUnderlay(surfaceY, groundY)) {
                continue;
            }
            solids.add(planPoint, underlayY, RoadSolidLayer.BRIDGE, bridgeStructureBlockId);
        }
    }

    /**
     * Blocks underlays that would sit in reserved underpass clearance.
     * <p>
     * Contract matches {@code RoadSurfacePlacementPass}: for a near-elevated surface
     * ({@code |surfaceY - zone.floorY| <= 1}), support and clearance are keyed off the
     * <em>actual</em> local deck Y ({@code clearTo = surfaceY - SUPPORT_DEPTH - 1}).
     * Own elevated-edge pavement always uses local {@code surfaceY} (ramps inside the
     * underpass polygon must still receive a bearing slab). Foreign surfaces on
     * non-elevated edges still use {@code zone.floorY} as authority.
     */
    static boolean intrudesUnderpassBelowDeckSupport(
            GradeSeparationBuildContext gradeSeparation,
            Vec2d planPoint,
            int surfaceY,
            int underlayY) {
        if (gradeSeparation == null || planPoint == null || gradeSeparation.protectedZones().isEmpty()) {
            return false;
        }
        int supportDepth =
            com.plot.plugin.road.pipeline.corridor.JunctionTerrainClearance.ELEVATED_DECK_SUPPORT_DEPTH;
        boolean elevatedOwnEdge = gradeSeparation.elevatedRoadEdge();
        boolean intrudesAnyZone = false;
        for (GradeSeparationBuildContext.ProtectedUnderpassZone zone : gradeSeparation.protectedZones()) {
            if (!com.plot.plugin.road.RoadGeometryUtils.pointInPolygon(planPoint, zone.polygon())) {
                continue;
            }
            int elevatedAuthorityY = zone.floorY();
            boolean nearElevatedSurface = Math.abs(surfaceY - elevatedAuthorityY) <= 1;
            if (elevatedOwnEdge || nearElevatedSurface) {
                // Actual deck authority — same as final seal/clear using elevatedPavementY.
                int supportBottom = surfaceY - supportDepth;
                if (underlayY >= supportBottom && underlayY < surfaceY) {
                    continue; // necessary support for this local deck
                }
                if (underlayY < supportBottom) {
                    intrudesAnyZone = true;
                }
                continue;
            }
            // Foreign pavement inside the protected polygon — keep zone.floorY clearance.
            if (underlayY < elevatedAuthorityY) {
                intrudesAnyZone = true;
            }
        }
        return intrudesAnyZone;
    }

    private static boolean isHardDeckSurface(RoadSolidLayer layer) {
        return layer == RoadSolidLayer.ROAD
            || layer == RoadSolidLayer.SHOULDER
            || layer == RoadSolidLayer.SIDEWALK
            || layer == RoadSolidLayer.BIKE_LANE;
    }

    /** Package-visible for unit coverage of OPEN void wedges on curved bridges. */
    static boolean needsBridgeDeckUnderlay(
            ClearanceCell clearance,
            boolean elevatedDeckEdge,
            int surfaceY,
            int groundY,
            int bridgeThreshold) {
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
            // Curve / abutment wedges can retain OPEN+ROAD clearance while spanning a
            // bridge-scale void (SolidEmitter refuses open fill past bridgeThreshold).
            // Seat the same deck underlay those columns would get if classified BRIDGE.
            if (mode == RoadCorridorConstructionMode.OPEN
                    && !com.plot.plugin.road.pipeline.construction.RoadEarthworkPolicy
                        .allowsOpenFillHeight(surfaceY, groundY, bridgeThreshold)) {
                return true;
            }
        }
        // Elevated edges disable open fill — still need a continuous deck slab under hard pavement.
        return elevatedDeckEdge;
    }

    /**
     * 桥段已判定为桥时铺桥面板（含 1 格空隙、同标高桥台与切入岸坡的桥台）。
     * BRIDGE 支撑校验不认原地形，岸坡桥台也必须有本次生成的承重层。
     */
    static boolean shouldPlaceDeckUnderlay(int targetY, int groundY) {
        // Signature keeps (targetY, groundY) for call-site readability. Once
        // needsBridgeDeckUnderlay already qualified the column, cut abutments
        // (groundY > targetY) still need a generated slab — BRIDGE integrity
        // rejects terrain fallback.
        return true;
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
        double loopLength = crossSections.canonicalRoadLength();
        boolean loopRoad = crossSections.isLoopTopology();
        // GMD01: two-phase — collect enable/disable offers for every sample, then arbitrate.
        // Disable offers always enter the set (no dependency on a prior enable winner).
        java.util.Map<ColumnKey, java.util.List<MedianColumnCandidate>> offers =
            new java.util.LinkedHashMap<>();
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
                double sectionStation = crossSections.sectionStationAtGeometryLocal(geometryLocal);
                if (!Double.isFinite(sectionStation)) {
                    sectionStation = chainage;
                }
                ResolvedCrossSection crossSection = crossSections.resolve(sectionStation);
                Vec2d lateral = leftNormal.lengthSquared() > 1e-12
                    ? leftNormal.normalize()
                    : new Vec2d(0, 1);
                boolean enabled = crossSection.includeMedian
                    && crossSection.medianWidth > 0
                    && crossSection.medianMaxLateral >= crossSection.medianMinLateral;
                int pad = medianCenterPad(crossSection);
                // GME01: track world columns claimed by this sample's enable offers so a neighboring
                // disable lateral that snaps into the same BlockPos cannot cancel them.
                java.util.Set<ColumnKey> liveColumns = new java.util.HashSet<>();
                if (enabled) {
                    String blockId = host.resolveBlockId(crossSection.medianMaterial);
                    int height = Math.max(1, crossSection.medianHeight);
                    for (int col = crossSection.medianMinLateral; col <= crossSection.medianMaxLateral; col++) {
                        maybeCollectMedianOffer(
                            offers, liveColumns, true, center, lateral, col, unitsPerBlock, host,
                            corridorPlan, targetY, sectionStation, height, blockId, true,
                            junctionCorridor, elevatedContinuous);
                    }
                }
                // Always collect disable offers for center laterals this section does not own
                // (full close, width shrink, or center shift) — order-independent.
                for (int col = -pad; col <= pad; col++) {
                    if (enabled
                            && col >= crossSection.medianMinLateral
                            && col <= crossSection.medianMaxLateral) {
                        continue;
                    }
                    maybeCollectMedianOffer(
                        offers, liveColumns, false, center, lateral, col, unitsPerBlock, host,
                        corridorPlan, targetY, sectionStation, 0, null, false,
                        junctionCorridor, elevatedContinuous);
                }
            });
        java.util.Map<ColumnKey, MedianColumnCandidate> winners = new java.util.LinkedHashMap<>();
        for (var entry : offers.entrySet()) {
            MedianColumnCandidate best = null;
            for (MedianColumnCandidate candidate : entry.getValue()) {
                if (best == null || preferMedianCandidate(candidate, best, loopRoad, loopLength)) {
                    best = candidate;
                }
            }
            if (best != null) {
                winners.put(entry.getKey(), best);
            }
        }
        for (MedianColumnCandidate candidate : winners.values()) {
            if (!candidate.enabled() || candidate.height() <= 0 || candidate.blockId() == null) {
                continue;
            }
            for (int dy = 1; dy <= candidate.height(); dy++) {
                solids.add(
                    candidate.point(),
                    candidate.surfaceY() + dy,
                    RoadSolidLayer.MEDIAN,
                    candidate.blockId());
            }
        }
    }

    private static int medianCenterPad(ResolvedCrossSection crossSection) {
        int fromMedian = Math.max(
            Math.abs(crossSection.medianMinLateral),
            Math.abs(crossSection.medianMaxLateral)) + 2;
        int fromWidth = Math.max(2, Math.max(1, crossSection.carriagewayWidth) / 2);
        return Math.max(fromMedian, fromWidth);
    }

    private static void maybeCollectMedianOffer(
            java.util.Map<ColumnKey, java.util.List<MedianColumnCandidate>> offers,
            java.util.Set<ColumnKey> liveColumns,
            boolean recordLive,
            Vec2d center,
            Vec2d lateral,
            int col,
            double unitsPerBlock,
            CrossSectionHost host,
            RoadCorridorPlan corridorPlan,
            int targetY,
            double sectionStation,
            int height,
            String blockId,
            boolean enabled,
            JunctionCorridorBuildContext junctionCorridor,
            boolean elevatedContinuous) {
        Vec2d point = center.add(lateral.multiply(col * unitsPerBlock));
        BlockPos column = host.canvasToBlockPos(point);
        ColumnKey key = new ColumnKey(column.getX(), column.getZ());
        if (!enabled && liveColumns.contains(key)) {
            // Same sample already claimed this world column as a live median — skip self-tombstone.
            return;
        }
        if (junctionCorridor != null
                && junctionCorridor.hasColumnMask()
                && junctionCorridor.worldFootprint().paveColumns().contains(key)
                && !isElevatedDeckColumn(corridorPlan, key, elevatedContinuous)) {
            return;
        }
        int surfaceY = resolveMedianSurfaceY(corridorPlan, key, targetY);
        if (enabled && surfaceY == Integer.MIN_VALUE) {
            return;
        }
        if (surfaceY == Integer.MIN_VALUE) {
            surfaceY = targetY;
        }
        offers.computeIfAbsent(key, ignored -> new java.util.ArrayList<>()).add(
            new MedianColumnCandidate(point, surfaceY, height, blockId, sectionStation, enabled));
        if (recordLive && enabled) {
            liveColumns.add(key);
        }
    }

    /**
     * GMD01: stable section-station arbitration. LINEAR: later design station wins.
     * LOOP seam: when stations wrap across half the road length, prefer LOOP_ZERO (lower).
     * Equal station: disable clears enable.
     */
    static boolean preferMedianCandidate(
            MedianColumnCandidate next,
            MedianColumnCandidate existing,
            boolean loopRoad,
            double loopLength) {
        if (existing == null) {
            return true;
        }
        if (Math.abs(next.sectionStation() - existing.sectionStation()) <= 1e-9) {
            if (next.enabled() != existing.enabled()) {
                return !next.enabled();
            }
            return false;
        }
        if (loopRoad && Double.isFinite(loopLength) && loopLength > 1e-6) {
            double delta = Math.abs(next.sectionStation() - existing.sectionStation());
            if (delta > loopLength * 0.5 - 1e-9) {
                return next.sectionStation() < existing.sectionStation();
            }
        }
        return next.sectionStation() > existing.sectionStation();
    }

    /** Package test helper — LINEAR default. */
    static boolean preferMedianCandidate(MedianColumnCandidate next, MedianColumnCandidate existing) {
        return preferMedianCandidate(next, existing, false, Double.NaN);
    }

    record MedianColumnCandidate(
            Vec2d point,
            int surfaceY,
            int height,
            String blockId,
            double sectionStation,
            boolean enabled) {
    }

    /**
     * Elevated continuous edges keep median on elevated hard-deck columns even when the lower
     * plaza footprint overlaps the same XZ. Matches underlay policy: elevated edges may be OPEN
     * or BRIDGE, not BRIDGE-only.
     */
    private static boolean isElevatedDeckColumn(
            RoadCorridorPlan corridorPlan,
            ColumnKey key,
            boolean elevatedContinuous) {
        if (!elevatedContinuous || corridorPlan == null) {
            return false;
        }
        SurfaceCell surface = corridorPlan.surfaceMask() != null
            ? corridorPlan.surfaceMask().get(key)
            : null;
        if (surface == null || surface.layer() != RoadSolidLayer.ROAD) {
            return false;
        }
        ClearanceCell clearance = corridorPlan.clearanceCell(key);
        if (clearance == null) {
            return true;
        }
        RoadCorridorConstructionMode mode = clearance.mode();
        return mode == RoadCorridorConstructionMode.BRIDGE
            || mode == RoadCorridorConstructionMode.OPEN;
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
