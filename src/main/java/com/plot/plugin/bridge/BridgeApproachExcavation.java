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

    record ClearVoxel(int x, int y, int z, String state) {
        String key() { return x + "," + y + "," + z; }
    }

    /**
     * Immutable per-column excavation evidence.
     *
     * @param surfaceBaseline   pave cell W−1 original state
     * @param foundationBaseline support cell W−2 original state (null if world bottom)
     * @param neighborBaselines adjacency samples used at admission (fluid/gravity risk)
     */
    record ColumnEvidence(Cell cell, int groundY, int walkY, int surfaceY, int foundationY, int cutDepth,
                          List<ClearVoxel> clears,
                          String surfaceBaseline, String foundationBaseline,
                          List<ClearVoxel> neighborBaselines,
                          Verdict verdict, String reason) {
        ColumnEvidence {
            clears = List.copyOf(clears);
            neighborBaselines = neighborBaselines == null ? List.of() : List.copyOf(neighborBaselines);
        }

        /** Failure / conflict path without neighbor snapshots. */
        ColumnEvidence(Cell cell, int groundY, int walkY, int surfaceY, int foundationY, int cutDepth,
                       List<ClearVoxel> clears, String surfaceBaseline, String foundationBaseline,
                       Verdict verdict, String reason) {
            this(cell, groundY, walkY, surfaceY, foundationY, cutDepth, clears,
                surfaceBaseline, foundationBaseline, List.of(), verdict, reason);
        }

        List<String> clearKeys() {
            var keys = new ArrayList<String>(clears.size());
            for (ClearVoxel v : clears) keys.add(v.key());
            return keys;
        }

        /** Compat alias used by older tests. */
        String surfaceSupportState() { return surfaceBaseline; }
    }

    record Summary(int demandBlocks, int safeBlocks, int overDepthBlocks, int unsafeBlocks,
                   int conflictColumns, List<ColumnEvidence> columns) {
        Summary {
            columns = List.copyOf(columns);
        }

        static Summary none() {
            return new Summary(0, 0, 0, 0, 0, List.of());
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
        int surfaceY = walkY - 1;
        return new ColumnEvidence(c, groundY, walkY, surfaceY, surfaceY - 1, depth,
            List.of(), null, null, Verdict.STRUCTURE_CONFLICT,
            reason == null ? "structure" : reason);
    }

    /** Local ground-scan refuse (protected / fluid / no engineering ground). */
    static ColumnEvidence localUnsafe(Cell c, int groundY, int walkY, String reason) {
        // The scan stopped at an obstacle. Its height is diagnostic, not verified ground.
        int depth = 0;
        int surfaceY = walkY - 1;
        return new ColumnEvidence(c, groundY, walkY, surfaceY, surfaceY - 1, depth,
            List.of(), null, null, Verdict.UNSAFE, reason == null ? "excavation_protected" : reason);
    }

    /**
     * Assess a CUT column. Uses shared {@link ProbeBudget}; never mutates the world.
     * Over-depth rejects without probing the clear interval.
     */
    static ColumnEvidence assessCut(Cell c, int groundY, int walkY, Land site, ProbeBudget budget) {
        int surfaceY = walkY - 1;
        int foundationY = surfaceY - 1;
        int depth = cutDepth(groundY, walkY);
        if (depth > MAX_EXCAVATION_DEPTH) {
            return new ColumnEvidence(c, groundY, walkY, surfaceY, foundationY, depth,
                List.of(), null, null, Verdict.OVER_DEPTH, "excavation_depth");
        }
        var ys = clearYs(groundY, walkY);
        var clears = snapshotClears(c, ys, site, budget);
        if (clears.failReason() != null) {
            return new ColumnEvidence(c, groundY, walkY, surfaceY, foundationY, depth,
                clears.voxels(), null, null, Verdict.UNSAFE, clears.failReason());
        }

        // Reachability for every clear XYZ.
        for (ClearVoxel v : clears.voxels()) {
            try {
                site.checkReachable(v.x(), v.z(), v.y());
            } catch (RuntimeException e) {
                rethrowGlobalAbort(e);
                return new ColumnEvidence(c, groundY, walkY, surfaceY, foundationY, depth,
                    clears.voxels(), null, null, Verdict.UNSAFE, "excavation_reach");
            }
        }

        // Surface baseline W−1 (pave).
        if (budget != null) budget.read(c);
        Sample surface;
        try {
            site.checkReachable(c.x(), c.z(), surfaceY);
            surface = site.probeExcavation(c, surfaceY);
        } catch (RuntimeException e) {
            rethrowGlobalAbort(e);
            return new ColumnEvidence(c, groundY, walkY, surfaceY, foundationY, depth,
                clears.voxels(), null, null, Verdict.UNSAFE, "excavation_reach");
        }
        if (surface.kind() == Kind.UNAVAILABLE)
            return new ColumnEvidence(c, groundY, walkY, surfaceY, foundationY, depth,
                clears.voxels(), null, null, Verdict.UNSAFE, "chunk");
        if (!excavationClearable(site, c, surfaceY, surface))
            return new ColumnEvidence(c, groundY, walkY, surfaceY, foundationY, depth,
                clears.voxels(), surface.state(), null, Verdict.UNSAFE, "excavation_support");

        // Foundation W−2 — continuous support under pave (respect world bottom via UNAVAILABLE).
        if (budget != null) budget.read(c);
        Sample foundation;
        try {
            site.checkReachable(c.x(), c.z(), foundationY);
            foundation = site.probeExcavation(c, foundationY);
        } catch (RuntimeException e) {
            rethrowGlobalAbort(e);
            return new ColumnEvidence(c, groundY, walkY, surfaceY, foundationY, depth,
                clears.voxels(), surface.state(), null, Verdict.UNSAFE, "excavation_reach");
        }
        if (foundation.kind() == Kind.UNAVAILABLE)
            return new ColumnEvidence(c, groundY, walkY, surfaceY, foundationY, depth,
                clears.voxels(), surface.state(), null, Verdict.UNSAFE, "chunk");
        if (foundation.kind() == Kind.AIR
            || foundation.kind() == Kind.WATER_SOURCE
            || foundation.kind() == Kind.FLOWING_WATER
            || !excavationClearable(site, c, foundationY, foundation))
            return new ColumnEvidence(c, groundY, walkY, surfaceY, foundationY, depth,
                clears.voxels(), surface.state(), foundation.state(),
                Verdict.UNSAFE, "excavation_foundation");

        NeighborScan neighbors = scanNeighbors(c, groundY, ys, site, budget);
        if (neighbors.reason() != null)
            return new ColumnEvidence(c, groundY, walkY, surfaceY, foundationY, depth,
                clears.voxels(), surface.state(), foundation.state(), neighbors.baselines(),
                Verdict.UNSAFE, neighbors.reason());

        return new ColumnEvidence(c, groundY, walkY, surfaceY, foundationY, depth,
            clears.voxels(), surface.state(), foundation.state(), neighbors.baselines(),
            Verdict.SAFE, null);
    }

    private record Snap(List<ClearVoxel> voxels, String failReason) {}

    private static Snap snapshotClears(Cell c, List<Integer> ys, Land site, ProbeBudget budget) {
        var voxels = new ArrayList<ClearVoxel>(ys.size());
        String fail = null;
        for (int y : ys) {
            if (budget != null) budget.read(c);
            Sample s = site.probeExcavation(c, y);
            if (s.kind() == Kind.UNAVAILABLE) {
                fail = "chunk";
                break;
            }
            if (s.kind() == Kind.WATER_SOURCE || s.kind() == Kind.FLOWING_WATER
                || fluidishId(s.state()) || lavaId(s.state())) {
                fail = "excavation_fluid";
                break;
            }
            if (s.kind() == Kind.AIR) {
                fail = "excavation_cavity";
                break;
            }
            if (!excavationClearable(site, c, y, s)) {
                fail = s.kind() == Kind.PROTECTED ? "excavation_protected" : "excavation_material";
                break;
            }
            String state = s.state() == null ? "" : s.state();
            voxels.add(new ClearVoxel(c.x(), y, c.z(), state));
        }
        return new Snap(voxels, fail);
    }

    /**
     * Sample-level clearable (Land / tests). When site is BridgeSite, uses shared production
     * {@link BridgeSite#excavationClearable(net.minecraft.block.BlockState, net.minecraft.world.World, net.minecraft.util.math.BlockPos)}.
     */
    static boolean excavationClearable(Land site, Cell c, int y, Sample s) {
        if (s == null || s.kind() == Kind.UNAVAILABLE) return false;
        if (s.admission() != null) return s.admission().clearable();
        if (s.kind() != Kind.SUPPORT_GROUND) return false;
        return !exactGravityId(s.state()) && !fluidishId(s.state());
    }

    /**
     * Neighbor / edge gravity-fluid risk. Returns reason code or null if clear.
     */
    static String neighborRisk(Cell c, int groundY, List<Integer> ys, Land site, ProbeBudget budget) {
        return scanNeighbors(c, groundY, ys, site, budget).reason();
    }

    private record NeighborScan(String reason, List<ClearVoxel> baselines) {}

    /** Probe adjacency used at admit; snapshots baselines for formal plan reuse. */
    private static NeighborScan scanNeighbors(Cell c, int groundY, List<Integer> ys, Land site,
                                              ProbeBudget budget) {
        var baselines = new ArrayList<ClearVoxel>();
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        // Paving S can also dislodge attachments, so include all horizontal faces at S.
        for (int y = ys.isEmpty() ? groundY : ys.getFirst() - 1; y <= groundY; y++) {
            for (int[] d : dirs) {
                Cell n = new Cell(c.x() + d[0], c.z() + d[1]);
                String reason = probeNeighborHazard(n, y, site, budget, baselines);
                if (reason != null) return new NeighborScan(reason, baselines);
            }
        }
        String above = probeNeighborHazard(c, groundY + 1, site, budget, baselines);
        if (above != null) return new NeighborScan(above, baselines);

        for (int[] d : dirs) {
            Cell n = new Cell(c.x() + d[0], c.z() + d[1]);
            String edge = probeNeighborHazard(n, groundY + 1, site, budget, baselines);
            if (edge != null) return new NeighborScan(edge, baselines);
        }
        return new NeighborScan(null, baselines);
    }

    private static void rethrowGlobalAbort(RuntimeException e) {
        if (e instanceof BridgeSupports.Problem p && ("chunk".equals(p.getMessage()) || "bounds".equals(p.getMessage()))) {
            throw p;
        }
    }

    private static String probeNeighborHazard(Cell n, int y, Land site, ProbeBudget budget,
                                              List<ClearVoxel> baselines) {
        if (budget != null) budget.read(n);
        Sample s = site.probeExcavation(n, y);
        if (s.kind() == Kind.UNAVAILABLE) return "chunk";
        baselines.add(new ClearVoxel(n.x(), y, n.z(), s.state() == null ? "" : s.state()));
        return neighborHazardReason(site, n, y, s);
    }

    static String neighborHazardReason(Land site, Cell c, int y, Sample s) {
        if (s.admission() != null) return s.admission().neighborHazard();
        if (s.kind() == Kind.WATER_SOURCE || s.kind() == Kind.FLOWING_WATER) return "excavation_fluid";
        if (s.kind() == Kind.PROTECTED && (fluidishId(s.state()) || lavaId(s.state())))
            return "excavation_fluid";
        if (exactGravityId(s.state())) return "excavation_gravity";
        return null;
    }

    /** Exact gravity block ids — never match sandstone via contains("sand"). */
    static boolean exactGravityId(String state) {
        String id = blockId(state);
        if (id.isEmpty()) return false;
        return id.equals("sand") || id.equals("red_sand") || id.equals("gravel")
            || id.endsWith("_concrete_powder")
            || id.equals("anvil") || id.equals("chipped_anvil") || id.equals("damaged_anvil");
    }

    static boolean lavaId(String state) {
        String id = blockId(state);
        return id.equals("lava") || id.contains("lava");
    }

    static boolean fluidishId(String state) {
        if (state == null || state.isBlank()) return false;
        String s = state.toLowerCase(Locale.ROOT);
        return s.contains("waterlogged=true") || s.contains("lava")
            || s.contains("water[") || s.endsWith(":water");
    }

    private static String blockId(String state) {
        if (state == null || state.isBlank()) return "";
        String s = state.toLowerCase(Locale.ROOT);
        int colon = s.indexOf(':');
        if (colon >= 0) s = s.substring(colon + 1);
        int bracket = s.indexOf('[');
        if (bracket >= 0) s = s.substring(0, bracket);
        return s;
    }

    /** @deprecated use {@link #exactGravityId(String)} */
    @Deprecated
    static boolean gravityMaterial(String state) {
        return exactGravityId(state);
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

    /** Stable digest fragment for stamp (ordered clears + baselines + verdict). */
    static String digestFragment(Summary summary) {
        if (summary == null || summary.columns().isEmpty()) return "excav0";
        var cols = new ArrayList<>(summary.columns());
        cols.sort(Comparator
            .comparingInt((ColumnEvidence e) -> e.cell().x())
            .thenComparingInt(e -> e.cell().z()));
        StringBuilder sb = new StringBuilder();
        for (ColumnEvidence e : cols) {
            sb.append(e.cell().x()).append(',').append(e.cell().z()).append(':')
                .append(e.verdict()).append('/').append(e.reason() == null ? "-" : e.reason())
                .append('|').append(e.surfaceBaseline() == null ? "-" : e.surfaceBaseline())
                .append('|').append(e.foundationBaseline() == null ? "-" : e.foundationBaseline());
            for (ClearVoxel v : e.clears())
                sb.append('#').append(v.key()).append('=').append(v.state());
            sb.append(';');
        }
        return sb.toString();
    }
}
