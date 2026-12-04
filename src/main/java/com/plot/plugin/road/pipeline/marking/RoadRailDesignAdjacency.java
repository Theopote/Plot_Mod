package com.plot.plugin.road.pipeline.marking;

import com.plot.plugin.road.solid.RoadGenerationResult;
import net.minecraft.util.math.BlockPos;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Design-run adjacency and authoritative landing resolution (RFA01).
 * Shared by {@link RoadRailPlacementPass} and {@link RoadRailConnectivityValidator} so
 * Y±1 elevation remaps are only accepted when backed by authorized rail-bed evidence and
 * never steal an adjacent or stacked railway's rail voxel.
 */
final class RoadRailDesignAdjacency {
    private final Map<BlockPos, Set<BlockPos>> neighbors = new HashMap<>();
    private final Set<BlockPos> authoredLandedPositions = new HashSet<>();
    private final RailDesignIndex designIndex;
    private final List<List<BlockPos>> runs;
    private final Set<Long> rails;
    private final RoadGenerationResult result;
    private final Set<Long> solidCells;
    private final Map<String, RoadRailConnectivityValidator.SupportKind> supportCache = new HashMap<>();
    private final boolean authored;

    RoadRailDesignAdjacency(RoadGenerationResult result, Set<Long> rails) {
        this(result != null ? result.expectedRailRuns : null, rails, result, null);
    }

    RoadRailDesignAdjacency(RoadGenerationResult result, Set<Long> rails, Set<Long> solidCells) {
        this(result != null ? result.expectedRailRuns : null, rails, result, solidCells);
    }

    private RoadRailDesignAdjacency(
            List<List<BlockPos>> runs,
            Set<Long> rails,
            RoadGenerationResult result,
            Set<Long> solidCells) {
        this.runs = runs != null ? runs : List.of();
        this.rails = rails != null ? rails : Set.of();
        this.result = result;
        this.solidCells = solidCells;
        this.designIndex = result != null ? result.railDesignIndex() : RailDesignIndex.empty();
        this.authored = runs != null && !runs.isEmpty();
        if (!authored) {
            return;
        }
        for (int runIndex = 0; runIndex < runs.size(); runIndex++) {
            List<BlockPos> run = runs.get(runIndex);
            if (run == null || run.isEmpty()) {
                continue;
            }
            BlockPos prev = resolveLanding(runIndex, run.getFirst());
            if (prev != null) {
                authoredLandedPositions.add(prev);
            }
            for (int i = 1; i < run.size(); i++) {
                BlockPos curr = resolveLanding(runIndex, run.get(i));
                if (curr != null) {
                    authoredLandedPositions.add(curr);
                }
                if (prev != null && curr != null
                        && Math.abs(prev.getY() - curr.getY()) <= 1
                        && Math.abs(prev.getX() - curr.getX()) + Math.abs(prev.getZ() - curr.getZ()) == 1) {
                    neighbors.computeIfAbsent(prev, ignored -> new HashSet<>()).add(curr);
                    neighbors.computeIfAbsent(curr, ignored -> new HashSet<>()).add(prev);
                }
                prev = curr;
            }
        }
    }

    RoadRailShapeResolver.RailNeighbors neighborsAt(BlockPos pos, Set<Long> railCells) {
        if (!authored) {
            return RoadRailPlacementPass.neighborsAt(pos, railCells);
        }
        Set<BlockPos> designed = neighbors.get(pos);
        if (designed == null || designed.isEmpty()) {
            // RFB02: Only explicitly authorized junction rails not listed in edge expectedRailRuns
            // may fall back to physical neighbors. Broken design runs and unauthorized extra rails
            // stay isolated so independent railways are never force-connected and defects surface.
            if (!authoredLandedPositions.contains(pos)
                    && designIndex.isValidAuthorizedJunctionRailRecord(result, pos)) {
                return RoadRailPlacementPass.neighborsAt(pos, railCells);
            }
            return new RoadRailShapeResolver.RailNeighbors(false, false, false, false, 0, 0, 0, 0);
        }
        int[] elevations = new int[4];
        boolean[] present = new boolean[4];
        for (BlockPos neighbor : designed) {
            int dx = neighbor.getX() - pos.getX();
            int dz = neighbor.getZ() - pos.getZ();
            int direction = dz < 0 ? 0 : dz > 0 ? 1 : dx > 0 ? 2 : 3;
            int dy = neighbor.getY() - pos.getY();
            if (!present[direction] || Math.abs(dy) < Math.abs(elevations[direction])) {
                present[direction] = true;
                elevations[direction] = dy;
            }
        }
        return new RoadRailShapeResolver.RailNeighbors(present[0], present[1], present[2], present[3],
            elevations[0], elevations[1], elevations[2], elevations[3]);
    }

    /**
     * RFA01: Resolve a design rail voxel to its surviving rail position.
     * Exact match ({@code dy == 0}) is always accepted; {@code dy == ±1} remap is only
     * accepted when not claimed as an exact cell by another design run and backed by
     * authorized rail-bed evidence at {@code candidate.down()}.
     */
    BlockPos resolveLanding(int runIndex, BlockPos pos) {
        if (pos == null) {
            return null;
        }
        BlockPos exact = pos.toImmutable();
        if (rails.contains(exact.asLong())) {
            return exact;
        }
        String railOwner = result != null ? result.expectedRailRunEdgeId(runIndex) : "";
        for (BlockPos candidate : List.of(exact.up(), exact.down())) {
            if (!rails.contains(candidate.asLong())) {
                continue;
            }
            boolean sharedEndpoint = designIndex.isSharedEndpointJoin(result, exact, candidate, runIndex);
            if (designIndex.isClaimedExactByOtherRun(candidate, runIndex) && !sharedEndpoint) {
                continue;
            }
            if (designIndex.isAuthorizedBedRemap(
                    result, exact, candidate, railOwner, sharedEndpoint, solidCells, supportCache)) {
                return candidate;
            }
        }
        return null;
    }
}
