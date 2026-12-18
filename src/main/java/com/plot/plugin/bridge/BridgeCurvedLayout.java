package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePath.Point;
import com.plot.plugin.bridge.BridgePlanner.*;
import com.plot.plugin.bridge.BridgeProject.Design;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import java.util.*;
import static com.plot.plugin.bridge.SlabPlanner.MAX_COLUMNS;
import static com.plot.plugin.bridge.SlabPlanner.MAX_WRITES;

/** Union the positive-area cell cover of each strip before emitting any layers. */
final class BridgeCurvedLayout {
    private record Strip(double start, double width) {}

    static Layout prepare(Design d) {
        var section = d.section();
        var path = BridgePath.construction(d.alignment(), section.width());
        var cache = new HashMap<Strip, Set<Cell>>();
        var occupied = new HashMap<Integer, Set<Cell>>();
        var sweeps = new ArrayList<Sweep>();
        Set<Cell> deck = null;
        int total = 0;
        for (Band band : BridgePlanner.bands(section, false)) {
            double left = section.width() / 2 - band.start();
            var cells = cache.computeIfAbsent(new Strip(band.start(), band.width()),
                ignored -> raster(path, left, left - band.width()));
            if (deck == null) deck = cells;
            if (!deck.containsAll(cells)) throw new IllegalArgumentException("bounds");
            int top = (int) (d.elevation() - band.depth()), bottom = top - (int) band.height();
            if (total + (long) cells.size() * (top - bottom) > MAX_WRITES)
                throw new IllegalArgumentException("budget");
            total += cells.size() * (top - bottom);
            for (int y = bottom; y < top; y++) {
                var layer = occupied.computeIfAbsent(y, ignored -> new HashSet<>());
                // Separate webs or flanges must still have an air gap after voxelization.
                for (var c : cells) {
                    int x = c.x(), z = c.z();
                    if (layer.contains(c) || layer.contains(new Cell(x - 1, z)) || layer.contains(new Cell(x + 1, z))
                            || layer.contains(new Cell(x, z - 1)) || layer.contains(new Cell(x, z + 1)))
                        throw new IllegalArgumentException("separation");
                }
                layer.addAll(cells);
            }
            var rows = new ArrayList<Span>();
            for (var c : cells) {
                int start = c.x();
                if (!rows.isEmpty() && rows.getLast().z() == c.z() && rows.getLast().end() == start)
                    start = rows.removeLast().start();
                rows.add(new Span(c.z(), start, c.x() + 1));
            }
            sweeps.add(new Sweep(List.copyOf(rows), bottom, top, band.role()));
        }
        return BridgePlanner.assemble(d, sweeps, total);
    }

    static Set<Cell> raster(BridgePath path, double left, double right) {
        var cells = new TreeSet<>(Comparator.comparingInt(Cell::z).thenComparingInt(Cell::x));
        var frames = path.frames();
        for (int i = 1; i < frames.size(); i++) {
            var a = frames.get(i - 1);
            var b = frames.get(i);
            cover(cells, a.offset(left), b.offset(left), b.offset(right), a.offset(right));
        }
        if (cells.isEmpty()) throw new IllegalArgumentException("path_required");
        return cells;
    }

    private static double snap(double v) {
        return Math.abs(v - Math.rint(v)) <= Math.max(1e-10, 4 * Math.ulp(v)) ? Math.rint(v) : v;
    }

    // A convex quad clipped to a row has extrema at vertices or row boundary intersections.
    static void cover(Set<Cell> cells, Point... quad) {
        double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
        for (var p : quad) {
            low = Math.min(low, snap(p.z()));
            high = Math.max(high, snap(p.z()));
        }
        for (int z = (int) Math.floor(low); z < high; z++) {
            double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < quad.length; i++) {
                var a = quad[i];
                var b = quad[(i + 1) % quad.length];
                double az = snap(a.z()), bz = snap(b.z());
                if (az >= z && az <= z + 1) {
                    min = Math.min(min, a.x());
                    max = Math.max(max, a.x());
                }
                for (int edge = z; edge <= z + 1; edge++) {
                    if (edge <= Math.min(az, bz) || edge >= Math.max(az, bz)) continue;
                    double x = a.x() + (b.x() - a.x()) * ((edge - az) / (bz - az));
                    min = Math.min(min, x);
                    max = Math.max(max, x);
                }
            }
            for (int x = (int) Math.floor(snap(min)); x < snap(max); x++) {
                cells.add(new Cell(x, z));
                if (cells.size() > MAX_COLUMNS) throw new IllegalArgumentException("budget");
            }
        }
    }
}
