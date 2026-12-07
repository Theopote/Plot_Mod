package com.plot.plugin.road.benchmark;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.core.context.ApplicationContext;
import com.plot.core.context.PluginContext;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.4.2B.4.1 (B41-09 & BEP05): 单条道路边后台生成性能复测基准（离线基准）。
 * <p>
 * 覆盖 G02、G03、M03、M04、N05、STRESS_MIXED 六个场景，对比 B.3 主线程 Edges 与 B.4.1 后台 Edges，
 * 重点验证 M03 长隧道不再因单条道路边生成造成 ~500 ms 主线程卡顿。
 */
@Tag("benchmark")
class Phase2642B41PerformanceBenchmarkTest {

    private record Target(String id, RoadNetwork network, TerrainSampler terrain, RoadSystemConfig config) {
    }

    @Test
    void benchmarkB3MainEdgesVsB41BackgroundEdgesOnSixScenarios() {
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

        System.out.println("=== Phase 2.6.4.2B.4.1 Background Edge Generation Benchmark (Offline) ===");
        System.out.println("| Scenario | B3 MainEdges ms | B41 BgEdges ms | B41 MainEdges ms | Capture ms | Job Tick P50/P95/Max ms | Delivery ms | Total ms | Peak MiB | DupPrep |");
        System.out.println("|---|---:|---:|---:|---:|---|---:|---:|---:|---:|");

        for (Target t : targets) {
            // 1. B.3 baseline: main-thread Edges compute
            RoadNetworkGenerator b3Gen = new RoadNetworkGenerator(
                new RoadGenerator(t.config().copyForSnapshot(), coords, BlockProjectionHandler.getInstance()));
            b3Gen.setIncrementalCacheEnabled(false);
            RoadNetworkPreviewSession b3Session = b3Gen.beginPreviewSession(t.network().snapshot(), t.terrain());
            b3Gen.preparePreviewSession(b3Session);
            long b3EdgeT0 = System.nanoTime();
            while (b3Session.hasMoreEdges()) {
                b3Gen.tickPreviewSessionEdges(b3Session, Integer.MAX_VALUE);
            }
            double b3MainEdgesMs = (System.nanoTime() - b3EdgeT0) / 1_000_000.0;

            // 2. B.4.1 real RoadPreviewManager + RoadNetworkPreviewJob (background Prepare + background Edges)
            PluginContext host = PluginContext.from(ApplicationContext.getInstance());
            RoadPreviewManager mgr = new RoadPreviewManager(new RoadProjectStatus(), host);
            try {
                mgr.setNetworkGenerator(new RoadNetworkGenerator(
                    new RoadGenerator(t.config().copyForSnapshot(), coords, BlockProjectionHandler.getInstance())));
                String worldKey = "b41-bench-" + t.id();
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

                List<Long> fullJobTicks = new ArrayList<>();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
                while (job.isRunning() && System.nanoTime() < deadline) {
                    long tickT0 = System.nanoTime();
                    mgr.tickPreviewJob();
                    fullJobTicks.add(System.nanoTime() - tickT0);
                    LockSupport.parkNanos(50_000L);
                }
                long wallMs = (System.nanoTime() - wallStart) / 1_000_000L;

                assertEquals(RoadNetworkPreviewJob.Phase.COMPLETED, job.phase(),
                    t.id() + " failed: " + job.terminalFailureReason());
                RoadNetworkPreviewSession session = job.sessionForTest();
                assertNotNull(session);
                assertTrue(session.isPreparedInBackground());
                assertTrue(session.areEdgesGeneratedInBackground());
                int dupPrep = Math.max(0, session.prepareInvocationCount() - 1);
                assertEquals(0, dupPrep);

                var capDiag = job.captureCoordinator().lastDiagnosticsSnapshot();
                assertNotNull(capDiag);
                long capNanos = (capDiag.l1StepStats() != null ? capDiag.l1StepStats().cumulativeCaptureNanos() : 0L)
                    + (capDiag.l2StepStats() != null ? capDiag.l2StepStats().cumulativeCaptureNanos() : 0L);
                double peakMiB = capDiag.peakEstimatedBytes() / (1024.0 * 1024.0);
                double bgEdgesMs = session.stageTimings().edgeGenerationNanos() / 1_000_000.0;
                double deliveryMs = job.diagnostics().snapshot().mainThreadDeliveryNanos() / 1_000_000.0;

                Collections.sort(fullJobTicks);
                double p50 = percentileMs(fullJobTicks, 0.50);
                double p95 = percentileMs(fullJobTicks, 0.95);
                double max = percentileMs(fullJobTicks, 1.00);

                System.out.printf(
                    "| %s | %.1f | %.1f | 0.00 | %.1f | %.2f / %.2f / %.2f | %.2f | %d | %.2f | %d |%n",
                    t.id(), b3MainEdgesMs, bgEdgesMs, capNanos / 1_000_000.0,
                    p50, p95, max, deliveryMs, wallMs, peakMiB, dupPrep);

                if ("M03".equals(t.id())) {
                    assertTrue(max < 150.0,
                        "B41-09: M03 long tunnel must no longer block main thread for ~500ms (max=" + max + " ms)");
                }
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
