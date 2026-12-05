package com.plot.plugin.road.benchmark;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.async.RoadPreviewAsyncExecutor;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCaptureCoordinator;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCaptureCoordinator.Stage;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCaptureCoordinator.StepBudgetConfig;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotIdentity;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotReadiness.ProductionContext;
import com.plot.test.world.IdentityCoordinateService;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.4.2B.2 (B2-10): 多 Tick 分帧地形采集调度性能基准（离线模拟基准）。
 * <p>
 * 覆盖 G02、G03、M03、M04、N05 及混合压力场景（复杂路灯 + 植被 + 含水方块 + 重力块），
 * 记录后台规划耗时、世界线程累计采集耗时、单次分帧 P50/P95/Max、超预算步数、总耗时、取消响应延迟、
 * 指纹耗时、估算峰值内存与真实底层读取次数。
 */
@Tag("benchmark")
class Phase2642B2TerrainCaptureBenchmarkTest {

    private record Target(String id, RoadNetwork network, TerrainSampler terrain, RoadSystemConfig config) {
    }

    @Test
    void benchmarkMultiTickTerrainCaptureSchedulingOnSixScenarios() {
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        String projFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(coords);

        List<Target> targets = new ArrayList<>();
        for (var spec : RoadBenchmarkScenarioCatalog.gridScenarios()) {
            if ("G02".equals(spec.id()) || "G03".equals(spec.id())) {
                targets.add(new Target(spec.id(), spec.networkSupplier().get(), spec.terrain(), spec.config()));
            }
        }
        for (var spec : RoadBenchmarkScenarioCatalog.mixedTerrainScenarios()) {
            if ("M03".equals(spec.id()) || "M04".equals(spec.id())) {
                targets.add(new Target(spec.id(), spec.networkSupplier().get(), spec.terrain(), spec.config()));
            }
        }
        targets.add(new Target("N05", RoadNetworkBenchmarkFactory.chainNetwork(100),
            new FlatTerrainSampler(64), RoadBenchmarkHarness.benchmarkConfig()));
        targets.add(buildStressMixedTarget());

        RoadPreviewAsyncExecutor executor = new RoadPreviewAsyncExecutor("Plot-B2-Bench-Worker");
        try {
            System.out.println("=== Phase 2.6.4.2B.2 Multi-Tick Terrain Capture Benchmark (Offline, 3ms step budget) ===");
            System.out.println("| Scenario | L1PlanBg ms | L2PlanBg ms | WorldCap ms | Step P50/P95/Max ms | OverBudget | Ticks | Total ms | FP ms | Peak MiB | Reads |");
            System.out.println("|---|---:|---:|---:|---|---:|---:|---:|---:|---:|---:|");

            for (Target t : targets) {
                RoadTerrainCaptureCoordinator coord = new RoadTerrainCaptureCoordinator(
                    executor, RoadTerrainMemoryBudget.DEFAULT, StepBudgetConfig.DEFAULT, System::nanoTime);
                ProductionContext ctx = new ProductionContext("bench-" + t.id(), "minecraft:overworld", 1L, projFp);

                long wallStart = System.nanoTime();
                coord.startCapture(t.network(), t.config(), coords, () -> ctx, sampler -> Map.of(), true);

                int worldTicks = 0;
                while (coord.stage() != Stage.GENERATION_READY) {
                    Stage s = coord.tickWorldCapture(t.terrain(), null);
                    if (s == Stage.COLUMN_CAPTURING || s == Stage.VOLUME_CAPTURING) {
                        worldTicks++;
                    }
                    if (s == Stage.FAILED || s == Stage.BUDGET_EXCEEDED || s == Stage.INVALIDATED || s == Stage.CANCELLED) {
                        fail(t.id() + " capture terminated unexpectedly: " + s + " (" + coord.terminalReason() + ")");
                    }
                    if (s == Stage.COLUMN_PLANNING || s == Stage.VOLUME_PLANNING
                            || s == Stage.COLUMN_VALIDATING || s == Stage.VOLUME_VALIDATING) {
                        Thread.yield();
                    }
                }
                long wallMs = (System.nanoTime() - wallStart) / 1_000_000L;

                var l1Job = coord.activeColumnJobOrNull();
                var l2Job = coord.activeVolumeJobOrNull();
                var sampler = coord.validatedGenerationSamplerOrNull();
                assertNotNull(sampler);

                List<Long> allSteps = new ArrayList<>();
                allSteps.addAll(l1Job.stepDurationsNanos());
                allSteps.addAll(l2Job.stepDurationsNanos());
                Collections.sort(allSteps);

                double p50 = percentileMs(allSteps, 0.50);
                double p95 = percentileMs(allSteps, 0.95);
                double max = percentileMs(allSteps, 1.00);
                int overBudget = l1Job.overTimeBudgetStepCount() + l2Job.overTimeBudgetStepCount();
                double worldCapMs = (l1Job.cumulativeCaptureNanos() + l2Job.cumulativeCaptureNanos()) / 1_000_000.0;
                double fpMs = (sampler.columnSnapshot().fingerprintNanos()
                    + sampler.volumeSnapshot().fingerprintNanos()) / 1_000_000.0;
                double peakMiB = coord.activeBudgetSessionOrNull().peakEstimatedBytes() / (1024.0 * 1024.0);
                long reads = sampler.columnSnapshot().underlyingReads()
                    + sampler.volumeSnapshot().underlyingBlockReads();

                System.out.printf(
                    "| %s | %.1f | %.1f | %.1f | %.2f / %.2f / %.2f | %d | %d | %d | %.1f | %.2f | %d |%n",
                    t.id(),
                    coord.lastL1PlanNanos() / 1_000_000.0,
                    coord.lastL2PlanNanos() / 1_000_000.0,
                    worldCapMs,
                    p50, p95, max,
                    overBudget,
                    worldTicks,
                    wallMs,
                    fpMs,
                    peakMiB,
                    reads);
            }

            // 取消响应时间实测
            RoadTerrainCaptureCoordinator cancelCoord = new RoadTerrainCaptureCoordinator(
                executor, RoadTerrainMemoryBudget.DEFAULT, StepBudgetConfig.DEFAULT, System::nanoTime);
            ProductionContext cancelCtx = new ProductionContext("bench-cancel", "minecraft:overworld", 1L, projFp);
            cancelCoord.startCapture(targets.get(1).network(), targets.get(1).config(), coords, () -> cancelCtx, null, true);
            long tCancel = System.nanoTime();
            cancelCoord.cancelCurrent("bench-cancel");
            double cancelMs = (System.nanoTime() - tCancel) / 1_000_000.0;
            System.out.printf("Cancel response latency: %.3f ms (stage=%s, remainingBytes=%d)%n",
                cancelMs, cancelCoord.stage(), cancelCoord.activeBudgetSessionOrNull().currentEstimatedBytes());
            assertEquals(Stage.CANCELLED, cancelCoord.stage());
            assertEquals(0L, cancelCoord.activeBudgetSessionOrNull().currentEstimatedBytes());
        } finally {
            executor.shutdown();
        }
    }

    private static Target buildStressMixedTarget() {
        RoadNetwork net = new RoadNetwork();
        Road r = net.createRoad("stress-mixed");
        RoadNode n0 = net.createNode(new Vec2d(0, 0));
        RoadNode n1 = net.createNode(new Vec2d(120, 0));
        RoadNode n2 = net.createNode(new Vec2d(120, 80));
        net.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), r.getId());
        net.createEdge(n1.getId(), n2.getId(), List.of(n1.getPosition(), n2.getPosition()), r.getId());

        RoadSystemConfig cfg = RoadBenchmarkHarness.benchmarkConfig();
        cfg.setStreetlightSpacing(8);

        TerrainSampler stressTerrain = new TerrainSampler() {
            @Override public int sampleSurfaceY(Vec2d p) { return 64; }
            @Override public int sampleColumnTopY(Vec2d p) { return 70; }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= 64 || (y == 65 && (x & 7) == 0); }
            @Override public boolean isFluidBlock(int x, int y, int z) { return y == 65 && (x & 3) == 0; }
            @Override public boolean isGravityAffectedBlock(int x, int y, int z) { return y == 64 && (z & 1) == 0; }
            @Override public boolean isRoadClearableDecoration(int x, int y, int z) { return y >= 66 && y <= 70 && (x & 3) == 1; }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) { return y <= 64; }
            @Override public boolean isWireObstruction(int x, int y, int z) { return y <= 64; }
        };
        return new Target("STRESS_MIXED", net, stressTerrain, cfg);
    }

    private static double percentileMs(List<Long> sortedNanos, double p) {
        if (sortedNanos.isEmpty()) {
            return 0.0;
        }
        int idx = Math.min(sortedNanos.size() - 1, Math.max(0, (int) Math.ceil(p * sortedNanos.size()) - 1));
        return sortedNanos.get(idx) / 1_000_000.0;
    }
}
