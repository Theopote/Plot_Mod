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

    record Report(int below, int overhead, int seamColumns, int missing, int steps, int competingDesigns,
                  int accentColumns, int raisedEdges) {}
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
        // The original source must still describe both end frames.
        var a = design.alignment();
        if (!BridgeRoadImport.path(source).equals(a)) {
            throw new IllegalArgumentException("road_source");
        }
        if (!source.via().isEmpty()) {
            endFrame(source, deck, boundaries, source.from(), -1);
            endFrame(source, deck, boundaries, source.to(), 1);
        } else {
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
        var palette = source.bands().palette();
        var accent = palette == null ? null : palette.accent();
        int accents = 0;
        var raised = new HashSet<Column>();
        var outside = new HashMap<Column, Set<Integer>>();
        for (Map.Entry<Position, Cell> item : cells.entrySet()) {
            var p = item.getKey();
            var cell = item.getValue();
            var surface = deck.get(p.column());
            if (surface != null && source.road().equals(cell.surfaceRoad())) {
                if (p.y() == surface && accent != null && !accent.material().equals(palette.travel())
                        && "ROAD".equals(cell.expectedLayer()) && accent.material().equals(cell.expectedMaterial()))
                    accents++;
                if (p.y() > surface && p.y() <= surface + BridgeApproachAnalysis.CLEARANCE
                        && ("SIDEWALK".equals(cell.expectedLayer()) || "MEDIAN".equals(cell.expectedLayer())
                            || "SHOULDER".equals(cell.expectedLayer()))) raised.add(p.column());
            }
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
        return new Report(below, overhead, inspected.size(), missing.size(), steps.size(), competitors,
            accents, raised.size());
    }

    private static void endFrame(RoadSectionView source, Map<Column, Integer> deck,
                                 List<Boundary> boundaries, double at, int direction) {
        double available = direction < 0 ? at : source.length() - at;
        if (available < 1) return;
        // Skip a cut at a turn or too close to one for an unambiguous exterior neighbor.
        for (var v : source.via()) if (Math.abs(v.station() - at) < 2) return;
        double ox = source.x(at), oz = source.z(at);
        double tx = source.x(at + direction) - ox, tz = source.z(at + direction) - oz;
        double norm = Math.hypot(tx, tz);
        if (!(norm > 0)) return;
        tx /= norm;
        tz /= norm;
        // Match the construction grid on cardinal legs, including odd widths.
        double half = source.totalWidth() * .5;
        if (tx == 0) ox = Math.floor(ox - half + .5) + half;
        if (tz == 0) oz = Math.floor(oz - half + .5) + half;
        for (var entry : deck.entrySet()) {
            var c = entry.getKey();
            for (int axis = 0; axis < 2; axis++) {
                int dx = axis == 0 ? (int) Math.signum(tx) : 0;
                int dz = axis == 1 ? (int) Math.signum(tz) : 0;
                if (dx == 0 && dz == 0) continue;
                var out = new Column(c.x() + dx, c.z() + dz);
                if (deck.containsKey(out)) continue;
                double x = out.x() + .5 - ox, z = out.z() + .5 - oz;
                double along = x * tx + z * tz;
                if (along < 0 || along >= 2 || along > available
                        || Math.abs(z * tx - x * tz) >= half) continue;
                boundaries.add(new Boundary(out, entry.getValue()));
            }
        }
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
