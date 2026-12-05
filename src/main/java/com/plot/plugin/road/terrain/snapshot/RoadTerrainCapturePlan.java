package com.plot.plugin.road.terrain.snapshot;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.core.geometry.WorldCoordinateUtils;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadDimensionUtils;
import com.plot.plugin.road.alignment.RoadPlanGeometry;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadModelUtils;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.station.RoadStationingReadCache;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.BudgetStatus;
import com.plot.plugin.road.terrain.snapshot.RoadVolumeTerrainSnapshot.ColumnYRange;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;

/**
 * Phase 2.6.4.2B.1 (B.1-05): 保守但稀疏的道路走廊地形捕获规划器。
 * <p>
 * 严禁使用整个路网的全局 AABB 做 3D 捕获；改为沿每条边中心线和每个节点路口区域做局部稀疏走廊扫描：
 * <ul>
 *   <li>Level-1 ({@link ColumnCapturePlan}): 仅覆盖道路本体（含 VCS 最大半宽）、边坡最大水平跑距、
 *       路口广场/转弯倒圆角与外缘安全余量的 XZ 列集合。</li>
 *   <li>Level-2 ({@link VolumeCapturePlan}): 结合节点高程与 Level-1 地表高程，仅沿走廊列按紧凑 Y 区间
 *       （覆盖路基、桥梁墩柱落底、隧道洞室/衬砌/顶板重力块检查、护栏与路灯净空）规划 16×16×16 稀疏体素段。</li>
 * </ul>
 */
public final class RoadTerrainCapturePlan {

    private static final int STRUCTURE_HORIZONTAL_MARGIN_BLOCKS = 4;
    private static final int DEFAULT_SUBGRADE_BELOW_BLOCKS = 4;
    private static final int DEFAULT_CLEARANCE_ABOVE_DECK_BLOCKS = 12;
    private static final int TUNNEL_OVERBURDEN_GRAVITY_MARGIN_BLOCKS = 6;

    private RoadTerrainCapturePlan() {
    }

    public record ColumnCapturePlan(
            Set<Long> columnKeys,
            int uniqueTileCount,
            long estimatedBytes,
            BudgetStatus budgetStatus,
            int minWorldX,
            int maxWorldX,
            int minWorldZ,
            int maxWorldZ,
            long wholeNetworkAabbColumns) {

        public ColumnCapturePlan {
            columnKeys = columnKeys != null ? Collections.unmodifiableSet(columnKeys) : Set.of();
            budgetStatus = budgetStatus != null ? budgetStatus : BudgetStatus.WITHIN_SOFT;
        }

        public int columnCount() {
            return columnKeys.size();
        }
    }

    public record VolumeCapturePlan(
            List<ColumnYRange> columnRanges,
            long plannedVoxelCount,
            int uniqueSectionCount,
            long estimatedBytes,
            long combinedEstimatedBytes,
            BudgetStatus budgetStatus,
            long wholeNetworkAabbVoxels,
            long wholeNetworkAabbEstimatedBytes) {

        public VolumeCapturePlan {
            columnRanges = columnRanges != null ? List.copyOf(columnRanges) : List.of();
            budgetStatus = budgetStatus != null ? budgetStatus : BudgetStatus.WITHIN_SOFT;
        }
    }

    /**
     * 规划 Level-1 稀疏走廊列集合。
     */
    public static ColumnCapturePlan planColumns(
            RoadNetwork network,
            ICoordinateService frozenCoordinates,
            RoadSystemConfig config,
            RoadTerrainMemoryBudget budget,
            RoadPreviewCancellationToken cancellationToken) {
        RoadTerrainMemoryBudget effectiveBudget = budget != null ? budget : RoadTerrainMemoryBudget.DEFAULT;
        RoadPreviewCancellationToken cancel = cancellationToken != null
            ? cancellationToken
            : RoadPreviewCancellationToken.none();
        cancel.throwIfCancelled();

        if (network == null) {
            return new ColumnCapturePlan(Set.of(), 0, 256L, effectiveBudget.evaluate(256L), 0, 0, 0, 0, 0L);
        }

        double slopeMaxRun = (config != null && config.isIncludeSlopeBatter())
            ? Math.max(0.0, config.getSlopeBatterMaxRunBlocks())
            : 0.0;
        LinkedHashSet<Long> columns = new LinkedHashSet<>();
        Set<Long> tiles = new HashSet<>();
        int[] bounds = new int[] { Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE };

        var localScope = RoadStationingReadCache.activeFor(network) == null
            ? new RoadStationingReadCache(network).activate()
            : null;
        try {
            int nodeIdx = 0;
            for (RoadNode node : network.getNodes().values()) {
                if ((++nodeIdx & 0x3F) == 0) {
                    cancel.throwIfCancelled();
                }
                if (node == null || node.getPosition() == null) {
                    continue;
                }
                BlockPos bp = WorldCoordinateUtils.canvasToBlockXZ(node.getPosition(), frozenCoordinates);
                double nodeRadius = Math.max(
                    node.getEffectivePlazaRadius(4.0),
                    node.getEffectiveCornerRadius(0.0)) + slopeMaxRun + STRUCTURE_HORIZONTAL_MARGIN_BLOCKS;
                int r = Math.max(2, (int) Math.ceil(nodeRadius));
                rasterizeDisk(columns, tiles, bounds, bp.getX(), bp.getZ(), r);
            }

            int edgeIdx = 0;
            for (RoadEdge edge : network.getEdges().values()) {
                if ((++edgeIdx & 0x0F) == 0) {
                    cancel.throwIfCancelled();
                }
                if (edge == null) {
                    continue;
                }
                List<Vec2d> path = RoadPlanGeometry.resolveEdgeCenterline(network, edge);
                if (path.isEmpty()) {
                    path = edge.getCenterlinePoints();
                }
                if (path == null || path.isEmpty()) {
                    continue;
                }
                double maxHalfWidth = computeMaxEdgeHalfWidth(network, edge, config);
                int corridorRadius = Math.max(2, (int) Math.ceil(
                    maxHalfWidth + slopeMaxRun + STRUCTURE_HORIZONTAL_MARGIN_BLOCKS));
                BlockPos prev = null;
                for (Vec2d pt : path) {
                    if (pt == null) {
                        continue;
                    }
                    BlockPos curr = WorldCoordinateUtils.canvasToBlockXZ(pt, frozenCoordinates);
                    if (prev == null) {
                        rasterizeDisk(columns, tiles, bounds, curr.getX(), curr.getZ(), corridorRadius);
                    } else {
                        rasterizeCapsule(columns, tiles, bounds, prev.getX(), prev.getZ(),
                            curr.getX(), curr.getZ(), corridorRadius);
                    }
                    prev = curr;
                }
            }
        } finally {
            if (localScope != null) {
                localScope.close();
            }
        }

        if (columns.isEmpty()) {
            return new ColumnCapturePlan(Set.of(), 0, 256L, effectiveBudget.evaluate(256L), 0, 0, 0, 0, 0L);
        }

        long estimatedBytes = 256L + (long) tiles.size() * RoadColumnTerrainSnapshot.ESTIMATED_BYTES_PER_TILE;
        long aabbWidth = (long) bounds[1] - bounds[0] + 1L;
        long aabbDepth = (long) bounds[3] - bounds[2] + 1L;
        long aabbCols = Math.max(0L, aabbWidth) * Math.max(0L, aabbDepth);

        return new ColumnCapturePlan(
            columns,
            tiles.size(),
            estimatedBytes,
            effectiveBudget.evaluate(estimatedBytes),
            bounds[0],
            bounds[1],
            bounds[2],
            bounds[3],
            aabbCols);
    }

    /**
     * 基于节点高程与 Level-1 列级快照规划稀疏、Y 区间紧致的 Level-2 3D 体素捕获计划。
     */
    public static VolumeCapturePlan planVolumes(
            RoadNetwork network,
            Map<String, Integer> nodeElevations,
            ICoordinateService frozenCoordinates,
            RoadSystemConfig config,
            RoadColumnTerrainSnapshot columnSnapshot,
            RoadTerrainMemoryBudget budget,
            RoadPreviewCancellationToken cancellationToken) {
        RoadTerrainMemoryBudget effectiveBudget = budget != null ? budget : RoadTerrainMemoryBudget.DEFAULT;
        RoadPreviewCancellationToken cancel = cancellationToken != null
            ? cancellationToken
            : RoadPreviewCancellationToken.none();
        cancel.throwIfCancelled();

        if (network == null) {
            return new VolumeCapturePlan(List.of(), 0L, 0, 256L, 256L, effectiveBudget.evaluate(256L), 0L, 0L);
        }

        int worldBottomY = columnSnapshot != null ? columnSnapshot.worldBottomY() : -64;
        int worldTopExclusiveY = columnSnapshot != null ? columnSnapshot.worldTopExclusiveY() : 320;
        long level1Bytes = columnSnapshot != null ? columnSnapshot.estimatedMemoryBytes() : 0L;

        double slopeMaxRun = (config != null && config.isIncludeSlopeBatter())
            ? Math.max(0.0, config.getSlopeBatterMaxRunBlocks())
            : 0.0;
        int aboveDeckMargin = computeAboveDeckMargin(config);
        int belowDeckMargin = DEFAULT_SUBGRADE_BELOW_BLOCKS;

        Map<Long, int[]> yRangeByColumn = new HashMap<>();
        int[] xzBounds = new int[] { Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE };

        var localScope = RoadStationingReadCache.activeFor(network) == null
            ? new RoadStationingReadCache(network).activate()
            : null;
        try {
            int nodeIdx = 0;
            for (RoadNode node : network.getNodes().values()) {
                if ((++nodeIdx & 0x3F) == 0) {
                    cancel.throwIfCancelled();
                }
                if (node == null || node.getPosition() == null) {
                    continue;
                }
                BlockPos bp = WorldCoordinateUtils.canvasToBlockXZ(node.getPosition(), frozenCoordinates);
                int nodeY = resolveNodeElevation(node, nodeElevations, columnSnapshot, bp.getX(), bp.getZ());
                double nodeRadius = Math.max(
                    node.getEffectivePlazaRadius(4.0),
                    node.getEffectiveCornerRadius(0.0)) + slopeMaxRun + STRUCTURE_HORIZONTAL_MARGIN_BLOCKS;
                int r = Math.max(2, (int) Math.ceil(nodeRadius));
                expandDiskYRange(yRangeByColumn, xzBounds, bp.getX(), bp.getZ(), r,
                    nodeY, belowDeckMargin, aboveDeckMargin, columnSnapshot, worldBottomY, worldTopExclusiveY);
            }

            int edgeIdx = 0;
            for (RoadEdge edge : network.getEdges().values()) {
                if ((++edgeIdx & 0x0F) == 0) {
                    cancel.throwIfCancelled();
                }
                if (edge == null) {
                    continue;
                }
                List<Vec2d> path = RoadPlanGeometry.resolveEdgeCenterline(network, edge);
                if (path.isEmpty()) {
                    path = edge.getCenterlinePoints();
                }
                if (path == null || path.isEmpty()) {
                    continue;
                }
                RoadNode startNode = network.getNode(edge.getStartNodeId());
                RoadNode endNode = network.getNode(edge.getEndNodeId());
                BlockPos startBp = WorldCoordinateUtils.canvasToBlockXZ(path.get(0), frozenCoordinates);
                BlockPos endBp = WorldCoordinateUtils.canvasToBlockXZ(path.get(path.size() - 1), frozenCoordinates);
                int startY = resolveNodeElevation(startNode, nodeElevations, columnSnapshot, startBp.getX(), startBp.getZ());
                int endY = resolveNodeElevation(endNode, nodeElevations, columnSnapshot, endBp.getX(), endBp.getZ());

                double maxHalfWidth = computeMaxEdgeHalfWidth(network, edge, config);
                int corridorRadius = Math.max(2, (int) Math.ceil(
                    maxHalfWidth + slopeMaxRun + STRUCTURE_HORIZONTAL_MARGIN_BLOCKS));
                int n = path.size();
                BlockPos prev = null;
                int prevY = startY;
                for (int i = 0; i < n; i++) {
                    Vec2d pt = path.get(i);
                    if (pt == null) {
                        continue;
                    }
                    double t = n > 1 ? (double) i / (double) (n - 1) : 0.0;
                    int currY = (int) Math.round(startY + (endY - startY) * t);
                    BlockPos curr = WorldCoordinateUtils.canvasToBlockXZ(pt, frozenCoordinates);
                    if (prev == null) {
                        expandDiskYRange(yRangeByColumn, xzBounds, curr.getX(), curr.getZ(), corridorRadius,
                            currY, belowDeckMargin, aboveDeckMargin, columnSnapshot, worldBottomY, worldTopExclusiveY);
                    } else {
                        expandCapsuleYRange(yRangeByColumn, xzBounds, prev.getX(), prev.getZ(), prevY,
                            curr.getX(), curr.getZ(), currY, corridorRadius,
                            belowDeckMargin, aboveDeckMargin, columnSnapshot, worldBottomY, worldTopExclusiveY);
                    }
                    prev = curr;
                    prevY = currY;
                }
            }
        } finally {
            if (localScope != null) {
                localScope.close();
            }
        }

        if (yRangeByColumn.isEmpty()) {
            long combined = level1Bytes + 256L;
            return new VolumeCapturePlan(
                List.of(), 0L, 0, 256L, combined, effectiveBudget.evaluate(combined), 0L, 0L);
        }

        List<ColumnYRange> ranges = new ArrayList<>(yRangeByColumn.size());
        Set<Long> sections = new HashSet<>();
        long plannedVoxels = 0L;

        for (Map.Entry<Long, int[]> entry : yRangeByColumn.entrySet()) {
            long key = entry.getKey();
            int wx = RoadColumnTerrainSnapshot.unpackColumnX(key);
            int wz = RoadColumnTerrainSnapshot.unpackColumnZ(key);
            int minY = entry.getValue()[0];
            int maxY = entry.getValue()[1];
            ranges.add(new ColumnYRange(wx, wz, minY, maxY));
            plannedVoxels += (long) (maxY - minY + 1);

            int sx = Math.floorDiv(wx, 16);
            int sz = Math.floorDiv(wz, 16);
            int minSy = Math.floorDiv(minY, 16);
            int maxSy = Math.floorDiv(maxY, 16);
            for (int sy = minSy; sy <= maxSy; sy++) {
                sections.add(RoadVolumeTerrainSnapshot.packSection(sx, sy, sz));
            }
        }

        long level2Bytes = 256L + (long) sections.size() * RoadVolumeTerrainSnapshot.ESTIMATED_BYTES_PER_SECTION;
        long combinedBytes = level1Bytes + level2Bytes;

        // 诊断对照：如果错误采用整网全局 AABB 全高度 3D 捕获所需的体素数与估算内存
        long aabbWidth = Math.max(0L, (long) xzBounds[1] - xzBounds[0] + 1L);
        long aabbDepth = Math.max(0L, (long) xzBounds[3] - xzBounds[2] + 1L);
        long worldHeight = Math.max(1L, (long) worldTopExclusiveY - worldBottomY);
        long aabbVoxels = aabbWidth * aabbDepth * worldHeight;
        long aabbSectionsX = (aabbWidth + 15L) / 16L;
        long aabbSectionsZ = (aabbDepth + 15L) / 16L;
        long aabbSectionsY = (worldHeight + 15L) / 16L;
        long aabbBytes = 256L + (aabbSectionsX * aabbSectionsZ * aabbSectionsY)
            * RoadVolumeTerrainSnapshot.ESTIMATED_BYTES_PER_SECTION;

        return new VolumeCapturePlan(
            ranges,
            plannedVoxels,
            sections.size(),
            level2Bytes,
            combinedBytes,
            effectiveBudget.evaluate(combinedBytes),
            aabbVoxels,
            aabbBytes);
    }

    private static int computeAboveDeckMargin(RoadSystemConfig config) {
        int margin = DEFAULT_CLEARANCE_ABOVE_DECK_BLOCKS;
        if (config != null && config.getTunnelStyle() != null) {
            Integer storedClear = config.getTunnelStyle().getStoredClearHeight();
            int tunnelClear = storedClear != null ? storedClear : 5;
            margin = Math.max(margin, tunnelClear + TUNNEL_OVERBURDEN_GRAVITY_MARGIN_BLOCKS);
        }
        return margin;
    }

    private static int resolveNodeElevation(
            RoadNode node,
            Map<String, Integer> nodeElevations,
            RoadColumnTerrainSnapshot columnSnapshot,
            int wx,
            int wz) {
        if (node != null && nodeElevations != null) {
            Integer solved = nodeElevations.get(node.getId());
            if (solved != null) {
                return solved;
            }
        }
        if (node != null && node.getManualElevation() != null) {
            return (int) Math.round(node.getManualElevation());
        }
        if (columnSnapshot != null) {
            OptionalInt ground = columnSnapshot.groundSurfaceY(wx, wz);
            if (ground.isPresent()) {
                return ground.getAsInt();
            }
        }
        return 64;
    }

    private static double computeMaxEdgeHalfWidth(
            RoadNetwork network, RoadEdge edge, RoadSystemConfig config) {
        if (config == null) {
            return 8.0;
        }
        double maxHalf = RoadDimensionUtils.halfExtentFromCenter(
            RoadModelUtils.resolveCrossSection(network, edge, config).totalHardSurfaceWidthBlocks());
        Road road = network.getRoadForEdge(edge);
        if (road != null && road.getVariableCrossSections() != null
                && !road.getVariableCrossSections().isEmpty()) {
            for (var stationSection : road.getVariableCrossSections().getStations()) {
                if (stationSection != null && stationSection.getCrossSection() != null) {
                    int w = stationSection.getCrossSection().resolve(config).totalHardSurfaceWidthBlocks();
                    maxHalf = Math.max(maxHalf, RoadDimensionUtils.halfExtentFromCenter(w));
                }
            }
        }
        return maxHalf;
    }

    private static void rasterizeDisk(
            Set<Long> columns, Set<Long> tiles, int[] bounds, int cx, int cz, int radius) {
        int r2 = radius * radius;
        for (int dz = -radius; dz <= radius; dz++) {
            int z = cz + dz;
            for (int dx = -radius; dx <= radius; dx++) {
                if (dx * dx + dz * dz > r2) {
                    continue;
                }
                addColumn(columns, tiles, bounds, cx + dx, z);
            }
        }
    }

    private static void rasterizeCapsule(
            Set<Long> columns, Set<Long> tiles, int[] bounds,
            int x0, int z0, int x1, int z1, int radius) {
        double dx = x1 - x0;
        double dz = z1 - z0;
        double len = Math.hypot(dx, dz);
        int steps = Math.max(1, (int) Math.ceil(len / Math.max(1.0, radius * 0.5)));
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / (double) steps;
            int px = (int) Math.round(x0 + dx * t);
            int pz = (int) Math.round(z0 + dz * t);
            rasterizeDisk(columns, tiles, bounds, px, pz, radius);
        }
    }

    private static void addColumn(
            Set<Long> columns, Set<Long> tiles, int[] bounds, int wx, int wz) {
        long colKey = RoadColumnTerrainSnapshot.packColumn(wx, wz);
        if (columns.add(colKey)) {
            tiles.add(RoadColumnTerrainSnapshot.packChunk(
                Math.floorDiv(wx, 16), Math.floorDiv(wz, 16)));
            if (wx < bounds[0]) bounds[0] = wx;
            if (wx > bounds[1]) bounds[1] = wx;
            if (wz < bounds[2]) bounds[2] = wz;
            if (wz > bounds[3]) bounds[3] = wz;
        }
    }

    private static void expandDiskYRange(
            Map<Long, int[]> yRangeByColumn,
            int[] xzBounds,
            int cx,
            int cz,
            int radius,
            int roadY,
            int belowMargin,
            int aboveMargin,
            RoadColumnTerrainSnapshot columnSnapshot,
            int worldBottomY,
            int worldTopExclusiveY) {
        int r2 = radius * radius;
        for (int dz = -radius; dz <= radius; dz++) {
            int wz = cz + dz;
            for (int dx = -radius; dx <= radius; dx++) {
                if (dx * dx + dz * dz > r2) {
                    continue;
                }
                int wx = cx + dx;
                expandColumnYRange(yRangeByColumn, xzBounds, wx, wz, roadY,
                    belowMargin, aboveMargin, columnSnapshot, worldBottomY, worldTopExclusiveY);
            }
        }
    }

    private static void expandCapsuleYRange(
            Map<Long, int[]> yRangeByColumn,
            int[] xzBounds,
            int x0, int z0, int y0,
            int x1, int z1, int y1,
            int radius,
            int belowMargin,
            int aboveMargin,
            RoadColumnTerrainSnapshot columnSnapshot,
            int worldBottomY,
            int worldTopExclusiveY) {
        double dx = x1 - x0;
        double dz = z1 - z0;
        double len = Math.hypot(dx, dz);
        int steps = Math.max(1, (int) Math.ceil(len / Math.max(1.0, radius * 0.5)));
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / (double) steps;
            int px = (int) Math.round(x0 + dx * t);
            int pz = (int) Math.round(z0 + dz * t);
            int py = (int) Math.round(y0 + (y1 - y0) * t);
            expandDiskYRange(yRangeByColumn, xzBounds, px, pz, radius, py,
                belowMargin, aboveMargin, columnSnapshot, worldBottomY, worldTopExclusiveY);
        }
    }

    private static void expandColumnYRange(
            Map<Long, int[]> yRangeByColumn,
            int[] xzBounds,
            int wx,
            int wz,
            int roadY,
            int belowMargin,
            int aboveMargin,
            RoadColumnTerrainSnapshot columnSnapshot,
            int worldBottomY,
            int worldTopExclusiveY) {
        int groundY = roadY;
        if (columnSnapshot != null) {
            OptionalInt g = columnSnapshot.groundSurfaceY(wx, wz);
            if (g.isPresent()) {
                groundY = g.getAsInt();
            }
        }
        int minY = Math.max(worldBottomY, Math.min(roadY - belowMargin, groundY - belowMargin));
        int maxY = Math.min(worldTopExclusiveY - 1, Math.max(roadY + aboveMargin, groundY + 4));
        if (maxY < minY) {
            return;
        }
        long colKey = RoadColumnTerrainSnapshot.packColumn(wx, wz);
        int[] existing = yRangeByColumn.get(colKey);
        if (existing == null) {
            yRangeByColumn.put(colKey, new int[] { minY, maxY });
            if (wx < xzBounds[0]) xzBounds[0] = wx;
            if (wx > xzBounds[1]) xzBounds[1] = wx;
            if (wz < xzBounds[2]) xzBounds[2] = wz;
            if (wz > xzBounds[3]) xzBounds[3] = wz;
        } else {
            if (minY < existing[0]) existing[0] = minY;
            if (maxY > existing[1]) existing[1] = maxY;
        }
    }
}
