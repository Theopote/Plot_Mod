package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePlanner.*;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import java.util.*;

/** Single-span or multi-span masonry/deck arch viaduct. */
final class BridgeArchPlanner {
    static Layout prepare(Design d, List<Sweep> deck, int total) {
        var arch = d.section().arch();
        var members = new BridgeMembers(d, deck, total);
        var abut = d.section().abutment();
        boolean hasAbut = abut != null && abut.enabled();
        int spanCount = BridgeSpans.count(d);
        boolean multiSpan = spanCount > 1;
        if (hasAbut && (abut.placement() != AbutmentPlacement.BOTH || abut.width() != members.width))
            throw new IllegalArgumentException("arch_support");
        if (multiSpan) {
            if (!hasAbut || d.section().support() == null || arch.through())
                throw new IllegalArgumentException("arch_support");
        } else if (d.section().support() != null) {
            throw new IllegalArgumentException("arch_support");
        }
        if (arch.through() && (d.section().crossSection() != null || BridgeApproach.active(d)))
            throw new IllegalArgumentException("arch_clearance");
        if (arch.rise() < arch.thickness() + 2
                || arch.ribWidth() > members.width || arch.paired() && members.width - 2 * arch.ribWidth() < 5)
            throw new IllegalArgumentException("arch_size");

        var ribs = new ArrayList<Set<Cell>>();
        if (arch.paired()) {
            ribs.add(members.strip(0, arch.ribWidth()));
            ribs.add(members.strip(members.width - arch.ribWidth(), arch.ribWidth()));
        } else {
            double start = (members.width - arch.ribWidth()) / 2;
            ribs.add(members.strip(BridgePlanner.cardinal(d.alignment()) ? Math.floor(start) : start, arch.ribWidth()));
        }

        if (!multiSpan) {
            int depth = hasAbut ? abut.depth() : 0;
            double span = members.length - 2 * depth;
            if (span < 12 || span < 2 * arch.rise()
                    || arch.web() != BridgeArch.Web.SOLID && span < 2 * arch.spacing())
                throw new IllegalArgumentException("arch_size");
            var foot = hasAbut ? BridgeAbutments.prepare(d, Set.of(), List.of()) : null;
            Set<Cell> startAnchor = foot == null ? Set.of() : foot.bodyStart();
            Set<Cell> endAnchor = foot == null ? Set.of() : foot.bodyEnd();
            var allRibCells = new HashSet<Cell>();
            for (var cells : ribs) {
                if (foot != null && (Collections.disjoint(cells, foot.bodyStart()) || Collections.disjoint(cells, foot.bodyEnd())))
                    throw new IllegalArgumentException("arch_support");
                ribSegment(members, arch, cells, startAnchor, endAnchor, span, depth);
                allRibCells.addAll(cells);
            }
            if (arch.paired() && !arch.through()) {
                addPairedCrossBraces(members, arch, allRibCells, span, depth);
            }
            return new Layout(d, members.sweeps(), members.size(), null, foot);
        }

        // Multi-span deck-arch viaduct: compute pier stations and span each bay with an arch rib.
        var bearings = new ArrayList<Set<Cell>>();
        for (var sweep : deck) if (sweep.role() == Role.DECK_SURFACE) {
            var bearing = new HashSet<Cell>();
            for (var row : sweep.rows()) for (int x = row.start(); x < row.end(); x++)
                bearing.add(new Cell(x, row.z()));
            bearings.add(bearing);
        }
        var supports = BridgeSupports.prepare(d, total, bearings);
        var pierCells = new HashSet<Cell>();
        for (var station : supports.stations()) {
            pierCells.addAll(station.cap());
            pierCells.addAll(station.feet());
        }
        var foot = BridgeAbutments.prepare(d, pierCells, List.of());
        var spec = d.section().support();
        double halfCap = spec.capDepth() / 2.0;
        // Mirror custom span marks when alignment is swapped, matching Frame/Truss/Stay/Supports.
        double[] pierCenters = new double[spanCount - 1];
        for (int i = 1; i < spanCount; i++) {
            double frac = BridgeSpans.ratio(d, i, spanCount);
            if (BridgeSpans.custom(d) && BridgeSpans.swapped(d)) frac = 1.0 - frac;
            pierCenters[i - 1] = members.length * frac;
        }
        java.util.Arrays.sort(pierCenters);
        var allAnchors = new HashSet<Cell>();
        allAnchors.addAll(foot.bodyStart());
        allAnchors.addAll(foot.bodyEnd());
        for (var station : supports.stations()) allAnchors.addAll(station.cap());
        var emittedArch = new HashSet<Cell>();
        for (int bay = 0; bay < spanCount; bay++) {
            double s0 = bay == 0 ? abut.depth() : pierCenters[bay - 1] + halfCap;
            double s1 = bay == spanCount - 1 ? members.length - abut.depth() : pierCenters[bay] - halfCap;
            double subSpan = s1 - s0;
            if (subSpan < 12 || subSpan < 2 * arch.rise()
                    || arch.web() != BridgeArch.Web.SOLID && subSpan < 2 * arch.spacing())
                throw new IllegalArgumentException("arch_size");
            double lo = bay == 0 ? Double.NEGATIVE_INFINITY : pierCenters[bay - 1];
            double hi = bay == spanCount - 1 ? Double.POSITIVE_INFINITY : pierCenters[bay];
            for (var cells : ribs) {
                var bayCells = new LinkedHashSet<Cell>();
                for (var c : cells) {
                    if (emittedArch.contains(c)) continue;
                    double st = members.station(c);
                    if (st >= lo - 0.001 && st <= hi + 0.001) {
                        bayCells.add(c);
                        emittedArch.add(c);
                    }
                }
                if (bayCells.isEmpty()) throw new IllegalArgumentException("arch_support");
                ribSegment(members, arch, bayCells, allAnchors, allAnchors, subSpan, s0);
            }
        }
        return new Layout(d, members.sweeps(), members.size(), supports, foot);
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

    private static void ribSegment(BridgeMembers members, BridgeArch arch, Set<Cell> cells,
                                   Set<Cell> startAnchor, Set<Cell> endAnchor, double span, double originStation) {
        var levels = BeamLevels.of(members.design);
        int base = arch.through() ? levels.walkY() : levels.bearingY();
        var heights = new LinkedHashMap<Cell, Integer>();
        for (var c : cells) {
            double s = Math.clamp(members.station(c) - originStation, 0, span);
            boolean spring = startAnchor.contains(c) || endAnchor.contains(c);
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
                int neighbor = heights.containsKey(other) ? heights.get(other)
                    : (startAnchor.contains(other) || endAnchor.contains(other) ? base : nominal);
                bottom = Math.min(bottom, neighbor + arch.thickness() - 1);
            }
            members.column(c, bottom, top, Role.ARCH_RING);
            double s = members.station(c) - originStation;
            int index = (int) Math.round(s * divisions / span);
            boolean anchor = index > 0 && index < divisions && Math.abs(s - span * index / divisions) <= .50000001;
            if (arch.through()) {
                if (anchor && bottom > levels.walkY()) {
                    members.column(c, levels.walkY(), bottom, Role.ARCH_LINK);
                    connected = true;
                }
            } else if ((arch.web() == BridgeArch.Web.SOLID || (anchor && isPostColumn(members, arch, c)) || nominal == base)
                    && top < levels.deckUnderside()) {
                members.column(c, top, levels.deckUnderside(), Role.ARCH_LINK);
                connected = true;
            }
        }
        if (!crown || !connected) throw new IllegalArgumentException("arch_size");
    }

    /**
     * For wide single-rib open-spandrel arches (ribWidth >= 4), emit discrete outer columns
     * instead of a solid 1-block-thick transverse wall.
     */
    private static boolean isPostColumn(BridgeMembers members, BridgeArch arch, Cell c) {
        if (arch.paired() || arch.ribWidth() < 4) return true;
        double lat = Math.abs(members.lateral(c));
        double halfRib = arch.ribWidth() / 2.0;
        if (lat >= halfRib - 1.05) return true;
        return arch.ribWidth() >= 7 && lat <= 0.55;
    }

    /**
     * Transverse wind/cross bracing between paired deck-arch ribs below the deck underside.
     */
    private static void addPairedCrossBraces(BridgeMembers members, BridgeArch arch,
                                             Set<Cell> allRibCells, double span, double originStation) {
        var levels = BeamLevels.of(members.design);
        int base = levels.bearingY();
        double innerHalf = members.width / 2.0 - arch.ribWidth();
        if (innerHalf < 1.0) return;
        double[] fracs = new double[]{0.25, 0.5, 0.75};
        var placed = new HashSet<Cell>();
        for (double frac : fracs) {
            double s = span * frac;
            int y = base + (int) Math.round(arch.height(s, span));
            int braceY = y + arch.thickness() - 1;
            if (braceY >= levels.deckUnderside() - 1) continue;
            var a = members.anchor(originStation + s, -innerHalf + 0.5, braceY);
            var b = members.anchor(originStation + s, innerHalf - 0.5, braceY);
            var rods = new TreeSet<BridgeRod>();
            BridgeRod.trace(a, b, rods::add);
            for (var p : rods) {
                var cell = new Cell(p.x(), p.z());
                if (allRibCells.contains(cell) || !placed.add(cell)) continue;
                members.column(cell, braceY, braceY + 1, Role.ARCH_LINK);
            }
        }
    }
}
