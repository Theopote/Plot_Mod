package com.plot.plugin.road.terrain.snapshot;

import com.plot.core.terrain.EngineeringTerrainBlockRole;
import com.plot.core.terrain.EngineeringTerrainService;
import com.plot.core.terrain.TerrainBlockReader;
import com.plot.core.terrain.TerrainBlockReaders;
import com.plot.core.terrain.TerrainSampler;
import net.minecraft.block.BlockState;
import net.minecraft.block.FallingBlock;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Phase 2.6.4.2B.2 (Section 10 / TSF13): 地形快照分阶段性能诊断与真实底层读取计数。
 * <p>
 * TSF13: {@link #singleReadFromWorld(World)} 包装底层 {@link TerrainBlockReader} 精确统计
 * 实际发生的每一次 {@code World.getBlockState}（包含 {@code isClearableNaturalDecoration} 内部
 * 判定自然树时触发的邻近方块查询），不再以固定常数 1 代替真实底层读取次数。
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
     * Section 10 / TSF13: 单点 6 标志一次性读取接口，支持精确累计真实底层读取次数。
     */
    @FunctionalInterface
    public interface VoxelFlagsReader {
        /**
         * 对已加载区块中的 {@code (worldX, y, worldZ)} 独立评估全部 6 个 {@code RoadVolumeTerrainSnapshot.FLAG_*}。
         */
        byte readVoxelFlags(int worldX, int y, int worldZ);

        /**
         * 真实累计底层方块读取次数（默认 -1 表示未启用逐次计数，由调用方按 {@link #underlyingReadsPerVoxel()} 估算）。
         */
        default long actualUnderlyingReads() {
            return -1L;
        }

        /** 未启用逐次计数时的回退估算值（6 方法适配器为 6）。 */
        default int underlyingReadsPerVoxel() {
            return 1;
        }
    }

    /** 兼容任意 {@link TerrainSampler} 的 6 次独立调用适配器（精确统计每次调用）。 */
    public static VoxelFlagsReader fromTerrainSampler(TerrainSampler source) {
        Objects.requireNonNull(source, "source");
        AtomicLong reads = new AtomicLong();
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
                reads.addAndGet(6L);
                return flags;
            }

            @Override
            public long actualUnderlyingReads() {
                return reads.get();
            }

            @Override
            public int underlyingReadsPerVoxel() {
                return 6;
            }
        };
    }

    /**
     * TSF13: 单次主 {@link World#getBlockState} 读取 + 复用 {@link BlockPos.Mutable}，
     * 严格按 {@link EngineeringTerrainService} 原有语义独立派生全部 6 个体素标志，
     * 并精确统计包含 {@code isClearableNaturalDecoration} 邻近树干/树叶探测在内的全部真实底层 World 读取次数。
     */
    public static VoxelFlagsReader singleReadFromWorld(World world) {
        Objects.requireNonNull(world, "world");
        TerrainBlockReader rawReader = TerrainBlockReaders.of(world);
        AtomicLong realWorldReads = new AtomicLong();
        TerrainBlockReader countingReader = new TerrainBlockReader() {
            @Override
            public BlockState getBlockState(BlockPos pos) {
                realWorldReads.incrementAndGet();
                return rawReader.getBlockState(pos);
            }

            @Override
            public boolean isChunkLoaded(int worldX, int worldZ) {
                return rawReader.isChunkLoaded(worldX, worldZ);
            }
        };
        BlockPos.Mutable mutablePos = new BlockPos.Mutable();
        return new VoxelFlagsReader() {
            @Override
            public byte readVoxelFlags(int worldX, int y, int worldZ) {
                mutablePos.set(worldX, y, worldZ);
                realWorldReads.incrementAndGet();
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
                if (EngineeringTerrainService.isClearableNaturalDecoration(countingReader, mutablePos, state)) {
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
            public long actualUnderlyingReads() {
                return realWorldReads.get();
            }

            @Override
            public int underlyingReadsPerVoxel() {
                return 1;
            }
        };
    }
}
