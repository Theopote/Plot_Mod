package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.alignment.RoadJunctionCenterlineResolver;
import com.plot.plugin.road.alignment.RoadPlanGeometry;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadModelUtils;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.RoadTopologyMode;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.pipeline.CrossSectionBuildContext;
import com.plot.plugin.road.pipeline.corridor.ColumnKey;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
import com.plot.plugin.road.pipeline.corridor.FinalPlacementAcceptanceValidator;
import com.plot.plugin.road.pipeline.corridor.RoadPavementSupportMaterials;
import com.plot.plugin.road.pipeline.corridor.JunctionConstructionContext;
import com.plot.plugin.road.pipeline.corridor.JunctionElevationField;
import com.plot.plugin.road.pipeline.corridor.JunctionSurfaceExpectation;
import com.plot.plugin.road.pipeline.corridor.JunctionWorldFootprint;
import com.plot.plugin.road.pipeline.geometry.PathSegment;
import com.plot.plugin.road.pipeline.geometry.PathSegmentGeometry;
import com.plot.plugin.road.pipeline.marking.RoadMarkingDashResolver;
import com.plot.plugin.road.pipeline.marking.RoadMarkingGenerator;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.station.RoadStationing;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;

/**
 * 路口标线：停止线、横断面延续、人行横道与转向箭头。
 * 默认全部按拓扑/横断面自动决策，用户无需逐项编辑。
 */
public final class RoadJunctionMarkingGenerator {
    private static final double STOP_LINE_INSET_RATIO = 0.85;
    private static final double CROSSWALK_INSET_RATIO = 0.72;
    private static final double ARROW_OUTSET_RATIO = 1.18;
    /** Solid stripe count across the approach; gaps of 1 world block between stripes. */
    private static final int CROSSWALK_STRIPE_COUNT = 4;
    private static final double CROSSWALK_STRIPE_PITCH_BLOCKS = 2.0;
    private static final double ARROW_SPACING_BLOCKS = 2.0;
    private static final double CONTINUED_SAMPLE_STEP_BLOCKS = 1.0;
    /** 视为直行的最小点积（约 ±60°） */
    private static final double STRAIGHT_DOT_THRESHOLD = 0.5;
    /** 视为左右转的最小 |叉积| */
    private static final double TURN_CROSS_THRESHOLD = 0.25;

    private final RoadGenerator generator;

    public RoadJunctionMarkingGenerator(RoadGenerator generator) {
        this.generator = generator;
    }

    /**
     * Production entry: always-strict pavement evidence (MKC01).
     * Order: surface index → railway → stop → crosswalk → continued → arrows.
     */
    public void generateJunctionMarkings(
            JunctionBlocks blocks,
            RoadNode node,
            RoadNetwork network,
            List<RoadEdge> edges,
            List<Vec2d> junctionPolygon,
            int junctionY,
            Map<String, RoadGenerationResult> edgeResults) {
        if (blocks == null || node == null || network == null || edges == null || edges.isEmpty()) {
            return;
        }
        MarkingSurfaceIndex surfaceIndex = MarkingSurfaceIndex.build(
            blocks, generator, edgeResults, edges, true);
        Set<String> participants = new HashSet<>();
        for (RoadEdge edge : edges) {
            participants.add(edge.getId());
        }
        participants.add(""); // Authored plaza surface is represented by the junction carrier.
        Set<String> permitted = Set.copyOf(participants);
        blocks.getSolids().setOverlayDesign(primitive -> {
            BlockPos pos = generator.toBlockPos(primitive.planPoint(), primitive.elevation());
            String material = primitive.materialId() != null ? primitive.materialId()
                : generator.pipelineHost().resolveBlockId(com.plot.plugin.road.pipeline.corridor.JunctionMaterialPolicy
                    .resolveMarkingMaterial(node, network, generator.getConfig()));
            if (material == null || material.isBlank()) {
                return null;
            }
            // Credential minting must follow the actual pavement host (incl. SHOULDER/SIDEWALK).
            // Placement rules may still use ROAD_ONLY/CROSSWALK_TRAVEL; auth cannot.
            var surface = surfaceIndex.find(new ColumnKey(pos.getX(), pos.getZ()),
                SurfaceRule.OVERLAY_HOST, pos.getY(), null).orElse(null);
            if (surface != null && surface.y() == pos.getY()) {
                String target = surface.junctionAuthority() ? ""
                    : surface.ownerEdgeIds().stream().sorted().findFirst().orElse("");
                if (!permitted.contains(target)) {
                    return null;
                }
                return new com.plot.plugin.road.pipeline.corridor.SurfaceOverlayAuthorization(
                    pos, primitive.layer(), material, "junction:" + node.getId(),
                    surface.layer(), target, permitted);
            }
            // Host index miss (e.g. edge-first sidewalk claim not yet in junction evidence):
            // bind to plaza carrier "" so retargetedTo may rebind among permitted participants only.
            return new com.plot.plugin.road.pipeline.corridor.SurfaceOverlayAuthorization(
                pos, primitive.layer(), material, "junction:" + node.getId(),
                com.plot.plugin.road.solid.RoadSolidLayer.ROAD, "", permitted);
        });
        generateMarkings(blocks, node, network, edges, junctionPolygon, junctionY, surfaceIndex, true);
    }

    /**
     * Test / legacy geometric entry — non-strict unless pavement evidence happens to exist.
     * Production callers must use {@link #generateJunctionMarkings}.
     */
    public void generateMarkings(
            JunctionBlocks blocks,
            RoadNode node,
            RoadNetwork network,
            List<RoadEdge> edges,
            List<Vec2d> junctionPolygon,
            int junctionY) {
        MarkingSurfaceIndex surfaceIndex = MarkingSurfaceIndex.build(
            blocks, generator, null, edges, false);
        generateMarkings(blocks, node, network, edges, junctionPolygon, junctionY, surfaceIndex, false);
    }

    private void generateMarkings(
            JunctionBlocks blocks,
            RoadNode node,
            RoadNetwork network,
            List<RoadEdge> edges,
            List<Vec2d> junctionPolygon,
            int junctionY,
            MarkingSurfaceIndex surfaceIndex,
            boolean includeStops) {
        if (blocks == null || node == null || network == null || edges == null || edges.isEmpty()) {
            return;
        }

        int junctionDegree = edges.size();
        Vec2d center = node.getPosition();
        double scale = canvasUnitsPerBlock(network, edges);
        double junctionRadius = RoadJunctionGeometry.resolveEffectiveJunctionRadius(
            edges,
            nodeHardSurfaceHalfWidth(network, node, scale),
            node.getEffectivePlazaRadius(RoadJunctionGeometry.DEFAULT_JUNCTION_RADIUS) * scale
        );
        double cornerRadius = JunctionCornerRadius.resolve(node, network, generator.getConfig()) * scale;
        double markingOrbit = markingOrbitRadius(junctionRadius, cornerRadius);
        MarkingSurfaceIndex index = surfaceIndex != null
            ? surfaceIndex
            : MarkingSurfaceIndex.build(blocks, generator, null, edges, false);

        boolean anySidewalk = edges.stream().anyMatch(edge ->
            RoadModelUtils.resolveCrossSectionAtNode(network, edge, node.getId(), generator.getConfig())
                .includeSidewalk);

        List<ApproachGeometry> approaches = buildApproachGeometries(node, edges, network);
        List<ApproachGeometry> railApproaches = new ArrayList<>();
        List<ApproachGeometry> highwayApproaches = new ArrayList<>();
        Map<String, ApproachSampleContext> sampleContexts = new HashMap<>();
        for (ApproachGeometry approach : approaches) {
            RoadEdge edge = approach.edge();
            if (approach.outward().lengthSquared() < 1e-12) {
                continue;
            }
            ApproachSampleContext ctx = ApproachSampleContext.build(
                network, edge, node.getId(), junctionRadius, scale, generator);
            if (ctx != null) {
                sampleContexts.put(edge.getId(), ctx);
            }
            ResolvedCrossSection nodeSection = RoadModelUtils.resolveCrossSectionAtNode(
                network, edge, node.getId(), generator.getConfig());
            if (nodeSection.centerLineStyle == CenterLineStyle.RAIL) {
                railApproaches.add(approach);
                generateContinuedRailApproach(
                    blocks, edge, node.getId(), junctionPolygon, junctionY, junctionRadius, nodeSection,
                    network, scale, sampleContexts.get(edge.getId()), index);
            }
            highwayApproaches.add(approach);
        }
        placeRailwayTurnoutMarkers(
            blocks, node, network, center, junctionY, junctionRadius, railApproaches, scale, index);
        Set<BlockPos> reservedVoxels = markingOccupancy(blocks);
        if (includeStops) {
            generateStopLines(blocks, node, network, edges, junctionY, index, reservedVoxels);
        }
        highwayApproaches.sort(Comparator.comparing(
            a -> a.edge().getId() != null ? a.edge().getId() : "",
            String::compareTo));

        for (ApproachGeometry approach : highwayApproaches) {
            RoadEdge edge = approach.edge();
            ApproachSampleContext ctx = sampleContexts.get(edge.getId());
            boolean autoCrosswalk = RoadModelUtils.resolveCrossSectionAtNode(
                network, edge, node.getId(), generator.getConfig()).includeSidewalk || (junctionDegree >= 3 && anySidewalk);
            if (node.getCrosswalks().resolve(autoCrosswalk)) {
                generateCrosswalk(
                    blocks, edge, markingOrbit, junctionY, scale,
                    index, reservedVoxels, ctx);
            }
        }
        for (ApproachGeometry approach : highwayApproaches) {
            RoadEdge edge = approach.edge();
            if (node.getContinuedMarkings().resolve(false)) {
                generateContinuedMarkings(
                    blocks, edge, node.getId(), junctionPolygon, junctionY, junctionRadius,
                    network, scale, index, reservedVoxels, sampleContexts.get(edge.getId()));
            }
        }
        for (ApproachGeometry approach : highwayApproaches) {
            if (!node.getTurnArrows().resolve(junctionDegree >= 3)) {
                continue;
            }
            TurnOptions turns = resolveTurnOptions(approach, approaches);
            generateTurnArrows(
                blocks, network, approach.edge(), node.getId(), approach.outward(), markingOrbit,
                junctionY, turns, scale, index, reservedVoxels, sampleContexts.get(approach.edge().getId()), edges);
        }
    }

    private Set<BlockPos> markingOccupancy(JunctionBlocks blocks) {
        Set<BlockPos> occupied = new HashSet<>();
        for (var primitive : blocks.getSolids().primitives()) {
            if (primitive.layer() == RoadSolidLayer.MARKING) {
                occupied.add(generator.toBlockPos(primitive.planPoint(), primitive.elevation()));
            }
        }
        return occupied;
    }

    /**
     * 立交上层铁路：在桥面标高贯通轨枕+铁轨，避免被下层广场切断轨面高程。
     */
    public void generateElevatedRailwayContinuation(
            JunctionBlocks blocks,
            RoadNode node,
            RoadNetwork network,
            List<RoadEdge> elevatedEdges,
            int elevatedDeckY) {
        generateElevatedRailwayContinuation(blocks, node, network, elevatedEdges, elevatedDeckY, null);
    }

    /**
     * JFB04: when {@code edgeResults} is available, resolve elevated rail/sleeper Y from the actual
     * evidenced upper-road pavement so rails follow bridge-head ramps instead of floating at fixed deck Y.
     */
    public void generateElevatedRailwayContinuation(
            JunctionBlocks blocks,
            RoadNode node,
            RoadNetwork network,
            List<RoadEdge> elevatedEdges,
            int elevatedDeckY,
            Map<String, RoadGenerationResult> edgeResults) {
        if (blocks == null || node == null || network == null
                || elevatedEdges == null || elevatedEdges.isEmpty()) {
            return;
        }
        MarkingSurfaceIndex elevatedSurfaceIndex = edgeResults != null
            ? MarkingSurfaceIndex.build(null, generator, edgeResults, elevatedEdges, true)
            : null;
        double scale = canvasUnitsPerBlock(network, elevatedEdges);
        double junctionRadius = RoadJunctionGeometry.resolveEffectiveJunctionRadius(
            elevatedEdges,
            nodeHardSurfaceHalfWidth(network, node, scale),
            node.getEffectivePlazaRadius(RoadJunctionGeometry.DEFAULT_JUNCTION_RADIUS) * scale);
        Vec2d center = node.getPosition();
        List<ApproachGeometry> railApproaches = new ArrayList<>();
        for (ApproachGeometry approach : buildApproachGeometries(node, elevatedEdges, network)) {
            ResolvedCrossSection crossSection = RoadModelUtils.resolveCrossSectionAtNode(
                network, approach.edge(), node.getId(), generator.getConfig());
            if (crossSection.centerLineStyle != CenterLineStyle.RAIL) {
                continue;
            }
            railApproaches.add(approach);
            List<Vec2d> inward = extractInwardApproach(
                approach, node.getId(), network, junctionRadius);
            if (inward.size() < 2) {
                continue;
            }
            ApproachSampleContext railCtx = ApproachSampleContext.build(
                network, approach.edge(), node.getId(), junctionRadius, scale, generator);
            placeElevatedRailStrip(
                blocks, inward, elevatedDeckY, crossSection, scale, railCtx, elevatedSurfaceIndex);
        }
        if (railApproaches.size() < 2) {
            return;
        }
        List<Vec2d> outwards = new ArrayList<>(railApproaches.size());
        for (ApproachGeometry approach : railApproaches) {
            outwards.add(approach.outward());
        }
        var through = RoadRailwayTurnout.resolveThroughPairIndices(outwards);
        if (through.isEmpty()) {
            // 无对向时仍保证岔心有轨，衔接两侧进口端点（JFB02：需至少一侧进口在中心处具备铁路授权）
            boolean centerAuthorized = railApproaches.stream().anyMatch(approach -> {
                ApproachSampleContext ctx = ApproachSampleContext.build(
                    network, approach.edge(), node.getId(), junctionRadius, scale, generator);
                return ctx != null && ctx.isRailVoxel(center);
            });
            if (centerAuthorized) {
                Optional<Integer> bedY = resolveJunctionRailBedY(
                    center, elevatedDeckY, elevatedSurfaceIndex, null);
                bedY.ifPresent(integer -> blocks.getSolids().add(
                        center,
                        integer + 1,
                        RoadSolidLayer.MARKING,
                        "minecraft:rail",
                        RoadRailwayTurnout.PRIORITY_THROUGH_CONNECT));
            }
            return;
        }
        int[] pair = through.get();
        ApproachGeometry armA = railApproaches.get(pair[0]);
        ApproachGeometry armB = railApproaches.get(pair[1]);
        ResolvedCrossSection csA = RoadModelUtils.resolveCrossSectionAtNode(
            network, armA.edge(), node.getId(), generator.getConfig());
        ResolvedCrossSection csB = RoadModelUtils.resolveCrossSectionAtNode(
            network, armB.edge(), node.getId(), generator.getConfig());
        ApproachSampleContext ctxA = ApproachSampleContext.build(
            network, armA.edge(), node.getId(), junctionRadius, scale, generator);
        ApproachSampleContext ctxB = ApproachSampleContext.build(
            network, armB.edge(), node.getId(), junctionRadius, scale, generator);
        List<Vec2d> offsetA = offsetContinuousRailPath(
            extractInwardApproach(armA, node.getId(), network, junctionRadius), csA, scale, ctxA);
        List<Vec2d> offsetB = offsetContinuousRailPath(
            extractInwardApproach(armB, node.getId(), network, junctionRadius), csB, scale, ctxB);
        if (offsetA.size() < 2 || offsetB.size() < 2) {
            return;
        }
        Vec2d join = throughJoinPoint(offsetA, offsetB, center);
        // RLB01: through path follows offset rail trajectories, then world-space ortho.
        List<Vec2d> throughPath = keepThroughRailVoxels(
            densifyOrthogonal(
                RoadRailwayTurnout.densifyThroughPath(offsetA, offsetB, join, scale), scale),
            ctxA, ctxB, center, junctionRadius);
        String railId = RoadMarkingGenerator.resolveRailBlockId(csA.markingMaterial);
        for (Vec2d point : throughPath) {
            Optional<Integer> bedY = resolveJunctionRailBedY(
                point, elevatedDeckY, elevatedSurfaceIndex, null);
            if (bedY.isEmpty()) {
                continue;
            }
            blocks.getSolids().add(
                point,
                bedY.get(),
                RoadSolidLayer.MARKING,
                RoadMarkingGenerator.RAIL_SLEEPER_MATERIAL,
                RoadRailwayTurnout.PRIORITY_APPROACH_RAIL);
            blocks.getSolids().add(
                point,
                bedY.get() + 1,
                RoadSolidLayer.MARKING,
                railId,
                RoadRailwayTurnout.PRIORITY_THROUGH_CONNECT);
        }
    }

    private void placeElevatedRailStrip(
            JunctionBlocks blocks,
            List<Vec2d> inward,
            int elevatedDeckY,
            ResolvedCrossSection crossSection,
            double unitsPerBlock,
            ApproachSampleContext sampleContext,
            MarkingSurfaceIndex elevatedSurfaceIndex) {
        String railId = RoadMarkingGenerator.resolveRailBlockId(crossSection.markingMaterial);
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        List<Vec2d> path = keepAuthorizedRailVoxels(
            densifyOrthogonal(
                offsetContinuousRailPath(inward, crossSection, scale, sampleContext), scale),
            sampleContext);
        if (path.size() < 2) {
            return;
        }
        for (int i = 0; i < path.size(); i++) {
            Vec2d point = path.get(i);
            Optional<Integer> bedY = resolveJunctionRailBedY(
                point, elevatedDeckY, elevatedSurfaceIndex, null);
            if (bedY.isEmpty()) {
                continue;
            }
            String placedRail = railMaterialForPathIndex(path, i, railId);
            blocks.getSolids().add(
                point,
                bedY.get(),
                RoadSolidLayer.MARKING,
                RoadMarkingGenerator.RAIL_SLEEPER_MATERIAL,
                RoadRailwayTurnout.PRIORITY_APPROACH_RAIL);
            blocks.getSolids().add(
                point,
                bedY.get() + 1,
                RoadSolidLayer.MARKING,
                placedRail,
                RoadRailwayTurnout.PRIORITY_APPROACH_RAIL);
        }
    }

    /**
     * 三路及以上铁路进口：直股连通骨架（普通轨）；装饰模式另加动力/探测标记。
     * 无足够对向进口时不强制选直股，仅保留各进口延续轨。
     */
    private void placeRailwayTurnoutMarkers(
            JunctionBlocks blocks,
            RoadNode node,
            RoadNetwork network,
            Vec2d center,
            int junctionY,
            double junctionRadius,
            List<ApproachGeometry> railApproaches,
            double unitsPerBlock,
            MarkingSurfaceIndex surfaceIndex) {
        if (railApproaches.size() < 3) {
            return;
        }
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;

        List<Vec2d> outwards = new ArrayList<>(railApproaches.size());
        for (ApproachGeometry approach : railApproaches) {
            outwards.add(approach.outward());
        }
        var through = RoadRailwayTurnout.resolveThroughPairIndices(outwards);
        if (through.isEmpty()) {
            return;
        }
        int[] pair = through.get();
        ApproachGeometry armA = railApproaches.get(pair[0]);
        ApproachGeometry armB = railApproaches.get(pair[1]);
        ResolvedCrossSection csA = RoadModelUtils.resolveCrossSectionAtNode(
            network, armA.edge(), node.getId(), generator.getConfig());
        ResolvedCrossSection csB = RoadModelUtils.resolveCrossSectionAtNode(
            network, armB.edge(), node.getId(), generator.getConfig());
        ApproachSampleContext ctxA = ApproachSampleContext.build(
            network, armA.edge(), node.getId(), junctionRadius, scale, generator);
        ApproachSampleContext ctxB = ApproachSampleContext.build(
            network, armB.edge(), node.getId(), junctionRadius, scale, generator);
        List<Vec2d> offsetA = offsetContinuousRailPath(
            extractInwardApproach(armA, node.getId(), network, junctionRadius), csA, scale, ctxA);
        List<Vec2d> offsetB = offsetContinuousRailPath(
            extractInwardApproach(armB, node.getId(), network, junctionRadius), csB, scale, ctxB);
        if (offsetA.size() < 2 || offsetB.size() < 2) {
            return;
        }
        Vec2d join = throughJoinPoint(offsetA, offsetB, center);
        List<Vec2d> throughPath = keepThroughRailVoxels(
            densifyOrthogonal(
                RoadRailwayTurnout.densifyThroughPath(offsetA, offsetB, join, scale), scale),
            ctxA, ctxB, center, junctionRadius);
        String ownerEdgeId = armA.edge() != null ? armA.edge().getId() : null;

        // 1) 直股连通骨架：普通铁轨贯穿岔心（装饰/可通行模式均保留）。RLD03: bed evidence required.
        for (Vec2d point : throughPath) {
            if (!RoadRailwayTurnout.inThroughPowerBand(point, center, junctionRadius)
                    && point.distanceSquared(center) > 1e-6) {
                continue;
            }
            Optional<Integer> bedY = resolveJunctionRailBedY(
                point, junctionY, surfaceIndex, ownerEdgeId);
            if (bedY.isEmpty()) {
                continue;
            }
            blocks.getSolids().add(
                point,
                bedY.get() + 1,
                RoadSolidLayer.MARKING,
                "minecraft:rail",
                RoadRailwayTurnout.PRIORITY_THROUGH_CONNECT);
        }

        if (!node.getRailwayJunctionMode().placesDecorMarkers()) {
            // 可通行优先：不加动力/探测装饰，避免覆盖直股 shape
            return;
        }

        // 2) 装饰动力轨：离开岔心的直股段可见标记；岔心保留普通轨供支线汇合。
        for (Vec2d point : throughPath) {
            if (!RoadRailwayTurnout.inPoweredDecorBand(point, center, junctionRadius)) {
                continue;
            }
            Optional<Integer> bedY = resolveJunctionRailBedY(
                point, junctionY, surfaceIndex, ownerEdgeId);
            if (bedY.isEmpty()) {
                continue;
            }
            blocks.getSolids().add(
                point,
                bedY.get() + 1,
                RoadSolidLayer.MARKING,
                "minecraft:powered_rail",
                RoadRailwayTurnout.PRIORITY_POWERED_DECOR);
        }

        // 3) 探测轨标记在岔心外侧一世界格，避免占住汇合点破坏支线接入。
        RoadRailwayTurnout.detectorMarkPosition(center, armA.outward(), armB.outward(), scale)
            .ifPresent(mark -> {
                if (!isThroughRailVoxelAuthorized(mark, ctxA, ctxB, center, junctionRadius)) {
                    return;
                }
                Optional<Integer> bedY = resolveJunctionRailBedY(
                    mark, junctionY, surfaceIndex, ownerEdgeId);
                if (bedY.isEmpty()) {
                    return;
                }
                blocks.getSolids().add(
                    mark,
                    bedY.get() + 1,
                    RoadSolidLayer.MARKING,
                    "minecraft:detector_rail",
                    RoadRailwayTurnout.PRIORITY_DETECTOR_MARK);
            });
    }

    /** RLD03: at-grade turnout rails require evidenced ROAD pavement; skip if missing. */
    private Optional<Integer> resolveJunctionRailBedY(
            Vec2d point,
            int junctionY,
            MarkingSurfaceIndex surfaceIndex,
            String ownerEdgeId) {
        if (point == null) {
            return Optional.empty();
        }
        if (surfaceIndex == null) {
            return Optional.of(junctionY);
        }
        Optional<MarkingSurface> bed = surfaceIndex.find(
            worldColumn(point), SurfaceRule.ROAD_ONLY, junctionY, ownerEdgeId);
        if (surfaceIndex.strict() && bed.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(bed.map(MarkingSurface::y).orElse(junctionY));
    }

    private static List<Vec2d> extractInwardApproach(
            ApproachGeometry approach,
            String nodeId,
            RoadNetwork network,
            double junctionRadius) {
        List<Vec2d> centerline = RoadPlanGeometry.resolveEdgeCenterline(network, approach.edge());
        List<Vec2d> outward = RoadJunctionGeometry.extractApproachCenterline(
            centerline, approach.edge(), nodeId, junctionRadius * 1.35);
        if (outward.size() < 2) {
            return List.of();
        }
        List<Vec2d> inward = new ArrayList<>(outward);
        Collections.reverse(inward);
        return inward;
    }

    private static List<ApproachGeometry> buildApproachGeometries(
            RoadNode node,
            List<RoadEdge> edges,
            RoadNetwork network) {
        var centerlineResolver = RoadJunctionCenterlineResolver.forNetwork(network);
        List<ApproachGeometry> approaches = new ArrayList<>(edges.size());
        for (RoadEdge edge : edges) {
            List<Vec2d> centerline = centerlineResolver.apply(edge);
            Vec2d outward = RoadJunctionGeometry.computeApproachDirection(centerline, edge, node.getId());
            if (outward.lengthSquared() < 1e-12) {
                continue;
            }
            approaches.add(new ApproachGeometry(edge, outward.normalize()));
        }
        return approaches;
    }

    /**
     * 根据当前进口与其它出口的相对方位，推断直行/左转/右转是否可用。
     */
    static TurnOptions resolveTurnOptions(ApproachGeometry approach, List<ApproachGeometry> allApproaches) {
        if (approach == null || allApproaches == null || allApproaches.isEmpty()) {
            return TurnOptions.straightOnly();
        }
        // 车辆沿 -outward 驶入路口，再沿其它边的 outward 驶出
        Vec2d travelIn = approach.outward().multiply(-1.0);
        boolean straight = false;
        boolean left = false;
        boolean right = false;
        for (ApproachGeometry other : allApproaches) {
            if (other.edge().getId().equals(approach.edge().getId())) {
                continue;
            }
            Vec2d exit = other.outward();
            double dot = travelIn.x * exit.x + travelIn.y * exit.y;
            double cross = travelIn.x * exit.y - travelIn.y * exit.x;
            if (dot >= STRAIGHT_DOT_THRESHOLD) {
                straight = true;
            } else if (cross >= TURN_CROSS_THRESHOLD) {
                left = true;
            } else if (cross <= -TURN_CROSS_THRESHOLD) {
                right = true;
            } else if (dot > 0) {
                // 锐角斜出：偏向直行
                straight = true;
            } else if (cross > 0) {
                left = true;
            } else {
                right = true;
            }
        }
        if (!straight && !left && !right) {
            return TurnOptions.straightOnly();
        }
        return new TurnOptions(straight, left, right);
    }

    private void generateContinuedRailApproach(
            JunctionBlocks blocks,
            RoadEdge edge,
            String nodeId,
            List<Vec2d> junctionPolygon,
            int junctionY,
            double junctionRadius,
            ResolvedCrossSection crossSection,
            RoadNetwork network,
            double unitsPerBlock,
            ApproachSampleContext sampleContext,
            MarkingSurfaceIndex surfaceIndex) {
        List<Vec2d> centerline = RoadPlanGeometry.resolveEdgeCenterline(network, edge);
        List<Vec2d> outward = RoadJunctionGeometry.extractApproachCenterline(
            centerline, edge, nodeId, junctionRadius * 1.35);
        if (outward.size() < 2) {
            return;
        }
        ApproachSampleContext ctx = sampleContext != null
            ? sampleContext
            : ApproachSampleContext.build(network, edge, nodeId, junctionRadius, unitsPerBlock, generator);
        List<Vec2d> inward = new ArrayList<>(outward);
        Collections.reverse(inward);
        generateContinuedRails(
            blocks, inward, junctionPolygon, junctionY, crossSection, unitsPerBlock,
            ctx, surfaceIndex, edge.getId());
    }

    private void generateContinuedMarkings(
            JunctionBlocks blocks,
            RoadEdge edge,
            String nodeId,
            List<Vec2d> junctionPolygon,
            int junctionY,
            double junctionRadius,
            RoadNetwork network,
            double unitsPerBlock,
            MarkingSurfaceIndex surfaceIndex,
            Set<BlockPos> reservedVoxels,
            ApproachSampleContext sampleContext) {
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        ApproachSampleContext ctx = sampleContext != null
            ? sampleContext
            : ApproachSampleContext.build(network, edge, nodeId, junctionRadius, scale, generator);
        if (ctx == null || ctx.outward().size() < 2) {
            return;
        }
        List<Vec2d> outward = densifyPolyline(ctx.outward(), CONTINUED_SAMPLE_STEP_BLOCKS * scale);
        if (outward.size() < 2) {
            return;
        }

        Map<BlockPos, List<RoadMarkingDashResolver.Candidate>> candidates = new LinkedHashMap<>();
        double alongFromNode = 0.0;
        for (int i = 0; i < outward.size(); i++) {
            if (i > 0) {
                alongFromNode += outward.get(i - 1).distance(outward.get(i));
            }
            ApproachStation sample = ctx.sample(alongFromNode);
            if (sample == null) {
                continue;
            }
            ResolvedCrossSection local = sample.crossSection();
            if (local.centerLineStyle == CenterLineStyle.RAIL) {
                continue;
            }
            List<RoadMarkingPasses.Pass> localPasses = RoadMarkingPasses.fromCrossSection(local);
            if (localPasses.isEmpty()) {
                continue;
            }
            double chainageBlocks = ctx.canonicalChainageBlocks(sample.alongFromNode());
            if (!Double.isFinite(chainageBlocks)) {
                continue; // MKD06: fail-closed when canonical station unavailable
            }
            String centerMat = local.markingMaterial != null
                ? local.markingMaterial
                : ResolvedCrossSection.DEFAULT_MARKING_MATERIAL;
            String dividerMat = ResolvedCrossSection.DEFAULT_MARKING_MATERIAL;
            // GMA04: match RoadMarkingGenerator / median — +lateral = pavementLeftNormal, integer cols.
            Vec2d left = sample.pavementLeftNormal();
            Vec2d lateralAxis = left.lengthSquared() > 1e-12 ? left.normalize() : new Vec2d(0, 1);
            for (RoadMarkingPasses.Pass pass : localPasses) {
                int col = (int) Math.floor(pass.offset());
                Vec2d point = sample.center().add(lateralAxis.multiply(col * scale));
                if (junctionPolygon != null
                    && junctionPolygon.size() >= 3
                    && !RoadGeometryUtils.pointInPolygon(point, junctionPolygon)) {
                    continue;
                }
                Optional<MarkingSurface> surface = surfaceIndex.find(
                    worldColumn(point), SurfaceRule.ROAD_ONLY, junctionY, edge.getId());
                int y = surface.map(MarkingSurface::y).orElse(junctionY);
                if (surfaceIndex.strict() && surface.isEmpty()) {
                    continue;
                }
                BlockPos voxel = generator.toBlockPos(point, y);
                if (reservedVoxels != null && reservedVoxels.contains(voxel)) {
                    continue;
                }
                String material = pass.center() ? centerMat : dividerMat;
                candidates.computeIfAbsent(voxel, k -> new ArrayList<>()).add(
                    RoadMarkingDashResolver.candidate(
                        point, y, chainageBlocks, !pass.solid(), pass.center(), material,
                        generator.coordinateTransformer()));
            }
        }
        flushDashCandidates(blocks, candidates, surfaceIndex, edge.getId(), reservedVoxels);
    }

    private void flushDashCandidates(
            JunctionBlocks blocks,
            Map<BlockPos, List<RoadMarkingDashResolver.Candidate>> candidates,
            MarkingSurfaceIndex surfaceIndex,
            String ownerEdgeId,
            Set<BlockPos> reservedVoxels) {
        for (Map.Entry<BlockPos, List<RoadMarkingDashResolver.Candidate>> entry : candidates.entrySet()) {
            Optional<RoadMarkingDashResolver.Decision> decision =
                RoadMarkingDashResolver.resolve(entry.getKey(), entry.getValue());
            if (decision.isEmpty() || decision.get().skipAsGap()) {
                continue;
            }
            RoadMarkingDashResolver.Candidate chosen = decision.get().chosen();
            if (addMarking(
                    blocks, chosen.planPoint(), chosen.y(), chosen.materialId(),
                    SurfaceRule.ROAD_ONLY, surfaceIndex, ownerEdgeId)
                    && reservedVoxels != null) {
                reservedVoxels.add(generator.toBlockPos(chosen.planPoint(), chosen.y()));
            }
        }
    }

    /** Densify a polyline to ~step canvas units so dashed phase has enough samples. */
    static List<Vec2d> densifyPolyline(List<Vec2d> points, double step) {
        if (points == null || points.size() < 2) {
            return points != null ? List.copyOf(points) : List.of();
        }
        double sample = step > 1e-9 ? step : 1.0;
        List<Vec2d> dense = new ArrayList<>();
        dense.add(points.getFirst());
        for (int i = 0; i < points.size() - 1; i++) {
            Vec2d a = points.get(i);
            Vec2d b = points.get(i + 1);
            double len = a.distance(b);
            if (len < 1e-9) {
                continue;
            }
            int n = Math.max(1, (int) Math.ceil(len / sample));
            for (int j = 1; j <= n; j++) {
                dense.add(a.lerp(b, (double) j / n));
            }
        }
        return dense;
    }

    /**
     * 铁路进口：路口广场内延续轨枕 + 铁轨（多路汇合处形成可连通的道岔状轨网）。
     */
    private void generateContinuedRails(
            JunctionBlocks blocks,
            List<Vec2d> inward,
            List<Vec2d> junctionPolygon,
            int junctionY,
            ResolvedCrossSection crossSection,
            double unitsPerBlock,
            ApproachSampleContext sampleContext,
            MarkingSurfaceIndex surfaceIndex,
            String ownerEdgeId) {
        String railId = RoadMarkingGenerator.resolveRailBlockId(crossSection.markingMaterial);
        String sleeperId = RoadMarkingGenerator.RAIL_SLEEPER_MATERIAL;
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        // RLB01 + RLC04: design-direction offset, then world-space ortho + final rail interval.
        List<Vec2d> path = keepAuthorizedRailVoxels(
            densifyOrthogonal(
                offsetContinuousRailPath(inward, crossSection, scale, sampleContext), scale),
            sampleContext);
        if (path.isEmpty()) {
            return;
        }
        for (int i = 0; i < path.size(); i++) {
            Vec2d point = path.get(i);
            boolean inPlaza = junctionPolygon == null
                || junctionPolygon.size() < 3
                || RoadGeometryUtils.pointInPolygon(point, junctionPolygon);
            if (!inPlaza && junctionPolygon != null && junctionPolygon.size() >= 3) {
                continue;
            }
            // RLC05: rail/sleeper Y from evidenced pavement, not a flat junctionY.
            Optional<MarkingSurface> bed = surfaceIndex != null
                ? surfaceIndex.find(worldColumn(point), SurfaceRule.ROAD_ONLY, junctionY, ownerEdgeId)
                : Optional.empty();
            if (surfaceIndex != null && surfaceIndex.strict() && bed.isEmpty()) {
                continue;
            }
            int bedY = bed.map(MarkingSurface::y).orElse(junctionY);
            String placedRail = railMaterialForPathIndex(path, i, railId);
            var local = sampleContext != null ? sampleContext.sampleAtVoxel(point) : null;
            Vec2d sleeperLateral = local != null ? local.pavementLeftNormal()
                : designApproachLateral(inward, null, 0.0);
            for (int lat = -RoadMarkingGenerator.RAIL_SLEEPER_HALF_WIDTH;
                 lat <= RoadMarkingGenerator.RAIL_SLEEPER_HALF_WIDTH;
                 lat++) {
                Vec2d sleeperPoint = lat == 0
                    ? point
                    : point.add(sleeperLateral.multiply(lat * scale));
                if (sampleContext != null && !sampleContext.isRailVoxel(sleeperPoint)) {
                    continue;
                }
                Optional<MarkingSurface> sleeperBed = surfaceIndex != null
                    ? surfaceIndex.find(
                        worldColumn(sleeperPoint), SurfaceRule.ROAD_ONLY, bedY, ownerEdgeId)
                    : Optional.empty();
                if (surfaceIndex != null && surfaceIndex.strict() && sleeperBed.isEmpty()) {
                    continue;
                }
                int sleeperY = sleeperBed.map(MarkingSurface::y).orElse(bedY);
                blocks.getSolids().add(sleeperPoint, sleeperY, RoadSolidLayer.MARKING, sleeperId);
            }
            blocks.getSolids().add(
                point,
                bedY + 1,
                RoadSolidLayer.MARKING,
                placedRail,
                RoadRailwayTurnout.PRIORITY_APPROACH_RAIL);
        }
    }

    /**
     * RLC04: pavement-left from ApproachSampleContext / RoadStationing design direction —
     * not the inward-travel chord, which flips sign across opposing approaches.
     */
    private static Vec2d designApproachLateral(
            List<Vec2d> inward,
            ApproachSampleContext sampleContext,
            double alongFromNode) {
        if (sampleContext != null) {
            ApproachStation sample = sampleContext.sample(Math.max(0.0, alongFromNode));
            if (sample != null && sample.pavementLeftNormal().lengthSquared() > 1e-12) {
                return sample.pavementLeftNormal().normalize();
            }
        }
        if (inward == null || inward.size() < 2) {
            return new Vec2d(1, 0);
        }
        // Fallback: outward chord (far←near on inward path) then left perpendicular.
        Vec2d outward = inward.getFirst().subtract(inward.getLast());
        Vec2d lateral = outward.perpendicular();
        if (lateral.lengthSquared() > 1e-12) {
            return lateral.normalize();
        }
        return new Vec2d(1, 0);
    }

    /** RLB01/RLC04: apply railColumn with design-signed lateral before orthogonalization. */
    private static List<Vec2d> offsetContinuousRailPath(
            List<Vec2d> inward,
            ResolvedCrossSection crossSection,
            double unitsPerBlock,
            ApproachSampleContext sampleContext) {
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        List<Vec2d> dense = densifyPolyline(inward, Math.max(1e-6, scale));
        if (dense.size() < 2) {
            return dense;
        }
        List<Vec2d> offset = new ArrayList<>(dense.size());
        double along = 0.0;
        for (int i = dense.size() - 1; i >= 0; i--) {
            if (i < dense.size() - 1) {
                along += dense.get(i).distance(dense.get(i + 1));
            }
            var sample = sampleContext != null ? sampleContext.sample(along) : null;
            var local = sample != null ? sample.crossSection() : crossSection;
            if (local.centerLineStyle != CenterLineStyle.RAIL) {
                break;
            }
            Vec2d lateral = sample != null ? sample.pavementLeftNormal()
                : designApproachLateral(dense, null, along);
            var point = dense.get(i).add(lateral.multiply(railColumn(local) * scale));
            if (sampleContext != null && !sampleContext.isRailVoxel(point)) {
                break;
            }
            offset.add(point);
        }
        Collections.reverse(offset);
        return offset;
    }

    private static Vec2d throughJoinPoint(List<Vec2d> offsetA, List<Vec2d> offsetB, Vec2d center) {
        if (offsetA != null && !offsetA.isEmpty() && offsetB != null && !offsetB.isEmpty()) {
            Vec2d a = offsetA.getLast();
            Vec2d b = offsetB.getLast();
            return new Vec2d((a.x + b.x) * 0.5, (a.y + b.y) * 0.5);
        }
        return center;
    }

    /** RLD04: keep requested family through solids; PlacementPass performs curve fallback. */
    private String railMaterialForPathIndex(List<Vec2d> path, int index, String requested) {
        return requested;
    }

    private static int railColumn(ResolvedCrossSection crossSection) {
        for (RoadMarkingPasses.Pass pass : RoadMarkingPasses.fromCrossSection(crossSection)) {
            if (pass.center()) {
                return (int) Math.floor(pass.offset());
            }
        }
        return 0;
    }

    /** World-space orthogonal densify; assumes {@code points} already carry railCol offset. */
    private List<Vec2d> densifyOrthogonal(List<Vec2d> points, double unitsPerBlock) {
        if (points == null || points.size() < 2) {
            return points != null ? List.copyOf(points) : List.of();
        }
        List<Vec2d> dense = densifyPolyline(points, Math.max(1e-6, unitsPerBlock));
        var coordinates = generator.coordinateTransformer();
        var snapshot = coordinates != null ? coordinates.captureProjection() : null;
        return com.plot.plugin.road.pipeline.marking.RoadRailWorldPath.densifyCanvasPathInWorldSpace(
            dense,
            coordinates,
            point -> generator.toBlockPos(point, 0),
            snapshot);
    }

    /**
     * JFA01/JFB03: after world-space orthogonalization, drop bridge voxels that leave the rail
     * design interval, bridge diagonal breaks only via authorized alternate corners, and retain
     * the contiguous run connected to the junction (no illegal re-insertion, no orphan fragments).
     */
    private List<Vec2d> keepAuthorizedRailVoxels(
            List<Vec2d> path,
            ApproachSampleContext sampleContext) {
        if (path == null || path.isEmpty()) {
            return List.of();
        }
        if (sampleContext == null) {
            return List.copyOf(path);
        }
        return sanitizeAuthorizedRailPath(path, sampleContext::isRailVoxel, null, true);
    }

    /**
     * JFB02/JFB03: through-path voxels must be authorized by their spatially owning approach
     * (never borrowed from the opposite arm's clamped station 0) and remain 4-adjacent contiguous.
     */
    private List<Vec2d> keepThroughRailVoxels(
            List<Vec2d> path,
            ApproachSampleContext ctxA,
            ApproachSampleContext ctxB,
            Vec2d center,
            double junctionRadius) {
        if (path == null || path.isEmpty()) {
            return List.of();
        }
        return sanitizeAuthorizedRailPath(
            path,
            point -> isThroughRailVoxelAuthorized(point, ctxA, ctxB, center, junctionRadius),
            center,
            false);
    }

    /**
     * JFB02: determine spatial ownership between arm A and arm B before checking local RAIL state,
     * so an ordinary voxel on arm B cannot pass via arm A's clamped node-origin RAIL section.
     */
    private static boolean isThroughRailVoxelAuthorized(
            Vec2d point,
            ApproachSampleContext ctxA,
            ApproachSampleContext ctxB,
            Vec2d center,
            double junctionRadius) {
        if (point == null) {
            return false;
        }
        if (ctxA == null && ctxB == null) {
            return RoadRailwayTurnout.inThroughPowerBand(point, center, junctionRadius)
                || (center != null && point.distanceSquared(center) <= 1e-6);
        }
        if (ctxA != null && ctxB == null) {
            return ctxA.isRailVoxel(point);
        }
        if (ctxA == null) {
            return ctxB.isRailVoxel(point);
        }
        double distSqA = ctxA.distanceSquaredToApproachVoxel(point);
        double distSqB = ctxB.distanceSquaredToApproachVoxel(point);
        if (distSqA + 1e-6 < distSqB) {
            return ctxA.isRailVoxel(point);
        }
        if (distSqB + 1e-6 < distSqA) {
            return ctxB.isRailVoxel(point);
        }
        // Equidistant seam / junction center: both owning approaches must allow RAIL here.
        return ctxA.isRailVoxel(point) && ctxB.isRailVoxel(point);
    }

    /**
     * JFB03: keep only authorized voxels while preserving 4-adjacent continuity:
     * 1) If removing an illegal corner leaves two diagonally adjacent authorized cells,
     *    try the alternate shared orthogonal corner — only if that corner is also authorized.
     * 2) If any non-adjacent gap remains, keep the single contiguous run anchored at the junction
     *    so no disconnected rail fragment survives outside the termination boundary.
     */
    private List<Vec2d> sanitizeAuthorizedRailPath(
            List<Vec2d> path,
            Predicate<Vec2d> authorized,
            Vec2d anchorCenter,
            boolean keepTailOnSplit) {
        var coordinates = generator.coordinateTransformer();
        var snapshot = coordinates != null ? coordinates.captureProjection() : null;
        List<Vec2d> repaired = new ArrayList<>(path.size());
        BlockPos prevCol = null;
        Vec2d prevPoint = null;
        for (Vec2d point : path) {
            if (point == null || !authorized.test(point)) {
                continue;
            }
            BlockPos col = generator.toBlockPos(point, 0);
            if (prevCol != null) {
                int dx = col.getX() - prevCol.getX();
                int dz = col.getZ() - prevCol.getZ();
                if (dx == 0 && dz == 0) {
                    repaired.set(repaired.size() - 1, point);
                    prevPoint = point;
                    continue;
                }
                if (Math.abs(dx) == 1 && Math.abs(dz) == 1) {
                    Vec2d seed = prevPoint.lerp(point, 0.5);
                    Optional<Vec2d> alt = findAuthorizedCorner(
                        prevCol.getX(), col.getZ(), col.getX(), prevCol.getZ(),
                        seed, coordinates, snapshot, authorized);
                    if (alt.isPresent()) {
                        repaired.add(alt.get());
                    }
                }
            }
            repaired.add(point);
            prevCol = col;
            prevPoint = point;
        }
        if (repaired.size() <= 1) {
            return repaired;
        }
        List<List<Vec2d>> runs = new ArrayList<>();
        List<Vec2d> current = new ArrayList<>();
        BlockPos last = null;
        for (Vec2d point : repaired) {
            BlockPos col = generator.toBlockPos(point, 0);
            if (last != null) {
                int manhattan = Math.abs(col.getX() - last.getX()) + Math.abs(col.getZ() - last.getZ());
                if (manhattan > 1) {
                    runs.add(current);
                    current = new ArrayList<>();
                }
            }
            current.add(point);
            last = col;
        }
        if (!current.isEmpty()) {
            runs.add(current);
        }
        if (runs.size() == 1) {
            return runs.getFirst();
        }
        if (keepTailOnSplit || anchorCenter == null) {
            return runs.getLast();
        }
        List<Vec2d> bestRun = runs.getFirst();
        double bestDistSq = Double.POSITIVE_INFINITY;
        for (List<Vec2d> run : runs) {
            double runMin = Double.POSITIVE_INFINITY;
            for (Vec2d point : run) {
                runMin = Math.min(runMin, point.distanceSquared(anchorCenter));
            }
            if (runMin < bestDistSq) {
                bestDistSq = runMin;
                bestRun = run;
            }
        }
        return bestRun;
    }

    private Optional<Vec2d> findAuthorizedCorner(
            int x1,
            int z1,
            int x2,
            int z2,
            Vec2d seed,
            com.plot.api.world.ICoordinateService coordinates,
            com.plot.api.world.WorldProjectionSnapshot snapshot,
            Predicate<Vec2d> authorized) {
        Optional<Vec2d> first = com.plot.plugin.road.pipeline.marking.RoadRailWorldPath.canvasForWorldColumn(
            x1, z1, coordinates, p -> generator.toBlockPos(p, 0), seed, snapshot);
        if (first.isPresent() && authorized.test(first.get())) {
            return first;
        }
        Optional<Vec2d> second = com.plot.plugin.road.pipeline.marking.RoadRailWorldPath.canvasForWorldColumn(
            x2, z2, coordinates, p -> generator.toBlockPos(p, 0), seed, snapshot);
        if (second.isPresent() && authorized.test(second.get())) {
            return second;
        }
        return Optional.empty();
    }

    private void generateCrosswalk(
            JunctionBlocks blocks,
            RoadEdge edge,
            double markingOrbit,
            int junctionY,
            double unitsPerBlock,
            MarkingSurfaceIndex surfaceIndex,
            Set<BlockPos> reservedVoxels,
            ApproachSampleContext sampleContext) {
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        double centerAlong = markingOrbit * CROSSWALK_INSET_RATIO;
        for (int stripe = 0; stripe < CROSSWALK_STRIPE_COUNT; stripe++) {
            double stripeAlong = centerAlong
                + (stripe - (CROSSWALK_STRIPE_COUNT - 1) / 2.0) * CROSSWALK_STRIPE_PITCH_BLOCKS * scale;
            ApproachStation sample = sampleContext != null ? sampleContext.sampleFacility(stripeAlong) : null;
            if (sample == null) {
                continue;
            }
            ResolvedCrossSection cs = sample.crossSection();
            if (cs.centerLineStyle == CenterLineStyle.RAIL) {
                continue;
            }
            int roadMin = RoadDimensionUtils.minLateralOffset(cs.carriagewayWidth);
            int roadMax = RoadDimensionUtils.maxLateralOffset(cs.carriagewayWidth);
            int outerTravel = (cs.includeShoulder ? Math.max(0, cs.shoulderWidth) : 0)
                + (cs.includeBikeLane ? Math.max(0, cs.bikeLaneWidth) : 0);
            int minLat = roadMin - outerTravel;
            int maxLat = roadMax + outerTravel;
            for (int lateral = minLat; lateral <= maxLat; lateral++) {
                Vec2d point = sample.center().add(sample.pavementLeftNormal().multiply(lateral * scale));
                if (!sampleContext.containsFacilityVoxel(point)) {
                    continue;
                }
                // JFA03: each final voxel decides local rail/ordinary state.
                if (sampleContext.sampleAtVoxel(point).crossSection().centerLineStyle
                        == CenterLineStyle.RAIL) {
                    continue;
                }
                Optional<MarkingSurface> surface = surfaceIndex.find(
                    worldColumn(point), SurfaceRule.CROSSWALK_TRAVEL, junctionY, edge.getId());
                int y = surface.map(MarkingSurface::y).orElse(junctionY);
                if (reservedVoxels.contains(generator.toBlockPos(point, y))) {
                    continue;
                }
                if (addMarking(
                        blocks, point, junctionY, null, SurfaceRule.CROSSWALK_TRAVEL,
                        surfaceIndex, edge.getId())) {
                    reservedVoxels.add(generator.toBlockPos(point, y));
                }
            }
        }
    }

    private void generateTurnArrows(
            JunctionBlocks blocks,
            RoadNetwork network,
            RoadEdge edge,
            String nodeId,
            Vec2d outward,
            double markingOrbit,
            int junctionY,
            TurnOptions turns,
            double unitsPerBlock,
            MarkingSurfaceIndex surfaceIndex,
            Set<BlockPos> reservedVoxels,
            ApproachSampleContext sampleContext,
            List<RoadEdge> participants) {
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        var node = network.getNode(nodeId);
        double stop = stopLineAlong(network, node, edge, markingOrbit, scale, participants);
        double arrowAlong = Math.max(markingOrbit * ARROW_OUTSET_RATIO,
            stop > markingOrbit * STOP_LINE_INSET_RATIO
                && node.getStopLines().resolve(participants.size() >= 3) ? stop + 3.0 * scale : 0.0);
        ApproachStation sample = sampleContext != null ? sampleContext.sampleFacility(arrowAlong) : null;
        if (sample == null || sample.crossSection().centerLineStyle == CenterLineStyle.RAIL) {
            return;
        }
        ResolvedCrossSection crossSection = sample.crossSection();
        Vec2d pavementLeft = sample.pavementLeftNormal();

        List<TurnKind> kinds = new ArrayList<>(3);
        if (turns.straight()) {
            kinds.add(TurnKind.STRAIGHT);
        }
        if (turns.left()) {
            kinds.add(TurnKind.LEFT);
        }
        if (turns.right()) {
            kinds.add(TurnKind.RIGHT);
        }
        if (kinds.isEmpty()) {
            kinds.add(TurnKind.STRAIGHT);
        }

        int roadMin = RoadDimensionUtils.minLateralOffset(crossSection.carriagewayWidth);
        int roadMax = RoadDimensionUtils.maxLateralOffset(crossSection.carriagewayWidth);
        double carriagewaySpan = (roadMax - roadMin + 1) * scale;
        double spacing = ARROW_SPACING_BLOCKS * scale;
        int maxArrows = Math.max(1, (int) Math.floor((carriagewaySpan + 1e-9) / Math.max(spacing, 1e-9)));

        List<TurnKind> preferred = List.of(TurnKind.STRAIGHT, TurnKind.LEFT, TurnKind.RIGHT);
        for (int count = Math.min(kinds.size(), maxArrows); count >= 1; count--) {
            List<TurnKind> attempt = new ArrayList<>(count);
            for (TurnKind preferredKind : preferred) {
                if (kinds.contains(preferredKind) && attempt.size() < count) {
                    attempt.add(preferredKind);
                }
            }
            if (attempt.isEmpty()) {
                continue;
            }
            double startOffset = -((attempt.size() - 1) * spacing) / 2.0;
            List<List<Vec2d>> glyphs = new ArrayList<>();
            boolean fits = true;
            Set<BlockPos> glyphVoxels = new HashSet<>();
            for (int i = 0; i < attempt.size(); i++) {
                double lateralCanvas = startOffset + i * spacing;
                double lateralBlocks = lateralCanvas / scale;
                if (lateralBlocks < roadMin - 0.5 || lateralBlocks > roadMax + 0.5) {
                    fits = false;
                    break;
                }
                Vec2d origin = sample.center().add(pavementLeft.multiply(lateralCanvas));
                Vec2d localOut = sample.tangentOutward();
                Vec2d localTravelLeft = localOut.multiply(-1.0).perpendicular();
                List<Vec2d> glyph = arrowGlyphPoints(origin, localOut, localTravelLeft, attempt.get(i), scale);
                Set<BlockPos> thisArrow = new LinkedHashSet<>();
                for (Vec2d point : glyph) {
                    Optional<MarkingSurface> surface = surfaceIndex.find(
                        worldColumn(point), SurfaceRule.ARROW_ROAD, junctionY, edge.getId());
                    int y = surface.map(MarkingSurface::y).orElse(junctionY);
                    BlockPos voxel = generator.toBlockPos(point, y);
                    thisArrow.add(voxel);
                    if (!sampleContext.containsFacilityVoxel(point)
                            || reservedVoxels.contains(voxel) || glyphVoxels.contains(voxel)) {
                        fits = false;
                        break;
                    }
                    // JFA03: reject whole arrow if any voxel lands on rail / off facility.
                    var local = sampleContext.sampleAtVoxel(point);
                    if (local.crossSection().centerLineStyle == CenterLineStyle.RAIL) {
                        fits = false;
                        break;
                    }
                    Vec2d delta = point.subtract(sample.center());
                    double lat = delta.dot(pavementLeft) / scale;
                    if (lat < roadMin - 0.75 || lat > roadMax + 0.75) {
                        fits = false;
                        break;
                    }
                    if (surfaceIndex.strict() && surface.isEmpty()) {
                        fits = false;
                        break;
                    }
                }
                if (!fits) {
                    break;
                }
                glyphVoxels.addAll(thisArrow);
                glyphs.add(glyph);
            }
            if (!fits) {
                continue;
            }
            for (List<Vec2d> glyph : glyphs) {
                for (Vec2d point : glyph) {
                    Optional<MarkingSurface> surface = surfaceIndex.find(
                        worldColumn(point), SurfaceRule.ARROW_ROAD, junctionY, edge.getId());
                    int y = surface.map(MarkingSurface::y).orElse(junctionY);
                    if (addMarking(
                            blocks, point, junctionY, null, SurfaceRule.ARROW_ROAD,
                            surfaceIndex, edge.getId())) {
                        reservedVoxels.add(generator.toBlockPos(point, y));
                    }
                }
            }
            return;
        }
    }

    private static List<Vec2d> arrowGlyphPoints(
            Vec2d base,
            Vec2d outward,
            Vec2d travelLeft,
            TurnKind kind,
            double scale) {
        Vec2d into = outward.multiply(-1.0);
        return switch (kind) {
            case STRAIGHT -> List.of(
                base.add(into.multiply(2.0 * scale)),
                base.add(into.multiply(0.8 * scale)).add(travelLeft.multiply(0.6 * scale)),
                base.add(into.multiply(0.8 * scale)).subtract(travelLeft.multiply(0.6 * scale)),
                base.subtract(into.multiply(1.2 * scale)),
                base);
            case LEFT -> {
                Vec2d mid = base.add(into.multiply(1.0 * scale));
                Vec2d tip = mid.add(travelLeft.multiply(1.4 * scale));
                yield List.of(
                    base,
                    mid,
                    tip,
                    tip.subtract(into.multiply(0.5 * scale)).subtract(travelLeft.multiply(0.3 * scale)),
                    tip.add(into.multiply(0.5 * scale)).subtract(travelLeft.multiply(0.3 * scale)),
                    base.subtract(into.multiply(1.0 * scale)));
            }
            case RIGHT -> {
                Vec2d mid = base.add(into.multiply(1.0 * scale));
                Vec2d tip = mid.subtract(travelLeft.multiply(1.4 * scale));
                yield List.of(
                    base,
                    mid,
                    tip,
                    tip.subtract(into.multiply(0.5 * scale)).add(travelLeft.multiply(0.3 * scale)),
                    tip.add(into.multiply(0.5 * scale)).add(travelLeft.multiply(0.3 * scale)),
                    base.subtract(into.multiply(1.0 * scale)));
            }
        };
    }

    void generateStopLines(
            JunctionBlocks blocks,
            RoadNode node,
            RoadNetwork network,
            List<RoadEdge> edges,
            int junctionY) {
        generateStopLines(
            blocks, node, network, edges, junctionY,
            MarkingSurfaceIndex.build(blocks, generator, null, edges, false), markingOccupancy(blocks));
    }

    private void generateStopLines(
            JunctionBlocks blocks,
            RoadNode node,
            RoadNetwork network,
            List<RoadEdge> edges,
            int junctionY,
            MarkingSurfaceIndex surfaceIndex,
            Set<BlockPos> occupied) {
        // 默认三岔及以上自动铺停止线；不再依赖道路是否开启中线标线
        if (!node.getStopLines().resolve(edges != null && edges.size() >= 3)) {
            return;
        }
        double scale = canvasUnitsPerBlock(network, edges);
        double junctionRadius = 0;
        if (edges != null) {
            junctionRadius = RoadJunctionGeometry.resolveEffectiveJunctionRadius(
                edges,
                nodeHardSurfaceHalfWidth(network, node, scale),
                node.getEffectivePlazaRadius(RoadJunctionGeometry.DEFAULT_JUNCTION_RADIUS) * scale
            );
        }
        double cornerRadius = JunctionCornerRadius.resolve(node, network, generator.getConfig()) * scale;
        double markingOrbit = markingOrbitRadius(junctionRadius, cornerRadius);
        MarkingSurfaceIndex index = surfaceIndex != null
            ? surfaceIndex
            : MarkingSurfaceIndex.build(blocks, generator, null, edges, false);

        if (edges != null) {
            List<RoadEdge> ordered = new ArrayList<>(edges);
            ordered.sort(Comparator.comparing(
                e -> e.getId() != null ? e.getId() : "",
                String::compareTo));
            for (RoadEdge edge : ordered) {
                double alongOrbit = stopLineAlong(network, node, edge, markingOrbit, scale, edges);
                ApproachSampleContext ctx = ApproachSampleContext.build(
                    network, edge, node.getId(), junctionRadius, scale, generator);
                ApproachStation sample = ctx != null ? ctx.sampleFacility(alongOrbit) : null;
                if (sample == null) {
                    continue;
                }
                ResolvedCrossSection crossSection = sample.crossSection();
                if (crossSection.centerLineStyle == CenterLineStyle.RAIL) {
                    continue;
                }
                int minLat = RoadDimensionUtils.minLateralOffset(crossSection.carriagewayWidth);
                int maxLat = RoadDimensionUtils.maxLateralOffset(crossSection.carriagewayWidth);
                Vec2d leftNormal = sample.pavementLeftNormal();
                for (int lateral = minLat; lateral <= maxLat; lateral++) {
                    Vec2d point = sample.center().add(leftNormal.multiply(lateral * scale));
                    if (!ctx.containsFacilityVoxel(point)) {
                        continue;
                    }
                    // JFB01: final voxel decides local rail/ordinary state on curves & transitions.
                    if (ctx.isRailVoxel(point)) {
                        continue;
                    }
                    int y = index.find(worldColumn(point), SurfaceRule.ROAD_ONLY, junctionY, edge.getId())
                        .map(MarkingSurface::y).orElse(junctionY);
                    var pos = generator.toBlockPos(point, y);
                    if (!occupied.contains(pos) && addMarking(
                            blocks, point, junctionY, null, SurfaceRule.ROAD_ONLY, index, edge.getId())) {
                        occupied.add(pos);
                    }
                }
            }
        }
    }

    private double stopLineAlong(RoadNetwork network, RoadNode node, RoadEdge edge, double orbit, double scale, List<RoadEdge> participants) {
        boolean autoCrosswalk = RoadModelUtils.resolveCrossSectionAtNode(
            network, edge, node.getId(), generator.getConfig()).includeSidewalk;
        if (!autoCrosswalk && participants.size() >= 3) {
            autoCrosswalk = participants.stream()
                .anyMatch(arm -> arm != null && RoadModelUtils.resolveCrossSectionAtNode(
                    network, arm, node.getId(), generator.getConfig()).includeSidewalk);
        }
        double stop = orbit * STOP_LINE_INSET_RATIO;
        if (node.getCrosswalks().resolve(autoCrosswalk)) {
            double halfSpan = (CROSSWALK_STRIPE_COUNT - 1) * CROSSWALK_STRIPE_PITCH_BLOCKS / 2;
            stop = Math.max(stop, orbit * CROSSWALK_INSET_RATIO + (halfSpan + 2.0) * scale);
        }
        return stop;
    }

    /**
     * Same node-aware hard-surface half-width used by plaza / pavement geometry
     * (not Edge start {@link RoadModelUtils#getEffectiveWidth}).
     */
    private ToDoubleFunction<RoadEdge> nodeHardSurfaceHalfWidth(
            RoadNetwork network, RoadNode node, double scale) {
        double units = scale > 1e-9 ? scale : 1.0;
        return edge -> RoadDimensionUtils.halfExtentFromCenter(
            RoadModelUtils.resolveCrossSectionAtNode(
                    network, edge, node.getId(), generator.getConfig())
                .totalHardSurfaceWidthBlocks()) * units;
    }

    private double canvasUnitsPerBlock(RoadNetwork network, List<RoadEdge> edges) {
        if (generator == null || edges == null || edges.isEmpty()) {
            return 1.0;
        }
        var centerlineResolver = RoadJunctionCenterlineResolver.forNetwork(network);
        for (RoadEdge edge : edges) {
            List<Vec2d> centerline = centerlineResolver.apply(edge);
            if (centerline != null && centerline.size() >= 2) {
                double units = generator.estimateCanvasUnitsPerBlock(centerline, List.of());
                if (Double.isFinite(units) && units > 1e-9) {
                    return units;
                }
            }
        }
        return 1.0;
    }

    /**
     * 标线环半径：在广场半径基础上按圆角内缩，防止斑马线/停车线压到弯缘。
     */
    static double markingOrbitRadius(double junctionRadius, double cornerRadius) {
        double safeJunction = Math.max(0.5, junctionRadius);
        // 轻量内缩：避开弯缘即可，过强会把停车线压到中心线接缝柱上覆盖 ROAD 层。
        double pullIn = Math.min(Math.max(0.0, cornerRadius) * 0.25, safeJunction * 0.12);
        return Math.max(safeJunction * 0.7, safeJunction - pullIn);
    }

    /**
     * Stamp marking only on evidenced pavement; Y comes from the surface record when present.
     */
    private boolean addMarking(
            JunctionBlocks blocks,
            Vec2d point,
            int fallbackY,
            String materialId,
            SurfaceRule rule,
            MarkingSurfaceIndex surfaceIndex,
            String ownerEdgeId) {
        if (blocks == null || point == null || rule == null) {
            return false;
        }
        ColumnKey key = worldColumn(point);
        Optional<MarkingSurface> surface = surfaceIndex != null
            ? surfaceIndex.find(key, rule, fallbackY, ownerEdgeId)
            : Optional.empty();
        if (surfaceIndex != null && surfaceIndex.strict() && surface.isEmpty()) {
            return false;
        }
        int y = surface.map(MarkingSurface::y).orElseGet(() -> {
            JunctionElevationField field = blocks.elevationField();
            if (field != null && !field.targetYByColumn().isEmpty()) {
                return field.surfaceY(key);
            }
            return fallbackY;
        });
        if (materialId != null && !materialId.isBlank()) {
            blocks.getSolids().add(point, y, RoadSolidLayer.MARKING, materialId);
        } else {
            blocks.getSolids().add(point, y, RoadSolidLayer.MARKING);
        }
        return true;
    }

    private ColumnKey worldColumn(Vec2d point) {
        BlockPos pos = generator.toBlockPos(point, 0);
        return new ColumnKey(pos.getX(), pos.getZ());
    }

    record ApproachGeometry(RoadEdge edge, Vec2d outward) {
    }

    record ApproachStation(
            Vec2d center,
            Vec2d tangentOutward,
            Vec2d pavementLeftNormal,
            ResolvedCrossSection crossSection,
            double alongFromNode) {
    }

    record MarkingSurface(
            BlockPos position,
            RoadSolidLayer layer,
            Set<String> ownerEdgeIds,
            boolean junctionAuthority) {
        MarkingSurface(
                BlockPos position,
                RoadSolidLayer layer,
                String ownerEdgeId,
                boolean junctionAuthority) {
            this(
                position,
                layer,
                ownerEdgeId != null && !ownerEdgeId.isBlank()
                    ? Set.of(ownerEdgeId)
                    : Set.of(),
                junctionAuthority);
        }

        int y() {
            return position.getY();
        }

        ColumnKey column() {
            return new ColumnKey(position.getX(), position.getZ());
        }

        boolean ownedBy(String edgeId) {
            return edgeId != null && !edgeId.isBlank() && ownerEdgeIds.contains(edgeId);
        }
    }

    /**
     * MKC07: short-lived per-approach geometry/cross-section context — avoid re-resolving
     * the full centerline for every marking sample.
     */
    private static final class ApproachSampleContext {
        private final RoadNetwork network;
        private final RoadEdge edge;
        private final String nodeId;
        private final com.plot.api.world.WorldProjectionSnapshot projection;
        private final RoadGenerator generator;
        private final double scale;
        private final List<Vec2d> outward;
        private final double[] cumulative;
        private final double totalLength;
        private final CrossSectionBuildContext crossSections;
        private final boolean designForward;

        private ApproachSampleContext(
                RoadNetwork network,
                RoadEdge edge,
                String nodeId,
                RoadGenerator generator,
                double scale,
                List<Vec2d> outward,
                double[] cumulative,
                double totalLength,
                CrossSectionBuildContext crossSections,
                boolean designForward) {
            this.network = network;
            this.edge = edge;
            this.nodeId = nodeId;
            var coordinates = generator.coordinateTransformer();
            this.projection = coordinates != null ? coordinates.captureProjection() : null;
            this.generator = generator;
            this.scale = scale;
            this.outward = outward;
            this.cumulative = cumulative;
            this.totalLength = totalLength;
            this.crossSections = crossSections;
            this.designForward = designForward;
        }

        static ApproachSampleContext build(
                RoadNetwork network,
                RoadEdge edge,
                String nodeId,
                double junctionRadius,
                double scale,
                RoadGenerator generator) {
            if (network == null || edge == null || nodeId == null || generator == null) {
                return null;
            }
            List<Vec2d> centerline = RoadPlanGeometry.resolveEdgeCenterline(network, edge);
            if (centerline == null || centerline.size() < 2) {
                return null;
            }
            double extractLen = Math.max(
                edge.getLength(),
                Math.max(junctionRadius * 1.35, scale * 8.0));
            List<Vec2d> outward = RoadJunctionGeometry.extractApproachCenterline(
                centerline, edge, nodeId, extractLen);
            if (outward.size() < 2) {
                return null;
            }
            double[] cumulative = new double[outward.size()];
            for (int i = 1; i < outward.size(); i++) {
                cumulative[i] = cumulative[i - 1] + outward.get(i - 1).distance(outward.get(i));
            }
            double total = cumulative[cumulative.length - 1];
            if (total < 1e-9) {
                return null;
            }
            CrossSectionBuildContext xs = CrossSectionBuildContext.forEdge(
                network, edge, generator.getConfig());
            return new ApproachSampleContext(
                network, edge, nodeId, generator, scale > 1e-9 ? scale : 1.0,
                List.copyOf(outward), cumulative, total, xs, xs.samplingOriented().forward());
        }

        List<Vec2d> outward() {
            return outward;
        }

        private boolean sharedWithJunction() {
            String oppositeId = nodeId.equals(edge.getStartNodeId()) ? edge.getEndNodeId() : edge.getStartNodeId();
            RoadNode opposite = network.getNode(oppositeId);
            return opposite != null && (opposite.getDegree() >= 3 || opposite.getStopLines().resolve(false)
                || opposite.getCrosswalks().resolve(false) || opposite.getTurnArrows().resolve(false));
        }

        /** Shared-link ownership end for stop/crosswalk/arrow (not continuous rails/markings). */
        double facilityEndAlong() {
            return sharedWithJunction() ? Math.max(0.0, totalLength / 2.0 - scale) : totalLength;
        }

        ApproachStation sampleFacility(double alongFromNode) {
            double end = facilityEndAlong();
            return alongFromNode >= 0 && alongFromNode <= end ? sample(alongFromNode) : null;
        }

        boolean containsFacilityVoxel(Vec2d point) {
            return stationOf(voxelCenter(point)) <= facilityEndAlong() + 1e-9;
        }

        boolean isRailVoxel(Vec2d point) {
            return sampleAtVoxel(point).crossSection().centerLineStyle == CenterLineStyle.RAIL;
        }

        /** Final world voxel → local cross-section (JFA03). */
        ApproachStation sampleAtVoxel(Vec2d point) {
            return sample(stationOf(voxelCenter(point)));
        }

        private Vec2d voxelCenter(Vec2d point) {
            if (projection == null || !projection.isValid()) {
                return point;
            }
            var voxel = generator.toBlockPos(point, 0);
            return projection.toCanvas(new Vec2d(voxel.getX(), voxel.getZ()));
        }

        double stationOf(Vec2d point) {
            double closest = Double.POSITIVE_INFINITY;
            double station = 0.0;
            for (int i = 1; i < outward.size(); i++) {
                var start = outward.get(i - 1);
                var delta = outward.get(i).subtract(start);
                double lengthSquared = delta.lengthSquared();
                if (lengthSquared <= 1e-12) {
                    continue;
                }
                double t = Math.clamp(point.subtract(start).dot(delta) / lengthSquared, 0.0, 1.0);
                double distance = point.distanceSquared(start.add(delta.multiply(t)));
                if (distance < closest) {
                    closest = distance;
                    station = cumulative[i - 1] + t * (cumulative[i] - cumulative[i - 1]);
                }
            }
            return station;
        }

        double distanceSquaredToApproachVoxel(Vec2d point) {
            Vec2d v = voxelCenter(point);
            double closest = Double.POSITIVE_INFINITY;
            for (int i = 1; i < outward.size(); i++) {
                var start = outward.get(i - 1);
                var delta = outward.get(i).subtract(start);
                double lengthSquared = delta.lengthSquared();
                if (lengthSquared <= 1e-12) {
                    continue;
                }
                double t = Math.clamp(v.subtract(start).dot(delta) / lengthSquared, 0.0, 1.0);
                double distance = v.distanceSquared(start.add(delta.multiply(t)));
                if (distance < closest) {
                    closest = distance;
                }
            }
            return closest;
        }

        ApproachStation sample(double alongFromNode) {
            double along = Math.min(Math.max(0.0, alongFromNode), totalLength);
            int index = java.util.Arrays.binarySearch(cumulative, along);
            if (index < 0) {
                index = Math.min(cumulative.length - 1, Math.max(1, -index - 1));
            } else {
                index = Math.max(1, index);
            }
            Vec2d a = outward.get(index - 1);
            Vec2d b = outward.get(index);
            double span = cumulative[index] - cumulative[index - 1];
            double t = span > 1e-12 ? (along - cumulative[index - 1]) / span : 0.0;
            t = Math.max(0.0, Math.min(1.0, t));
            Vec2d center = a.lerp(b, t);
            Vec2d tangentOut = b.subtract(a);
            if (tangentOut.lengthSquared() < 1e-12) {
                tangentOut = new Vec2d(1, 0);
            } else {
                tangentOut = tangentOut.normalize();
            }
            ResolvedCrossSection cs;
            double geometryLocal = geometryLocal(along);
            if (crossSections != null && Double.isFinite(geometryLocal)) {
                double chainage = crossSections.chainageAtGeometryLocal(geometryLocal);
                cs = crossSections.resolve(chainage);
            } else {
                cs = RoadModelUtils.resolveCrossSectionAlongApproach(
                    network, edge, nodeId, along, generator.getConfig());
            }
            return new ApproachStation(center, tangentOut, pavementLeft(tangentOut), cs, along);
        }

        double canonicalChainageBlocks(double alongFromNode) {
            double units = scale;
            Road road = network.getRoad(edge.getRoadId());
            if (road == null) {
                return Double.NaN;
            }
            double geometryLocal = geometryLocal(alongFromNode);
            if (!Double.isFinite(geometryLocal)) {
                return Double.NaN;
            }
            var station = RoadStationing.resolveCanonicalStationAtEdgeLocal(
                network, road, edge.getId(), geometryLocal);
            if (station.isPresent() && Double.isFinite(station.getAsDouble())) {
                return station.getAsDouble() / units;
            }
            // MKD06: LOOP / variable stay fail-closed; constant sections may use geometryLocal.
            boolean failClosed = (crossSections != null && crossSections.isVariable())
                || road.getTopologyMode() == RoadTopologyMode.LOOP;
            if (failClosed) {
                return Double.NaN;
            }
            return geometryLocal / units;
        }

        private double geometryLocal(double alongFromNode) {
            if (nodeId.equals(edge.getStartNodeId())) {
                return Math.max(0.0, alongFromNode);
            }
            if (nodeId.equals(edge.getEndNodeId())) {
                return Math.max(0.0, edge.getLength() - alongFromNode);
            }
            return Double.NaN;
        }

        private Vec2d pavementLeft(Vec2d tangentOutward) {
            Vec2d storageTangent = tangentOutward;
            if (nodeId.equals(edge.getEndNodeId())) {
                storageTangent = tangentOutward.multiply(-1.0);
            }
            if (storageTangent.lengthSquared() < 1e-12) {
                storageTangent = new Vec2d(1, 0);
            } else {
                storageTangent = storageTangent.normalize();
            }
            PathSegment segment = new PathSegment(new Vec2d(0, 0), storageTangent);
            Vec2d left = PathSegmentGeometry.chainLeftNormal(segment, designForward);
            if (left.lengthSquared() < 1e-12) {
                return new Vec2d(0, 1);
            }
            return left.normalize();
        }
    }

    record TurnOptions(boolean straight, boolean left, boolean right) {
        static TurnOptions straightOnly() {
            return new TurnOptions(true, false, false);
        }
    }

    private enum TurnKind {
        STRAIGHT,
        LEFT,
        RIGHT
    }

    /** Which pavement layers may host a highway marking. */
    enum SurfaceRule {
        ROAD_ONLY,
        CROSSWALK_TRAVEL,
        ARROW_ROAD,
        /** Any pavement host eligible for overlay credentials (marking/guardrail). */
        OVERLAY_HOST
    }

    /**
     * Evidenced pavement for marking attachment (MKC01–MKC03).
     * Empty index never auto-allows markings in production (strict flag is caller-owned).
     */
    static final class MarkingSurfaceIndex {
        /** XZ → Y → surface (supports stacked decks). */
        private final Map<ColumnKey, TreeMap<Integer, MarkingSurface>> byColumn;
        private final boolean strict;
        /** Junction footprint columns that lack successful pavement — edge evidence cannot revive. */
        private final Set<ColumnKey> junctionDeniedColumns;

        private MarkingSurfaceIndex(
                Map<ColumnKey, TreeMap<Integer, MarkingSurface>> byColumn,
                boolean strict,
                Set<ColumnKey> junctionDeniedColumns) {
            this.byColumn = byColumn;
            this.strict = strict;
            this.junctionDeniedColumns = junctionDeniedColumns != null
                ? junctionDeniedColumns
                : Set.of();
        }

        static MarkingSurfaceIndex build(
                JunctionBlocks blocks,
                RoadGenerator generator,
                Map<String, RoadGenerationResult> edgeResults,
                List<RoadEdge> edges,
                boolean strict) {
            Map<ColumnKey, TreeMap<Integer, MarkingSurface>> byColumn = new HashMap<>();
            Set<ColumnKey> junctionSuccess = new HashSet<>();

            if (blocks != null && blocks.validationManifest() != null) {
                for (JunctionSurfaceExpectation expectation
                        : blocks.validationManifest().surfaceExpectations()) {
                    if (expectation == null || expectation.position() == null
                            || expectation.expectedLayer() == null
                            || !isPavementLayer(expectation.expectedLayer())) {
                        continue;
                    }
                    BlockPos pos = expectation.position().toImmutable();
                    junctionSuccess.add(new ColumnKey(pos.getX(), pos.getZ()));
                    put(byColumn, new MarkingSurface(
                        pos, expectation.expectedLayer(), Set.of(), true));
                }
            }
            if (blocks != null && generator != null) {
                for (var primitive : blocks.getSolids().primitives()) {
                    if (primitive == null || !isPavementLayer(primitive.layer())) {
                        continue;
                    }
                    BlockPos pos = generator.toBlockPos(primitive.planPoint(), primitive.elevation());
                    junctionSuccess.add(new ColumnKey(pos.getX(), pos.getZ()));
                    put(byColumn, new MarkingSurface(
                        pos.toImmutable(), primitive.layer(), Set.of(), true));
                }
            }

            // MKD02: reuse authored paveColumns + CLEAR_DENIED — never polygon vertices.
            Set<ColumnKey> denied = new HashSet<>();
            JunctionConstructionContext context =
                blocks != null ? blocks.constructionContext() : null;
            if (context != null) {
                JunctionWorldFootprint footprint = context.footprint();
                int designY = blocks.validationManifest() != null
                    ? blocks.validationManifest().junctionY()
                    : 0;
                for (ColumnKey key : footprint.paveColumns()) {
                    if (!junctionSuccess.contains(key)) {
                        denied.add(key);
                    }
                    Integer clearY = context.maxAuthorizedClearY(key, designY);
                    if (clearY != null
                            && clearY == JunctionConstructionContext.CLEAR_DENIED
                            && !junctionSuccess.contains(key)) {
                        denied.add(key);
                    }
                }
            }

            if (edgeResults != null) {
                Set<String> edgeIds = new LinkedHashSet<>();
                if (edges != null) {
                    for (RoadEdge edge : edges) {
                        if (edge != null && edge.getId() != null) {
                            edgeIds.add(edge.getId());
                        }
                    }
                }
                if (!edgeIds.isEmpty()) {
                    for (String edgeId : edgeIds) {
                        RoadGenerationResult result = edgeResults.get(edgeId);
                        if (result != null) {
                            ingestEdgeResult(byColumn, denied, edgeId, result);
                        }
                    }
                } else {
                    for (Map.Entry<String, RoadGenerationResult> entry : edgeResults.entrySet()) {
                        if (entry.getKey() == null || entry.getValue() == null) {
                            continue;
                        }
                        ingestEdgeResult(byColumn, denied, entry.getKey(), entry.getValue());
                    }
                }
            }
            return new MarkingSurfaceIndex(byColumn, strict, denied);
        }

        private static void ingestEdgeResult(
                Map<ColumnKey, TreeMap<Integer, MarkingSurface>> byColumn,
                Set<ColumnKey> denied,
                String edgeId,
                RoadGenerationResult result) {
            if (result.placementLayers == null || result.placementLayers.isEmpty()) {
                return;
            }
            for (Map.Entry<BlockPos, RoadSolidLayer> layerEntry : result.placementLayers.entrySet()) {
                BlockPos pos = layerEntry.getKey();
                if (pos == null || !hasEffectivePlacement(result, pos)) {
                    continue;
                }
                ColumnKey key = new ColumnKey(pos.getX(), pos.getZ());
                if (denied.contains(key)) {
                    continue;
                }
                RoadSolidLayer layer = layerEntry.getValue();
                if (isPavementLayer(layer)) {
                    put(byColumn, new MarkingSurface(pos.toImmutable(), layer, edgeId, false));
                    continue;
                }
                // MKD03: MARKING overlay may restore design pavement layer only with real placement.
                if (layer == RoadSolidLayer.MARKING && result.expectedRoadSurfaces != null) {
                    ExpectedRoadSurface expected = result.expectedRoadSurfaces.get(pos);
                    if (expected == null) {
                        expected = result.expectedRoadSurfaces.get(pos.toImmutable());
                    }
                    if (expected != null && isPavementLayer(expected.layer())
                            && FinalPlacementAcceptanceValidator.isAuthorizedSurfaceOverlay(
                                result, pos, layer, expected.layer(), result.placementRecords.get(pos).newBlockId)) {
                        put(byColumn, new MarkingSurface(
                            pos.toImmutable(), expected.layer(), edgeId, false));
                    }
                }
            }
        }

        private static boolean hasEffectivePlacement(RoadGenerationResult result, BlockPos pos) {
            if (result.placementRecords == null) {
                return false;
            }
            var record = result.placementRecords.get(pos);
            if (record == null) {
                record = result.placementRecords.get(pos.toImmutable());
            }
            if (record == null || record.newBlockId == null || record.newBlockId.isBlank()) {
                return false;
            }
            return !RoadPavementSupportMaterials.isNonLoadBearingId(record.newBlockId)
                && !com.plot.plugin.road.pipeline.marking.RoadRailShapeResolver.isRailBlockId(record.newBlockId);
        }

        boolean strict() {
            return strict;
        }

        Optional<MarkingSurface> find(
                ColumnKey key,
                SurfaceRule rule,
                int preferredY,
                String ownerEdgeId) {
            if (key == null || rule == null) {
                return Optional.empty();
            }
            if (junctionDeniedColumns.contains(key)) {
                return Optional.empty();
            }
            TreeMap<Integer, MarkingSurface> atColumn = byColumn.get(key);
            if (atColumn == null || atColumn.isEmpty()) {
                return Optional.empty();
            }
            // MKD04: pick nearest owner/junction surface by Y first, then apply SurfaceRule.
            MarkingSurface nearest = pickNearestSurface(atColumn, preferredY, ownerEdgeId);
            if (nearest == null) {
                return Optional.empty();
            }
            if (!ruleAllows(rule, nearest.layer())) {
                return Optional.empty();
            }
            return Optional.of(nearest);
        }

        private static MarkingSurface pickNearestSurface(
                TreeMap<Integer, MarkingSurface> atColumn,
                int preferredY,
                String ownerEdgeId) {
            MarkingSurface best = null;
            int bestDist = Integer.MAX_VALUE;
            for (MarkingSurface surface : atColumn.values()) {
                if (!matchesFacilitySpace(surface, ownerEdgeId)) {
                    continue;
                }
                int dist = Math.abs(surface.y() - preferredY);
                if (best == null || dist < bestDist
                        || (dist == bestDist && preferSurface(surface, best))) {
                    best = surface;
                    bestDist = dist;
                }
            }
            return best;
        }

        private static boolean matchesFacilitySpace(MarkingSurface surface, String ownerEdgeId) {
            if (ownerEdgeId == null || ownerEdgeId.isBlank()) {
                return true;
            }
            return surface.ownedBy(ownerEdgeId) || surface.junctionAuthority();
        }

        private static void put(
                Map<ColumnKey, TreeMap<Integer, MarkingSurface>> byColumn,
                MarkingSurface surface) {
            if (surface == null || surface.position() == null || surface.layer() == null) {
                return;
            }
            ColumnKey key = surface.column();
            TreeMap<Integer, MarkingSurface> atY = byColumn.computeIfAbsent(key, k -> new TreeMap<>());
            MarkingSurface existing = atY.get(surface.y());
            if (existing == null) {
                atY.put(surface.y(), surface);
                return;
            }
            // MKD04: merge owners when same Y keeps a compatible pavement surface.
            Set<String> owners = new LinkedHashSet<>(existing.ownerEdgeIds());
            owners.addAll(surface.ownerEdgeIds());
            boolean junction = existing.junctionAuthority() || surface.junctionAuthority();
            boolean pickCandidate = preferSurface(surface, existing);
            RoadSolidLayer layer = pickCandidate ? surface.layer() : existing.layer();
            BlockPos position = pickCandidate ? surface.position() : existing.position();
            atY.put(surface.y(), new MarkingSurface(position, layer, owners, junction));
        }

        /**
         * PFC02: 确定性路面层级裁决（与 edges / edgeResults 遍历顺序无关）：
         * junctionAuthority > 图层优先级（ROAD > BIKE_LANE > SHOULDER > SIDEWALK > BRIDGE > MEDIAN > 其余）
         * > 字典序最小 ownerEdgeId。
         */
        private static boolean preferSurface(MarkingSurface candidate, MarkingSurface existing) {
            if (existing == null) {
                return true;
            }
            if (candidate.junctionAuthority() && !existing.junctionAuthority()) {
                return true;
            }
            if (!candidate.junctionAuthority() && existing.junctionAuthority()) {
                return false;
            }
            int candRank = markingSurfaceLayerRank(candidate.layer());
            int existRank = markingSurfaceLayerRank(existing.layer());
            if (candRank != existRank) {
                return candRank > existRank;
            }
            return minOwnerEdgeId(candidate).compareTo(minOwnerEdgeId(existing)) < 0;
        }

        private static int markingSurfaceLayerRank(RoadSolidLayer layer) {
            if (layer == null) {
                return 0;
            }
            return switch (layer) {
                case ROAD -> 6;
                case BIKE_LANE -> 5;
                case SHOULDER -> 4;
                case SIDEWALK -> 3;
                case BRIDGE -> 2;
                case MEDIAN -> 1;
                default -> 0;
            };
        }

        private static String minOwnerEdgeId(MarkingSurface surface) {
            if (surface == null || surface.ownerEdgeIds() == null || surface.ownerEdgeIds().isEmpty()) {
                return "";
            }
            String min = null;
            for (String id : surface.ownerEdgeIds()) {
                if (id != null && (min == null || id.compareTo(min) < 0)) {
                    min = id;
                }
            }
            return min != null ? min : "";
        }

        private static boolean ruleAllows(SurfaceRule rule, RoadSolidLayer layer) {
            return switch (rule) {
                case ROAD_ONLY, ARROW_ROAD -> layer == RoadSolidLayer.ROAD;
                case CROSSWALK_TRAVEL -> layer == RoadSolidLayer.ROAD
                    || layer == RoadSolidLayer.SHOULDER
                    || layer == RoadSolidLayer.BIKE_LANE;
                case OVERLAY_HOST -> isPavementLayer(layer);
            };
        }

        private static boolean isPavementLayer(RoadSolidLayer layer) {
            return layer == RoadSolidLayer.ROAD
                || layer == RoadSolidLayer.SHOULDER
                || layer == RoadSolidLayer.BIKE_LANE
                || layer == RoadSolidLayer.SIDEWALK
                || layer == RoadSolidLayer.MEDIAN;
        }
    }
}
