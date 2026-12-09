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
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.CaptureOutcome;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.RequestBudgetSession;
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
 * Phase 2.6.4.2B.1-Final (B.1-05 / TSF05 / TSF06): 保守但稀疏的道路走廊地形捕获规划器。
 * <p>
 * 严禁使用整个路网的全局 AABB 做 3D 捕获；并在规划循环中动态检查统一 {@link RequestBudgetSession}
 * 与取消令牌，一旦估算峰值（快照 + 计划 + 临时集合）超过硬预算立刻中止并返回显式
 * {@code BUDGET_EXCEEDED}，不再等待完整计划构造结束。
 */
public final class RoadTerrainCapturePlan {

    private static final int STRUCTURE_HORIZONTAL_MARGIN_BLOCKS = 4;
    private static final int DEFAULT_SUBGRADE_BELOW_BLOCKS = 6;
    private static final int DEFAULT_CLEARANCE_ABOVE_DECK_BLOCKS = 12;
    private static final int TUNNEL_OVERBURDEN_GRAVITY_MARGIN_BLOCKS = 6;
    /** JunctionCrossSectionFill 清理高大植被最高探测到 groundY + 24。 */
    private static final int JUNCTION_DECORATION_CLEARANCE_ABOVE_GROUND = 24;

    /** TSF06: 规划期临时集合估算字节数（LinkedHashSet<Long> 节点 ~64B，HashMap<Long,int[]> 条目 ~88B）。 */
    private static final long BYTES_PER_PLAN_COLUMN_ENTRY = 64L;
    private static final long BYTES_PER_PLAN_TILE_ENTRY = 48L;
    private static final long BYTES_PER_VOLUME_RANGE_ENTRY = 96L;
    private static final long BYTES_PER_PLAN_SECTION_ENTRY = 48L;

    private RoadTerrainCapturePlan() {
    }

    public record ColumnCapturePlan(
            Set<Long> columnKeys,
            long[] packedColumnKeys,
            int uniqueTileCount,
            long estimatedBytes,
            BudgetStatus budgetStatus,
            int minWorldX,
            int maxWorldX,
            int minWorldZ,
            int maxWorldZ,
            long wholeNetworkAabbColumns,
            long planNanos,
            Set<Long> dependentChunkKeys) {

        public ColumnCapturePlan(
                Set<Long> columnKeys,
                long[] packedColumnKeys,
                int uniqueTileCount,
                long estimatedBytes,
                BudgetStatus budgetStatus,
                int minWorldX,
                int maxWorldX,
                int minWorldZ,
                int maxWorldZ,
                long wholeNetworkAabbColumns,
                long planNanos) {
            this(columnKeys, packedColumnKeys, uniqueTileCount, estimatedBytes, budgetStatus,
                minWorldX, maxWorldX, minWorldZ, maxWorldZ, wholeNetworkAabbColumns, planNanos, Set.of());
        }

        public ColumnCapturePlan {
            columnKeys = columnKeys != null ? Collections.unmodifiableSet(columnKeys) : Set.of();
            if (packedColumnKeys == null) {
                packedColumnKeys = new long[columnKeys.size()];
                int i = 0;
                for (Long k : columnKeys) {
                    packedColumnKeys[i++] = k;
                }
            }
            budgetStatus = budgetStatus != null ? budgetStatus : BudgetStatus.WITHIN_SOFT;
            dependentChunkKeys = dependentChunkKeys != null && !dependentChunkKeys.isEmpty()
                ? Set.copyOf(dependentChunkKeys)
                : Set.of();
        }

        public int columnCount() {
            return packedColumnKeys.length;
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
            long wholeNetworkAabbEstimatedBytes,
            long planNanos,
            Set<Long> dependentChunkKeys) {

        public VolumeCapturePlan(
                List<ColumnYRange> columnRanges,
                long plannedVoxelCount,
                int uniqueSectionCount,
                long estimatedBytes,
                long combinedEstimatedBytes,
                BudgetStatus budgetStatus,
                long wholeNetworkAabbVoxels,
                long wholeNetworkAabbEstimatedBytes,
                long planNanos) {
            this(columnRanges, plannedVoxelCount, uniqueSectionCount, estimatedBytes, combinedEstimatedBytes,
                budgetStatus, wholeNetworkAabbVoxels, wholeNetworkAabbEstimatedBytes, planNanos, Set.of());
        }

        public VolumeCapturePlan {
            columnRanges = columnRanges != null ? List.copyOf(columnRanges) : List.of();
            budgetStatus = budgetStatus != null ? budgetStatus : BudgetStatus.WITHIN_SOFT;
            dependentChunkKeys = dependentChunkKeys != null && !dependentChunkKeys.isEmpty()
                ? Set.copyOf(dependentChunkKeys)
                : Set.of();
        }
    }

    /** 兼容旧调用：直接返回规划结果（预算超限时仍会通过 budgetStatus 体现或使用 {@link #planColumnsWithBudget} 获取显式 outcome）。 */
    public static ColumnCapturePlan planColumns(
            RoadNetwork network,
            ICoordinateService frozenCoordinates,
            RoadSystemConfig config,
            RoadTerrainMemoryBudget budget,
            RoadPreviewCancellationToken cancellationToken) {
        RoadTerrainMemoryBudget effectiveBudget = budget != null ? budget : RoadTerrainMemoryBudget.DEFAULT;
        CaptureOutcome<ColumnCapturePlan> outcome = planColumnsWithBudget(
            network, frozenCoordinates, config, effectiveBudget.newRequestSession(), cancellationToken);
        if (outcome.isCaptureFinished()) {
            return outcome.snapshot();
        }
        return new ColumnCapturePlan(Set.of(), new long[0], 0, outcome.estimatedBytes(), outcome.budgetStatus(), 0, 0, 0, 0, 0L, 0L);
    }

    /**
     * TSF06: 规划 Level-1 稀疏走廊列集合，并在栅格化循环中动态检查统一预算与取消令牌。
     */
    public static CaptureOutcome<ColumnCapturePlan> planColumnsWithBudget(
            RoadNetwork network,
            ICoordinateService frozenCoordinates,
            RoadSystemConfig config,
            RequestBudgetSession budgetSession,
            RoadPreviewCancellationToken cancellationToken) {
        RequestBudgetSession session = budgetSession != null
            ? budgetSession
            : RoadTerrainMemoryBudget.DEFAULT.newRequestSession();
        RoadPreviewCancellationToken cancel = cancellationToken != null
            ? cancellationToken
            : RoadPreviewCancellationToken.none();
        if (cancel.isCancelled()) {
            return CaptureOutcome.cancelled(session.currentEstimatedBytes(), cancel.reason());
        }

        long t0 = System.nanoTime();
        if (network == null) {
            ColumnCapturePlan empty = new ColumnCapturePlan(
                Set.of(), new long[0], 0, 256L, session.currentBudgetStatus(), 0, 0, 0, 0, 0L, System.nanoTime() - t0);
            return CaptureOutcome.complete(empty, 256L, session.currentBudgetStatus(), true);
        }

        double globalSlopeMaxRun = (config != null && config.isIncludeSlopeBatter())
            ? Math.max(0.0, config.getSlopeBatterMaxRunBlocks())
            : 0.0;
        LinkedHashSet<Long> columns = new LinkedHashSet<>();
        Set<Long> tiles = new HashSet<>();
        int[] bounds = new int[] { Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE };
        int[] opCounter = new int[1];

        var localScope = RoadStationingReadCache.activeFor(network) == null
            ? new RoadStationingReadCache(network).activate()
            : null;
        try {
            for (RoadNode node : network.getNodes().values()) {
                if (cancel.isCancelled()) {
                    session.releasePlanTempBytes();
                    return CaptureOutcome.cancelled(session.currentEstimatedBytes(), cancel.reason());
                }
                if (node == null || node.getPosition() == null) {
                    continue;
                }
                BlockPos bp = WorldCoordinateUtils.canvasToBlockXZ(node.getPosition(), frozenCoordinates);
                double nodeSlopeRun = computeMaxNodeSlopeRun(network, node, config, globalSlopeMaxRun);
                double nodeRadius = Math.max(
                    node.getEffectivePlazaRadius(4.0),
                    node.getEffectiveCornerRadius(0.0)) + nodeSlopeRun + STRUCTURE_HORIZONTAL_MARGIN_BLOCKS;
                int r = Math.max(2, (int) Math.ceil(nodeRadius));
                if (!rasterizeDiskBudgeted(columns, tiles, bounds, bp.getX(), bp.getZ(), r, session, cancel, opCounter)) {
                    long peak = session.peakEstimatedBytes();
                    session.releasePlanTempBytes();
                    if (cancel.isCancelled()) {
                        return CaptureOutcome.cancelled(peak, cancel.reason());
                    }
                    return CaptureOutcome.budgetExceeded(peak,
                        "Level-1 column planning exceeded unified hard budget (" + peak
                            + " > " + session.budget().hardBudgetBytes() + " bytes)");
                }
            }

            for (RoadEdge edge : network.getEdges().values()) {
                if (cancel.isCancelled()) {
                    session.releasePlanTempBytes();
                    return CaptureOutcome.cancelled(session.currentEstimatedBytes(), cancel.reason());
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
                double edgeSlopeRun = computeMaxEdgeSlopeRun(network, edge, config, globalSlopeMaxRun);
                int corridorRadius = Math.max(2, (int) Math.ceil(
                    maxHalfWidth + edgeSlopeRun + STRUCTURE_HORIZONTAL_MARGIN_BLOCKS));
                BlockPos prev = null;
                for (Vec2d pt : path) {
                    if (pt == null) {
                        continue;
                    }
                    BlockPos curr = WorldCoordinateUtils.canvasToBlockXZ(pt, frozenCoordinates);
                    boolean ok = (prev == null)
                        ? rasterizeDiskBudgeted(columns, tiles, bounds, curr.getX(), curr.getZ(),
                            corridorRadius, session, cancel, opCounter)
                        : rasterizeCapsuleBudgeted(columns, tiles, bounds, prev.getX(), prev.getZ(),
                            curr.getX(), curr.getZ(), corridorRadius, session, cancel, opCounter);
                    if (!ok) {
                        long peak = session.peakEstimatedBytes();
                        session.releasePlanTempBytes();
                        if (cancel.isCancelled()) {
                            return CaptureOutcome.cancelled(peak, cancel.reason());
                        }
                        return CaptureOutcome.budgetExceeded(peak,
                            "Level-1 column planning exceeded unified hard budget (" + peak
                                + " > " + session.budget().hardBudgetBytes() + " bytes)");
                    }
                    prev = curr;
                }
            }
        } finally {
            if (localScope != null) {
                localScope.close();
            }
        }

        // 终态计划内存校验（计划临时集合 + 预计 L1 快照大小）
        long tempBytes = estimateL1PlanTempBytes(columns.size(), tiles.size());
        long estimatedSnapshotBytes = 256L + (long) tiles.size() * RoadColumnTerrainSnapshot.ESTIMATED_BYTES_PER_TILE;
        if (!session.updatePlanTempBytes(tempBytes + estimatedSnapshotBytes)) {
            long peak = session.peakEstimatedBytes();
            session.releasePlanTempBytes();
            return CaptureOutcome.budgetExceeded(peak,
                "Level-1 planned peak exceeded unified hard budget (" + peak
                    + " > " + session.budget().hardBudgetBytes() + " bytes)");
        }
        session.updatePlanTempBytes(tempBytes);

        // TSC03: 在后台规划阶段直接预构建 long[]，消除世界线程 O(N) 初始化复制
        long[] packed = new long[columns.size()];
        int pkIdx = 0;
        for (Long k : columns) {
            packed[pkIdx++] = k;
        }

        long planNs = System.nanoTime() - t0;
        if (columns.isEmpty()) {
            ColumnCapturePlan empty = new ColumnCapturePlan(
                Set.of(), new long[0], 0, 256L, session.currentBudgetStatus(), 0, 0, 0, 0, 0L, planNs);
            return CaptureOutcome.complete(empty, 256L, session.currentBudgetStatus(), true);
        }

        long aabbWidth = (long) bounds[1] - bounds[0] + 1L;
        long aabbDepth = (long) bounds[3] - bounds[2] + 1L;
        long aabbCols = Math.max(0L, aabbWidth) * Math.max(0L, aabbDepth);

        // P643-02 / BCG04: 在后台规划阶段按唯一 Chunk 先去重再扩展 ±1 邻域，消除控制线程 O(9×columns) 交付尖峰
        Set<Long> dependentChunks = computeDependentChunksWithNeighborMarginFromColumns(packed);

        ColumnCapturePlan plan = new ColumnCapturePlan(
            columns,
            packed,
            tiles.size(),
            estimatedSnapshotBytes,
            session.currentBudgetStatus(),
            bounds[0],
            bounds[1],
            bounds[2],
            bounds[3],
            aabbCols,
            planNs,
            dependentChunks);
        return CaptureOutcome.complete(plan, estimatedSnapshotBytes, session.currentBudgetStatus(), true);
    }

    /** 兼容旧调用：直接返回 Level-2 规划结果。 */
    public static VolumeCapturePlan planVolumes(
            RoadNetwork network,
            Map<String, Integer> nodeElevations,
            ICoordinateService frozenCoordinates,
            RoadSystemConfig config,
            RoadColumnTerrainSnapshot columnSnapshot,
            RoadTerrainMemoryBudget budget,
            RoadPreviewCancellationToken cancellationToken) {
        RoadTerrainMemoryBudget effectiveBudget = budget != null ? budget : RoadTerrainMemoryBudget.DEFAULT;
        RequestBudgetSession session = effectiveBudget.newRequestSession();
        if (columnSnapshot != null) {
            session.updateColumnSnapshotBytes(columnSnapshot.estimatedMemoryBytes());
        }
        CaptureOutcome<VolumeCapturePlan> outcome = planVolumesWithBudget(
            network, nodeElevations, frozenCoordinates, config, columnSnapshot, session, cancellationToken);
        if (outcome.isCaptureFinished()) {
            return outcome.snapshot();
        }
        return new VolumeCapturePlan(List.of(), 0L, 0, outcome.estimatedBytes(), outcome.estimatedBytes(),
            outcome.budgetStatus(), 0L, 0L, 0L);
    }

    /**
     * TSF06: 基于节点高程、道路纵断面与 Level-1 列级快照规划稀疏 Level-2 体素捕获计划，
     * 在规划过程中动态检查统一请求预算与取消令牌。
     */
    public static CaptureOutcome<VolumeCapturePlan> planVolumesWithBudget(
            RoadNetwork network,
            Map<String, Integer> nodeElevations,
            ICoordinateService frozenCoordinates,
            RoadSystemConfig config,
            RoadColumnTerrainSnapshot columnSnapshot,
            RequestBudgetSession budgetSession,
            RoadPreviewCancellationToken cancellationToken) {
        RequestBudgetSession session = budgetSession != null
            ? budgetSession
            : RoadTerrainMemoryBudget.DEFAULT.newRequestSession();
        RoadPreviewCancellationToken cancel = cancellationToken != null
            ? cancellationToken
            : RoadPreviewCancellationToken.none();
        if (cancel.isCancelled()) {
            return CaptureOutcome.cancelled(session.currentEstimatedBytes(), cancel.reason());
        }

        long t0 = System.nanoTime();
        long level1Bytes = columnSnapshot != null ? columnSnapshot.estimatedMemoryBytes() : 0L;
        if (network == null) {
            long combined = level1Bytes + 256L;
            VolumeCapturePlan empty = new VolumeCapturePlan(
                List.of(), 0L, 0, 256L, combined, session.currentBudgetStatus(), 0L, 0L, System.nanoTime() - t0);
            return CaptureOutcome.complete(empty, combined, session.currentBudgetStatus(), true);
        }

        int worldBottomY = columnSnapshot != null ? columnSnapshot.worldBottomY() : -64;
        int worldTopExclusiveY = columnSnapshot != null ? columnSnapshot.worldTopExclusiveY() : 320;

        double globalSlopeMaxRun = (config != null && config.isIncludeSlopeBatter())
            ? Math.max(0.0, config.getSlopeBatterMaxRunBlocks())
            : 0.0;
        int aboveDeckMargin = computeAboveDeckMargin(config);
        int belowDeckMargin = DEFAULT_SUBGRADE_BELOW_BLOCKS;

        Map<Long, int[]> yRangeByColumn = new HashMap<>();
        Set<Long> sections = new HashSet<>();
        int[] xzBounds = new int[] { Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE };
        int[] opCounter = new int[1];

        var localScope = RoadStationingReadCache.activeFor(network) == null
            ? new RoadStationingReadCache(network).activate()
            : null;
        try {
            for (RoadNode node : network.getNodes().values()) {
                if (cancel.isCancelled()) {
                    session.releasePlanTempBytes();
                    return CaptureOutcome.cancelled(session.currentEstimatedBytes(), cancel.reason());
                }
                if (node == null || node.getPosition() == null) {
                    continue;
                }
                BlockPos bp = WorldCoordinateUtils.canvasToBlockXZ(node.getPosition(), frozenCoordinates);
                int nodeY = resolveNodeElevation(node, nodeElevations, columnSnapshot, bp.getX(), bp.getZ());
                int nodeAboveMargin = Math.max(aboveDeckMargin, JUNCTION_DECORATION_CLEARANCE_ABOVE_GROUND + 4);
                if (node.isGradeSeparated() || node.isStackGradeSeparated()) {
                    double clearance = config != null ? config.getDefaultCrossingClearance() : 5.0;
                    nodeAboveMargin = Math.max(nodeAboveMargin,
                        JUNCTION_DECORATION_CLEARANCE_ABOVE_GROUND + (int) Math.ceil(clearance) + 6);
                }
                double nodeSlopeRun = computeMaxNodeSlopeRun(network, node, config, globalSlopeMaxRun);
                double nodeRadius = Math.max(
                    node.getEffectivePlazaRadius(4.0),
                    node.getEffectiveCornerRadius(0.0)) + nodeSlopeRun + STRUCTURE_HORIZONTAL_MARGIN_BLOCKS;
                int r = Math.max(2, (int) Math.ceil(nodeRadius));
                if (!expandDiskYRangeBudgeted(yRangeByColumn, sections, xzBounds, bp.getX(), bp.getZ(), r,
                        nodeY, nodeY, belowDeckMargin, nodeAboveMargin, columnSnapshot, worldBottomY, worldTopExclusiveY,
                        session, cancel, opCounter)) {
                    long peak = session.peakEstimatedBytes();
                    session.releasePlanTempBytes();
                    if (cancel.isCancelled()) {
                        return CaptureOutcome.cancelled(peak, cancel.reason());
                    }
                    return CaptureOutcome.budgetExceeded(peak,
                        "Level-2 volume planning exceeded unified hard budget (" + peak
                            + " > " + session.budget().hardBudgetBytes() + " bytes)");
                }
            }

            for (RoadEdge edge : network.getEdges().values()) {
                if (cancel.isCancelled()) {
                    session.releasePlanTempBytes();
                    return CaptureOutcome.cancelled(session.currentEstimatedBytes(), cancel.reason());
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
                BlockPos startBp = WorldCoordinateUtils.canvasToBlockXZ(path.getFirst(), frozenCoordinates);
                BlockPos endBp = WorldCoordinateUtils.canvasToBlockXZ(path.getLast(), frozenCoordinates);
                int startY = resolveNodeElevation(startNode, nodeElevations, columnSnapshot, startBp.getX(), startBp.getZ());
                int endY = resolveNodeElevation(endNode, nodeElevations, columnSnapshot, endBp.getX(), endBp.getZ());
                // TSF05: 纳入平滑竖曲线与坡度限制导致的中段偏离以及手动纵断面 PVI 高程极值
                int chordSlack = Math.max(8, Math.min(20, Math.abs(endY - startY) / 2));
                int[] pviMinMax = resolveRoadManualProfileMinMax(network.getRoadForEdge(edge));
                int edgeBelowMargin = belowDeckMargin + chordSlack;
                int edgeAboveMargin = aboveDeckMargin + chordSlack;
                if (startNode != null && (startNode.isGradeSeparated() || startNode.isStackGradeSeparated())
                        || endNode != null && (endNode.isGradeSeparated() || endNode.isStackGradeSeparated())) {
                    double clearance = config != null ? config.getDefaultCrossingClearance() : 5.0;
                    edgeAboveMargin = Math.max(edgeAboveMargin,
                        JUNCTION_DECORATION_CLEARANCE_ABOVE_GROUND + (int) Math.ceil(clearance) + 6);
                }

                double maxHalfWidth = computeMaxEdgeHalfWidth(network, edge, config);
                double edgeSlopeRun = computeMaxEdgeSlopeRun(network, edge, config, globalSlopeMaxRun);
                int corridorRadius = Math.max(2, (int) Math.ceil(
                    maxHalfWidth + edgeSlopeRun + STRUCTURE_HORIZONTAL_MARGIN_BLOCKS));
                int n = path.size();
                BlockPos prev = null;
                int prevMinRefY = startY;
                int prevMaxRefY = startY;
                for (int i = 0; i < n; i++) {
                    Vec2d pt = path.get(i);
                    if (pt == null) {
                        continue;
                    }
                    double t = n > 1 ? (double) i / (double) (n - 1) : 0.0;
                    int currY = (int) Math.round(startY + (endY - startY) * t);
                    int currMinRefY = pviMinMax != null ? Math.min(currY, pviMinMax[0]) : currY;
                    int currMaxRefY = pviMinMax != null ? Math.max(currY, pviMinMax[1]) : currY;
                    BlockPos curr = WorldCoordinateUtils.canvasToBlockXZ(pt, frozenCoordinates);
                    boolean ok = (prev == null)
                        ? expandDiskYRangeBudgeted(yRangeByColumn, sections, xzBounds, curr.getX(), curr.getZ(),
                            corridorRadius, currMinRefY, currMaxRefY, edgeBelowMargin, edgeAboveMargin,
                            columnSnapshot, worldBottomY, worldTopExclusiveY, session, cancel, opCounter)
                        : expandCapsuleYRangeBudgeted(yRangeByColumn, sections, xzBounds,
                            prev.getX(), prev.getZ(), prevMinRefY, prevMaxRefY,
                            curr.getX(), curr.getZ(), currMinRefY, currMaxRefY,
                            corridorRadius, edgeBelowMargin, edgeAboveMargin, columnSnapshot,
                            worldBottomY, worldTopExclusiveY, session, cancel, opCounter);
                    if (!ok) {
                        long peak = session.peakEstimatedBytes();
                        session.releasePlanTempBytes();
                        if (cancel.isCancelled()) {
                            return CaptureOutcome.cancelled(peak, cancel.reason());
                        }
                        return CaptureOutcome.budgetExceeded(peak,
                            "Level-2 volume planning exceeded unified hard budget (" + peak
                                + " > " + session.budget().hardBudgetBytes() + " bytes)");
                    }
                    prev = curr;
                    prevMinRefY = currMinRefY;
                    prevMaxRefY = currMaxRefY;
                }
            }
        } finally {
            if (localScope != null) {
                localScope.close();
            }
        }

        if (yRangeByColumn.isEmpty()) {
            long combined = level1Bytes + 256L;
            VolumeCapturePlan empty = new VolumeCapturePlan(
                List.of(), 0L, 0, 256L, combined, session.currentBudgetStatus(), 0L, 0L, System.nanoTime() - t0);
            return CaptureOutcome.complete(empty, combined, session.currentBudgetStatus(), true);
        }

        List<ColumnYRange> ranges = new ArrayList<>(yRangeByColumn.size());
        long plannedVoxels = 0L;
        for (Map.Entry<Long, int[]> entry : yRangeByColumn.entrySet()) {
            long key = entry.getKey();
            int wx = RoadColumnTerrainSnapshot.unpackColumnX(key);
            int wz = RoadColumnTerrainSnapshot.unpackColumnZ(key);
            int minY = entry.getValue()[0];
            int maxY = entry.getValue()[1];
            ranges.add(new ColumnYRange(wx, wz, minY, maxY));
            plannedVoxels += (long) (maxY - minY + 1);
        }

        long level2Bytes = 256L + (long) sections.size() * RoadVolumeTerrainSnapshot.ESTIMATED_BYTES_PER_SECTION;
        long tempBytes = estimateL2PlanTempBytes(yRangeByColumn.size(), sections.size());
        if (!session.updatePlanTempBytes(tempBytes + level2Bytes)) {
            long peak = session.peakEstimatedBytes();
            session.releasePlanTempBytes();
            return CaptureOutcome.budgetExceeded(peak,
                "Level-2 planned peak exceeded unified hard budget (" + peak
                    + " > " + session.budget().hardBudgetBytes() + " bytes)");
        }
        session.updatePlanTempBytes(tempBytes);

        long combinedBytes = level1Bytes + level2Bytes;
        long aabbWidth = Math.max(0L, (long) xzBounds[1] - xzBounds[0] + 1L);
        long aabbDepth = Math.max(0L, (long) xzBounds[3] - xzBounds[2] + 1L);
        long worldHeight = Math.max(1L, (long) worldTopExclusiveY - worldBottomY);
        long aabbVoxels = aabbWidth * aabbDepth * worldHeight;
        long aabbSectionsX = (aabbWidth + 15L) / 16L;
        long aabbSectionsZ = (aabbDepth + 15L) / 16L;
        long aabbSectionsY = (worldHeight + 15L) / 16L;
        long aabbBytes = 256L + (aabbSectionsX * aabbSectionsZ * aabbSectionsY)
            * RoadVolumeTerrainSnapshot.ESTIMATED_BYTES_PER_SECTION;

        // P643-02 / BCG04: 在后台规划阶段按唯一 Chunk 先去重再扩展 ±1 邻域
        Set<Long> dependentChunks = computeDependentChunksWithNeighborMarginFromRanges(ranges);

        VolumeCapturePlan plan = new VolumeCapturePlan(
            ranges,
            plannedVoxels,
            sections.size(),
            level2Bytes,
            combinedBytes,
            session.currentBudgetStatus(),
            aabbVoxels,
            aabbBytes,
            System.nanoTime() - t0,
            dependentChunks);
        return CaptureOutcome.complete(plan, combinedBytes, session.currentBudgetStatus(), true);
    }

    private static Set<Long> computeDependentChunksWithNeighborMarginFromColumns(long[] packedColumns) {
        if (packedColumns == null || packedColumns.length == 0) {
            return Set.of();
        }
        Set<Long> baseChunks = new HashSet<>();
        for (long colKey : packedColumns) {
            int cx = RoadColumnTerrainSnapshot.unpackColumnX(colKey) >> 4;
            int cz = RoadColumnTerrainSnapshot.unpackColumnZ(colKey) >> 4;
            baseChunks.add(RoadColumnTerrainSnapshot.packChunk(cx, cz));
        }
        return expandUniqueChunksWithNeighborMargin(baseChunks);
    }

    private static Set<Long> computeDependentChunksWithNeighborMarginFromRanges(List<ColumnYRange> ranges) {
        if (ranges == null || ranges.isEmpty()) {
            return Set.of();
        }
        Set<Long> baseChunks = new HashSet<>();
        for (ColumnYRange range : ranges) {
            baseChunks.add(RoadColumnTerrainSnapshot.packChunk(range.worldX() >> 4, range.worldZ() >> 4));
        }
        return expandUniqueChunksWithNeighborMargin(baseChunks);
    }

    private static Set<Long> expandUniqueChunksWithNeighborMargin(Set<Long> uniqueBaseChunks) {
        if (uniqueBaseChunks.isEmpty()) {
            return Set.of();
        }
        Set<Long> expanded = new HashSet<>(uniqueBaseChunks.size() * 4);
        for (long packedChunk : uniqueBaseChunks) {
            int cx = RoadColumnTerrainSnapshot.unpackChunkX(packedChunk);
            int cz = RoadColumnTerrainSnapshot.unpackChunkZ(packedChunk);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    expanded.add(com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch.packChunkKey(
                        (cx + dx) << 4, (cz + dz) << 4));
                }
            }
        }
        return Set.copyOf(expanded);
    }

    private static long estimateL1PlanTempBytes(int colCount, int tileCount) {
        return colCount * BYTES_PER_PLAN_COLUMN_ENTRY + tileCount * BYTES_PER_PLAN_TILE_ENTRY;
    }

    private static long estimateL2PlanTempBytes(int rangeCount, int sectionCount) {
        return rangeCount * BYTES_PER_VOLUME_RANGE_ENTRY + sectionCount * BYTES_PER_PLAN_SECTION_ENTRY;
    }

    private static int computeAboveDeckMargin(RoadSystemConfig config) {
        int tunnelThreshold = config != null
            ? Math.max(0, com.plot.plugin.road.pipeline.construction.RoadConstructionHeuristics.tunnelThreshold(config))
            : 0;
        // 路口倒圆角可延伸至相连边走廊，JunctionTerrainClearance.clearOverheadColumn 始终向上扫描至 cellY + max(24, tunnelThreshold)
        int margin = Math.max(DEFAULT_CLEARANCE_ABOVE_DECK_BLOCKS,
            Math.max(JUNCTION_DECORATION_CLEARANCE_ABOVE_GROUND, tunnelThreshold) + 2);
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

    /** 合并单条道路横断面覆盖与变截面站点的最大边坡放坡水平延伸（含 +2 格边界探针余量）。 */
    private static double computeMaxEdgeSlopeRun(
            RoadNetwork network, RoadEdge edge, RoadSystemConfig config, double fallbackGlobalRun) {
        double maxRun = fallbackGlobalRun;
        if (config != null && edge != null) {
            var resolved = RoadModelUtils.resolveCrossSection(network, edge, config);
            if (resolved.includeSlopeBatter) {
                maxRun = Math.max(maxRun, resolved.slopeBatterMaxRunBlocks);
            }
            Road road = network.getRoadForEdge(edge);
            if (road != null && road.getVariableCrossSections() != null
                    && !road.getVariableCrossSections().isEmpty()) {
                for (var stationSection : road.getVariableCrossSections().getStations()) {
                    if (stationSection != null && stationSection.getCrossSection() != null) {
                        var stationResolved = stationSection.getCrossSection().resolve(config);
                        if (stationResolved.includeSlopeBatter) {
                            maxRun = Math.max(maxRun, stationResolved.slopeBatterMaxRunBlocks);
                        }
                    }
                }
            }
        }
        return maxRun > 0.0 ? maxRun + 2.0 : 0.0;
    }

    private static double computeMaxNodeSlopeRun(
            RoadNetwork network, RoadNode node, RoadSystemConfig config, double fallbackGlobalRun) {
        double maxRun = fallbackGlobalRun > 0.0 ? fallbackGlobalRun + 2.0 : 0.0;
        if (network == null || node == null) {
            return maxRun;
        }
        for (String edgeId : node.getConnectedEdgeIds()) {
            RoadEdge edge = network.getEdge(edgeId);
            if (edge != null) {
                maxRun = Math.max(maxRun, computeMaxEdgeSlopeRun(network, edge, config, fallbackGlobalRun));
            }
        }
        return maxRun;
    }

    private static boolean rasterizeDiskBudgeted(
            Set<Long> columns, Set<Long> tiles, int[] bounds, int cx, int cz, int radius,
            RequestBudgetSession session, RoadPreviewCancellationToken cancel, int[] opCounter) {
        int r2 = radius * radius;
        for (int dz = -radius; dz <= radius; dz++) {
            int z = cz + dz;
            for (int dx = -radius; dx <= radius; dx++) {
                if (dx * dx + dz * dz > r2) {
                    continue;
                }
                addColumn(columns, tiles, bounds, cx + dx, z);
                if ((++opCounter[0] & 0x3FF) == 0) {
                    if (cancel.isCancelled()) {
                        return false;
                    }
                    long estTemp = estimateL1PlanTempBytes(columns.size(), tiles.size());
                    long estSnap = 256L + (long) tiles.size() * RoadColumnTerrainSnapshot.ESTIMATED_BYTES_PER_TILE;
                    if (!session.updatePlanTempBytes(estTemp + estSnap)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean rasterizeCapsuleBudgeted(
            Set<Long> columns, Set<Long> tiles, int[] bounds,
            int x0, int z0, int x1, int z1, int radius,
            RequestBudgetSession session, RoadPreviewCancellationToken cancel, int[] opCounter) {
        double dx = x1 - x0;
        double dz = z1 - z0;
        double len = Math.hypot(dx, dz);
        int steps = Math.max(1, (int) Math.ceil(len / Math.max(1.0, radius * 0.5)));
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / (double) steps;
            int px = (int) Math.round(x0 + dx * t);
            int pz = (int) Math.round(z0 + dz * t);
            if (!rasterizeDiskBudgeted(columns, tiles, bounds, px, pz, radius, session, cancel, opCounter)) {
                return false;
            }
        }
        return true;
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

    private static int[] resolveRoadManualProfileMinMax(Road road) {
        if (road == null || road.getVerticalAlignment() == null || road.getVerticalAlignment().isEmpty()) {
            return null;
        }
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;
        for (var pvi : road.getVerticalAlignment().getPvis()) {
            if (pvi != null) {
                int y = (int) Math.round(pvi.getElevation());
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
            }
        }
        return minY <= maxY ? new int[] { minY, maxY } : null;
    }

    private static boolean expandDiskYRangeBudgeted(
            Map<Long, int[]> yRangeByColumn,
            Set<Long> sections,
            int[] xzBounds,
            int cx,
            int cz,
            int radius,
            int minRefY,
            int maxRefY,
            int belowMargin,
            int aboveMargin,
            RoadColumnTerrainSnapshot columnSnapshot,
            int worldBottomY,
            int worldTopExclusiveY,
            RequestBudgetSession session,
            RoadPreviewCancellationToken cancel,
            int[] opCounter) {
        int r2 = radius * radius;
        for (int dz = -radius; dz <= radius; dz++) {
            int wz = cz + dz;
            for (int dx = -radius; dx <= radius; dx++) {
                if (dx * dx + dz * dz > r2) {
                    continue;
                }
                int wx = cx + dx;
                expandColumnYRange(yRangeByColumn, sections, xzBounds, wx, wz, minRefY, maxRefY,
                    belowMargin, aboveMargin, columnSnapshot, worldBottomY, worldTopExclusiveY);
                if ((++opCounter[0] & 0x3FF) == 0) {
                    if (cancel.isCancelled()) {
                        return false;
                    }
                    long estTemp = estimateL2PlanTempBytes(yRangeByColumn.size(), sections.size());
                    long estSnap = 256L + (long) sections.size() * RoadVolumeTerrainSnapshot.ESTIMATED_BYTES_PER_SECTION;
                    if (!session.updatePlanTempBytes(estTemp + estSnap)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean expandCapsuleYRangeBudgeted(
            Map<Long, int[]> yRangeByColumn,
            Set<Long> sections,
            int[] xzBounds,
            int x0, int z0, int minRefY0, int maxRefY0,
            int x1, int z1, int minRefY1, int maxRefY1,
            int radius,
            int belowMargin,
            int aboveMargin,
            RoadColumnTerrainSnapshot columnSnapshot,
            int worldBottomY,
            int worldTopExclusiveY,
            RequestBudgetSession session,
            RoadPreviewCancellationToken cancel,
            int[] opCounter) {
        double dx = x1 - x0;
        double dz = z1 - z0;
        double len = Math.hypot(dx, dz);
        int steps = Math.max(1, (int) Math.ceil(len / Math.max(1.0, radius * 0.5)));
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / (double) steps;
            int px = (int) Math.round(x0 + dx * t);
            int pz = (int) Math.round(z0 + dz * t);
            int pMin = (int) Math.round(minRefY0 + (minRefY1 - minRefY0) * t);
            int pMax = (int) Math.round(maxRefY0 + (maxRefY1 - maxRefY0) * t);
            if (!expandDiskYRangeBudgeted(yRangeByColumn, sections, xzBounds, px, pz, radius, pMin, pMax,
                    belowMargin, aboveMargin, columnSnapshot, worldBottomY, worldTopExclusiveY,
                    session, cancel, opCounter)) {
                return false;
            }
        }
        return true;
    }

    private static void expandColumnYRange(
            Map<Long, int[]> yRangeByColumn,
            Set<Long> sections,
            int[] xzBounds,
            int wx,
            int wz,
            int minRefY,
            int maxRefY,
            int belowMargin,
            int aboveMargin,
            RoadColumnTerrainSnapshot columnSnapshot,
            int worldBottomY,
            int worldTopExclusiveY) {
        int groundY = minRefY;
        int colTopY = maxRefY;
        if (columnSnapshot != null) {
            OptionalInt g = columnSnapshot.groundSurfaceY(wx, wz);
            if (g.isPresent()) {
                groundY = g.getAsInt();
            }
            if (columnSnapshot.isChunkLoaded(wx, wz)) {
                colTopY = columnSnapshot.columnTopY(wx, wz);
            }
        }
        int minY = Math.max(worldBottomY, Math.min(minRefY - belowMargin, groundY - belowMargin));
        // 挖方段（groundY > minRefY）路口清障会向上扫描至 Math.max(colTopY, groundY + 24) 清理悬空装饰/树冠
        int groundClearTop = groundY > minRefY ? groundY + 24 : groundY + 4;
        int maxY = Math.min(worldTopExclusiveY - 1, Math.max(Math.max(maxRefY + aboveMargin, groundClearTop), colTopY + 2));
        if (maxY < minY) {
            return;
        }
        long colKey = RoadColumnTerrainSnapshot.packColumn(wx, wz);
        int[] existing = yRangeByColumn.get(colKey);
        int sx = Math.floorDiv(wx, 16);
        int sz = Math.floorDiv(wz, 16);
        if (existing == null) {
            yRangeByColumn.put(colKey, new int[] { minY, maxY });
            if (wx < xzBounds[0]) xzBounds[0] = wx;
            if (wx > xzBounds[1]) xzBounds[1] = wx;
            if (wz < xzBounds[2]) xzBounds[2] = wz;
            if (wz > xzBounds[3]) xzBounds[3] = wz;
            for (int sy = Math.floorDiv(minY, 16); sy <= Math.floorDiv(maxY, 16); sy++) {
                sections.add(RoadVolumeTerrainSnapshot.packSection(sx, sy, sz));
            }
        } else {
            int oldMinSy = Math.floorDiv(existing[0], 16);
            int oldMaxSy = Math.floorDiv(existing[1], 16);
            if (minY < existing[0]) {
                existing[0] = minY;
                for (int sy = Math.floorDiv(minY, 16); sy < oldMinSy; sy++) {
                    sections.add(RoadVolumeTerrainSnapshot.packSection(sx, sy, sz));
                }
            }
            if (maxY > existing[1]) {
                existing[1] = maxY;
                for (int sy = oldMaxSy + 1; sy <= Math.floorDiv(maxY, 16); sy++) {
                    sections.add(RoadVolumeTerrainSnapshot.packSection(sx, sy, sz));
                }
            }
        }
    }
}
