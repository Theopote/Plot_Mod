package com.plot.plugin.bridge;

import com.plot.core.terrain.EngineeringTerrainService;
import com.plot.plugin.bridge.BridgeAbutments.Footprint;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.BridgeSupports.Ground;
import com.plot.plugin.bridge.BridgeSupports.Kind;
import com.plot.plugin.bridge.BridgeSupports.Land;
import com.plot.plugin.bridge.BridgeSupports.Problem;
import com.plot.plugin.bridge.BridgeSupports.Sample;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Read-only approach terrain analysis (Phase 1.3A.3.1 closure). Never writes AIR or construct
 * plan cells. Walk contract: groundWalkY = groundBlockY + 1; delta = targetWalkY - groundWalkY.
 */
final class BridgeApproachAnalysis {
    static final int MAX_DEPTH = BridgeSupports.MAX_DEPTH;
    /** Soft slope warn threshold (rise/run); does not auto-extend length. */
    static final double STEEP_SLOPE = 0.5;

    private BridgeApproachAnalysis() {}

    enum CellClass { NONE, FILL, CUT, ABUT_CONFLICT, UNSAFE }

    /**
     * @param groundBlockY top solid ground block Y
     * @param targetWalkY walking elevation for this column
     * @param delta targetWalkY - (groundBlockY + 1); &gt;0 fill, &lt;0 cut
     */
    record CellDiff(Cell cell, CellClass kind, int groundBlockY, int targetWalkY, int delta) {}

    record EndAnalysis(int targetWalkY, double slope, boolean steep,
                       int groundMin, int groundMax,
                       int fillColumns, int cutColumns, int fillBlocks, int cutBlocks,
                       int noneColumns, int abutConflict, int unsafe,
                       List<CellDiff> diffs, Set<Cell> cells) {
        static EndAnalysis empty() {
            return new EndAnalysis(0, 0, false, 0, 0, 0, 0, 0, 0, 0, 0, 0, List.of(), Set.of());
        }
    }

    /**
     * Stamp: project/bridge/revision + world session/dimension/instance + projection + approach + digest.
     */
    record Stamp(UUID bridgeId, long revision, Alignment alignment, ApproachSpec approach,
                 String worldKey, String digest) {}

    record Result(Stamp stamp, BridgeApproach.Footprint footprint,
                  EndAnalysis start, EndAnalysis end,
                  int fillColumns, int cutColumns, int fillBlocks, int cutBlocks,
                  int noneColumns, int abutConflict, int unsafe,
                  List<CellDiff> diffs, Map<Cell, Ground> ground, String issue) {
        boolean ok() { return issue == null; }

        /** Prefer start target when present, else end (compat for single-end callers). */
        int targetWalkY() {
            if (start != null && !start.cells().isEmpty()) return start.targetWalkY();
            if (end != null && !end.cells().isEmpty()) return end.targetWalkY();
            return 0;
        }

        double slope() {
            double s = 0;
            int n = 0;
            if (start != null && !start.cells().isEmpty()) { s += start.slope(); n++; }
            if (end != null && !end.cells().isEmpty()) { s += end.slope(); n++; }
            return n == 0 ? 0 : s / n;
        }

        boolean steep() {
            return (start != null && start.steep()) || (end != null && end.steep());
        }
    }

    /** World height bounds for MANUAL target validation (Minecraft-like defaults for tests). */
    record WorldBounds(int bottomY, int height) {
        static WorldBounds DEFAULT = new WorldBounds(-64, 384);
        int topExclusive() { return bottomY + height; }
    }

    static Result analyze(Design d, Land site, String worldKey, Footprint abutFoot) {
        return analyze(d, site, worldKey, abutFoot, WorldBounds.DEFAULT);
    }

    static Result analyze(Design d, Land site, String worldKey, Footprint abutFoot, WorldBounds bounds) {
        Objects.requireNonNull(site, "site");
        if (!BridgeApproach.active(d)) {
            return empty(d, worldKey, "approach_off");
        }
        BridgeApproach.Footprint foot;
        try {
            foot = BridgeApproach.prepare(d);
        } catch (IllegalArgumentException e) {
            return empty(d, worldKey, e.getMessage());
        }
        ApproachSpec spec = d.section().approach();
        try {
            validateManualTarget(spec, bounds);
        } catch (IllegalArgumentException e) {
            return fail(d, worldKey, foot, e.getMessage());
        }

        int deckWalkY = (int) Math.floor(d.elevation());
        var budget = new ProbeBudget();
        var ground = new LinkedHashMap<Cell, Ground>();
        StringBuilder evidence = new StringBuilder("approach-1.3a31c|");

        EndAnalysis startEnd;
        EndAnalysis endEnd;
        try {
            startEnd = analyzeEnd(d, site, foot.start(), true, deckWalkY, spec, abutFoot, ground, budget, evidence);
            endEnd = analyzeEnd(d, site, foot.end(), false, deckWalkY, spec, abutFoot, ground, budget, evidence);
        } catch (Problem p) {
            return fail(d, worldKey, foot, p.getMessage());
        } catch (IllegalArgumentException e) {
            return fail(d, worldKey, foot, e.getMessage());
        }

        var diffs = new ArrayList<CellDiff>();
        diffs.addAll(startEnd.diffs());
        diffs.addAll(endEnd.diffs());
        int fillCols = startEnd.fillColumns() + endEnd.fillColumns();
        int cutCols = startEnd.cutColumns() + endEnd.cutColumns();
        int fillBlocks = startEnd.fillBlocks() + endEnd.fillBlocks();
        int cutBlocks = startEnd.cutBlocks() + endEnd.cutBlocks();
        int none = startEnd.noneColumns() + endEnd.noneColumns();
        int conflict = startEnd.abutConflict() + endEnd.abutConflict();
        int unsafe = startEnd.unsafe() + endEnd.unsafe();

        String digest = UUID.nameUUIDFromBytes(evidence.append('|')
            .append(startEnd.targetWalkY()).append('/')
            .append(endEnd.targetWalkY()).append('|')
            .append(fillBlocks).append('/').append(cutBlocks).toString()
            .getBytes(StandardCharsets.UTF_8)).toString();
        return new Result(stamp(d, worldKey, digest), foot, startEnd, endEnd,
            fillCols, cutCols, fillBlocks, cutBlocks, none, conflict, unsafe,
            List.copyOf(diffs), Map.copyOf(ground), null);
    }

    private static EndAnalysis analyzeEnd(Design d, Land site, Set<Cell> cells, boolean startSide,
                                          int deckWalkY, ApproachSpec spec, Footprint abutFoot,
                                          Map<Cell, Ground> ground, ProbeBudget budget,
                                          StringBuilder evidence) {
        if (cells.isEmpty()) return EndAnalysis.empty();

        for (Cell c : cells) {
            if (ground.containsKey(c)) continue;
            budget.column(c);
            int topY = site.columnTopY(c, deckWalkY + MAX_DEPTH);
            int bottom = topY - MAX_DEPTH;
            var found = EngineeringTerrainService.findEngineeringGroundY(topY, bottom, y -> {
                budget.read(c);
                Sample s = site.probe(c, y);
                return switch (s.kind()) {
                    case AIR -> false;
                    case WATER_SOURCE, FLOWING_WATER -> throw new Problem("pier_water", c);
                    case SUPPORT_GROUND -> {
                        ground.put(c, new Ground(y, s.state()));
                        evidence.append(c).append('@').append(y).append(':')
                            .append(s.state() == null ? "" : s.state()).append(';');
                        yield true;
                    }
                    case PROTECTED -> throw new Problem("pier_blocked", c);
                    case UNAVAILABLE -> throw new Problem("chunk", c);
                };
            });
            if (found.isEmpty()) throw new Problem("no_ground", c);
        }

        int targetWalkY = resolveTargetWalkY(d, spec, cells, ground, startSide);
        int length = spec.length();
        double run = Math.max(1, length);
        double slope = Math.abs(targetWalkY - deckWalkY) / run;
        boolean steep = slope > STEEP_SLOPE;

        int[] stationWalk = stationWalkYs(deckWalkY, targetWalkY, length);

        var diffs = new ArrayList<CellDiff>();
        int fillCols = 0, cutCols = 0, fillBlocks = 0, cutBlocks = 0, none = 0, conflict = 0, unsafe = 0;
        int gMin = Integer.MAX_VALUE, gMax = Integer.MIN_VALUE;
        Map<Cell, Integer> abutTops = abutFoot == null ? Map.of() : abutFoot.targetTop();
        Set<Cell> abutCells = abutFoot == null ? Set.of()
            : union(abutFoot.start(), abutFoot.end());

        for (Cell c : cells) {
            Ground g = ground.get(c);
            if (g == null) {
                diffs.add(new CellDiff(c, CellClass.UNSAFE, Integer.MIN_VALUE, deckWalkY, 0));
                unsafe++;
                continue;
            }
            int groundBlockY = g.y();
            gMin = Math.min(gMin, groundBlockY);
            gMax = Math.max(gMax, groundBlockY);
            int groundWalkY = groundBlockY + 1;
            int station = stationIndex(c, cells, d, startSide, length);
            int targetWalk = stationWalk[station];
            int delta = targetWalk - groundWalkY;

            CellClass kind = classifyJoin(c, groundBlockY, groundWalkY, targetWalk, delta,
                abutCells, abutTops);
            diffs.add(new CellDiff(c, kind, groundBlockY, targetWalk, delta));
            switch (kind) {
                case NONE -> none++;
                case FILL -> {
                    fillCols++;
                    fillBlocks += Math.max(0, delta);
                }
                case CUT -> {
                    cutCols++;
                    cutBlocks += Math.max(0, -delta);
                }
                case ABUT_CONFLICT -> conflict++;
                case UNSAFE -> unsafe++;
            }
        }
        if (gMin == Integer.MAX_VALUE) { gMin = 0; gMax = 0; }
        return new EndAnalysis(targetWalkY, slope, steep, gMin, gMax,
            fillCols, cutCols, fillBlocks, cutBlocks, none, conflict, unsafe,
            List.copyOf(diffs), Set.copyOf(cells));
    }

    /**
     * Discrete walk profile: station 0 = deckWalkY, last = targetWalkY, interior monotonic.
     */
    static int[] stationWalkYs(int deckWalkY, int targetWalkY, int length) {
        if (length < 1) return new int[0];
        int[] ys = new int[length];
        if (length == 1) {
            ys[0] = targetWalkY;
            return ys;
        }
        for (int i = 0; i < length; i++) {
            double t = (double) i / (length - 1);
            ys[i] = (int) Math.round(deckWalkY + t * (targetWalkY - deckWalkY));
        }
        ys[0] = deckWalkY;
        ys[length - 1] = targetWalkY;
        // Enforce monotonicity after endpoint clamp.
        if (targetWalkY >= deckWalkY) {
            for (int i = 1; i < length; i++) ys[i] = Math.max(ys[i], ys[i - 1]);
            for (int i = length - 2; i >= 0; i--) ys[i] = Math.min(ys[i], ys[i + 1]);
        } else {
            for (int i = 1; i < length; i++) ys[i] = Math.min(ys[i], ys[i - 1]);
            for (int i = length - 2; i >= 0; i--) ys[i] = Math.max(ys[i], ys[i + 1]);
        }
        ys[0] = deckWalkY;
        ys[length - 1] = targetWalkY;
        return ys;
    }

    /** Walk surface Y for a cell given its landward station. */
    static int walkSurfaceY(Cell c, Set<Cell> endCells, Design d, boolean startSide,
                            int deckWalkY, int targetWalkY, int length) {
        int[] stations = stationWalkYs(deckWalkY, targetWalkY, length);
        int idx = stationIndex(c, endCells, d, startSide, length);
        return stations[idx];
    }

    private static int stationIndex(Cell c, Set<Cell> endCells, Design d, boolean startSide, int length) {
        Alignment a = d.alignment();
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        boolean atNorm = startSide ? !swap : swap;
        double x0 = swap ? a.x2() : a.x1(), z0 = swap ? a.z2() : a.z1();
        double x1 = swap ? a.x1() : a.x2(), z1 = swap ? a.z1() : a.z2();
        double dx = x1 - x0, dz = z1 - z0;
        double len = Math.hypot(dx, dz);
        double ox = atNorm ? -dx / len : dx / len;
        double oz = atNorm ? -dz / len : dz / len;
        SlabPlanner.Point[] deck = SlabPlanner.outline(d);
        double mx, mz;
        if (atNorm) {
            mx = (deck[0].x() + deck[3].x()) / 2;
            mz = (deck[0].z() + deck[3].z()) / 2;
        } else {
            mx = (deck[1].x() + deck[2].x()) / 2;
            mz = (deck[1].z() + deck[2].z()) / 2;
        }
        double proj = (c.x() + 0.5 - mx) * ox + (c.z() + 0.5 - mz) * oz;
        int idx = (int) Math.floor(proj);
        if (idx < 0) idx = 0;
        if (idx >= length) idx = length - 1;
        return idx;
    }

    private static CellClass classifyJoin(Cell c, int groundBlockY, int groundWalkY, int targetWalk,
                                          int delta, Set<Cell> abutCells, Map<Cell, Integer> abutTops) {
        if (!abutCells.contains(c)) {
            if (delta == 0) return CellClass.NONE;
            return delta > 0 ? CellClass.FILL : CellClass.CUT;
        }
        Integer top = abutTops.get(c);
        if (top == null) {
            // Occupancy known but no top — treat as unresolved conflict.
            return CellClass.ABUT_CONFLICT;
        }
        // Abutment body occupies (ground, top); approach surface block at targetWalk-1.
        int approachSurfaceBlock = targetWalk - 1;
        // Legal: approach surface at or above abutment top (sit on abut / step).
        if (approachSurfaceBlock >= top) {
            if (delta == 0) return CellClass.NONE;
            return delta > 0 ? CellClass.FILL : CellClass.CUT;
        }
        // Cut that would remove abutment body cells (from groundWalk up through abut top).
        if (delta < 0 && approachSurfaceBlock < top) {
            return CellClass.ABUT_CONFLICT;
        }
        // Same XZ, approach below abut top but not cutting — still overlap risk.
        if (approachSurfaceBlock < top && approachSurfaceBlock > groundBlockY) {
            return CellClass.ABUT_CONFLICT;
        }
        if (delta == 0) return CellClass.NONE;
        return delta > 0 ? CellClass.FILL : CellClass.CUT;
    }

    private static int resolveTargetWalkY(Design d, ApproachSpec spec, Set<Cell> endCells,
                                          Map<Cell, Ground> ground, boolean startSide) {
        if (spec.targetMode() == ApproachTargetMode.MANUAL)
            return (int) Math.round(spec.targetElevation());
        Set<Cell> outer = outerBand(endCells, d, spec.length(), startSide);
        if (outer.isEmpty()) outer = endCells;
        var ys = new ArrayList<Integer>();
        for (Cell c : outer) {
            Ground g = ground.get(c);
            if (g != null) ys.add(g.y() + 1); // groundWalkY
        }
        if (ys.isEmpty()) throw new IllegalArgumentException("no_ground");
        Collections.sort(ys);
        return ys.get(ys.size() / 2);
    }

    private static Set<Cell> outerBand(Set<Cell> side, Design d, int length, boolean startSide) {
        if (side.isEmpty()) return Set.of();
        Alignment a = d.alignment();
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        boolean atNorm = startSide ? !swap : swap;
        double x0 = swap ? a.x2() : a.x1(), z0 = swap ? a.z2() : a.z1();
        double x1 = swap ? a.x1() : a.x2(), z1 = swap ? a.z1() : a.z2();
        double dx = x1 - x0, dz = z1 - z0;
        double len = Math.hypot(dx, dz);
        double ox = atNorm ? -dx / len : dx / len;
        double oz = atNorm ? -dz / len : dz / len;
        SlabPlanner.Point[] deck = SlabPlanner.outline(d);
        double mx, mz;
        if (atNorm) {
            mx = (deck[0].x() + deck[3].x()) / 2;
            mz = (deck[0].z() + deck[3].z()) / 2;
        } else {
            mx = (deck[1].x() + deck[2].x()) / 2;
            mz = (deck[1].z() + deck[2].z()) / 2;
        }
        double threshold = length - 1.0;
        var outer = new LinkedHashSet<Cell>();
        for (Cell c : side) {
            double proj = (c.x() + 0.5 - mx) * ox + (c.z() + 0.5 - mz) * oz;
            if (proj >= threshold) outer.add(c);
        }
        return outer;
    }

    private static void validateManualTarget(ApproachSpec spec, WorldBounds bounds) {
        if (spec.targetMode() != ApproachTargetMode.MANUAL) return;
        Double t = spec.targetElevation();
        if (t == null || !Double.isFinite(t)) throw new IllegalArgumentException("approach_target");
        if (t != Math.rint(t)) throw new IllegalArgumentException("approach_target");
        long y = Math.round(t);
        if (y < bounds.bottomY() || y >= bounds.topExclusive())
            throw new IllegalArgumentException("approach_target");
        if (y > Integer.MAX_VALUE || y < Integer.MIN_VALUE)
            throw new IllegalArgumentException("approach_target");
    }

    private static Set<Cell> union(Set<Cell> a, Set<Cell> b) {
        var u = new LinkedHashSet<>(a);
        u.addAll(b);
        return u;
    }

    static Stamp stamp(Design d, String worldKey, String digest) {
        return new Stamp(d.id(), d.revision(), d.alignment(), d.section().approach(),
            worldKey == null ? "" : worldKey, digest == null ? "" : digest);
    }

    static boolean matches(Result cached, Design d, String worldKey) {
        if (cached == null || cached.stamp() == null) return false;
        Stamp s = cached.stamp();
        return Objects.equals(s.bridgeId(), d.id())
            && s.revision() == d.revision()
            && Objects.equals(s.alignment(), d.alignment())
            && Objects.equals(s.approach(), d.section().approach())
            && Objects.equals(s.worldKey(), worldKey == null ? "" : worldKey);
    }

    private static Result empty(Design d, String worldKey, String issue) {
        return new Result(stamp(d, worldKey, ""), BridgeApproach.Footprint.empty(),
            EndAnalysis.empty(), EndAnalysis.empty(),
            0, 0, 0, 0, 0, 0, 0, List.of(), Map.of(), issue);
    }

    private static Result fail(Design d, String worldKey, BridgeApproach.Footprint foot, String issue) {
        return new Result(stamp(d, worldKey, ""), foot, EndAnalysis.empty(), EndAnalysis.empty(),
            0, 0, 0, 0, 0, 0, 0, List.of(), Map.of(), issue);
    }
}
