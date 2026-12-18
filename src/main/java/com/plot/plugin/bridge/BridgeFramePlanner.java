package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePlanner.*;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import java.util.*;

/** A solid variable-depth beam and transverse arms with a shared cap and girder interface. */
final class BridgeFramePlanner {
    static Layout prepare(Design d, List<Sweep> deck, int total) {
        var frame = d.section().frame();
        var members = new BridgeMembers(d, deck, total);
        var levels = BeamLevels.of(d);
        var abut = d.section().abutment();
        int n = BridgeSpans.count(d);
        if (n < 2 || !BridgeSupports.active(d) || abut == null || abut.placement() != AbutmentPlacement.BOTH
                || abut.width() != members.width || abut.type() != AbutmentType.STRAIGHT_WALL
                || frame.spread() + frame.legWidth() > members.width)
            throw new IllegalArgumentException("frame_size");

        var stations = new TreeSet<Double>();
        for (int i = 0; i <= n; i++) {
            double t = BridgeSpans.ratio(d, i, n);
            if (BridgeSpans.custom(d) && BridgeSpans.swapped(d)) t = 1 - t;
            stations.add(members.length * t);
        }
        Double previous = null;
        for (double s : stations) {
            if (previous != null && s - previous + 1e-9 < 2 * frame.transition())
                throw new IllegalArgumentException("frame_size");
            previous = s;
        }
        var bottom = new HashMap<Cell, Integer>();
        for (var c : members.strip(0, members.width)) {
            double s = members.station(c);
            double distance = Math.min(s - stations.floor(s), stations.ceiling(s) - s);
            int depth = (int) Math.round(frame.depthAt(distance));
            int y = levels.deckUnderside() - depth;
            bottom.put(c, y);
            members.column(c, y, levels.deckUnderside(), Role.MAIN_GIRDER);
        }
        for (var entry : bottom.entrySet()) {
            var c = entry.getKey();
            int y = entry.getValue();
            if (Math.abs(y - bottom.getOrDefault(new Cell(c.x() + 1, c.z()), y)) > 1
                    || Math.abs(y - bottom.getOrDefault(new Cell(c.x(), c.z() + 1), y)) > 1)
                throw new IllegalArgumentException("frame_size");
        }
        var supports = BridgeSupports.prepare(d, members.size(), List.of(bottom.keySet()));
        var occupied = new HashSet<Cell>();
        for (int i = 1; i < n; i++) {
            var cap = supports.stations().get(i - 1).cap();
            var footprint = arms(d, members, frame, n, i, cap, levels.bearingY(), bottom);
            footprint.addAll(cap);
            if (!Collections.disjoint(occupied, footprint)) throw new IllegalArgumentException("pier_overlap");
            if (d.spans() != null && d.spans().blocked(footprint)) throw new IllegalArgumentException("span_zone");
            occupied.addAll(footprint);
        }
        var foot = BridgeAbutments.prepare(d, occupied, List.of(bottom.keySet()));
        var tops = new LinkedHashMap<Cell, Integer>();
        for (var c : foot.targetTop().keySet()) {
            if (!bottom.containsKey(c)) throw new BridgeSupports.Problem("contact", c);
            tops.put(c, bottom.get(c));
        }
        var abutments = new BridgeAbutments.Footprint(foot.start(), foot.end(), foot.bodyStart(), foot.bodyEnd(),
            Map.copyOf(tops), levels.bearingY());
        return new Layout(d, members.sweeps(), members.size(), supports, abutments);
    }

    private static Set<Cell> arms(Design d, BridgeMembers members, BridgeFrame frame, int n, int i,
                                  Set<Cell> cap, int base, Map<Cell, Integer> bottom) {
        var footprint = new HashSet<Cell>();
        var previous = new ArrayList<Set<Cell>>();
        int count = frame.kind() == BridgeFrame.Kind.STRAIGHT ? 1 : 2;
        for (int layer = 0; layer < frame.legHeight(); layer++) {
            double spread = frame.spread();
            if (frame.kind() == BridgeFrame.Kind.V) spread *= (double) layer / (frame.legHeight() - 1);
            var current = new LinkedHashSet<Cell>();
            for (int j = 0; j < count; j++) {
                double u = (j - .5) * spread;
                var arm = BridgeSupports.rectangle(d, null, n, i, u, frame.legWidth(), frame.legDepth());
                if (layer == 0) {
                    if (!cap.containsAll(arm)) throw new IllegalArgumentException("contact");
                    previous.add(arm);
                } else {
                    if (Collections.disjoint(previous.get(j), arm)) throw new IllegalArgumentException("contact");
                    previous.set(j, arm);
                }
                if (layer == frame.legHeight() - 1 && !Collections.disjoint(current, arm))
                    throw new IllegalArgumentException("frame_size");
                current.addAll(arm);
            }
            for (var c : current) {
                int from = base + layer;
                if (!bottom.containsKey(c) || from >= bottom.get(c)) throw new IllegalArgumentException("contact");
                int top = layer == frame.legHeight() - 1 ? bottom.get(c) : from + 1;
                members.column(c, from, top, Role.FRAME_LEG);
            }
            footprint.addAll(current);
        }
        return footprint;
    }
}
