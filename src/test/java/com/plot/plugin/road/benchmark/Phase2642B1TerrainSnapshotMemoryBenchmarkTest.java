package com.plot.plugin.road.benchmark;

import com.plot.api.world.ICoordinateService;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.terrain.snapshot.RoadColumnTerrainSnapshot;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCapturePlan;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCapturePlan.ColumnCapturePlan;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCapturePlan.VolumeCapturePlan;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.BudgetStatus;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.CaptureOutcome;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotIdentity;
import com.plot.plugin.road.terrain.snapshot.RoadVolumeTerrainSnapshot;
import com.plot.test.world.IdentityCoordinateService;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.4.2B.1 (B.1-07): 不可变地形快照稀疏覆盖与内存预算基准测试。
 * <p>
 * 在 G02、G03、M03、M04、N05 五类代表性路网上实测 Level-1 列快照与 Level-2 稀疏体素快照的
 * 规划规模、捕获耗时、实际内存估算，并与整网 AABB 全高度对照及 64 MiB 软预算 / 128 MiB 硬预算校验。
 */
@Tag("benchmark")
class Phase2642B1TerrainSnapshotMemoryBenchmarkTest {

    private record TargetScenario(String id, RoadNetwork network, TerrainSampler terrain, RoadSystemConfig config) {
    }

    @Test
    void benchmarkTerrainSnapshotMemoryOnG02G03M03M04N05() {
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        List<TargetScenario> targets = new ArrayList<>();

        for (var spec : RoadBenchmarkScenarioCatalog.gridScenarios()) {
            if ("G02".equals(spec.id()) || "G03".equals(spec.id())) {
                targets.add(new TargetScenario(spec.id(), spec.networkSupplier().get(), spec.terrain(), spec.config()));
            }
        }
        for (var spec : RoadBenchmarkScenarioCatalog.mixedTerrainScenarios()) {
            if ("M03".equals(spec.id()) || "M04".equals(spec.id())) {
                targets.add(new TargetScenario(spec.id(), spec.networkSupplier().get(), spec.terrain(), spec.config()));
            }
        }
        // N05: 100 边超长线性链（1000m）
        targets.add(new TargetScenario(
            "N05",
            RoadNetworkBenchmarkFactory.chainNetwork(100),
            new FlatTerrainSampler(64),
            RoadBenchmarkHarness.benchmarkConfig()));

        assertEquals(5, targets.size(), "Expected 5 benchmark scenarios (G02, G03, M03, M04, N05)");

        System.out.println("=== Phase 2.6.4.2B.1 Terrain Snapshot Memory Benchmark ===");
        System.out.println("| Scenario | L1 Columns | L1 Tiles | L1 MiB | L2 Voxels | L2 Sections | L2 MiB | Total MiB | Whole-AABB MiB | Savings | BudgetStatus | Plan+Cap ms |");
        System.out.println("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|---:|");

        for (TargetScenario target : targets) {
            long t0 = System.nanoTime();
            ColumnCapturePlan colPlan = RoadTerrainCapturePlan.planColumns(
                target.network(), coords, target.config(),
                RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none());

            RoadTerrainSnapshotIdentity id = RoadTerrainSnapshotIdentity.of(
                "bench-" + target.id(), "minecraft:overworld", 1L, coords, true, true);
            CaptureOutcome<RoadColumnTerrainSnapshot> colOut = RoadColumnTerrainSnapshot.captureFrom(
                target.terrain(), coords, colPlan.columnKeys(), id,
                RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none());
            assertTrue(colOut.isComplete(), target.id() + " Level-1 capture must complete within default budget");

            VolumeCapturePlan volPlan = RoadTerrainCapturePlan.planVolumes(
                target.network(), Map.of(), coords, target.config(), colOut.snapshot(),
                RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none());

            CaptureOutcome<RoadVolumeTerrainSnapshot> volOut = RoadVolumeTerrainSnapshot.captureFrom(
                target.terrain(), volPlan.columnRanges(), id,
                RoadTerrainMemoryBudget.DEFAULT, RoadPreviewCancellationToken.none());
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;

            assertTrue(volOut.isComplete(), target.id() + " Level-2 capture must complete within default budget");

            long l1Bytes = colOut.snapshot().estimatedMemoryBytes();
            long l2Bytes = volOut.snapshot().estimatedMemoryBytes();
            long totalBytes = l1Bytes + l2Bytes;
            BudgetStatus totalStatus = RoadTerrainMemoryBudget.DEFAULT.evaluate(totalBytes);
            double l1MiB = l1Bytes / (1024.0 * 1024.0);
            double l2MiB = l2Bytes / (1024.0 * 1024.0);
            double totalMiB = totalBytes / (1024.0 * 1024.0);
            double aabbMiB = volPlan.wholeNetworkAabbEstimatedBytes() / (1024.0 * 1024.0);
            double savingsRatio = volPlan.wholeNetworkAabbEstimatedBytes() > 0
                ? (double) volPlan.wholeNetworkAabbEstimatedBytes() / Math.max(1L, totalBytes)
                : 1.0;

            System.out.printf(
                "| %s | %d | %d | %.2f | %d | %d | %.2f | %.2f | %.2f | %.1fx | %s | %d |%n",
                target.id(),
                colPlan.columnCount(),
                colOut.snapshot().tileCount(),
                l1MiB,
                volPlan.plannedVoxelCount(),
                volOut.snapshot().sectionCount(),
                l2MiB,
                totalMiB,
                aabbMiB,
                savingsRatio,
                totalStatus,
                elapsedMs);

            assertNotEquals(BudgetStatus.HARD_EXCEEDED, totalStatus,
                target.id() + " must stay within 128 MiB hard budget");
            assertTrue(totalBytes < volPlan.wholeNetworkAabbEstimatedBytes(),
                target.id() + " sparse snapshot must use less memory than whole-network AABB");
        }
    }
}
