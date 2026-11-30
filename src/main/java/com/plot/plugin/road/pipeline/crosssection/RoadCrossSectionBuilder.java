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
            int underlayY = surfaceY - 1;
            // GMC01: use independent grade-sep elevated pavement (zone.floorY), matching
            // RoadSurfacePlacementPass clear-to = floorY - SUPPORT_DEPTH - 1. Do not short-circuit
            // on underlayY >= surfaceY - 1 (always true when SUPPORT_DEPTH == 1).
            if (intrudesUnderpassBelowDeckSupport(gradeSeparation, planPoint, surfaceY, underlayY)) {
                continue;
            }
            if (!shouldPlaceDeckUnderlay(surfaceY, terrain.sampleSurfaceY(planPoint))) {
                continue;
            }
            solids.add(planPoint, underlayY, RoadSolidLayer.BRIDGE, bridgeStructureBlockId);
        }
    }

    /**
     * Blocks underlays that would sit in reserved underpass clearance.
     * Allows the necessary support band directly under the elevated deck authority Y.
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
        for (GradeSeparationBuildContext.ProtectedUnderpassZone zone : gradeSeparation.protectedZones()) {
            if (!com.plot.plugin.road.RoadGeometryUtils.pointInPolygon(planPoint, zone.polygon())) {
                continue;
            }
            // floorY = elevated pavement authority (see GradeSeparationBuildContextFactory).
            int elevatedAuthorityY = zone.floorY();
            int supportBottom = elevatedAuthorityY - supportDepth;
            int clearanceTop = supportBottom - 1;
            boolean belongsToElevatedDeck = Math.abs(surfaceY - elevatedAuthorityY) <= 1;
            if (belongsToElevatedDeck
                    && underlayY >= supportBottom
                    && underlayY < elevatedAuthorityY) {
                return false;
            }
            if (underlayY <= clearanceTop) {
                return true;
            }
            if (!belongsToElevatedDeck && underlayY < elevatedAuthorityY) {
                return true;
            }
        }
        return false;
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
        // GMC02/GMC03: one winner per world column by stable section station (not geometryLocal).
        java.util.Map<ColumnKey, MedianColumnCandidate> winners = new java.util.LinkedHashMap<>();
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
                // STEP/LOOP seam ownership follows CrossSectionBuildContext event sides.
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
                if (!enabled) {
                    // GMC03: section owns nearby prior median columns — tombstone without needing
                    // a live center-marking range (centerline may close with the median).
                    tombstoneMedianNearCenter(
                        winners, center, lateral, crossSection, sectionStation, unitsPerBlock, host,
                        corridorPlan, targetY, junctionCorridor, elevatedContinuous);
                    return;
                }
                String blockId = host.resolveBlockId(crossSection.medianMaterial);
                int height = Math.max(1, crossSection.medianHeight);
                java.util.Set<ColumnKey> liveColumns = new java.util.HashSet<>();
                for (int col = crossSection.medianMinLateral; col <= crossSection.medianMaxLateral; col++) {
                    Vec2d point = center.add(lateral.multiply(col * unitsPerBlock));
                    BlockPos column = host.canvasToBlockPos(point);
                    ColumnKey key = new ColumnKey(column.getX(), column.getZ());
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
                    MedianColumnCandidate next = new MedianColumnCandidate(
                        point, surfaceY, height, blockId, sectionStation, true);
                    MedianColumnCandidate existing = winners.get(key);
                    if (existing == null || preferMedianCandidate(next, existing)) {
                        winners.put(key, next);
                    }
                    liveColumns.add(key);
                }
                // GMC03: owning section clears nearby prior median columns it no longer occupies
                // (width shrink / center shift), without relying on center-marking tombstones alone.
                clearStaleMedianNearCenter(
                    winners, liveColumns, center, lateral, sectionStation, crossSection, unitsPerBlock,
                    corridorPlan, junctionCorridor, elevatedContinuous, host);
            });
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

    /**
     * GMC02: higher design-direction section station wins; at equal station, disable clears enable.
     */
    static boolean preferMedianCandidate(MedianColumnCandidate next, MedianColumnCandidate existing) {
        if (existing == null) {
            return true;
        }
        if (Math.abs(next.sectionStation() - existing.sectionStation()) <= 1e-9) {
            if (next.enabled() != existing.enabled()) {
                return !next.enabled();
            }
            return false;
        }
        return next.sectionStation() > existing.sectionStation();
    }

    private static void tombstoneMedianNearCenter(
            java.util.Map<ColumnKey, MedianColumnCandidate> winners,
            Vec2d center,
            Vec2d lateral,
            ResolvedCrossSection crossSection,
            double sectionStation,
            double unitsPerBlock,
            CrossSectionHost host,
            RoadCorridorPlan corridorPlan,
            int targetY,
            JunctionCorridorBuildContext junctionCorridor,
            boolean elevatedContinuous) {
        // Prefer explicit center-marking cols when available; otherwise clear prior winners
        // in this cross-section slice only (not upstream stations along the road).
        int[] range = com.plot.plugin.road.model.section.CrossSectionGeometryRules.centerMarkingLateralRange(
            crossSection.laneWidths, crossSection.centerLineStyle, crossSection.laneDividers);
        if (range[1] >= range[0]) {
            for (int col = range[0]; col <= range[1]; col++) {
                Vec2d point = center.add(lateral.multiply(col * unitsPerBlock));
                BlockPos column = host.canvasToBlockPos(point);
                ColumnKey key = new ColumnKey(column.getX(), column.getZ());
                offerMedianTombstone(
                    winners, key, point, corridorPlan, targetY, sectionStation,
                    junctionCorridor, elevatedContinuous, host);
            }
        }
        for (var entry : java.util.List.copyOf(winners.entrySet())) {
            MedianColumnCandidate existing = entry.getValue();
            if (existing == null || !existing.enabled()) {
                continue;
            }
            if (existing.sectionStation() > sectionStation + 1e-9) {
                continue;
            }
            if (!sameMedianSlice(center, lateral, existing.point(), crossSection, unitsPerBlock)) {
                continue;
            }
            offerMedianTombstone(
                winners, entry.getKey(), existing.point(), corridorPlan, existing.surfaceY(), sectionStation,
                junctionCorridor, elevatedContinuous, host);
        }
    }

    private static void clearStaleMedianNearCenter(
            java.util.Map<ColumnKey, MedianColumnCandidate> winners,
            java.util.Set<ColumnKey> liveColumns,
            Vec2d center,
            Vec2d lateral,
            double sectionStation,
            ResolvedCrossSection crossSection,
            double unitsPerBlock,
            RoadCorridorPlan corridorPlan,
            JunctionCorridorBuildContext junctionCorridor,
            boolean elevatedContinuous,
            CrossSectionHost host) {
        for (var entry : java.util.List.copyOf(winners.entrySet())) {
            if (liveColumns.contains(entry.getKey())) {
                continue;
            }
            MedianColumnCandidate existing = entry.getValue();
            if (existing == null || !existing.enabled()) {
                continue;
            }
            if (existing.sectionStation() > sectionStation + 1e-9) {
                continue;
            }
            if (!sameMedianSlice(center, lateral, existing.point(), crossSection, unitsPerBlock)) {
                continue;
            }
            offerMedianTombstone(
                winners, entry.getKey(), existing.point(), corridorPlan, existing.surfaceY(), sectionStation,
                junctionCorridor, elevatedContinuous, host);
        }
    }

    /**
     * True when {@code point} sits in this sample's cross-section slice: small along-road distance,
     * within carriageway half-width laterally. Prevents upstream stations from clearing each other.
     */
    private static boolean sameMedianSlice(
            Vec2d center,
            Vec2d lateral,
            Vec2d point,
            ResolvedCrossSection crossSection,
            double unitsPerBlock) {
        double dx = point.x - center.x;
        double dz = point.y - center.y;
        Vec2d lat = lateral.lengthSquared() > 1e-12 ? lateral.normalize() : new Vec2d(0, 1);
        Vec2d along = new Vec2d(-lat.y, lat.x);
        double alongDist = Math.abs(dx * along.x + dz * along.y);
        if (alongDist > 0.75 * unitsPerBlock) {
            return false;
        }
        double latDist = Math.abs(dx * lat.x + dz * lat.y);
        double latLimit = (Math.max(1, crossSection.carriagewayWidth) * 0.5 + 1.0) * unitsPerBlock;
        return latDist <= latLimit;
    }

    private static void offerMedianTombstone(
            java.util.Map<ColumnKey, MedianColumnCandidate> winners,
            ColumnKey key,
            Vec2d point,
            RoadCorridorPlan corridorPlan,
            int surfaceY,
            double sectionStation,
            JunctionCorridorBuildContext junctionCorridor,
            boolean elevatedContinuous,
            CrossSectionHost host) {
        if (junctionCorridor != null
                && junctionCorridor.hasColumnMask()
                && junctionCorridor.worldFootprint().paveColumns().contains(key)
                && !isElevatedDeckColumn(corridorPlan, key, elevatedContinuous)) {
            return;
        }
        int resolvedY = resolveMedianSurfaceY(corridorPlan, key, surfaceY);
        if (resolvedY == Integer.MIN_VALUE) {
            resolvedY = surfaceY;
        }
        MedianColumnCandidate next = new MedianColumnCandidate(
            point, resolvedY, 0, null, sectionStation, false);
        MedianColumnCandidate existing = winners.get(key);
        if (existing == null || preferMedianCandidate(next, existing)) {
            winners.put(key, next);
        }
    }

    private record MedianColumnCandidate(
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
