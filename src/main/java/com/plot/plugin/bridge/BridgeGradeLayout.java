package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePlanner.*;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import java.util.*;

/** Resolve one height per deck column before any terrain reads or world mutation. */
final class BridgeGradeLayout {
    private final BridgePath path;
    private final BridgeProfile profile;
    private final int start;

    private BridgeGradeLayout(Design d) {
        var a = d.alignment();
        boolean reverse = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        path = BridgePath.construction(reverse ? a.reversed() : a, d.section().width());
        profile = reverse ? d.profile().reversed((int) d.elevation()) : d.profile();
        start = reverse ? d.profile().endY() : (int) d.elevation();
    }

    private int walk(int x, int z) {
        double closest = Double.POSITIVE_INFINITY, station = 0;
        var frames = path.frames();
        for (int i = 1; i < frames.size(); i++) {
            var a = frames.get(i - 1);
            var b = frames.get(i);
            double dx = b.point().x() - a.point().x(), dz = b.point().z() - a.point().z();
            double vx = x + .5 - a.point().x(), vz = z + .5 - a.point().z();
            double t = Math.clamp((vx * dx + vz * dz) / (dx * dx + dz * dz), 0, 1);
            double distance = Math.hypot(vx - t * dx, vz - t * dz);
            if (distance < closest) {
                closest = distance;
                station = a.station() + t * (b.station() - a.station());
            }
        }
        return (int) Math.round(profile.continuous(start, Math.clamp(station / path.length(), 0, 1)));
    }

    private static Set<Cell> footprint(Sweep sweep) {
        var cells = new LinkedHashSet<Cell>();
        for (var row : sweep.rows()) for (int x = row.start(); x < row.end(); x++)
            cells.add(new Cell(x, row.z()));
        return cells;
    }

    /** Connect one-block flanges on the high side of each step. The lower plate extends
     * outward. The upper plate may extend inward only when an open layer remains. */
    private static int connectFlanges(Design d, List<Sweep> original, Map<Cell, Integer> heights,
                                      List<Sweep> result, int total) {
        int depth = d.section().girderHeight();
        if (depth == 0) return total;
        int ceiling = BeamLevels.of(d).deckUnderside();
        var webs = new HashSet<Cell>();
        for (var sweep : original) {
            if (sweep.role() == Role.MAIN_GIRDER && sweep.top() < ceiling && sweep.bottom() > ceiling - depth)
                webs.addAll(footprint(sweep));
        }
        for (var sweep : original) {
            if (sweep.role() != Role.MAIN_GIRDER || sweep.top() - sweep.bottom() != 1) continue;
            boolean bottom = sweep.bottom() == ceiling - depth;
            if (!bottom && sweep.top() != ceiling) continue;
            var cells = footprint(sweep);
            for (var c : cells) {
                int x = c.x(), z = c.z(), walk = heights.get(c);
                if (!bottom && webs.contains(c)) continue;
                for (var other : List.of(new Cell(x - 1, z), new Cell(x + 1, z),
                        new Cell(x, z - 1), new Cell(x, z + 1))) {
                    if (!cells.contains(other) || heights.get(other) >= walk) continue;
                    if (!bottom && depth <= 3) throw new IllegalArgumentException("profile_combination");
                    if (++total > SlabPlanner.MAX_WRITES) throw new IllegalArgumentException("budget");
                    int top = sweep.bottom() + walk - (int) d.elevation();
                    result.add(new Sweep(List.of(new Span(z, x, x + 1)), top - 1, top, Role.MAIN_GIRDER));
                    break;
                }
            }
        }
        return total;
    }

    private static BridgeSupports.Layout supports(Design d, List<Set<Cell>> bearings,
                                                   Map<Cell, Integer> underside, int total) {
        if (!BridgeSupports.active(d)) return null;
        var layout = BridgeSupports.prepare(d, total, bearings);
        var levels = new LinkedHashMap<Cell, BridgeSupports.CapLevel>();
        int height = d.section().support().capHeight();
        for (var station : layout.stations()) {
            int lowest = Integer.MAX_VALUE;
            for (var c : station.cap()) {
                var y = underside.get(c);
                if (y == null) throw new BridgeSupports.Problem("contact", c);
                lowest = Math.min(lowest, y);
            }
            // A horizontal base carries the full shaft footprint. Step only under bearings,
            // leaving the open space between the two girders above the cap.
            int bottom = lowest - height;
            for (var c : station.cap()) {
                int top = bearings.stream().anyMatch(b -> b.contains(c)) ? underside.get(c) : lowest;
                if (top - lowest > 1) throw new BridgeSupports.Problem("profile_grade", c);
                total += top - bottom;
                if (total > SlabPlanner.MAX_WRITES) throw new IllegalArgumentException("budget");
                levels.put(c, new BridgeSupports.CapLevel(bottom, top));
            }
        }
        return new BridgeSupports.Layout(layout.top(), layout.bottom(), layout.stations(), levels);
    }

    private static BridgeAbutments.Footprint abutments(Design d, List<Set<Cell>> bearings,
            Map<Cell, Integer> underside, BridgeSupports.Layout supports) {
        if (!BridgeAbutments.active(d)) return null;
        var exclusive = new HashSet<Cell>();
        if (supports != null) for (var station : supports.stations()) {
            exclusive.addAll(station.cap());
            exclusive.addAll(station.feet());
        }
        var foot = BridgeAbutments.prepare(d, exclusive, bearings);
        var tops = new LinkedHashMap<Cell, Integer>();
        for (var entry : foot.targetTop().entrySet()) {
            var c = entry.getKey();
            int shift = foot.end().contains(c) ? d.endWalkY() - (int) d.elevation() : 0;
            int top = entry.getValue() + shift;
            boolean body = foot.bodyStart().contains(c) || foot.bodyEnd().contains(c);
            // Use the actual stepped bottom plate at contact. Keep extensions at their
            // own end elevation; a wing intersecting another leg must never cut it.
            if (body && bearings.stream().anyMatch(b -> b.contains(c))) top = underside.get(c);
            if (top > underside.getOrDefault(c, Integer.MAX_VALUE))
                throw new BridgeSupports.Problem("abutment_overlap", c);
            tops.put(c, top);
        }
        return new BridgeAbutments.Footprint(foot.start(), foot.end(), foot.bodyStart(), foot.bodyEnd(),
            Map.copyOf(tops), foot.bearingTop());
    }

    static Layout prepare(Design d, List<Sweep> sweeps, int total) {
        if (d.section().thickness() < 2)
            throw new IllegalArgumentException("profile_combination");
        var grade = new BridgeGradeLayout(d);
        var heights = new HashMap<Cell, Integer>();
        for (var row : sweeps.getFirst().rows()) for (int x = row.start(); x < row.end(); x++)
            heights.put(new Cell(x, row.z()), grade.walk(x, row.z()));
        heights.forEach((cell, y) -> {
            int x = cell.x(), z = cell.z();
            if (Math.abs(y - heights.getOrDefault(new Cell(x + 1, z), y)) > 1
                    || Math.abs(y - heights.getOrDefault(new Cell(x, z + 1), y)) > 1)
                throw new IllegalArgumentException("profile_grade");
        });
        var result = new ArrayList<Sweep>();
        for (var sweep : sweeps) {
            var rows = new TreeMap<Integer, List<Span>>();
            for (var row : sweep.rows()) {
                int x = row.start();
                while (x < row.end()) {
                    int first = x, y = heights.get(new Cell(x++, row.z()));
                    while (x < row.end() && heights.get(new Cell(x, row.z())) == y) x++;
                    rows.computeIfAbsent(y - (int) d.elevation(), k -> new ArrayList<>())
                        .add(new Span(row.z(), first, x));
                }
            }
            rows.forEach((shift, spans) -> result.add(new Sweep(List.copyOf(spans),
                sweep.bottom() + shift, sweep.top() + shift, sweep.role())));
        }
        total = connectFlanges(d, sweeps, heights, result, total);
        int bearing = BeamLevels.of(d).bearingY();
        var bearings = new ArrayList<Set<Cell>>();
        for (var sweep : sweeps) if (sweep.bottom() == bearing) bearings.add(footprint(sweep));
        var underside = new HashMap<Cell, Integer>();
        for (var sweep : result) for (var c : footprint(sweep))
            underside.merge(c, sweep.bottom(), Math::min);
        var supports = supports(d, bearings, underside, total);
        return new Layout(d, List.copyOf(result), total, supports, abutments(d, bearings, underside, supports));
    }
}
