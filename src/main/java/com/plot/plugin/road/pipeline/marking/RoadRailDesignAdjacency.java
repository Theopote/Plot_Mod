package com.plot.plugin.road.pipeline.marking;

import net.minecraft.util.math.BlockPos;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Design-run adjacency, resolved onto surviving rail elevations once per pass. */
final class RoadRailDesignAdjacency {
    private final Map<BlockPos, Set<BlockPos>> neighbors = new HashMap<>();
    private final boolean authored;

    RoadRailDesignAdjacency(List<List<BlockPos>> runs, Set<Long> rails) {
        authored = runs != null && !runs.isEmpty();
        if (!authored) {
            return;
        }
        for (List<BlockPos> run : runs) {
            for (int i = 1; i < run.size(); i++) {
                BlockPos a = present(run.get(i - 1), rails);
                BlockPos b = present(run.get(i), rails);
                if (a == null || b == null || Math.abs(a.getY() - b.getY()) > 1
                        || Math.abs(a.getX() - b.getX()) + Math.abs(a.getZ() - b.getZ()) != 1) {
                    continue;
                }
                neighbors.computeIfAbsent(a, ignored -> new HashSet<>()).add(b);
                neighbors.computeIfAbsent(b, ignored -> new HashSet<>()).add(a);
            }
        }
    }

    RoadRailShapeResolver.RailNeighbors neighborsAt(BlockPos pos, Set<Long> rails) {
        if (!authored) {
            return RoadRailPlacementPass.neighborsAt(pos, rails);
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

    private static BlockPos present(BlockPos pos, Set<Long> rails) {
        if (pos == null) {
            return null;
        }
        for (BlockPos candidate : List.of(pos, pos.up(), pos.down())) {
            if (rails.contains(candidate.asLong())) {
                return candidate.toImmutable();
            }
        }
        return null;
    }
}
