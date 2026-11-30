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
import com.plot.plugin.road.pipeline.corridor.ColumnKey;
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
        // GM03: reuse shared path sampler (STEP/SMOOTH station semantics) instead of a private loop.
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
            List.of(),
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
        // GM01: place on outermost deck column centers (signed min/max laterals), not continuous
        // outer edges (±0.5). Math.round would otherwise push one side off the paved deck.
        int deckWidth = RoadCorridorWidth.bridgeDeckWidthBlocks(crossSection);
        int maxLat = com.plot.plugin.road.RoadDimensionUtils.maxLateralOffset(deckWidth);
        int minLat = com.plot.plugin.road.RoadDimensionUtils.minLateralOffset(deckWidth);
        if (maxLat < minLat) {
            return;
        }
        Vec2d positive = center.add(normal.multiply(maxLat * scale));
        Vec2d negative = center.add(normal.multiply(minLat * scale));
        int positiveY = resolveGuardrailDeckY(host, corridorPlan, positive, designDeckY);
        int negativeY = resolveGuardrailDeckY(host, corridorPlan, negative, designDeckY);
        if (positiveY != Integer.MIN_VALUE) {
            stackGuardrail(solids, positive, positiveY, heightBlocks, blockId);
        }
        if (negativeY != Integer.MIN_VALUE) {
            stackGuardrail(solids, negative, negativeY, heightBlocks, blockId);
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

    /**
     * When corridor surface evidence exists, require an outermost hard-deck column and use its Y.
     * Without a plan (unit harness), fall back to design elevation.
     */
    private static int resolveGuardrailDeckY(
            Host host,
            RoadCorridorPlan corridorPlan,
            Vec2d planPoint,
            int fallbackY) {
        if (corridorPlan == null || corridorPlan.surfaceMask() == null) {
            return fallbackY;
        }
        BlockPos column = host.canvasToBlockPos(planPoint);
        ColumnKey key = new ColumnKey(column.getX(), column.getZ());
        SurfaceCell cell = corridorPlan.surfaceMask().get(key);
        if (cell == null || !isHardDeckLayer(cell.layer())) {
            return Integer.MIN_VALUE;
        }
        return cell.surfaceY();
    }

    private static boolean isHardDeckLayer(RoadSolidLayer layer) {
        return layer == RoadSolidLayer.ROAD
            || layer == RoadSolidLayer.SHOULDER
            || layer == RoadSolidLayer.SIDEWALK
            || layer == RoadSolidLayer.BIKE_LANE;
    }
}
