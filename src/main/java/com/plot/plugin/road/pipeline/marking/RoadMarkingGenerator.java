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

        if (host != null) {
            generateLaneMarkings(
                ctx.solids(),
                ctx.segments(),
                ctx.heightInfos(),
                crossSections,
                ctx.unitsPerBlock(),
                ctx.request().designElevation(),
                ctx.buildProfile(),
                host != null ? host::snapEndpointElevation : null,
                host::resolveBlockId,
                host::canvasToBlockPos,
                host != null ? host.coordinateTransformer() : null,
                ctx.corridorPlan(),
                ctx.result());
        }
    }

    private static void generateLaneMarkings(
            RoadSolidModel solids,
            List<com.plot.plugin.road.pipeline.geometry.PathSegment> segments,
            List<com.plot.plugin.road.pipeline.profile.SegmentHeightInfo> heightInfos,
            CrossSectionBuildContext crossSections,
            double unitsPerBlock,
            DesignElevationSource designElevation,
            BuildHeightProfile buildProfile,
            RoadPathStationSampler.ElevationSnapper elevationSnapper,
            MaterialResolver materialResolver,
            ColumnResolver columnResolver,
            ICoordinateService coordinates,
            RoadCorridorPlan corridorPlan,
            com.plot.plugin.road.solid.RoadGenerationResult result) {
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        Map<BlockPos, List<RoadMarkingDashResolver.Candidate>> candidates = new LinkedHashMap<>();
        // 每条虚线道独立按自身体素步进（切比雪夫格距）累计相位，避免 45° 斜线（√2 跳空隙）和弯道内外侧弧长拉伸/压缩导致虚线不均匀。
        Map<PassDashKey, PassDashState> passDashStates = new LinkedHashMap<>();
        // Construction trajectory (visit order) + unique cells for placement.
        List<RailCell> trajectory = new ArrayList<>();
        Map<BlockPos, RailCell> railCells = new LinkedHashMap<>();
        // RLC02: design-expected runs split on user closing RAIL — independent of construction success.
        List<List<BlockPos>> expectedRuns = new ArrayList<>();
        List<BlockPos> currentExpected = new ArrayList<>();
        final BlockPos[] prevRailVoxel = {null};
        final BlockPos[] prevDesignVoxel = {null};
        final boolean[] prevRailValid = {false};
        final String[] prevRailMaterial = {null};
        var snapshot = coordinates != null ? coordinates.captureProjection() : null;
        String sleeperId = materialResolver.resolve(RAIL_SLEEPER_MATERIAL);
        PathProjectionIndex projectionIndex = PathProjectionIndex.build(segments);

        List<Double> mandatoryLocals = crossSections.mandatoryGeometryLocals();

        RoadPathStationSampler.forEachLocated(
            segments,
            heightInfos,
            crossSections.samplingOriented().forward(),
            crossSections::sectionStationAtGeometryLocal,
            unitsPerBlock,
            designElevation,
            buildProfile,
            elevationSnapper,
            null,
            false,
            mandatoryLocals != null ? mandatoryLocals : List.of(),
            (center, leftNormal, targetY, chainage, segmentIndex, geometryLocal) -> {
                double chainageBlocks = chainage / scale;
                ResolvedCrossSection crossSection = crossSections.resolve(chainage);
                if (!crossSection.laneDividers && crossSection.centerLineStyle == CenterLineStyle.NONE) {
                    closeExpectedRun(expectedRuns, currentExpected);
                    flushSleeperSegment(
                        solids, trajectory, sleeperId, corridorPlan, columnResolver, coordinates, snapshot,
                        projectionIndex, crossSections, scale);
                    prevRailValid[0] = false;
                    prevDesignVoxel[0] = null;
                    return;
                }
                boolean rail = crossSection.centerLineStyle == CenterLineStyle.RAIL;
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
                    // RLC02: user closed RAIL — end design expected run; do not treat as construction gap.
                    closeExpectedRun(expectedRuns, currentExpected);
                    flushSleeperSegment(
                        solids, trajectory, sleeperId, corridorPlan, columnResolver, coordinates, snapshot,
                        projectionIndex, crossSections, scale);
                    prevRailValid[0] = false;
                    prevDesignVoxel[0] = null;
                    for (RoadMarkingPasses.Pass pass : RoadMarkingPasses.fromCrossSection(crossSection)) {
                        int col = (int) Math.floor(pass.offset());
                        Vec2d point = center.add(lateral.multiply(col * unitsPerBlock));
                        if (overshootsSharpCornerMiter(point, segments, segmentIndex, unitsPerBlock)) {
                            continue;
                        }
                        Integer actualY = resolveRailBedY(point, targetY, corridorPlan, columnResolver);
                        if (actualY == null) {
                            continue;
                        }
                        BlockPos voxel = resolveVoxel(columnResolver, point, actualY);
                        if (corridorPlan != null && columnResolver != null) {
                            SurfaceCell pavement = corridorPlan.surfaceMask().get(new ColumnKey(voxel.getX(), voxel.getZ()));
                            if (pavement == null || pavement.layer() != RoadSolidLayer.ROAD) {
                                continue;
                            }
                        }
                        String blockId = pass.center() ? centerBlockId : dividerBlockId;
                        double effectiveChainageBlocks = chainageBlocks;
                        if (!pass.solid()) {
                            PassDashKey dashKey = new PassDashKey(pass.center(), col);
                            PassDashState state = passDashStates.get(dashKey);
                            if (state == null) {
                                state = new PassDashState(voxel, chainageBlocks);
                                passDashStates.put(dashKey, state);
                            } else {
                                state.advanceTo(voxel, chainageBlocks);
                            }
                            effectiveChainageBlocks = state.dashChainage;
                        }
                        candidates.computeIfAbsent(voxel, k -> new ArrayList<>()).add(
                            RoadMarkingDashResolver.candidate(
                                point, actualY, effectiveChainageBlocks, !pass.solid(), pass.center(),
                                blockId, coordinates));
                    }
                    return;
                }

                Vec2d railPoint = center.add(lateral.multiply(railCol * unitsPerBlock));
                // Design voxel always recorded while RAIL is active (construction may still fail).
                BlockPos designVoxel = resolveVoxel(columnResolver, railPoint, targetY + 1);
                // RFB04: On variable cross-sections, verify the primary rail's final world voxel center
                // also projects to a local RAIL section (using geometryLocal window to avoid U-turn hijack).
                if (crossSections.isVariable()) {
                    Optional<Vec2d> voxelCenter = RoadRailWorldPath.canvasForWorldColumn(
                        designVoxel.getX(), designVoxel.getZ(), coordinates,
                        point -> columnResolver != null ? columnResolver.toColumn(point) : null,
                        null, snapshot);
                    if (voxelCenter.isPresent()
                            && !isLocalRailAuthorized(voxelCenter.get(), projectionIndex, crossSections, geometryLocal, scale)) {
                        closeExpectedRun(expectedRuns, currentExpected);
                        flushSleeperSegment(
                            solids, trajectory, sleeperId, corridorPlan, columnResolver, coordinates, snapshot,
                            projectionIndex, crossSections, scale);
                        prevRailValid[0] = false;
                        prevDesignVoxel[0] = null;
                        return;
                    }
                }
                if (prevDesignVoxel[0] != null) {
                    List<BlockPos> designBridge = selectBridgeColumns(
                        prevDesignVoxel[0], designVoxel, targetY, corridorPlan,
                        columnResolver, coordinates, snapshot, projectionIndex, crossSections, railPoint,
                        geometryLocal, scale);
                    for (int i = 1; i < designBridge.size() - 1; i++) {
                        BlockPos col = designBridge.get(i);
                        appendExpected(currentExpected, new BlockPos(col.getX(), targetY + 1, col.getZ()));
                    }
                }
                appendExpected(currentExpected, designVoxel);
                prevDesignVoxel[0] = designVoxel;

                Integer bedY = resolveRailBedY(railPoint, targetY, corridorPlan, columnResolver);
                if (bedY == null) {
                    // Construction missing — keep design expected; end sleeper trajectory (RLD05).
                    flushSleeperSegment(
                        solids, trajectory, sleeperId, corridorPlan, columnResolver, coordinates, snapshot,
                        projectionIndex, crossSections, scale);
                    prevRailValid[0] = false;
                    return;
                }
                int placeY = bedY + 1;
                BlockPos railVoxel = resolveVoxel(columnResolver, railPoint, placeY);

                // RLC01/RFA02: previous → authorized mid bridges → current sample.
                if (prevRailValid[0] && prevRailVoxel[0] != null) {
                    BlockPos prev = prevRailVoxel[0];
                    List<BlockPos> bridge = selectBridgeColumns(
                        prev, railVoxel, targetY, corridorPlan,
                        columnResolver, coordinates, snapshot, projectionIndex, crossSections, railPoint,
                        geometryLocal, scale);
                    for (int i = 1; i < bridge.size() - 1; i++) {
                        BlockPos col = bridge.get(i);
                        int midY = resolveBridgeRailY(
                            col.getX(), col.getZ(), prev.getY(), placeY, i, bridge.size(),
                            targetY, corridorPlan);
                        if (midY == Integer.MIN_VALUE) {
                            continue;
                        }
                        BlockPos voxel = new BlockPos(col.getX(), midY, col.getZ());
                        Optional<Vec2d> midPlan = RoadRailWorldPath.canvasForWorldColumn(
                            col.getX(),
                            col.getZ(),
                            coordinates,
                            point -> columnResolver != null ? columnResolver.toColumn(point) : null,
                            railPoint,
                            snapshot);
                        if (midPlan.isEmpty()
                                || !isLocalRailAuthorized(midPlan.get(), projectionIndex, crossSections, geometryLocal, scale)) {
                            continue;
                        }
                        // RLD04: keep requested family; PlacementPass decides curve fallback.
                        String material = prevRailMaterial[0] != null
                            ? prevRailMaterial[0]
                            : centerBlockId;
                        appendRail(
                            trajectory, railCells, voxel, midPlan.get(), midY, chainageBlocks, geometryLocal, material);
                    }
                }
                appendRail(
                    trajectory, railCells, railVoxel, railPoint, placeY, chainageBlocks, geometryLocal, centerBlockId);
                prevRailVoxel[0] = railVoxel;
                prevRailValid[0] = true;
                prevRailMaterial[0] = centerBlockId;
            });

        closeExpectedRun(expectedRuns, currentExpected);
        flushSleeperSegment(
            solids, trajectory, sleeperId, corridorPlan, columnResolver, coordinates, snapshot,
            projectionIndex, crossSections, scale);

        // Ordinary (non-rail) marking candidates.
        for (Map.Entry<BlockPos, List<RoadMarkingDashResolver.Candidate>> entry : candidates.entrySet()) {
            Optional<RoadMarkingDashResolver.Decision> decision =
                RoadMarkingDashResolver.resolve(entry.getKey(), entry.getValue());
            if (decision.isEmpty() || decision.get().skipAsGap()) {
                continue;
            }
            RoadMarkingDashResolver.Candidate chosen = decision.get().chosen();
            Vec2d plan = authoritativePlanPoint(
                entry.getKey(), chosen.planPoint(), columnResolver, coordinates, snapshot);
            if (plan == null) {
                continue;
            }
            solids.add(plan, entry.getKey().getY(), RoadSolidLayer.MARKING, chosen.materialId());
        }

        // Place unique rail cells.
        for (RailCell cell : railCells.values()) {
            Vec2d plan = authoritativePlanPoint(
                cell.voxel(), cell.planPoint(), columnResolver, coordinates, snapshot);
            if (plan == null) {
                continue;
            }
            solids.add(plan, cell.voxel().getY(), RoadSolidLayer.MARKING, cell.materialId());
        }
        if (result != null && !expectedRuns.isEmpty()) {
            for (List<BlockPos> run : expectedRuns) {
                result.addExpectedRailRun(run, result.edgeId);
            }
        }
    }

    /**
     * 锐角/未倒圆折角裁剪：若标线采样点越过相邻两段的角平分斜接面进入另一肢，
     * 丢弃该越界候选，防止折角内侧中心线与车道分割线冒头交叉。
     */
    private static boolean overshootsSharpCornerMiter(
            Vec2d point,
            List<com.plot.plugin.road.pipeline.geometry.PathSegment> segments,
            int segmentIndex,
            double unitsPerBlock) {
        if (point == null || segments == null || segmentIndex < 0 || segmentIndex >= segments.size()) {
            return false;
        }
        var curr = segments.get(segmentIndex);
        Vec2d currDelta = curr.end.subtract(curr.start);
        if (currDelta.lengthSquared() <= 1e-12) {
            return false;
        }
        Vec2d dCurr = currDelta.normalize();
        double tolerance = 0.25 * Math.max(1e-6, unitsPerBlock);
        // 向前检查与下一段的折角斜接面
        if (segmentIndex + 1 < segments.size()) {
            var next = segments.get(segmentIndex + 1);
            Vec2d nextDelta = next.end.subtract(next.start);
            if (nextDelta.lengthSquared() > 1e-12) {
                Vec2d dNext = nextDelta.normalize();
                if (dCurr.dot(dNext) < 0.85) {
                    Vec2d sep = dCurr.add(dNext);
                    if (sep.lengthSquared() > 1e-12) {
                        sep = sep.normalize();
                        if (point.subtract(curr.end).dot(sep) > tolerance) {
                            return true;
                        }
                    }
                }
            }
        }
        // 向后检查与上一段的折角斜接面
        if (segmentIndex - 1 >= 0) {
            var prev = segments.get(segmentIndex - 1);
            Vec2d prevDelta = prev.end.subtract(prev.start);
            if (prevDelta.lengthSquared() > 1e-12) {
                Vec2d dPrev = prevDelta.normalize();
                if (dPrev.dot(dCurr) < 0.85) {
                    Vec2d sep = dPrev.add(dCurr);
                    if (sep.lengthSquared() > 1e-12) {
                        sep = sep.normalize();
                        if (point.subtract(curr.start).dot(sep) < -tolerance) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static void closeExpectedRun(List<List<BlockPos>> runs, List<BlockPos> current) {
        if (current == null || current.isEmpty()) {
            return;
        }
        runs.add(List.copyOf(current));
        current.clear();
    }

    private static void appendExpected(List<BlockPos> current, BlockPos voxel) {
        if (voxel == null) {
            return;
        }
        if (!current.isEmpty()) {
            BlockPos last = current.getLast();
            if (last.getX() == voxel.getX() && last.getY() == voxel.getY() && last.getZ() == voxel.getZ()) {
                return;
            }
        }
        current.add(voxel);
    }

    private static void flushSleeperSegment(
            RoadSolidModel solids,
            List<RailCell> trajectory,
            String sleeperId,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver,
            ICoordinateService coordinates,
            com.plot.api.world.WorldProjectionSnapshot snapshot,
            PathProjectionIndex projectionIndex,
            CrossSectionBuildContext crossSections,
            double scale) {
        if (trajectory == null || trajectory.isEmpty()) {
            return;
        }
        placeSleepersForRails(
            solids, List.copyOf(trajectory), sleeperId, corridorPlan, columnResolver, coordinates, snapshot,
            projectionIndex, crossSections, scale);
        trajectory.clear();
    }

    private static void appendRail(
            List<RailCell> trajectory,
            Map<BlockPos, RailCell> railCells,
            BlockPos voxel,
            Vec2d planPoint,
            int y,
            double chainageBlocks,
            double geometryLocal,
            String materialId) {
        BlockPos key = new BlockPos(voxel.getX(), y, voxel.getZ());
        RailCell cell = new RailCell(key, planPoint, chainageBlocks, geometryLocal, materialId);
        RailCell existing = railCells.get(key);
        if (existing == null || chainageBlocks < existing.chainageBlocks()) {
            railCells.put(key, cell);
        }
        // Merge consecutive duplicate world cells; keep non-adjacent revisits.
        if (!trajectory.isEmpty()) {
            RailCell last = trajectory.getLast();
            if (last.voxel().getX() == key.getX()
                    && last.voxel().getY() == key.getY()
                    && last.voxel().getZ() == key.getZ()) {
                trajectory.set(trajectory.size() - 1, cell);
                return;
            }
        }
        trajectory.add(cell);
    }

    private static void placeSleepersForRails(
            RoadSolidModel solids,
            List<RailCell> trajectory,
            String sleeperId,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver,
            ICoordinateService coordinates,
            com.plot.api.world.WorldProjectionSnapshot snapshot,
            PathProjectionIndex projectionIndex,
            CrossSectionBuildContext crossSections,
            double scale) {
        if (trajectory == null || trajectory.isEmpty()) {
            return;
        }
        // RFA03/RFB06: Walk in canonical ascending chainage order and derive each rail voxel's
        // canonical chainage from its world column center so forward and reverse edge storage
        // emit identical sleeper positions on straight, diagonal, and sloped paths.
        List<RailCell> ordered = trajectory;
        if (trajectory.size() > 1
                && trajectory.getFirst().chainageBlocks() > trajectory.getLast().chainageBlocks()) {
            List<RailCell> reversed = new ArrayList<>(trajectory);
            java.util.Collections.reverse(reversed);
            ordered = reversed;
        }
        int lastSleeperBlock = Integer.MIN_VALUE;
        for (int i = 0; i < ordered.size(); i++) {
            RailCell cell = ordered.get(i);
            double canonicalChainageBlocks = resolveCanonicalVoxelChainageBlocks(
                cell, projectionIndex, crossSections, columnResolver, coordinates, snapshot, scale);
            int chainageBlock = (int) Math.round(canonicalChainageBlocks);
            if (Math.floorMod(chainageBlock, RAIL_SLEEPER_EVERY_BLOCKS) != 0) {
                continue;
            }
            if (chainageBlock == lastSleeperBlock) {
                continue;
            }
            lastSleeperBlock = chainageBlock;
            int bedY = cell.voxel().getY() - 1;
            Vec2d lateral = estimateLateral(ordered, i);
            for (int lat = -RAIL_SLEEPER_HALF_WIDTH; lat <= RAIL_SLEEPER_HALF_WIDTH; lat++) {
                int wx = cell.voxel().getX();
                int wz = cell.voxel().getZ();
                if (lat != 0) {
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
                Optional<Vec2d> sleeperPlan = RoadRailWorldPath.canvasForWorldColumn(
                    wx, wz, coordinates,
                    point -> columnResolver != null ? columnResolver.toColumn(point) : null,
                    null, snapshot);
                if (sleeperPlan.isEmpty()) {
                    continue;
                }
                // RFA03/RFB04: verify each final sleeper voxel projects to a local RAIL cross-section
                // within the local chainage window around this rail cell.
                if (!isLocalRailAuthorized(sleeperPlan.get(), projectionIndex, crossSections, cell.geometryLocal(), scale)) {
                    continue;
                }
                solids.add(sleeperPlan.get(), sleeperY, RoadSolidLayer.MARKING, sleeperId);
            }
        }
    }

    private static double resolveCanonicalVoxelChainageBlocks(
            RailCell cell,
            PathProjectionIndex projectionIndex,
            CrossSectionBuildContext crossSections,
            ColumnResolver columnResolver,
            ICoordinateService coordinates,
            com.plot.api.world.WorldProjectionSnapshot snapshot,
            double scale) {
        if (projectionIndex == null || projectionIndex.isEmpty() || crossSections == null) {
            return cell.chainageBlocks();
        }
        Optional<Vec2d> voxelCenter = RoadRailWorldPath.canvasForWorldColumn(
            cell.voxel().getX(), cell.voxel().getZ(), coordinates,
            point -> columnResolver != null ? columnResolver.toColumn(point) : null,
            null, snapshot);
        if (voxelCenter.isEmpty()) {
            return cell.chainageBlocks();
        }
        double local = projectOntoSegmentsLocal(voxelCenter.get(), projectionIndex, cell.geometryLocal(), scale);
        if (!Double.isFinite(local)) {
            return cell.chainageBlocks();
        }
        double chainage = crossSections.chainageAtGeometryLocal(local);
        return Double.isFinite(chainage) ? chainage / scale : cell.chainageBlocks();
    }

    private static Vec2d estimateLateral(List<RailCell> ordered, int index) {
        BlockPos a = index > 0 ? ordered.get(index - 1).voxel() : null;
        BlockPos b = index + 1 < ordered.size() ? ordered.get(index + 1).voxel() : null;
        BlockPos cell = ordered.get(index).voxel();
        int dx = 0;
        int dz = 0;
        if (a != null && b != null) {
            dx = b.getX() - a.getX();
            dz = b.getZ() - a.getZ();
        } else if (a != null) {
            dx = cell.getX() - a.getX();
            dz = cell.getZ() - a.getZ();
        } else if (b != null) {
            dx = b.getX() - cell.getX();
            dz = b.getZ() - cell.getZ();
        }
        Vec2d lateral = new Vec2d(-dz, dx);
        if (lateral.lengthSquared() < 1e-12) {
            return new Vec2d(1, 0);
        }
        return lateral.normalize();
    }

    /**
     * RFA02: Canonical orthogonal columns between {@code prev} and {@code next}; for a 1-step
     * diagonal where the canonical corner falls outside authorized carriageway/RAIL, fall back
     * to the opposite corner if authorized so 4-neighbor continuity stays on legal carriageway.
     */
    private static List<BlockPos> selectBridgeColumns(
            BlockPos prev,
            BlockPos next,
            int targetY,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver,
            ICoordinateService coordinates,
            com.plot.api.world.WorldProjectionSnapshot snapshot,
            PathProjectionIndex projectionIndex,
            CrossSectionBuildContext crossSections,
            Vec2d seedPlan,
            double hintGeometryLocal,
            double scale) {
        List<BlockPos> canonical = RoadRailWorldPath.orthogonalColumns(prev, next);
        if (canonical.size() != 3 || corridorPlan == null || corridorPlan.surfaceMask() == null) {
            return canonical;
        }
        BlockPos mid = canonical.get(1);
        if (isAuthorizedBridgeColumn(
                mid.getX(), mid.getZ(), targetY, corridorPlan, columnResolver,
                coordinates, snapshot, projectionIndex, crossSections, seedPlan, hintGeometryLocal, scale)) {
            return canonical;
        }
        BlockPos alt = (mid.getX() == prev.getX() && mid.getZ() == next.getZ())
            ? new BlockPos(next.getX(), 0, prev.getZ())
            : new BlockPos(prev.getX(), 0, next.getZ());
        if (isAuthorizedBridgeColumn(
                alt.getX(), alt.getZ(), targetY, corridorPlan, columnResolver,
                coordinates, snapshot, projectionIndex, crossSections, seedPlan, hintGeometryLocal, scale)) {
            return List.of(canonical.get(0), alt, canonical.get(2));
        }
        return canonical;
    }

    private static boolean isAuthorizedBridgeColumn(
            int wx,
            int wz,
            int targetY,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver,
            ICoordinateService coordinates,
            com.plot.api.world.WorldProjectionSnapshot snapshot,
            PathProjectionIndex projectionIndex,
            CrossSectionBuildContext crossSections,
            Vec2d seedPlan,
            double hintGeometryLocal,
            double scale) {
        if (resolveBridgeRailY(wx, wz, targetY + 1, targetY + 1, 1, 3, targetY, corridorPlan) == Integer.MIN_VALUE) {
            return false;
        }
        Optional<Vec2d> plan = RoadRailWorldPath.canvasForWorldColumn(
            wx, wz, coordinates,
            point -> columnResolver != null ? columnResolver.toColumn(point) : null,
            seedPlan, snapshot);
        return plan.isPresent()
            && isLocalRailAuthorized(plan.get(), projectionIndex, crossSections, hintGeometryLocal, scale);
    }

    /**
     * RFA02/RFA03/RFB04: Check whether a world-projected canvas point still belongs to a local
     * {@link CenterLineStyle#RAIL} cross-section along {@code projectionIndex}.
     * When {@code hintGeometryLocal} is finite, restrict projection to segments within a local
     * window so U-turns / self-approaching paths do not hijack opposite-leg cross-sections.
     */
    private static boolean isLocalRailAuthorized(
            Vec2d planPoint,
            PathProjectionIndex projectionIndex,
            CrossSectionBuildContext crossSections,
            double hintGeometryLocal,
            double scale) {
        if (crossSections == null) {
            return true;
        }
        if (!crossSections.isVariable()) {
            return crossSections.fallback().centerLineStyle == CenterLineStyle.RAIL;
        }
        if (planPoint == null || projectionIndex == null || projectionIndex.isEmpty()) {
            return false;
        }
        double bestLocal = projectOntoSegmentsLocal(planPoint, projectionIndex, hintGeometryLocal, scale);
        if (!Double.isFinite(bestLocal)) {
            return false;
        }
        double localChainage = crossSections.sectionStationAtGeometryLocal(bestLocal);
        if (!Double.isFinite(localChainage)) {
            return false;
        }
        return crossSections.resolve(localChainage).centerLineStyle == CenterLineStyle.RAIL;
    }

    /** 路径投影性能基准探针（默认关闭，不改变几何与放置结果）。 */
    private static volatile boolean projectionProbeEnabled = false;
    private static long projectionProbeCalls = 0L;
    private static long projectionProbeSegmentsTraversed = 0L;
    private static long projectionProbeSegmentsInWindow = 0L;
    private static long projectionProbeNanos = 0L;

    public record ProjectionProbeSnapshot(
            long calls,
            long segmentsTraversed,
            long segmentsInWindow,
            long elapsedNanos) {
    }

    public static void resetProjectionProbe(boolean enabled) {
        projectionProbeCalls = 0L;
        projectionProbeSegmentsTraversed = 0L;
        projectionProbeSegmentsInWindow = 0L;
        projectionProbeNanos = 0L;
        projectionProbeEnabled = enabled;
    }

    public static ProjectionProbeSnapshot snapshotProjectionProbe() {
        return new ProjectionProbeSnapshot(
            projectionProbeCalls,
            projectionProbeSegmentsTraversed,
            projectionProbeSegmentsInWindow,
            projectionProbeNanos);
    }

    /**
     * PHA03: 稳定路径的一次性累计桩号投影索引（O(N) 构建一次，O(log N + K) 二分定位局部窗口）。
     */
    public static final class PathProjectionIndex {
        private static final PathProjectionIndex EMPTY = new PathProjectionIndex(
            new double[0], new double[0], new double[0], new double[0],
            new double[0], new double[0], new double[0], new double[0], 0L);

        private final double[] startX;
        private final double[] startY;
        private final double[] abX;
        private final double[] abY;
        private final double[] lenSq;
        private final double[] segLen;
        private final double[] segStart;
        private final double[] segEnd;
        private final long buildNanos;

        private PathProjectionIndex(
                double[] startX,
                double[] startY,
                double[] abX,
                double[] abY,
                double[] lenSq,
                double[] segLen,
                double[] segStart,
                double[] segEnd,
                long buildNanos) {
            this.startX = startX;
            this.startY = startY;
            this.abX = abX;
            this.abY = abY;
            this.lenSq = lenSq;
            this.segLen = segLen;
            this.segStart = segStart;
            this.segEnd = segEnd;
            this.buildNanos = buildNanos;
        }

        public static PathProjectionIndex build(
                List<com.plot.plugin.road.pipeline.geometry.PathSegment> segments) {
            if (segments == null || segments.isEmpty()) {
                return EMPTY;
            }
            long started = System.nanoTime();
            int rawSize = segments.size();
            double[] sx = new double[rawSize];
            double[] sy = new double[rawSize];
            double[] dx = new double[rawSize];
            double[] dy = new double[rawSize];
            double[] lsq = new double[rawSize];
            double[] sl = new double[rawSize];
            double[] ss = new double[rawSize];
            double[] se = new double[rawSize];
            int count = 0;
            double accumulated = 0.0;
            for (int i = 0; i < rawSize; i++) {
                var seg = segments.get(i);
                if (seg == null || seg.start == null || seg.end == null) {
                    continue;
                }
                double x0 = seg.start.x;
                double y0 = seg.start.y;
                double vx = seg.end.x - x0;
                double vy = seg.end.y - y0;
                double d2 = vx * vx + vy * vy;
                double len = Math.sqrt(d2);
                double s0 = accumulated;
                double s1 = accumulated + len;
                accumulated = s1;
                sx[count] = x0;
                sy[count] = y0;
                dx[count] = vx;
                dy[count] = vy;
                lsq[count] = d2;
                sl[count] = len;
                ss[count] = s0;
                se[count] = s1;
                count++;
            }
            if (count == 0) {
                return EMPTY;
            }
            if (count < rawSize) {
                sx = java.util.Arrays.copyOf(sx, count);
                sy = java.util.Arrays.copyOf(sy, count);
                dx = java.util.Arrays.copyOf(dx, count);
                dy = java.util.Arrays.copyOf(dy, count);
                lsq = java.util.Arrays.copyOf(lsq, count);
                sl = java.util.Arrays.copyOf(sl, count);
                ss = java.util.Arrays.copyOf(ss, count);
                se = java.util.Arrays.copyOf(se, count);
            }
            return new PathProjectionIndex(
                sx, sy, dx, dy, lsq, sl, ss, se, Math.max(0L, System.nanoTime() - started));
        }

        public boolean isEmpty() {
            return startX.length == 0;
        }

        public int segmentCount() {
            return startX.length;
        }

        public long buildNanos() {
            return buildNanos;
        }

        public long estimatedMemoryBytes() {
            // 8 primitive double[] arrays of length segmentCount + object headers
            return 64L + 8L * (16L + (long) startX.length * Double.BYTES);
        }
    }

    public static PathProjectionIndex buildProjectionIndex(
            List<com.plot.plugin.road.pipeline.geometry.PathSegment> segments) {
        return PathProjectionIndex.build(segments);
    }

    public static double projectOntoSegmentsLocal(
            Vec2d planPoint,
            PathProjectionIndex index,
            double hintGeometryLocal,
            double scale) {
        boolean probe = projectionProbeEnabled;
        long probeStarted = probe ? System.nanoTime() : 0L;
        if (probe) {
            projectionProbeCalls++;
        }
        if (planPoint == null || index == null || index.isEmpty()) {
            if (probe) {
                projectionProbeNanos += Math.max(0L, System.nanoTime() - probeStarted);
            }
            return Double.NaN;
        }
        int n = index.startX.length;
        boolean finiteHint = Double.isFinite(hintGeometryLocal);
        double window = finiteHint ? Math.max(8.0, 12.0 * scale) : Double.POSITIVE_INFINITY;
        double minStation = finiteHint ? hintGeometryLocal - window : Double.NEGATIVE_INFINITY;
        double maxStation = finiteHint ? hintGeometryLocal + window : Double.POSITIVE_INFINITY;

        int startIdx = 0;
        if (finiteHint) {
            // Lower-bound binary search for first segment with segEnd[i] >= minStation
            int lo = 0;
            int hi = n;
            double[] se = index.segEnd;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (se[mid] < minStation) {
                    lo = mid + 1;
                } else {
                    hi = mid;
                }
            }
            startIdx = lo;
        }

        double bestDistSq = Double.POSITIVE_INFINITY;
        double bestLocal = Double.NaN;
        double px = planPoint.x;
        double py = planPoint.y;
        double[] sx = index.startX;
        double[] sy = index.startY;
        double[] abx = index.abX;
        double[] aby = index.abY;
        double[] lsq = index.lenSq;
        double[] sl = index.segLen;
        double[] ss = index.segStart;

        for (int i = startIdx; i < n; i++) {
            double s0 = ss[i];
            if (finiteHint && s0 > maxStation) {
                break;
            }
            if (probe) {
                projectionProbeSegmentsTraversed++;
                projectionProbeSegmentsInWindow++;
            }
            double vx = abx[i];
            double vy = aby[i];
            double d2 = lsq[i];
            double t = d2 > 1e-12
                ? Math.max(0.0, Math.min(1.0, ((px - sx[i]) * vx + (py - sy[i]) * vy) / d2))
                : 0.0;
            double projX = sx[i] + vx * t;
            double projY = sy[i] + vy * t;
            double rx = px - projX;
            double ry = py - projY;
            double distSq = rx * rx + ry * ry;
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                bestLocal = s0 + t * sl[i];
            }
        }
        if (probe) {
            projectionProbeNanos += Math.max(0L, System.nanoTime() - probeStarted);
        }
        return bestLocal;
    }

    public static double projectOntoSegmentsLocal(
            Vec2d planPoint,
            List<com.plot.plugin.road.pipeline.geometry.PathSegment> segments,
            double hintGeometryLocal,
            double scale) {
        boolean probe = projectionProbeEnabled;
        long probeStarted = probe ? System.nanoTime() : 0L;
        if (probe) {
            projectionProbeCalls++;
        }
        double window = Double.isFinite(hintGeometryLocal) ? Math.max(8.0, 12.0 * scale) : Double.POSITIVE_INFINITY;
        double bestDistSq = Double.POSITIVE_INFINITY;
        double bestLocal = Double.NaN;
        double accumulated = 0.0;
        for (com.plot.plugin.road.pipeline.geometry.PathSegment seg : segments) {
            if (seg == null || seg.start == null || seg.end == null) {
                continue;
            }
            if (probe) {
                projectionProbeSegmentsTraversed++;
            }
            Vec2d ab = seg.end.subtract(seg.start);
            double lenSq = ab.lengthSquared();
            double segLen = Math.sqrt(lenSq);
            double segStart = accumulated;
            double segEnd = accumulated + segLen;
            accumulated = segEnd;
            if (Double.isFinite(window) && (segEnd < hintGeometryLocal - window || segStart > hintGeometryLocal + window)) {
                continue;
            }
            if (probe) {
                projectionProbeSegmentsInWindow++;
            }
            double t = lenSq > 1e-12
                ? Math.max(0.0, Math.min(1.0, planPoint.subtract(seg.start).dot(ab) / lenSq))
                : 0.0;
            Vec2d proj = seg.start.add(ab.multiply(t));
            double distSq = planPoint.subtract(proj).lengthSquared();
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                bestLocal = segStart + t * segLen;
            }
        }
        if (probe) {
            projectionProbeNanos += Math.max(0L, System.nanoTime() - probeStarted);
        }
        return bestLocal;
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
            if (cell == null || cell.layer() != RoadSolidLayer.ROAD || Math.abs(cell.surfaceY() - targetY) > 1) {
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
        if (cell == null || cell.layer() != RoadSolidLayer.ROAD) {
            return null;
        }
        if (Math.abs(cell.surfaceY() - expectedBedY) > 1) {
            return null;
        }
        return cell.surfaceY();
    }

    /**
     * RLA01/RLB04: plan point must round-trip to the candidate world column; otherwise null (skip).
     */
    static Vec2d authoritativePlanPoint(
            BlockPos worldVoxel,
            Vec2d candidatePlan,
            ColumnResolver columnResolver,
            ICoordinateService coordinates) {
        return authoritativePlanPoint(worldVoxel, candidatePlan, columnResolver, coordinates, null);
    }

    static Vec2d authoritativePlanPoint(
            BlockPos worldVoxel,
            Vec2d candidatePlan,
            ColumnResolver columnResolver,
            ICoordinateService coordinates,
            com.plot.api.world.WorldProjectionSnapshot snapshot) {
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
                point -> columnResolver != null ? columnResolver.toColumn(point) : null,
                candidatePlan,
                snapshot)
            .orElse(null);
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
        if (cell == null || cell.layer() != RoadSolidLayer.ROAD) {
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

    private record PassDashKey(boolean center, int lateralCol) {
    }

    private static final class PassDashState {
        private BlockPos lastVoxel;
        private double dashChainage;

        private PassDashState(BlockPos initialVoxel, double initialChainageBlocks) {
            this.lastVoxel = initialVoxel;
            this.dashChainage = Math.floor(initialChainageBlocks + 1e-6);
        }

        private void advanceTo(BlockPos voxel, double fallbackChainageBlocks) {
            int dx = Math.abs(voxel.getX() - lastVoxel.getX());
            int dz = Math.abs(voxel.getZ() - lastVoxel.getZ());
            int gridStep = Math.max(dx, dz);
            if (gridStep == 0) {
                return;
            }
            if (gridStep <= 4) {
                dashChainage += gridStep;
            } else {
                dashChainage = Math.floor(fallbackChainageBlocks + 1e-6);
            }
            lastVoxel = voxel;
        }
    }

    private record RailCell(
            BlockPos voxel,
            Vec2d planPoint,
            double chainageBlocks,
            double geometryLocal,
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
