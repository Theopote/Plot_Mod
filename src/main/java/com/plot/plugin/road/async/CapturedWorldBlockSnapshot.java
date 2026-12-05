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
 * APB01: 在客户端主线程 / 世界所属线程预先捕获全网聚合（路口体素合并 + 路灯放置）所需的真实世界原始方块状态快照。
 * <p>
 * 后台线程仅通过 {@link #asSnapshotProjectionService()} 读取冻结的不可变 Map，
 * 绝不访问实时 {@code MinecraftClient} 或 {@code World}；若后台意外查询未捕获坐标，立即 fail-fast 抛出异常。
 */
public final class CapturedWorldBlockSnapshot {
    private final Map<BlockPos, String> blockIdsByPos;
    private final Map<BlockPos, String> setBlockArgsByPos;

    private CapturedWorldBlockSnapshot(
            Map<BlockPos, String> blockIdsByPos,
            Map<BlockPos, String> setBlockArgsByPos) {
        this.blockIdsByPos = Collections.unmodifiableMap(blockIdsByPos);
        this.setBlockArgsByPos = Collections.unmodifiableMap(setBlockArgsByPos);
    }

    public static CapturedWorldBlockSnapshot empty() {
        return new CapturedWorldBlockSnapshot(Map.of(), Map.of());
    }

    /**
     * 在主线程/世界线程精确捕获聚合阶段会读取的所有位置：
     * <ol>
     *   <li>所有 {@link JunctionBlocks} 实体（地面 + 立交上层）对应的世界方块 ID（供 {@code RoadVoxelRasterizer} 记录 {@code previousBlockId}）；</li>
     *   <li>所有 {@link RoadLampPlan} 候选体素对应的完整 {@code /setblock} 参数（供 {@code RoadLampPlacementPass} 判定空间可占性与原始方块）。</li>
     * </ol>
     */
    public static CapturedWorldBlockSnapshot captureForAggregation(
            Iterable<RoadGenerationResult> edgeResults,
            Map<String, JunctionBlocks> junctionResults,
            ICoordinateService coordinates,
            IBlockProjectionService liveProjection) {
        if (liveProjection == null || coordinates == null) {
            return empty();
        }
        Map<BlockPos, String> blockIds = new HashMap<>();
        Map<BlockPos, String> setBlockArgs = new HashMap<>();

        if (junctionResults != null && !junctionResults.isEmpty()) {
            for (JunctionBlocks jb : junctionResults.values()) {
                if (jb == null) {
                    continue;
                }
                captureSolidPrimitives(jb.getSolids().primitives(), coordinates, liveProjection, blockIds);
                captureSolidPrimitives(jb.getElevatedSolids().primitives(), coordinates, liveProjection, blockIds);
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
                    for (var voxel : lamp.voxels()) {
                        BlockPos pos = voxel.position();
                        if (pos == null) {
                            continue;
                        }
                        BlockPos key = pos.toImmutable();
                        if (!setBlockArgs.containsKey(key)) {
                            setBlockArgs.put(key, liveProjection.getSetBlockArgumentAt(key));
                        }
                    }
                }
            }
        }
        return new CapturedWorldBlockSnapshot(blockIds, setBlockArgs);
    }

    private static void captureSolidPrimitives(
            Iterable<RoadSolidPrimitive> primitives,
            ICoordinateService coordinates,
            IBlockProjectionService liveProjection,
            Map<BlockPos, String> blockIds) {
        if (primitives == null) {
            return;
        }
        for (RoadSolidPrimitive primitive : primitives) {
            if (primitive == null || primitive.planPoint() == null) {
                continue;
            }
            BlockPos pos = RoadVoxelRasterizer.toBlockPos(
                primitive.planPoint(), primitive.elevation(), coordinates).toImmutable();
            if (!blockIds.containsKey(pos)) {
                blockIds.put(pos, liveProjection.getBlockIdAt(pos));
            }
        }
    }

    public int capturedBlockIdCount() {
        return blockIdsByPos.size();
    }

    public int capturedSetBlockArgCount() {
        return setBlockArgsByPos.size();
    }

    /**
     * 返回仅允许读取已冻结快照的只读投影服务；后台线程任何越界读取或写入调用均会立即抛出 {@link IllegalStateException}。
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
                if (setBlockArgsByPos.containsKey(key)) {
                    return setBlockArgsByPos.get(key);
                }
                throw new IllegalStateException(
                    "APB01 fail-closed: background aggregation attempted uncaptured getBlockIdAt(" + key + ")");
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
                if (blockIdsByPos.containsKey(key)) {
                    return blockIdsByPos.get(key);
                }
                throw new IllegalStateException(
                    "APB01 fail-closed: background aggregation attempted uncaptured getSetBlockArgumentAt(" + key + ")");
            }

            @Override
            public boolean setBlockAt(BlockPos pos, String blockId) {
                throw new IllegalStateException("APB01 fail-closed: background snapshot projection is read-only");
            }

            @Override
            public PlacementReadiness checkWorldModificationReadiness() {
                throw new IllegalStateException("APB01 fail-closed: background snapshot projection cannot check client readiness");
            }
        };
    }
}
