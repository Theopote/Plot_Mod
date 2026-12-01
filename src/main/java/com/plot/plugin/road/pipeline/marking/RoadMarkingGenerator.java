package com.plot.plugin.road.pipeline.marking;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.plugin.road.RoadMarkingPasses;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.pipeline.CrossSectionBuildContext;
import com.plot.plugin.road.pipeline.RoadGenerationPipelineContext;
import com.plot.plugin.road.pipeline.RoadPathStationSampler;
import com.plot.plugin.road.pipeline.corridor.ColumnKey;
import com.plot.plugin.road.pipeline.corridor.RoadCorridorPlan;
import com.plot.plugin.road.pipeline.corridor.SurfaceCell;
import com.plot.plugin.road.pipeline.profile.BuildHeightProfile;
import com.plot.plugin.road.pipeline.profile.DesignElevationSource;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidModel;
import com.plot.plugin.road.solid.RoadVoxelRasterizer;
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
            host != null ? host.coordinateTransformer() : null,
            ctx.corridorPlan());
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
            ICoordinateService coordinates,
            RoadCorridorPlan corridorPlan) {
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        // MKD01: collect per world voxel, resolve nearest candidate in world space.
        Map<BlockPos, List<RoadMarkingDashResolver.Candidate>> candidates = new LinkedHashMap<>();
        // RL01: previous rail sample for orthogonal bridging in world columns.
        final BlockPos[] prevRailVoxel = {null};
        final boolean[] prevRailValid = {false};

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
                    prevRailValid[0] = false;
                    return;
                }
                boolean rail = crossSection.centerLineStyle == CenterLineStyle.RAIL;
                if (!rail) {
                    prevRailValid[0] = false;
                }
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

                int railCol = 0;
                for (RoadMarkingPasses.Pass pass : RoadMarkingPasses.fromCrossSection(crossSection)) {
                    if (pass.center()) {
                        railCol = (int) Math.floor(pass.offset());
                        break;
                    }
                }

                // RL04: sleeper band centers on the actual rail column, not geometric 0 alone.
                if (rail && Math.floorMod(chainageBlock, RAIL_SLEEPER_EVERY_BLOCKS) == 0) {
                    String sleeperId = materialResolver.resolve(RAIL_SLEEPER_MATERIAL);
                    for (int lat = -RAIL_SLEEPER_HALF_WIDTH; lat <= RAIL_SLEEPER_HALF_WIDTH; lat++) {
                        Vec2d sleeperPoint = center.add(
                            lateral.multiply((railCol + lat) * unitsPerBlock));
                        Integer sleeperY = resolveRailBedY(
                            sleeperPoint, targetY, corridorPlan, columnResolver);
                        if (sleeperY == null) {
                            continue;
                        }
                        solids.add(sleeperPoint, sleeperY, RoadSolidLayer.MARKING, sleeperId);
                    }
                }

                int placeY = targetY;
                if (rail) {
                    Integer bedY = resolveRailBedY(center.add(lateral.multiply(railCol * unitsPerBlock)),
                        targetY, corridorPlan, columnResolver);
                    if (bedY == null) {
                        prevRailValid[0] = false;
                        return;
                    }
                    placeY = bedY + 1;
                }

                for (RoadMarkingPasses.Pass pass : RoadMarkingPasses.fromCrossSection(crossSection)) {
                    int col = (int) Math.floor(pass.offset());
                    Vec2d point = center.add(lateral.multiply(col * unitsPerBlock));
                    int y = rail && pass.center() ? placeY : (rail ? placeY : targetY);
                    if (rail && !pass.center()) {
                        // Dividers unused in RAIL mode; still keep legacy path if present.
                        y = targetY;
                    }
                    BlockPos voxel = resolveVoxel(columnResolver, point, y);
                    String blockId = pass.center() ? centerBlockId : dividerBlockId;
                    candidates.computeIfAbsent(voxel, k -> new ArrayList<>()).add(
                        RoadMarkingDashResolver.candidate(
                            point, y, chainageBlocks, !pass.solid(), pass.center(), blockId, coordinates));
                }

                if (rail) {
                    Vec2d railPoint = center.add(lateral.multiply(railCol * unitsPerBlock));
                    BlockPos railVoxel = resolveVoxel(columnResolver, railPoint, placeY);
                    // RL01: fill orthogonal world-column steps between consecutive rail samples.
                    if (prevRailValid[0] && prevRailVoxel[0] != null) {
                        BlockPos prev = prevRailVoxel[0];
                        List<Vec2d> bridge = RoadVoxelRasterizer.sampleConnectedPlanPoints(
                            new Vec2d(prev.getX(), prev.getZ()),
                            new Vec2d(railVoxel.getX(), railVoxel.getZ()));
                        int steps = bridge.size();
                        for (int i = 1; i < steps - 1; i++) {
                            Vec2d midCol = bridge.get(i);
                            int wx = (int) Math.round(midCol.x);
                            int wz = (int) Math.round(midCol.y);
                            int midY = i * 2 < steps ? prev.getY() : placeY;
                            if (corridorPlan != null && corridorPlan.surfaceMask() != null) {
                                SurfaceCell cell = corridorPlan.surfaceMask()
                                    .get(new ColumnKey(wx, wz));
                                if (cell == null || Math.abs(cell.surfaceY() - targetY) > 1) {
                                    continue;
                                }
                                midY = cell.surfaceY() + 1;
                            }
                            BlockPos voxel = new BlockPos(wx, midY, wz);
                            Vec2d midPlan = columnResolver != null
                                ? railPoint // approximate; dash resolver mainly needs uniqueness by BlockPos
                                : new Vec2d(wx, wz);
                            candidates.computeIfAbsent(voxel, k -> new ArrayList<>()).add(
                                RoadMarkingDashResolver.candidate(
                                    midPlan, midY, chainageBlocks, false, true, centerBlockId, coordinates));
                        }
                    }
                    prevRailVoxel[0] = railVoxel;
                    prevRailValid[0] = true;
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

    /**
     * RL05: prefer corridor surface mask Y as rail bed; skip when pavement ownership is absent.
     * Without a corridor plan (unit harness), fall back to design {@code targetY}.
     */
    private static Integer resolveRailBedY(
            Vec2d planPoint,
            int targetY,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver) {
        if (corridorPlan == null || columnResolver == null || corridorPlan.surfaceMask() == null) {
            return targetY;
        }
        BlockPos column = columnResolver.toColumn(planPoint);
        if (column == null) {
            return null;
        }
        SurfaceCell cell = corridorPlan.surfaceMask().get(new ColumnKey(column.getX(), column.getZ()));
        if (cell == null) {
            return null;
        }
        if (Math.abs(cell.surfaceY() - targetY) > 1) {
            return null;
        }
        return cell.surfaceY();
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

    /** 铁轨方块：复用 {@link RoadRailShapeResolver#isRailBlockId}，拒绝仅名称包含 rail 的非铁轨。 */
    public static String resolveRailBlockId(String markingMaterial) {
        if (markingMaterial != null) {
            String id = markingMaterial.trim();
            if (!id.isEmpty() && RoadRailShapeResolver.isRailBlockId(id)) {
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
