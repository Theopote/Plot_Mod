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
 * Read-only approach terrain analysis (admission gate). Walk contract:
 * groundWalkY = groundBlockY + 1; delta = targetWalkY - groundWalkY.
 * Net fill deducts planned abutment occupancy. Never writes the world.
 */
final class BridgeApproachAnalysis {
    static final int MAX_DEPTH = BridgeSupports.MAX_DEPTH;
    static final double STEEP_SLOPE = 0.5;
    /** Traffic headroom above walk Y (blocks). Fixed at 2 for player passage. */
    static final int CLEARANCE = 2;

    private BridgeApproachAnalysis() {}

    enum CellClass {
        NONE, FILL, CUT, ABUT_CONFLICT, UNSAFE, OWNED_BY_DECK, OWNED_BY_ABUT
    }

    /**
     * @param terrainFill max(0, W-(G+1)) raw terrain fill count
     * @param structureOccupied abut blocks already in fill span
     * @param netFill max(0, terrainFill - structureOccupied)
     */
    record CellDiff(Cell cell, CellClass kind, int groundBlockY, int targetWalkY, int delta,
                    int terrainFill, int structureOccupied, int netFill) {
        CellDiff(Cell cell, CellClass kind, int groundBlockY, int targetWalkY, int delta) {
            this(cell, kind, groundBlockY, targetWalkY, delta, Math.max(0, delta), 0, Math.max(0, delta));
        }

        /** False when groundBlockY is the missing-height sentinel. */
        boolean hasGround() {
            return groundBlockY != Integer.MIN_VALUE;
        }
    }

    record EndAnalysis(int targetWalkY, double slope, boolean steep,
                       int groundMin, int groundMax,
                       int fillColumns, int cutColumns,
                       int terrainFillBlocks, int structureOccupied, int netFillBlocks, int netCutBlocks,
                       int noneColumns, int abutConflict, int unsafe, int ownedByDeck,
                       List<CellDiff> diffs, Set<Cell> cells) {
        /** Primary UI metric: net new approach blocks. */
        boolean hasGround() { return diffs.stream().anyMatch(CellDiff::hasGround); }

        int fillBlocks() { return netFillBlocks; }
        int cutBlocks() { return netCutBlocks; }

        static EndAnalysis empty() {
            return new EndAnalysis(0, 0, false, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, List.of(), Set.of());
        }
    }

    record Stamp(UUID bridgeId, long revision, Alignment alignment, ApproachSpec approach, double startY, BridgeProfile profile,
                 String worldKey, String digest) {}

    record Result(Stamp stamp, BridgeApproach.Footprint footprint,
                  EndAnalysis start, EndAnalysis end,
                  int fillColumns, int cutColumns,
                  int terrainFillBlocks, int structureOccupied, int netFillBlocks, int netCutBlocks,
                  int noneColumns, int abutConflict, int unsafe,
                  List<CellDiff> diffs, Map<Cell, Ground> ground,
                  BridgeApproachExcavation.Summary excavation,
                  String issue, Cell problemCell) {
        boolean ok() { return issue == null; }

        /** UI primary: net fill. */
        int fillBlocks() { return netFillBlocks; }
        int cutBlocks() { return netCutBlocks; }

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

    record WorldBounds(int bottomY, int height) {
        static final WorldBounds DEFAULT = new WorldBounds(-64, 384);
        int topExclusive() { return bottomY + height; }
    }

    /** Pure column accounting used by tests and analyzeEnd. */
    static int terrainFill(int groundBlockY, int targetWalkY) {
        return Math.max(0, targetWalkY - (groundBlockY + 1));
    }

    static int abutOccupiedInFill(int groundBlockY, int abutTopExclusive, int targetWalkY) {
        // Abut body open interval (G, T): blocks G+1 .. T-1
        int lo = groundBlockY + 1;
        int hi = Math.min(targetWalkY, abutTopExclusive);
        return Math.max(0, hi - lo);
    }

    static int netFill(int groundBlockY, Integer abutTopExclusive, int targetWalkY) {
        int terrain = terrainFill(groundBlockY, targetWalkY);
        if (abutTopExclusive == null) return terrain;
        return Math.max(0, terrain - abutOccupiedInFill(groundBlockY, abutTopExclusive, targetWalkY));
    }

    static Result analyze(Design d, Land site, String worldKey, Footprint abutFoot) {
        return analyze(d, site, worldKey, abutFoot, WorldBounds.DEFAULT, Set.of());
    }

    static Result analyze(Design d, Land site, String worldKey, Footprint abutFoot, WorldBounds bounds) {
        return analyze(d, site, worldKey, abutFoot, bounds, Set.of());
    }

    /**
     * @param deckCells XZ columns owned by deck/girder formal geometry (shared-end priority).
     */
    static Result analyze(Design d, Land site, String worldKey, Footprint abutFoot,
                          WorldBounds bounds, Set<Cell> deckCells) {
        Objects.requireNonNull(site, "site");
        if (worldKey == null || worldKey.isBlank() || worldKey.startsWith("proj|") || worldKey.equals("invalid"))
            return empty(d, worldKey == null ? "" : worldKey, "world");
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
            return fail(d, worldKey, foot, e.getMessage(), null);
        }

        int deckWalkY = (int) Math.floor(d.elevation());
        var budget = new ProbeBudget();
        var ground = new LinkedHashMap<Cell, Ground>();
        StringBuilder evidence = new StringBuilder("approach-1.3a31g|");
        Set<Cell> deck = deckCells == null ? Set.of() : deckCells;

        EndAnalysis startEnd;
        EndAnalysis endEnd;
        var excavCols = new ArrayList<BridgeApproachExcavation.ColumnEvidence>();
        try {
            startEnd = analyzeEnd(d, site, foot.start(), true, deckWalkY, spec, abutFoot, deck,
                ground, budget, evidence, bounds, excavCols);
            endEnd = analyzeEnd(d, site, foot.end(), false, d.endWalkY(), spec, abutFoot, deck,
                ground, budget, evidence, bounds, excavCols);
        } catch (Problem p) {
            return fail(d, worldKey, foot, p.getMessage(), p.cell);
        } catch (IllegalArgumentException e) {
            return fail(d, worldKey, foot, e.getMessage(), null);
        }

        var diffs = new ArrayList<CellDiff>();
        diffs.addAll(startEnd.diffs());
        diffs.addAll(endEnd.diffs());
        int fillCols = startEnd.fillColumns() + endEnd.fillColumns();
        int cutCols = startEnd.cutColumns() + endEnd.cutColumns();
        int terrainFill = startEnd.terrainFillBlocks() + endEnd.terrainFillBlocks();
        int occupied = startEnd.structureOccupied() + endEnd.structureOccupied();
        int netFill = startEnd.netFillBlocks() + endEnd.netFillBlocks();
        int netCut = startEnd.netCutBlocks() + endEnd.netCutBlocks();
        int none = startEnd.noneColumns() + endEnd.noneColumns();
        int conflict = startEnd.abutConflict() + endEnd.abutConflict();
        int unsafe = startEnd.unsafe() + endEnd.unsafe();
        var excav = BridgeApproachExcavation.summarize(excavCols);

        String digest = UUID.nameUUIDFromBytes(evidence.append('|')
            .append(startEnd.targetWalkY()).append('/')
            .append(endEnd.targetWalkY()).append('|')
            .append(netFill).append('/').append(netCut).append('|')
            .append(spec.allowsExcavationAnalysis()).append('|')
            .append(BridgeApproachExcavation.digestFragment(excav)).toString()
            .getBytes(StandardCharsets.UTF_8)).toString();
        var missing = !startEnd.cells().isEmpty() && !startEnd.hasGround() ? startEnd
            : !endEnd.cells().isEmpty() && !endEnd.hasGround() ? endEnd : null;
        Cell problem = missing == null ? null : missing.diffs().getFirst().cell();
        String issue = problem == null ? null : excavCols.stream().filter(col -> col.cell().equals(problem))
            .map(BridgeApproachExcavation.ColumnEvidence::reason).filter(Objects::nonNull)
            .findFirst().orElse("no_ground");
        return new Result(stamp(d, worldKey, digest), foot, startEnd, endEnd,
            fillCols, cutCols, terrainFill, occupied, netFill, netCut, none, conflict, unsafe,
            List.copyOf(diffs), Map.copyOf(ground), excav, issue, problem);
    }

    private static EndAnalysis analyzeEnd(Design d, Land site, Set<Cell> cells, boolean startSide,
                                          int deckWalkY, ApproachSpec spec, Footprint abutFoot,
                                          Set<Cell> deckCells, Map<Cell, Ground> ground,
                                          ProbeBudget budget, StringBuilder evidence, WorldBounds bounds,
                                          List<BridgeApproachExcavation.ColumnEvidence> excavOut) {
        if (cells.isEmpty()) return EndAnalysis.empty();

        // Defer local-refuse ColumnEvidence until stationWalkYs is known (A3).
        record LocalFail(Cell cell, int topY, String reason) {}
        var localFails = new LinkedHashMap<Cell, LocalFail>();

        for (Cell c : cells) {
            if (ground.containsKey(c)) continue;
            budget.column(c);
            int topY;
            try {
                topY = site.columnTopY(c, Integer.MIN_VALUE);
            } catch (Problem p) {
                throw p;
            }
            if (topY == Integer.MIN_VALUE)
                throw new Problem("chunk", c);
            if (topY < bounds.bottomY() || topY >= bounds.topExclusive())
                throw new Problem("bounds", c);
            int bottom = Math.max(bounds.bottomY(), topY - MAX_DEPTH);
            try {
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
            } catch (Problem p) {
                // Local refuse: material/water/protected on one column must not abort whole analyze
                // when excavation analysis is on. Chunk / budget / bounds stay global.
                String code = p.getMessage();
                boolean local = spec.allowsExcavationAnalysis() && excavOut != null
                    && ("pier_water".equals(code) || "pier_blocked".equals(code)
                        || "no_ground".equals(code));
                if (!local) throw p;
                String reason = "pier_blocked".equals(code) ? "excavation_protected"
                    : "pier_water".equals(code) ? "excavation_fluid" : code;
                localFails.put(c, new LocalFail(c, topY, reason));
            }
        }

        // AUTO: outer-band critical samples must not silently ignore local failures.
        if (spec.targetMode() == ApproachTargetMode.AUTO_TERRAIN && !localFails.isEmpty()) {
            Set<Cell> outer = outerBand(cells, d, spec.length(), startSide);
            if (outer.isEmpty()) outer = cells;
            for (Cell c : outer) {
                if (localFails.containsKey(c) || !ground.containsKey(c))
                    throw new Problem("approach_target", c);
            }
        }

        int targetWalkY = resolveTargetWalkY(d, spec, cells, ground, startSide);
        int length = spec.length();
        double run = Math.max(1, length);
        double slope = Math.abs(targetWalkY - deckWalkY) / run;
        boolean steep = slope > STEEP_SLOPE;
        int[] stationWalk = stationWalkYs(deckWalkY, targetWalkY, length);

        // Emit deferred local-refuse evidence with real station walk Y.
        if (excavOut != null) {
            for (LocalFail fail : localFails.values()) {
                int st = stationIndex(fail.cell(), d, startSide, length);
                int walk = stationWalk[Math.min(st, stationWalk.length - 1)];
                excavOut.add(BridgeApproachExcavation.localUnsafe(
                    fail.cell(), fail.topY(), walk, fail.reason()));
            }
        }

        var diffs = new ArrayList<CellDiff>();
        int fillCols = 0, cutCols = 0, terrainFillSum = 0, occupiedSum = 0, netFillSum = 0, netCutSum = 0;
        int none = 0, conflict = 0, unsafe = 0, ownedDeck = 0;
        int gMin = Integer.MAX_VALUE, gMax = Integer.MIN_VALUE;
        Map<Cell, Integer> abutTops = abutFoot == null ? Map.of() : abutFoot.targetTop();
        Set<Cell> abutCells = abutFoot == null ? Set.of() : union(abutFoot.start(), abutFoot.end());

        for (Cell c : cells) {
            Ground g = ground.get(c);
            if (g == null) {
                int st = stationIndex(c, d, startSide, length);
                int walk = stationWalk[Math.min(st, stationWalk.length - 1)];
                diffs.add(new CellDiff(c, CellClass.UNSAFE, Integer.MIN_VALUE, walk, 0, 0, 0, 0));
                unsafe++;
                continue;
            }
            int groundBlockY = g.y();
            gMin = Math.min(gMin, groundBlockY);
            gMax = Math.max(gMax, groundBlockY);
            int station = stationIndex(c, d, startSide, length);
            int targetWalk = stationWalk[station];
            int delta = targetWalk - (groundBlockY + 1);
            int tFill = terrainFill(groundBlockY, targetWalk);

            if (deckCells.contains(c)) {
                diffs.add(new CellDiff(c, CellClass.OWNED_BY_DECK, groundBlockY, targetWalk, delta, tFill, 0, 0));
                ownedDeck++;
                continue;
            }

            Integer abutTop = abutCells.contains(c) ? abutTops.get(c) : null;
            CellClass kind = classifyJoin(groundBlockY, targetWalk, delta, abutTop);
            int occupied = abutTop == null ? 0 : abutOccupiedInFill(groundBlockY, abutTop, targetWalk);
            int netF = kind == CellClass.ABUT_CONFLICT ? 0
                : netFill(groundBlockY, abutTop, targetWalk);
            int netC = kind == CellClass.CUT ? Math.max(0, -delta) : 0;
            if (kind == CellClass.OWNED_BY_ABUT) {
                occupied = tFill;
                netF = 0;
            }

            diffs.add(new CellDiff(c, kind, groundBlockY, targetWalk, delta, tFill, occupied, netF));
            terrainFillSum += tFill;
            occupiedSum += occupied;
            switch (kind) {
                case NONE -> none++;
                case FILL -> {
                    fillCols++;
                    netFillSum += netF;
                }
                case CUT -> {
                    cutCols++;
                    netCutSum += netC;
                    if (spec.allowsExcavationAnalysis() && excavOut != null)
                        excavOut.add(BridgeApproachExcavation.assessCut(
                            c, groundBlockY, targetWalk, site, budget));
                }
                case ABUT_CONFLICT -> {
                    conflict++;
                    if (spec.allowsExcavationAnalysis() && excavOut != null)
                        excavOut.add(BridgeApproachExcavation.structureConflict(
                            c, groundBlockY, targetWalk, "abut_conflict"));
                }
                case UNSAFE -> unsafe++;
                case OWNED_BY_ABUT -> { /* counted via occupied */ }
                case OWNED_BY_DECK -> ownedDeck++;
            }
        }
        if (gMin == Integer.MAX_VALUE) { gMin = 0; gMax = 0; }
        return new EndAnalysis(targetWalkY, slope, steep, gMin, gMax,
            fillCols, cutCols, terrainFillSum, occupiedSum, netFillSum, netCutSum,
            none, conflict, unsafe, ownedDeck, List.copyOf(diffs), Set.copyOf(cells));
    }

    /**
     * Space occupancy join.
     * T &lt; W: legal sit-on / fill above abut exclusive top.
     * T == W: abut crown is the walk surface → OWNED_BY_ABUT (net 0).
     * T &gt; W: abut body in traffic slab [W, W+CLEARANCE) → ABUT_CONFLICT.
     */
    static CellClass classifyJoin(int groundBlockY, int targetWalkY, int delta, Integer abutTopExclusive) {
        if (abutTopExclusive == null) {
            if (delta == 0) return CellClass.NONE;
            return delta > 0 ? CellClass.FILL : CellClass.CUT;
        }
        int T = abutTopExclusive;
        int approachSurface = targetWalkY - 1;
        // Flush crown: walk at exclusive abut top — structure provides the surface
        if (targetWalkY == T) {
            if (delta < 0) return CellClass.ABUT_CONFLICT;
            return CellClass.OWNED_BY_ABUT;
        }
        // Traffic / headroom: [W, W+CLEARANCE)
        int trafficLo = targetWalkY;
        int trafficHi = targetWalkY + CLEARANCE;
        // Abut body (G, T) intersects traffic when T > W and structure rises into the slab
        boolean blocksTraffic = T > trafficLo && (groundBlockY + 1) < trafficHi;
        if (blocksTraffic && approachSurface < T)
            return CellClass.ABUT_CONFLICT;
        if (approachSurface >= T) {
            // Cut before net==0 NONE — abut below surface does not hide required excavation.
            if (delta < 0) return CellClass.CUT;
            int net = netFill(groundBlockY, T, targetWalkY);
            if (net == 0) return CellClass.NONE;
            return CellClass.FILL;
        }
        // Surface below T but walk not flush — fill would pass through abut body
        return CellClass.ABUT_CONFLICT;
    }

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

    static int walkSurfaceY(Cell c, Design d, boolean startSide,
                            int deckWalkY, int targetWalkY, int length) {
        int[] stations = stationWalkYs(deckWalkY, targetWalkY, length);
        return stations[stationIndex(c, d, startSide, length)];
    }

    static int stationIndex(Cell c, Design d, boolean startSide, int length) {
        Alignment a = d.alignment();
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        boolean atNorm = startSide ? !swap : swap;
        if (a.shape() != null) {
            double p = SlabPlanner.endpoint(d, atNorm).project(c.x(), c.z());
            return Math.clamp((int) Math.floor(p), 0, length - 1);
        }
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

    /** Deck/girder XZ footprint for shared-end ownership. */
    static Set<Cell> deckColumns(Design d) {
        try {
            return BridgePlanner.deckCells(BridgePlanner.prepare(d));
        } catch (RuntimeException e) {
            return Set.of();
        }
    }

    /** Shared AUTO outer-band median (walk Y). Used by analysis and formal planner. */
    static int resolveTargetWalkY(Design d, ApproachSpec spec, Set<Cell> endCells,
                                  Map<Cell, Ground> ground, boolean startSide) {
        if (spec.targetMode() == ApproachTargetMode.MANUAL)
            return (int) Math.round(spec.targetElevation());
        Set<Cell> outer = outerBand(endCells, d, spec.length(), startSide);
        if (outer.isEmpty()) outer = endCells;
        var ys = new ArrayList<Integer>();
        for (Cell c : outer) {
            Ground g = ground.get(c);
            if (g != null) ys.add(g.y() + 1);
        }
        if (ys.isEmpty()) throw new IllegalArgumentException("no_ground");
        Collections.sort(ys);
        return ys.get(ys.size() / 2);
    }

    /** Landwardmost station band used for AUTO target median. */
    static Set<Cell> outerBand(Set<Cell> side, Design d, int length, boolean startSide) {
        if (side.isEmpty()) return Set.of();
        Alignment a = d.alignment();
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        boolean atNorm = startSide ? !swap : swap;
        if (a.shape() != null) {
            var e = SlabPlanner.endpoint(d, atNorm);
            var cells = new LinkedHashSet<Cell>();
            for (var cell : side) if (e.project(cell.x(), cell.z()) >= length - 1.0) cells.add(cell);
            return cells;
        }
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
        long walk = Math.round(t);
        // Walk Y and surface block Y = walk-1 must both fit; clearance slab [W, W+CLEARANCE) too
        if (walk < bounds.bottomY() + 1 || walk + CLEARANCE > bounds.topExclusive())
            throw new IllegalArgumentException("approach_target");
        long surface = walk - 1;
        if (surface < bounds.bottomY() || surface >= bounds.topExclusive())
            throw new IllegalArgumentException("approach_target");
    }

    private static Set<Cell> union(Set<Cell> a, Set<Cell> b) {
        var u = new LinkedHashSet<>(a);
        u.addAll(b);
        return u;
    }

    static Stamp stamp(Design d, String worldKey, String digest) {
        return new Stamp(d.id(), d.revision(), d.alignment(), d.section().approach(), d.elevation(), d.profile(),
            worldKey == null ? "" : worldKey, digest == null ? "" : digest);
    }

    static boolean matches(Result cached, Design d, String worldKey) {
        if (cached == null || cached.stamp() == null) return false;
        Stamp s = cached.stamp();
        return Objects.equals(s.bridgeId(), d.id())
            && s.revision() == d.revision()
            && Objects.equals(s.alignment(), d.alignment())
            && Objects.equals(s.approach(), d.section().approach())
            && s.startY() == d.elevation() && Objects.equals(s.profile(), d.profile())
            && Objects.equals(s.worldKey(), worldKey == null ? "" : worldKey);
    }

    /**
     * Screen Y for elevation panel: higher world Y → smaller screen Y (toward bodyTop).
     * {@code refWalk} is mapped to {@code bodyTop}; each +1 world Y moves up by {@code yScale}.
     */
    static float screenY(int worldWalkY, int refWalkY, float bodyTop, float yScale) {
        return bodyTop - (worldWalkY - refWalkY) * yScale;
    }

    /** Hard-fail Result without terrain sampling (prepare / identity refuse). */
    static Result emptyIssue(Design d, String worldKey, String issue) {
        return empty(d, worldKey, issue);
    }

    private static Result empty(Design d, String worldKey, String issue) {
        return new Result(stamp(d, worldKey, ""), BridgeApproach.Footprint.empty(),
            EndAnalysis.empty(), EndAnalysis.empty(),
            0, 0, 0, 0, 0, 0, 0, 0, 0, List.of(), Map.of(),
            BridgeApproachExcavation.Summary.none(), issue, null);
    }

    private static Result fail(Design d, String worldKey, BridgeApproach.Footprint foot,
                               String issue, Cell cell) {
        return new Result(stamp(d, worldKey, ""), foot, EndAnalysis.empty(), EndAnalysis.empty(),
            0, 0, 0, 0, 0, 0, 0, 0, 0, List.of(), Map.of(),
            BridgeApproachExcavation.Summary.none(), issue, cell);
    }
}
