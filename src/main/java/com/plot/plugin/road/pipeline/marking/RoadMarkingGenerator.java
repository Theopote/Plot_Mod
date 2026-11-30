package com.plot.plugin.road.pipeline.marking;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Lane dividers and centerline markings（含铁路中心轨 + 轨枕）。
 */
public final class RoadMarkingGenerator {
    /** 轨枕材质：压在道床表面、铁轨之下。 */
    public static final String RAIL_SLEEPER_MATERIAL = "minecraft:oak_planks";
    /** 每隔多少世界方块桩号铺一根轨枕。 */
    public static final int RAIL_SLEEPER_EVERY_BLOCKS = 2;
    /** @deprecated use {@link #RAIL_SLEEPER_EVERY_BLOCKS}; kept for call-site compatibility. */
    @Deprecated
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
            host::canvasToBlockPos,
            host != null ? host.coordinateTransformer() : null);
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
            ColumnResolver columnResolver,
            ICoordinateService coordinates) {
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        // MKD01: collect per world voxel, resolve nearest candidate in world space.
        Map<BlockPos, List<RoadMarkingDashResolver.Candidate>> candidates = new LinkedHashMap<>();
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
                // GMA04: same +lateral axis as median / centerMarkingLateralRange (no * -1 mirror).
                // Pass.offset is cursor+0.5 continuous; floor maps half-integers onto integer cell centers.
                Vec2d lateral = leftNormal.lengthSquared() > 1e-12
                    ? leftNormal.normalize()
                    : new Vec2d(0, 1);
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
                    int col = (int) Math.floor(pass.offset());
                    Vec2d point = center.add(lateral.multiply(col * unitsPerBlock));
                    BlockPos voxel = resolveVoxel(columnResolver, point, placeY);
                    String blockId = pass.center() ? centerBlockId : dividerBlockId;
                    candidates.computeIfAbsent(voxel, k -> new ArrayList<>()).add(
                        RoadMarkingDashResolver.candidate(
                            point, placeY, chainageBlocks, !pass.solid(), pass.center(), blockId, coordinates));
                }
            });

        for (Map.Entry<BlockPos, List<RoadMarkingDashResolver.Candidate>> entry : candidates.entrySet()) {
            Optional<RoadMarkingDashResolver.Decision> decision =
                RoadMarkingDashResolver.resolve(entry.getKey(), entry.getValue());
            if (decision.isEmpty() || decision.get().skipAsGap()) {
                continue;
            }
            RoadMarkingDashResolver.Candidate chosen = decision.get().chosen();
            solids.add(chosen.planPoint(), chosen.y(), RoadSolidLayer.MARKING, chosen.materialId());
        }
    }

    private static BlockPos resolveVoxel(ColumnResolver columnResolver, Vec2d point, int y) {
        if (columnResolver != null && point != null) {
            BlockPos xz = columnResolver.toColumn(point);
            if (xz != null) {
                return new BlockPos(xz.getX(), y, xz.getZ());
            }
        }
        int x = point != null ? (int) Math.round(point.x) : 0;
        int z = point != null ? (int) Math.round(point.y) : 0;
        return new BlockPos(x, y, z);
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
