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
        String left = cross.leftRailing() == null ? null : site.verifyMaterial(cross.leftRailing());
        String right = cross.rightRailing() == null ? null : site.verifyMaterial(cross.rightRailing());
        var approach = BridgeApproach.active(design) ? BridgeApproach.allCells(BridgeApproach.prepare(design))
            : Set.<Cell>of();
        int deckCount = writes.size();
        for (int i = 0; i < deckCount; i++) {
            var surface = writes.get(i);
            if (roles.get(surface) != Role.DECK_SURFACE) continue;
            var c = new Cell(surface.x(), surface.z());
            int walk = surface.y() + 1;
            if (cross.bands().get(partition.index(c.x(), c.z())).passable() && !approach.contains(c)) {
                for (int y = walk; y < walk + BridgeApproachAnalysis.CLEARANCE; y++) {
                    budget.read(c);
                    var open = land.probe(c, y);
                    if (open.kind() != Kind.AIR)
                        throw new Problem(open.kind() == Kind.UNAVAILABLE ? "chunk" : "clearance", c);
                }
            }
            double offset = partition.offset(c.x(), c.z());
            String state = offset < 1 ? left : offset >= cross.width() - 1 ? right : null;
            if (state == null || approach.contains(c)) continue;
            if (writes.size() >= SlabPlanner.MAX_WRITES) throw new Problem("budget", c);
            site.checkColumn(c.x(), c.z(), walk, walk + 1);
            budget.read(c);
            var sample = land.probe(c, walk);
            if (sample.kind() != Kind.AIR) throw new Problem(sample.kind() == Kind.UNAVAILABLE ? "chunk" : "clearance", c);
            var rail = new Write(c.x(), walk, c.z(), state);
            roles.put(rail, Role.RAILING);
            writes.add(rail);
        }
        if (cross.hasRailings() && writes.size() == deckCount) throw new IllegalArgumentException("railing_edge");
    }
}
