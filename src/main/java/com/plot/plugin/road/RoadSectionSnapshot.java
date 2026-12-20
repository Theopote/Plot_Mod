package com.plot.plugin.road;

import com.plot.api.world.RoadSectionView;
import com.plot.api.world.RoadSectionView.Cell;
import com.plot.api.world.RoadSectionView.Position;
import com.plot.plugin.road.solid.RoadGenerationResult;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.util.math.BlockPos;

/** Bounded copy taken before deactivation drops the road preview. No live plan or world references. */
public final class RoadSectionSnapshot {
    private static final int MAX_RECORDS = 32768;
    private final RoadSectionView section;
    private final long epoch;
    private final Map<Position, Cell> cells;

    public RoadSectionSnapshot(RoadSectionView section, long epoch, RoadGenerationResult plan) {
        this.section = section;
        this.epoch = epoch;
        if ((long) plan.placementRecords.size() + plan.expectedRoadSurfaces.size() > MAX_RECORDS) {
            // Preserve import, but do not present a truncated comparison.
            cells = null;
            return;
        }
        cells = new HashMap<>();
        for (var p : plan.placementRecords.keySet()) copy(plan, p);
        for (var p : plan.expectedRoadSurfaces.keySet())
            if (!plan.placementRecords.containsKey(p)) copy(plan, p);
    }

    private void copy(RoadGenerationResult plan, BlockPos pos) {
        var record = plan.placementRecords.get(pos);
        var layer = plan.placementLayers.get(pos);
        var surface = plan.expectedRoadSurfaces.get(pos);
        cells.put(new Position(pos.getX(), pos.getY(), pos.getZ()),
            new Cell(record == null ? null : record.newBlockId, layer == null ? "" : layer.name(),
                surface == null ? null : surface.roadId()));
    }

    public RoadSectionView current(long revision, long terrainEpoch) {
        return section.revision() == revision && epoch == terrainEpoch ? section : null;
    }

    public Map<Position, Cell> columns(java.util.Set<RoadSectionView.Column> requested) {
        if (cells == null) throw new IllegalArgumentException("road_compare_budget");
        var result = new HashMap<Position, Cell>();
        cells.forEach((p, c) -> {
            if (requested.contains(p.column())) result.put(p, c);
        });
        return result;
    }
    public Cell inspect(Position p) {
        if (cells == null) throw new IllegalArgumentException("road_compare_budget");
        return cells.get(p);
    }
}
