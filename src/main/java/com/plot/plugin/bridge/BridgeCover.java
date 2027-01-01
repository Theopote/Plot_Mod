package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePlacementPlan.Write;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import java.util.*;

/** A continuous full-block roof over a straight, level deck. No world clearing. */
public record BridgeCover(boolean gabled, int height, int spacing, int rise, boolean walls,
                          String post, String roof) {
    public BridgeCover {
        if (height < 3 || height > 12 || spacing < 3 || spacing > 20 || rise < 0 || rise > 8
                || gabled != (rise > 0)) throw new IllegalArgumentException("cover_size");
        post = BridgeProject.canonicalState(post);
        roof = BridgeProject.canonicalState(roof);
    }

    void validate(Design d) {
        var s = d.section();
        double len = BridgePath.constructionLength(d.alignment(), s.width());
        if (s.structure().straightLevelOnly()
                || s.crossSection() != null || s.width() < 7 || len < 6
                || rise > (s.width() - 1) / 2) throw new IllegalArgumentException("cover_size");
    }

    void append(Design d, SlabPlanner.Site site, List<Write> writes, Map<Write, Role> roles,
                Map<Role, String> palette, ProbeBudget budget) {
        if (!(site instanceof BridgeSupports.Land land)) throw new IllegalArgumentException("no_ground");
        Design planRef = d.profile() == null ? d
            : d.edit(d.name(), d.alignment(), d.elevation(), d.section(), null, d.spans());
        var frame = new BridgeMembers(planRef, List.of(), 0);
        int divisions = Math.max(1, (int) Math.round((frame.length - 1) / spacing));
        var walks = new LinkedHashMap<Cell, Integer>();
        var tops = new LinkedHashMap<Cell, Integer>();
        var posts = new HashSet<Cell>();
        var windowBays = new HashSet<Cell>();
        boolean opaqueWall = walls && !post.contains("glass");
        for (var entry : roles.entrySet()) if (entry.getValue() == Role.DECK_SURFACE) {
            var w = entry.getKey();
            var c = new Cell(w.x(), w.z());
            int cellWalk = w.y() + 1;
            walks.put(c, cellWalk);
            double u = Math.abs(frame.lateral(c));
            double fromEdge = Math.max(0, frame.width / 2 - .5 - u);
            int up = (int) Math.round(rise * fromEdge / (frame.width / 2 - .5));
            tops.put(c, cellWalk + height + up);
            double s = frame.station(c);
            double t = (s - .5) * divisions / (frame.length - 1);
            boolean atPost = Math.abs(t - Math.rint(t)) * (frame.length - 1) / divisions <= .55;
            if (u >= frame.width / 2 - 1 && (walls || atPost)) {
                posts.add(c);
                if (opaqueWall && !atPost && s > 1.5 && s < frame.length - 1.5) {
                    windowBays.add(c);
                }
            }
        }
        if (posts.size() < 4) throw new IllegalArgumentException("cover_size");
        for (var entry : tops.entrySet()) {
            Cell c = entry.getKey();
            int x = c.x(), z = c.z(), walk = walks.get(c), top = entry.getValue(), bottom = top;
            for (var adjacent : List.of(new Cell(x - 1, z), new Cell(x + 1, z),
                    new Cell(x, z - 1), new Cell(x, z + 1)))
                bottom = Math.min(bottom, tops.getOrDefault(adjacent, top));
            int first = posts.contains(c) ? walk : bottom;
            if (writes.size() + top - first + 1 > SlabPlanner.MAX_WRITES)
                throw new IllegalArgumentException("budget");
            site.checkColumn(x, z, first, top + 1);
            boolean isWindow = windowBays.contains(c);
            for (int y = walk; y <= top; y++) {
                budget.read(c);
                var open = land.probe(c, y);
                if (open.kind() != BridgeSupports.Kind.AIR && open.kind() != BridgeSupports.Kind.SUPPORT_GROUND)
                    throw new BridgeSupports.Problem("clearance", c, y, open.state());
                boolean windowCutout = isWindow && y >= walk + 1 && y <= Math.min(walk + 2, bottom - 1);
                if (y < first || windowCutout) {
                    if (open.kind() == BridgeSupports.Kind.SUPPORT_GROUND) {
                        if (writes.size() >= SlabPlanner.MAX_WRITES) throw new IllegalArgumentException("budget");
                        site.checkColumn(x, z, y, y + 1);
                        var cut = new Write(x, y, z, BridgeApproachPlanner.AIR);
                        writes.add(cut);
                        roles.put(cut, Role.APPROACH_CUT);
                    }
                    continue;
                }
                Role role = y < bottom ? Role.COVER_POST : Role.ROOF;
                String state = BridgePlanner.orientPillarState(palette.get(role), role, d.alignment());
                var w = new Write(x, y, z, state);
                writes.add(w);
                roles.put(w, role);
            }
        }
        // Add 1-block overhanging eaves along both lateral sides for gabled roofs.
        if (gabled) {
            var eaves = new LinkedHashMap<Cell, Integer>();
            for (Cell c : tops.keySet()) {
                if (Math.abs(frame.lateral(c)) < frame.width / 2 - 1.25) continue;
                int cellWalk = walks.get(c);
                int eaveY = height >= 4 ? cellWalk + height - 1 : cellWalk + height;
                for (var adj : List.of(new Cell(c.x() - 1, c.z()), new Cell(c.x() + 1, c.z()),
                        new Cell(c.x(), c.z() - 1), new Cell(c.x(), c.z() + 1))) {
                    if (tops.containsKey(adj)) continue;
                    double lat = Math.abs(frame.lateral(adj));
                    double st = frame.station(adj);
                    if (lat > frame.width / 2 - 0.5 && lat <= frame.width / 2 + 1.25
                            && st >= 0 && st <= frame.length) {
                        eaves.merge(adj, eaveY, Math::min);
                    }
                }
            }
            String roofState = BridgePlanner.orientPillarState(palette.get(Role.ROOF), Role.ROOF, d.alignment());
            for (var entry : eaves.entrySet()) {
                Cell eave = entry.getKey();
                int eaveY = entry.getValue();
                if (writes.size() >= SlabPlanner.MAX_WRITES) throw new IllegalArgumentException("budget");
                budget.read(eave);
                var open = land.probe(eave, eaveY);
                if (open.kind() != BridgeSupports.Kind.AIR && open.kind() != BridgeSupports.Kind.SUPPORT_GROUND)
                    continue;
                land.checkReachable(eave.x(), eave.z(), eaveY);
                site.checkColumn(eave.x(), eave.z(), eaveY, eaveY + 1);
                var w = new Write(eave.x(), eaveY, eave.z(), roofState);
                writes.add(w);
                roles.put(w, Role.ROOF);
            }
        }
    }
}
