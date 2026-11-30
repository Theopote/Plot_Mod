package com.plot.plugin.road.pipeline.crosssection;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.RoadConstructionType;
import com.plot.plugin.road.RoadParameterLimits;
import com.plot.plugin.road.geometry.RoadCorridorWidth;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.pipeline.CrossSectionBuildContext;
import com.plot.plugin.road.pipeline.RoadPathStationSampler;
import com.plot.plugin.road.pipeline.construction.RoadConstructionClassifier;
import com.plot.plugin.road.pipeline.construction.WaterCrossingConstructionResolver;
import com.plot.plugin.road.pipeline.corridor.ClearanceCell;
import com.plot.plugin.road.pipeline.corridor.ColumnKey;
import com.plot.plugin.road.pipeline.corridor.RoadCorridorConstructionMode;
import com.plot.plugin.road.pipeline.corridor.RoadCorridorPlan;
import com.plot.plugin.road.pipeline.corridor.SurfaceCell;
import com.plot.plugin.road.pipeline.geometry.PathSegment;
import com.plot.plugin.road.pipeline.profile.BuildHeightProfile;
import com.plot.plugin.road.pipeline.profile.DesignElevationSource;
import com.plot.plugin.road.pipeline.profile.SegmentHeightInfo;
import com.plot.plugin.road.pipeline.profile.environment.WaterCrossing;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidModel;
import net.minecraft.util.math.BlockPos;

import java.util.List;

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
        if (constructionTypes.stream().noneMatch(RoadConstructionType::isBridgeFamily)) {
            return;
        }
        String blockId = host.resolveBlockId(
            guardrailMaterial == null || guardrailMaterial.isBlank()
                ? DEFAULT_MATERIAL
                : guardrailMaterial);
        int height = RoadParameterLimits.clampBridgeGuardrailHeightBlocks(guardrailHeightBlocks);
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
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
            null,
            false,
            crossSections.mandatoryGeometryLocals(),
            (center, leftNormal, designY, chainage, segmentIndex, geometryLocal) -> {
                if (!RoadConstructionClassifier.constructionTypeAt(
                        constructionTypes, segmentIndex).isBridgeFamily()) {
                    return;
                }
                double worldStation = geometryLocal / scale;
                if (!WaterCrossingConstructionResolver.isBridgeDeckStation(
                        profileWaterCrossings, worldStation)) {
                    return;
                }
                ResolvedCrossSection crossSection = crossSections.resolve(chainage);
                placeGuardrails(
                    host,
                    solids,
                    center,
                    leftNormal,
                    designY,
                    crossSection,
                    blockId,
                    scale,
                    height,
                    corridorPlan);
            });
    }

    private static void placeGuardrails(
            Host host,
            RoadSolidModel solids,
            Vec2d center,
            Vec2d leftNormal,
            int designDeckY,
            ResolvedCrossSection crossSection,
            String blockId,
            double scale,
            int heightBlocks,
            RoadCorridorPlan corridorPlan) {
        Vec2d normal = leftNormal.lengthSquared() > 1e-12
            ? leftNormal.normalize()
            : new Vec2d(0, 1);
        int deckWidth = RoadCorridorWidth.bridgeDeckWidthBlocks(crossSection);
        int maxLat = com.plot.plugin.road.RoadDimensionUtils.maxLateralOffset(deckWidth);
        int minLat = com.plot.plugin.road.RoadDimensionUtils.minLateralOffset(deckWidth);
        if (maxLat < minLat) {
            return;
        }
        int searchPad = 2;
        // GMA02: walk each side's local normal from the centerline and stop on the last hard
        // bridge-deck column. Path sampling remains the candidate source; the mask supplies edge.
        placeRayEdgeGuardrail(
            host, solids, center, normal, maxLat, maxLat + searchPad,
            designDeckY, heightBlocks, blockId, scale, corridorPlan);
        placeRayEdgeGuardrail(
            host, solids, center, normal.multiply(-1), Math.abs(minLat), Math.abs(minLat) + searchPad,
            designDeckY, heightBlocks, blockId, scale, corridorPlan);
    }

    private static void placeRayEdgeGuardrail(
            Host host,
            RoadSolidModel solids,
            Vec2d center,
            Vec2d outwardNormal,
            int fallbackOuterSteps,
            int searchSteps,
            int designDeckY,
            int heightBlocks,
            String blockId,
            double scale,
            RoadCorridorPlan corridorPlan) {
        Vec2d outward = outwardNormal.lengthSquared() > 1e-12
            ? outwardNormal.normalize()
            : new Vec2d(0, 1);
        if (corridorPlan == null || corridorPlan.surfaceMask() == null) {
            // Unit harness without corridor evidence: fall back to signed outer laterals.
            Vec2d fallback = center.add(outward.multiply(Math.max(0, fallbackOuterSteps) * scale));
            stackGuardrail(solids, fallback, designDeckY, heightBlocks, blockId);
            return;
        }
        Vec2d lastEdge = null;
        int lastY = Integer.MIN_VALUE;
        DeckRayOutcome leave = DeckRayOutcome.STILL_ON_DECK;
        for (int step = 0; step <= searchSteps; step++) {
            Vec2d point = center.add(outward.multiply(step * scale));
            BlockPos column = host.canvasToBlockPos(point);
            ColumnKey key = new ColumnKey(column.getX(), column.getZ());
            SurfaceCell cell = corridorPlan.surfaceMask().get(key);
            ClearanceCell clearance = corridorPlan.clearanceCell(key);
            DeckColumnKind kind = classifyDeckColumn(cell, clearance, designDeckY);
            if (kind == DeckColumnKind.VALID_DECK) {
                lastEdge = point;
                lastY = cell.surfaceY();
                continue;
            }
            if (lastEdge != null) {
                // GMC04: only empty outside counts as a true side edge; foreign modes skip.
                leave = kind == DeckColumnKind.EMPTY_OUTSIDE
                    ? DeckRayOutcome.LEFT_EMPTY
                    : DeckRayOutcome.HIT_FOREIGN;
                break;
            }
            // Do not leap across empty/foreign pavement before the first hit on this ray.
            if (step > 0) {
                leave = DeckRayOutcome.HIT_FOREIGN;
                break;
            }
        }
        if (leave != DeckRayOutcome.LEFT_EMPTY || lastEdge == null || lastY == Integer.MIN_VALUE) {
            return;
        }
        stackGuardrail(solids, lastEdge, lastY, heightBlocks, blockId);
    }

    /** Ray leave outcome after leaving the last confirmed deck column. */
    private enum DeckRayOutcome {
        STILL_ON_DECK,
        LEFT_EMPTY,
        HIT_FOREIGN
    }

    private enum DeckColumnKind {
        VALID_DECK,
        EMPTY_OUTSIDE,
        FOREIGN
    }

    /**
     * GMC04: hard BRIDGE pavement near design deck Y is valid; bare empty is a true leave;
     * OPEN / wrong-Y hard pavement / other modes are foreign (do not treat as deck edge).
     */
    private static DeckColumnKind classifyDeckColumn(
            SurfaceCell cell,
            ClearanceCell clearance,
            int designDeckY) {
        if (cell == null || !isHardDeckLayer(cell.layer())) {
            return DeckColumnKind.EMPTY_OUTSIDE;
        }
        if (clearance != null && clearance.mode() != RoadCorridorConstructionMode.BRIDGE) {
            return DeckColumnKind.FOREIGN;
        }
        if (Math.abs(cell.surfaceY() - designDeckY) > 1) {
            return DeckColumnKind.FOREIGN;
        }
        return DeckColumnKind.VALID_DECK;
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
