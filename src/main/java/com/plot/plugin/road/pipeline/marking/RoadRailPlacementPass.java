package com.plot.plugin.road.pipeline.marking;

import com.plot.core.command.BlockRecord;
import com.plot.plugin.road.solid.RoadGenerationResult;
import net.minecraft.util.math.BlockPos;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 全网放置记录合并后，按邻格占用 + 贯通轴线提示回填铁轨 {@code shape}。
 */
public final class RoadRailPlacementPass {
    private RoadRailPlacementPass() {
    }

    public static void apply(RoadGenerationResult result) {
        apply(result, true);
    }

    /**
     * @param allowMaterialFallback when false (per-edge pass), keep the requested rail family and
     *     only attach shapes it can legally express — so network aggregation can still recover
     *     powered/detector/activator on through straights (RLC06).
     */
    public static void apply(RoadGenerationResult result, boolean allowMaterialFallback) {
        if (result == null || result.placementRecords.isEmpty()) {
            return;
        }
        Set<Long> railCells = new HashSet<>();
        for (Map.Entry<BlockPos, BlockRecord> entry : result.placementRecords.entrySet()) {
            BlockRecord record = entry.getValue();
            if (record == null || !RoadRailShapeResolver.isRailBlockId(record.newBlockId)) {
                continue;
            }
            BlockPos pos = entry.getKey();
            railCells.add(cellKey(pos.getX(), pos.getY(), pos.getZ()));
        }
        if (railCells.isEmpty()) {
            return;
        }
        RoadRailDesignAdjacency design = new RoadRailDesignAdjacency(result.expectedRailRuns, railCells);
        Map<BlockPos, BlockRecord> rewritten = new HashMap<>();
        for (Map.Entry<BlockPos, BlockRecord> entry : result.placementRecords.entrySet()) {
            BlockRecord record = entry.getValue();
            if (record == null || !RoadRailShapeResolver.isRailBlockId(record.newBlockId)) {
                continue;
            }
            BlockPos pos = entry.getKey();
            RoadRailShapeResolver.RailNeighbors neighbors = design.neighborsAt(pos, railCells);
            RoadRailShapeResolver.AxisHint hint = resolveHint(result, pos, neighbors);
            String material = allowMaterialFallback
                ? RoadRailShapeResolver.materialForNeighbors(record.newBlockId, neighbors, hint)
                : RoadRailShapeResolver.baseRailId(record.newBlockId);
            if (!allowMaterialFallback
                    && !RoadRailShapeResolver.supportsCurves(material)) {
                String intended = RoadRailShapeResolver.resolveShape(
                    "minecraft:rail", neighbors, hint);
                if (RoadRailShapeResolver.isCurveShape(intended)) {
                    // Defer curve material swap to aggregate; leave requested id untouched.
                    continue;
                }
            }
            String shaped = RoadRailShapeResolver.resolvePlacement(
                allowMaterialFallback ? material : record.newBlockId, neighbors, hint);
            if (shaped != null && !shaped.equals(record.newBlockId)) {
                rewritten.put(pos, new BlockRecord(pos, record.previousBlockId, shaped));
            }
        }
        result.placementRecords.putAll(rewritten);
    }

    /**
     * 优先使用生成阶段写入的轴线提示；否则由邻格贯通推断（双端贯通优先于旁支爬坡）。
     */
    static RoadRailShapeResolver.AxisHint resolveHint(
            RoadGenerationResult result,
            BlockPos pos,
            RoadRailShapeResolver.RailNeighbors neighbors) {
        if (result != null && result.railAxisHints != null) {
            RoadRailShapeResolver.AxisHint hinted = result.railAxisHints.get(pos);
            if (hinted != null && hinted != RoadRailShapeResolver.AxisHint.NONE) {
                return hinted;
            }
        }
        return RoadRailShapeResolver.inferAxisHint(neighbors);
    }

    public static RoadRailShapeResolver.RailNeighbors neighborsAt(BlockPos pos, Set<Long> railCells) {
        DirScan north = scan(pos.getX(), pos.getZ() - 1, pos.getY(), railCells);
        DirScan south = scan(pos.getX(), pos.getZ() + 1, pos.getY(), railCells);
        DirScan east = scan(pos.getX() + 1, pos.getZ(), pos.getY(), railCells);
        DirScan west = scan(pos.getX() - 1, pos.getZ(), pos.getY(), railCells);
        return new RoadRailShapeResolver.RailNeighbors(
            north.present,
            south.present,
            east.present,
            west.present,
            north.deltaY,
            south.deltaY,
            east.deltaY,
            west.deltaY);
    }

    private static DirScan scan(int x, int z, int y, Set<Long> railCells) {
        if (railCells.contains(cellKey(x, y, z))) {
            return new DirScan(true, 0);
        }
        if (railCells.contains(cellKey(x, y + 1, z))) {
            return new DirScan(true, 1);
        }
        if (railCells.contains(cellKey(x, y - 1, z))) {
            return new DirScan(true, -1);
        }
        return new DirScan(false, 0);
    }

    /** 与 {@link RoadRailConnectivityValidator} 共用的铁轨格键（复用 Minecraft BlockPos 编码）。 */
    public static long cellKey(int x, int y, int z) {
        return BlockPos.asLong(x, y, z);
    }

    private record DirScan(boolean present, int deltaY) {
    }
}
