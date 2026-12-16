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

/** Straight-wall / wing / stepped abutment geometry and dry-land terrain (Phase 1.3A.2). */
final class BridgeAbutments {
    static final int MAX_DEPTH = 96;
    static final int READ_LIMIT = ProbeBudget.READ_LIMIT;

    private BridgeAbutments() {}

    static boolean active(Design d) {
        var a = d.section().abutment();
        return a != null && a.enabled();
    }

    /** Continuous outline for canvas / tests. */
    record Outline(String label, Point[] polygon) {}

    /** Per-column abutment occupancy after terrain sampling. */
    record BodyColumn(Cell cell, int groundY, int topY) {}

    /** Abutment terrain attached to the formal plan snapshot. */
    record Terrain(Map<Cell, Ground> ground, Map<Cell, Integer> tops, Set<Cell> startCells, Set<Cell> endCells,
                   String material, int blocks, int startMin, int startMax, int endMin, int endMax,
                   int top, String digest) {
        static Terrain none() {
            return new Terrain(Map.of(), Map.of(), Set.of(), Set.of(), "", 0, 0, 0, 0, 0, 0, "");
        }

        boolean isEmpty() { return ground.isEmpty(); }

        int columnTop(Cell c) {
            Integer t = tops.get(c);
            return t != null ? t : top;
        }

        /** True only for abutment body cells: groundY &lt; y &lt; columnTopY. */
        boolean containsBody(Cell c, int y) {
            Ground g = ground.get(c);
            return g != null && y > g.y() && y < columnTop(c);
        }

        int abutmentLayer(Write w) {
            Cell c = new Cell(w.x(), w.z());
            if (!containsBody(c, w.y())) return -1;
            return w.y() - ground.get(c).y();
        }
    }

    /**
     * Geometry-only footprint. {@code bodyStart}/{@code bodyEnd} are straight-wall cells used for
     * girder contact; {@code start}/{@code end} include wings/steps. {@code targetTop} is per-column.
     */
    record Footprint(Set<Cell> start, Set<Cell> end, Set<Cell> bodyStart, Set<Cell> bodyEnd,
                     Map<Cell, Integer> targetTop, int bearingTop) {
        Footprint(Set<Cell> start, Set<Cell> end, int top) {
            this(start, end, start, end, uniformTops(union(start, end), top), top);
        }

        private static Set<Cell> union(Set<Cell> a, Set<Cell> b) {
            var u = new LinkedHashSet<>(a);
            u.addAll(b);
            return u;
        }

        private static Map<Cell, Integer> uniformTops(Set<Cell> cells, int top) {
            var m = new LinkedHashMap<Cell, Integer>();
            for (Cell c : cells) m.put(c, top);
            return Map.copyOf(m);
        }
    }

    /** Shared continuous rectangles for preview and tests (user START/END labels). */
    static List<Outline> outlineRects(Design d) {
        if (!active(d)) return List.of();
        AbutmentSpec spec = d.section().abutment();
        Alignment a = d.alignment();
        if (a == null) throw new IllegalArgumentException("path_required");
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        var out = new ArrayList<Outline>();
        if (spec.placement() == AbutmentPlacement.START || spec.placement() == AbutmentPlacement.BOTH) {
            boolean atNorm = !swap;
            out.add(new Outline("START", SlabPlanner.endOutline(d, atNorm, spec.width(), spec.depth())));
            addExtensionOutlines(out, "START", d, atNorm, spec);
        }
        if (spec.placement() == AbutmentPlacement.END || spec.placement() == AbutmentPlacement.BOTH) {
            boolean atNorm = swap;
            out.add(new Outline("END", SlabPlanner.endOutline(d, atNorm, spec.width(), spec.depth())));
            addExtensionOutlines(out, "END", d, atNorm, spec);
        }
        return List.copyOf(out);
    }

    private static void addExtensionOutlines(List<Outline> out, String label, Design d,
                                             boolean atNormalizedStart, AbutmentSpec spec) {
        if (spec.type() == AbutmentType.WING_WALL && spec.wing() != null) {
            for (Point[] wing : wingOutlines(d, atNormalizedStart, spec))
                out.add(new Outline(label + "_WING", wing));
        }
        if (spec.type() == AbutmentType.STEPPED && spec.step() != null) {
            StepSpec step = spec.step();
            for (int i = 1; i <= step.count(); i++)
                out.add(new Outline(label + "_STEP" + i,
                    stepOutline(d, atNormalizedStart, spec.width(), spec.depth(), step, i)));
        }
    }

    /** User START = (x1,z1), END = (x2,z2). Extensions go landward only. */
    static Footprint prepare(Design d, Set<Cell> pierExclusive, List<Set<Cell>> bearings) {
        AbutmentSpec spec = d.section().abutment();
        if (spec == null || !spec.enabled())
            return new Footprint(Set.of(), Set.of(), Set.of(), Set.of(), Map.of(), 0);
        Alignment a = d.alignment();
        if (a == null) throw new IllegalArgumentException("path_required");
        if (a.length() < spec.depth() + 1) throw new IllegalArgumentException("abutment_overlap");
        int bearingTop = (int) (d.elevation() - d.section().thickness() - d.section().girderHeight());
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        boolean wantStart = spec.placement() == AbutmentPlacement.START
            || spec.placement() == AbutmentPlacement.BOTH;
        boolean wantEnd = spec.placement() == AbutmentPlacement.END
            || spec.placement() == AbutmentPlacement.BOTH;

        Set<Cell> bodyStart = wantStart ? body(d, !swap, spec.width(), spec.depth()) : Set.of();
        Set<Cell> bodyEnd = wantEnd ? body(d, swap, spec.width(), spec.depth()) : Set.of();
        if (!bodyStart.isEmpty() && !bodyEnd.isEmpty()) {
            for (Cell c : bodyStart)
                if (bodyEnd.contains(c)) throw new Problem("abutment_overlap", c);
        }
        if (bearings != null && !bearings.isEmpty()) {
            if (!bodyStart.isEmpty()) requireAllBearings(bearings, bodyStart);
            if (!bodyEnd.isEmpty()) requireAllBearings(bearings, bodyEnd);
        }

        var targetTop = new LinkedHashMap<Cell, Integer>();
        Set<Cell> start = new LinkedHashSet<>(bodyStart);
        Set<Cell> end = new LinkedHashSet<>(bodyEnd);
        for (Cell c : bodyStart) targetTop.put(c, bearingTop);
        for (Cell c : bodyEnd) targetTop.put(c, bearingTop);

        if (spec.type() == AbutmentType.WING_WALL) {
            if (wantStart) mergeWing(d, !swap, spec, bodyStart, start, targetTop, bearingTop, pierExclusive);
            if (wantEnd) mergeWing(d, swap, spec, bodyEnd, end, targetTop, bearingTop, pierExclusive);
        } else if (spec.type() == AbutmentType.STEPPED) {
            if (wantStart) mergeSteps(d, !swap, spec, bodyStart, start, targetTop, bearingTop, pierExclusive);
            if (wantEnd) mergeSteps(d, swap, spec, bodyEnd, end, targetTop, bearingTop, pierExclusive);
        }

        if (!start.isEmpty() && !end.isEmpty()) {
            for (Cell c : start)
                if (end.contains(c)) throw new Problem("abutment_overlap", c);
        }
        Set<Cell> all = new HashSet<>(start);
        all.addAll(end);
        if (pierExclusive != null)
            for (Cell c : all)
                if (pierExclusive.contains(c)) throw new Problem("pier_overlap", c);
        if (all.size() > ProbeBudget.MAX_COLUMNS)
            throw new Problem("terrain_budget", all.iterator().next());
        long minWrites = 0;
        for (Cell c : all) minWrites += 1; // at least one block per column if ground allows
        if (minWrites > MAX_WRITES) throw new Problem("budget", all.iterator().next());

        return new Footprint(Set.copyOf(start), Set.copyOf(end), Set.copyOf(bodyStart), Set.copyOf(bodyEnd),
            Map.copyOf(targetTop), bearingTop);
    }

    private static void requireAllBearings(List<Set<Cell>> bearings, Set<Cell> abutment) {
        for (var bearing : bearings) {
            if (Collections.disjoint(bearing, abutment))
                throw new Problem("contact", abutment.iterator().next());
        }
    }

    private static Set<Cell> body(Design d, boolean atNormalizedStart, int width, int depth) {
        var cells = new LinkedHashSet<Cell>();
        SlabPlanner.endRect(d, atNormalizedStart, width, depth, (z, start, end) -> {
            for (int x = start; x < end; x++) cells.add(new Cell(x, z));
        });
        if (cells.isEmpty()) throw new IllegalArgumentException("abutment");
        return cells;
    }

    /** Outward unit (landward) and left normal for a normalized end. */
    private static double[] frame(Design d, boolean atNormalizedStart) {
        Alignment a = d.alignment();
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        double x0 = swap ? a.x2() : a.x1(), z0 = swap ? a.z2() : a.z1();
        double x1 = swap ? a.x1() : a.x2(), z1 = swap ? a.z1() : a.z2();
        double dx = x1 - x0, dz = z1 - z0;
        double len = Math.hypot(dx, dz);
        double ix = dx / len, iz = dz / len; // inward from normalized start toward end
        // atNormalizedStart: outward = -inward; else outward = +inward (from normalized end)
        double ox = atNormalizedStart ? -ix : ix, oz = atNormalizedStart ? -iz : iz;
        double lx = -oz, lz = ox; // left of outward
        return new double[]{ox, oz, lx, lz, x0, z0, x1, z1, len};
    }

    private static void mergeWing(Design d, boolean atNormalizedStart, AbutmentSpec spec, Set<Cell> body,
                                  Set<Cell> into, Map<Cell, Integer> tops, int bearingTop,
                                  Set<Cell> pierExclusive) {
        WingSpec wing = spec.wing();
        double[] f = frame(d, atNormalizedStart);
        double ox = f[0], oz = f[1], lx = f[2], lz = f[3];
        double ang = Math.toRadians(wing.angleDeg());
        double cos = Math.cos(ang), sin = Math.sin(ang);
        // Landward face center and half-width along left normal.
        double[] face = landwardFace(d, atNormalizedStart, spec.width(), spec.depth(), f);
        double cx = face[0], cz = face[1], half = face[2];
        // Left / right wing directions: rotate outward by ±angle.
        double ldx = ox * cos - lx * sin, ldz = oz * cos - lz * sin;
        double rdx = ox * cos + lx * sin, rdz = oz * cos + lz * sin;
        double llen = Math.hypot(ldx, ldz), rlen = Math.hypot(rdx, rdz);
        double halfT = wing.thickness() / 2.0;
        // Pull origins half a cell into the body so wings share a face (orientedRect end is exclusive).
        double pull = 0.5;
        double reach = wing.length() + pull;
        ldx = ldx / llen * reach;
        ldz = ldz / llen * reach;
        rdx = rdx / rlen * reach;
        rdz = rdz / rlen * reach;
        double lox = cx - lx * half - ox * pull, loz = cz - lz * half - oz * pull;
        double rox = cx + lx * half - ox * pull, roz = cz + lz * half - oz * pull;
        Set<Cell> left = rasterOriented(lox, loz, ldx, ldz, halfT);
        Set<Cell> right = rasterOriented(rox, roz, rdx, rdz, halfT);
        requireConnected(body, left);
        requireConnected(body, right);
        for (Cell c : left) {
            if (right.contains(c) && !body.contains(c)) {
                // Shared landward corner cells OK; reject mid-fill between wings.
            }
            mergeCell(c, into, tops, bearingTop, pierExclusive, body);
        }
        for (Cell c : right) mergeCell(c, into, tops, bearingTop, pierExclusive, body);
        // Reject wings overlapping each other away from the body face.
        for (Cell c : left) {
            if (right.contains(c) && !touchesBody(c, body) && !body.contains(c))
                throw new Problem("abutment_overlap", c);
        }
    }

    private static double[] landwardFace(Design d, boolean atNormalizedStart, int width, int depth,
                                         double[] f) {
        double ox = f[0], oz = f[1], lx = f[2], lz = f[3];
        double x0 = f[4], z0 = f[5], x1 = f[6], z1 = f[7], len = f[8];
        // Face center at landward end of body strip.
        double fx, fz;
        if (atNormalizedStart) {
            fx = x0; fz = z0;
        } else {
            fx = x1; fz = z1;
        }
        // Snap transverse like cardinal abutments when path is cardinal.
        double half = width / 2.0;
        if (BridgePlanner.cardinal(d.alignment())) {
            double left = Math.floor((d.section().width() - width) / 2.0);
            half = width / 2.0;
            // Use geometric half along path normal for wing anchors; width already snapped in body.
        }
        return new double[]{fx, fz, half};
    }

    private static void mergeSteps(Design d, boolean atNormalizedStart, AbutmentSpec spec, Set<Cell> body,
                                   Set<Cell> into, Map<Cell, Integer> tops, int bearingTop,
                                   Set<Cell> pierExclusive) {
        StepSpec step = spec.step();
        double[] f = frame(d, atNormalizedStart);
        double ox = f[0], oz = f[1];
        double[] face = landwardFace(d, atNormalizedStart, spec.width(), spec.depth(), f);
        double fx = face[0], fz = face[1];
        double half = spec.width() / 2.0;
        for (int i = 1; i <= step.count(); i++) {
            int topY = bearingTop - i * step.rise();
            // First step pulls 0.5 into the body so faces share cells with the straight wall.
            double pull = i == 1 ? 0.5 : 0;
            double sx = fx + ox * ((i - 1) * step.run() - pull);
            double sz = fz + oz * ((i - 1) * step.run() - pull);
            double ax = ox * (step.run() + pull), az = oz * (step.run() + pull);
            Set<Cell> band = rasterOriented(sx, sz, ax, az, half);
            for (Cell c : band) {
                if (pierExclusive != null && pierExclusive.contains(c)) throw new Problem("pier_overlap", c);
                into.add(c);
                tops.merge(c, topY, Math::max);
            }
        }
    }

    private static Set<Cell> rasterOriented(double ox, double oz, double ax, double az, double halfW) {
        var cells = new LinkedHashSet<Cell>();
        SlabPlanner.orientedRect(ox, oz, ax, az, halfW, (z, start, end) -> {
            for (int x = start; x < end; x++) {
                if (Math.abs(x) > 30_000_000 || Math.abs(z) > 30_000_000)
                    throw new IllegalArgumentException("bounds");
                cells.add(new Cell(x, z));
            }
        });
        if (cells.isEmpty()) throw new IllegalArgumentException("abutment");
        return cells;
    }

    private static void mergeCell(Cell c, Set<Cell> into, Map<Cell, Integer> tops, int topY,
                                  Set<Cell> pierExclusive, Set<Cell> body) {
        if (pierExclusive != null && pierExclusive.contains(c)) throw new Problem("pier_overlap", c);
        into.add(c);
        tops.merge(c, topY, Math::max);
    }

    private static boolean touchesBody(Cell c, Set<Cell> body) {
        return body.contains(c)
            || body.contains(new Cell(c.x() - 1, c.z())) || body.contains(new Cell(c.x() + 1, c.z()))
            || body.contains(new Cell(c.x(), c.z() - 1)) || body.contains(new Cell(c.x(), c.z() + 1));
    }

    private static void requireConnected(Set<Cell> body, Set<Cell> wing) {
        for (Cell c : wing)
            if (body.contains(c) || touchesBody(c, body)) return;
        throw new Problem("contact", wing.iterator().next());
    }

    private static List<Point[]> wingOutlines(Design d, boolean atNormalizedStart, AbutmentSpec spec) {
        WingSpec wing = spec.wing();
        double[] f = frame(d, atNormalizedStart);
        double ox = f[0], oz = f[1], lx = f[2], lz = f[3];
        double ang = Math.toRadians(wing.angleDeg());
        double cos = Math.cos(ang), sin = Math.sin(ang);
        double[] face = landwardFace(d, atNormalizedStart, spec.width(), spec.depth(), f);
        double cx = face[0], cz = face[1], half = face[2];
        double ldx = ox * cos - lx * sin, ldz = oz * cos - lz * sin;
        double rdx = ox * cos + lx * sin, rdz = oz * cos + lz * sin;
        double llen = Math.hypot(ldx, ldz), rlen = Math.hypot(rdx, rdz);
        double halfT = wing.thickness() / 2.0;
        double pull = 0.5, reach = wing.length() + pull;
        ldx = ldx / llen * reach;
        ldz = ldz / llen * reach;
        rdx = rdx / rlen * reach;
        rdz = rdz / rlen * reach;
        return List.of(
            SlabPlanner.orientedOutline(cx - lx * half - ox * pull, cz - lz * half - oz * pull, ldx, ldz, halfT),
            SlabPlanner.orientedOutline(cx + lx * half - ox * pull, cz + lz * half - oz * pull, rdx, rdz, halfT)
        );
    }

    private static Point[] stepOutline(Design d, boolean atNormalizedStart, int width, int depth,
                                       StepSpec step, int i) {
        double[] f = frame(d, atNormalizedStart);
        double ox = f[0], oz = f[1];
        double[] face = landwardFace(d, atNormalizedStart, width, depth, f);
        double sx = face[0] + ox * ((i - 1) * step.run());
        double sz = face[1] + oz * ((i - 1) * step.run());
        return SlabPlanner.orientedOutline(sx, sz, ox * step.run(), oz * step.run(), width / 2.0);
    }

    static Terrain append(Design d, Footprint foot, Land site, Map<Role, String> palette,
                          List<Write> writes, Set<Cell> occupied, ProbeBudget budget) {
        Objects.requireNonNull(budget, "budget");
        if (foot.start().isEmpty() && foot.end().isEmpty()) return Terrain.none();
        String material = palette.get(Role.ABUTMENT_BODY);
        if (material == null || material.isEmpty()) throw new IllegalArgumentException("material");
        var ground = new LinkedHashMap<Cell, Ground>();
        var tops = new LinkedHashMap<Cell, Integer>();
        int blocks = 0;
        int[] startH = {Integer.MAX_VALUE, 0}, endH = {Integer.MAX_VALUE, 0};
        StringBuilder evidence = new StringBuilder("abutment-1.3a2|");
        blocks += fill(foot.start(), foot.targetTop(), site, material, writes, occupied, ground, tops,
            budget, startH, evidence);
        blocks += fill(foot.end(), foot.targetTop(), site, material, writes, occupied, ground, tops,
            budget, endH, evidence);
        if (startH[0] == Integer.MAX_VALUE) { startH[0] = 0; startH[1] = 0; }
        if (endH[0] == Integer.MAX_VALUE) { endH[0] = 0; endH[1] = 0; }
        int maxTop = foot.bearingTop();
        for (int t : tops.values()) maxTop = Math.max(maxTop, t);
        String hash = UUID.nameUUIDFromBytes(evidence.append(ground).append(tops).toString()
            .getBytes(StandardCharsets.UTF_8)).toString();
        return new Terrain(Map.copyOf(ground), Map.copyOf(tops), Set.copyOf(foot.start()), Set.copyOf(foot.end()),
            material, blocks, startH[0], startH[1], endH[0], endH[1], maxTop, hash);
    }

    static Terrain append(Design d, Footprint foot, Land site, Map<Role, String> palette,
                          List<Write> writes, Set<Cell> occupied) {
        return append(d, foot, site, palette, writes, occupied, new ProbeBudget());
    }

    private static int fill(Set<Cell> cells, Map<Cell, Integer> targetTop, Land site, String material,
                            List<Write> writes, Set<Cell> occupied, Map<Cell, Ground> ground,
                            Map<Cell, Integer> tops, ProbeBudget budget, int[] heightRange,
                            StringBuilder evidence) {
        if (cells.isEmpty()) return 0;
        int added = 0;
        evidence.append(cells);
        for (Cell c : cells) {
            if (occupied != null && occupied.contains(c)) throw new Problem("pier_overlap", c);
            int top = targetTop.getOrDefault(c, Integer.MIN_VALUE);
            if (top == Integer.MIN_VALUE) throw new IllegalArgumentException("abutment");
            budget.column(c);
            var found = EngineeringTerrainService.findEngineeringGroundY(top - 1, top - 1 - MAX_DEPTH, y -> {
                budget.read(c);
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
            int start = found.orElseThrow(() -> new Problem("no_ground", c)) + 1;
            if (start >= top) throw new Problem("pier_blocked", c);
            int height = top - start;
            heightRange[0] = Math.min(heightRange[0], height);
            heightRange[1] = Math.max(heightRange[1], height);
            if (writes.size() + height > MAX_WRITES) throw new Problem("budget", c);
            for (int y = start; y < top; y++) {
                budget.read(c);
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
            tops.put(c, top);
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
