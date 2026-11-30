package com.plot.plugin.road.pipeline.marking;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.RoadMarkingPasses;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.pipeline.CrossSectionBuildContext;
import com.plot.plugin.road.pipeline.RoadGenerationPipelineContext;
import com.plot.plugin.road.pipeline.RoadPathStationSampler;
import com.plot.plugin.road.pipeline.profile.BuildHeightProfile;
import com.plot.plugin.road.pipeline.profile.DesignElevationSource;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidModel;
import net.minecraft.util.math.BlockPos;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Lane dividers and centerline markings（含铁路中心轨 + 轨枕）。
 */
public final class RoadMarkingGenerator {
    /** 轨枕材质：压在道床表面、铁轨之下。 */
    public static final String RAIL_SLEEPER_MATERIAL = "minecraft:oak_planks";
    /** 每隔多少世界方块桩号铺一根轨枕。 */
    public static final int RAIL_SLEEPER_EVERY_BLOCKS = 2;
    /** @deprecated use {@link #RAIL_SLEEPER_EVERY_BLOCKS}; kept for call-site compatibility. */
    public static final int RAIL_SLEEPER_EVERY_SAMPLES = RAIL_SLEEPER_EVERY_BLOCKS;
    /** 轨枕横向半宽（格）：中心 ± 该值，共 2n+1 格。 */
    public static final int RAIL_SLEEPER_HALF_WIDTH = 1;

    private RoadMarkingGenerator() {
    }

    public static void generate(RoadGenerationPipelineContext ctx, RoadGenerationPipelineContext.Host host) {
        CrossSectionBuildContext crossSections = ctx.request().crossSections();
        ResolvedCrossSection fallback = crossSections.fallback();
        if (!crossSections.isVariable()
            && !fallback.laneDividers
            && fallback.centerLineStyle == CenterLineStyle.NONE) {
            return;
        }

        generateLaneMarkings(
            ctx.solids(),
            ctx.segments(),
            ctx.heightInfos(),
            crossSections,
            ctx.unitsPerBlock(),
            ctx.request().designElevation(),
            ctx.buildProfile(),
            host::resolveBlockId,
            host::canvasToBlockPos);
    }

    private static void generateLaneMarkings(
            RoadSolidModel solids,
            List<com.plot.plugin.road.pipeline.geometry.PathSegment> segments,
            List<com.plot.plugin.road.pipeline.profile.SegmentHeightInfo> heightInfos,
            CrossSectionBuildContext crossSections,
            double unitsPerBlock,
            DesignElevationSource designElevation,
            BuildHeightProfile buildProfile,
            MaterialResolver materialResolver,
            ColumnResolver columnResolver) {
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        // First sample to touch a world column locks solid vs gap (MKA03).
        Set<String> columnDecisions = new HashSet<>();
        RoadPathStationSampler.forEach(
            segments,
            heightInfos,
            crossSections.samplingOriented().forward(),
            crossSections::chainageAtGeometryLocal,
            unitsPerBlock,
            designElevation,
            buildProfile,
            null,
            null,
            (center, leftNormal, targetY, chainage, segmentIndex) -> {
                // MK01: dashed / sleeper phase from canonical chainage in world blocks.
                double chainageBlocks = chainage / scale;
                ResolvedCrossSection crossSection = crossSections.resolve(chainage);
                if (!crossSection.laneDividers && crossSection.centerLineStyle == CenterLineStyle.NONE) {
                    return;
                }
                boolean rail = crossSection.centerLineStyle == CenterLineStyle.RAIL;
                String centerBlockId = materialResolver.resolve(
                    rail
                        ? resolveRailBlockId(crossSection.markingMaterial)
                        : crossSection.markingMaterial);
                String dividerBlockId = materialResolver.resolve(
                    ResolvedCrossSection.DEFAULT_MARKING_MATERIAL);
                Vec2d lateral = leftNormal.multiply(-1);
                int chainageBlock = (int) Math.floor(chainageBlocks);
                if (rail && Math.floorMod(chainageBlock, RAIL_SLEEPER_EVERY_BLOCKS) == 0) {
                    String sleeperId = materialResolver.resolve(RAIL_SLEEPER_MATERIAL);
                    for (int lat = -RAIL_SLEEPER_HALF_WIDTH; lat <= RAIL_SLEEPER_HALF_WIDTH; lat++) {
                        Vec2d sleeperPoint = center.add(lateral.multiply(lat * unitsPerBlock));
                        solids.add(sleeperPoint, targetY, RoadSolidLayer.MARKING, sleeperId);
                    }
                }
                int placeY = rail ? targetY + 1 : targetY;
                for (RoadMarkingPasses.Pass pass : RoadMarkingPasses.fromCrossSection(crossSection)) {
                    boolean gap = !pass.solid() && RoadMarkingPasses.isDashedGapAtChainage(chainageBlocks);
                    Vec2d point = center.add(lateral.multiply(pass.offset() * unitsPerBlock));
                    String decisionKey = columnDecisionKey(columnResolver, point, pass.offset());
                    if (!columnDecisions.add(decisionKey)) {
                        continue;
                    }
                    if (gap) {
                        continue;
                    }
                    String blockId = pass.center() ? centerBlockId : dividerBlockId;
                    solids.add(point, placeY, RoadSolidLayer.MARKING, blockId);
                }
            });
    }

    private static String columnDecisionKey(ColumnResolver columnResolver, Vec2d point, double offset) {
        if (columnResolver != null && point != null) {
            BlockPos pos = columnResolver.toColumn(point);
            if (pos != null) {
                return pos.getX() + "," + pos.getZ() + "@" + offset;
            }
        }
        int x = (int) Math.floor(point.x);
        int z = (int) Math.floor(point.y);
        return x + "," + z + "@" + offset;
    }

    /** 铁轨方块：仅接受 *rail* 材质，其它（含主题标线色）回退为普通铁轨。 */
    public static String resolveRailBlockId(String markingMaterial) {
        if (markingMaterial != null) {
            String id = markingMaterial.trim();
            if (!id.isEmpty() && id.toLowerCase().contains("rail")) {
                return id;
            }
        }
        return "minecraft:rail";
    }

    @FunctionalInterface
    interface MaterialResolver {
        String resolve(String material);
    }

    @FunctionalInterface
    interface ColumnResolver {
        BlockPos toColumn(Vec2d planPoint);
    }
}
