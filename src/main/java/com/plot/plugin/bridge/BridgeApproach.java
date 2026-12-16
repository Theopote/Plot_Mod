package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.SlabPlanner.Point;
import java.util.*;

/**
 * Design-time landward approach band (Phase 1.3A.3.1). Does not alter Alignment, spans, deck,
 * or abutment formal sets and never enters construct writes.
 */
final class BridgeApproach {
    private BridgeApproach() {}

    static boolean active(Design d) {
        var a = d.section().approach();
        return a != null && a.enabled();
    }

    record Outline(String label, Point[] polygon) {}

    record Footprint(Set<Cell> start, Set<Cell> end, List<Outline> outlines) {
        static Footprint empty() {
            return new Footprint(Set.of(), Set.of(), List.of());
        }
    }

    static Footprint prepare(Design d) {
        if (!active(d)) return Footprint.empty();
        ApproachSpec spec = d.section().approach();
        Alignment a = d.alignment();
        if (a == null) throw new IllegalArgumentException("path_required");
        int width = spec.resolvedWidth(d.section().width());
        int length = spec.length();
        int ends = spec.placement() == ApproachPlacement.BOTH ? 2 : 1;
        if ((long) width * length * ends > ProbeBudget.MAX_COLUMNS)
            throw new IllegalArgumentException("terrain_budget");
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        var start = new LinkedHashSet<Cell>();
        var end = new LinkedHashSet<Cell>();
        var outlines = new ArrayList<Outline>();
        if (spec.placement() == ApproachPlacement.START || spec.placement() == ApproachPlacement.BOTH) {
            boolean atNorm = !swap;
            start.addAll(rasterBand(d, atNorm, width, length));
            outlines.add(new Outline("APPROACH_START", bandOutline(d, atNorm, width, length)));
        }
        if (spec.placement() == ApproachPlacement.END || spec.placement() == ApproachPlacement.BOTH) {
            boolean atNorm = swap;
            end.addAll(rasterBand(d, atNorm, width, length));
            outlines.add(new Outline("APPROACH_END", bandOutline(d, atNorm, width, length)));
        }
        if ((long) start.size() + end.size() > ProbeBudget.MAX_COLUMNS)
            throw new IllegalArgumentException("terrain_budget");
        return new Footprint(Set.copyOf(start), Set.copyOf(end), List.copyOf(outlines));
    }

    /** Continuous outlines for canvas (geometry cache only). */
    static List<Outline> outlineRects(Design d) {
        return prepare(d).outlines();
    }

    static Set<Cell> allCells(Footprint foot) {
        var u = new LinkedHashSet<Cell>();
        u.addAll(foot.start());
        u.addAll(foot.end());
        return u;
    }

    /**
     * Landward band of {@code length} from the deck end face, width centered on path.
     * Same START/END user-path semantics as abutments (swap → BOTH physical cells match).
     */
    static Set<Cell> rasterBand(Design d, boolean atNormalizedStart, int width, int length) {
        var cells = new LinkedHashSet<Cell>();
        approachBand(d, atNormalizedStart, width, length, (z, start, end) -> {
            for (int x = start; x < end; x++) {
                if (Math.abs(x) > 30_000_000 || Math.abs(z) > 30_000_000)
                    throw new IllegalArgumentException("bounds");
                cells.add(new Cell(x, z));
            }
        });
        if (cells.isEmpty()) throw new IllegalArgumentException("approach");
        return cells;
    }

    static Point[] bandOutline(Design d, boolean atNormalizedStart, int width, int length) {
        Frame f = frame(d, atNormalizedStart, width);
        return SlabPlanner.orientedOutline(f.sx, f.sz, f.ox * length, f.oz * length, f.half);
    }

    private static void approachBand(Design d, boolean atNormalizedStart, int width, int length,
                                     SlabPlanner.Row row) {
        Frame f = frame(d, atNormalizedStart, width);
        SlabPlanner.orientedRect(f.sx, f.sz, f.ox * length, f.oz * length, f.half, row);
    }

    private record Frame(double sx, double sz, double ox, double oz, double half) {}

    private static Frame frame(Design d, boolean atNormalizedStart, int width) {
        Alignment a = d.alignment();
        Point[] deck = SlabPlanner.outline(d);
        Point landLeft, landRight;
        if (atNormalizedStart) {
            landLeft = deck[0];
            landRight = deck[3];
        } else {
            landLeft = deck[1];
            landRight = deck[2];
        }
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        double x0 = swap ? a.x2() : a.x1(), z0 = swap ? a.z2() : a.z1();
        double x1 = swap ? a.x1() : a.x2(), z1 = swap ? a.z1() : a.z2();
        double dx = x1 - x0, dz = z1 - z0;
        double len = Math.hypot(dx, dz);
        if (len < 1e-9) throw new IllegalArgumentException("approach");
        double ox = atNormalizedStart ? -dx / len : dx / len;
        double oz = atNormalizedStart ? -dz / len : dz / len;
        double mx = (landLeft.x() + landRight.x()) / 2, mz = (landLeft.z() + landRight.z()) / 2;
        // Prefer deck lateral span; for CUSTOM width use ±width/2 about path.
        double deckHalf = Math.hypot(landRight.x() - landLeft.x(), landRight.z() - landLeft.z()) / 2;
        double half = width == Math.round(d.section().width()) ? deckHalf : width / 2.0;
        return new Frame(mx, mz, ox, oz, half);
    }
}
