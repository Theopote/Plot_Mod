package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePlanner.*;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import java.util.*;

/** Single-span arch. The same per-column ring surface anchors every post and hanger. */
final class BridgeArchPlanner {
    static Layout prepare(Design d, List<Sweep> deck, int total) {
        var arch = d.section().arch();
        var members = new BridgeMembers(d, deck, total);
        var abut = d.section().abutment();
        if (abut == null || abut.placement() != AbutmentPlacement.BOTH || abut.width() != members.width
                || BridgeSpans.count(d) != 1 || d.section().support() != null)
            throw new IllegalArgumentException("arch_support");
        double span = members.length - 2 * abut.depth();
        if (span < 12 || span < 2 * arch.rise() || arch.rise() < arch.thickness() + 2
                || arch.ribWidth() > members.width || arch.paired() && members.width - 2 * arch.ribWidth() < 5
                || arch.web() != BridgeArch.Web.SOLID && span < 2 * arch.spacing())
            throw new IllegalArgumentException("arch_size");
        if (arch.through() && (d.section().crossSection() != null || BridgeApproach.active(d)))
            throw new IllegalArgumentException("arch_clearance");
        var foot = BridgeAbutments.prepare(d, Set.of(), List.of());
        var ribs = new ArrayList<Set<Cell>>();
        if (arch.paired()) {
            ribs.add(members.strip(0, arch.ribWidth()));
            ribs.add(members.strip(members.width - arch.ribWidth(), arch.ribWidth()));
        } else {
            double start = (members.width - arch.ribWidth()) / 2;
            ribs.add(members.strip(BridgePlanner.cardinal(d.alignment()) ? Math.floor(start) : start, arch.ribWidth()));
        }
        for (var cells : ribs) {
            if (Collections.disjoint(cells, foot.bodyStart()) || Collections.disjoint(cells, foot.bodyEnd()))
                throw new IllegalArgumentException("arch_support");
            rib(members, arch, cells, foot, span, abut.depth());
        }
        return new Layout(d, members.sweeps(), members.size(), null, foot);
    }

    static void checkPassage(Design d, List<Sweep> sweeps, SlabPlanner.Site site, ProbeBudget budget) {
        if (d.section().arch() == null || !d.section().arch().through()) return;
        if (!(site instanceof BridgeSupports.Land land)) throw new IllegalArgumentException("no_ground");
        var sides = new HashSet<Cell>();
        for (var sweep : sweeps) if (sweep.role() == Role.ARCH_RING)
            for (var row : sweep.rows()) for (int x = row.start(); x < row.end(); x++) sides.add(new Cell(x, row.z()));
        for (var sweep : sweeps) if (sweep.role() == Role.DECK_SURFACE)
            for (var row : sweep.rows()) for (int x = row.start(); x < row.end(); x++) {
                var c = new Cell(x, row.z());
                if (sides.contains(c)) continue;
                for (int y = sweep.top(); y < sweep.top() + BridgeApproachAnalysis.CLEARANCE; y++) {
                    budget.read(c);
                    if (land.probe(c, y).kind() != BridgeSupports.Kind.AIR)
                        throw new BridgeSupports.Problem("arch_clearance", c);
                }
            }
    }

    private static void rib(BridgeMembers members, BridgeArch arch, Set<Cell> cells,
                            BridgeAbutments.Footprint foot, double span, int depth) {
        var levels = BeamLevels.of(members.design);
        int base = arch.through() ? levels.walkY() : levels.bearingY();
        var heights = new LinkedHashMap<Cell, Integer>();
        for (var c : cells) {
            double s = Math.clamp(members.station(c) - depth, 0, span);
            boolean spring = foot.bodyStart().contains(c) || foot.bodyEnd().contains(c);
            int y = spring ? 0 : (int) Math.round(arch.height(s, span));
            heights.put(c, base + y);
        }
        int divisions = Math.max(2, (int) Math.round(span / arch.spacing()));
        boolean crown = false, connected = false;
        for (var entry : heights.entrySet()) {
            var c = entry.getKey();
            int x = c.x(), z = c.z(), nominal = entry.getValue();
            int bottom = nominal, top = nominal + arch.thickness();
            crown |= nominal == base + arch.rise();
            // At steep springings extend the high column down just enough to share a face.
            for (var other : List.of(new Cell(x - 1, z), new Cell(x + 1, z), new Cell(x, z - 1), new Cell(x, z + 1))) {
                int neighbor = heights.getOrDefault(other, nominal);
                bottom = Math.min(bottom, neighbor + arch.thickness() - 1);
            }
            members.column(c, bottom, top, Role.ARCH_RING);
            double s = members.station(c) - depth;
            int index = (int) Math.round(s * divisions / span);
            boolean anchor = index > 0 && index < divisions && Math.abs(s - span * index / divisions) <= .50000001;
            if (arch.through()) {
                if (anchor && bottom > levels.walkY()) {
                    members.column(c, levels.walkY(), bottom, Role.ARCH_LINK);
                    connected = true;
                }
            } else if ((arch.web() == BridgeArch.Web.SOLID || anchor || nominal == base) && top < levels.deckUnderside()) {
                members.column(c, top, levels.deckUnderside(), Role.ARCH_LINK);
                connected = true;
            }
        }
        if (!crown || !connected) throw new IllegalArgumentException("arch_size");
    }
}
