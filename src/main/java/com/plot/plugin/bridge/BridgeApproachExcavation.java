package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.BridgeSupports.Kind;
import com.plot.plugin.bridge.BridgeSupports.Land;
import com.plot.plugin.bridge.BridgeSupports.Sample;
import java.util.*;

/**
 * Phase 1.3A.3.2B.1 — read-only limited excavation admission.
 * Clear candidates are closed [W, G]; pave surface S=W-1 is never a clear voxel.
 * Does not write the world or emit Placement Plan AIR.
 */
final class BridgeApproachExcavation {
    /** First-edition fixed depth cap (not a Design slider). */
    static final int MAX_EXCAVATION_DEPTH = 4;

    private BridgeApproachExcavation() {}

    enum Verdict {
        SAFE, OVER_DEPTH, UNSAFE, STRUCTURE_CONFLICT
    }

    record ClearVoxel(int x, int y, int z, String state) {}

    /**
     * Immutable per-column excavation evidence.
     *
     * @param clearKeys XYZ keys {@code x,y,z} for candidates in [W,G]
     */
    record ColumnEvidence(Cell cell, int groundY, int walkY, int surfaceY, int cutDepth,
                          List<ClearVoxel> clears, List<String> clearKeys,
                          String surfaceSupportState, Verdict verdict, String reason) {
        ColumnEvidence {
            clears = List.copyOf(clears);
            clearKeys = List.copyOf(clearKeys);
        }
    }

    record Summary(int demandBlocks, int safeBlocks, int overDepthBlocks, int unsafeBlocks,
                   int conflictColumns, List<ColumnEvidence> columns) {
        Summary {
            columns = List.copyOf(columns);
        }

        static Summary none() {
            return new Summary(0, 0, 0, 0, 0, List.of());
        }

        static Summary merge(Summary a, Summary b) {
            if (a == null || a.columns.isEmpty()) return b == null ? none() : b;
            if (b == null || b.columns.isEmpty()) return a;
            var cols = new ArrayList<ColumnEvidence>(a.columns.size() + b.columns.size());
            cols.addAll(a.columns);
            cols.addAll(b.columns);
            return new Summary(
                a.demandBlocks + b.demandBlocks,
                a.safeBlocks + b.safeBlocks,
                a.overDepthBlocks + b.overDepthBlocks,
                a.unsafeBlocks + b.unsafeBlocks,
                a.conflictColumns + b.conflictColumns,
                cols);
        }
    }

    /** CutDepth = max(0, G - W + 1). */
    static int cutDepth(int groundBlockY, int walkY) {
        return Math.max(0, groundBlockY - walkY + 1);
    }

    /** Candidate clear Ys inclusive [W, G]; empty when no cut. Never includes S=W-1. */
    static List<Integer> clearYs(int groundBlockY, int walkY) {
        int depth = cutDepth(groundBlockY, walkY);
        if (depth <= 0) return List.of();
        var ys = new ArrayList<Integer>(depth);
        for (int y = walkY; y <= groundBlockY; y++) ys.add(y);
        return ys;
    }

    static ColumnEvidence structureConflict(Cell c, int groundY, int walkY, String reason) {
        int depth = cutDepth(groundY, walkY);
        return new ColumnEvidence(c, groundY, walkY, walkY - 1, depth,
            List.of(), List.of(), null, Verdict.STRUCTURE_CONFLICT,
            reason == null ? "structure" : reason);
    }

    /**
     * Assess a CUT column. Probes every candidate in [W,G] and support at S.
     * Uses shared {@link ProbeBudget}; never mutates the world.
     */
    static ColumnEvidence assessCut(Cell c, int groundY, int walkY, Land site, ProbeBudget budget) {
        int surfaceY = walkY - 1;
        int depth = cutDepth(groundY, walkY);
        var ys = clearYs(groundY, walkY);
        if (depth > MAX_EXCAVATION_DEPTH) {
            var clears = snapshotClears(c, ys, site, budget);
            return new ColumnEvidence(c, groundY, walkY, surfaceY, depth,
                clears.voxels(), clears.keys(), clears.surfaceState(),
                Verdict.OVER_DEPTH, "excavation_depth");
        }
        var clears = snapshotClears(c, ys, site, budget);
        if (clears.failReason() != null) {
            return new ColumnEvidence(c, groundY, walkY, surfaceY, depth,
                clears.voxels(), clears.keys(), clears.surfaceState(),
                Verdict.UNSAFE, clears.failReason());
        }
        // Pave surface support: S must remain continuous engineering ground.
        if (budget != null) budget.read(c);
        Sample under = site.probe(c, surfaceY);
        if (under.kind() == Kind.UNAVAILABLE)
            return new ColumnEvidence(c, groundY, walkY, surfaceY, depth,
                clears.voxels(), clears.keys(), null, Verdict.UNSAFE, "chunk");
        if (under.kind() != Kind.SUPPORT_GROUND)
            return new ColumnEvidence(c, groundY, walkY, surfaceY, depth,
                clears.voxels(), clears.keys(), under.state(),
                Verdict.UNSAFE, "excavation_support");
        if (neighborRisk(c, ys, site, budget))
            return new ColumnEvidence(c, groundY, walkY, surfaceY, depth,
                clears.voxels(), clears.keys(), under.state(),
                Verdict.UNSAFE, "excavation_neighbor");
        return new ColumnEvidence(c, groundY, walkY, surfaceY, depth,
            clears.voxels(), clears.keys(), under.state(), Verdict.SAFE, null);
    }

    private record Snap(List<ClearVoxel> voxels, List<String> keys, String surfaceState, String failReason) {}

    private static Snap snapshotClears(Cell c, List<Integer> ys, Land site, ProbeBudget budget) {
        var voxels = new ArrayList<ClearVoxel>(ys.size());
        var keys = new ArrayList<String>(ys.size());
        String fail = null;
        for (int y : ys) {
            if (budget != null) budget.read(c);
            Sample s = site.probe(c, y);
            if (s.kind() == Kind.UNAVAILABLE) {
                fail = "chunk";
                break;
            }
            if (s.kind() == Kind.WATER_SOURCE || s.kind() == Kind.FLOWING_WATER) {
                fail = "pier_water";
                break;
            }
            if (s.kind() == Kind.AIR) {
                fail = "excavation_cavity";
                break;
            }
            if (s.kind() != Kind.SUPPORT_GROUND) {
                fail = "excavation_protected";
                break;
            }
            String state = s.state() == null ? "" : s.state();
            voxels.add(new ClearVoxel(c.x(), y, c.z(), state));
            keys.add(c.x() + "," + y + "," + c.z());
        }
        return new Snap(voxels, keys, null, fail);
    }

    private static boolean neighborRisk(Cell c, List<Integer> ys, Land site, ProbeBudget budget) {
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int y : ys) {
            for (int[] d : dirs) {
                Cell n = new Cell(c.x() + d[0], c.z() + d[1]);
                if (budget != null) budget.read(n);
                Sample s = site.probe(n, y);
                if (s.kind() == Kind.WATER_SOURCE || s.kind() == Kind.FLOWING_WATER) return true;
                if (gravityMaterial(s.state())) return true;
            }
        }
        return false;
    }

    static boolean gravityMaterial(String state) {
        if (state == null || state.isBlank()) return false;
        String s = state.toLowerCase(Locale.ROOT);
        return s.contains("sand") || s.contains("gravel") || s.contains("concrete_powder")
            || s.contains("anvil");
    }

    static Summary summarize(List<ColumnEvidence> columns) {
        int demand = 0, safe = 0, over = 0, unsafe = 0, conflict = 0;
        for (ColumnEvidence e : columns) {
            demand += Math.max(0, e.cutDepth());
            switch (e.verdict()) {
                case SAFE -> safe += e.clears().size();
                case OVER_DEPTH -> over += Math.max(0, e.cutDepth());
                case UNSAFE -> unsafe += Math.max(0, e.cutDepth());
                case STRUCTURE_CONFLICT -> conflict++;
            }
        }
        return new Summary(demand, safe, over, unsafe, conflict, columns);
    }
}
