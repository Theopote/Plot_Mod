package com.plot.plugin.road.terrain.snapshot;

import com.plot.core.terrain.EngineeringTerrainBlockRole;
import com.plot.core.terrain.EngineeringTerrainService;
import com.plot.core.terrain.TerrainBlockReaders;
import com.plot.core.terrain.TerrainSampler;
import net.minecraft.block.BlockState;
import net.minecraft.block.FallingBlock;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.Objects;

/**
 * Phase 2.6.4.2B.1-Final (Section 10): 地形快照分阶段性能诊断与单次 BlockState 批量标志读取器。
 * <p>
 * 将规划/捕获/指纹/预算检查拆分为独立耗时与计数，同时提供 {@link VoxelFlagsReader} 接口，
 * 支持在世界所属线程中对每个坐标仅读取一次 {@link BlockState} 后独立派生全部 6 个工程标志
 * （共享底层读取，绝不合并六种属性的语义规则）。
 */
public record RoadTerrainSnapshotDiagnostics(
        long l1PlanNanos,
        long l1CaptureNanos,
        long l1FingerprintNanos,
        long l2PlanNanos,
        long l2CaptureNanos,
        long l2FingerprintNanos,
        long budgetCheckNanos,
        long level1Bytes,
        long level2Bytes,
        long estimatedPeakBytes,
        long underlyingBlockReads) {

    public long totalNanos() {
        return l1PlanNanos + l1CaptureNanos + l1FingerprintNanos
            + l2PlanNanos + l2CaptureNanos + l2FingerprintNanos;
    }

    /**
     * Section 10: 单点 6 标志一次性读取接口。
     */
    @FunctionalInterface
    public interface VoxelFlagsReader {
        /**
         * 对已加载区块中的 {@code (worldX, y, worldZ)} 独立评估全部 6 个 {@code RoadVolumeTerrainSnapshot.FLAG_*}。
         */
        byte readVoxelFlags(int worldX, int y, int worldZ);

        /** 本次读取底层触发的方块状态查询次数（默认 1 次，6 方法回退适配器为 6 次）。 */
        default int underlyingReadsPerVoxel() {
            return 1;
        }
    }

    /** 兼容任意 {@link TerrainSampler} 的 6 次独立调用适配器。 */
    public static VoxelFlagsReader fromTerrainSampler(TerrainSampler source) {
        Objects.requireNonNull(source, "source");
        return new VoxelFlagsReader() {
            @Override
            public byte readVoxelFlags(int worldX, int y, int worldZ) {
                byte flags = 0;
                if (source.isSolidBlock(worldX, y, worldZ)) {
                    flags |= RoadVolumeTerrainSnapshot.FLAG_ENGINEERING_SOLID;
                }
                if (source.isFluidBlock(worldX, y, worldZ)) {
                    flags |= RoadVolumeTerrainSnapshot.FLAG_FLUID;
                }
                if (source.isGravityAffectedBlock(worldX, y, worldZ)) {
                    flags |= RoadVolumeTerrainSnapshot.FLAG_GRAVITY;
                }
                if (source.isRoadClearableDecoration(worldX, y, worldZ)) {
                    flags |= RoadVolumeTerrainSnapshot.FLAG_DECORATION;
                }
                if (source.isConstructionVolumeObstruction(worldX, y, worldZ)) {
                    flags |= RoadVolumeTerrainSnapshot.FLAG_CONSTRUCTION_OBSTRUCTION;
                }
                if (source.isWireObstruction(worldX, y, worldZ)) {
                    flags |= RoadVolumeTerrainSnapshot.FLAG_WIRE_OBSTRUCTION;
                }
                return flags;
            }

            @Override
            public int underlyingReadsPerVoxel() {
                return 6;
            }
        };
    }

    /**
     * Section 10: 单次 {@link World#getBlockState} 读取 + 复用 {@link BlockPos.Mutable}，
     * 严格按 {@link EngineeringTerrainService} 原有语义独立派生全部 6 个体素标志。
     */
    public static VoxelFlagsReader singleReadFromWorld(World world) {
        Objects.requireNonNull(world, "world");
        var blockReader = TerrainBlockReaders.of(world);
        BlockPos.Mutable mutablePos = new BlockPos.Mutable();
        return new VoxelFlagsReader() {
            @Override
            public byte readVoxelFlags(int worldX, int y, int worldZ) {
                mutablePos.set(worldX, y, worldZ);
                BlockState state = world.getBlockState(mutablePos);
                if (state == null) {
                    return 0;
                }
                byte flags = 0;
                if (EngineeringTerrainService.isEngineeringTerrain(state)) {
                    flags |= RoadVolumeTerrainSnapshot.FLAG_ENGINEERING_SOLID;
                }
                if (!state.getFluidState().isEmpty()) {
                    flags |= RoadVolumeTerrainSnapshot.FLAG_FLUID;
                }
                if (state.getBlock() instanceof FallingBlock) {
                    flags |= RoadVolumeTerrainSnapshot.FLAG_GRAVITY;
                }
                if (EngineeringTerrainService.isClearableNaturalDecoration(blockReader, mutablePos, state)) {
                    flags |= RoadVolumeTerrainSnapshot.FLAG_DECORATION;
                }
                EngineeringTerrainBlockRole role = EngineeringTerrainService.classifyBlock(state);
                if (role != EngineeringTerrainBlockRole.AIR && role != EngineeringTerrainBlockRole.FLUID) {
                    flags |= RoadVolumeTerrainSnapshot.FLAG_CONSTRUCTION_OBSTRUCTION;
                    flags |= RoadVolumeTerrainSnapshot.FLAG_WIRE_OBSTRUCTION;
                }
                return flags;
            }

            @Override
            public int underlyingReadsPerVoxel() {
                return 1;
            }
        };
    }
}
