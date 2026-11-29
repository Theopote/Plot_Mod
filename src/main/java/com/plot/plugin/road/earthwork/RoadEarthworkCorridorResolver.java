package com.plot.plugin.road.earthwork;

import com.plot.api.geometry.Vec2d;
import com.plot.core.geometry.RegionGeometry;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.alignment.RoadPlanGeometry;
import com.plot.plugin.road.geometry.RoadCorridorGeometry;
import com.plot.plugin.road.geometry.RoadCorridorGeometryBuilder;
import com.plot.plugin.road.geometry.RoadCorridorWidth;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadModelUtils;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.section.ResolvedCrossSection;

import java.util.List;
import java.util.Objects;

/**
 * 从道路几何解析土方走廊轮廓与中心线。
 */
public final class RoadEarthworkCorridorResolver {

    private RoadEarthworkCorridorResolver() {
    }

    public static List<Vec2d> resolveOutline(
            RoadNetwork network,
            RoadEdge edge,
            RoadSystemConfig config,
            int extraMarginBlocks) {
        return resolveRegion(network, edge, config, extraMarginBlocks).outerRing();
    }

    /**
     * Full corridor region (outer + holes). Empty when geometry is invalid or self-intersecting.
     */
    public static RegionGeometry resolveRegion(
            RoadNetwork network,
            RoadEdge edge,
            RoadSystemConfig config,
            int extraMarginBlocks) {
        if (network == null || edge == null || config == null) {
            return RegionGeometry.empty();
        }
        List<Vec2d> centerline = RoadPlanGeometry.resolveEdgeCenterline(network, edge);
        if (centerline.size() < 2) {
            return RegionGeometry.empty();
        }
        double halfWidth = resolveCorridorHalfWidth(network, edge, config, extraMarginBlocks);
        if (halfWidth <= 0.0) {
            return RegionGeometry.empty();
        }
        boolean closed = isEdgeCorridorClosed(network, edge);
        RoadCorridorGeometry geometry = buildCorridorGeometry(centerline, halfWidth, closed);
        return RoadCorridorGeometryBuilder.toRegionGeometry(geometry);
    }

    public static List<Vec2d> resolveCenterline(RoadNetwork network, RoadEdge edge) {
        if (network == null || edge == null) {
            return List.of();
        }
        return RoadPlanGeometry.resolveEdgeCenterline(network, edge);
    }

    public static double resolveCorridorHalfWidth(
            RoadNetwork network,
            RoadEdge edge,
            RoadSystemConfig config,
            int extraMarginBlocks) {
        ResolvedCrossSection crossSection = RoadModelUtils.resolveCrossSection(network, edge, config);
        double halfWidth = RoadCorridorWidth.pavementHalfWidthBlocks(crossSection);
        return halfWidth + Math.max(0, extraMarginBlocks);
    }

    public static RoadCorridorGeometry buildCorridorGeometry(
            List<Vec2d> centerline,
            double halfWidth,
            boolean closed) {
        return RoadCorridorGeometryBuilder.build(centerline, halfWidth, closed);
    }

    public static List<Vec2d> buildCorridorPolygon(List<Vec2d> centerline, double halfWidth) {
        return buildCorridorPolygon(centerline, halfWidth, RoadCorridorGeometryBuilder.isGeometricallyClosed(centerline));
    }

    public static List<Vec2d> buildCorridorPolygon(List<Vec2d> centerline, double halfWidth, boolean closed) {
        RoadCorridorGeometry geometry = buildCorridorGeometry(centerline, halfWidth, closed);
        return geometry.primaryFillContour();
    }

    /**
     * Edge-level closure only: a single edge is closed when it is a self-loop or its own
     * centerline closes. Belonging to a LOOP road does not make every edge closed.
     */
    static boolean isEdgeCorridorClosed(RoadNetwork network, RoadEdge edge) {
        if (network == null || edge == null) {
            return false;
        }
        String start = edge.getStartNodeId();
        String end = edge.getEndNodeId();
        if (start != null && Objects.equals(start, end)) {
            return true;
        }
        List<Vec2d> centerline = RoadPlanGeometry.resolveEdgeCenterline(network, edge);
        return RoadCorridorGeometryBuilder.isGeometricallyClosed(centerline);
    }
}
