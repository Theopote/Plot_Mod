package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePlacementPlan.Write;
import com.plot.plugin.bridge.BridgeProject.Design;
import com.plot.plugin.bridge.BridgeProject.Role;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.BridgeSupports.Kind;
import com.plot.plugin.bridge.BridgeSupports.Land;
import com.plot.plugin.bridge.BridgeSupports.Problem;
import java.util.*;

/** Explicit edge bands reserve railing space outside the declared passage. */
final class BridgeRailings {
    private BridgeRailings() {}

    static void append(Design design, BridgeCrossSection.Partition partition, SlabPlanner.Site site,
                       List<Write> writes, Map<Write, Role> roles, ProbeBudget budget) {
        var cross = design.section().crossSection();
        if (cross == null) return;
        if (!(site instanceof Land land)) throw new IllegalArgumentException("no_ground");
        String left = cross.leftRailing() == null ? null : site.verifyDetailMaterial(cross.leftRailing());
        String right = cross.rightRailing() == null ? null : site.verifyDetailMaterial(cross.rightRailing());
        var approach = BridgeApproach.active(design) ? BridgeApproach.allCells(BridgeApproach.prepare(design))
            : Set.<Cell>of();
        int deckCount = writes.size();
        var occupied = new HashSet<BridgeRod>(deckCount);
        for (int i = 0; i < deckCount; i++) {
            var existing = writes.get(i);
            occupied.add(new BridgeRod(existing.x(), existing.y(), existing.z()));
        }
        for (int i = 0; i < deckCount; i++) {
            var surface = writes.get(i);
            if (roles.get(surface) != Role.DECK_SURFACE) continue;
            var c = new Cell(surface.x(), surface.z());
            int walk = surface.y() + 1;
            if (cross.bands().get(partition.index(c.x(), c.z())).passable() && !approach.contains(c)) {
                for (int y = walk; y < walk + BridgeApproachAnalysis.CLEARANCE; y++) {
                    budget.read(c);
                    var open = land.probe(c, y);
                    if (open.kind() == Kind.AIR) continue;
                    if (open.kind() == Kind.SUPPORT_GROUND) {
                        if (writes.size() >= SlabPlanner.MAX_WRITES) throw new Problem("budget", c);
                        site.checkColumn(c.x(), c.z(), y, y + 1);
                        var cut = new Write(c.x(), y, c.z(), BridgeApproachPlanner.AIR);
                        roles.put(cut, Role.APPROACH_CUT);
                        writes.add(cut);
                        continue;
                    }
                    throw new Problem(open.kind() == Kind.UNAVAILABLE ? "chunk" : "clearance", c, y, open.state());
                }
            }
            double offset = partition.offset(c.x(), c.z());
            String state = offset < 1 ? left : offset >= cross.width() - 1 ? right : null;
            if (state == null || approach.contains(c)) continue;
            if (occupied.contains(new BridgeRod(c.x(), walk, c.z()))) continue;
            if (writes.size() >= SlabPlanner.MAX_WRITES) throw new Problem("budget", c);
            site.checkColumn(c.x(), c.z(), walk, walk + 1);
            budget.read(c);
            var sample = land.probe(c, walk);
            if (sample.kind() != Kind.AIR && sample.kind() != Kind.SUPPORT_GROUND)
                throw new Problem(sample.kind() == Kind.UNAVAILABLE ? "chunk" : "clearance", c, walk, sample.state());
            var rail = new Write(c.x(), walk, c.z(), state);
            roles.put(rail, Role.RAILING);
            writes.add(rail);
            occupied.add(new BridgeRod(c.x(), walk, c.z()));
        }
        if (cross.hasRailings() && writes.size() == deckCount) throw new IllegalArgumentException("railing_edge");
        if (cross.use() == BridgeCrossSection.Use.RAIL_TRACK)
            BridgeTrack.append(design, partition, land, writes, roles, budget);
        if (cross.lights() != null)
            appendLights(design, partition, land, site, writes, roles, occupied, budget, deckCount);
    }

    // Stations are measured from the canonical endpoint so reversing a design preserves the lamps.
    private static void appendLights(Design design, BridgeCrossSection.Partition partition, Land land,
            SlabPlanner.Site site, List<Write> writes, Map<Write, Role> roles,
            Set<BridgeRod> occupied, ProbeBudget budget, int start) {
        var a = design.alignment();
        boolean reverse = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        var cross = design.section().crossSection();
        var lights = reverse ? cross.lights().reversed() : cross.lights();
        var path = BridgePath.construction(reverse ? a.reversed() : a, cross.width());
        String state = site.verifyDetailMaterial(lights.resolvedMaterial());
        int count = Math.max(1, (int) Math.round(path.length() / lights.spacing()));
        var leftRails = new ArrayList<Write>();
        var rightRails = new ArrayList<Write>();
        for (int j = start; j < writes.size(); j++) {
            var rail = writes.get(j);
            if (roles.get(rail) != Role.RAILING) continue;
            boolean left = (partition.offset(rail.x(), rail.z()) < 1) ^ reverse;
            (left ? leftRails : rightRails).add(rail);
        }
        var used = new HashSet<Cell>();
        for (int i = 0; i < count; i++) {
            var frame = path.at((i + .5) * path.length() / count);
            for (boolean left : List.of(true, false)) {
                if (!switch (lights.side()) {
                    case LEFT -> left;
                    case RIGHT -> !left;
                    case BOTH -> true;
                    case ALTERNATE -> left == (i % 2 == 0);
                }) continue;
                double lateral = (cross.width() - 1) * (left ? .5 : -.5);
                double x = frame.point().x() - frame.tz() * lateral;
                double z = frame.point().z() + frame.tx() * lateral;
                Write base = null;
                double best = 1.5;
                for (var rail : left ? leftRails : rightRails) {
                    double distance = Math.hypot(rail.x() + .5 - x, rail.z() + .5 - z);
                    if (distance < best || (distance == best && base != null &&
                            (rail.x() < base.x() || rail.x() == base.x() && rail.z() < base.z()))) {
                        base = rail;
                        best = distance;
                    }
                }
                if (base == null) {
                    if (design.section().stay() != null) continue;
                    throw new IllegalArgumentException("railing_edge");
                }
                var c = new Cell(base.x(), base.z());
                int y = base.y() + 1;
                if (occupied.contains(new BridgeRod(c.x(), y, c.z()))) continue;
                if (!used.add(c)) throw new Problem("light_spacing", c);
                if (writes.size() >= SlabPlanner.MAX_WRITES) throw new Problem("budget", c);
                site.checkColumn(c.x(), c.z(), y, y + 1);
                budget.read(c);
                var open = land.probe(c, y);
                if (open.kind() != Kind.AIR && open.kind() != Kind.SUPPORT_GROUND)
                    throw new Problem(open.kind() == Kind.UNAVAILABLE ? "chunk" : "clearance", c, y, open.state());
                var lamp = new Write(c.x(), y, c.z(), state);
                writes.add(lamp);
                roles.put(lamp, Role.LIGHT);
            }
        }
    }
}
