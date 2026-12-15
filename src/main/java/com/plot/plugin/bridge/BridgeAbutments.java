package com.plot.plugin.bridge;

import com.plot.core.terrain.EngineeringTerrainService;
import com.plot.plugin.bridge.BridgePlacementPlan.Write;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.BridgeSupports.Ground;
import com.plot.plugin.bridge.BridgeSupports.Kind;
import com.plot.plugin.bridge.BridgeSupports.Land;
import com.plot.plugin.bridge.BridgeSupports.Problem;
import com.plot.plugin.bridge.BridgeSupports.Sample;
import com.plot.plugin.bridge.SlabPlanner.Point;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static com.plot.plugin.bridge.SlabPlanner.MAX_WRITES;

/** Straight-wall abutment geometry and dry-land terrain sampling (Phase 1.3A.1). */
final class BridgeAbutments {
    static final int MAX_DEPTH = 96, READ_LIMIT = 12288;

    private BridgeAbutments() {}

    static boolean active(Design d) {
        var a = d.section().abutment();
        return a != null && a.enabled();
    }

    /** Continuous outline for canvas / tests. Label is user START or END. */
    record Outline(String label, Point[] polygon) {}

    /** Abutment terrain attached to the formal plan snapshot. */
    record Terrain(Map<Cell, Ground> ground, Set<Cell> startCells, Set<Cell> endCells,
                   String material, int blocks, int startMin, int startMax, int endMin, int endMax,
                   int top, String digest) {
        static Terrain none() {
            return new Terrain(Map.of(), Set.of(), Set.of(), "", 0, 0, 0, 0, 0, 0, "");
        }

        boolean isEmpty() { return ground.isEmpty(); }

        /** True only for abutment body cells: groundY &lt; y &lt; bearingTop. */
        boolean containsBody(Cell c, int y) {
            Ground g = ground.get(c);
            return g != null && y > g.y() && y < top;
        }

        int abutmentLayer(Write w) {
            Cell c = new Cell(w.x(), w.z());
            if (!containsBody(c, w.y())) return -1;
            return w.y() - ground.get(c).y();
        }
    }

    record Footprint(Set<Cell> start, Set<Cell> end, int top) {}

    /** Shared continuous rectangles for preview and tests (user START/END labels). */
    static List<Outline> outlineRects(Design d) {
        if (!active(d)) return List.of();
        AbutmentSpec spec = d.section().abutment();
        Alignment a = d.alignment();
        if (a == null) throw new IllegalArgumentException("path_required");
        double length = a.length();
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        var out = new ArrayList<Outline>(2);
        if (spec.placement() == AbutmentPlacement.START || spec.placement() == AbutmentPlacement.BOTH) {
            double s0 = swap ? length - spec.depth() : 0;
            double s1 = swap ? length : spec.depth();
            out.add(new Outline("START", rect(d, s0, s1, spec.width())));
        }
        if (spec.placement() == AbutmentPlacement.END || spec.placement() == AbutmentPlacement.BOTH) {
            double s0 = swap ? 0 : length - spec.depth();
            double s1 = swap ? spec.depth() : length;
            out.add(new Outline("END", rect(d, s0, s1, spec.width())));
        }
        return List.copyOf(out);
    }

    private static Point[] rect(Design d, double s0, double s1, int width) {
        Point[] deck = SlabPlanner.outline(d);
        double length = d.alignment().length();
        double t0 = s0 / length, t1 = s1 / length;
        Point[] seg = {
            across(deck[0], deck[1], t0), across(deck[0], deck[1], t1),
            across(deck[3], deck[2], t1), across(deck[3], deck[2], t0)
        };
        double dw = d.section().width();
        double left = dw / 2.0 - width / 2.0, right = left + width;
        return SlabPlanner.strip(seg, dw, left, right);
    }

    private static Point across(Point a, Point b, double t) {
        if (t == 0) return a;
        if (t == 1) return b;
        return new Point(a.x() + (b.x() - a.x()) * t, a.z() + (b.z() - a.z()) * t);
    }

    /** User START = (x1,z1), END = (x2,z2). Thickness extends inward; does not lengthen the bridge. */
    static Footprint prepare(Design d, Set<Cell> pierExclusive, List<Set<Cell>> bearings) {
        AbutmentSpec spec = d.section().abutment();
        if (spec == null || !spec.enabled()) return new Footprint(Set.of(), Set.of(), 0);
        Alignment a = d.alignment();
        if (a == null) throw new IllegalArgumentException("path_required");
        if (a.length() < spec.depth() + 1) throw new IllegalArgumentException("abutment_overlap");
        int top = (int) (d.elevation() - d.section().thickness() - d.section().girderHeight());
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        boolean wantStart = spec.placement() == AbutmentPlacement.START
            || spec.placement() == AbutmentPlacement.BOTH;
        boolean wantEnd = spec.placement() == AbutmentPlacement.END
            || spec.placement() == AbutmentPlacement.BOTH;
        // User START=(x1,z1): normalized [0,depth] when !swap, else [length-depth, length].
        Set<Cell> startCells = wantStart ? body(d, !swap, spec.width(), spec.depth()) : Set.of();
        Set<Cell> endCells = wantEnd ? body(d, swap, spec.width(), spec.depth()) : Set.of();
        if (!startCells.isEmpty() && !endCells.isEmpty()) {
            for (Cell c : startCells)
                if (endCells.contains(c)) throw new Problem("abutment_overlap", c);
        }
        Set<Cell> all = new HashSet<>(startCells);
        all.addAll(endCells);
        if (pierExclusive != null)
            for (Cell c : all)
                if (pierExclusive.contains(c)) throw new Problem("pier_overlap", c);
        if (bearings != null && !bearings.isEmpty()) {
            if (!startCells.isEmpty()) requireAllBearings(bearings, startCells);
            if (!endCells.isEmpty()) requireAllBearings(bearings, endCells);
        }
        return new Footprint(Set.copyOf(startCells), Set.copyOf(endCells), top);
    }

    /** Every independent bearing set must have a non-empty cell intersection with the abutment. */
    private static void requireAllBearings(List<Set<Cell>> bearings, Set<Cell> abutment) {
        for (var bearing : bearings) {
            if (Collections.disjoint(bearing, abutment))
                throw new Problem("contact", abutment.iterator().next());
        }
    }

    /** atNormalizedStart: true → along [0, depth]; false → [length-depth, length]. */
    private static Set<Cell> body(Design d, boolean atNormalizedStart, int width, int depth) {
        Alignment a = d.alignment();
        double length = a.length();
        double s0 = atNormalizedStart ? 0 : length - depth;
        double s1 = atNormalizedStart ? depth : length;
        var cells = new LinkedHashSet<Cell>();
        SlabPlanner.along(d, s0, s1, 0, width, (z, start, end) -> {
            for (int x = start; x < end; x++) cells.add(new Cell(x, z));
        });
        if (cells.isEmpty()) throw new IllegalArgumentException("abutment");
        return cells;
    }

    /**
     * Sample dry ground under every abutment column and append body writes.
     * @return abutment terrain; never null
     */
    static Terrain append(Design d, Footprint foot, Land site, Map<Role, String> palette,
                          List<Write> writes, Set<Cell> occupied) {
        if (foot.start().isEmpty() && foot.end().isEmpty()) return Terrain.none();
        String material = palette.get(Role.ABUTMENT_BODY);
        if (material == null || material.isEmpty()) throw new IllegalArgumentException("material");
        var ground = new LinkedHashMap<Cell, Ground>();
        int[] reads = {0};
        int blocks = 0;
        int[] startH = {Integer.MAX_VALUE, 0}, endH = {Integer.MAX_VALUE, 0};
        StringBuilder evidence = new StringBuilder("abutment-1.3a1-hotfix|");
        blocks += fill(foot.start(), foot.top(), site, material, writes, occupied, ground, reads, startH, evidence);
        blocks += fill(foot.end(), foot.top(), site, material, writes, occupied, ground, reads, endH, evidence);
        if (startH[0] == Integer.MAX_VALUE) { startH[0] = 0; startH[1] = 0; }
        if (endH[0] == Integer.MAX_VALUE) { endH[0] = 0; endH[1] = 0; }
        String hash = UUID.nameUUIDFromBytes(evidence.append(ground).toString()
            .getBytes(StandardCharsets.UTF_8)).toString();
        return new Terrain(Map.copyOf(ground), Set.copyOf(foot.start()), Set.copyOf(foot.end()),
            material, blocks, startH[0], startH[1], endH[0], endH[1], foot.top(), hash);
    }

    private static int fill(Set<Cell> cells, int top, Land site, String material, List<Write> writes,
                            Set<Cell> occupied, Map<Cell, Ground> ground, int[] reads, int[] heightRange,
                            StringBuilder evidence) {
        if (cells.isEmpty()) return 0;
        int added = 0;
        evidence.append(cells);
        for (Cell c : cells) {
            if (occupied != null && occupied.contains(c)) throw new Problem("pier_overlap", c);
            var found = EngineeringTerrainService.findEngineeringGroundY(top - 1, top - 1 - MAX_DEPTH, y -> {
                if (++reads[0] > READ_LIMIT) throw new Problem("terrain_budget", c);
                Sample s = site.probe(c, y);
                return switch (s.kind()) {
                    case AIR -> false;
                    case WATER_SOURCE, FLOWING_WATER -> throw new Problem("pier_water", c);
                    case SUPPORT_GROUND -> {
                        ground.put(c, new Ground(y, s.state()));
                        yield true;
                    }
                    case PROTECTED -> throw new Problem("pier_blocked", c);
                    case UNAVAILABLE -> throw new Problem("chunk", c);
                };
            });
            // Zero-height: ground already at/above bearing underside — reject (no excavate).
            int start = found.orElseThrow(() -> new Problem("no_ground", c)) + 1;
            if (start >= top) throw new Problem("pier_blocked", c);
            int height = top - start;
            heightRange[0] = Math.min(heightRange[0], height);
            heightRange[1] = Math.max(heightRange[1], height);
            if (writes.size() + height > MAX_WRITES) throw new Problem("budget", c);
            for (int y = start; y < top; y++) {
                if (++reads[0] > READ_LIMIT) throw new Problem("terrain_budget", c);
                Sample s = site.probe(c, y);
                if (s.kind() != Kind.AIR) {
                    if (s.kind() == Kind.WATER_SOURCE || s.kind() == Kind.FLOWING_WATER)
                        throw new Problem("pier_water", c);
                    throw new Problem("pier_blocked", c);
                }
                site.checkReachable(c.x(), c.z(), y);
                site.checkColumn(c.x(), c.z(), y, y + 1);
            }
            for (int y = start; y < top; y++) {
                writes.add(new Write(c.x(), y, c.z(), material));
                added++;
            }
        }
        return added;
    }

    static boolean groundIntact(Terrain terrain, Land site) {
        if (terrain == null || terrain.isEmpty()) return true;
        for (var e : terrain.ground().entrySet()) {
            Sample s = site.probe(e.getKey(), e.getValue().y());
            if (s.kind() != Kind.SUPPORT_GROUND || !e.getValue().state().equals(s.state())) return false;
        }
        return true;
    }
}
