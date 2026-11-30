package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.alignment.RoadJunctionCenterlineResolver;
import com.plot.plugin.road.alignment.RoadPlanGeometry;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadModelUtils;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.pipeline.CrossSectionBuildContext;
import com.plot.plugin.road.pipeline.corridor.ColumnKey;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
import com.plot.plugin.road.pipeline.corridor.JunctionElevationField;
import com.plot.plugin.road.pipeline.corridor.JunctionSurfaceExpectation;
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
     * Order: surface index → stop → crosswalk → continued → arrows (MKC06).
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
        generateStopLines(blocks, node, network, edges, junctionY, surfaceIndex);
        generateMarkings(blocks, node, network, edges, junctionPolygon, junctionY, surfaceIndex);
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
        generateMarkings(blocks, node, network, edges, junctionPolygon, junctionY, surfaceIndex);
    }

    private void generateMarkings(
            JunctionBlocks blocks,
            RoadNode node,
            RoadNetwork network,
            List<RoadEdge> edges,
            List<Vec2d> junctionPolygon,
            int junctionY,
            MarkingSurfaceIndex surfaceIndex) {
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
        // MKC06: full BlockPos occupancy (stacked decks are distinct).
        Set<BlockPos> reservedVoxels = new HashSet<>();
        for (var primitive : blocks.getSolids().primitives()) {
            if (primitive != null && primitive.layer() == RoadSolidLayer.MARKING) {
                reservedVoxels.add(generator.toBlockPos(primitive.planPoint(), primitive.elevation()));
            }
        }

        // MKC06/07: stop already stamped; then crosswalk → continued → arrows.
        // Stable edge-id order so approach list permutation cannot change conflicts.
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
            ApproachStation stopSample = ctx != null
                ? ctx.sample(markingOrbit * STOP_LINE_INSET_RATIO)
                : sampleApproach(network, edge, node.getId(), markingOrbit * STOP_LINE_INSET_RATIO, scale);
            ResolvedCrossSection stopCs = stopSample != null ? stopSample.crossSection()
                : RoadModelUtils.resolveCrossSectionAlongApproach(
                    network, edge, node.getId(), markingOrbit * STOP_LINE_INSET_RATIO, generator.getConfig());
            if (stopCs.centerLineStyle == CenterLineStyle.RAIL) {
                railApproaches.add(approach);
                generateContinuedRailApproach(
                    blocks, edge, node.getId(), junctionPolygon, junctionY, junctionRadius, stopCs, network);
                continue;
            }
            highwayApproaches.add(approach);
        }
        highwayApproaches.sort(Comparator.comparing(
            a -> a.edge().getId() != null ? a.edge().getId() : "",
            String::compareTo));

        for (ApproachGeometry approach : highwayApproaches) {
            RoadEdge edge = approach.edge();
            ApproachSampleContext ctx = sampleContexts.get(edge.getId());
            ApproachStation stopSample = ctx != null
                ? ctx.sample(markingOrbit * STOP_LINE_INSET_RATIO)
                : sampleApproach(network, edge, node.getId(), markingOrbit * STOP_LINE_INSET_RATIO, scale);
            ResolvedCrossSection stopCs = stopSample != null ? stopSample.crossSection()
                : RoadModelUtils.resolveCrossSectionAlongApproach(
                    network, edge, node.getId(), markingOrbit * STOP_LINE_INSET_RATIO, generator.getConfig());
            boolean autoCrosswalk = stopCs.includeSidewalk || (junctionDegree >= 3 && anySidewalk);
            if (node.getCrosswalks().resolve(autoCrosswalk)) {
                generateCrosswalk(
                    blocks, network, edge, node.getId(), markingOrbit, junctionY, scale,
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
                junctionY, turns, scale, index, reservedVoxels, sampleContexts.get(approach.edge().getId()));
        }
        placeRailwayTurnoutMarkers(
            blocks, node, network, center, junctionY, junctionRadius, railApproaches);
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
        if (blocks == null || node == null || network == null
                || elevatedEdges == null || elevatedEdges.isEmpty()) {
            return;
        }
        double junctionRadius = RoadJunctionGeometry.resolveEffectiveJunctionRadius(
            elevatedEdges,
            nodeHardSurfaceHalfWidth(network, node, 1.0),
            node.getEffectivePlazaRadius(RoadJunctionGeometry.DEFAULT_JUNCTION_RADIUS));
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
            placeElevatedRailStrip(blocks, inward, elevatedDeckY, crossSection);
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
            // 无对向时仍保证岔心有轨，衔接两侧进口端点
            blocks.getSolids().add(
                center,
                elevatedDeckY + 1,
                RoadSolidLayer.MARKING,
                "minecraft:rail",
                RoadRailwayTurnout.PRIORITY_THROUGH_CONNECT);
            return;
        }
        int[] pair = through.get();
        List<Vec2d> inwardA = extractInwardApproach(
            railApproaches.get(pair[0]), node.getId(), network, junctionRadius);
        List<Vec2d> inwardB = extractInwardApproach(
            railApproaches.get(pair[1]), node.getId(), network, junctionRadius);
        List<Vec2d> throughPath = RoadRailwayTurnout.densifyThroughPath(inwardA, inwardB, center, 0.5);
        ResolvedCrossSection railCs = RoadModelUtils.resolveCrossSectionAtNode(
            network, railApproaches.get(pair[0]).edge(), node.getId(), generator.getConfig());
        String railId = RoadMarkingGenerator.resolveRailBlockId(railCs.markingMaterial);
        for (Vec2d point : throughPath) {
            blocks.getSolids().add(
                point,
                elevatedDeckY,
                RoadSolidLayer.MARKING,
                RoadMarkingGenerator.RAIL_SLEEPER_MATERIAL,
                RoadRailwayTurnout.PRIORITY_APPROACH_RAIL);
            blocks.getSolids().add(
                point,
                elevatedDeckY + 1,
                RoadSolidLayer.MARKING,
                railId,
                RoadRailwayTurnout.PRIORITY_THROUGH_CONNECT);
        }
    }

    private void placeElevatedRailStrip(
            JunctionBlocks blocks,
            List<Vec2d> inward,
            int elevatedDeckY,
            ResolvedCrossSection crossSection) {
        String railId = RoadMarkingGenerator.resolveRailBlockId(crossSection.markingMaterial);
        for (Vec2d point : RoadRailwayTurnout.densifyPolyline(inward, 0.5)) {
            blocks.getSolids().add(
                point,
                elevatedDeckY,
                RoadSolidLayer.MARKING,
                RoadMarkingGenerator.RAIL_SLEEPER_MATERIAL,
                RoadRailwayTurnout.PRIORITY_APPROACH_RAIL);
            blocks.getSolids().add(
                point,
                elevatedDeckY + 1,
                RoadSolidLayer.MARKING,
                railId,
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
            List<ApproachGeometry> railApproaches) {
        if (railApproaches.size() < 3) {
            return;
        }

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
        List<Vec2d> inwardA = extractInwardApproach(armA, node.getId(), network, junctionRadius);
        List<Vec2d> inwardB = extractInwardApproach(armB, node.getId(), network, junctionRadius);
        List<Vec2d> throughPath = RoadRailwayTurnout.densifyThroughPath(inwardA, inwardB, center, 0.5);

        // 1) 直股连通骨架：普通铁轨贯穿岔心（装饰/可通行模式均保留）。
        for (Vec2d point : throughPath) {
            if (!RoadRailwayTurnout.inThroughPowerBand(point, center, junctionRadius)
                    && point.distanceSquared(center) > 1e-6) {
                continue;
            }
            blocks.getSolids().add(
                point,
                junctionY + 1,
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
            blocks.getSolids().add(
                point,
                junctionY + 1,
                RoadSolidLayer.MARKING,
                "minecraft:powered_rail",
                RoadRailwayTurnout.PRIORITY_POWERED_DECOR);
        }

        // 3) 探测轨标记在岔心外侧一格，避免占住汇合点破坏支线接入。
        RoadRailwayTurnout.detectorMarkPosition(center, armA.outward(), armB.outward())
            .ifPresent(mark -> blocks.getSolids().add(
                mark,
                junctionY + 1,
                RoadSolidLayer.MARKING,
                "minecraft:detector_rail",
                RoadRailwayTurnout.PRIORITY_DETECTOR_MARK));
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
            RoadNetwork network) {
        List<Vec2d> centerline = RoadPlanGeometry.resolveEdgeCenterline(network, edge);
        List<Vec2d> outward = RoadJunctionGeometry.extractApproachCenterline(
            centerline, edge, nodeId, junctionRadius * 1.35);
        if (outward.size() < 2) {
            return;
        }
        List<Vec2d> inward = new ArrayList<>(outward);
        Collections.reverse(inward);
        generateContinuedRails(blocks, inward, junctionPolygon, junctionY, crossSection);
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
            String centerMat = local.markingMaterial != null
                ? local.markingMaterial
                : ResolvedCrossSection.DEFAULT_MARKING_MATERIAL;
            String dividerMat = ResolvedCrossSection.DEFAULT_MARKING_MATERIAL;
            Vec2d lateralAxis = sample.pavementLeftNormal().multiply(-1.0);
            for (RoadMarkingPasses.Pass pass : localPasses) {
                Vec2d point = sample.center().add(lateralAxis.multiply(pass.offset() * scale));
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
                    new RoadMarkingDashResolver.Candidate(
                        point, y, chainageBlocks, !pass.solid(), pass.center(), material));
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
            ResolvedCrossSection crossSection) {
        String railId = RoadMarkingGenerator.resolveRailBlockId(crossSection.markingMaterial);
        String sleeperId = RoadMarkingGenerator.RAIL_SLEEPER_MATERIAL;
        // 铁轨沿整段进口采样铺设（含广场外缘），保证与路段轨衔接；
        // 轨枕仅落在广场多边形内，避免广场外道床被木板覆盖。
        for (int i = 0; i < inward.size(); i++) {
            Vec2d point = inward.get(i);
            boolean inPlaza = junctionPolygon == null
                || junctionPolygon.size() < 3
                || RoadGeometryUtils.pointInPolygon(point, junctionPolygon);
            Vec2d tangent = sampleTangent(inward, i);
            Vec2d lateral = tangent.perpendicular();
            if (lateral.lengthSquared() > 1e-12) {
                lateral = lateral.normalize();
            } else {
                lateral = new Vec2d(1, 0);
            }
            if (inPlaza) {
                for (int lat = -RoadMarkingGenerator.RAIL_SLEEPER_HALF_WIDTH;
                     lat <= RoadMarkingGenerator.RAIL_SLEEPER_HALF_WIDTH;
                     lat++) {
                    blocks.getSolids().add(
                        point.add(lateral.multiply(lat)),
                        junctionY,
                        RoadSolidLayer.MARKING,
                        sleeperId);
                }
            }
            blocks.getSolids().add(
                point,
                junctionY + 1,
                RoadSolidLayer.MARKING,
                railId,
                RoadRailwayTurnout.PRIORITY_APPROACH_RAIL);
        }
    }

    private static Vec2d sampleTangent(List<Vec2d> polyline, int index) {
        if (polyline == null || polyline.isEmpty()) {
            return new Vec2d(1, 0);
        }
        if (polyline.size() == 1) {
            return new Vec2d(1, 0);
        }
        if (index <= 0) {
            return polyline.get(1).subtract(polyline.get(0));
        }
        if (index >= polyline.size() - 1) {
            return polyline.getLast().subtract(polyline.get(polyline.size() - 2));
        }
        return polyline.get(index + 1).subtract(polyline.get(index - 1));
    }

    private void generateCrosswalk(
            JunctionBlocks blocks,
            RoadNetwork network,
            RoadEdge edge,
            String nodeId,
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
            ApproachStation sample = sampleContext != null
                ? sampleContext.sample(Math.max(0.0, stripeAlong))
                : sampleApproach(network, edge, nodeId, Math.max(0.0, stripeAlong), scale);
            if (sample == null) {
                continue;
            }
            ResolvedCrossSection cs = sample.crossSection();
            int roadMin = RoadDimensionUtils.minLateralOffset(cs.carriagewayWidth);
            int roadMax = RoadDimensionUtils.maxLateralOffset(cs.carriagewayWidth);
            int outerTravel = (cs.includeShoulder ? Math.max(0, cs.shoulderWidth) : 0)
                + (cs.includeBikeLane ? Math.max(0, cs.bikeLaneWidth) : 0);
            int minLat = roadMin - outerTravel;
            int maxLat = roadMax + outerTravel;
            for (int lateral = minLat; lateral <= maxLat; lateral++) {
                Vec2d point = sample.center().add(sample.pavementLeftNormal().multiply(lateral * scale));
                Optional<MarkingSurface> surface = surfaceIndex.find(
                    worldColumn(point), SurfaceRule.CROSSWALK_TRAVEL, junctionY, edge.getId());
                int y = surface.map(MarkingSurface::y).orElse(junctionY);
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
            ApproachSampleContext sampleContext) {
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        ApproachStation sample = sampleContext != null
            ? sampleContext.sample(markingOrbit * ARROW_OUTSET_RATIO)
            : sampleApproach(network, edge, nodeId, markingOrbit * ARROW_OUTSET_RATIO, scale);
        if (sample == null) {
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
                    if (reservedVoxels.contains(voxel) || glyphVoxels.contains(voxel)) {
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
            MarkingSurfaceIndex.build(blocks, generator, null, edges, false));
    }

    private void generateStopLines(
            JunctionBlocks blocks,
            RoadNode node,
            RoadNetwork network,
            List<RoadEdge> edges,
            int junctionY,
            MarkingSurfaceIndex surfaceIndex) {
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
                double alongOrbit = markingOrbit * STOP_LINE_INSET_RATIO;
                ApproachSampleContext ctx = ApproachSampleContext.build(
                    network, edge, node.getId(), junctionRadius, scale, generator);
                ApproachStation sample = ctx != null
                    ? ctx.sample(alongOrbit)
                    : sampleApproach(network, edge, node.getId(), alongOrbit, scale);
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
                    addMarking(
                        blocks,
                        sample.center().add(leftNormal.multiply(lateral * scale)),
                        junctionY,
                        null,
                        SurfaceRule.ROAD_ONLY,
                        index,
                        edge.getId());
                }
            }
        }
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

    /**
     * MKB04: exact distance interpolation on the approach centerline; one geometryLocal
     * drives center, tangent, pavement left-normal, and cross-section.
     */
    private ApproachStation sampleApproach(
            RoadNetwork network,
            RoadEdge edge,
            String nodeId,
            double alongFromNode,
            double scale) {
        if (network == null || edge == null || nodeId == null) {
            return null;
        }
        List<Vec2d> centerline = RoadPlanGeometry.resolveEdgeCenterline(network, edge);
        if (centerline == null || centerline.size() < 2) {
            return null;
        }
        double target = Math.max(0.0, alongFromNode);
        double extractLen = Math.max(edge.getLength(), target + Math.max(scale, 1.0));
        List<Vec2d> outward = RoadJunctionGeometry.extractApproachCenterline(
            centerline, edge, nodeId, extractLen);
        if (outward.size() < 2) {
            return null;
        }
        double total = 0.0;
        for (int i = 1; i < outward.size(); i++) {
            total += outward.get(i - 1).distance(outward.get(i));
        }
        if (total < 1e-9) {
            return null;
        }
        // Clamp to available approach length — do not keep resolving beyond the polyline.
        double along = Math.min(target, total);
        double traveled = 0.0;
        Vec2d center = outward.getLast();
        Vec2d tangentOut = outward.getLast().subtract(outward.get(outward.size() - 2));
        for (int i = 1; i < outward.size(); i++) {
            Vec2d a = outward.get(i - 1);
            Vec2d b = outward.get(i);
            double step = a.distance(b);
            if (step < 1e-12) {
                continue;
            }
            if (traveled + step >= along - 1e-9) {
                double t = (along - traveled) / step;
                t = Math.max(0.0, Math.min(1.0, t));
                center = a.lerp(b, t);
                tangentOut = b.subtract(a);
                break;
            }
            traveled += step;
        }
        if (tangentOut.lengthSquared() < 1e-12) {
            tangentOut = new Vec2d(1, 0);
        } else {
            tangentOut = tangentOut.normalize();
        }
        ResolvedCrossSection cs = RoadModelUtils.resolveCrossSectionAlongApproach(
            network, edge, nodeId, along, generator.getConfig());
        Vec2d pavementLeft = pavementLeftAt(network, edge, nodeId, along, tangentOut);
        return new ApproachStation(center, tangentOut, pavementLeft, cs, along);
    }

    /** Local pavement left-normal from design-chain orientation at this approach station. */
    private Vec2d pavementLeftAt(
            RoadNetwork network,
            RoadEdge edge,
            String nodeId,
            double alongFromNode,
            Vec2d tangentOutward) {
        CrossSectionBuildContext ctx = CrossSectionBuildContext.forEdge(
            network, edge, generator.getConfig());
        boolean forward = ctx.samplingOriented().forward();
        // Build a segment in edge storage direction that matches the local tangent.
        Vec2d storageTangent = tangentOutward;
        if (nodeId != null && nodeId.equals(edge.getEndNodeId())) {
            // Outward from end node points opposite storage forward.
            storageTangent = tangentOutward.multiply(-1.0);
        } else if (nodeId != null && nodeId.equals(edge.getStartNodeId())) {
            storageTangent = tangentOutward;
        }
        if (storageTangent.lengthSquared() < 1e-12) {
            storageTangent = new Vec2d(1, 0);
        } else {
            storageTangent = storageTangent.normalize();
        }
        PathSegment segment = new PathSegment(new Vec2d(0, 0), storageTangent);
        Vec2d left = PathSegmentGeometry.chainLeftNormal(segment, forward);
        if (left.lengthSquared() < 1e-12) {
            return new Vec2d(0, 1);
        }
        return left.normalize();
    }

    private double canonicalChainageBlocks(
            RoadNetwork network,
            RoadEdge edge,
            String nodeId,
            double alongFromNode,
            double scale) {
        double units = scale > 1e-9 ? scale : 1.0;
        Road road = network != null && edge != null ? network.getRoad(edge.getRoadId()) : null;
        if (road == null || edge == null || nodeId == null) {
            return alongFromNode / units;
        }
        double geometryLocal;
        if (nodeId.equals(edge.getStartNodeId())) {
            geometryLocal = Math.max(0.0, alongFromNode);
        } else if (nodeId.equals(edge.getEndNodeId())) {
            geometryLocal = Math.max(0.0, edge.getLength() - alongFromNode);
        } else {
            return alongFromNode / units;
        }
        var station = RoadStationing.resolveCanonicalStationAtEdgeLocal(
            network, road, edge.getId(), geometryLocal);
        if (station.isPresent() && Double.isFinite(station.getAsDouble())) {
            return station.getAsDouble() / units;
        }
        return geometryLocal / units;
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
            String ownerEdgeId,
            boolean junctionAuthority) {
        int y() {
            return position.getY();
        }

        ColumnKey column() {
            return new ColumnKey(position.getX(), position.getZ());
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

        ApproachStation sample(double alongFromNode) {
            double along = Math.min(Math.max(0.0, alongFromNode), totalLength);
            Vec2d center = outward.getLast();
            Vec2d tangentOut = outward.getLast().subtract(outward.get(outward.size() - 2));
            for (int i = 1; i < outward.size(); i++) {
                if (cumulative[i] + 1e-9 < along) {
                    continue;
                }
                Vec2d a = outward.get(i - 1);
                Vec2d b = outward.get(i);
                double span = cumulative[i] - cumulative[i - 1];
                double t = span > 1e-12 ? (along - cumulative[i - 1]) / span : 0.0;
                t = Math.max(0.0, Math.min(1.0, t));
                center = a.lerp(b, t);
                tangentOut = b.subtract(a);
                break;
            }
            if (tangentOut.lengthSquared() < 1e-12) {
                tangentOut = new Vec2d(1, 0);
            } else {
                tangentOut = tangentOut.normalize();
            }
            ResolvedCrossSection cs = RoadModelUtils.resolveCrossSectionAlongApproach(
                network, edge, nodeId, along, generator.getConfig());
            return new ApproachStation(center, tangentOut, pavementLeft(tangentOut), cs, along);
        }

        double canonicalChainageBlocks(double alongFromNode) {
            double units = scale;
            Road road = network.getRoad(edge.getRoadId());
            if (road == null) {
                return alongFromNode / units;
            }
            double geometryLocal;
            if (nodeId.equals(edge.getStartNodeId())) {
                geometryLocal = Math.max(0.0, alongFromNode);
            } else if (nodeId.equals(edge.getEndNodeId())) {
                geometryLocal = Math.max(0.0, edge.getLength() - alongFromNode);
            } else {
                return alongFromNode / units;
            }
            if (crossSections != null) {
                double chainage = crossSections.chainageAtGeometryLocal(geometryLocal);
                if (Double.isFinite(chainage)) {
                    return chainage / units;
                }
            }
            var station = RoadStationing.resolveCanonicalStationAtEdgeLocal(
                network, road, edge.getId(), geometryLocal);
            if (station.isPresent() && Double.isFinite(station.getAsDouble())) {
                return station.getAsDouble() / units;
            }
            return geometryLocal / units;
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
    private enum SurfaceRule {
        ROAD_ONLY,
        CROSSWALK_TRAVEL,
        ARROW_ROAD
    }

    /**
     * Evidenced pavement for marking attachment (MKC01–MKC03).
     * Empty index never auto-allows markings in production (strict flag is caller-owned).
     */
    private static final class MarkingSurfaceIndex {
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
            Set<ColumnKey> junctionFootprint = new HashSet<>();

            if (blocks != null && blocks.validationManifest() != null) {
                var manifest = blocks.validationManifest();
                for (JunctionSurfaceExpectation expectation : manifest.surfaceExpectations()) {
                    if (expectation == null || expectation.position() == null
                            || expectation.expectedLayer() == null
                            || !isPavementLayer(expectation.expectedLayer())) {
                        continue;
                    }
                    BlockPos pos = expectation.position().toImmutable();
                    ColumnKey key = new ColumnKey(pos.getX(), pos.getZ());
                    junctionSuccess.add(key);
                    put(byColumn, new MarkingSurface(pos, expectation.expectedLayer(), null, true));
                }
                if (manifest.footprintPolygon() != null
                        && manifest.footprintPolygon().size() >= 3
                        && generator != null) {
                    for (Vec2d plan : manifest.footprintPolygon()) {
                        if (plan == null) {
                            continue;
                        }
                        BlockPos pos = generator.toBlockPos(plan, 0);
                        junctionFootprint.add(new ColumnKey(pos.getX(), pos.getZ()));
                    }
                }
            }
            if (blocks != null && generator != null) {
                for (var primitive : blocks.getSolids().primitives()) {
                    if (primitive == null || !isPavementLayer(primitive.layer())) {
                        continue;
                    }
                    BlockPos pos = generator.toBlockPos(primitive.planPoint(), primitive.elevation());
                    ColumnKey key = new ColumnKey(pos.getX(), pos.getZ());
                    junctionSuccess.add(key);
                    put(byColumn, new MarkingSurface(pos.toImmutable(), primitive.layer(), null, true));
                }
            }

            Set<ColumnKey> denied = new HashSet<>();
            for (ColumnKey key : junctionFootprint) {
                if (!junctionSuccess.contains(key)) {
                    denied.add(key);
                }
            }

            if (edgeResults != null) {
                Set<String> edgeIds = new HashSet<>();
                if (edges != null) {
                    for (RoadEdge edge : edges) {
                        if (edge != null && edge.getId() != null) {
                            edgeIds.add(edge.getId());
                        }
                    }
                }
                for (Map.Entry<String, RoadGenerationResult> entry : edgeResults.entrySet()) {
                    if (entry.getKey() == null || entry.getValue() == null) {
                        continue;
                    }
                    if (!edgeIds.isEmpty() && !edgeIds.contains(entry.getKey())) {
                        continue;
                    }
                    ingestEdgeResult(byColumn, denied, entry.getKey(), entry.getValue());
                }
            }
            return new MarkingSurfaceIndex(byColumn, strict, denied);
        }

        private static void ingestEdgeResult(
                Map<ColumnKey, TreeMap<Integer, MarkingSurface>> byColumn,
                Set<ColumnKey> denied,
                String edgeId,
                RoadGenerationResult result) {
            if (result.expectedRoadSurfaces != null) {
                for (ExpectedRoadSurface expected : result.expectedRoadSurfaces.values()) {
                    if (expected == null || expected.position() == null
                            || !isPavementLayer(expected.layer())) {
                        continue;
                    }
                    ColumnKey key = new ColumnKey(
                        expected.position().getX(), expected.position().getZ());
                    if (denied.contains(key)) {
                        continue;
                    }
                    put(byColumn, new MarkingSurface(
                        expected.position().toImmutable(),
                        expected.layer(),
                        edgeId,
                        false));
                }
            }
            if (result.placementLayers == null) {
                return;
            }
            for (Map.Entry<BlockPos, RoadSolidLayer> layerEntry : result.placementLayers.entrySet()) {
                BlockPos pos = layerEntry.getKey();
                if (pos == null) {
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
                // MKC03: MARKING overlay still evidences the design pavement underneath.
                if (layer == RoadSolidLayer.MARKING && result.expectedRoadSurfaces != null) {
                    ExpectedRoadSurface expected = result.expectedRoadSurfaces.get(pos);
                    if (expected == null) {
                        expected = result.expectedRoadSurfaces.get(pos.toImmutable());
                    }
                    if (expected != null && isPavementLayer(expected.layer())) {
                        put(byColumn, new MarkingSurface(
                            pos.toImmutable(), expected.layer(), edgeId, false));
                    }
                }
            }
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
            // MKC02: prefer owner / junction authority before crossing unrelated decks.
            MarkingSurface best = pick(atColumn, rule, preferredY, ownerEdgeId, true);
            if (best != null) {
                return Optional.of(best);
            }
            if (ownerEdgeId != null && !ownerEdgeId.isBlank()) {
                // Same owner only — do not fall back to another edge's deck.
                return Optional.ofNullable(pick(atColumn, rule, preferredY, ownerEdgeId, false));
            }
            return Optional.ofNullable(pick(atColumn, rule, preferredY, null, false));
        }

        private static MarkingSurface pick(
                TreeMap<Integer, MarkingSurface> atColumn,
                SurfaceRule rule,
                int preferredY,
                String ownerEdgeId,
                boolean requireOwnerOrJunction) {
            MarkingSurface best = null;
            int bestDist = Integer.MAX_VALUE;
            for (MarkingSurface surface : atColumn.values()) {
                if (!ruleAllows(rule, surface.layer())) {
                    continue;
                }
                if (requireOwnerOrJunction) {
                    boolean ownerMatch = ownerEdgeId != null
                        && !ownerEdgeId.isBlank()
                        && ownerEdgeId.equals(surface.ownerEdgeId());
                    if (!ownerMatch && !surface.junctionAuthority()) {
                        continue;
                    }
                } else if (ownerEdgeId != null && !ownerEdgeId.isBlank()
                        && surface.ownerEdgeId() != null
                        && !ownerEdgeId.equals(surface.ownerEdgeId())
                        && !surface.junctionAuthority()) {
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

        private static void put(
                Map<ColumnKey, TreeMap<Integer, MarkingSurface>> byColumn,
                MarkingSurface surface) {
            if (surface == null || surface.position() == null || surface.layer() == null) {
                return;
            }
            ColumnKey key = surface.column();
            TreeMap<Integer, MarkingSurface> atY = byColumn.computeIfAbsent(key, k -> new TreeMap<>());
            MarkingSurface existing = atY.get(surface.y());
            if (existing == null || preferSurface(surface, existing)) {
                atY.put(surface.y(), surface);
            }
        }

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
            if (candidate.layer() == RoadSolidLayer.ROAD && existing.layer() != RoadSolidLayer.ROAD) {
                return true;
            }
            return false;
        }

        private static boolean ruleAllows(SurfaceRule rule, RoadSolidLayer layer) {
            return switch (rule) {
                case ROAD_ONLY, ARROW_ROAD -> layer == RoadSolidLayer.ROAD;
                case CROSSWALK_TRAVEL -> layer == RoadSolidLayer.ROAD
                    || layer == RoadSolidLayer.SHOULDER
                    || layer == RoadSolidLayer.BIKE_LANE;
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
