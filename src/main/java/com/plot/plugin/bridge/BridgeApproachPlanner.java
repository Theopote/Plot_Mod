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
 * Formal approach pave + limited fill (Phase 1.3A.3.2A). Appends into the shared
 * {@link BridgePlacementPlan} write list. Never emits forward AIR clears / excavation.
 */
final class BridgeApproachPlanner {
    static final int MAX_DEPTH = BridgeSupports.MAX_DEPTH;
    static final int MAX_WRITES = SlabPlanner.MAX_WRITES;

    private BridgeApproachPlanner() {}

    /**
     * Evidence for PlanKey / waves / Snapshot verify. Fill layers grow from ground;
     * surface is upper-wave. Pave baselines are pre-construction surface BlockStates.
     */
    record Terrain(Map<Cell, Ground> ground, Map<Cell, Integer> surfaceBlockY,
                   Map<Cell, Integer> walkY, Map<String, String> paveBaselines,
                   Set<String> fillKeys, Set<String> surfaceKeys, Set<String> reusedKeys,
                   String fillMaterial, String surfaceMaterial,
                   int fillBlocks, int paveBlocks, int reusedBlocks, String digest) {
        static Terrain none() {
            return new Terrain(Map.of(), Map.of(), Map.of(), Map.of(), Set.of(), Set.of(), Set.of(),
                "", "", 0, 0, 0, "");
        }

        boolean isEmpty() {
            return fillKeys.isEmpty() && surfaceKeys.isEmpty() && paveBaselines.isEmpty()
                && reusedKeys.isEmpty() && digest.isEmpty();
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

        boolean isApproach(int x, int y, int z) {
            return isFill(x, y, z) || isSurface(x, y, z);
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
        StringBuilder evidence = new StringBuilder("approach-1.3a32a|");
        evidence.append(spec.shouldPave()).append('|');

        EndStats start = planEnd(d, site, foot.start(), true, deckWalkY, spec, abutTops, abutCells,
            deckCells, occupancy, ground, surfaceYs, walkYs, paveBaselines, fillKeys, surfaceKeys,
            reusedKeys, writes, budget, bounds, surfaceMat, fillMat, evidence);
        EndStats end = planEnd(d, site, foot.end(), false, deckWalkY, spec, abutTops, abutCells,
            deckCells, occupancy, ground, surfaceYs, walkYs, paveBaselines, fillKeys, surfaceKeys,
            reusedKeys, writes, budget, bounds, surfaceMat, fillMat, evidence);

        assertAdjacentSurfaceSteps(surfaceYs);

        int paveBlocks = start.pave() + end.pave();
        int reused = start.reused() + end.reused() + reusedKeys.size();
        int fillBlocks = fillKeys.size();

        String hash = UUID.nameUUIDFromBytes(evidence.append('|').append(fillBlocks).append('/')
            .append(paveBlocks).append('/').append(reused).toString()
            .getBytes(StandardCharsets.UTF_8)).toString();
        return new Terrain(Map.copyOf(ground), Map.copyOf(surfaceYs), Map.copyOf(walkYs),
            Map.copyOf(paveBaselines), Set.copyOf(fillKeys), Set.copyOf(surfaceKeys),
            Set.copyOf(reusedKeys), fillMat, surfaceMat, fillBlocks, paveBlocks, reused, hash);
    }

    private static EndStats planEnd(Design d, Land site, Set<Cell> cells, boolean startSide,
                                    int deckWalkY, ApproachSpec spec,
                                    Map<Cell, Integer> abutTops, Set<Cell> abutCells, Set<Cell> deckCells,
                                    Map<String, Role> occupancy, Map<Cell, Ground> ground,
                                    Map<Cell, Integer> surfaceYs, Map<Cell, Integer> walkYs,
                                    Map<String, String> paveBaselines,
                                    Set<String> fillKeys, Set<String> surfaceKeys, Set<String> reusedKeys,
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

            if (kind == CellClass.CUT || (delta < 0 && kind != CellClass.OWNED_BY_ABUT))
                throw new Problem("approach_cut", c);
            if (kind == CellClass.ABUT_CONFLICT)
                throw new Problem("abut_conflict", c);
            if (kind == CellClass.UNSAFE)
                throw new Problem("approach", c);

            // Clearance on every traffic surface — including owned deck / abut crown
            assertClearance(site, occupancy, c, W, budget);

            if (deckCells.contains(c)) {
                reused += Math.max(0, delta);
                reusedKeys.add(Terrain.key(c.x(), surfaceY, c.z()));
                evidence.append(c).append("@deck;");
                continue;
            }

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

            if (net > 0 && kind == CellClass.FILL) {
                for (int y = fillLo; y < surfaceY; y++) {
                    String k = Terrain.key(c.x(), y, c.z());
                    if (occupancy.containsKey(k)) {
                        reused++;
                        reusedKeys.add(k);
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

    static void assertClearance(Land site, Map<String, Role> occupancy, Cell c, int walkY,
                                ProbeBudget budget) {
        for (int y = walkY; y < walkY + BridgeApproachAnalysis.CLEARANCE; y++) {
            if (budget != null) budget.read(c);
            String k = Terrain.key(c.x(), y, c.z());
            if (occupancy != null && occupancy.containsKey(k)) throw new Problem("clearance", c);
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

    // --- Snapshot integrity helpers (P0) ---

    static boolean approachGroundMatches(Terrain ap, Land site, Cell c) {
        Ground g = ap.ground().get(c);
        if (g == null) return false;
        Sample s = site.probe(c, g.y());
        return s.kind() == Kind.SUPPORT_GROUND && Objects.equals(g.state(), s.state());
    }

    static boolean approachFillContinuous(Terrain ap, Looking world, Cell c, int from, int toExclusive) {
        String mat = ap.fillMaterial();
        for (int y = from; y < toExclusive; y++) {
            if (!ap.isFill(c.x(), y, c.z())) continue;
            if (!mat.equals(world.block(c, y))) return false;
        }
        return true;
    }

    static boolean approachSafe(Terrain ap, Land site, Cell c, int y, Looking world) {
        if (ap == null || ap.isEmpty()) return false;
        if (ap.isFill(c.x(), y, c.z())) {
            if (!approachGroundMatches(ap, site, c)) return false;
            Ground g = ap.ground().get(c);
            return approachFillContinuous(ap, world, c, g.y() + 1, y);
        }
        if (ap.isSurface(c.x(), y, c.z())) {
            if (!approachGroundMatches(ap, site, c)) return false;
            Ground g = ap.ground().get(c);
            Integer surfaceY = ap.surfaceBlockY().get(c);
            if (surfaceY == null || surfaceY != y) return false;
            // Support: all fill keys below surface, or flush/reuse with ground at surface-1
            for (String fk : ap.fillKeys()) {
                String[] p = fk.split(",");
                if (Integer.parseInt(p[0]) != c.x() || Integer.parseInt(p[2]) != c.z()) continue;
                int fy = Integer.parseInt(p[1]);
                if (fy >= y) continue;
                if (!ap.fillMaterial().equals(world.block(c, fy))) return false;
            }
            return true;
        }
        return false;
    }

    static void approachVerify(Terrain ap, Land site) {
        if (ap == null || ap.isEmpty()) return;
        for (var e : ap.ground().entrySet()) {
            Cell c = e.getKey();
            Ground g = e.getValue();
            Sample soil = site.probe(c, g.y());
            if (soil.kind() != Kind.SUPPORT_GROUND || !Objects.equals(g.state(), soil.state()))
                throw new Problem("terrain_changed", c);
        }
        for (String fk : ap.fillKeys()) {
            String[] p = fk.split(",");
            Cell c = new Cell(Integer.parseInt(p[0]), Integer.parseInt(p[2]));
            int y = Integer.parseInt(p[1]);
            Sample s = site.probe(c, y);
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
            if (baseline != null) {
                // Pave: must still be original surface BlockState
                if (s.kind() != Kind.SUPPORT_GROUND || !Objects.equals(baseline, s.state()))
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
                Sample s = site.probe(c, y);
                if (s.kind() == Kind.UNAVAILABLE) throw new Problem("chunk", c);
                if (s.kind() != Kind.AIR) throw new Problem("clearance", c);
            }
        }
    }

    static void approachAdmit(Terrain ap, Land site, Looking world, Collection<Write> remaining,
                              Set<String> need) {
        if (ap == null || ap.isEmpty()) return;
        for (Write w : remaining) {
            if (!ap.isFill(w) && !ap.isSurface(w)) continue;
            Cell c = new Cell(w.x(), w.z());
            if (!approachGroundMatches(ap, site, c)) throw new Problem("terrain_changed", c);
            Ground g = ap.ground().get(c);
            if (ap.isFill(w)) {
                if (!supportedOrScheduled(world, need, ap.fillMaterial(), c, g.y() + 1, w.y()))
                    throw new Problem("terrain_changed", c);
            } else {
                // Surface: every fill key in this column below surface must exist or be scheduled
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
        boolean anyApproach = false;
        for (Write w : scope) {
            if (!ap.isFill(w) && !ap.isSurface(w)) continue;
            anyApproach = true;
            Cell c = new Cell(w.x(), w.z());
            if (!approachGroundMatches(ap, site, c)) return false;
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
        return !anyApproach || true;
    }

    static boolean approachGroundIntact(Terrain ap, Land site) {
        if (ap == null || ap.isEmpty()) return true;
        for (Cell c : ap.ground().keySet())
            if (!approachGroundMatches(ap, site, c)) return false;
        return true;
    }

    static boolean approachStructureIntact(Terrain ap, Looking world) {
        if (ap == null || ap.isEmpty()) return true;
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
