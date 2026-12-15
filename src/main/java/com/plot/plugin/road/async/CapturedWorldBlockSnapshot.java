package com.plot.plugin.road.async;

import com.plot.api.world.IBlockProjectionService;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.PlacementReadiness;
import com.plot.plugin.road.JunctionBlocks;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidPrimitive;
import com.plot.plugin.road.solid.RoadVoxelRasterizer;
import net.minecraft.util.math.BlockPos;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * APB01 / APB08 / APB10: 在客户端主线程 / 世界所属线程预先捕获全网聚合所需的真实世界原始方块状态快照。
 * <p>
 * APB08 严格语义契约：
 * <ul>
 *   <li>{@code getBlockIdAt(pos)} 仅查询 {@code blockIdsByPos}，绝不跨 Map 回退到 {@code setBlockArgsByPos}；</li>
 *   <li>{@code getSetBlockArgumentAt(pos)} 仅查询 {@code setBlockArgsByPos}，绝不跨 Map 回退到 {@code blockIdsByPos}；</li>
 *   <li>任何未捕获坐标或类型缺失均立即 fail-closed 抛出 {@link IllegalStateException}，绝不回退实时 World 读取。</li>
 * </ul>
 */
public final class CapturedWorldBlockSnapshot {
    private final Map<BlockPos, String> blockIdsByPos;
    private final Map<BlockPos, String> setBlockArgsByPos;
    private final int rawBlockIdQueries;
    private final int rawSetBlockArgQueries;
    private final long captureNanos;
    private final boolean allowPreviewUndoPlaceholder;

    private CapturedWorldBlockSnapshot(
            Map<BlockPos, String> blockIdsByPos,
            Map<BlockPos, String> setBlockArgsByPos,
            int rawBlockIdQueries,
            int rawSetBlockArgQueries,
            long captureNanos,
            boolean allowPreviewUndoPlaceholder) {
        this.blockIdsByPos = Collections.unmodifiableMap(blockIdsByPos);
        this.setBlockArgsByPos = Collections.unmodifiableMap(setBlockArgsByPos);
        this.rawBlockIdQueries = rawBlockIdQueries;
        this.rawSetBlockArgQueries = rawSetBlockArgQueries;
        this.captureNanos = captureNanos;
        this.allowPreviewUndoPlaceholder = allowPreviewUndoPlaceholder;
    }

    public static CapturedWorldBlockSnapshot empty() {
        return new CapturedWorldBlockSnapshot(Map.of(), Map.of(), 0, 0, 0L, false);
    }

    /**
     * P643-03 / BCG02: 预览聚合专用轻量世界方块快照。
     * <p>
     * 路口光栅化已通过 {@code getPreviewUndoPlaceholderBlockIdAt} 显式使用撤销占位语义（不触发真实世界读取），
     * 本方法仅对真正参与路灯放置与避让决策的去重路灯候选位置采集 {@code getSetBlockArgumentAt}，
     * 显著降低大规模路网控制线程聚合前同步采集耗时。
     */
    public static CapturedWorldBlockSnapshot captureForPreviewAggregation(
            Iterable<RoadGenerationResult> edgeResults,
            ICoordinateService coordinates,
            IBlockProjectionService liveProjection) {
        if (liveProjection == null || coordinates == null) {
            return new CapturedWorldBlockSnapshot(Map.of(), Map.of(), 0, 0, 0L, true);
        }
        long started = System.nanoTime();
        Map<BlockPos, String> setBlockArgs = new HashMap<>();
        int rawSetBlockArgs = 0;
        if (edgeResults != null) {
            for (RoadGenerationResult edgeResult : edgeResults) {
                if (edgeResult == null || edgeResult.roadLampCandidates.isEmpty()) {
                    continue;
                }
                for (var lamp : edgeResult.roadLampCandidates) {
                    if (lamp == null) {
                        continue;
                    }
                    for (var voxel : lamp.captureVoxels()) {
                        BlockPos pos = voxel.position();
                        if (pos == null) {
                            continue;
                        }
                        rawSetBlockArgs++;
                        BlockPos key = pos.toImmutable();
                        if (!setBlockArgs.containsKey(key)) {
                            setBlockArgs.put(key, liveProjection.getSetBlockArgumentAt(key));
                        }
                    }
                }
            }
        }
        return new CapturedWorldBlockSnapshot(
            Map.of(), setBlockArgs, 0, rawSetBlockArgs, System.nanoTime() - started, true);
    }

    /**
     * 在主线程/世界线程精确捕获聚合阶段会读取的所有位置，并记录 APB10 诊断统计（去重前后查询数与读取耗时）。
     */
    public static CapturedWorldBlockSnapshot captureForAggregation(
            Iterable<RoadGenerationResult> edgeResults,
            Map<String, JunctionBlocks> junctionResults,
            ICoordinateService coordinates,
            IBlockProjectionService liveProjection) {
        if (liveProjection == null || coordinates == null) {
            return empty();
        }
        long started = System.nanoTime();
        Map<BlockPos, String> blockIds = new HashMap<>();
        Map<BlockPos, String> setBlockArgs = new HashMap<>();
        int rawBlockIds = 0;
        int rawSetBlockArgs = 0;

        if (junctionResults != null && !junctionResults.isEmpty()) {
            for (JunctionBlocks jb : junctionResults.values()) {
                if (jb == null) {
                    continue;
                }
                rawBlockIds += captureSolidPrimitives(jb.getSolids().primitives(), coordinates, liveProjection, blockIds);
                rawBlockIds += captureSolidPrimitives(jb.getElevatedSolids().primitives(), coordinates, liveProjection, blockIds);
            }
        }
        if (edgeResults != null) {
            for (RoadGenerationResult edgeResult : edgeResults) {
                if (edgeResult == null || edgeResult.roadLampCandidates.isEmpty()) {
                    continue;
                }
                for (var lamp : edgeResult.roadLampCandidates) {
                    if (lamp == null) {
                        continue;
                    }
                    for (var voxel : lamp.captureVoxels()) {
                        BlockPos pos = voxel.position();
                        if (pos == null) {
                            continue;
                        }
                        rawSetBlockArgs++;
                        BlockPos key = pos.toImmutable();
                        if (!setBlockArgs.containsKey(key)) {
                            setBlockArgs.put(key, liveProjection.getSetBlockArgumentAt(key));
                        }
                    }
                }
            }
        }
        return new CapturedWorldBlockSnapshot(
            blockIds, setBlockArgs, rawBlockIds, rawSetBlockArgs, System.nanoTime() - started, false);
    }

    private static int captureSolidPrimitives(
            Iterable<RoadSolidPrimitive> primitives,
            ICoordinateService coordinates,
            IBlockProjectionService liveProjection,
            Map<BlockPos, String> blockIds) {
        if (primitives == null) {
            return 0;
        }
        int raw = 0;
        for (RoadSolidPrimitive primitive : primitives) {
            if (primitive == null || primitive.planPoint() == null) {
                continue;
            }
            raw++;
            BlockPos pos = RoadVoxelRasterizer.toBlockPos(
                primitive.planPoint(), primitive.elevation(), coordinates).toImmutable();
            if (!blockIds.containsKey(pos)) {
                blockIds.put(pos, liveProjection.getBlockIdAt(pos));
            }
        }
        return raw;
    }

    public int capturedBlockIdCount() {
        return blockIdsByPos.size();
    }

    public int capturedSetBlockArgCount() {
        return setBlockArgsByPos.size();
    }

    public int rawBlockIdQueryCount() {
        return rawBlockIdQueries;
    }

    public int rawSetBlockArgQueryCount() {
        return rawSetBlockArgQueries;
    }

    public int totalRawQueryCount() {
        return rawBlockIdQueries + rawSetBlockArgQueries;
    }

    public long captureNanos() {
        return captureNanos;
    }

    /** BJG01: 返回本次世界方块快照涉及的全部区块键（与 RoadCorridorTerrainPrefetch.packChunkKey 同形）。 */
    public java.util.Set<Long> capturedChunkKeys() {
        if (blockIdsByPos.isEmpty() && setBlockArgsByPos.isEmpty()) {
            return java.util.Set.of();
        }
        java.util.Set<Long> chunks = new java.util.LinkedHashSet<>();
        for (BlockPos pos : blockIdsByPos.keySet()) {
            chunks.add(com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch.packChunkKey(pos.getX(), pos.getZ()));
        }
        for (BlockPos pos : setBlockArgsByPos.keySet()) {
            chunks.add(com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch.packChunkKey(pos.getX(), pos.getZ()));
        }
        return java.util.Set.copyOf(chunks);
    }

    /**
     * APB08: 严格语义隔离的只读快照投影服务。
     * {@code getBlockIdAt} 仅查 {@code blockIdsByPos}，{@code getSetBlockArgumentAt} 仅查 {@code setBlockArgsByPos}，
     * 严禁跨 Map 静默回退。
     */
    public IBlockProjectionService asSnapshotProjectionService() {
        return new IBlockProjectionService() {
            @Override
            public String getBlockIdAt(BlockPos pos) {
                if (pos == null) {
                    return null;
                }
                BlockPos key = pos.toImmutable();
                if (blockIdsByPos.containsKey(key)) {
                    return blockIdsByPos.get(key);
                }
                throw new IllegalStateException(
                    "APB08 fail-closed: background aggregation attempted uncaptured BlockId read getBlockIdAt(" + key + ")");
            }

            @Override
            public String getPreviewUndoPlaceholderBlockIdAt(BlockPos pos) {
                if (allowPreviewUndoPlaceholder) {
                    return "minecraft:air";
                }
                return getBlockIdAt(pos);
            }

            @Override
            public String getSetBlockArgumentAt(BlockPos pos) {
                if (pos == null) {
                    return null;
                }
                BlockPos key = pos.toImmutable();
                if (setBlockArgsByPos.containsKey(key)) {
                    return setBlockArgsByPos.get(key);
                }
                throw new IllegalStateException(
                    "APB08 fail-closed: background aggregation attempted uncaptured SetBlockArgument read getSetBlockArgumentAt(" + key + ")");
            }

            @Override
            public boolean setBlockAt(BlockPos pos, String blockId) {
                throw new IllegalStateException("APB08 fail-closed: background snapshot projection is read-only");
            }

            @Override
            public PlacementReadiness checkWorldModificationReadiness() {
                throw new IllegalStateException("APB08 fail-closed: background snapshot projection cannot check client readiness");
            }
        };
    }
}
