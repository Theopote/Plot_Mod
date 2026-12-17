package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.SlabPlanner.Point;
import java.util.*;

/**
 * Design-time landward approach band (Phase 1.3A.3.1). Reuses {@link SlabPlanner#stepBand}
 * for parity-correct lateral snap. Does not alter Alignment, spans, deck, or abutment formal sets.
 */
final class BridgeApproach {
    /** Test counter for geometry cache / prepare hits. */
    static final java.util.concurrent.atomic.AtomicInteger prepareCalls =
        new java.util.concurrent.atomic.AtomicInteger();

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
        prepareCalls.incrementAndGet();
        if (!active(d)) return Footprint.empty();
        ApproachSpec spec = d.section().approach();
        Alignment a = d.alignment();
        if (a == null) throw new IllegalArgumentException("path_required");
        if (a.shape() != null) throw new IllegalArgumentException("path_combination");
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
            appendEnd(d, atNorm, width, length, start, outlines, "APPROACH_START");
        }
        if (spec.placement() == ApproachPlacement.END || spec.placement() == ApproachPlacement.BOTH) {
            boolean atNorm = swap;
            appendEnd(d, atNorm, width, length, end, outlines, "APPROACH_END");
        }
        if (!Collections.disjoint(start, end)) throw new IllegalArgumentException("approach_overlap");
        if ((long) start.size() + end.size() > ProbeBudget.MAX_COLUMNS)
            throw new IllegalArgumentException("terrain_budget");
        return new Footprint(Collections.unmodifiableSet(start), Collections.unmodifiableSet(end), List.copyOf(outlines));
    }

    private static void appendEnd(Design d, boolean atStart, int outerWidth, int length,
                                  Set<Cell> cells, List<Outline> outlines, String label) {
        if (d.section().approach().widthMode() != ApproachWidthMode.TAPERED) {
            cells.addAll(rasterBand(d, atStart, outerWidth, length));
            outlines.add(new Outline(label, bandOutline(d, atStart, outerWidth, length)));
            return;
        }
        int deck = (int) Math.round(d.section().width());
        // Limit each side to one block of narrowing per station.
        if (deck - outerWidth > 2 * (length - 1)) throw new IllegalArgumentException("approach_taper");
        for (int i = 0; i < length; i++) {
            int width = deck - (int) Math.round((deck - outerWidth) * (double) i / (length - 1));
            SlabPlanner.stepBand(d, atStart, width, 1, i + 1, (z, begin, end) -> {
                for (int x = begin; x < end; x++) {
                    if (Math.abs(x) > 30_000_000 || Math.abs(z) > 30_000_000)
                        throw new IllegalArgumentException("bounds");
                    cells.add(new Cell(x, z));
                    if (cells.size() > ProbeBudget.MAX_COLUMNS) throw new IllegalArgumentException("terrain_budget");
                }
            });
            outlines.add(new Outline(label, SlabPlanner.stepBandOutline(d, atStart, width, 1, i + 1)));
        }
        if (cells.isEmpty()) throw new IllegalArgumentException("approach");
    }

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
     * Landward band via {@link SlabPlanner#stepBand} (stepIndex=1) — same abutLateral parity snap
     * as stepped abutments. From deck end face landward; does not change bridge length.
     */
    static Set<Cell> rasterBand(Design d, boolean atNormalizedStart, int width, int length) {
        var cells = new LinkedHashSet<Cell>();
        SlabPlanner.stepBand(d, atNormalizedStart, width, length, 1, (z, start, end) -> {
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
        return SlabPlanner.stepBandOutline(d, atNormalizedStart, width, length, 1);
    }

    /** Orthogonal span of cells along the transverse axis (for width assertions). */
    static int transverseSpan(Set<Cell> cells, Alignment a) {
        if (cells.isEmpty()) return 0;
        boolean alongX = a.z1() == a.z2();
        IntSummaryStatistics s = cells.stream()
            .mapToInt(c -> alongX ? c.z() : c.x()).summaryStatistics();
        return s.getMax() - s.getMin() + 1;
    }
}
