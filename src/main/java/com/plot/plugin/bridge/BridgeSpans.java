package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.Design;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import java.util.*;

/** Optional custom stations in user direction. Empty stations retain the legacy equal/auto layout.
 * Zones use inclusive world block coordinates and do not grant permission to clear anything. */
public record BridgeSpans(List<Mark> marks, List<Zone> zones) {
    static final int SCALE = 1_000_000;
    static final int MAX_ZONES = 64;

    public record Mark(UUID id, int fraction, boolean locked) {
        public Mark {
            Objects.requireNonNull(id);
            if (fraction < 0 || fraction > SCALE) throw new IllegalArgumentException("span_order");
        }
    }

    public record Zone(int x0, int z0, int x1, int z1, Integer y0, Integer y1) {
        public Zone {
            if (x0 > x1 || z0 > z1 || x0 < -30_000_000 || x1 > 30_000_000
                    || z0 < -30_000_000 || z1 > 30_000_000
                    || (y0 == null) != (y1 == null) || y0 != null && y0 > y1)
                throw new IllegalArgumentException("span_zone");
        }

        boolean covers(int x, int z) {
            return x >= x0 && x <= x1 && z >= z0 && z <= z1;
        }
    }

    public BridgeSpans {
        marks = List.copyOf(marks);
        zones = List.copyOf(zones);
        if (zones.size() > MAX_ZONES || marks.size() > BridgeProject.MAX_SPANS + 1)
            throw new IllegalArgumentException("budget");
        if (!marks.isEmpty()) {
            if (marks.size() < 2 || marks.getFirst().fraction != 0 || marks.getLast().fraction != SCALE
                    || !marks.getFirst().locked || !marks.getLast().locked)
                throw new IllegalArgumentException("span_order");
            var ids = new HashSet<UUID>();
            int previous = -1;
            for (var mark : marks) {
                if (!ids.add(mark.id) || mark.fraction <= previous) throw new IllegalArgumentException("span_order");
                previous = mark.fraction;
            }
        }
    }

    public BridgeSpans reversed() {
        return new BridgeSpans(marks.reversed().stream()
            .map(m -> new Mark(m.id, SCALE - m.fraction, m.locked)).toList(), zones);
    }

    static BridgeSpans equal(int count, List<Zone> zones) {
        if (count < 1 || count > BridgeProject.MAX_SPANS) throw new IllegalArgumentException("span_order");
        var result = new ArrayList<Mark>();
        for (int i = 0; i <= count; i++)
            result.add(new Mark(UUID.randomUUID(), (int) Math.round((double) SCALE * i / count), i == 0 || i == count));
        return new BridgeSpans(result, zones);
    }

    BridgeSpans mainSpan(int fraction) {
        int count = marks.size() - 1;
        if (count < 3 || count % 2 == 0 || fraction <= 0 || fraction >= SCALE)
            throw new IllegalArgumentException("span_main");
        var next = new ArrayList<>(marks);
        for (int i = 1; i < count; i++) {
            int edge = (int) Math.round((double) (SCALE - fraction) * Math.min(i, count - i) / (count - 1));
            int target = i <= count / 2 ? edge : SCALE - edge;
            var mark = marks.get(i);
            if (mark.locked && mark.fraction != target) throw new IllegalArgumentException("span_locked");
            next.set(i, new Mark(mark.id, target, mark.locked));
        }
        return new BridgeSpans(next, zones);
    }

    static boolean custom(Design d) {
        return d.spans() != null && !d.spans().marks.isEmpty();
    }

    static int count(Design d) {
        return custom(d) ? d.spans().marks.size() - 1 : d.section().spans(d.alignment());
    }

    static double ratio(Design d, int i, int n) {
        return custom(d) ? (double) d.spans().marks.get(i).fraction / SCALE : (double) i / n;
    }

    static boolean swapped(Design d) {
        var a = d.alignment();
        return a.x1() > a.x2() || a.x1() == a.x2() && a.z1() > a.z2();
    }

    /** Search in half-block increments, preferring the smaller physical station on ties.
     * Only a proposal: the full structure is checked again before the editor can accept. */
    BridgeSpans avoid(Design d) {
        var spec = d.section().support();
        if (spec == null || d.alignment() == null || marks.size() < 3)
            throw new IllegalArgumentException("span_order");
        var path = d.alignment().shape() == null ? null : BridgePath.construction(d.alignment(), d.section().width());
        double length = path == null ? d.alignment().length() : path.length();
        int n = marks.size() - 1;
        var result = new ArrayList<>(marks);
        var trial = d.edit(d.name(), d.alignment(), d.elevation(), d.section(), d.profile(), this);
        int attempts = 0;
        for (int k = 1; k < n; k++) {
            int i = swapped(d) ? n - k : k;
            Mark mark = marks.get(i);
            int low = result.get(i - 1).fraction, high = result.get(i + 1).fraction;
            boolean found = false;
            for (int j = 0; j <= Math.ceil(length * 2); j++) {
                int delta = (int) Math.round(j * .5 * SCALE / length);
                if (delta >= Math.max(mark.fraction - low, high - mark.fraction)) break;
                for (int sign : new int[]{-1, 1}) {
                    if (j == 0 && sign == 1) continue;
                    int at = mark.fraction + (swapped(d) ? -sign : sign) * delta;
                    if (Math.min(at - low, high - at) * length <= (double) spec.capDepth() * SCALE) continue;
                    if (++attempts > 2048) throw new IllegalArgumentException("budget");
                    var cap = BridgeSupports.stationRect(trial, path, at, SCALE, 0, spec.capWidth(), spec.capDepth());
                    if (!blocked(cap)) {
                        result.set(i, new Mark(mark.id, at, mark.locked));
                        found = true;
                        break;
                    }
                }
                if (found) break;
                if (mark.locked) throw new IllegalArgumentException("span_locked");
            }
            if (!found) throw new IllegalArgumentException("span_no_solution");
        }
        var proposed = new BridgeSpans(result, zones);
        BridgePlanner.prepare(d.edit(d.name(), d.alignment(), d.elevation(), d.section(), d.profile(), proposed));
        return proposed;
    }

    boolean blocked(Set<Cell> cells) {
        for (var zone : zones) if (zone.y0 == null)
            for (var c : cells) if (zone.covers(c.x(), c.z())) return true;
        return false;
    }

    void checkVolumes(List<BridgePlacementPlan.Write> writes) {
        for (var zone : zones) if (zone.y0 != null)
            for (var w : writes) if (zone.covers(w.x(), w.z()) && w.y() >= zone.y0 && w.y() <= zone.y1)
                throw new BridgeSupports.Problem("span_clearance", new Cell(w.x(), w.z()));
    }
}
