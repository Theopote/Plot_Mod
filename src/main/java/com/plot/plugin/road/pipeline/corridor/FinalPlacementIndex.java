package com.plot.plugin.road.pipeline.corridor;

import com.plot.plugin.road.solid.RoadGenerationResult;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 合并后只读终态索引：最终方块列桶 + 设计期望路面/衬砌列桶，供路口校验与全网验收复用。
 */
public final class FinalPlacementIndex {
    private static final AtomicInteger BUILD_COUNT = new AtomicInteger();

    private final PlacementRecordColumnIndex placements;
    private final Map<ColumnKey, List<ExpectedRoadSurface>> expectedSurfacesByColumn;
    private final Map<ColumnKey, List<BlockPos>> expectedLiningByColumn;

    private FinalPlacementIndex(
            PlacementRecordColumnIndex placements,
            Map<ColumnKey, List<ExpectedRoadSurface>> expectedSurfacesByColumn,
            Map<ColumnKey, List<BlockPos>> expectedLiningByColumn) {
        this.placements = placements;
        this.expectedSurfacesByColumn = expectedSurfacesByColumn;
        this.expectedLiningByColumn = expectedLiningByColumn;
    }

    public static FinalPlacementIndex build(RoadGenerationResult aggregate) {
        BUILD_COUNT.incrementAndGet();
        PlacementRecordColumnIndex placements = PlacementRecordColumnIndex.build(aggregate);
        Map<ColumnKey, List<ExpectedRoadSurface>> surfaces = indexSurfaces(aggregate);
        Map<ColumnKey, List<BlockPos>> linings = indexLinings(aggregate);
        return new FinalPlacementIndex(placements, surfaces, linings);
    }

    /** Test/diagnostic: how many times {@link #build} has run in this JVM. */
    public static int buildCount() {
        return BUILD_COUNT.get();
    }

    public static void resetBuildCountForTest() {
        BUILD_COUNT.set(0);
    }

    private static Map<ColumnKey, List<ExpectedRoadSurface>> indexSurfaces(RoadGenerationResult aggregate) {
        if (aggregate == null || aggregate.expectedRoadSurfaces == null || aggregate.expectedRoadSurfaces.isEmpty()) {
            return Map.of();
        }
        Map<ColumnKey, List<ExpectedRoadSurface>> byColumn = new HashMap<>();
        for (ExpectedRoadSurface expected : aggregate.expectedRoadSurfaces.values()) {
            if (expected == null || expected.position() == null) {
                continue;
            }
            BlockPos pos = expected.position();
            ColumnKey key = new ColumnKey(pos.getX(), pos.getZ());
            byColumn.computeIfAbsent(key, ignored -> new ArrayList<>()).add(expected);
        }
        return freezeSurfaceMap(byColumn);
    }

    private static Map<ColumnKey, List<BlockPos>> indexLinings(RoadGenerationResult aggregate) {
        if (aggregate == null || aggregate.expectedTunnelLining == null || aggregate.expectedTunnelLining.isEmpty()) {
            return Map.of();
        }
        Map<ColumnKey, List<BlockPos>> byColumn = new HashMap<>();
        for (BlockPos pos : aggregate.expectedTunnelLining) {
            if (pos == null) {
                continue;
            }
            ColumnKey key = new ColumnKey(pos.getX(), pos.getZ());
            byColumn.computeIfAbsent(key, ignored -> new ArrayList<>()).add(pos.toImmutable());
        }
        Map<ColumnKey, List<BlockPos>> frozen = new HashMap<>(byColumn.size());
        for (var entry : byColumn.entrySet()) {
            frozen.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return Collections.unmodifiableMap(frozen);
    }

    private static Map<ColumnKey, List<ExpectedRoadSurface>> freezeSurfaceMap(
            Map<ColumnKey, List<ExpectedRoadSurface>> byColumn) {
        Map<ColumnKey, List<ExpectedRoadSurface>> frozen = new HashMap<>(byColumn.size());
        for (var entry : byColumn.entrySet()) {
            frozen.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return Collections.unmodifiableMap(frozen);
    }

    public PlacementRecordColumnIndex placements() {
        return placements;
    }

    public List<ExpectedRoadSurface> expectedSurfacesInColumn(ColumnKey column) {
        if (column == null) {
            return List.of();
        }
        return expectedSurfacesByColumn.getOrDefault(column, List.of());
    }

    public Map<ColumnKey, List<ExpectedRoadSurface>> expectedSurfacesByColumn() {
        return expectedSurfacesByColumn;
    }

    /** FVB09: lining expectations bucketed by world column. */
    public List<BlockPos> expectedLiningInColumn(ColumnKey column) {
        if (column == null) {
            return List.of();
        }
        return expectedLiningByColumn.getOrDefault(column, List.of());
    }

    public Map<ColumnKey, List<BlockPos>> expectedLiningByColumn() {
        return expectedLiningByColumn;
    }
}
