package com.plot.plugin.road.overlay;

import com.plot.api.world.ICoordinateService;
import com.plot.core.model.Shape;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGeometryUtils;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadTopologyMode;
import com.plot.plugin.road.station.RoadLoopSeamService;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 从路网与拾取状态合成画布道路叠加层条目。 */
public final class RoadOverlayController {

    private RoadOverlayController() {
    }

    public static List<RoadOverlayEntry> snapshot(
            RoadNetwork network,
            RoadSystemConfig config,
            ICoordinateService coordinates,
            long networkRevision,
            LinkedHashSet<String> selectedRoadIds,
            String primaryRoadId,
            List<Shape> pickCandidatePaths,
            boolean pickSessionActive,
            Set<String> previewedRoadIds,
            boolean includeSlopeBatterOverlay) {
        return snapshot(
            network,
            config,
            coordinates,
            networkRevision,
            selectedRoadIds,
            primaryRoadId,
            pickCandidatePaths,
            pickSessionActive,
            previewedRoadIds,
            includeSlopeBatterOverlay,
            null);
    }

    public static List<RoadOverlayEntry> snapshot(
            RoadNetwork network,
            RoadSystemConfig config,
            ICoordinateService coordinates,
            long networkRevision,
            LinkedHashSet<String> selectedRoadIds,
            String primaryRoadId,
            List<Shape> pickCandidatePaths,
            boolean pickSessionActive,
            Set<String> previewedRoadIds,
            boolean includeSlopeBatterOverlay,
            RoadOverlayWarningCache warningCache) {
        if (network == null || config == null) {
            return List.of();
        }
        RoadOverlayWarningCache cache = warningCache != null ? warningCache : new RoadOverlayWarningCache();
        Set<String> warnings = cache.warnings(network, networkRevision);
        Set<String> previewed = previewedRoadIds != null ? previewedRoadIds : Set.of();
        List<RoadOverlayEntry> entries = new ArrayList<>();

        for (Road road : network.getRoads().values()) {
            if (road == null) {
                continue;
            }
            // Main road outline stays on hard pavement; slope batter is a separate overlay ring.
            com.plot.plugin.road.geometry.RoadCorridorGeometry corridor =
                RoadOverlayGeometry.resolveRoadCorridorGeometry(
                    network, road, config, coordinates, false);
            if (corridor.centerline().size() < 2) {
                continue;
            }
            List<com.plot.api.geometry.Vec2d> centerline =
                RoadOverlayGeometry.resolvePlanCenterline(network, road);
            if (centerline.size() < 2) {
                centerline = corridor.centerline();
            }
            com.plot.api.geometry.Vec2d profileSeam = null;
            if (road.getTopologyMode() == RoadTopologyMode.LOOP
                    && road.getId().equals(primaryRoadId)) {
                profileSeam = RoadLoopSeamService.overlayPosition(network, road);
            }
            com.plot.plugin.road.geometry.RoadCorridorGeometry slopeBatter = includeSlopeBatterOverlay
                ? RoadOverlayGeometry.resolveRoadSlopeBatterGeometry(
                    network, road, config, coordinates, corridor)
                : null;
            entries.add(new RoadOverlayEntry(
                road.getId(),
                road.getName(),
                corridor,
                List.copyOf(centerline),
                resolveRoadState(
                    road.getId(),
                    selectedRoadIds,
                    primaryRoadId,
                    warnings,
                    previewed),
                profileSeam,
                slopeBatter,
                RoadOverlayGeometry.resolveSpiralHighlightSegments(network, road)));
        }

        appendPickCandidates(
            entries, pickCandidatePaths, config, coordinates, pickSessionActive, includeSlopeBatterOverlay);
        entries.sort(Comparator.comparingInt(entry -> entry.state().renderPriority()));
        return entries;
    }

    private static void appendPickCandidates(
            List<RoadOverlayEntry> entries,
            List<Shape> pickCandidatePaths,
            RoadSystemConfig config,
            ICoordinateService coordinates,
            boolean pickSessionActive,
            boolean includeSlopeBatterOverlay) {
        if (pickCandidatePaths == null || pickCandidatePaths.isEmpty()) {
            return;
        }
        RoadOverlayState state = pickSessionActive
            ? RoadOverlayState.PICK_ACTIVE
            : RoadOverlayState.CANDIDATE;
        for (Shape path : pickCandidatePaths) {
            if (!RoadGeometryUtils.isAdoptablePath(path)) {
                continue;
            }
            com.plot.plugin.road.geometry.RoadCorridorGeometry corridor =
                RoadOverlayGeometry.resolvePathCorridorGeometry(
                    path, config, coordinates, false);
            if (corridor.primaryFillContour().size() < 3) {
                continue;
            }
            com.plot.plugin.road.geometry.RoadCorridorGeometry slopeBatter = includeSlopeBatterOverlay
                ? RoadOverlayGeometry.resolvePathSlopeBatterGeometry(
                    path, config, coordinates, corridor)
                : null;
            entries.add(new RoadOverlayEntry(
                "shape:" + path.getId(),
                path.getId(),
                corridor,
                RoadOverlayGeometry.resolveShapeCenterline(path),
                state,
                null,
                slopeBatter));
        }
    }

    static RoadOverlayState resolveRoadState(
            String roadId,
            LinkedHashSet<String> selectedRoadIds,
            String primaryRoadId,
            Set<String> warningRoadIds,
            Set<String> previewedRoadIds) {
        if (roadId != null && warningRoadIds.contains(roadId)) {
            return RoadOverlayState.WARNING;
        }
        if (roadId != null && previewedRoadIds.contains(roadId)) {
            return RoadOverlayState.PREVIEWED;
        }
        if (roadId != null && roadId.equals(primaryRoadId)) {
            return RoadOverlayState.PRIMARY;
        }
        if (selectedRoadIds != null && selectedRoadIds.contains(roadId)) {
            return RoadOverlayState.SELECTED;
        }
        return RoadOverlayState.REGISTERED;
    }

    /** 画布点击命中测试：返回最上层道路 id（不含 shape: 前缀候选）。 */
    public static String hitTestRoad(
            List<RoadOverlayEntry> entries,
            double worldX,
            double worldY) {
        RoadOverlayEntry hit = hitTestEntry(entries, worldX, worldY);
        if (hit == null || hit.roadId().startsWith("shape:")) {
            return null;
        }
        return hit.roadId();
    }

    /** 画布点击命中测试：道路走廊与认领候选路径（shape: 前缀）。 */
    public static RoadOverlayEntry hitTestEntry(
            List<RoadOverlayEntry> entries,
            double worldX,
            double worldY) {
        if (entries == null || entries.isEmpty()) {
            return null;
        }
        for (int i = entries.size() - 1; i >= 0; i--) {
            RoadOverlayEntry entry = entries.get(i);
            if (RoadOverlayGeometry.containsPoint(entry.corridorGeometry(), worldX, worldY)) {
                return entry;
            }
        }
        return null;
    }

    public static LinkedHashSet<String> collectRoadsInBox(
            List<RoadOverlayEntry> entries,
            double minX,
            double minY,
            double maxX,
            double maxY,
            boolean leftToRight) {
        LinkedHashSet<String> roadIds = new LinkedHashSet<>();
        if (entries == null || entries.isEmpty()) {
            return roadIds;
        }
        for (RoadOverlayEntry entry : entries) {
            if (entry == null || entry.roadId().startsWith("shape:")) {
                continue;
            }
            if (matchesBox(entry.corridorPoints(), minX, minY, maxX, maxY, leftToRight)) {
                roadIds.add(entry.roadId());
            }
        }
        return roadIds;
    }

    public static LinkedHashSet<String> collectShapeIdsInBox(
            List<RoadOverlayEntry> entries,
            double minX,
            double minY,
            double maxX,
            double maxY,
            boolean leftToRight) {
        LinkedHashSet<String> shapeIds = new LinkedHashSet<>();
        if (entries == null || entries.isEmpty()) {
            return shapeIds;
        }
        for (RoadOverlayEntry entry : entries) {
            if (entry == null || !entry.roadId().startsWith("shape:")) {
                continue;
            }
            if (matchesBox(entry.corridorPoints(), minX, minY, maxX, maxY, leftToRight)) {
                shapeIds.add(entry.roadId().substring("shape:".length()));
            }
        }
        return shapeIds;
    }

    private static boolean matchesBox(
            List<com.plot.api.geometry.Vec2d> polygon,
            double minX,
            double minY,
            double maxX,
            double maxY,
            boolean leftToRight) {
        return leftToRight
            ? RoadOverlayGeometry.polygonContainedInRect(polygon, minX, minY, maxX, maxY)
            : RoadOverlayGeometry.polygonIntersectsRect(polygon, minX, minY, maxX, maxY);
    }
}
