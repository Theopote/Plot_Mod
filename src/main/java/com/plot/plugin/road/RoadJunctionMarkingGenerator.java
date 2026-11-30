package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.alignment.RoadJunctionCenterlineResolver;
import com.plot.plugin.road.alignment.RoadPlanGeometry;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadModelUtils;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.pipeline.corridor.JunctionElevationField;
import com.plot.plugin.road.pipeline.corridor.JunctionWorldFootprint;
import com.plot.plugin.road.pipeline.marking.RoadMarkingGenerator;
import com.plot.plugin.road.pipeline.corridor.ColumnKey;
import com.plot.plugin.road.solid.RoadSolidLayer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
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

        boolean anySidewalk = edges.stream().anyMatch(edge ->
            RoadModelUtils.resolveCrossSectionAtNode(network, edge, node.getId(), generator.getConfig())
                .includeSidewalk);

        List<ApproachGeometry> approaches = buildApproachGeometries(node, edges, network);
        List<ApproachGeometry> railApproaches = new ArrayList<>();
        for (ApproachGeometry approach : approaches) {
            RoadEdge edge = approach.edge();
            double alongOrbit = markingOrbit;
            ResolvedCrossSection crossSection = RoadModelUtils.resolveCrossSectionAlongApproach(
                network, edge, node.getId(), alongOrbit, generator.getConfig());
            Vec2d direction = approach.outward();
            if (direction.lengthSquared() < 1e-12) {
                continue;
            }

            boolean railApproach = crossSection.centerLineStyle == CenterLineStyle.RAIL;
            if (railApproach) {
                railApproaches.add(approach);
                // 铁路延续与公路「延续标线」开关解耦：关标线不得掐断进路口铁轨
                generateContinuedRailApproach(
                    blocks, edge, node.getId(), junctionPolygon, junctionY, junctionRadius, crossSection, network);
                continue;
            }

            // 公路标线延续（中线/分道线）：路口广场内默认不铺；仅 ON 强制延续
            boolean continueMarkings = node.getContinuedMarkings().resolve(false);
            if (continueMarkings) {
                generateContinuedMarkings(
                    blocks, edge, node.getId(), junctionPolygon, junctionY, junctionRadius,
                    crossSection, network, scale);
            }

            // 进口斑马线：有人行道的路口自动铺（城市平交），与广场内分道线分离
            boolean wantCrosswalk = node.getCrosswalks().resolve(
                crossSection.includeSidewalk || (junctionDegree >= 3 && anySidewalk));
            if (wantCrosswalk && (crossSection.includeSidewalk || anySidewalk)) {
                generateCrosswalk(blocks, center, direction, markingOrbit, junctionY, crossSection, scale);
            }

            // 转向箭头：三岔及以上路口按出口拓扑自动生成，不依赖用户开标线
            boolean wantArrows = node.getTurnArrows().resolve(junctionDegree >= 3);
            if (wantArrows) {
                TurnOptions turns = resolveTurnOptions(approach, approaches);
                generateTurnArrows(
                    blocks, center, direction, markingOrbit, junctionY, turns, crossSection, scale);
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
            ResolvedCrossSection crossSection,
            RoadNetwork network,
            double unitsPerBlock) {
        if (crossSection.centerLineStyle == CenterLineStyle.RAIL) {
            // 铁路走 generateContinuedRailApproach，避免被公路标线开关误伤
            generateContinuedRailApproach(
                blocks, edge, nodeId, junctionPolygon, junctionY, junctionRadius, crossSection, network);
            return;
        }
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        List<Vec2d> centerline = RoadPlanGeometry.resolveEdgeCenterline(network, edge);
        List<Vec2d> outward = RoadJunctionGeometry.extractApproachCenterline(
            centerline, edge, nodeId, junctionRadius * 1.35);
        if (outward.size() < 2) {
            return;
        }

        List<Vec2d> inward = new ArrayList<>(outward);
        Collections.reverse(inward);
        inward = densifyPolyline(inward, CONTINUED_SAMPLE_STEP_BLOCKS * scale);
        if (inward.size() < 2) {
            return;
        }
        List<RoadMarkingPasses.Pass> passes = RoadMarkingPasses.fromCrossSection(crossSection);
        double along = 0.0;
        for (int i = 0; i < inward.size(); i++) {
            if (i > 0) {
                along += inward.get(i - 1).distance(inward.get(i));
            }
            double chainageBlocks = along / scale;
            // Local section at this station along the approach (MK05).
            ResolvedCrossSection local = RoadModelUtils.resolveCrossSectionAlongApproach(
                network, edge, nodeId, along, generator.getConfig());
            if (local.centerLineStyle == CenterLineStyle.RAIL) {
                continue;
            }
            List<RoadMarkingPasses.Pass> localPasses = RoadMarkingPasses.fromCrossSection(local);
            if (localPasses.isEmpty()) {
                localPasses = passes;
            }
            Vec2d tangent = sampleTangent(inward, i);
            if (tangent.lengthSquared() < 1e-12) {
                continue;
            }
            Vec2d leftNormal = tangent.normalize().perpendicular();
            Vec2d lateral = leftNormal.multiply(-1.0);
            for (RoadMarkingPasses.Pass pass : localPasses) {
                if (!pass.solid() && RoadMarkingPasses.isDashedGapAtChainage(chainageBlocks)) {
                    continue;
                }
                Vec2d point = inward.get(i).add(lateral.multiply(pass.offset() * scale));
                if (junctionPolygon != null
                    && junctionPolygon.size() >= 3
                    && !RoadGeometryUtils.pointInPolygon(point, junctionPolygon)) {
                    continue;
                }
                addMarking(blocks, point, junctionY);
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
            Vec2d center,
            Vec2d direction,
            double junctionRadius,
            int junctionY,
            ResolvedCrossSection crossSection,
            double unitsPerBlock) {
        Vec2d unit = direction.normalize();
        // Match pavement laterals: left-of-travel-into-junction (same as PathSegmentGeometry.leftNormal).
        Vec2d leftNormal = unit.multiply(-1.0).perpendicular();
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        // MK04: traverse carriageway + both shoulders + bike lanes (connect sidewalks),
        // but do not paint onto the sidewalk band itself.
        int roadMin = RoadDimensionUtils.minLateralOffset(crossSection.carriagewayWidth);
        int roadMax = RoadDimensionUtils.maxLateralOffset(crossSection.carriagewayWidth);
        int outerTravel = (crossSection.includeShoulder ? Math.max(0, crossSection.shoulderWidth) : 0)
            + (crossSection.includeBikeLane ? Math.max(0, crossSection.bikeLaneWidth) : 0);
        int minLat = roadMin - outerTravel;
        int maxLat = roadMax + outerTravel;

        Vec2d crosswalkCenter = center.add(unit.multiply(junctionRadius * CROSSWALK_INSET_RATIO));
        // Solid stripe every other world block along the approach → visible gaps.
        for (int stripe = 0; stripe < CROSSWALK_STRIPE_COUNT; stripe++) {
            double along = (stripe - (CROSSWALK_STRIPE_COUNT - 1) / 2.0)
                * CROSSWALK_STRIPE_PITCH_BLOCKS * scale;
            Vec2d stripeOrigin = crosswalkCenter.add(unit.multiply(along));
            for (int lateral = minLat; lateral <= maxLat; lateral++) {
                addMarking(blocks, stripeOrigin.add(leftNormal.multiply(lateral * scale)), junctionY);
            }
        }
    }

    private void generateTurnArrows(
            JunctionBlocks blocks,
            Vec2d center,
            Vec2d direction,
            double junctionRadius,
            int junctionY,
            TurnOptions turns,
            ResolvedCrossSection crossSection,
            double unitsPerBlock) {
        Vec2d unit = direction.normalize();
        Vec2d leftNormal = unit.multiply(-1.0).perpendicular();
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        Vec2d arrowBase = center.add(unit.multiply(junctionRadius * ARROW_OUTSET_RATIO));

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

        // MK06: fit arrows into carriageway; drop extras on narrow roads.
        int roadMin = RoadDimensionUtils.minLateralOffset(crossSection.carriagewayWidth);
        int roadMax = RoadDimensionUtils.maxLateralOffset(crossSection.carriagewayWidth);
        double carriagewaySpan = (roadMax - roadMin + 1) * scale;
        double spacing = ARROW_SPACING_BLOCKS * scale;
        int maxArrows = Math.max(1, (int) Math.floor((carriagewaySpan + 1e-9) / Math.max(spacing, 1e-9)));
        if (kinds.size() > maxArrows) {
            // Prefer straight, then left, then right when truncating.
            List<TurnKind> trimmed = new ArrayList<>(maxArrows);
            for (TurnKind preferred : List.of(TurnKind.STRAIGHT, TurnKind.LEFT, TurnKind.RIGHT)) {
                if (kinds.contains(preferred) && trimmed.size() < maxArrows) {
                    trimmed.add(preferred);
                }
            }
            kinds = trimmed;
        }
        if (kinds.isEmpty()) {
            return;
        }

        double startOffset = -((kinds.size() - 1) * spacing) / 2.0;
        for (int i = 0; i < kinds.size(); i++) {
            double lateralCanvas = startOffset + i * spacing;
            // Keep glyph origin inside carriageway laterals (pavement leftNormal basis).
            double lateralBlocks = lateralCanvas / scale;
            if (lateralBlocks < roadMin - 0.5 || lateralBlocks > roadMax + 0.5) {
                continue;
            }
            Vec2d origin = arrowBase.add(leftNormal.multiply(lateralCanvas));
            placeArrowGlyph(blocks, origin, unit, leftNormal, junctionY, kinds.get(i), scale);
        }
    }

    private void placeArrowGlyph(
            JunctionBlocks blocks,
            Vec2d base,
            Vec2d outward,
            Vec2d perpendicular,
            int junctionY,
            TurnKind kind,
            double unitsPerBlock) {
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        // 箭头指向路口（-outward）；尺寸按世界方块
        Vec2d into = outward.multiply(-1.0);
        switch (kind) {
            case STRAIGHT -> {
                Vec2d tip = base.add(into.multiply(2.0 * scale));
                Vec2d wingL = base.add(into.multiply(0.8 * scale)).add(perpendicular.multiply(0.6 * scale));
                Vec2d wingR = base.add(into.multiply(0.8 * scale)).subtract(perpendicular.multiply(0.6 * scale));
                Vec2d tail = base.subtract(into.multiply(1.2 * scale));
                addMarking(blocks, tip, junctionY);
                addMarking(blocks, wingL, junctionY);
                addMarking(blocks, wingR, junctionY);
                addMarking(blocks, tail, junctionY);
                addMarking(blocks, base, junctionY);
            }
            case LEFT -> {
                Vec2d mid = base.add(into.multiply(1.0 * scale));
                Vec2d tip = mid.add(perpendicular.multiply(1.4 * scale));
                Vec2d wingA = tip.subtract(into.multiply(0.5 * scale)).subtract(perpendicular.multiply(0.3 * scale));
                Vec2d wingB = tip.add(into.multiply(0.5 * scale)).subtract(perpendicular.multiply(0.3 * scale));
                Vec2d tail = base.subtract(into.multiply(1.0 * scale));
                addMarking(blocks, base, junctionY);
                addMarking(blocks, mid, junctionY);
                addMarking(blocks, tip, junctionY);
                addMarking(blocks, wingA, junctionY);
                addMarking(blocks, wingB, junctionY);
                addMarking(blocks, tail, junctionY);
            }
            case RIGHT -> {
                Vec2d mid = base.add(into.multiply(1.0 * scale));
                Vec2d tip = mid.subtract(perpendicular.multiply(1.4 * scale));
                Vec2d wingA = tip.subtract(into.multiply(0.5 * scale)).add(perpendicular.multiply(0.3 * scale));
                Vec2d wingB = tip.add(into.multiply(0.5 * scale)).add(perpendicular.multiply(0.3 * scale));
                Vec2d tail = base.subtract(into.multiply(1.0 * scale));
                addMarking(blocks, base, junctionY);
                addMarking(blocks, mid, junctionY);
                addMarking(blocks, tip, junctionY);
                addMarking(blocks, wingA, junctionY);
                addMarking(blocks, wingB, junctionY);
                addMarking(blocks, tail, junctionY);
            }
        }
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
        Vec2d center = node.getPosition();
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

        var centerlineResolver = RoadJunctionCenterlineResolver.forNetwork(network);
        if (edges != null) {
            for (RoadEdge edge : edges) {
                double alongOrbit = markingOrbit * STOP_LINE_INSET_RATIO;
                ResolvedCrossSection crossSection = RoadModelUtils.resolveCrossSectionAlongApproach(
                    network, edge, node.getId(), alongOrbit, generator.getConfig());
                if (crossSection.centerLineStyle == CenterLineStyle.RAIL) {
                    continue;
                }

                List<Vec2d> centerline = centerlineResolver.apply(edge);
                Vec2d direction = RoadJunctionGeometry.computeApproachDirection(centerline, edge, node.getId());
                if (direction.lengthSquared() < 1e-12) {
                    continue;
                }

                Vec2d unit = direction.normalize();
                // Pavement-consistent basis: left of travel into the junction.
                Vec2d leftNormal = unit.multiply(-1.0).perpendicular();
                // MK03: signed carriageway laterals — not symmetric ceil(halfWidth).
                int minLat = RoadDimensionUtils.minLateralOffset(crossSection.carriagewayWidth);
                int maxLat = RoadDimensionUtils.maxLateralOffset(crossSection.carriagewayWidth);
                Vec2d stopCenter = center.add(unit.multiply(alongOrbit));

                for (int lateral = minLat; lateral <= maxLat; lateral++) {
                    addMarking(
                        blocks,
                        stopCenter.add(leftNormal.multiply(lateral * scale)),
                        junctionY);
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
     * MK08: stamp marking at the paved column's design surface Y when the elevation field is live;
     * skip columns outside the junction pavement footprint.
     */
    private void addMarking(JunctionBlocks blocks, Vec2d point, int fallbackY) {
        if (blocks == null || point == null) {
            return;
        }
        JunctionElevationField field = blocks.elevationField();
        JunctionWorldFootprint footprint = blocks.constructionContext() != null
            ? blocks.constructionContext().footprint()
            : null;
        if (footprint != null && !footprint.isEmpty()) {
            int wx = (int) Math.floor(point.x);
            int wz = (int) Math.floor(point.y);
            // Prefer elevation-field column resolver when available via surfaceY path.
            var role = footprint.elevationRole(new ColumnKey(wx, wz));
            if (role == JunctionWorldFootprint.ElevationRole.OUTSIDE
                    || role == JunctionWorldFootprint.ElevationRole.CLEARANCE_ONLY) {
                // Also try rounded column — identity canvas often uses block centers.
                int rx = (int) Math.round(point.x);
                int rz = (int) Math.round(point.y);
                role = footprint.elevationRole(new ColumnKey(rx, rz));
                if (role == JunctionWorldFootprint.ElevationRole.OUTSIDE
                        || role == JunctionWorldFootprint.ElevationRole.CLEARANCE_ONLY) {
                    return;
                }
            }
        }
        // Inactive / empty elevation fields (unit tests, early callers) keep fallbackY.
        int y = fallbackY;
        if (field != null && !field.targetYByColumn().isEmpty()) {
            y = field.surfaceY(point);
        }
        blocks.getSolids().add(point, y, RoadSolidLayer.MARKING);
    }

    record ApproachGeometry(RoadEdge edge, Vec2d outward) {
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
}
