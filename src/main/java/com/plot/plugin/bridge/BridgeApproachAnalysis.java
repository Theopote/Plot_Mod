package com.plot.plugin.bridge;

import com.plot.core.terrain.EngineeringTerrainService;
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
 * Read-only approach terrain analysis (Phase 1.3A.3.1). Counts only — never writes AIR or
 * construct plan cells. Sampling uses existing {@link Land} / {@link ProbeBudget} caps.
 */
final class BridgeApproachAnalysis {
    static final int MAX_DEPTH = BridgeSupports.MAX_DEPTH;
    /** Soft slope warn threshold (rise/run); does not auto-extend length. */
    static final double STEEP_SLOPE = 0.5;

    private BridgeApproachAnalysis() {}

    enum CellClass { NONE, FILL, CUT, ABUT_CONFLICT, UNSAFE }

    record CellDiff(Cell cell, CellClass kind, int groundY, int surfaceY) {}

    /**
     * Stamp for cache invalidation: bridge id, revision, alignment, approach params,
     * world/dimension key fragment, sample digest.
     */
    record Stamp(UUID bridgeId, long revision, Alignment alignment, ApproachSpec approach,
                 String worldKey, String digest) {}

    record Result(Stamp stamp, BridgeApproach.Footprint footprint, int targetY, double slope,
                  boolean steep, int fill, int cut, int none, int abutConflict, int unsafe,
                  List<CellDiff> diffs, Map<Cell, Ground> ground, String issue) {
        boolean ok() { return issue == null; }
    }

    static Result analyze(Design d, Land site, String worldKey, Set<Cell> abutCells) {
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
        Set<Cell> cells = BridgeApproach.allCells(foot);
        if (cells.isEmpty()) return empty(d, worldKey, "approach");
        ApproachSpec spec = d.section().approach();
        var budget = new ProbeBudget();
        var ground = new LinkedHashMap<Cell, Ground>();
        StringBuilder evidence = new StringBuilder("approach-1.3a31|");
        try {
            for (Cell c : cells) {
                budget.column(c);
                int seedY = (int) Math.floor(d.elevation());
                var found = EngineeringTerrainService.findEngineeringGroundY(seedY, seedY - MAX_DEPTH, y -> {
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
                if (found.isEmpty()) throw new Problem("no_ground", c);
                evidence.append(c).append('@').append(found.getAsInt()).append(';');
            }
        } catch (Problem p) {
            return fail(d, worldKey, foot, p.getMessage());
        } catch (IllegalArgumentException e) {
            return fail(d, worldKey, foot, e.getMessage());
        }

        int deckY = (int) Math.floor(d.elevation());
        int targetY;
        try {
            targetY = resolveTarget(d, spec, foot, ground);
        } catch (IllegalArgumentException e) {
            return fail(d, worldKey, foot, e.getMessage());
        }
        double run = Math.max(1, spec.length());
        double slope = Math.abs(targetY - deckY) / run;
        boolean steep = slope > STEEP_SLOPE;

        var diffs = new ArrayList<CellDiff>();
        int fill = 0, cut = 0, none = 0, conflict = 0, unsafe = 0;
        Set<Cell> abut = abutCells == null ? Set.of() : abutCells;
        for (Cell c : cells) {
            Ground g = ground.get(c);
            if (g == null) {
                diffs.add(new CellDiff(c, CellClass.UNSAFE, Integer.MIN_VALUE, deckY));
                unsafe++;
                continue;
            }
            if (abut.contains(c)) {
                diffs.add(new CellDiff(c, CellClass.ABUT_CONFLICT, g.y(), deckY));
                conflict++;
                continue;
            }
            int surface = walkSurfaceY(c, foot, deckY, targetY, spec.length(), d);
            int gy = g.y();
            if (gy == surface) {
                diffs.add(new CellDiff(c, CellClass.NONE, gy, surface));
                none++;
            } else if (gy < surface) {
                diffs.add(new CellDiff(c, CellClass.FILL, gy, surface));
                fill++;
            } else {
                diffs.add(new CellDiff(c, CellClass.CUT, gy, surface));
                cut++;
            }
        }
        String digest = UUID.nameUUIDFromBytes(evidence.append('|').append(targetY).append('|')
            .append(fill).append('/').append(cut).toString().getBytes(StandardCharsets.UTF_8)).toString();
        Stamp stamp = stamp(d, worldKey, digest);
        return new Result(stamp, foot, targetY, slope, steep, fill, cut, none, conflict, unsafe,
            List.copyOf(diffs), Map.copyOf(ground), null);
    }

    /** Integer stepped surface along landward distance from deck end toward target. */
    static int walkSurfaceY(Cell c, BridgeApproach.Footprint foot, int deckY, int targetY,
                            int length, Design d) {
        double t = landwardT(c, foot, d, length);
        double y = deckY + t * (targetY - deckY);
        return (int) Math.round(y);
    }

    private static double landwardT(Cell c, BridgeApproach.Footprint foot, Design d, int length) {
        Alignment a = d.alignment();
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        boolean inStart = foot.start().contains(c);
        boolean atNorm = inStart ? !swap : swap;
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
        return Math.min(1, Math.max(0, proj / Math.max(1, length)));
    }

    private static int resolveTarget(Design d, ApproachSpec spec, BridgeApproach.Footprint foot,
                                     Map<Cell, Ground> ground) {
        if (spec.targetMode() == ApproachTargetMode.MANUAL)
            return (int) Math.round(spec.targetElevation());
        // AUTO_TERRAIN: robust stats on the outer transverse end-band (not single center).
        Set<Cell> outer = outerBand(foot, d, spec.length());
        if (outer.isEmpty()) outer = BridgeApproach.allCells(foot);
        var ys = new ArrayList<Integer>();
        for (Cell c : outer) {
            Ground g = ground.get(c);
            if (g != null) ys.add(g.y());
        }
        if (ys.isEmpty()) throw new IllegalArgumentException("no_ground");
        Collections.sort(ys);
        return ys.get(ys.size() / 2); // median
    }

    private static Set<Cell> outerBand(BridgeApproach.Footprint foot, Design d, int length) {
        Alignment a = d.alignment();
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        var outer = new LinkedHashSet<Cell>();
        for (boolean startSide : new boolean[]{true, false}) {
            Set<Cell> side = startSide ? foot.start() : foot.end();
            if (side.isEmpty()) continue;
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
            for (Cell c : side) {
                double proj = (c.x() + 0.5 - mx) * ox + (c.z() + 0.5 - mz) * oz;
                if (proj >= threshold) outer.add(c);
            }
        }
        return outer;
    }

    static Stamp stamp(Design d, String worldKey, String digest) {
        return new Stamp(d.id(), d.revision(), d.alignment(), d.section().approach(),
            worldKey == null ? "" : worldKey, digest == null ? "" : digest);
    }

    static boolean matches(Result cached, Design d, String worldKey) {
        if (cached == null || cached.stamp() == null) return false;
        Stamp s = cached.stamp();
        ApproachSpec ap = d.section().approach();
        return Objects.equals(s.bridgeId(), d.id())
            && s.revision() == d.revision()
            && Objects.equals(s.alignment(), d.alignment())
            && Objects.equals(s.approach(), ap)
            && Objects.equals(s.worldKey(), worldKey == null ? "" : worldKey);
    }

    private static Result empty(Design d, String worldKey, String issue) {
        return new Result(stamp(d, worldKey, ""), BridgeApproach.Footprint.empty(), 0, 0, false,
            0, 0, 0, 0, 0, List.of(), Map.of(), issue);
    }

    private static Result fail(Design d, String worldKey, BridgeApproach.Footprint foot, String issue) {
        return new Result(stamp(d, worldKey, ""), foot, 0, 0, false,
            0, 0, 0, 0, 0, List.of(), Map.of(), issue);
    }
}
