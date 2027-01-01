package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePlanner.*;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import java.util.*;

/** Repeated bents share the production double-pier terrain scan and its foundation gates. */
public record BridgeTrestle(Brace brace, int height, int beamDepth) {
    public enum Brace { NONE, SINGLE, CROSS }

    public BridgeTrestle {
        if (brace == null || height < 2 || height > 24 || beamDepth < 1 || beamDepth > 4)
            throw new IllegalArgumentException("trestle_size");
    }

    private static Cell center(Set<Cell> cells) {
        double x = cells.stream().mapToInt(Cell::x).average().orElseThrow();
        double z = cells.stream().mapToInt(Cell::z).average().orElseThrow();
        return cells.stream().min(Comparator.<Cell>comparingDouble(c -> Math.hypot(c.x() - x, c.z() - z))
            .thenComparingInt(Cell::x).thenComparingInt(Cell::z)).orElseThrow();
    }

    Layout build(Design d, List<Sweep> deck, int total) {
        var spec = d.section().support();
        if (spec == null || spec.type() != Pier.DOUBLE || !BridgeSupports.active(d) || d.profile() != null
                || BridgeAbutments.active(d) || BridgeApproach.active(d))
            throw new IllegalArgumentException("trestle_size");
        var outline = new HashSet<Cell>();
        for (var row : deck.getFirst().rows()) for (int x = row.start(); x < row.end(); x++)
            outline.add(new Cell(x, row.z()));
        var layout = BridgeSupports.prepare(d, total, List.of(outline));
        int count = BridgeSpans.count(d);
        var path = d.alignment().shape() == null ? null : BridgePath.construction(d.alignment(), d.section().width());
        var sweeps = new ArrayList<>(deck);
        int base = layout.top(), beam = base + height;
        for (int i = 1; i < count; i++) {
            var station = layout.stations().get(i - 1);
            if (!outline.containsAll(station.cap())) throw new IllegalArgumentException("contact");
            for (var c : station.cap()) {
                sweeps.add(new Sweep(List.of(new Span(c.z(), c.x(), c.x() + 1)), beam, beam + beamDepth, Role.TRANSOM));
                total += beamDepth;
            }
            for (var c : station.feet()) {
                sweeps.add(new Sweep(List.of(new Span(c.z(), c.x(), c.x() + 1)), base, beam, Role.BENT_POST));
                total += height;
            }
            if (total > SlabPlanner.MAX_WRITES) throw new IllegalArgumentException("budget");
            if (brace == Brace.NONE) continue;
            var a = center(BridgeSupports.rectangle(d, path, count, i, -spec.spacing() / 2.0, spec.width(), spec.depth()));
            var b = center(BridgeSupports.rectangle(d, path, count, i, spec.spacing() / 2.0, spec.width(), spec.depth()));
            if (a.x() > b.x() || a.x() == b.x() && a.z() > b.z()) { var tmp = a; a = b; b = tmp; }
            var rods = new TreeSet<BridgeRod>();
            BridgeRod.trace(new BridgeRod(a.x(), base, a.z()), new BridgeRod(b.x(), beam - 1, b.z()), rods::add);
            if (brace == Brace.CROSS)
                BridgeRod.trace(new BridgeRod(b.x(), base, b.z()), new BridgeRod(a.x(), beam - 1, a.z()), rods::add);
            int added = 0;
            for (var p : rods) {
                var c = new Cell(p.x(), p.z());
                if (station.feet().contains(c)) continue;
                if (!station.cap().contains(c)) throw new IllegalArgumentException("contact");
                sweeps.add(new Sweep(List.of(new Span(c.z(), c.x(), c.x() + 1)), p.y(), p.y() + 1, Role.BRACE));
                added++;
            }
            if (added < (height >= 4 ? 2 : 1)) throw new IllegalArgumentException("trestle_size");
            total += added;
            if (total > SlabPlanner.MAX_WRITES) throw new IllegalArgumentException("budget");
        }
        return new Layout(d, List.copyOf(sweeps), total, layout, null);
    }
}
