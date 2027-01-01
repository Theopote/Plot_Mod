package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePlanner.*;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import java.util.*;

/** Local station coordinates and strip raster shared by straight and curved structural members.
 * The canonical axis follows SlabPlanner's sorted deck (or canonical BridgePath for curves). */
final class BridgeMembers {
    final Design design;
    final double length, width;
    private final SlabPlanner.Point[] deck;
    private final BridgePath path;
    private final double x0, z0, tx, tz;
    private final List<Sweep> sweeps;
    private int total;

    BridgeMembers(Design d, List<Sweep> deckSweeps, int deckSize) {
        if (d.profile() != null)
            throw new IllegalArgumentException("member_alignment");
        design = d;
        width = d.section().width();
        var a = d.alignment();
        if (a.shape() != null) {
            boolean reverse = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
            path = BridgePath.construction(reverse ? a.reversed() : a, width);
            length = path.length();
            deck = null;
            x0 = z0 = tx = tz = 0;
        } else {
            path = null;
            length = a.length();
            deck = SlabPlanner.outline(d);
            x0 = (deck[0].x() + deck[3].x()) / 2;
            z0 = (deck[0].z() + deck[3].z()) / 2;
            tx = (deck[1].x() - deck[0].x()) / length;
            tz = (deck[1].z() - deck[0].z()) / length;
        }
        sweeps = new ArrayList<>(deckSweeps);
        total = deckSize;
    }

    private double[] project(Cell c) {
        double closest = Double.POSITIVE_INFINITY, bestS = 0, bestU = 0;
        var frames = path.frames();
        for (int i = 1; i < frames.size(); i++) {
            var a = frames.get(i - 1);
            var b = frames.get(i);
            double dx = b.point().x() - a.point().x(), dz = b.point().z() - a.point().z();
            double segSq = dx * dx + dz * dz;
            double segLen = Math.sqrt(segSq);
            if (segLen > 1e-12) {
                double vx = c.x() + 0.5 - a.point().x(), vz = c.z() + 0.5 - a.point().z();
                double t = Math.clamp((vx * dx + vz * dz) / segSq, 0, 1);
                double dist = Math.hypot(vx - t * dx, vz - t * dz);
                if (dist < closest) {
                    closest = dist;
                    bestS = a.station() + t * (b.station() - a.station());
                    bestU = (dx * vz - dz * vx) / segLen;
                }
            }
        }
        return new double[]{Math.clamp(bestS, 0, length), bestU};
    }

    double station(Cell c) {
        if (path != null) return project(c)[0];
        return Math.clamp((c.x() + .5 - x0) * tx + (c.z() + .5 - z0) * tz, 0, length);
    }

    BridgeRod anchor(double s, double u, int y) {
        if (!Double.isFinite(s) || !Double.isFinite(u) || s < 0 || s > length || Math.abs(u) > width / 2)
            throw new IllegalArgumentException("bounds");
        if (path != null) {
            var f = path.at(s);
            return new BridgeRod((int) Math.floor(f.point().x() - f.tz() * u), y,
                (int) Math.floor(f.point().z() + f.tx() * u));
        }
        return new BridgeRod((int) Math.floor(x0 + tx * s - tz * u), y,
            (int) Math.floor(z0 + tz * s + tx * u));
    }

    double lateral(Cell c) {
        if (path != null) return project(c)[1];
        return (c.z() + .5 - z0) * tx - (c.x() + .5 - x0) * tz;
    }

    Set<Cell> strip(double start, double breadth) {
        if (start < 0 || breadth <= 0 || start + breadth > width) throw new IllegalArgumentException("bounds");
        if (path != null) {
            return BridgeCurvedLayout.raster(path, width / 2 - start, width / 2 - start - breadth);
        }
        var result = new LinkedHashSet<Cell>();
        var band = new Band(start, breadth, 0, 1, Role.MAIN_GIRDER);
        var polygon = SlabPlanner.strip(deck, width, start, start + breadth);
        SlabPlanner.scan(design.alignment(), width, band, polygon, (z, first, end) -> {
            for (int x = first; x < end; x++) {
                result.add(new Cell(x, z));
                if (result.size() > SlabPlanner.MAX_COLUMNS) throw new IllegalArgumentException("budget");
            }
        });
        return result;
    }

    void column(Cell c, int bottom, int top, Role role) {
        if (bottom >= top) throw new IllegalArgumentException("contact");
        if ((long) total + top - bottom > SlabPlanner.MAX_WRITES) throw new IllegalArgumentException("budget");
        total += top - bottom;
        sweeps.add(new Sweep(List.of(new Span(c.z(), c.x(), c.x() + 1)), bottom, top, role));
    }

    int size() { return total; }
    List<Sweep> sweeps() { return List.copyOf(sweeps); }
}
