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
import com.plot.plugin.road.pipeline.corridor.JunctionElevationField;
import com.plot.plugin.road.pipeline.corridor.JunctionSurfaceExpectation;
import com.plot.plugin.road.pipeline.corridor.JunctionWorldFootprint;
import com.plot.plugin.road.pipeline.geometry.PathSegment;
import com.plot.plugin.road.pipeline.geometry.PathSegmentGeometry;
import com.plot.plugin.road.pipeline.marking.RoadMarkingGenerator;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.station.RoadStationing;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

    public void generateMarkings(
            JunctionBlocks blocks,
            RoadNode node,
            RoadNetwork network,
            List<RoadEdge> edges,
            List<Vec2d> junctionPolygon,
            int junctionY) {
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
        // MK07: 圆角路缘内缩必须与几何/铺装共用 JunctionCornerRadius 权威。
        double cornerRadius = JunctionCornerRadius.resolve(node, network, generator.getConfig()) * scale;
        double markingOrbit = markingOrbitRadius(junctionRadius, cornerRadius);
        MarkingSurfaceIndex surfaceIndex = MarkingSurfaceIndex.build(blocks, generator);

        boolean anySidewalk = edges.stream().anyMatch(edge ->
            RoadModelUtils.resolveCrossSectionAtNode(network, edge, node.getId(), generator.getConfig())
                .includeSidewalk);

        List<ApproachGeometry> approaches = buildApproachGeometries(node, edges, network);
        List<ApproachGeometry> railApproaches = new ArrayList<>();
        // Stop lines are stamped before this method — reserve their columns for arrow integrity.
        Set<ColumnKey> reservedColumns = new HashSet<>();
        for (var primitive : blocks.getSolids().primitives()) {
            if (primitive != null && primitive.layer() == RoadSolidLayer.MARKING) {
                reservedColumns.add(worldColumn(primitive.planPoint()));
            }
        }
        for (ApproachGeometry approach : approaches) {
            RoadEdge edge = approach.edge();
            Vec2d direction = approach.outward();
            if (direction.lengthSquared() < 1e-12) {
                continue;
            }

            ApproachStation stopSample = sampleApproach(
                network, edge, node.getId(), markingOrbit * STOP_LINE_INSET_RATIO, scale);
            ResolvedCrossSection stopCs = stopSample != null ? stopSample.crossSection()
                : RoadModelUtils.resolveCrossSectionAlongApproach(
                    network, edge, node.getId(), markingOrbit * STOP_LINE_INSET_RATIO, generator.getConfig());

            boolean railApproach = stopCs.centerLineStyle == CenterLineStyle.RAIL;
            if (railApproach) {
                railApproaches.add(approach);
                // 铁路延续与公路「延续标线」开关解耦：关标线不得掐断进路口铁轨
                generateContinuedRailApproach(
                    blocks, edge, node.getId(), junctionPolygon, junctionY, junctionRadius, stopCs, network);
                continue;
            }

            // 公路标线延续（中线/分道线）：路口广场内默认不铺；仅 ON 强制延续
            boolean continueMarkings = node.getContinuedMarkings().resolve(false);
            if (continueMarkings) {
                generateContinuedMarkings(
                    blocks, edge, node.getId(), junctionPolygon, junctionY, junctionRadius,
                    network, scale, surfaceIndex);
            }

            // 进口斑马线：有人行道的路口自动铺（城市平交），与广场内分道线分离
            boolean wantCrosswalk = node.getCrosswalks().resolve(
                stopCs.includeSidewalk || (junctionDegree >= 3 && anySidewalk));
            if (wantCrosswalk && (stopCs.includeSidewalk || anySidewalk)) {
                generateCrosswalk(
                    blocks, network, edge, node.getId(), markingOrbit, junctionY, scale,
                    surfaceIndex, reservedColumns);
            }

            // 转向箭头：三岔及以上路口按出口拓扑自动生成，不依赖用户开标线
            boolean wantArrows = node.getTurnArrows().resolve(junctionDegree >= 3);
            if (wantArrows) {
                TurnOptions turns = resolveTurnOptions(approach, approaches);
                generateTurnArrows(
                    blocks, network, edge, node.getId(), approach.outward(), markingOrbit,
                    junctionY, turns, scale, surfaceIndex, reservedColumns);
            }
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
            MarkingSurfaceIndex surfaceIndex) {
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        List<Vec2d> centerline = RoadPlanGeometry.resolveEdgeCenterline(network, edge);
        // Outward from the junction node — alongFromNode matches resolveCrossSectionAlongApproach.
        List<Vec2d> outward = RoadJunctionGeometry.extractApproachCenterline(
            centerline, edge, nodeId, junctionRadius * 1.35);
        if (outward.size() < 2) {
            return;
        }
        outward = densifyPolyline(outward, CONTINUED_SAMPLE_STEP_BLOCKS * scale);
        if (outward.size() < 2) {
            return;
        }

        Vec2d pavementLeft = pavementLeftNormal(network, edge, nodeId);
        // Match ordinary road markings: offsets apply along -chainLeftNormal.
        Vec2d lateralAxis = pavementLeft.multiply(-1.0);
        Set<String> columnDecisions = new HashSet<>();
        double alongFromNode = 0.0;
        for (int i = 0; i < outward.size(); i++) {
            if (i > 0) {
                alongFromNode += outward.get(i - 1).distance(outward.get(i));
            }
            ResolvedCrossSection local = RoadModelUtils.resolveCrossSectionAlongApproach(
                network, edge, nodeId, alongFromNode, generator.getConfig());
            if (local.centerLineStyle == CenterLineStyle.RAIL) {
                continue;
            }
            // MKA02: empty passes = markings off at this station — do not fall back.
            List<RoadMarkingPasses.Pass> localPasses = RoadMarkingPasses.fromCrossSection(local);
            if (localPasses.isEmpty()) {
                continue;
            }
            double chainageBlocks = canonicalChainageBlocks(network, edge, nodeId, alongFromNode, scale);
            String centerMat = local.markingMaterial != null
                ? local.markingMaterial
                : ResolvedCrossSection.DEFAULT_MARKING_MATERIAL;
            String dividerMat = ResolvedCrossSection.DEFAULT_MARKING_MATERIAL;
            for (RoadMarkingPasses.Pass pass : localPasses) {
                boolean gap = !pass.solid() && RoadMarkingPasses.isDashedGapAtChainage(chainageBlocks);
                Vec2d point = outward.get(i).add(lateralAxis.multiply(pass.offset() * scale));
                if (junctionPolygon != null
                    && junctionPolygon.size() >= 3
                    && !RoadGeometryUtils.pointInPolygon(point, junctionPolygon)) {
                    continue;
                }
                BlockPos col = generator.toBlockPos(point, 0);
                String decisionKey = col.getX() + "," + col.getZ() + "@" + pass.offset();
                if (!columnDecisions.add(decisionKey)) {
                    continue;
                }
                if (gap) {
                    continue;
                }
                String material = pass.center() ? centerMat : dividerMat;
                addMarking(blocks, point, junctionY, material, SurfaceRule.ROAD_ONLY, surfaceIndex);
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
            Set<ColumnKey> reservedColumns) {
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        double centerAlong = markingOrbit * CROSSWALK_INSET_RATIO;
        for (int stripe = 0; stripe < CROSSWALK_STRIPE_COUNT; stripe++) {
            double stripeAlong = centerAlong
                + (stripe - (CROSSWALK_STRIPE_COUNT - 1) / 2.0) * CROSSWALK_STRIPE_PITCH_BLOCKS * scale;
            ApproachStation sample = sampleApproach(network, edge, nodeId, Math.max(0.0, stripeAlong), scale);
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
                if (addMarking(blocks, point, junctionY, null, SurfaceRule.CROSSWALK_TRAVEL, surfaceIndex)) {
                    reservedColumns.add(worldColumn(point));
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
            Set<ColumnKey> reservedColumns) {
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        ApproachStation sample = sampleApproach(
            network, edge, nodeId, markingOrbit * ARROW_OUTSET_RATIO, scale);
        if (sample == null) {
            return;
        }
        ResolvedCrossSection crossSection = sample.crossSection();
        Vec2d unit = outward.normalize();
        // Pavement laterals use design-chain left normal; arrow "left/right" uses travel-into.
        Vec2d pavementLeft = sample.pavementLeftNormal();
        Vec2d travelLeft = unit.multiply(-1.0).perpendicular();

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

        // MKA08: try full glyph sets; drop whole arrows when contour does not fit.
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
            Set<ColumnKey> glyphColumns = new HashSet<>();
            for (int i = 0; i < attempt.size(); i++) {
                double lateralCanvas = startOffset + i * spacing;
                double lateralBlocks = lateralCanvas / scale;
                if (lateralBlocks < roadMin - 0.5 || lateralBlocks > roadMax + 0.5) {
                    fits = false;
                    break;
                }
                Vec2d origin = sample.center().add(pavementLeft.multiply(lateralCanvas));
                List<Vec2d> glyph = arrowGlyphPoints(origin, unit, travelLeft, attempt.get(i), scale);
                for (Vec2d point : glyph) {
                    ColumnKey key = worldColumn(point);
                    if (reservedColumns.contains(key) || glyphColumns.contains(key)) {
                        fits = false;
                        break;
                    }
                    // Contour must stay inside carriageway laterals (project onto pavement left).
                    Vec2d delta = point.subtract(sample.center());
                    double lat = delta.dot(pavementLeft) / scale;
                    if (lat < roadMin - 0.75 || lat > roadMax + 0.75) {
                        fits = false;
                        break;
                    }
                    if (!surfaceIndex.allows(key, SurfaceRule.ARROW_ROAD)
                            && surfaceIndex.strict()) {
                        fits = false;
                        break;
                    }
                    glyphColumns.add(key);
                }
                if (!fits) {
                    break;
                }
                glyphs.add(glyph);
            }
            if (!fits) {
                continue;
            }
            for (List<Vec2d> glyph : glyphs) {
                for (Vec2d point : glyph) {
                    if (addMarking(blocks, point, junctionY, null, SurfaceRule.ARROW_ROAD, surfaceIndex)) {
                        reservedColumns.add(worldColumn(point));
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
        MarkingSurfaceIndex surfaceIndex = MarkingSurfaceIndex.build(blocks, generator);

        if (edges != null) {
            for (RoadEdge edge : edges) {
                double alongOrbit = markingOrbit * STOP_LINE_INSET_RATIO;
                ApproachStation sample = sampleApproach(network, edge, node.getId(), alongOrbit, scale);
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
                        surfaceIndex);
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
     * MKA05/MKA06: world ColumnKey via {@link RoadGenerator#toBlockPos}; markings only on
     * successfully paved columns with an allowed surface layer.
     */
    private boolean addMarking(
            JunctionBlocks blocks,
            Vec2d point,
            int fallbackY,
            String materialId,
            SurfaceRule rule,
            MarkingSurfaceIndex surfaceIndex) {
        if (blocks == null || point == null || rule == null) {
            return false;
        }
        ColumnKey key = worldColumn(point);
        if (surfaceIndex != null && surfaceIndex.strict() && !surfaceIndex.allows(key, rule)) {
            return false;
        }
        JunctionElevationField field = blocks.elevationField();
        int y = fallbackY;
        if (field != null && !field.targetYByColumn().isEmpty()) {
            y = field.surfaceY(key);
        }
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
     * Sample centerline / tangent / pavement left-normal / local section at a distance
     * measured outward from the junction node along the real approach polyline.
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
        List<Vec2d> outward = RoadJunctionGeometry.extractApproachCenterline(
            centerline, edge, nodeId, Math.max(target + scale, target * 1.35 + 1.0));
        if (outward.size() < 2) {
            outward = densifyPolyline(
                List.of(nodePosition(network, nodeId), farApproachPoint(centerline, edge, nodeId)),
                CONTINUED_SAMPLE_STEP_BLOCKS * scale);
        } else {
            outward = densifyPolyline(outward, CONTINUED_SAMPLE_STEP_BLOCKS * Math.max(scale, 0.25));
        }
        if (outward.size() < 2) {
            return null;
        }
        double traveled = 0.0;
        int index = 0;
        for (int i = 1; i < outward.size(); i++) {
            double step = outward.get(i - 1).distance(outward.get(i));
            if (traveled + step >= target - 1e-9) {
                index = i;
                break;
            }
            traveled += step;
            index = i;
        }
        Vec2d center = outward.get(index);
        Vec2d tangentOut = sampleTangent(outward, index);
        if (tangentOut.lengthSquared() < 1e-12) {
            tangentOut = new Vec2d(1, 0);
        } else {
            tangentOut = tangentOut.normalize();
        }
        ResolvedCrossSection cs = RoadModelUtils.resolveCrossSectionAlongApproach(
            network, edge, nodeId, target, generator.getConfig());
        Vec2d pavementLeft = pavementLeftNormal(network, edge, nodeId);
        return new ApproachStation(center, tangentOut, pavementLeft, cs, target);
    }

    private static Vec2d nodePosition(RoadNetwork network, String nodeId) {
        RoadNode node = network.getNode(nodeId);
        return node != null ? node.getPosition() : new Vec2d(0, 0);
    }

    private static Vec2d farApproachPoint(List<Vec2d> centerline, RoadEdge edge, String nodeId) {
        if (nodeId.equals(edge.getStartNodeId())) {
            return centerline.get(Math.min(1, centerline.size() - 1));
        }
        return centerline.get(Math.max(0, centerline.size() - 2));
    }

    private Vec2d pavementLeftNormal(RoadNetwork network, RoadEdge edge, String nodeId) {
        CrossSectionBuildContext ctx = CrossSectionBuildContext.forEdge(
            network, edge, generator.getConfig());
        boolean forward = ctx.samplingOriented().forward();
        List<Vec2d> centerline = RoadPlanGeometry.resolveEdgeCenterline(network, edge);
        if (centerline == null || centerline.size() < 2) {
            return new Vec2d(0, 1);
        }
        int i0;
        int i1;
        if (nodeId != null && nodeId.equals(edge.getEndNodeId())) {
            i0 = centerline.size() - 2;
            i1 = centerline.size() - 1;
        } else {
            i0 = 0;
            i1 = 1;
        }
        PathSegment segment = new PathSegment(centerline.get(i0), centerline.get(i1));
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
        /** Arrows may sit on approach ROAD just outside the plaza stamp. */
        ARROW_ROAD
    }

    /**
     * Successful pavement ownership for marking attachment (MKA05/MKA06).
     * Built from {@link JunctionSurfaceExpectation} plus already-stamped pavement solids.
     */
    private static final class MarkingSurfaceIndex {
        private final Map<ColumnKey, RoadSolidLayer> layerByColumn;
        private final JunctionWorldFootprint footprint;
        private final boolean strict;

        private MarkingSurfaceIndex(
                Map<ColumnKey, RoadSolidLayer> layerByColumn,
                JunctionWorldFootprint footprint,
                boolean strict) {
            this.layerByColumn = layerByColumn;
            this.footprint = footprint;
            this.strict = strict;
        }

        static MarkingSurfaceIndex build(JunctionBlocks blocks, RoadGenerator generator) {
            Map<ColumnKey, RoadSolidLayer> layers = new HashMap<>();
            JunctionWorldFootprint footprint = blocks != null && blocks.constructionContext() != null
                ? blocks.constructionContext().footprint()
                : JunctionWorldFootprint.empty();
            if (blocks != null && blocks.validationManifest() != null) {
                for (JunctionSurfaceExpectation expectation : blocks.validationManifest().surfaceExpectations()) {
                    if (expectation == null || expectation.position() == null
                            || expectation.expectedLayer() == null) {
                        continue;
                    }
                    ColumnKey key = new ColumnKey(
                        expectation.position().getX(), expectation.position().getZ());
                    layers.put(key, preferPavement(layers.get(key), expectation.expectedLayer()));
                }
            }
            if (blocks != null && generator != null) {
                for (var primitive : blocks.getSolids().primitives()) {
                    if (primitive == null || !isPavementLayer(primitive.layer())) {
                        continue;
                    }
                    BlockPos pos = generator.toBlockPos(primitive.planPoint(), 0);
                    ColumnKey key = new ColumnKey(pos.getX(), pos.getZ());
                    layers.put(key, preferPavement(layers.get(key), primitive.layer()));
                }
            }
            boolean strict = footprint != null && !footprint.isEmpty();
            return new MarkingSurfaceIndex(layers, footprint, strict);
        }

        boolean strict() {
            return strict;
        }

        boolean allows(ColumnKey key, SurfaceRule rule) {
            if (!strict) {
                return true;
            }
            if (key == null || rule == null) {
                return false;
            }
            RoadSolidLayer layer = layerByColumn.get(key);
            if (layer != null) {
                return switch (rule) {
                    case ROAD_ONLY, ARROW_ROAD -> layer == RoadSolidLayer.ROAD;
                    case CROSSWALK_TRAVEL -> layer == RoadSolidLayer.ROAD
                        || layer == RoadSolidLayer.SHOULDER
                        || layer == RoadSolidLayer.BIKE_LANE;
                };
            }
            var role = footprint.elevationRole(key);
            // Approach corridor beyond the plaza stamp is often CLEARANCE_ONLY or OUTSIDE —
            // edge pavement owns those columns. Still deny unstamped pave-core/fillet/seam
            // (failed / CLEAR_DENIED junction construction).
            return role == JunctionWorldFootprint.ElevationRole.OUTSIDE
                || role == JunctionWorldFootprint.ElevationRole.CLEARANCE_ONLY;
        }

        private static boolean isPavementLayer(RoadSolidLayer layer) {
            return layer == RoadSolidLayer.ROAD
                || layer == RoadSolidLayer.SHOULDER
                || layer == RoadSolidLayer.BIKE_LANE
                || layer == RoadSolidLayer.SIDEWALK
                || layer == RoadSolidLayer.MEDIAN;
        }

        private static RoadSolidLayer preferPavement(RoadSolidLayer existing, RoadSolidLayer next) {
            if (existing == null) {
                return next;
            }
            if (existing == RoadSolidLayer.ROAD || next == null) {
                return existing;
            }
            if (next == RoadSolidLayer.ROAD) {
                return next;
            }
            return existing;
        }
    }
}
