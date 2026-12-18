package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePlanner.*;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import java.util.*;

/** Local station coordinates and strip raster shared by straight structural members.
 * The canonical axis follows SlabPlanner's sorted, snapped deck (regardless of user direction). */
final class BridgeMembers {
    final Design design;
    final double length, width;
    private final SlabPlanner.Point[] deck;
    private final double x0, z0, tx, tz;
    private final List<Sweep> sweeps;
    private int total;

    BridgeMembers(Design d, List<Sweep> deckSweeps, int deckSize) {
        if (d.alignment().shape() != null || d.profile() != null)
            throw new IllegalArgumentException("member_alignment");
        design = d;
        length = d.alignment().length();
        width = d.section().width();
        deck = SlabPlanner.outline(d);
        x0 = (deck[0].x() + deck[3].x()) / 2;
        z0 = (deck[0].z() + deck[3].z()) / 2;
        tx = (deck[1].x() - deck[0].x()) / length;
        tz = (deck[1].z() - deck[0].z()) / length;
        sweeps = new ArrayList<>(deckSweeps);
        total = deckSize;
    }

    double station(Cell c) {
        return Math.clamp((c.x() + .5 - x0) * tx + (c.z() + .5 - z0) * tz, 0, length);
    }

    BridgeRod anchor(double s, double u, int y) {
        if (!Double.isFinite(s) || !Double.isFinite(u) || s < 0 || s > length || Math.abs(u) > width / 2)
            throw new IllegalArgumentException("bounds");
        return new BridgeRod((int) Math.floor(x0 + tx * s - tz * u), y,
            (int) Math.floor(z0 + tz * s + tx * u));
    }

    double lateral(Cell c) {
        return (c.z() + .5 - z0) * tx - (c.x() + .5 - x0) * tz;
    }

    Set<Cell> strip(double start, double breadth) {
        if (start < 0 || breadth <= 0 || start + breadth > width) throw new IllegalArgumentException("bounds");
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
