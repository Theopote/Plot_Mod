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

    /**
     * Shared bridgehead frame from snapped {@link SlabPlanner#endOutline} — wings/steps/preview
     * must not recompute transverse snap from raw Alignment.
     */
    record EndFrame(Point landLeft, Point landRight, double ox, double oz, double lx, double lz,
                    int bearingTop) {
        Point landCenter() {
            return new Point((landLeft.x() + landRight.x()) / 2, (landLeft.z() + landRight.z()) / 2);
        }

        double halfWidth() {
            return Math.hypot(landRight.x() - landLeft.x(), landRight.z() - landLeft.z()) / 2;
        }
    }

    static EndFrame endFrame(Design d, boolean atNormalizedStart, int bearingTop) {
        AbutmentSpec spec = d.section().abutment();
        Point[] poly = SlabPlanner.endOutline(d, atNormalizedStart, spec.width(), spec.depth());
        // endOutline: [nearL, farL, farR, nearR] for START; landward = near edge poly[0], poly[3]
        // for END outline: landward is far edge poly[1], poly[2]
        Point landLeft, landRight, inlandLeft;
        if (atNormalizedStart) {
            landLeft = poly[0];
            landRight = poly[3];
            inlandLeft = poly[1];
        } else {
            landLeft = poly[1];
            landRight = poly[2];
            inlandLeft = poly[0];
        }
        double ix = inlandLeft.x() - landLeft.x(), iz = inlandLeft.z() - landLeft.z();
        double ilen = Math.hypot(ix, iz);
        if (ilen < 1e-9) throw new IllegalArgumentException("abutment");
        double ox = -ix / ilen, oz = -iz / ilen; // landward
        double tx = landRight.x() - landLeft.x(), tz = landRight.z() - landLeft.z();
        double tlen = Math.hypot(tx, tz);
        double lx = tlen < 1e-9 ? -oz : tx / tlen, lz = tlen < 1e-9 ? ox : tz / tlen; // left→right
        return new EndFrame(landLeft, landRight, ox, oz, lx, lz, bearingTop);
    }

    /** Shared continuous rectangles for preview and tests (user START/END labels). */
    static List<Outline> outlineRects(Design d) {
        if (!active(d)) return List.of();
        AbutmentSpec spec = d.section().abutment();
        Alignment a = d.alignment();
        if (a == null) throw new IllegalArgumentException("path_required");
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        int bearingTop = (int) (d.elevation() - d.section().thickness() - d.section().girderHeight());
        var out = new ArrayList<Outline>();
        if (spec.placement() == AbutmentPlacement.START || spec.placement() == AbutmentPlacement.BOTH) {
            boolean atNorm = !swap;
            out.add(new Outline("START", SlabPlanner.endOutline(d, atNorm, spec.width(), spec.depth())));
            addExtensionOutlines(out, "START", d, atNorm, spec, bearingTop);
        }
        if (spec.placement() == AbutmentPlacement.END || spec.placement() == AbutmentPlacement.BOTH) {
            boolean atNorm = swap;
            out.add(new Outline("END", SlabPlanner.endOutline(d, atNorm, spec.width(), spec.depth())));
            addExtensionOutlines(out, "END", d, atNorm, spec, bearingTop);
        }
        return List.copyOf(out);
    }

    private static void addExtensionOutlines(List<Outline> out, String label, Design d,
                                             boolean atNormalizedStart, AbutmentSpec spec, int bearingTop) {
        EndFrame frame = endFrame(d, atNormalizedStart, bearingTop);
        if (spec.type() == AbutmentType.WING_WALL && spec.wing() != null) {
            // One outline label per end — combine both wings under the end name for canvas.
            for (Point[] wing : wingOutlines(frame, spec.wing()))
                out.add(new Outline(label, wing));
        }
        if (spec.type() == AbutmentType.STEPPED && spec.step() != null) {
            StepSpec step = spec.step();
            for (int i = 1; i <= step.count(); i++)
                out.add(new Outline(label, stepOutline(frame, step, i)));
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

    private static void mergeWing(Design d, boolean atNormalizedStart, AbutmentSpec spec, Set<Cell> body,
                                  Set<Cell> into, Map<Cell, Integer> tops, int bearingTop,
                                  Set<Cell> pierExclusive) {
        EndFrame frame = endFrame(d, atNormalizedStart, bearingTop);
        WingSpec wing = spec.wing();
        Set<Cell> left = rasterWing(frame, wing, true);
        Set<Cell> right = rasterWing(frame, wing, false);
        requireFullyConnected(body, left);
        requireFullyConnected(body, right);
        for (Cell c : left) mergeCell(c, into, tops, bearingTop, pierExclusive);
        for (Cell c : right) mergeCell(c, into, tops, bearingTop, pierExclusive);
        for (Cell c : left) {
            if (right.contains(c) && !touchesBody(c, body) && !body.contains(c))
                throw new Problem("abutment_overlap", c);
        }
    }

    /**
     * Edge-anchored wing: outer face fixed on landward outer corner; thickness grows inward
     * toward the abutment centerline. Length is exact landward reach (no pull fudge).
     * A one-cell face-normal stub guarantees 4-neighbor contact when the arm is angled.
     */
    private static Set<Cell> rasterWing(EndFrame frame, WingSpec wing, boolean leftSide) {
        double ox = frame.ox(), oz = frame.oz(), lx = frame.lx(), lz = frame.lz();
        double ang = Math.toRadians(wing.angleDeg());
        double cos = Math.cos(ang), sin = Math.sin(ang);
        // Flare away from centerline: left toward −lx, right toward +lx.
        double wx = leftSide ? ox * cos - lx * sin : ox * cos + lx * sin;
        double wz = leftSide ? oz * cos - lz * sin : oz * cos + lz * sin;
        double wlen = Math.hypot(wx, wz);
        wx = wx / wlen * wing.length();
        wz = wz / wlen * wing.length();
        Point outer = leftSide ? frame.landLeft() : frame.landRight();
        // Thickness grows inward toward centerline so outer edge stays on the body outer edge.
        double ix = leftSide ? lx : -lx, iz = leftSide ? lz : -lz;
        double halfT = wing.thickness() / 2.0;
        double ox0 = outer.x() + ix * halfT;
        double oz0 = outer.z() + iz * halfT;
        Set<Cell> cells = new LinkedHashSet<>(rasterOriented(ox0, oz0, wx, wz, halfT));
        // Connection band: one cell along body outward from the landward face (not added to length).
        cells.addAll(rasterOriented(ox0, oz0, ox, oz, halfT));
        return cells;
    }

    private static void mergeSteps(Design d, boolean atNormalizedStart, AbutmentSpec spec, Set<Cell> body,
                                   Set<Cell> into, Map<Cell, Integer> tops, int bearingTop,
                                   Set<Cell> pierExclusive) {
        EndFrame frame = endFrame(d, atNormalizedStart, bearingTop);
        StepSpec step = spec.step();
        double half = frame.halfWidth();
        Point mid = frame.landCenter();
        for (int i = 1; i <= step.count(); i++) {
            int topY = bearingTop - i * step.rise();
            // Face-adjacent: first step starts on the landward face (no pull into body).
            double sx = mid.x() + frame.ox() * ((i - 1) * step.run());
            double sz = mid.z() + frame.oz() * ((i - 1) * step.run());
            Set<Cell> band = rasterOriented(sx, sz, frame.ox() * step.run(), frame.oz() * step.run(), half);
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
                                  Set<Cell> pierExclusive) {
        if (pierExclusive != null && pierExclusive.contains(c)) throw new Problem("pier_overlap", c);
        into.add(c);
        tops.merge(c, topY, Math::max);
    }

    private static boolean touchesBody(Cell c, Set<Cell> body) {
        return body.contains(c)
            || body.contains(new Cell(c.x() - 1, c.z())) || body.contains(new Cell(c.x() + 1, c.z()))
            || body.contains(new Cell(c.x(), c.z() - 1)) || body.contains(new Cell(c.x(), c.z() + 1));
    }

    /** Every wing-only cell must 4-neighbor-belong to a component that touches the body. */
    private static void requireFullyConnected(Set<Cell> body, Set<Cell> wing) {
        var extras = new LinkedHashSet<Cell>();
        for (Cell c : wing) if (!body.contains(c)) extras.add(c);
        if (extras.isEmpty()) return; // wing entirely on body face - connected
        var visited = new HashSet<Cell>();
        var q = new ArrayDeque<Cell>();
        for (Cell c : extras) {
            if (touchesBody(c, body)) {
                q.add(c);
                visited.add(c);
            }
        }
        if (q.isEmpty()) throw new Problem("contact", extras.iterator().next());
        while (!q.isEmpty()) {
            Cell c = q.removeFirst();
            for (Cell n : List.of(
                new Cell(c.x() - 1, c.z()), new Cell(c.x() + 1, c.z()),
                new Cell(c.x(), c.z() - 1), new Cell(c.x(), c.z() + 1))) {
                if (extras.contains(n) && visited.add(n)) q.add(n);
            }
        }
        for (Cell c : extras)
            if (!visited.contains(c)) throw new Problem("contact", c);
    }

    private static List<Point[]> wingOutlines(EndFrame frame, WingSpec wing) {
        return List.of(wingOutline(frame, wing, true), wingOutline(frame, wing, false));
    }

    private static Point[] wingOutline(EndFrame frame, WingSpec wing, boolean leftSide) {
        double ox = frame.ox(), oz = frame.oz(), lx = frame.lx(), lz = frame.lz();
        double ang = Math.toRadians(wing.angleDeg());
        double cos = Math.cos(ang), sin = Math.sin(ang);
        double wx = leftSide ? ox * cos - lx * sin : ox * cos + lx * sin;
        double wz = leftSide ? oz * cos - lz * sin : oz * cos + lz * sin;
        double wlen = Math.hypot(wx, wz);
        wx = wx / wlen * wing.length();
        wz = wz / wlen * wing.length();
        Point outer = leftSide ? frame.landLeft() : frame.landRight();
        double ix = leftSide ? lx : -lx, iz = leftSide ? lz : -lz;
        double halfT = wing.thickness() / 2.0;
        return SlabPlanner.orientedOutline(outer.x() + ix * halfT, outer.z() + iz * halfT, wx, wz, halfT);
    }

    private static Point[] stepOutline(EndFrame frame, StepSpec step, int i) {
        Point mid = frame.landCenter();
        double sx = mid.x() + frame.ox() * ((i - 1) * step.run());
        double sz = mid.z() + frame.oz() * ((i - 1) * step.run());
        return SlabPlanner.orientedOutline(sx, sz, frame.ox() * step.run(), frame.oz() * step.run(),
            frame.halfWidth());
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
