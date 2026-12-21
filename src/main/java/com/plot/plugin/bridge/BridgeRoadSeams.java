package com.plot.plugin.bridge;

import com.plot.api.world.RoadSectionView;
import com.plot.api.world.RoadSectionView.Cell;
import com.plot.api.world.RoadSectionView.Column;
import com.plot.api.world.RoadSectionView.Position;
import com.plot.plugin.bridge.BridgeProject.Design;
import com.plot.plugin.bridge.BridgeProject.Role;
import java.util.*;

/** Read-only preflight. Report possible conflicts without removing road writes or granting ownership. */
final class BridgeRoadSeams {
    private BridgeRoadSeams() {}

    record Report(int below, int overhead, int seamColumns, int missing, int steps, int competingDesigns) {}
    private record Boundary(Column outside, int deckY) {}

    static Report inspect(BridgeProject project, Design design, BridgePlacementPlan plan) {
        var source = design.source();
        if (source == null || !plan.importOnly() || !plan.key().bridge().equals(design.id())
                || plan.key().revision() != design.revision() || !project.bridges().contains(design))
            throw new IllegalArgumentException("road_source");
        var deck = new HashMap<Column, Integer>();
        plan.roles().forEach((w, role) -> {
            if (role == Role.DECK_SURFACE) deck.put(new Column(w.x(), w.z()), w.y());
        });
        var boundaries = new ArrayList<Boundary>();
        // Only inspect unchanged straight sections. Bends require a local station frame.
        var a = design.alignment();
        if (a != null && a.shape() == null && source.via().isEmpty()
                && a.x1() == source.x(source.from()) && a.z1() == source.z(source.from())
                && a.x2() == source.x(source.to()) && a.z2() == source.z(source.to())) {
            int dx = (int) Math.signum(a.x2() - a.x1()), dz = (int) Math.signum(a.z2() - a.z1());
            for (var e : deck.entrySet()) {
                var c = e.getKey();
                if (dx != 0 && dz != 0) {
                    for (int sign : new int[]{-1, 1}) {
                        oblique(source, deck, boundaries, c, e.getValue(), sign * dx, 0);
                        oblique(source, deck, boundaries, c, e.getValue(), 0, sign * dz);
                    }
                    continue;
                }
                if (source.from() >= 1) add(deck, boundaries, c, e.getValue(), -dx, -dz);
                if (source.length() - source.to() >= 1) add(deck, boundaries, c, e.getValue(), dx, dz);
            }
        }
        var columns = new HashSet<>(deck.keySet());
        for (var b : boundaries) columns.add(b.outside);
        var cells = source.inspectColumns(columns);
        int below = 0, overhead = 0;
        var outside = new HashMap<Column, Set<Integer>>();
        for (Map.Entry<Position, Cell> item : cells.entrySet()) {
            var p = item.getKey();
            var cell = item.getValue();
            var surface = deck.get(p.column());
            if (surface == null) {
                if (source.road().equals(cell.surfaceRoad()) && cell.target() != null && !isAir(cell.target()))
                    outside.computeIfAbsent(p.column(), ignored -> new HashSet<>()).add(p.y());
            } else if (cell.target() != null) {
                if (p.y() < surface) below++;
                if (p.y() > surface && p.y() <= surface + BridgeApproachAnalysis.CLEARANCE && !isAir(cell.target()))
                    overhead++;
            }
        }
        var missing = new HashSet<Column>();
        var steps = new HashSet<Column>();
        var inspected = new HashSet<Column>();
        for (var b : boundaries) {
            inspected.add(b.outside);
            var levels = outside.get(b.outside);
            if (levels == null) missing.add(b.outside);
            else if (levels.size() != 1 || Math.abs((long) levels.iterator().next() - b.deckY) > 1)
                steps.add(b.outside);
        }
        int competitors = 0;
        for (var other : project.bridges()) {
            var link = other.source();
            if (!other.id().equals(design.id()) && source.sameSource(link)
                    && source.from() < link.to() && link.from() < source.to()) competitors++;
        }
        return new Report(below, overhead, inspected.size(), missing.size(), steps.size(), competitors);
    }

    // Use face neighbors only. A stair-stepped end can touch one exterior column twice.
    private static void oblique(RoadSectionView source, Map<Column, Integer> deck, List<Boundary> boundaries,
                                Column c, int y, int dx, int dz) {
        var outside = new Column(c.x() + dx, c.z() + dz);
        if (deck.containsKey(outside)) return;
        double length = source.length();
        double tx = (source.x1() - source.x0()) / length, tz = (source.z1() - source.z0()) / length;
        double x = outside.x() + .5 - source.x0(), z = outside.z() + .5 - source.z0();
        double station = x * tx + z * tz;
        if (station < 0 || station >= length || Math.abs(z * tx - x * tz) >= source.totalWidth() * .5)
            return;
        if ((station < source.from() && source.from() >= 1)
                || (station >= source.to() && length - source.to() >= 1))
            boundaries.add(new Boundary(outside, y));
    }

    private static void add(Map<Column, Integer> deck, List<Boundary> boundaries, Column c, int y, int dx, int dz) {
        var outside = new Column(c.x() + dx, c.z() + dz);
        if (!deck.containsKey(outside)) boundaries.add(new Boundary(outside, y));
    }

    private static boolean isAir(String id) {
        return id.equals("minecraft:air") || id.equals("minecraft:cave_air") || id.equals("minecraft:void_air");
    }
}
