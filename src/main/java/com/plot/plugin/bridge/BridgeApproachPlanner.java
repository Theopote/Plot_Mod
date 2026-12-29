package com.plot.plugin.bridge;

import com.plot.core.terrain.EngineeringTerrainService;
import com.plot.plugin.bridge.BridgeApproachAnalysis.CellClass;
import com.plot.plugin.bridge.BridgeApproachAnalysis.WorldBounds;
import com.plot.plugin.bridge.BridgePlacementPlan.Write;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.BridgeSupports.Ground;
import com.plot.plugin.bridge.BridgeSupports.Kind;
import com.plot.plugin.bridge.BridgeSupports.Land;
import com.plot.plugin.bridge.BridgeSupports.Looking;
import com.plot.plugin.bridge.BridgeSupports.Problem;
import com.plot.plugin.bridge.BridgeSupports.Sample;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Formal approach pave + limited fill (Phase 1.3A.3.2A) and formal AIR cuts (3.2B.2 preview).
 * Appends into the shared {@link BridgePlacementPlan} write list.
 * Construct of cutKeys remains frozen at BridgeRuntime.build.
 */
final class BridgeApproachPlanner {
    static final int MAX_DEPTH = BridgeSupports.MAX_DEPTH;
    static final int MAX_WRITES = SlabPlanner.MAX_WRITES;
    static final String AIR = "minecraft:air";

    private BridgeApproachPlanner() {}

    /**
     * Evidence for PlanKey / waves / Snapshot verify. Fill layers grow from ground;
     * surface is upper-wave. Pave baselines are pre-construction surface BlockStates.
     * {@code cutKeys}/{@code cutBaselines} identify formal excavation AIR (never infer from air alone).
     * {@code cutColumns} retains structured SAFE column evidence (S/F/neighbors) for lifecycle verify.
     * {@code abutSupport} maps reused abutment XYZ → expected material (plan-time occupancy).
     */
    record Terrain(Map<Cell, Ground> ground, Map<Cell, Integer> surfaceBlockY,
                   Map<Cell, Integer> walkY, Map<String, String> paveBaselines,
                   Set<String> fillKeys, Set<String> surfaceKeys, Set<String> reusedKeys,
                   Set<String> cutKeys, Map<String, String> cutBaselines,
                   List<BridgeApproachExcavation.ColumnEvidence> cutColumns,
                   Map<String, String> abutSupport, Map<String, String> neighborTargets,
                   String fillMaterial, String surfaceMaterial,
                   int fillBlocks, int paveBlocks, int reusedBlocks, int cutBlocks, String digest) {
        Terrain {
            ground = Map.copyOf(ground);
            surfaceBlockY = Map.copyOf(surfaceBlockY);
            walkY = Map.copyOf(walkY);
            paveBaselines = Map.copyOf(paveBaselines);
            fillKeys = Set.copyOf(fillKeys);
            surfaceKeys = Set.copyOf(surfaceKeys);
            reusedKeys = Set.copyOf(reusedKeys);
            cutKeys = Set.copyOf(cutKeys);
            cutBaselines = Map.copyOf(cutBaselines);
            abutSupport = Map.copyOf(abutSupport);
            neighborTargets = Map.copyOf(neighborTargets);
            cutColumns = cutColumns == null ? List.of() : List.copyOf(cutColumns);
        }

        static Terrain none() {
            return new Terrain(Map.of(), Map.of(), Map.of(), Map.of(), Set.of(), Set.of(), Set.of(),
                Set.of(), Map.of(), List.of(), Map.of(), Map.of(), "", "", 0, 0, 0, 0, "");
        }

        boolean isEmpty() {
            return fillKeys.isEmpty() && surfaceKeys.isEmpty() && paveBaselines.isEmpty()
                && cutKeys.isEmpty() && cutBaselines.isEmpty() && cutColumns.isEmpty()
                && reusedKeys.isEmpty() && abutSupport.isEmpty() && digest.isEmpty();
        }

        boolean isCutColumn(Cell c) {
            for (var col : cutColumns) if (col.cell().equals(c)) return true;
            return false;
        }

        BridgeApproachExcavation.ColumnEvidence cutColumn(Cell c) {
            for (var col : cutColumns) if (col.cell().equals(c)) return col;
            return null;
        }

        /** Flush pave replaced original ground at this column's surface Y. */
        boolean isFlushPaveColumn(Cell c) {
            Ground g = ground.get(c);
            Integer sy = surfaceBlockY.get(c);
            if (g == null || sy == null || sy != g.y()) return false;
            String sk = key(c.x(), sy, c.z());
            return paveBaselines.containsKey(sk) || surfaceKeys.contains(sk);
        }

        boolean isFill(Write w) {
            return fillKeys.contains(key(w.x(), w.y(), w.z()));
        }

        boolean isFill(int x, int y, int z) {
            return fillKeys.contains(key(x, y, z));
        }

        boolean isSurface(Write w) {
            return surfaceKeys.contains(key(w.x(), w.y(), w.z()));
        }

        boolean isSurface(int x, int y, int z) {
            return surfaceKeys.contains(key(x, y, z));
        }

        boolean isCut(Write w) {
            return cutKeys.contains(key(w.x(), w.y(), w.z()));
        }

        boolean isCut(int x, int y, int z) {
            return cutKeys.contains(key(x, y, z));
        }

        boolean isApproach(int x, int y, int z) {
            return isFill(x, y, z) || isSurface(x, y, z) || isCut(x, y, z);
        }

        /** Layer above ground for fill dependency waves; -1 if not approach fill. */
        int fillLayer(Write w) {
            if (!isFill(w)) return -1;
            Ground g = ground.get(new Cell(w.x(), w.z()));
            return g == null ? -1 : w.y() - g.y();
        }

        static String key(int x, int y, int z) {
            return x + "," + y + "," + z;
        }
    }

    record EndStats(int pave, int reused, int fillAdded) {
        static EndStats empty() { return new EndStats(0, 0, 0); }
    }

    /** Structural XYZ already emitted — presence only; never reverse-map Role from material. */
    static Map<String, Role> occupancyFromWrites(List<Write> writes) {
        var index = new HashMap<String, Role>();
        for (Write w : writes)
            index.putIfAbsent(Terrain.key(w.x(), w.y(), w.z()), Role.DECK_BODY);
        return index;
    }

    static Terrain append(Design d, BridgePlanner.Layout layout, Land site, Map<Role, String> palette,
                          List<Write> writes, Set<Cell> occupied, ProbeBudget budget) {
        Objects.requireNonNull(budget, "budget");
        if (!BridgeApproach.active(d)) return Terrain.none();
        ApproachSpec spec = d.section().approach();
        WorldBounds bounds;
        try {
            bounds = site instanceof BridgeSite bs ? bs.worldBounds()
                : WorldBounds.DEFAULT;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("world");
        }
        BridgeApproach.Footprint foot = BridgeApproach.prepare(d);
        if (foot.start().isEmpty() && foot.end().isEmpty()) return Terrain.none();

        String surfaceMat = palette.get(Role.APPROACH_SURFACE);
        String fillMat = palette.get(Role.APPROACH_FILL);
        if (surfaceMat == null || surfaceMat.isBlank() || fillMat == null || fillMat.isBlank())
            throw new IllegalArgumentException("material");

        var occupancy = occupancyFromWrites(writes);
        var writeStates = new HashMap<String, String>();
        for (Write w : writes)
            writeStates.putIfAbsent(Terrain.key(w.x(), w.y(), w.z()), w.state());
        BridgeAbutments.Footprint abutFoot = layout.abutments();
        Set<Cell> deckCells = BridgePlanner.deckCells(layout);
        Map<Cell, Integer> abutTops = abutFoot == null ? Map.of() : abutFoot.targetTop();
        Set<Cell> abutCells = abutFoot == null ? Set.of()
            : union(abutFoot.start(), abutFoot.end());

        int deckWalkY = (int) Math.floor(d.elevation());
        var ground = new LinkedHashMap<Cell, Ground>();
        var surfaceYs = new LinkedHashMap<Cell, Integer>();
        var walkYs = new LinkedHashMap<Cell, Integer>();
        var paveBaselines = new LinkedHashMap<String, String>();
        var fillKeys = new LinkedHashSet<String>();
        var surfaceKeys = new LinkedHashSet<String>();
        var reusedKeys = new LinkedHashSet<String>();
        var cutKeys = new LinkedHashSet<String>();
        var cutBaselines = new LinkedHashMap<String, String>();
        var cutColumns = new ArrayList<BridgeApproachExcavation.ColumnEvidence>();
        var abutSupport = new LinkedHashMap<String, String>();
        StringBuilder evidence = new StringBuilder("approach-1.3a32b3a|");
        evidence.append(spec.shouldPave()).append('/').append(spec.allowsExcavationAnalysis()).append('|');

        EndStats start = planEnd(d, site, foot.start(), true, deckWalkY, spec, abutTops, abutCells,
            deckCells, occupancy, writeStates, ground, surfaceYs, walkYs, paveBaselines, fillKeys,
            surfaceKeys, reusedKeys, cutKeys, cutBaselines, cutColumns, abutSupport, writes, budget, bounds,
            surfaceMat, fillMat, evidence);
        EndStats end = planEnd(d, site, foot.end(), false, d.endWalkY(), spec, abutTops, abutCells,
            deckCells, occupancy, writeStates, ground, surfaceYs, walkYs, paveBaselines, fillKeys,
            surfaceKeys, reusedKeys, cutKeys, cutBaselines, cutColumns, abutSupport, writes, budget, bounds,
            surfaceMat, fillMat, evidence);

        if (d.profile() != null) {
            var connected = new HashMap<>(surfaceYs);
            for (var sweep : layout.sweeps()) if (sweep.role() == Role.DECK_SURFACE)
                for (var row : sweep.rows()) for (int x = row.start(); x < row.end(); x++) {
                    var c = new Cell(x, row.z());
                    int y = sweep.top() - 1;
                    Integer shared = connected.put(c, y);
                    if (shared != null && shared != y) throw new Problem("approach_step", c);
                }
            assertAdjacentSurfaceSteps(connected);
        } else assertAdjacentSurfaceSteps(surfaceYs);
        assertCutPlanConsistency(writes, cutKeys, true, cutBaselines, cutColumns);

        int paveBlocks = start.pave() + end.pave();
        int reused = reusedKeys.size(); // unique XYZ is authoritative
        int fillBlocks = fillKeys.size();
        int cutBlocks = cutKeys.size();

        var neighborTargets = neighborTargets(cutColumns, writes);
        if (!cutColumns.isEmpty()) {
            neighborTargets.forEach((k, state) -> evidence.append("target#").append(k).append('=').append(state).append(';'));
            evidence.append("|cut-v3|").append(surfaceMat).append('|').append(fillMat).append('|');
            cutColumns.stream().sorted(Comparator
                .comparingInt((BridgeApproachExcavation.ColumnEvidence col) -> col.cell().x())
                .thenComparingInt(col -> col.cell().z())).forEach(col -> {
                    evidence.append(col.cell()).append('/').append(col.groundY()).append('/')
                        .append(col.walkY()).append('/').append(col.surfaceY()).append('/')
                        .append(col.foundationY()).append('|');
                    col.neighborBaselines().stream()
                        .sorted(Comparator.comparing(BridgeApproachExcavation.ClearVoxel::key))
                        .forEach(n -> evidence.append(n.key()).append('=').append(n.state()).append(';'));
                });
        }
        String hash = UUID.nameUUIDFromBytes(evidence.append('|').append(fillBlocks).append('/')
            .append(paveBlocks).append('/').append(reused).append('/')
            .append(cutBlocks).append('/')
            .append(cutColumns.size()).append('/')
            .append(abutSupport.size()).toString()
            .getBytes(StandardCharsets.UTF_8)).toString();
        return new Terrain(Map.copyOf(ground), Map.copyOf(surfaceYs), Map.copyOf(walkYs),
            Map.copyOf(paveBaselines), Set.copyOf(fillKeys), Set.copyOf(surfaceKeys),
            Set.copyOf(reusedKeys), Set.copyOf(cutKeys), Map.copyOf(cutBaselines),
            List.copyOf(cutColumns), Map.copyOf(abutSupport), neighborTargets, fillMat, surfaceMat,
            fillBlocks, paveBlocks, reused, cutBlocks, hash);
    }

    private static EndStats planEnd(Design d, Land site, Set<Cell> cells, boolean startSide,
                                    int deckWalkY, ApproachSpec spec,
                                    Map<Cell, Integer> abutTops, Set<Cell> abutCells, Set<Cell> deckCells,
                                    Map<String, Role> occupancy, Map<String, String> writeStates,
                                    Map<Cell, Ground> ground,
                                    Map<Cell, Integer> surfaceYs, Map<Cell, Integer> walkYs,
                                    Map<String, String> paveBaselines,
                                    Set<String> fillKeys, Set<String> surfaceKeys, Set<String> reusedKeys,
                                    Set<String> cutKeys, Map<String, String> cutBaselines,
                                    List<BridgeApproachExcavation.ColumnEvidence> cutColumns,
                                    Map<String, String> abutSupport,
                                    List<Write> writes, ProbeBudget budget, WorldBounds bounds,
                                    String surfaceMat, String fillMat, StringBuilder evidence) {
        if (cells.isEmpty()) return EndStats.empty();
        int pave = 0, reused = 0, fillAdded = 0;

        for (Cell c : cells) {
            if (ground.containsKey(c)) continue;
            sampleGround(c, site, budget, bounds, ground, evidence);
        }

        int targetWalkY = BridgeApproachAnalysis.resolveTargetWalkY(d, spec, cells, ground, startSide);
        validateWalkBounds(targetWalkY, bounds);
        int length = spec.length();
        int[] stationWalk = BridgeApproachAnalysis.stationWalkYs(deckWalkY, targetWalkY, length);
        evidence.append("T").append(startSide ? 'S' : 'E').append('=').append(targetWalkY).append('|');

        var ordered = new ArrayList<>(cells);
        ordered.sort(Comparator.comparingInt(c -> BridgeApproachAnalysis.stationIndex(c, d, startSide, length)));

        for (Cell c : ordered) {
            Ground g = ground.get(c);
            if (g == null) throw new Problem("no_ground", c);
            int groundBlockY = g.y();
            int station = BridgeApproachAnalysis.stationIndex(c, d, startSide, length);
            int W = stationWalk[station];
            int surfaceY = W - 1;
            validateWalkBounds(W, bounds);
            int delta = W - (groundBlockY + 1);
            walkYs.put(c, W);
            surfaceYs.put(c, surfaceY);

            Integer abutTop = abutCells.contains(c) ? abutTops.get(c) : null;
            CellClass kind = BridgeApproachAnalysis.classifyJoin(groundBlockY, W, delta, abutTop);

            // Deck ownership before CUT (match analysis). Clearance still required.
            // Do not run clearance before CUT on non-deck columns: overhanging soil in
            // [W,W+CLEARANCE) would false-report clearance instead of approach_cut.
            if (deckCells.contains(c)) {
                assertClearance(site, occupancy, cutKeys, c, W, budget);
                reused += Math.max(0, delta);
                reusedKeys.add(Terrain.key(c.x(), surfaceY, c.z()));
                evidence.append(c).append("@deck;");
                continue;
            }

            // ABUT_CONFLICT before CUT — do not widen CUT via raw delta < 0.
            if (kind == CellClass.ABUT_CONFLICT)
                throw new Problem("abut_conflict", c);
            if (kind == CellClass.UNSAFE)
                throw new Problem("approach", c);

            // Formal excavation (3.2B.2): flag off → approach_cut; flag on → all-SAFE AIR or refuse.
            if (kind == CellClass.CUT) {
                if (!spec.allowsExcavationAnalysis())
                    throw new Problem("approach_cut", c);
                var cut = emitFormalCut(c, groundBlockY, W, site, budget, occupancy, writeStates,
                    cutKeys, cutBaselines, cutColumns, writes, evidence);
                assertClearance(site, occupancy, cutKeys, c, W, budget);
                // Surface S=W−1 after clears — pave or retain; never in cutKeys.
                pave += planSurfaceAfterCut(cut, site, occupancy, writeStates,
                    paveBaselines, surfaceKeys, reusedKeys, writes, surfaceMat, spec, evidence);
                continue;
            }

            // Clearance on every remaining traffic surface (fill / pave / abut crown).
            assertClearance(site, occupancy, cutKeys, c, W, budget);

            if (kind == CellClass.OWNED_BY_ABUT) {
                reused += BridgeApproachAnalysis.terrainFill(groundBlockY, W);
                reusedKeys.add(Terrain.key(c.x(), surfaceY, c.z()));
                evidence.append(c).append("@abut;");
                continue;
            }

            int occupied = abutTop == null ? 0
                : BridgeApproachAnalysis.abutOccupiedInFill(groundBlockY, abutTop, W);
            int net = BridgeApproachAnalysis.netFill(groundBlockY, abutTop, W);

            int fillLo = groundBlockY + 1 + occupied;
            if (abutTop != null && abutTop > fillLo) fillLo = Math.max(fillLo, abutTop);
            if (fillLo > surfaceY) fillLo = surfaceY;

            // Record reused abut body under fillLo — expected material from plan occupancy writes.
            if (abutTop != null) {
                for (int y = groundBlockY + 1; y < fillLo; y++) {
                    String k = Terrain.key(c.x(), y, c.z());
                    if (!occupancy.containsKey(k)) continue;
                    String mat = writeStates.get(k);
                    if (mat != null && !mat.isBlank()) {
                        abutSupport.put(k, mat);
                        reusedKeys.add(k);
                    }
                }
            }

            if (net > 0 && kind == CellClass.FILL) {
                for (int y = fillLo; y < surfaceY; y++) {
                    String k = Terrain.key(c.x(), y, c.z());
                    if (occupancy.containsKey(k)) {
                        reused++;
                        reusedKeys.add(k);
                        String mat = writeStates.get(k);
                        if (mat != null && !mat.isBlank()) abutSupport.putIfAbsent(k, mat);
                        continue;
                    }
                    budget.read(c);
                    Sample s = site.probe(c, y);
                    if (s.kind() == Kind.UNAVAILABLE) throw new Problem("chunk", c);
                    if (s.kind() == Kind.WATER_SOURCE || s.kind() == Kind.FLOWING_WATER)
                        throw new Problem("pier_water", c);
                    if (s.kind() == Kind.PROTECTED) throw new Problem("pier_blocked", c);
                    if (s.kind() != Kind.AIR) throw new Problem("pier_blocked", c);
                    site.checkReachable(c.x(), c.z(), y);
                    site.checkColumn(c.x(), c.z(), y, y + 1);
                    if (writes.size() + 1 > MAX_WRITES) throw new Problem("budget", c);
                    writes.add(new Write(c.x(), y, c.z(), fillMat));
                    occupancy.put(k, Role.APPROACH_FILL);
                    fillKeys.add(k);
                    fillAdded++;
                }
            } else if (abutTop != null) {
                reused += occupied;
            }

            String sk = Terrain.key(c.x(), surfaceY, c.z());
            if (occupancy.containsKey(sk)) {
                reused++;
                reusedKeys.add(sk);
                evidence.append(c).append('@').append(W).append(';');
                continue;
            }
            budget.read(c);
            Sample surfaceSample = site.probe(c, surfaceY);
            if (surfaceSample.kind() == Kind.UNAVAILABLE) throw new Problem("chunk", c);
            if (surfaceSample.kind() == Kind.WATER_SOURCE || surfaceSample.kind() == Kind.FLOWING_WATER)
                throw new Problem("pier_water", c);
            if (surfaceSample.kind() == Kind.PROTECTED) throw new Problem("pier_blocked", c);

            boolean flush = delta == 0 && surfaceSample.kind() == Kind.SUPPORT_GROUND;
            if (flush) {
                if (spec.shouldPave()) {
                    try {
                        site.checkReachable(c.x(), c.z(), surfaceY);
                        site.checkColumn(c.x(), c.z(), surfaceY, surfaceY + 1);
                    } catch (IllegalArgumentException e) {
                        if (e instanceof Problem p && ("chunk".equals(p.getMessage()) || "bounds".equals(p.getMessage()))) throw p;
                        throw new Problem("pier_blocked", c);
                    }
                    if (writes.size() + 1 > MAX_WRITES) throw new Problem("budget", c);
                    String baseline = surfaceSample.state() == null ? "" : surfaceSample.state();
                    paveBaselines.put(sk, baseline);
                    writes.add(new Write(c.x(), surfaceY, c.z(), surfaceMat));
                    occupancy.put(sk, Role.APPROACH_SURFACE);
                    surfaceKeys.add(sk);
                    pave++;
                } else {
                    reused++;
                    reusedKeys.add(sk);
                }
            } else if (surfaceSample.kind() == Kind.AIR) {
                site.checkReachable(c.x(), c.z(), surfaceY);
                site.checkColumn(c.x(), c.z(), surfaceY, surfaceY + 1);
                if (writes.size() + 1 > MAX_WRITES) throw new Problem("budget", c);
                writes.add(new Write(c.x(), surfaceY, c.z(), surfaceMat));
                occupancy.put(sk, Role.APPROACH_SURFACE);
                surfaceKeys.add(sk);
                fillAdded++;
            } else {
                throw new Problem("pier_blocked", c);
            }
            evidence.append(c).append('@').append(W).append(';');
        }
        return new EndStats(pave, reused, fillAdded);
    }

    /**
     * Emit formal AIR clears for a SAFE cut column. Any non-SAFE verdict refuses the whole plan.
     * Persists full {@link BridgeApproachExcavation.ColumnEvidence} into {@code cutColumns}.
     */
    private static BridgeApproachExcavation.ColumnEvidence emitFormalCut(
                                      Cell c, int groundBlockY, int walkY, Land site, ProbeBudget budget,
                                      Map<String, Role> occupancy, Map<String, String> writeStates,
                                      Set<String> cutKeys, Map<String, String> cutBaselines,
                                      List<BridgeApproachExcavation.ColumnEvidence> cutColumns,
                                      List<Write> writes, StringBuilder evidence) {
        var col = BridgeApproachExcavation.assessCut(c, groundBlockY, walkY, site, budget);
        if (col.verdict() != BridgeApproachExcavation.Verdict.SAFE) {
            String reason = col.reason() == null ? "approach_cut" : col.reason();
            throw new Problem(reason, c);
        }
        for (var v : col.clears()) {
            String k = Terrain.key(v.x(), v.y(), v.z());
            Role prior = occupancy.get(k);
            if (prior != null && prior != Role.APPROACH_CUT)
                throw new Problem("approach", c); // structure XYZ wins — never cut structure
            if (cutKeys.contains(k)) throw new Problem("approach", c);
            if (writes.size() + 1 > MAX_WRITES) throw new Problem("budget", c);
            site.checkReachable(v.x(), v.z(), v.y());
            cutBaselines.put(k, v.state() == null ? "" : v.state());
            cutKeys.add(k);
            writes.add(new Write(v.x(), v.y(), v.z(), AIR));
            occupancy.put(k, Role.APPROACH_CUT);
            writeStates.put(k, AIR);
            evidence.append("cut#").append(k).append('=').append(v.state()).append(';');
        }
        cutColumns.add(col);
        if (col.surfaceBaseline() != null)
            evidence.append("S=").append(col.surfaceBaseline()).append(';');
        if (col.foundationBaseline() != null)
            evidence.append("F=").append(col.foundationBaseline()).append(';');
        return col;
    }

    /**
     * Hard invariant: AIR write XYZ == cutKeys == cutBaselines keys == union of column clears.
     * Refuses — never auto-repairs.
     */
    static void assertCutPlanConsistency(List<Write> writes, Set<String> cutKeys, Map<String, String> cutBaselines, List<BridgeApproachExcavation.ColumnEvidence> cutColumns) { assertCutPlanConsistency(writes, cutKeys, false, cutBaselines, cutColumns); }
    static void assertCutPlanConsistency(List<Write> writes, Set<String> cutKeys, boolean allowClearanceAir,
                                         Map<String, String> cutBaselines,
                                         List<BridgeApproachExcavation.ColumnEvidence> cutColumns) {
        var airKeys = new LinkedHashSet<String>();
        for (Write w : writes) {
            if (!airState(w.state())) continue;
            if (!AIR.equals(w.state())) throw new IllegalArgumentException("cut_plan_inconsistent");
            String k = Terrain.key(w.x(), w.y(), w.z());
            if (!airKeys.add(k)) throw new Problem("approach", new Cell(w.x(), w.z()));
        }
        // Non-cut AIR is not expected from approach planner; only cutKeys may be AIR.
        if (allowClearanceAir ? !airKeys.containsAll(cutKeys) : !airKeys.equals(cutKeys))
            throw new IllegalArgumentException("cut_plan_inconsistent");
        if (!cutKeys.equals(cutBaselines.keySet()))
            throw new IllegalArgumentException("cut_plan_inconsistent");
        var colKeys = new LinkedHashSet<String>();
        var cells = new LinkedHashSet<Cell>();
        var observed = new HashMap<String, String>();
        for (var col : cutColumns) {
            long walk = col.walkY();
            if (!cells.add(col.cell()) || col.verdict() != BridgeApproachExcavation.Verdict.SAFE
                || col.cutDepth() < 1 || col.cutDepth() > BridgeApproachExcavation.MAX_EXCAVATION_DEPTH
                || col.cutDepth() != col.groundY() - walk + 1 || col.clears().size() != col.cutDepth()
                || col.surfaceY() != walk - 1 || col.foundationY() != walk - 2)
                throw new IllegalArgumentException("cut_plan_inconsistent");
            recordSupport(observed, col.cell(), col.surfaceY(), col.surfaceBaseline());
            recordSupport(observed, col.cell(), col.foundationY(), col.foundationBaseline());
            for (var neighbor : col.neighborBaselines()) {
                // Sample.air() uses null, stored as an empty neighbor baseline.
                recordObservation(observed, neighbor.key(), neighbor.state());
            }
            for (var v : col.clears()) {
                BridgeProject.checkState(v.state());
                if (airState(v.state()) || v.x() != col.cell().x() || v.z() != col.cell().z()
                    || v.y() < walk || v.y() > col.groundY())
                    throw new IllegalArgumentException("cut_plan_inconsistent");
                String k = v.key();
                recordObservation(observed, k, v.state());
                if (!colKeys.add(k)) throw new Problem("approach", col.cell());
                if (!cutKeys.contains(k)) throw new IllegalArgumentException("cut_plan_inconsistent");
                String baseline = cutBaselines.get(k);
                if (!v.state().equals(baseline))
                    throw new IllegalArgumentException("cut_plan_inconsistent");
            }
        }
        if (!colKeys.equals(cutKeys))
            throw new IllegalArgumentException("cut_plan_inconsistent");
    }

    private static Map<String, String> neighborTargets(
            List<BridgeApproachExcavation.ColumnEvidence> columns, List<Write> writes) {
        if (columns.isEmpty()) return Map.of();
        var neighbors = new HashSet<String>();
        for (var col : columns) for (var n : col.neighborBaselines()) neighbors.add(n.key());
        var targets = new TreeMap<String, String>();
        for (var w : writes) {
            String k = Terrain.key(w.x(), w.y(), w.z());
            if (neighbors.contains(k)) targets.put(k, w.state());
        }
        return targets;
    }

    static void assertNeighborCoverage(BridgeApproachExcavation.ColumnEvidence col) {
        // Four sides at S and each clear height, four edges above G and the center above G.
        if (col.neighborBaselines().size() != 4 * (col.cutDepth() + 2) + 1)
            throw new IllegalArgumentException("cut_plan_inconsistent");
        var seen = new HashSet<String>();
        long top = (long) col.groundY() + 1;
        for (var n : col.neighborBaselines()) {
            long distance = Math.abs((long) n.x() - col.cell().x()) + Math.abs((long) n.z() - col.cell().z());
            boolean centerAbove = distance == 0 && n.y() == top;
            if ((!centerAbove && distance != 1) || n.y() < col.surfaceY() || n.y() > top || !seen.add(n.key()))
                throw new IllegalArgumentException("cut_plan_inconsistent");
            if (!n.state().isEmpty()) BridgeProject.checkState(n.state());
        }
    }

    private static void recordSupport(Map<String, String> observed, Cell cell, int y, String state) {
        BridgeProject.checkState(state);
        if (airState(state)) throw new IllegalArgumentException("cut_plan_inconsistent");
        recordObservation(observed, Terrain.key(cell.x(), y, cell.z()), state);
    }

    private static void recordObservation(Map<String, String> observed, String key, String state) {
        if (state == null) throw new IllegalArgumentException("cut_plan_inconsistent");
        String previous = observed.putIfAbsent(key, state);
        if (previous != null && !previous.equals(state))
            throw new IllegalArgumentException("cut_plan_inconsistent");
    }

    private static boolean airState(String state) {
        int properties = state.indexOf('[');
        String id = properties < 0 ? state : state.substring(0, properties);
        return AIR.equals(id) || "minecraft:cave_air".equals(id) || "minecraft:void_air".equals(id);
    }

    /** Re-validate cut consistency on an immutable Terrain + writes (preview/publish). */
    static void assertCutPlanConsistency(Terrain ap, List<Write> writes) { assertCutPlanConsistency(ap, writes, false); }
    static void assertCutPlanConsistency(Terrain ap, List<Write> writes, boolean allowClearanceAir) {
        if (ap == null) ap = Terrain.none();
        if (ap.cutBlocks() != ap.cutKeys().size()) throw new IllegalArgumentException("cut_plan_inconsistent");
        assertCutPlanConsistency(writes, ap.cutKeys(), allowClearanceAir, ap.cutBaselines(), ap.cutColumns());
        if (!ap.neighborTargets().equals(neighborTargets(ap.cutColumns(), writes)))
            throw new IllegalArgumentException("cut_plan_inconsistent");
        for (var col : ap.cutColumns()) {
            assertNeighborCoverage(col);
            Cell cell = col.cell();
            Ground ground = ap.ground().get(cell);
            if (ground == null || ground.y() != col.groundY()
                || !Objects.equals(ground.state(), ap.cutBaselines().get(Terrain.key(cell.x(), ground.y(), cell.z())))
                || !Objects.equals(ap.walkY().get(cell), col.walkY())
                || !Objects.equals(ap.surfaceBlockY().get(cell), col.surfaceY()))
                throw new IllegalArgumentException("cut_plan_inconsistent");
        }
    }

    /** Pave or retain S=W−1 after formal clears. Returns 1 if pave write added. */
    private static int planSurfaceAfterCut(BridgeApproachExcavation.ColumnEvidence cut, Land site,
                                           Map<String, Role> occupancy, Map<String, String> writeStates,
                                           Map<String, String> paveBaselines, Set<String> surfaceKeys,
                                           Set<String> reusedKeys, List<Write> writes,
                                           String surfaceMat, ApproachSpec spec, StringBuilder evidence) {
        Cell c = cut.cell();
        int surfaceY = cut.surfaceY();
        String sk = Terrain.key(c.x(), surfaceY, c.z());
        if (occupancy.containsKey(sk) || occupancy.containsKey(Terrain.key(c.x(), cut.foundationY(), c.z())))
            throw new Problem("abut_conflict", c);
        if (!spec.shouldPave()) {
            reusedKeys.add(sk);
            evidence.append(c).append("@cut-retain;");
            return 0;
        }
        try {
            site.checkReachable(c.x(), c.z(), surfaceY);
            site.checkColumn(c.x(), c.z(), surfaceY, surfaceY + 1);
        } catch (IllegalArgumentException e) {
            if (e instanceof Problem p && ("chunk".equals(p.getMessage()) || "bounds".equals(p.getMessage()))) throw p;
            throw new Problem("pier_blocked", c);
        }
        if (writes.size() + 1 > MAX_WRITES) throw new Problem("budget", c);
        paveBaselines.put(sk, cut.surfaceBaseline());
        writes.add(new Write(c.x(), surfaceY, c.z(), surfaceMat));
        occupancy.put(sk, Role.APPROACH_SURFACE);
        writeStates.put(sk, surfaceMat);
        surfaceKeys.add(sk);
        evidence.append(c).append("@cut-pave;");
        return 1;
    }

    static void assertClearance(Land site, Map<String, Role> occupancy, Cell c, int walkY,
                                ProbeBudget budget) {
        assertClearance(site, occupancy, Set.of(), c, walkY, budget);
    }

    static void assertClearance(Land site, Map<String, Role> occupancy, Set<String> cutKeys,
                                Cell c, int walkY, ProbeBudget budget) {
        Set<String> cuts = cutKeys == null ? Set.of() : cutKeys;
        for (int y = walkY; y < walkY + BridgeApproachAnalysis.CLEARANCE; y++) {
            if (budget != null) budget.read(c);
            String k = Terrain.key(c.x(), y, c.z());
            if (cuts.contains(k)) continue; // planned AIR clear covers this clearance cell
            if (occupancy != null && occupancy.containsKey(k)
                && occupancy.get(k) != Role.APPROACH_CUT)
                throw new Problem("clearance", c);
            Sample s = site.probe(c, y);
            if (s.kind() == Kind.UNAVAILABLE) throw new Problem("chunk", c);
            if (s.kind() != Kind.AIR) throw new Problem("clearance", c);
        }
    }

    /** Four-neighbor surface continuity: adjacent approach surfaces differ by at most 1. */
    static void assertAdjacentSurfaceSteps(Map<Cell, Integer> surfaceYs) {
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (var e : surfaceYs.entrySet()) {
            Cell c = e.getKey();
            int y = e.getValue();
            for (int[] d : dirs) {
                Cell n = new Cell(c.x() + d[0], c.z() + d[1]);
                Integer ny = surfaceYs.get(n);
                if (ny == null) continue;
                if (Math.abs(y - ny) > 1) throw new Problem("approach_step", c);
            }
        }
    }

    private static void sampleGround(Cell c, Land site, ProbeBudget budget, WorldBounds bounds,
                                     Map<Cell, Ground> ground, StringBuilder evidence) {
        budget.column(c);
        int topY = site.columnTopY(c, Integer.MIN_VALUE);
        if (topY == Integer.MIN_VALUE) throw new Problem("chunk", c);
        if (topY < bounds.bottomY() || topY >= bounds.topExclusive())
            throw new Problem("bounds", c);
        int bottom = Math.max(bounds.bottomY(), topY - MAX_DEPTH);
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

    private static void validateWalkBounds(int walk, WorldBounds bounds) {
        if (walk < bounds.bottomY() + 1 || walk + BridgeApproachAnalysis.CLEARANCE > bounds.topExclusive())
            throw new IllegalArgumentException("approach_target");
        int surface = walk - 1;
        if (surface < bounds.bottomY() || surface >= bounds.topExclusive())
            throw new IllegalArgumentException("approach_target");
    }

    private static Set<Cell> union(Set<Cell> a, Set<Cell> b) {
        var u = new LinkedHashSet<>(a);
        u.addAll(b);
        return u;
    }

    // --- Snapshot integrity helpers (P0 lifecycle) ---

    /** Construction / verify lifecycle phase for approach cut columns. */
    enum ApproachPhase { PRE_BUILD, IN_PROGRESS, POST_BUILD, UNDO, REDO }

    /** Pre-build / pre-pave: original soil BlockState at ground Y (cut-aware). */
    static boolean approachGroundMatches(Terrain ap, Land site, Cell c) {
        Ground g = ap.ground().get(c);
        if (g == null) return false;
        String gk = Terrain.key(c.x(), g.y(), c.z());
        if (ap.cutKeys().contains(gk)) {
            String baseline = ap.cutBaselines().get(gk);
            Sample s = site.probe(c, g.y());
            if (s.kind() == Kind.UNAVAILABLE || s.kind() == Kind.AIR) return false;
            return Objects.equals(baseline, s.state() == null ? "" : s.state());
        }
        Sample s = site.probe(c, g.y());
        return s.kind() == Kind.SUPPORT_GROUND && Objects.equals(g.state(), s.state());
    }

    /**
     * Post-construction settle ground rule: cut columns expect AIR clears + S/F evidence;
     * flush-paved columns require exact {@code surfaceMaterial}; other columns keep natural ground.
     */
    static boolean approachGroundOk(Terrain ap, Land site, Cell c) {
        Ground g = ap.ground().get(c);
        if (g == null) return false;
        if (ap.isCutColumn(c)) return cutColumnPostOk(ap, site, c);
        if (ap.isFlushPaveColumn(c)) {
            Sample s = site.probe(c, g.y());
            return Objects.equals(ap.surfaceMaterial(), s.state());
        }
        return approachGroundMatches(ap, site, c);
    }

    /** POST_BUILD / settle: clears are AIR; foundation + surface match plan evidence. */
    static boolean cutColumnPostOk(Terrain ap, Land site, Cell c) {
        var col = ap.cutColumn(c);
        if (col == null) return false;
        for (var v : col.clears()) {
            Sample s = site.probe(c, v.y());
            if (s.kind() == Kind.UNAVAILABLE || s.kind() != Kind.AIR) return false;
        }
        Sample foundation = site.probe(c, col.foundationY());
        if (foundation.kind() == Kind.UNAVAILABLE) return false;
        if (!Objects.equals(col.foundationBaseline(),
            foundation.state() == null ? "" : foundation.state())) return false;
        String sk = Terrain.key(c.x(), col.surfaceY(), c.z());
        Sample surface = site.probe(c, col.surfaceY());
        if (surface.kind() == Kind.UNAVAILABLE) return false;
        if (ap.surfaceKeys().contains(sk))
            return Objects.equals(ap.surfaceMaterial(), surface.state());
        return Objects.equals(col.surfaceBaseline(),
            surface.state() == null ? "" : surface.state());
    }

    /**
     * Admit/safe ground: original soil unless this column's pave write is already applied
     * or scheduled in {@code need}. Cut columns use cut baselines / applied AIR, never skip.
     */
    static boolean approachGroundOkForWrite(Terrain ap, Land site, Cell c, Set<String> need) {
        Ground g = ap.ground().get(c);
        if (g == null) return false;
        if (ap.isCutColumn(c)) return cutColumnProgressOk(ap, site, c, need);
        if (!ap.isFlushPaveColumn(c)) return approachGroundMatches(ap, site, c);
        String sk = Terrain.key(c.x(), g.y(), c.z());
        Sample s = site.probe(c, g.y());
        if (Objects.equals(ap.surfaceMaterial(), s.state())) return true;
        if (need != null && need.contains(sk)) return approachGroundMatches(ap, site, c);
        return approachGroundMatches(ap, site, c);
    }

    /** Local material check only. BridgeWriteLedger enforces ownership across scheduler batches. */
    static boolean cutColumnProgressOk(Terrain ap, Land site, Cell c, Set<String> need) {
        var col = ap.cutColumn(c);
        if (col == null) return false;
        Sample surface = site.probe(c, col.surfaceY());
        if (surface.kind() != Kind.SUPPORT_GROUND || !col.surfaceBaseline().equals(surface.state())) return false;
        Sample foundation = site.probe(c, col.foundationY());
        if (foundation.kind() == Kind.UNAVAILABLE) return false;
        if (!Objects.equals(col.foundationBaseline(),
            foundation.state() == null ? "" : foundation.state())) return false;
        for (var v : col.clears()) {
            String k = v.key();
            Sample s = site.probe(c, v.y());
            if (s.kind() == Kind.UNAVAILABLE) return false;
            if (s.kind() == Kind.AIR && (need == null || !need.contains(k))) continue;
            String baseline = ap.cutBaselines().get(k);
            if (!Objects.equals(baseline, s.state() == null ? "" : s.state())) return false;
        }
        return cutNeighborsMatch(col, site, ap, need);
    }

    static boolean cutNeighborsMatch(BridgeApproachExcavation.ColumnEvidence col, Land site) {
        return cutNeighborsMatch(col, site, null, null);
    }

    /** Pending neighbors must retain their original state. The ledger checks confirmed targets. */
    static boolean cutNeighborsMatch(BridgeApproachExcavation.ColumnEvidence col, Land site,
                                     Terrain ap, Set<String> need) {
        for (var n : col.neighborBaselines()) {
            Sample s = site.probe(new Cell(n.x(), n.z()), n.y());
            if (s.kind() == Kind.UNAVAILABLE) return false;
            String k = n.key();
            if (ap != null && (need == null || !need.contains(k))) {
                if (ap.cutKeys().contains(k) && s.kind() == Kind.AIR) continue;
                if (ap.surfaceKeys().contains(k) && ap.surfaceMaterial().equals(s.state())) continue;
                if (ap.fillKeys().contains(k) && ap.fillMaterial().equals(s.state())) continue;
                if (ap.abutSupport().containsKey(k) && ap.abutSupport().get(k).equals(s.state())) continue;
            }
            if (!Objects.equals(n.state(), s.state() == null ? "" : s.state())) return false;
        }
        return true;
    }

    private static boolean neighborsAtPhase(BridgeApproachExcavation.ColumnEvidence col, Land site,
                                            Terrain ap, Set<String> applied, boolean post) {
        for (var n : col.neighborBaselines()) {
            var actual = site.probe(new Cell(n.x(), n.z()), n.y());
            if (actual.kind() == Kind.UNAVAILABLE) return false;
            String key = n.key();
            String expected = n.state();
            if (post || applied.contains(key)) {
                expected = ap.neighborTargets().getOrDefault(key, expected);
                if (AIR.equals(expected)) expected = "";
            }
            if (expected.isEmpty() ? actual.kind() != Kind.AIR : !expected.equals(actual.state())) return false;
        }
        return true;
    }

    static boolean cutBaselinesMatch(Terrain ap, Land site, Cell c) {
        var col = ap.cutColumn(c);
        if (col == null) return false;
        for (var v : col.clears()) {
            Sample s = site.probe(c, v.y());
            if (s.kind() == Kind.UNAVAILABLE || s.kind() == Kind.AIR) return false;
            if (!Objects.equals(v.state(), s.state() == null ? "" : s.state())) return false;
        }
        Sample surface = site.probe(c, col.surfaceY());
        if (surface.kind() == Kind.UNAVAILABLE) return false;
        if (!Objects.equals(col.surfaceBaseline(),
            surface.state() == null ? "" : surface.state())) return false;
        Sample foundation = site.probe(c, col.foundationY());
        if (foundation.kind() == Kind.UNAVAILABLE) return false;
        if (!Objects.equals(col.foundationBaseline(),
            foundation.state() == null ? "" : foundation.state())) return false;
        // PRE_BUILD: neighbors must still match admit snapshots (no mid-wave AIR yet).
        return cutNeighborsMatch(col, site, null, null);
    }

    static boolean approachFillContinuous(Terrain ap, Looking world, Cell c, int from, int toExclusive) {
        String mat = ap.fillMaterial();
        for (int y = from; y < toExclusive; y++) {
            if (!ap.isFill(c.x(), y, c.z())) continue;
            if (!mat.equals(world.block(c, y))) return false;
        }
        return true;
    }

    static boolean approachAbutSupportOk(Terrain ap, Looking world, Cell c, int belowY,
                                         Set<String> need) {
        if (ap.abutSupport().isEmpty()) return true;
        for (var e : ap.abutSupport().entrySet()) {
            String[] p = e.getKey().split(",");
            if (Integer.parseInt(p[0]) != c.x() || Integer.parseInt(p[2]) != c.z()) continue;
            int y = Integer.parseInt(p[1]);
            if (y >= belowY) continue;
            if (e.getValue().equals(world.block(c, y))) continue;
            if (need != null && need.contains(e.getKey())) continue;
            return false;
        }
        return true;
    }

    static boolean approachSafe(Terrain ap, Land site, Cell c, int y, Looking world) {
        if (ap == null || ap.isEmpty()) return false;
        if (ap.isCut(c.x(), y, c.z())) {
            if (!approachGroundOkForWrite(ap, site, c, null)) return false;
            String k = Terrain.key(c.x(), y, c.z());
            String baseline = ap.cutBaselines().get(k);
            Sample target = site.probe(c, y);
            if (target.kind() == Kind.UNAVAILABLE) return false;
            return Objects.equals(baseline, target.state() == null ? "" : target.state());
        }
        if (ap.isFill(c.x(), y, c.z())) {
            if (!approachGroundOkForWrite(ap, site, c, null)) return false;
            Ground g = ap.ground().get(c);
            if (!approachAbutSupportOk(ap, world, c, y, null)) return false;
            return approachFillContinuous(ap, world, c, g.y() + 1, y);
        }
        if (ap.isSurface(c.x(), y, c.z())) {
            Integer surfaceY = ap.surfaceBlockY().get(c);
            if (surfaceY == null || surfaceY != y) return false;
            if (!approachGroundOkForWrite(ap, site, c, null)) return false;
            if (!approachAbutSupportOk(ap, world, c, y, null)) return false;
            // Cut column surface: clears in this column must already be AIR.
            if (ap.isCutColumn(c)) {
                var col = ap.cutColumn(c);
                for (var v : col.clears()) {
                    Sample cleared = site.probe(c, v.y());
                    if (cleared.kind() != Kind.AIR) return false;
                }
            }
            for (String fk : ap.fillKeys()) {
                String[] p = fk.split(",");
                if (Integer.parseInt(p[0]) != c.x() || Integer.parseInt(p[2]) != c.z()) continue;
                int fy = Integer.parseInt(p[1]);
                if (fy >= y) continue;
                if (!ap.fillMaterial().equals(world.block(c, fy))) return false;
            }
            // Target cell contract: pave baseline exact match, else must still be AIR.
            String sk = Terrain.key(c.x(), y, c.z());
            String baseline = ap.paveBaselines().get(sk);
            Sample target = site.probe(c, y);
            if (baseline != null) {
                return Objects.equals(baseline, target.state());
            }
            return target.kind() == Kind.AIR;
        }
        return false;
    }

    static void approachVerify(Terrain ap, Land site) {
        approachVerify(ap, site, ApproachPhase.PRE_BUILD, Set.of());
    }

    /**
     * Phase-aware approach verify. Never treats UNAVAILABLE as AIR; never skips cutKeys checks.
     */
    static void approachVerify(Terrain ap, Land site, ApproachPhase phase, Set<String> appliedCuts) {
        if (ap == null || ap.isEmpty()) return;
        Set<String> applied = appliedCuts == null ? Set.of() : appliedCuts;
        if (phase == ApproachPhase.PRE_BUILD || phase == ApproachPhase.REDO) {
            for (var col : ap.cutColumns()) {
                if (!cutBaselinesMatch(ap, site, col.cell()))
                    throw new Problem("terrain_changed", col.cell());
            }
        }
        for (var e : ap.ground().entrySet()) {
            Cell c = e.getKey();
            Ground g = e.getValue();
            var col = ap.cutColumn(c);
            if (col != null) {
                if (phase != ApproachPhase.PRE_BUILD && phase != ApproachPhase.REDO
                    && !neighborsAtPhase(col, site, ap, applied, phase == ApproachPhase.POST_BUILD))
                    throw new Problem("terrain_changed", c);
                if (phase == ApproachPhase.POST_BUILD && !cutColumnPostOk(ap, site, c))
                    throw new Problem("terrain_changed", c);
                if (phase == ApproachPhase.IN_PROGRESS || phase == ApproachPhase.UNDO) {
                    for (var v : col.clears()) {
                        Sample actual = site.probe(c, v.y());
                        boolean ok = applied.contains(v.key()) ? actual.kind() == Kind.AIR
                            : actual.kind() == Kind.SUPPORT_GROUND && v.state().equals(actual.state());
                        if (!ok) throw new Problem("terrain_changed", c);
                    }
                    Sample f = site.probe(c, col.foundationY());
                    Sample s = site.probe(c, col.surfaceY());
                    String sk = Terrain.key(c.x(), col.surfaceY(), c.z());
                    String expected = ap.surfaceKeys().contains(sk) && applied.contains(sk)
                        ? ap.surfaceMaterial() : col.surfaceBaseline();
                    if (f.kind() != Kind.SUPPORT_GROUND || !col.foundationBaseline().equals(f.state())
                        || s.kind() == Kind.UNAVAILABLE || !expected.equals(s.state()))
                        throw new Problem("terrain_changed", c);
                }
                continue;
            }
            if (phase == ApproachPhase.PRE_BUILD || phase == ApproachPhase.REDO) {
                Sample soil = site.probe(c, g.y());
                if (soil.kind() != Kind.SUPPORT_GROUND || !Objects.equals(g.state(), soil.state()))
                    throw new Problem("terrain_changed", c);
            }
        }
        for (String fk : ap.fillKeys()) {
            String[] p = fk.split(",");
            Cell c = new Cell(Integer.parseInt(p[0]), Integer.parseInt(p[2]));
            int y = Integer.parseInt(p[1]);
            Sample s = site.probe(c, y);
            if (phase == ApproachPhase.POST_BUILD || applied.contains(fk)) {
                if (s.kind() == Kind.UNAVAILABLE || !ap.fillMaterial().equals(s.state()))
                    throw new Problem("terrain_changed", c);
                continue;
            }
            if (s.kind() != Kind.AIR) throw new Problem(
                s.kind() == Kind.WATER_SOURCE || s.kind() == Kind.FLOWING_WATER
                    ? "pier_water" : "pier_blocked", c);
        }
        for (String sk : ap.surfaceKeys()) {
            String[] p = sk.split(",");
            Cell c = new Cell(Integer.parseInt(p[0]), Integer.parseInt(p[2]));
            int y = Integer.parseInt(p[1]);
            Sample s = site.probe(c, y);
            String baseline = ap.paveBaselines().get(sk);
            if (phase == ApproachPhase.POST_BUILD || applied.contains(sk)) {
                if (s.kind() == Kind.UNAVAILABLE || !ap.surfaceMaterial().equals(s.state()))
                    throw new Problem("terrain_changed", c);
                continue;
            }
            if (baseline != null) {
                if (!Objects.equals(baseline, s.state()))
                    throw new Problem("terrain_changed", c);
            } else if (s.kind() != Kind.AIR) {
                throw new Problem(s.kind() == Kind.WATER_SOURCE || s.kind() == Kind.FLOWING_WATER
                    ? "pier_water" : "pier_blocked", c);
            }
        }
        for (var e : ap.walkY().entrySet()) {
            Cell c = e.getKey();
            int W = e.getValue();
            for (int y = W; y < W + BridgeApproachAnalysis.CLEARANCE; y++) {
                String k = Terrain.key(c.x(), y, c.z());
                Sample s = site.probe(c, y);
                if (s.kind() == Kind.UNAVAILABLE) throw new Problem("chunk", c);
                if (ap.cutKeys().contains(k)) {
                    if (phase == ApproachPhase.PRE_BUILD || phase == ApproachPhase.REDO) {
                        String baseline = ap.cutBaselines().get(k);
                        if (!Objects.equals(baseline, s.state() == null ? "" : s.state()))
                            throw new Problem("terrain_changed", c);
                    } else if (phase == ApproachPhase.POST_BUILD) {
                        if (s.kind() != Kind.AIR) throw new Problem("clearance", c);
                    } else if (phase == ApproachPhase.IN_PROGRESS) {
                        if (applied.contains(k)) {
                            if (s.kind() != Kind.AIR) throw new Problem("terrain_changed", c);
                            continue;
                        }
                        String baseline = ap.cutBaselines().get(k);
                        if (!Objects.equals(baseline, s.state() == null ? "" : s.state()))
                            throw new Problem("terrain_changed", c);
                    }
                    continue;
                }
                if (s.kind() != Kind.AIR) throw new Problem("clearance", c);
            }
        }
    }

    static void approachAdmit(Terrain ap, Land site, Looking world, Collection<Write> remaining,
                              Set<String> need) {
        if (ap == null || ap.isEmpty()) return;
        for (Write w : remaining) {
            if (!ap.isFill(w) && !ap.isSurface(w) && !ap.isCut(w)) continue;
            Cell c = new Cell(w.x(), w.z());
            if (!approachGroundOkForWrite(ap, site, c, need)) throw new Problem("terrain_changed", c);
            if (ap.isCut(w)) {
                String k = Terrain.key(w.x(), w.y(), w.z());
                Sample s = site.probe(c, w.y());
                if (s.kind() == Kind.UNAVAILABLE) throw new Problem("chunk", c);
                String baseline = ap.cutBaselines().get(k);
                if (!Objects.equals(baseline, s.state() == null ? "" : s.state()))
                    throw new Problem("terrain_changed", c);
                continue;
            }
            Ground g = ap.ground().get(c);
            if (!approachAbutSupportOk(ap, world, c, w.y(), need))
                throw new Problem("terrain_changed", c);
            if (ap.isFill(w)) {
                if (!supportedOrScheduled(world, need, ap.fillMaterial(), c, g.y() + 1, w.y()))
                    throw new Problem("terrain_changed", c);
            } else {
                if (ap.isCutColumn(c)) {
                    var col = ap.cutColumn(c);
                    for (var v : col.clears()) {
                        Sample cleared = site.probe(c, v.y());
                        if (cleared.kind() == Kind.AIR) continue;
                        if (need != null && need.contains(v.key())) continue;
                        throw new Problem("terrain_changed", c);
                    }
                }
                for (String fk : ap.fillKeys()) {
                    String[] p = fk.split(",");
                    if (Integer.parseInt(p[0]) != c.x() || Integer.parseInt(p[2]) != c.z()) continue;
                    int fy = Integer.parseInt(p[1]);
                    if (fy >= w.y()) continue;
                    if (ap.fillMaterial().equals(world.block(c, fy))) continue;
                    if (need.contains(fk)) continue;
                    throw new Problem("terrain_changed", c);
                }
            }
        }
    }

    private static boolean supportedOrScheduled(Looking world, Set<String> need, String material,
                                                Cell foot, int from, int toExclusive) {
        for (int y = from; y < toExclusive; y++) {
            if (material.equals(world.block(foot, y))) continue;
            if (need.contains(foot.x() + "," + y + "," + foot.z())) continue;
            return false;
        }
        return true;
    }

    static boolean approachSupportsFor(Terrain ap, Land site, Looking world, Collection<Write> scope) {
        if (ap == null || ap.isEmpty() || scope == null || scope.isEmpty()) return true;

        for (Write w : scope) {
            if (!ap.isFill(w) && !ap.isSurface(w) && !ap.isCut(w)) continue;

            Cell c = new Cell(w.x(), w.z());
            if (ap.isCut(w)) {
                Sample s = site.probe(c, w.y());
                if (s.kind() == Kind.UNAVAILABLE || s.kind() != Kind.AIR) return false;
                continue;
            }
            if (!approachGroundOk(ap, site, c)) return false;
            if (!approachAbutSupportOk(ap, world, c, w.y() + 1, null)) return false;
            if (ap.isFill(w)) {
                Ground g = ap.ground().get(c);
                if (!approachFillContinuous(ap, world, c, g.y() + 1, w.y() + 1)) return false;
            } else {
                for (String fk : ap.fillKeys()) {
                    String[] p = fk.split(",");
                    if (Integer.parseInt(p[0]) != w.x() || Integer.parseInt(p[2]) != w.z()) continue;
                    int fy = Integer.parseInt(p[1]);
                    if (fy >= w.y()) continue;
                    if (!ap.fillMaterial().equals(world.block(c, fy))) return false;
                }
                if (!ap.surfaceMaterial().equals(world.block(c, w.y()))) return false;
            }
        }
        return true;
    }

    static boolean approachGroundIntact(Terrain ap, Land site) {
        if (ap == null || ap.isEmpty()) return true;
        for (Cell c : ap.ground().keySet())
            if (!approachGroundOk(ap, site, c)) return false;
        return true;
    }

    static boolean approachStructureIntact(Terrain ap, Looking world) {
        if (ap == null || ap.isEmpty()) return true;
        for (var e : ap.abutSupport().entrySet()) {
            String[] p = e.getKey().split(",");
            Cell c = new Cell(Integer.parseInt(p[0]), Integer.parseInt(p[2]));
            int y = Integer.parseInt(p[1]);
            if (!e.getValue().equals(world.block(c, y))) return false;
        }
        for (String ck : ap.cutKeys()) {
            String[] p = ck.split(",");
            Cell c = new Cell(Integer.parseInt(p[0]), Integer.parseInt(p[2]));
            int y = Integer.parseInt(p[1]);
            if (world.block(c, y) != null) return false;
        }
        for (String fk : ap.fillKeys()) {
            String[] p = fk.split(",");
            Cell c = new Cell(Integer.parseInt(p[0]), Integer.parseInt(p[2]));
            int y = Integer.parseInt(p[1]);
            if (!ap.fillMaterial().equals(world.block(c, y))) return false;
        }
        for (String sk : ap.surfaceKeys()) {
            String[] p = sk.split(",");
            Cell c = new Cell(Integer.parseInt(p[0]), Integer.parseInt(p[2]));
            int y = Integer.parseInt(p[1]);
            if (!ap.surfaceMaterial().equals(world.block(c, y))) return false;
        }
        return true;
    }
}
