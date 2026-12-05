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
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.RequestBudgetSession;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotDiagnostics;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotDiagnostics.VoxelFlagsReader;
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
 * Phase 2.6.4.2B.1-Final (B.1-07 / TSF06 / Section 10): 不可变地形快照分阶段性能诊断与统一内存预算基准测试。
 * <p>
 * 在 G02、G03、M03、M04、N05 上拆分统计：
 * L1 规划 / L1 捕获 / L1 指纹 / L2 规划 / L2 捕获 / L2 指纹 / 预算检查耗时、统一峰值估算内存，
 * 并对比 6 次独立调用与单次读取（{@link VoxelFlagsReader}）的底层读取次数及耗时。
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
        targets.add(new TargetScenario(
            "N05",
            RoadNetworkBenchmarkFactory.chainNetwork(100),
            new FlatTerrainSampler(64),
            RoadBenchmarkHarness.benchmarkConfig()));

        assertEquals(5, targets.size(), "Expected 5 benchmark scenarios (G02, G03, M03, M04, N05)");

        System.out.println("=== Phase 2.6.4.2B.1-Final Split-Phase Terrain Snapshot Diagnostics & Memory Benchmark ===");
        System.out.println("| Scenario | L1 MiB | L2 MiB | Peak MiB | AABB MiB | L1Plan ms | L1Cap ms | L1FP ms | L2Plan ms | L2Cap(6x) ms | L2Cap(1x) ms | L2FP ms | Reads(6x -> 1x) | Status |");
        System.out.println("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|");

        for (TargetScenario target : targets) {
            RequestBudgetSession session = RoadTerrainMemoryBudget.DEFAULT.newRequestSession();
            CaptureOutcome<ColumnCapturePlan> colPlanOut = RoadTerrainCapturePlan.planColumnsWithBudget(
                target.network(), coords, target.config(), session, RoadPreviewCancellationToken.none());
            assertTrue(colPlanOut.isCaptureFinished(), target.id() + " L1 plan must succeed");
            ColumnCapturePlan colPlan = colPlanOut.snapshot();

            RoadTerrainSnapshotIdentity id = RoadTerrainSnapshotIdentity.of(
                "bench-" + target.id(), "minecraft:overworld", 1L, coords, true, true);
            CaptureOutcome<RoadColumnTerrainSnapshot> colOut = RoadColumnTerrainSnapshot.captureFrom(
                target.terrain(), coords, colPlan.columnKeys(), id, session, RoadPreviewCancellationToken.none());
            assertTrue(colOut.isCoverageComplete(), target.id() + " L1 capture must be complete");
            session.releasePlanTempBytes();

            CaptureOutcome<VolumeCapturePlan> volPlanOut = RoadTerrainCapturePlan.planVolumesWithBudget(
                target.network(), Map.of(), coords, target.config(), colOut.snapshot(),
                session, RoadPreviewCancellationToken.none());
            assertTrue(volPlanOut.isCaptureFinished(), target.id() + " L2 plan must succeed");
            VolumeCapturePlan volPlan = volPlanOut.snapshot();

            // 6-call TerrainSampler baseline
            CaptureOutcome<RoadVolumeTerrainSnapshot> volOut6x = RoadVolumeTerrainSnapshot.captureFrom(
                target.terrain(), volPlan.columnRanges(), id, session, RoadPreviewCancellationToken.none());
            assertTrue(volOut6x.isCoverageComplete(), target.id() + " L2 (6x) capture must be complete");

            // 1-read batch VoxelFlagsReader comparison (same semantics, 1 underlying lookup per voxel)
            VoxelFlagsReader singleReadAdapter = new VoxelFlagsReader() {
                @Override
                public byte readVoxelFlags(int worldX, int y, int worldZ) {
                    return target.terrain().isSolidBlock(worldX, y, worldZ)
                        ? (byte) (RoadVolumeTerrainSnapshot.FLAG_ENGINEERING_SOLID
                            | RoadVolumeTerrainSnapshot.FLAG_CONSTRUCTION_OBSTRUCTION
                            | RoadVolumeTerrainSnapshot.FLAG_WIRE_OBSTRUCTION)
                        : 0;
                }

                @Override
                public int underlyingReadsPerVoxel() {
                    return 1;
                }
            };
            RequestBudgetSession session1x = RoadTerrainMemoryBudget.DEFAULT.newRequestSession();
            session1x.updateColumnSnapshotBytes(colOut.snapshot().estimatedMemoryBytes());
            CaptureOutcome<RoadVolumeTerrainSnapshot> volOut1x = RoadVolumeTerrainSnapshot.captureFrom(
                target.terrain(), volPlan.columnRanges(), id, session1x,
                RoadPreviewCancellationToken.none(), singleReadAdapter);
            assertTrue(volOut1x.isCoverageComplete(), target.id() + " L2 (1x) capture must be complete");

            RoadTerrainSnapshotDiagnostics diag = new RoadTerrainSnapshotDiagnostics(
                colPlan.planNanos(),
                colOut.snapshot().captureNanos(),
                colOut.snapshot().fingerprintNanos(),
                volPlan.planNanos(),
                volOut6x.snapshot().captureNanos(),
                volOut6x.snapshot().fingerprintNanos(),
                session.budgetCheckNanos(),
                colOut.snapshot().estimatedMemoryBytes(),
                volOut6x.snapshot().estimatedMemoryBytes(),
                session.peakEstimatedBytes(),
                colOut.snapshot().underlyingReads() + volOut6x.snapshot().underlyingBlockReads());

            double l1MiB = diag.level1Bytes() / (1024.0 * 1024.0);
            double l2MiB = diag.level2Bytes() / (1024.0 * 1024.0);
            double peakMiB = diag.estimatedPeakBytes() / (1024.0 * 1024.0);
            double aabbMiB = volPlan.wholeNetworkAabbEstimatedBytes() / (1024.0 * 1024.0);

            System.out.printf(
                "| %s | %.2f | %.2f | %.2f | %.2f | %.1f | %.1f | %.1f | %.1f | %.1f | %.1f | %.1f | %d -> %d | %s |%n",
                target.id(),
                l1MiB,
                l2MiB,
                peakMiB,
                aabbMiB,
                diag.l1PlanNanos() / 1_000_000.0,
                diag.l1CaptureNanos() / 1_000_000.0,
                diag.l1FingerprintNanos() / 1_000_000.0,
                diag.l2PlanNanos() / 1_000_000.0,
                diag.l2CaptureNanos() / 1_000_000.0,
                volOut1x.snapshot().captureNanos() / 1_000_000.0,
                diag.l2FingerprintNanos() / 1_000_000.0,
                volOut6x.snapshot().underlyingBlockReads(),
                volOut1x.snapshot().underlyingBlockReads(),
                session.currentBudgetStatus());

            assertNotEquals(BudgetStatus.HARD_EXCEEDED, session.currentBudgetStatus(),
                target.id() + " unified peak must stay within 128 MiB hard budget");
            assertEquals(volOut6x.snapshot().underlyingBlockReads(),
                volOut1x.snapshot().underlyingBlockReads() * 6L,
                "Single-read VoxelFlagsReader must reduce underlying block reads by exactly 6x");
        }
    }
}
