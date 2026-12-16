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
     * Evidence for PlanKey / waves. Fill layers grow from ground; surface is upper-wave.
     */
    record Terrain(Map<Cell, Ground> ground, Map<Cell, Integer> surfaceBlockY,
                   Set<String> fillKeys, Set<String> surfaceKeys,
                   int fillBlocks, int paveBlocks, int reusedBlocks, String digest) {
        static Terrain none() {
            return new Terrain(Map.of(), Map.of(), Set.of(), Set.of(), 0, 0, 0, "");
        }

        boolean isEmpty() { return fillKeys.isEmpty() && surfaceKeys.isEmpty() && digest.isEmpty(); }

        boolean isFill(Write w) {
            return fillKeys.contains(key(w.x(), w.y(), w.z()));
        }

        boolean isSurface(Write w) {
            return surfaceKeys.contains(key(w.x(), w.y(), w.z()));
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

    /** XYZ occupancy from already-emitted bridge writes (deck/pier/abut). */
    static Map<String, Role> occupancyIndex(List<Write> writes, Map<Role, String> palette) {
        var index = new HashMap<String, Role>();
        Map<String, Role> byState = new HashMap<>();
        for (var e : palette.entrySet())
            if (e.getValue() != null) byState.put(e.getValue(), e.getKey());
        for (Write w : writes) {
            Role role = byState.getOrDefault(w.state(), Role.DECK_BODY);
            // Prefer structural roles when state is shared
            if (role == Role.APPROACH_SURFACE || role == Role.APPROACH_FILL)
                role = Role.DECK_BODY;
            index.putIfAbsent(Terrain.key(w.x(), w.y(), w.z()), role);
        }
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

        var occupancy = occupancyIndex(writes, palette);
        BridgeAbutments.Footprint abutFoot = layout.abutments();
        Set<Cell> deckCells = BridgePlanner.deckCells(layout);
        Map<Cell, Integer> abutTops = abutFoot == null ? Map.of() : abutFoot.targetTop();
        Set<Cell> abutCells = abutFoot == null ? Set.of()
            : union(abutFoot.start(), abutFoot.end());

        int deckWalkY = (int) Math.floor(d.elevation());
        var ground = new LinkedHashMap<Cell, Ground>();
        var surfaceYs = new LinkedHashMap<Cell, Integer>();
        var fillKeys = new LinkedHashSet<String>();
        var surfaceKeys = new LinkedHashSet<String>();
        int fillBlocks = 0, paveBlocks = 0, reused = 0;
        StringBuilder evidence = new StringBuilder("approach-1.3a32a|");
        evidence.append(spec.shouldPave()).append('|');

        planEnd(d, site, foot.start(), true, deckWalkY, spec, abutTops, abutCells,
            deckCells, occupancy, ground, surfaceYs, fillKeys, surfaceKeys, writes, budget, bounds,
            surfaceMat, fillMat, evidence);
        paveBlocks += lastPave;
        reused += lastReused;
        planEnd(d, site, foot.end(), false, deckWalkY, spec, abutTops, abutCells,
            deckCells, occupancy, ground, surfaceYs, fillKeys, surfaceKeys, writes, budget, bounds,
            surfaceMat, fillMat, evidence);
        paveBlocks += lastPave;
        reused += lastReused;
        fillBlocks = fillKeys.size();

        String hash = UUID.nameUUIDFromBytes(evidence.append('|').append(fillBlocks).append('/')
            .append(paveBlocks).toString().getBytes(StandardCharsets.UTF_8)).toString();
        return new Terrain(Map.copyOf(ground), Map.copyOf(surfaceYs), Set.copyOf(fillKeys),
            Set.copyOf(surfaceKeys), fillBlocks, paveBlocks, reused, hash);
    }

    // Accumulators for pave/reuse from the last planEnd call (avoids a heavier return type).
    private static int lastPave, lastReused;

    private static int planEnd(Design d, Land site, Set<Cell> cells, boolean startSide,
                               int deckWalkY, ApproachSpec spec,
                               Map<Cell, Integer> abutTops, Set<Cell> abutCells, Set<Cell> deckCells,
                               Map<String, Role> occupancy, Map<Cell, Ground> ground,
                               Map<Cell, Integer> surfaceYs, Set<String> fillKeys, Set<String> surfaceKeys,
                               List<Write> writes, ProbeBudget budget, WorldBounds bounds,
                               String surfaceMat, String fillMat, StringBuilder evidence) {
        lastPave = 0;
        lastReused = 0;
        if (cells.isEmpty()) return 0;

        for (Cell c : cells) {
            if (ground.containsKey(c)) continue;
            sampleGround(c, site, budget, bounds, ground, evidence);
        }

        int targetWalkY = resolveTarget(d, spec, cells, ground);
        validateWalkBounds(targetWalkY, bounds);
        int length = spec.length();
        int[] stationWalk = BridgeApproachAnalysis.stationWalkYs(deckWalkY, targetWalkY, length);

        // Adjacent surface step check along stations (centerline approximation via all cells)
        int prevSurface = Integer.MIN_VALUE;
        int fillAdded = 0;

        // Sort cells by station for monotonic surface check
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

            if (prevSurface != Integer.MIN_VALUE && Math.abs(surfaceY - prevSurface) > 1)
                throw new Problem("approach_step", c);
            prevSurface = surfaceY;

            if (deckCells.contains(c)) {
                // Shared deck column: skip approach writes (XYZ ownership)
                lastReused += Math.max(0, delta);
                continue;
            }

            Integer abutTop = abutCells.contains(c) ? abutTops.get(c) : null;
            CellClass kind = BridgeApproachAnalysis.classifyJoin(groundBlockY, W, delta, abutTop);

            if (kind == CellClass.CUT || delta < 0 && kind != CellClass.OWNED_BY_ABUT)
                throw new Problem("approach_cut", c);
            if (kind == CellClass.ABUT_CONFLICT)
                throw new Problem("abut_conflict", c);
            if (kind == CellClass.UNSAFE)
                throw new Problem("approach", c);

            if (kind == CellClass.OWNED_BY_ABUT) {
                lastReused += BridgeApproachAnalysis.terrainFill(groundBlockY, W);
                surfaceYs.put(c, surfaceY);
                continue;
            }

            int occupied = abutTop == null ? 0
                : BridgeApproachAnalysis.abutOccupiedInFill(groundBlockY, abutTop, W);
            int net = BridgeApproachAnalysis.netFill(groundBlockY, abutTop, W);

            // Clearance: [W, W+CLEARANCE) must be free of non-owned solids
            for (int y = W; y < W + BridgeApproachAnalysis.CLEARANCE; y++) {
                budget.read(c);
                String k = Terrain.key(c.x(), y, c.z());
                if (occupancy.containsKey(k)) throw new Problem("clearance", c);
                Sample s = site.probe(c, y);
                if (s.kind() == Kind.UNAVAILABLE) throw new Problem("chunk", c);
                if (s.kind() != Kind.AIR) throw new Problem("clearance", c);
            }

            // Fill from continuous support: max(ground+1, abutTop) up to surfaceY
            int fillLo = groundBlockY + 1 + occupied;
            if (abutTop != null && abutTop > fillLo) fillLo = Math.max(fillLo, abutTop);
            // Only net new blocks above structure
            int fillHi = surfaceY; // exclusive of surface; fill is [fillLo, surfaceY)
            if (fillLo > surfaceY) fillLo = surfaceY;

            if (net > 0 && kind == CellClass.FILL) {
                int expected = 0;
                for (int y = fillLo; y < surfaceY; y++) {
                    String k = Terrain.key(c.x(), y, c.z());
                    if (occupancy.containsKey(k)) {
                        lastReused++;
                        continue;
                    }
                    budget.read(c);
                    Sample s = site.probe(c, y);
                    if (s.kind() == Kind.UNAVAILABLE) throw new Problem("chunk", c);
                    if (s.kind() == Kind.WATER_SOURCE || s.kind() == Kind.FLOWING_WATER)
                        throw new Problem("pier_water", c);
                    if (s.kind() == Kind.PROTECTED) throw new Problem("pier_blocked", c);
                    if (s.kind() != Kind.AIR) throw new Problem("pier_blocked", c); // no excavation
                    site.checkReachable(c.x(), c.z(), y);
                    site.checkColumn(c.x(), c.z(), y, y + 1);
                    if (writes.size() + 1 > MAX_WRITES) throw new Problem("budget", c);
                    writes.add(new Write(c.x(), y, c.z(), fillMat));
                    occupancy.put(k, Role.APPROACH_FILL);
                    fillKeys.add(k);
                    expected++;
                    fillAdded++;
                }
                if (expected != net && abutTop == null) {
                    // Without abut, net should match air span; with abut, occupancy may differ
                }
            } else if (abutTop != null) {
                lastReused += occupied;
            }

            // Surface at W-1
            String sk = Terrain.key(c.x(), surfaceY, c.z());
            if (occupancy.containsKey(sk)) {
                lastReused++;
                surfaceYs.put(c, surfaceY);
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
                    // Replace only restorable ground — Land.checkColumn/reachable enforce safety
                    try {
                        site.checkReachable(c.x(), c.z(), surfaceY);
                        site.checkColumn(c.x(), c.z(), surfaceY, surfaceY + 1);
                    } catch (IllegalArgumentException e) {
                        throw new Problem("pier_blocked", c);
                    }
                    if (writes.size() + 1 > MAX_WRITES) throw new Problem("budget", c);
                    writes.add(new Write(c.x(), surfaceY, c.z(), surfaceMat));
                    occupancy.put(sk, Role.APPROACH_SURFACE);
                    surfaceKeys.add(sk);
                    lastPave++;
                } else {
                    lastReused++;
                }
            } else if (surfaceSample.kind() == Kind.AIR) {
                site.checkReachable(c.x(), c.z(), surfaceY);
                site.checkColumn(c.x(), c.z(), surfaceY, surfaceY + 1);
                if (writes.size() + 1 > MAX_WRITES) throw new Problem("budget", c);
                writes.add(new Write(c.x(), surfaceY, c.z(), surfaceMat));
                occupancy.put(sk, Role.APPROACH_SURFACE);
                surfaceKeys.add(sk);
                fillAdded++; // surface counts as construct write; track separately via keys
            } else {
                throw new Problem("pier_blocked", c);
            }
            surfaceYs.put(c, surfaceY);
            evidence.append(c).append('@').append(W).append(';');
        }
        return fillAdded;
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

    private static int resolveTarget(Design d, ApproachSpec spec, Set<Cell> cells,
                                     Map<Cell, Ground> ground) {
        if (spec.targetMode() == ApproachTargetMode.MANUAL)
            return (int) Math.round(spec.targetElevation());
        var ys = new ArrayList<Integer>();
        for (Cell c : cells) {
            Ground g = ground.get(c);
            if (g != null) ys.add(g.y() + 1);
        }
        if (ys.isEmpty()) throw new IllegalArgumentException("no_ground");
        Collections.sort(ys);
        return ys.get(ys.size() / 2);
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
}
