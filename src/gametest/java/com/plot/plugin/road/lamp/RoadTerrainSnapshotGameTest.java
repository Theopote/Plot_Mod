package com.plot.plugin.road.lamp;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.core.terrain.MinecraftTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.terrain.snapshot.RoadColumnTerrainCaptureJob;
import com.plot.plugin.road.terrain.snapshot.RoadColumnTerrainSnapshot;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotDiagnostics;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotIdentity;
import com.plot.plugin.road.terrain.snapshot.RoadVolumeTerrainCaptureJob;
import com.plot.plugin.road.terrain.snapshot.RoadVolumeTerrainSnapshot;
import com.plot.plugin.road.terrain.snapshot.RoadVolumeTerrainSnapshot.ColumnYRange;
import com.plot.plugin.road.terrain.snapshot.SnapshotTerrainSampler;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.block.Blocks;
import net.minecraft.state.property.Properties;
import net.minecraft.test.TestContext;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Phase 2.6.4.2B.2 (TSF13 & B2-10): 真实 Minecraft ServerWorld 地形快照等价性与底层读取审计 GameTest。
 * <p>
 * 在真实世界区块中布置石块、空气、纯流体、含水楼梯、树叶、自然原木、人工木板原木、沙子、沙砾、混凝土粉末，
 * 验证 {@link RoadTerrainSnapshotDiagnostics#singleReadFromWorld} 与分帧采集器产出的两级快照
 * 在全部 6 种体素属性与全部列级查询上与 {@link MinecraftTerrainSampler} 100% 等价，
 * 并输出真实底层 {@code World.getBlockState} 读取次数对照。
 */
public final class RoadTerrainSnapshotGameTest {

    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void realWorldSingleReadSnapshotMatchesMinecraftTerrainSamplerAcrossAllBlockCategories(TestContext test) {
        var world = test.getWorld();
        BlockPos origin = test.getAbsolutePos(new BlockPos(2, 2, 2));

        // 清理并构建 10x6x8 真实测试区，覆盖 TSF13 全部特殊方块类别
        for (int dx = 0; dx < 10; dx++) {
            for (int dz = 0; dz < 6; dz++) {
                for (int dy = 0; dy < 8; dy++) {
                    BlockPos p = origin.add(dx, dy, dz);
                    world.setBlockState(p, dy == 0 ? Blocks.STONE.getDefaultState() : Blocks.AIR.getDefaultState(), 2);
                }
            }
        }

        // (1,1,1): 纯流体（水）
        world.setBlockState(origin.add(1, 1, 1), Blocks.WATER.getDefaultState(), 2);
        // (2,1,1): 含水方块（含水橡木楼梯）
        world.setBlockState(origin.add(2, 1, 1),
            Blocks.OAK_STAIRS.getDefaultState().with(Properties.WATERLOGGED, true), 2);
        // (3,1,1): 沙子（重力块）
        world.setBlockState(origin.add(3, 1, 1), Blocks.SAND.getDefaultState(), 2);
        // (4,1,1): 沙砾（重力块）
        world.setBlockState(origin.add(4, 1, 1), Blocks.GRAVEL.getDefaultState(), 2);
        // (5,1,1): 混凝土粉末（重力块）
        world.setBlockState(origin.add(5, 1, 1), Blocks.WHITE_CONCRETE_POWDER.getDefaultState(), 2);
        // (6,1..4,2): 自然橡树（泥土 + 原木 + 顶部树叶，触发 NaturalTreeClassifier 邻近查询）
        world.setBlockState(origin.add(6, 0, 2), Blocks.DIRT.getDefaultState(), 2);
        world.setBlockState(origin.add(6, 1, 2), Blocks.OAK_LOG.getDefaultState(), 2);
        world.setBlockState(origin.add(6, 2, 2), Blocks.OAK_LOG.getDefaultState(), 2);
        world.setBlockState(origin.add(6, 3, 2), Blocks.OAK_LEAVES.getDefaultState(), 2);
        world.setBlockState(origin.add(5, 3, 2), Blocks.OAK_LEAVES.getDefaultState(), 2);
        world.setBlockState(origin.add(7, 3, 2), Blocks.OAK_LEAVES.getDefaultState(), 2);
        // (8,1,2): 人工构筑物（圆石 + 木板）
        world.setBlockState(origin.add(8, 1, 2), Blocks.COBBLESTONE.getDefaultState(), 2);
        world.setBlockState(origin.add(8, 2, 2), Blocks.OAK_PLANKS.getDefaultState(), 2);
        // (8,1,3): 草丛（自然装饰）
        world.setBlockState(origin.add(8, 0, 3), Blocks.GRASS_BLOCK.getDefaultState(), 2);
        world.setBlockState(origin.add(8, 1, 3), Blocks.SHORT_GRASS.getDefaultState(), 2);

        ICoordinateService frozenCoords = SnapshotCoordinateService.uniformScale(1.0);
        TerrainSampler mcSampler = MinecraftTerrainSampler.of(world, frozenCoords);

        Set<Long> columns = new LinkedHashSet<>();
        List<ColumnYRange> ranges = new ArrayList<>();
        for (int dx = 0; dx < 10; dx++) {
            for (int dz = 0; dz < 6; dz++) {
                int wx = origin.getX() + dx;
                int wz = origin.getZ() + dz;
                columns.add(RoadColumnTerrainSnapshot.packColumn(wx, wz));
                ranges.add(new ColumnYRange(wx, wz, origin.getY(), origin.getY() + 7));
            }
        }

        RoadTerrainSnapshotIdentity id = RoadTerrainSnapshotIdentity.of(
            "gametest-world", "minecraft:overworld", 1L, frozenCoords, true, true);
        var budgetSession = RoadTerrainMemoryBudget.DEFAULT.newRequestSession();

        // 分帧采集 L1
        RoadColumnTerrainCaptureJob l1Job = new RoadColumnTerrainCaptureJob(
            mcSampler, frozenCoords, columns, id, budgetSession, RoadPreviewCancellationToken.none());
        while (l1Job.step(3_000_000L, 16, System::nanoTime, () -> true).status()
                == RoadColumnTerrainCaptureJob.StepStatus.IN_PROGRESS) {
            // multi-step
        }
        RoadColumnTerrainSnapshot l1Snap = l1Job.sealForBackgroundFingerprint().finalizeSnapshot().snapshot();

        // 分帧采集 L2（使用 singleReadFromWorld 并统计真实底层 World.getBlockState 读取次数）
        var singleReader = RoadTerrainSnapshotDiagnostics.singleReadFromWorld(world);
        long tSingle = System.nanoTime();
        RoadVolumeTerrainCaptureJob l2SingleJob = new RoadVolumeTerrainCaptureJob(
            mcSampler, ranges, id, budgetSession, RoadPreviewCancellationToken.none(), singleReader);
        while (l2SingleJob.step(3_000_000L, 128, System::nanoTime, () -> true).status()
                == RoadVolumeTerrainCaptureJob.StepStatus.IN_PROGRESS) {
            // multi-step
        }
        RoadVolumeTerrainSnapshot l2SingleSnap = l2SingleJob.sealForBackgroundFingerprint().finalizeSnapshot().snapshot();
        long singleUs = (System.nanoTime() - tSingle) / 1_000L;

        // 对照 6 次独立调用采集
        var sixReader = RoadTerrainSnapshotDiagnostics.fromTerrainSampler(mcSampler);
        long tSix = System.nanoTime();
        RoadVolumeTerrainSnapshot l2SixSnap = RoadVolumeTerrainSnapshot.captureFrom(
            mcSampler, ranges, id, RoadTerrainMemoryBudget.DEFAULT.newRequestSession(),
            RoadPreviewCancellationToken.none(), sixReader).snapshot();
        long sixUs = (System.nanoTime() - tSix) / 1_000L;

        System.out.printf(
            "[McRealWorldSnapshot] voxels=%d singleReadActualWorldReads=%d (%d us) vs sixCallReads=%d (%d us)%n",
            l2SingleSnap.capturedVoxelCount(),
            l2SingleSnap.underlyingBlockReads(),
            singleUs,
            l2SixSnap.underlyingBlockReads(),
            sixUs);

        // 1. 指纹必须完全一致（证明 singleReadFromWorld 6 种标志与 MinecraftTerrainSampler 100% 语义等价）
        if (!l2SingleSnap.identity().contentFingerprint().equals(l2SixSnap.identity().contentFingerprint())) {
            test.throwGameTestException(Text.literal(
                "TSF13 mismatch: singleReadFromWorld fingerprint != MinecraftTerrainSampler fingerprint"));
            return;
        }

        // 2. 逐列逐体素比对 SnapshotTerrainSampler vs MinecraftTerrainSampler
        SnapshotTerrainSampler snapSampler = SnapshotTerrainSampler.of(frozenCoords, l1Snap, l2SingleSnap);
        for (int dx = 0; dx < 10; dx++) {
            for (int dz = 0; dz < 6; dz++) {
                int wx = origin.getX() + dx;
                int wz = origin.getZ() + dz;
                Vec2d p = new Vec2d(wx, wz);
                if (mcSampler.sampleSurfaceY(p) != snapSampler.sampleSurfaceY(p)
                        || !mcSampler.sampleLoadedSurfaceY(p).equals(snapSampler.sampleLoadedSurfaceY(p))
                        || !mcSampler.findExposedWaterSurface(p).equals(snapSampler.findExposedWaterSurface(p))
                        || mcSampler.sampleColumnTopY(p) != snapSampler.sampleColumnTopY(p)) {
                    test.throwGameTestException(Text.literal("Level-1 mismatch at (" + wx + "," + wz + ")"));
                    return;
                }
                for (int dy = 0; dy < 8; dy++) {
                    int y = origin.getY() + dy;
                    if (mcSampler.isSolidBlock(wx, y, wz) != snapSampler.isSolidBlock(wx, y, wz)
                            || mcSampler.isFluidBlock(wx, y, wz) != snapSampler.isFluidBlock(wx, y, wz)
                            || mcSampler.isGravityAffectedBlock(wx, y, wz) != snapSampler.isGravityAffectedBlock(wx, y, wz)
                            || mcSampler.isRoadClearableDecoration(wx, y, wz) != snapSampler.isRoadClearableDecoration(wx, y, wz)
                            || mcSampler.isConstructionVolumeObstruction(wx, y, wz) != snapSampler.isConstructionVolumeObstruction(wx, y, wz)
                            || mcSampler.isWireObstruction(wx, y, wz) != snapSampler.isWireObstruction(wx, y, wz)) {
                        test.throwGameTestException(Text.literal(
                            "Level-2 6-flag mismatch at (" + wx + "," + y + "," + wz + ")"));
                        return;
                    }
                }
            }
        }

        // 3. TSF13: 验证真实底层读取计数不仅统计 480 次主体素读取，还如实统计了 NaturalTreeClassifier 的邻近方块查询
        //    （因含 2 格自然橡木原木，真实读取数必严格大于 capturedVoxelCount，绝非硬编码 1x）
        if (l2SingleSnap.underlyingBlockReads() <= l2SingleSnap.capturedVoxelCount()) {
            test.throwGameTestException(Text.literal(
                "TSF13: Expected real world read count > capturedVoxelCount due to NaturalTreeClassifier neighbor reads, got: "
                    + l2SingleSnap.underlyingBlockReads() + " vs " + l2SingleSnap.capturedVoxelCount()));
            return;
        }

        test.complete();
    }
}
