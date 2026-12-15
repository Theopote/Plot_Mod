package com.plot.plugin.road.lamp;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.WorldProjectionSnapshot;
import com.plot.plugin.road.RoadDimensionUtils;
import com.plot.plugin.road.RoadGeometryUtils;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.pipeline.RoadGenerationPipelineContext;
import com.plot.plugin.road.pipeline.RoadPathStationSampler;
import com.plot.plugin.road.pipeline.corridor.ColumnKey;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
import com.plot.plugin.road.pipeline.corridor.RoadCorridorConstructionMode;
import com.plot.plugin.road.pipeline.corridor.SurfaceCell;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.station.OrientedRoadSegment;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Places complete compiled lamps against the paved columns owned by the corridor. */
public final class RoadLampPlanner {
    private RoadLampPlanner() {
    }

    public record Candidate(
            ExpectedRoadSurface foundation,
            boolean bridgeDeck,
            boolean mayReplaceGuardrail,
            List<RoadLampCompiler.Voxel> voxels,
            List<Candidate> alternatives) {
        public Candidate(ExpectedRoadSurface foundation, boolean bridgeDeck, boolean mayReplaceGuardrail,
                         List<RoadLampCompiler.Voxel> voxels) {
            this(foundation, bridgeDeck, mayReplaceGuardrail, voxels, List.of());
        }

        public List<RoadLampCompiler.Voxel> captureVoxels() {
            if (alternatives.isEmpty()) return voxels;
            var all = new ArrayList<>(voxels);
            for (var alternative : alternatives) all.addAll(alternative.voxels());
            return all;
        }

        public Candidate(ExpectedRoadSurface foundation, boolean bridgeDeck, List<RoadLampCompiler.Voxel> voxels) {
            this(foundation, bridgeDeck, !bridgeDeck, voxels);
        }

        public BlockPos support() {
            return foundation.position();
        }

        public RoadSolidLayer supportLayer() {
            return foundation.layer();
        }
    }

    private record Slot(double station, int side) {
    }

    /** Package-visible for LF04 / LFA06 / LFA07 arbitration tests. */
    record Sample(
            Vec2d center,
            Vec2d left,
            double error,
            double physicalStation,
            double sectionStation,
            int designY,
            ResolvedCrossSection section) {
    }

    public static void plan(RoadGenerationPipelineContext ctx, RoadGenerationPipelineContext.Host host) {
        var crossSections = ctx.request().crossSections();
        var placement = crossSections.lightingPlacement();
        if (placement == null || !placement.enabled()) return;
        double scale = Math.max(1e-9, ctx.unitsPerBlock());
        var trim = ctx.request().junctionCorridor().endpointTrim();
        double length = ctx.segments().stream().mapToDouble(segment -> segment.distance).sum();
        double setback = placement.junctionSetback() * scale;
        double start = trim.skipStart() + (crossSections.setbackStart() ? setback : 0.0);
        double end = length - trim.skipEnd() - (crossSections.setbackEnd() ? setback : 0.0);
        if (end < start) return;
        var orientations = crossSections.lightingOrientations();
        double first = crossSections.physicalStationAtGeometryLocal(start) / scale;
        double last = crossSections.physicalStationAtGeometryLocal(end) / scale;
        double low = Math.min(first, last);
        double high = Math.max(first, last);
        boolean trimmedHigh = first > last ? start > 1e-6 : end < length - 1e-6;
        var slots = new LinkedHashMap<Slot, List<Sample>>();
        // Sampler chainage arg is geometry-local so lamp phase uses physical and VCS uses canonical.
        RoadPathStationSampler.forEach(
            ctx.segments(),
            ctx.heightInfos(),
            true,
            local -> local,
            scale,
            ctx.request().designElevation(),
            ctx.buildProfile(),
            null,
            null,
            (center, left, y, local, index) -> {
                if (local + 1e-6 < start || local > end + 1e-6 || local >= length - 1e-6) return;
                var orientation = orientationAt(orientations, local);
                // Schedule against seam-invariant physical stations so Move Seam does not reshuffle lamps.
                double station = crossSections.physicalStationAtGeometryLocal(local);
                if (!Double.isFinite(station)) {
                    return;
                }
                Vec2d roadLeft = orientation != null && !orientation.forward() ? left.multiply(-1) : left;
                // LF03/LF04: section ownership uses canonical station; construction gate uses local corridor.
                double canonical = crossSections.sectionStationAtGeometryLocal(local);
                if (!Double.isFinite(canonical)) {
                    canonical = crossSections.chainageAtGeometryLocal(local);
                }
                if (!Double.isFinite(canonical)) {
                    return;
                }
                var section = crossSections.resolve(canonical);
                double blockStation = station / scale;
                switch (placement.sides()) {
                    case LEFT -> offer(slots, section, center, roadLeft, blockStation, canonical, y,
                        placement.spacing(), 1, 0);
                    case RIGHT -> offer(slots, section, center, roadLeft, blockStation, canonical, y,
                        placement.spacing(), -1, 0);
                    case BOTH -> {
                        offer(slots, section, center, roadLeft, blockStation, canonical, y,
                            placement.spacing(), 1, 0);
                        offer(slots, section, center, roadLeft, blockStation, canonical, y,
                            placement.spacing(), -1, 0);
                    }
                    case STAGGERED -> {
                        offer(slots, section, center, roadLeft, blockStation, canonical, y,
                            placement.spacing(), 1, 0);
                        offer(slots, section, center, roadLeft, blockStation, canonical, y,
                            placement.spacing(), -1, placement.rightSidePhase());
                    }
                    case MEDIAN -> offer(slots, section, center, roadLeft, blockStation, canonical, y,
                        placement.spacing(), 0, 0);
                }
            });
        var shape = RoadLampCompiler.compile(placement.style());
        var projection = host.coordinateTransformer() != null
            ? host.coordinateTransformer().captureProjection() : WorldProjectionSnapshot.UNKNOWN;
        slots.entrySet().stream().sorted(Comparator.comparingDouble(e -> e.getKey().station())).forEach(entry -> {
            var samples = entry.getValue();
            // Assign shared endpoints to one edge, even when the geometry runs backwards.
            // A loop can wrap at zero, so its endpoint extrema do not bound the samples.
            double target = entry.getKey().station();
            if (crossSections.isLoopTopology() || !Double.isFinite(low) || !Double.isFinite(high)) {
                if (samples.getFirst().error() > 0.51) return;
            } else if (target < low - 1e-6 || target > high + 1e-6
                    || (!trimmedHigh && target >= high - 1e-6)) {
                return;
            }
            var choices = new LinkedHashMap<BlockPos, Candidate>();
            for (var sample : samples) {
                var candidate = anchor(ctx, host, sample, entry.getKey().side(), scale, shape, placement, projection);
                if (candidate != null) choices.putIfAbsent(candidate.support(), candidate);
                if (choices.size() == 5) break;
            }
            if (choices.isEmpty()) return;
            var primary = choices.pollFirstEntry().getValue();
            ctx.result().roadLampCandidates.add(new Candidate(primary.foundation(), primary.bridgeDeck(),
                primary.mayReplaceGuardrail(), primary.voxels(), List.copyOf(choices.values())));
        });
    }

    private static OrientedRoadSegment orientationAt(List<OrientedRoadSegment> orientations, double local) {
        for (var oriented : orientations) {
            if (local >= oriented.geometryChainStart() && local < oriented.geometryChainEnd()) {
                return oriented;
            }
        }
        return orientations.isEmpty() ? null : orientations.getLast();
    }

    private static void offer(Map<Slot, List<Sample>> slots, ResolvedCrossSection section, Vec2d center, Vec2d left,
                               double station, double sectionStation, int designY, int spacing, int side,
                               double phase) {
        double scheduled = Math.round((station - phase) / spacing) * (double) spacing + phase;
        if (scheduled < 0.0) {
            return;
        }
        // 半格相位先量化到整数采样格，再与路径采样比对；与情境预览共用 nearestStationSample。
        int target = nearestStationSample(scheduled);
        double error = Math.abs(station - target);
        if (error > Math.min(3.0, spacing * 0.25)) {
            return;
        }
        var slot = new Slot(target, side);
        var samples = slots.computeIfAbsent(slot, ignored -> new ArrayList<>());
        Sample next = new Sample(center, left, error, station, sectionStation, designY, section);
        int index = 0;
        while (index < samples.size() && !preferLampSample(next, samples.get(index))) index++;
        samples.add(index, next);
    }

    /**
     * LF04/LFA06: nearer sample wins; equal error prefers higher physical station (LOOP-seam stable),
     * then a deterministic center/left tiebreak so bend tangents do not depend on scan order.
     */
    static boolean preferLampSample(Sample next, Sample existing) {
        if (existing == null) {
            return true;
        }
        if (next.error() + 1e-12 < existing.error()) {
            return true;
        }
        if (existing.error() + 1e-12 < next.error()) {
            return false;
        }
        int physical = Double.compare(next.physicalStation(), existing.physicalStation());
        if (physical != 0) {
            return physical > 0;
        }
        int cx = Double.compare(next.center().x, existing.center().x);
        if (cx != 0) {
            return cx > 0;
        }
        int cy = Double.compare(next.center().y, existing.center().y);
        if (cy != 0) {
            return cy > 0;
        }
        int lx = Double.compare(next.left().x, existing.left().x);
        if (lx != 0) {
            return lx > 0;
        }
        int ly = Double.compare(next.left().y, existing.left().y);
        if (ly != 0) {
            return ly > 0;
        }
        return false;
    }

    /**
     * LFA05: 2D junction exclusion polygons apply to the foundation column only.
     * High overhang arms still obey 3D deck/tunnel clearance caps.
     */
    static boolean excludedByJunctionPolygon(
            boolean foundationColumn,
            Vec2d voxelPlan,
            java.util.Collection<? extends java.util.List<Vec2d>> exclusionPolygons) {
        if (!foundationColumn || exclusionPolygons == null || exclusionPolygons.isEmpty()) {
            return false;
        }
        return exclusionPolygons.stream()
            .anyMatch(polygon -> RoadGeometryUtils.pointInPolygon(voxelPlan, polygon));
    }

    /**
     * 将目标桩号落到最近的整数采样格；半格等距时取较小一侧（与沿路扫掠的「先到先得」一致）。
     * 情境预览须用此规则，避免 {@code Math.round(spacing/2)} 在奇数间距上偏到下一格。
     */
    public static int nearestStationSample(double targetStation) {
        int floor = (int) Math.floor(targetStation);
        if (targetStation <= floor) {
            return floor;
        }
        int ceil = floor + 1;
        double errFloor = targetStation - floor;
        double errCeil = ceil - targetStation;
        return errFloor <= errCeil ? floor : ceil;
    }

    public static int lateralOffset(ResolvedCrossSection section, int side, int inset) {
        int bandWidth = section.outerBandBlockCount();
        return switch (side) {
            case 1 -> RoadDimensionUtils.maxLateralOffset(section.carriagewayWidth) + bandWidth - inset;
            case -1 -> RoadDimensionUtils.minLateralOffset(section.carriagewayWidth) - bandWidth + inset;
            // LF01: median lamps sit on the actual median column span, not geometric center 0.
            default -> medianLateralOffset(section);
        };
    }

    /** Midpoint of {@code [medianMinLateral, medianMaxLateral]}; {@code 0} when median is absent. */
    public static int medianLateralOffset(ResolvedCrossSection section) {
        if (section == null
                || !section.includeMedian
                || section.medianMaxLateral < section.medianMinLateral) {
            return 0;
        }
        return (section.medianMinLateral + section.medianMaxLateral) / 2;
    }

    public static RoadSolidLayer supportLayer(ResolvedCrossSection section, int side, int inset) {
        if (side == 0) {
            return section.includeMedian
                    && section.medianMaxLateral >= section.medianMinLateral
                ? RoadSolidLayer.MEDIAN
                : null;
        }
        if (inset >= section.outerBandBlockCount()) return null;
        return section.surfaceBandAtLateral(lateralOffset(section, side, inset))
            .map(ResolvedCrossSection.SurfaceBandSpec::layer)
            .filter(layer -> layer == RoadSolidLayer.SIDEWALK || layer == RoadSolidLayer.SHOULDER)
            .orElse(null);
    }

    private static Candidate anchor(RoadGenerationPipelineContext ctx, RoadGenerationPipelineContext.Host host,
                                    Sample sample, int side, double scale, List<RoadLampCompiler.Voxel> shape,
                                    RoadLampPlacement placement, WorldProjectionSnapshot projection) {
        var section = sample.section();
        RoadSolidLayer layer = supportLayer(section, side, placement.inset());
        if (layer == null) return null;
        int lateral = lateralOffset(section, side, placement.inset());
        // 斜向/弯道上 1 格宽人行道、路肩或隔离带单点采样易偏半格至 1 格落到相邻层或路外；
        // 按横向 ±0.5/±1.0 格与主列四邻域就近寻址真实同层基座列（严格校验 layer 一致且高差 ≤1）。
        double[] lateralProbes = side == 0
            ? new double[]{0.0, -0.5, 0.5}
            : new double[]{0.0, -0.5, 0.5, -1.0, 1.0};
        Vec2d planPoint = null;
        BlockPos column = null;
        ExpectedRoadSurface foundation = null;
        BlockPos primaryCol = null;
        Vec2d primaryPlan = null;
        for (double delta : lateralProbes) {
            Vec2d probePlan = sample.center().add(sample.left().multiply((lateral + delta) * scale));
            BlockPos probeCol = host.canvasToBlockPos(probePlan);
            if (primaryCol == null) {
                primaryCol = probeCol;
                primaryPlan = probePlan;
            }
            var candidateFoundation = resolveFoundationAtColumn(ctx, probeCol, sample.designY(), layer);
            if (candidateFoundation != null) {
                planPoint = probePlan;
                column = probeCol;
                foundation = candidateFoundation;
                break;
            }
        }
        if (foundation == null && primaryCol != null) {
            int[][] cardinalOffsets = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            for (int[] offset : cardinalOffsets) {
                BlockPos neighborCol = new BlockPos(
                    primaryCol.getX() + offset[0],
                    primaryCol.getY(),
                    primaryCol.getZ() + offset[1]);
                var candidateFoundation = resolveFoundationAtColumn(ctx, neighborCol, sample.designY(), layer);
                if (candidateFoundation != null) {
                    planPoint = projection.isValid()
                        ? projection.toCanvas(new Vec2d(neighborCol.getX(), neighborCol.getZ()))
                        : primaryPlan;
                    column = neighborCol;
                    foundation = candidateFoundation;
                    break;
                }
            }
        }
        if (foundation == null) {
            return null;
        }
        var anchor = foundation.position().up();
        Vec2d inwardPoint = planPoint.add(sample.left().multiply((side == 1 ? -1 : 1) * scale * 8));
        BlockPos inward = host.canvasToBlockPos(inwardPoint);
        int dx = inward.getX() - column.getX();
        int dz = inward.getZ() - column.getZ();
        if (dx == 0 && dz == 0) return null;
        boolean xAxis = Math.abs(dx) >= Math.abs(dz);
        var voxels = RoadLampCompiler.position(shape, anchor, xAxis ? Integer.signum(dx) : 0,
            xAxis ? 0 : Integer.signum(dz));
        var junction = ctx.request().junctionCorridor();
        var grade = ctx.request().gradeSeparation();
        var foundationKey = new ColumnKey(column.getX(), column.getZ());
        boolean bridgeDeck = ctx.corridorPlan().isBridgeDeckColumn(foundationKey);
        var foundationClearance = ctx.corridorPlan().clearanceCell(foundationKey);
        if ((bridgeDeck && !placement.bridgeAllowed()) || (foundationClearance != null
                && foundationClearance.mode() != RoadCorridorConstructionMode.OPEN
                && foundationClearance.mode() != RoadCorridorConstructionMode.BRIDGE)) {
            return null;
        }
        for (var voxel : voxels) {
            var pos = voxel.position();
            var voxelColumn = new ColumnKey(pos.getX(), pos.getZ());
            if (pos.getY() < ctx.terrain().worldBottomY() || pos.getY() >= ctx.terrain().worldTopExclusiveY()
                    || !ctx.terrain().isChunkLoaded(pos.getX(), pos.getZ())) return null;
            // LF05/LFA05: 2D junction exclusion applies to the foundation column only.
            boolean foundationColumn = voxelColumn.equals(foundationKey);
            if (foundationColumn && junction.worldFootprint().clearance().contains(voxelColumn)) {
                return null;
            }
            // LFC06: round-grid column representative point (no +0.5 edge bias).
            Vec2d voxelPlan = projection.isValid()
                ? projection.toCanvas(new Vec2d(pos.getX(), pos.getZ())) : planPoint;
            Integer deckCap = grade.maxOpenClearTopY(voxelPlan);
            if (excludedByJunctionPolygon(foundationColumn, voxelPlan, junction.exclusionPolygons())
                    || (deckCap != null && pos.getY() > deckCap)
                    || grade.protectsClearance(voxelPlan, pos.getY())) {
                return null;
            }
        }
        boolean mayReplaceGuardrail = !bridgeDeck
            || placement.inset() == 0
            || section.outerBandBlockCount() <= 1;
        return new Candidate(foundation, bridgeDeck, mayReplaceGuardrail, voxels);
    }

    private static ExpectedRoadSurface resolveFoundationAtColumn(
            RoadGenerationPipelineContext ctx,
            BlockPos probeCol,
            int designY,
            RoadSolidLayer layer) {
        var probeKey = new ColumnKey(probeCol.getX(), probeCol.getZ());
        SurfaceCell surface = ctx.corridorPlan().surfaceMask().get(probeKey);
        if (surface == null || Math.abs(surface.surfaceY() - designY) > 1) {
            return null;
        }
        var pavement = new BlockPos(probeCol.getX(), surface.surfaceY(), probeCol.getZ());
        var candidateFoundation = layer == RoadSolidLayer.MEDIAN
            ? ctx.corridorPlan().medianTop(probeKey)
            : ctx.result().expectedRoadSurfaces.get(pavement);
        return candidateFoundation != null && candidateFoundation.layer() == layer
            ? candidateFoundation
            : null;
    }
}
