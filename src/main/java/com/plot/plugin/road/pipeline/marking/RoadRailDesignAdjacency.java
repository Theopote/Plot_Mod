package com.plot.plugin.road.pipeline.marking;

import com.plot.core.command.BlockRecord;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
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
    private final Map<BlockPos, Set<Integer>> exactDesignRunsByPos = new HashMap<>();
    private final Set<Long> rails;
    private final RoadGenerationResult result;
    private final Set<Long> solidCells;
    private final Map<String, RoadRailConnectivityValidator.SupportKind> supportCache = new HashMap<>();
    private final boolean authored;

    RoadRailDesignAdjacency(List<List<BlockPos>> runs, Set<Long> rails) {
        this(runs, rails, null, null);
    }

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
        this.rails = rails != null ? rails : Set.of();
        this.result = result;
        this.solidCells = solidCells;
        this.authored = runs != null && !runs.isEmpty();
        if (!authored) {
            return;
        }
        for (int runIndex = 0; runIndex < runs.size(); runIndex++) {
            List<BlockPos> run = runs.get(runIndex);
            if (run == null) {
                continue;
            }
            for (BlockPos pos : run) {
                if (pos != null) {
                    exactDesignRunsByPos
                        .computeIfAbsent(pos.toImmutable(), ignored -> new HashSet<>())
                        .add(runIndex);
                }
            }
        }
        for (int runIndex = 0; runIndex < runs.size(); runIndex++) {
            List<BlockPos> run = runs.get(runIndex);
            if (run == null) {
                continue;
            }
            for (int i = 1; i < run.size(); i++) {
                BlockPos a = resolveLanding(runIndex, run.get(i - 1));
                BlockPos b = resolveLanding(runIndex, run.get(i));
                if (a == null || b == null || Math.abs(a.getY() - b.getY()) > 1
                        || Math.abs(a.getX() - b.getX()) + Math.abs(a.getZ() - b.getZ()) != 1) {
                    continue;
                }
                neighbors.computeIfAbsent(a, ignored -> new HashSet<>()).add(b);
                neighbors.computeIfAbsent(b, ignored -> new HashSet<>()).add(a);
            }
        }
    }

    RoadRailShapeResolver.RailNeighbors neighborsAt(BlockPos pos, Set<Long> railCells) {
        if (!authored) {
            return RoadRailPlacementPass.neighborsAt(pos, railCells);
        }
        int[] elevations = new int[4];
        boolean[] present = new boolean[4];
        for (BlockPos neighbor : neighbors.getOrDefault(pos, Set.of())) {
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
        for (BlockPos candidate : List.of(exact.up(), exact.down())) {
            if (!rails.contains(candidate.asLong())) {
                continue;
            }
            if (isClaimedExactByOtherRun(candidate, runIndex)) {
                continue;
            }
            if (isAuthorizedBedRemap(exact, candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private boolean isClaimedExactByOtherRun(BlockPos candidate, int runIndex) {
        Set<Integer> owners = exactDesignRunsByPos.get(candidate);
        if (owners == null || owners.isEmpty()) {
            return false;
        }
        for (int owner : owners) {
            if (owner != runIndex) {
                return true;
            }
        }
        return false;
    }

    private boolean isAuthorizedBedRemap(BlockPos designPos, BlockPos candidate) {
        BlockPos designBed = designPos.down();
        BlockPos candidateBed = candidate.down();
        if (result != null && result.expectedRoadSurfaces != null && !result.expectedRoadSurfaces.isEmpty()) {
            ExpectedRoadSurface candidateSurface = lookupExpectedSurface(result, candidateBed);
            if (candidateSurface == null || !candidateSurface.isCarriageway()) {
                return false;
            }
            ExpectedRoadSurface designSurface = lookupExpectedSurface(result, designBed);
            if (designSurface != null && designSurface.isCarriageway()) {
                return false;
            }
            return hasValidSupportIfKnown(candidateBed);
        }
        if (solidCells != null) {
            return solidCells.contains(candidateBed.asLong());
        }
        if (result != null && result.placementRecords != null && !result.placementRecords.isEmpty()) {
            BlockRecord bedRecord = result.placementRecords.get(candidateBed);
            if (bedRecord == null || bedRecord.newBlockId == null) {
                return false;
            }
            return RoadRailConnectivityValidator.classifySupport(bedRecord.newBlockId, supportCache)
                == RoadRailConnectivityValidator.SupportKind.SOLID;
        }
        return false;
    }

    private boolean hasValidSupportIfKnown(BlockPos candidateBed) {
        if (solidCells != null) {
            if (solidCells.contains(candidateBed.asLong())) {
                return true;
            }
            return result == null
                || result.placementRecords == null
                || !result.placementRecords.containsKey(candidateBed);
        }
        if (result != null && result.placementRecords != null) {
            BlockRecord bedRecord = result.placementRecords.get(candidateBed);
            if (bedRecord != null && bedRecord.newBlockId != null) {
                return RoadRailConnectivityValidator.classifySupport(bedRecord.newBlockId, supportCache)
                    == RoadRailConnectivityValidator.SupportKind.SOLID;
            }
        }
        return true;
    }

    private static ExpectedRoadSurface lookupExpectedSurface(RoadGenerationResult result, BlockPos pos) {
        ExpectedRoadSurface surface = result.expectedRoadSurfaces.get(pos);
        return surface != null ? surface : result.expectedRoadSurfaces.get(pos.toImmutable());
    }
}
