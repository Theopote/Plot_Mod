package com.plot.plugin.road.benchmark;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.core.context.PluginContext;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.RoadNetworkPreviewSession;
import com.plot.plugin.road.manager.RoadNetworkPreviewJob;
import com.plot.plugin.road.manager.RoadPreviewManager;
import com.plot.plugin.road.manager.RoadProjectStatus;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotDiagnostics;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotIdentity;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotReadiness.ProductionContext;
import com.plot.test.world.IdentityCoordinateService;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.4.2B.3 (B3-09): 全网标高与纵断面后台求解 + 自适应分帧采集生产路径性能基准。
 * <p>
 * 对比 Phase 2.6.4.2A 混合路径（主线程 Prepare）与 Phase 2.6.4.2B.3 生产路径（后台 Prepare + 自适应两级分帧采集），
 * 覆盖 G02、G03、M03、M04、N05 与 STRESS_MIXED 六个场景。
 */
@Tag("benchmark")
class Phase2642B3PerformanceBenchmarkTest {

    private record Target(String id, RoadNetwork network, TerrainSampler terrain, RoadSystemConfig config) {
    }

    @Test
    void benchmarkPriorHybridVsPhase2642B3ProductionPath() {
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

        System.out.println("=== Phase 2.6.4.2B.3 Production Scheduling Benchmark (Offline: Prior Hybrid vs B.3) ===");
        System.out.println("| Scenario | Prior MainPrep ms | B3 BgPrep ms | B3 MainPrep ms | Capture ms | Full Tick P50/P95/Max ms | OverBudget | Total ms | Peak MiB | DupPrep |");
        System.out.println("|---|---:|---:|---:|---:|---|---:|---:|---:|---:|");

        for (Target t : targets) {
            // 1. Prior 2.6.4.2A baseline: main-thread Prepare
            RoadNetworkGenerator priorGen = new RoadNetworkGenerator(new RoadGenerator(
                t.config(), coords, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance()));
            RoadNetworkPreviewSession priorSession = priorGen.beginPreviewSession(t.network().snapshot(), t.terrain());
            long priorPrepT0 = System.nanoTime();
            priorGen.preparePreviewSession(priorSession);
            double priorMainPrepMs = (System.nanoTime() - priorPrepT0) / 1_000_000.0;

            // 2. Phase 2.6.4.2B.3 real RoadPreviewManager + RoadNetworkPreviewJob production path
            PluginContext host = PluginContext.from(com.plot.core.context.ApplicationContext.getInstance());
            RoadPreviewManager mgr = new RoadPreviewManager(new RoadProjectStatus(), host);
            try {
                mgr.setNetworkGenerator(new RoadNetworkGenerator(new RoadGenerator(
                    t.config(), coords, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance())));
                String worldKey = "b3-bench-" + t.id();
                mgr.setWorldKeyLookup(() -> worldKey);
                mgr.setOfflinePreviewTerrainHooksForTest(new RoadPreviewManager.OfflinePreviewTerrainHooks(
                    () -> new ProductionContext(
                        worldKey,
                        "minecraft:overworld",
                        RoadCorridorTerrainPrefetch.worldTerrainEpoch(),
                        projFp),
                    () -> t.terrain(),
                    () -> RoadTerrainSnapshotDiagnostics.fromTerrainSampler(t.terrain()),
                    "minecraft:overworld"));

                long wallStart = System.nanoTime();
                assertTrue(mgr.startNetworkPreview(t.network().snapshot(), false), t.id() + " start failed");
                RoadNetworkPreviewJob job = mgr.activePreviewJobForTest();
                assertNotNull(job);

                List<Long> fullMainTicks = new ArrayList<>();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
                while (job.isRunning() && System.nanoTime() < deadline) {
                    long tickT0 = System.nanoTime();
                    mgr.tickPreviewJob();
                    fullMainTicks.add(System.nanoTime() - tickT0);
                    LockSupport.parkNanos(50_000L);
                }
                long wallMs = (System.nanoTime() - wallStart) / 1_000_000L;

                assertEquals(RoadNetworkPreviewJob.Phase.COMPLETED, job.phase(),
                    t.id() + " did not complete: " + job.phase());
                RoadNetworkPreviewSession session = job.sessionForTest();
                assertNotNull(session);
                assertTrue(session.isPreparedInBackground());
                int dupPrep = Math.max(0, session.prepareInvocationCount() - 1);
                assertEquals(0, dupPrep, t.id() + " had duplicate Prepare solves!");

                var capDiag = job.captureCoordinator().lastDiagnosticsSnapshot();
                assertNotNull(capDiag);
                long capNanos = (capDiag.l1StepStats() != null ? capDiag.l1StepStats().cumulativeCaptureNanos() : 0L)
                    + (capDiag.l2StepStats() != null ? capDiag.l2StepStats().cumulativeCaptureNanos() : 0L);
                int overBudget = (capDiag.l1StepStats() != null ? capDiag.l1StepStats().overTimeBudgetStepCount() : 0)
                    + (capDiag.l2StepStats() != null ? capDiag.l2StepStats().overTimeBudgetStepCount() : 0);
                double peakMiB = capDiag.peakEstimatedBytes() / (1024.0 * 1024.0);
                double bgPrepMs = session.stageTimings().prepareSessionNanos() / 1_000_000.0;

                Collections.sort(fullMainTicks);
                double p50 = percentileMs(fullMainTicks, 0.50);
                double p95 = percentileMs(fullMainTicks, 0.95);
                double max = percentileMs(fullMainTicks, 1.00);

                System.out.printf(
                    "| %s | %.2f | %.2f | 0.00 | %.1f | %.2f / %.2f / %.2f | %d | %d | %.2f | %d |%n",
                    t.id(), priorMainPrepMs, bgPrepMs, capNanos / 1_000_000.0,
                    p50, p95, max, overBudget, wallMs, peakMiB, dupPrep);
            } finally {
                mgr.setOfflinePreviewTerrainHooksForTest(null);
                mgr.shutdownAsyncExecutor();
            }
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
        if (sortedNanos.isEmpty()) return 0.0;
        int idx = Math.min(sortedNanos.size() - 1, Math.max(0, (int) Math.ceil(p * sortedNanos.size()) - 1));
        return sortedNanos.get(idx) / 1_000_000.0;
    }
}
