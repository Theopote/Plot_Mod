package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePlacementPlan.*;
import com.plot.plugin.bridge.BridgeProject.*;
import java.util.ArrayList;
import java.util.UUID;

/** Pure scan conversion. Integer X/Z are cell boundaries, not cell centers. */
public final class SlabPlanner {
    public static final int MAX_COLUMNS = 4096;
    public static final int MAX_WRITES = 8192;
    private static final int MAX_ROWS = 1024;

    public record Point(double x, double z) {}
    public record Palette(String surface, String body) {}

    public interface Site {
        void checkColumn(int x, int z, int bottom, int top);
        String verifyMaterial(String spec);
    }

    private SlabPlanner() {}

    public static Palette palette(Design d, Site site) {
        var materials = d.section().materials();
        return new Palette(site.verifyMaterial(materials.get(Role.DECK_SURFACE)),
            site.verifyMaterial(materials.get(Role.DECK_BODY)));
    }

    public static Point[] outline(Design d) {
        Alignment a = d.alignment();
        if (a == null) throw new IllegalArgumentException("path_required");
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        double x = swap ? a.x2() : a.x1(), z = swap ? a.z2() : a.z1();
        double u = swap ? a.x1() : a.x2(), v = swap ? a.z1() : a.z2();
        double half = d.section().width() / 2;
        // Snap transverse origin only for cardinal directions, preserving exact odd/even widths.
        if (x == u) x = u = Math.floor(x - half + 0.5) + half;
        if (z == v) z = v = Math.floor(z - half + 0.5) + half;
        double nx = (z - v) / a.length() * half, nz = (u - x) / a.length() * half;
        return new Point[]{new Point(x + nx, z + nz), new Point(u + nx, v + nz),
            new Point(u - nx, v - nz), new Point(x - nx, z - nz)};
    }

    private interface Row { void visit(int z, int start, int end); }

    // The intersection of a convex polygon with a unit-height strip projects to one interval.
    // Extrema occur at vertices or at edge intersections with the two strip boundaries.
    private static void scan(Point[] points, Row row) {
        double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
        for (Point p : points) {
            if (!(Math.abs(p.x) <= 30_000_000 && Math.abs(p.z) <= 30_000_000))
                throw new IllegalArgumentException("bounds");
            lo = Math.min(lo, p.z);
            hi = Math.max(hi, p.z);
        }
        if (Math.ceil(hi) - Math.floor(lo) > MAX_ROWS) throw new IllegalArgumentException("budget");
        for (int z = (int) Math.floor(lo); z < Math.ceil(hi); z++) {
            double left = Double.POSITIVE_INFINITY, right = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < 4; i++) {
                Point p = points[i], q = points[(i + 1) % 4];
                if (p.z >= z && p.z <= z + 1) {
                    left = Math.min(left, p.x);
                    right = Math.max(right, p.x);
                }
                for (int k = z; k <= z + 1; k++) {
                    if (k <= Math.min(p.z, q.z) || k >= Math.max(p.z, q.z)) continue;
                    double x = p.x + (q.x - p.x) * ((k - p.z) / (q.z - p.z));
                    left = Math.min(left, x);
                    right = Math.max(right, x);
                }
            }
            if (right > left) row.visit(z, (int) Math.floor(left), (int) Math.ceil(right));
        }
    }

    public static BridgePlacementPlan plan(Design d, Key key, UUID job, Site site) {
        if (!key.bridge().equals(d.id()) || key.revision() != d.revision()) throw new IllegalArgumentException("expired");
        if (d.alignment() == null) throw new IllegalArgumentException("path_required");
        Section section = d.section();
        if (section.spanCount() != 1) throw new IllegalArgumentException("single");
        if (d.elevation() != Math.rint(d.elevation()) || section.thickness() != Math.rint(section.thickness())
                || section.width() != Math.rint(section.width())) throw new IllegalArgumentException("integer");
        if (Math.abs(d.elevation()) > 30_000_000) throw new IllegalArgumentException("bounds");
        int top = (int) d.elevation(), thickness = (int) section.thickness();
        double area = d.alignment().length() * section.width();
        if (area > MAX_COLUMNS || area * thickness > MAX_WRITES || d.alignment().length() > MAX_ROWS)
            throw new IllegalArgumentException("budget");
        Point[] points = outline(d);
        int[] count = {0};
        scan(points, (z, start, end) -> {
            count[0] += end - start;
            if (count[0] > MAX_COLUMNS || (long) count[0] * thickness > MAX_WRITES)
                throw new IllegalArgumentException("budget");
        });
        if (count[0] == 0) throw new IllegalArgumentException("path_required");
        Palette palette = palette(d, site);
        scan(points, (z, start, end) -> {
            for (int x = start; x < end; x++) site.checkColumn(x, z, top - thickness, top);
        });
        var writes = new ArrayList<Write>(count[0] * thickness);
        scan(points, (z, start, end) -> {
            for (int x = start; x < end; x++) {
                for (int y = top - thickness; y < top; y++)
                    writes.add(new Write(x, y, z, y == top - 1 ? palette.surface : palette.body));
            }
        });
        return new BridgePlacementPlan(key, job, writes, java.util.List.of(), MaterialStatus.VERIFIED);
    }
}
