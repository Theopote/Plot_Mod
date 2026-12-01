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
        Map<BlockPos, List<RoadMarkingDashResolver.Candidate>> candidates = new LinkedHashMap<>();
        // RLA01/RLA06: collect valid rail world cells first; sleepers derived afterward.
        Map<BlockPos, RailCell> railCells = new LinkedHashMap<>();
        final BlockPos[] prevRailVoxel = {null};
        final boolean[] prevRailValid = {false};
        final String[] prevRailMaterial = {null};

        List<Double> mandatoryLocals = crossSections.mandatoryGeometryLocals();

        RoadPathStationSampler.forEachLocated(
            segments,
            heightInfos,
            crossSections.samplingOriented().forward(),
            crossSections::chainageAtGeometryLocal,
            unitsPerBlock,
            designElevation,
            buildProfile,
            null,
            null,
            false,
            mandatoryLocals != null ? mandatoryLocals : List.of(),
            (center, leftNormal, targetY, chainage, segmentIndex, geometryLocal) -> {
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
                Vec2d lateral = leftNormal.lengthSquared() > 1e-12
                    ? leftNormal.normalize()
                    : new Vec2d(0, 1);

                int railCol = 0;
                for (RoadMarkingPasses.Pass pass : RoadMarkingPasses.fromCrossSection(crossSection)) {
                    if (pass.center()) {
                        railCol = (int) Math.floor(pass.offset());
                        break;
                    }
                }

                if (!rail) {
                    for (RoadMarkingPasses.Pass pass : RoadMarkingPasses.fromCrossSection(crossSection)) {
                        int col = (int) Math.floor(pass.offset());
                        Vec2d point = center.add(lateral.multiply(col * unitsPerBlock));
                        BlockPos voxel = resolveVoxel(columnResolver, point, targetY);
                        String blockId = pass.center() ? centerBlockId : dividerBlockId;
                        candidates.computeIfAbsent(voxel, k -> new ArrayList<>()).add(
                            RoadMarkingDashResolver.candidate(
                                point, targetY, chainageBlocks, !pass.solid(), pass.center(),
                                blockId, coordinates));
                    }
                    return;
                }

                Vec2d railPoint = center.add(lateral.multiply(railCol * unitsPerBlock));
                Integer bedY = resolveRailBedY(railPoint, targetY, corridorPlan, columnResolver);
                if (bedY == null) {
                    prevRailValid[0] = false;
                    return;
                }
                int placeY = bedY + 1;
                BlockPos railVoxel = resolveVoxel(columnResolver, railPoint, placeY);
                putRailCell(railCells, railVoxel, railPoint, placeY, chainageBlocks, centerBlockId, coordinates);

                if (prevRailValid[0] && prevRailVoxel[0] != null) {
                    BlockPos prev = prevRailVoxel[0];
                    List<BlockPos> bridge = RoadRailWorldPath.orthogonalColumns(prev, railVoxel);
                    for (int i = 1; i < bridge.size() - 1; i++) {
                        BlockPos col = bridge.get(i);
                        int midY = resolveBridgeRailY(
                            col.getX(), col.getZ(), prev.getY(), placeY, i, bridge.size(),
                            targetY, corridorPlan);
                        if (midY == Integer.MIN_VALUE) {
                            continue;
                        }
                        BlockPos voxel = new BlockPos(col.getX(), midY, col.getZ());
                        // RLA01: canvas representative must re-rasterize to this world column.
                        Vec2d midPlan = RoadRailWorldPath.canvasForWorldColumn(
                            col.getX(),
                            col.getZ(),
                            coordinates,
                            point -> columnResolver != null ? columnResolver.toColumn(point) : null);
                        String material = prevRailMaterial[0] != null ? prevRailMaterial[0] : centerBlockId;
                        putRailCell(railCells, voxel, midPlan, midY, chainageBlocks, material, coordinates);
                    }
                }
                prevRailVoxel[0] = railVoxel;
                prevRailValid[0] = true;
                prevRailMaterial[0] = centerBlockId;
            });

        // Ordinary (non-rail) marking candidates.
        for (Map.Entry<BlockPos, List<RoadMarkingDashResolver.Candidate>> entry : candidates.entrySet()) {
            Optional<RoadMarkingDashResolver.Decision> decision =
                RoadMarkingDashResolver.resolve(entry.getKey(), entry.getValue());
            if (decision.isEmpty() || decision.get().skipAsGap()) {
                continue;
            }
            RoadMarkingDashResolver.Candidate chosen = decision.get().chosen();
            Vec2d plan = authoritativePlanPoint(
                entry.getKey(), chosen.planPoint(), columnResolver, coordinates);
            solids.add(plan, entry.getKey().getY(), RoadSolidLayer.MARKING, chosen.materialId());
        }

        // RLA06: place rails, then sleepers only under valid rail cells.
        String sleeperId = materialResolver.resolve(RAIL_SLEEPER_MATERIAL);
        for (RailCell cell : railCells.values()) {
            Vec2d plan = authoritativePlanPoint(
                cell.voxel(), cell.planPoint(), columnResolver, coordinates);
            solids.add(plan, cell.voxel().getY(), RoadSolidLayer.MARKING, cell.materialId());
        }
        placeSleepersForRails(
            solids, railCells, sleeperId, unitsPerBlock, corridorPlan, columnResolver, coordinates);
    }

    private static void putRailCell(
            Map<BlockPos, RailCell> railCells,
            BlockPos voxel,
            Vec2d planPoint,
            int y,
            double chainageBlocks,
            String materialId,
            ICoordinateService coordinates) {
        BlockPos key = new BlockPos(voxel.getX(), y, voxel.getZ());
        RailCell existing = railCells.get(key);
        if (existing == null || chainageBlocks < existing.chainageBlocks()) {
            railCells.put(key, new RailCell(key, planPoint, chainageBlocks, materialId));
        }
    }

    private static void placeSleepersForRails(
            RoadSolidModel solids,
            Map<BlockPos, RailCell> railCells,
            String sleeperId,
            double unitsPerBlock,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver,
            ICoordinateService coordinates) {
        if (railCells.isEmpty()) {
            return;
        }
        // Group by world column; place sleeper band every RAIL_SLEEPER_EVERY_BLOCKS along sorted chainage.
        List<RailCell> ordered = new ArrayList<>(railCells.values());
        ordered.sort((a, b) -> Double.compare(a.chainageBlocks(), b.chainageBlocks()));
        int lastSleeperBlock = Integer.MIN_VALUE;
        for (RailCell cell : ordered) {
            int chainageBlock = (int) Math.floor(cell.chainageBlocks());
            if (Math.floorMod(chainageBlock, RAIL_SLEEPER_EVERY_BLOCKS) != 0) {
                continue;
            }
            if (chainageBlock == lastSleeperBlock) {
                continue;
            }
            lastSleeperBlock = chainageBlock;
            int bedY = cell.voxel().getY() - 1;
            // Estimate left normal from neighboring rail cells when possible; else axis-aligned.
            Vec2d lateral = estimateLateral(ordered, cell);
            for (int lat = -RAIL_SLEEPER_HALF_WIDTH; lat <= RAIL_SLEEPER_HALF_WIDTH; lat++) {
                int wx = cell.voxel().getX();
                int wz = cell.voxel().getZ();
                if (lat != 0) {
                    // Offset by world columns along approximate lateral (prefer N/S or E/W).
                    if (Math.abs(lateral.x) >= Math.abs(lateral.y)) {
                        wx += lat * (lateral.x >= 0 ? 1 : -1);
                    } else {
                        wz += lat * (lateral.y >= 0 ? 1 : -1);
                    }
                }
                Integer ownedBed = resolveRailBedYAtColumn(wx, wz, bedY, corridorPlan);
                if (corridorPlan != null && corridorPlan.surfaceMask() != null && ownedBed == null) {
                    continue;
                }
                int sleeperY = ownedBed != null ? ownedBed : bedY;
                Vec2d sleeperPlan = RoadRailWorldPath.canvasForWorldColumn(
                    wx, wz, coordinates,
                    point -> columnResolver != null ? columnResolver.toColumn(point) : null);
                solids.add(sleeperPlan, sleeperY, RoadSolidLayer.MARKING, sleeperId);
            }
        }
    }

    private static Vec2d estimateLateral(List<RailCell> ordered, RailCell cell) {
        int index = ordered.indexOf(cell);
        BlockPos a = index > 0 ? ordered.get(index - 1).voxel() : null;
        BlockPos b = index + 1 < ordered.size() ? ordered.get(index + 1).voxel() : null;
        int dx = 0;
        int dz = 0;
        if (a != null && b != null) {
            dx = b.getX() - a.getX();
            dz = b.getZ() - a.getZ();
        } else if (a != null) {
            dx = cell.voxel().getX() - a.getX();
            dz = cell.voxel().getZ() - a.getZ();
        } else if (b != null) {
            dx = b.getX() - cell.voxel().getX();
            dz = b.getZ() - cell.voxel().getZ();
        }
        // Perpendicular to tangent (dx,dz) → (-dz, dx)
        Vec2d lateral = new Vec2d(-dz, dx);
        if (lateral.lengthSquared() < 1e-12) {
            return new Vec2d(1, 0);
        }
        return lateral.normalize();
    }

    private static int resolveBridgeRailY(
            int wx,
            int wz,
            int prevY,
            int nextY,
            int index,
            int steps,
            int targetY,
            RoadCorridorPlan corridorPlan) {
        if (corridorPlan != null && corridorPlan.surfaceMask() != null) {
            SurfaceCell cell = corridorPlan.surfaceMask().get(new ColumnKey(wx, wz));
            if (cell == null || Math.abs(cell.surfaceY() - targetY) > 1) {
                return Integer.MIN_VALUE;
            }
            return cell.surfaceY() + 1;
        }
        return index * 2 < steps ? prevY : nextY;
    }

    private static Integer resolveRailBedYAtColumn(
            int wx, int wz, int expectedBedY, RoadCorridorPlan corridorPlan) {
        if (corridorPlan == null || corridorPlan.surfaceMask() == null) {
            return expectedBedY;
        }
        SurfaceCell cell = corridorPlan.surfaceMask().get(new ColumnKey(wx, wz));
        if (cell == null) {
            return null;
        }
        if (Math.abs(cell.surfaceY() - expectedBedY) > 1) {
            return null;
        }
        return cell.surfaceY();
    }

    /**
     * RLA01: ensure the plan point used for solids.round-trips to the candidate world column.
     */
    static Vec2d authoritativePlanPoint(
            BlockPos worldVoxel,
            Vec2d candidatePlan,
            ColumnResolver columnResolver,
            ICoordinateService coordinates) {
        if (worldVoxel == null) {
            return candidatePlan;
        }
        if (candidatePlan != null && columnResolver != null) {
            BlockPos landed = columnResolver.toColumn(candidatePlan);
            if (landed != null
                    && landed.getX() == worldVoxel.getX()
                    && landed.getZ() == worldVoxel.getZ()) {
                return candidatePlan;
            }
        } else if (candidatePlan != null && columnResolver == null) {
            int x = (int) Math.round(candidatePlan.x);
            int z = (int) Math.round(candidatePlan.y);
            if (x == worldVoxel.getX() && z == worldVoxel.getZ()) {
                return candidatePlan;
            }
        }
        return RoadRailWorldPath.canvasForWorldColumn(
            worldVoxel.getX(),
            worldVoxel.getZ(),
            coordinates,
            point -> columnResolver != null ? columnResolver.toColumn(point) : null);
    }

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

    private record RailCell(
            BlockPos voxel,
            Vec2d planPoint,
            double chainageBlocks,
            String materialId) {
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
