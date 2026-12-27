package com.plot.plugin.earthwork.grading;
import com.plot.plugin.earthwork.geometry.EarthworkGeometryUtils;
import com.plot.api.geometry.Vec2d;
import com.plot.core.geometry.RegionGeometry;
import com.plot.core.geometry.shapes.Polygon;
import com.plot.plugin.earthwork.model.CompositionPolicy;
import com.plot.plugin.earthwork.model.EarthworkSite;
import com.plot.plugin.earthwork.model.GradingZone;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 检测场地内设计分区轮廓重叠。
 */
public final class ZoneOverlapAnalyzer {

    public record ZoneOverlap(
            String zoneIdA,
            String zoneNameA,
            int priorityA,
            double areaA,
            String zoneIdB,
            String zoneNameB,
            int priorityB,
            double areaB,
            int overlapCells) {

        public boolean involves(String zoneId) {
            return zoneIdA.equals(zoneId) || zoneIdB.equals(zoneId);
        }

        public String winnerZoneId() {
            return winnerZoneId(CompositionPolicy.DEFAULT);
        }

        public String winnerZoneName() {
            return winnerZoneName(CompositionPolicy.DEFAULT);
        }

        public String winnerZoneName(CompositionPolicy policy) {
            String winnerId = resolveWinner(policy);
            return winnerId.equals(zoneIdA) ? zoneNameA : zoneNameB;
        }

        /**
         * 按场地合成策略解析重叠区胜出分区。
         */
        public String resolveWinner(CompositionPolicy policy) {
            CompositionPolicy safePolicy = policy != null ? policy : CompositionPolicy.DEFAULT;
            return winnerZoneId(safePolicy);
        }

        private String winnerZoneId(CompositionPolicy policy) {
            String resolution = policy.getOverlapResolution();
            if (CompositionPolicy.OVERLAP_LARGEST_ZONE_WINS.equals(resolution)) {
                if (Math.abs(areaA - areaB) > 1e-6) {
                    return areaA > areaB ? zoneIdA : zoneIdB;
                }
            } else if (!CompositionPolicy.OVERLAP_HIGHEST_PRIORITY_WINS.equals(resolution)) {
                return winnerByPriorityThenArea();
            }
            return winnerByPriorityThenArea();
        }

        private String winnerByPriorityThenArea() {
            if (priorityA != priorityB) {
                return priorityA > priorityB ? zoneIdA : zoneIdB;
            }
            if (Math.abs(areaA - areaB) > 1e-6) {
                return areaA < areaB ? zoneIdA : zoneIdB;
            }
            return zoneIdA.compareToIgnoreCase(zoneIdB) <= 0 ? zoneIdA : zoneIdB;
        }
    }

    private ZoneOverlapAnalyzer() {
    }

    public static List<ZoneOverlap> findOverlaps(EarthworkSite site) {
        if (site == null || site.getZoneCount() < 2) {
            return List.of();
        }
        List<ZoneCandidate> candidates = new ArrayList<>();
        for (GradingZone zone : site.getGradingZones().values()) {
            if (zone == null || !zone.isEnabled()) {
                continue;
            }
            List<Vec2d> points = zone.getOuterPoints();
            if (points.size() < 3) {
                continue;
            }
            candidates.add(new ZoneCandidate(
                zone.getId(),
                zone.getName(),
                zone.getPriority(),
                Math.abs(zone.computeArea()),
                EarthworkGeometryUtils.toPolygon(points),
                zone.getGeometry()));
        }

        List<ZoneOverlap> overlaps = new ArrayList<>();
        for (int leftIndex = 0; leftIndex < candidates.size(); leftIndex++) {
            ZoneCandidate left = candidates.get(leftIndex);
            for (int rightIndex = leftIndex + 1; rightIndex < candidates.size(); rightIndex++) {
                ZoneCandidate right = candidates.get(rightIndex);
                int overlapCells = estimateOverlapCells(left, right);
                if (overlapCells <= 0) {
                    continue;
                }
                overlaps.add(new ZoneOverlap(
                    left.id(),
                    left.name(),
                    left.priority(),
                    left.area(),
                    right.id(),
                    right.name(),
                    right.priority(),
                    right.area(),
                    overlapCells));
            }
        }
        overlaps.sort(Comparator
            .comparingInt(ZoneOverlap::overlapCells).reversed()
            .thenComparing(ZoneOverlap::zoneNameA, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(ZoneOverlap::zoneNameB, String.CASE_INSENSITIVE_ORDER));
        return overlaps;
    }

    public static List<ZoneOverlap> findOverlapsInvolving(EarthworkSite site, String zoneId) {
        if (zoneId == null || zoneId.isBlank()) {
            return List.of();
        }
        return findOverlaps(site).stream()
            .filter(overlap -> overlap.involves(zoneId))
            .toList();
    }

    private static int estimateOverlapCells(ZoneCandidate left, ZoneCandidate right) {
        var lb = left.polygon().getBoundingBox();
        var rb = right.polygon().getBoundingBox();
        if (!lb.intersects(rb)) {
            return 0;
        }
        double minX = Math.max(lb.getMinX(), rb.getMinX());
        double maxX = Math.min(lb.getMaxX(), rb.getMaxX());
        double minZ = Math.max(lb.getMinY(), rb.getMinY());
        double maxZ = Math.min(lb.getMaxY(), rb.getMaxY());
        int x0 = (int) Math.floor(minX);
        int x1 = (int) Math.ceil(maxX);
        int z0 = (int) Math.floor(minZ);
        int z1 = (int) Math.ceil(maxZ);
        long spanX = (long) x1 - x0 + 1L;
        long spanZ = (long) z1 - z0 + 1L;
        if (spanX <= 0 || spanZ <= 0) {
            return 0;
        }
        long total = spanX * spanZ;
        int step = total > 16_384L ? Math.max(2, (int) Math.ceil(Math.sqrt(total / 4096.0))) : 1;
        int hits = 0;
        for (int x = x0; x <= x1; x += step) {
            double cx = x + 0.5 * step;
            for (int z = z0; z <= z1; z += step) {
                Vec2d probe = new Vec2d(cx, z + 0.5 * step);
                if (left.contains(probe) && right.contains(probe)) {
                    hits++;
                }
            }
        }
        return hits * step * step;
    }

    private static final class ZoneCandidate {
        private final String id;
        private final String name;
        private final int priority;
        private final double area;
        private final Polygon polygon;
        private final RegionGeometry geometry;
        private List<Vec2d> cells;

        private ZoneCandidate(
                String id,
                String name,
                int priority,
                double area,
                Polygon polygon,
                RegionGeometry geometry) {
            this.id = id;
            this.name = name;
            this.priority = priority;
            this.area = area;
            this.polygon = polygon;
            this.geometry = geometry;
        }

        private String id() {
            return id;
        }

        private String name() {
            return name;
        }

        private int priority() {
            return priority;
        }

        private double area() {
            return area;
        }

        private Polygon polygon() {
            return polygon;
        }

        private boolean contains(Vec2d point) {
            return EarthworkGeometryUtils.containsCanvasPoint(geometry, point);
        }

        private List<Vec2d> cells() {
            if (cells == null) {
                List<Vec2d> raw = EarthworkGeometryUtils.collectFootprintCellCenters(polygon.getPoints());
                if (geometry == null || !geometry.hasHoles()) {
                    cells = raw;
                } else {
                    List<Vec2d> filtered = new ArrayList<>(raw.size());
                    for (Vec2d point : raw) {
                        if (contains(point)) {
                            filtered.add(point);
                        }
                    }
                    cells = filtered;
                }
            }
            return cells;
        }
    }
}
