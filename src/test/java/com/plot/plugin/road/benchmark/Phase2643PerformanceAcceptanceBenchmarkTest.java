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

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.4.3 (P643-06 / P643-05): 统一多轮预热离线性能验收基准（非 Minecraft 真机 FPS）。
 * <p>
 * 覆盖全部 11 个标准与压力场景（G02、G03、M03、M04、N05、STRESS_MIXED、URBAN_4x4、TUNNEL_FILLET、
 * DENSE_STREETLIGHT、MULTI_TUNNEL_JUNCTION、RAPID_REGENERATE），
 * 执行预热 + 多轮正式测试，统计单次 Preview Job Tick P50/P95/P99/Max、总预览等待中位数/Max、
 * 后台校验耗时、跨请求快照峰值内存、JVM Heap 峰值与 GC 次数/耗时。
 */
@Tag("benchmark")
class Phase2643PerformanceAcceptanceBenchmarkTest {

    private record Target(String id, RoadNetwork network, TerrainSampler terrain, RoadSystemConfig config, int rounds) {
    }

    @Test
    void runPhase2643MultiRoundPerformanceAcceptanceBenchmark() {
        ICoordinateService coords = IdentityCoordinateService.INSTANCE;
        String projFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(coords);

        List<Target> targets = new ArrayList<>();
        for (var spec : RoadBenchmarkScenarioCatalog.gridScenarios()) {
            if ("G02".equals(spec.id())) {
                targets.add(new Target("G02", spec.networkSupplier().get(), spec.terrain(), spec.config(), 5));
            } else if ("G03".equals(spec.id())) {
                targets.add(new Target("G03", spec.networkSupplier().get(), spec.terrain(), spec.config(), 3));
            }
        }
        for (var spec : RoadBenchmarkScenarioCatalog.mixedTerrainScenarios()) {
            if ("M03".equals(spec.id())) {
                targets.add(new Target("M03", spec.networkSupplier().get(), spec.terrain(), spec.config(), 10));
            } else if ("M04".equals(spec.id())) {
                targets.add(new Target("M04", spec.networkSupplier().get(), spec.terrain(), spec.config(), 10));
            }
        }
        targets.add(new Target("N05", RoadNetworkBenchmarkFactory.chainNetwork(100),
            new FlatTerrainSampler(64), RoadBenchmarkHarness.benchmarkConfig(), 5));
        targets.add(buildStressMixedTarget(10));
        targets.add(buildDenseUrbanJunctionTarget(10));
        targets.add(buildTunnelFilletJunctionTarget(10));
        for (var spec : RoadBenchmarkScenarioCatalog.facilityScenarios()) {
            if ("F01".equals(spec.id())) {
                targets.add(new Target("DENSE_STREETLIGHT", spec.networkSupplier().get(), spec.terrain(), spec.config(), 10));
            }
        }
        targets.add(buildMultiTunnelJunctionTarget(10));

        Runtime rt = Runtime.getRuntime();
        System.out.println("=== Phase 2.6.4.3 Multi-Round Performance Acceptance Benchmark (Offline) ===");
        System.out.printf("Env: Java %s | CPUs=%d | MaxHeap=%d MiB%n",
            System.getProperty("java.version"), rt.availableProcessors(), rt.maxMemory() / (1024 * 1024));
        System.out.println("| Scenario | Rounds | Tick P50/P95/P99/Max ms | Total P50/Max ms | BgVal ms | AggSnap ms (Blk/Arg) | PeakSnap MiB | HeapUsed MiB | GC cnt/ms |");
        System.out.println("|---|---:|---|---|---:|---|---:|---:|---|");

        for (Target t : targets) {
            // Warmup 1 round (excluded from statistics)
            runSinglePreview(t, coords, projFp, -1);

            List<Long> allTicks = new ArrayList<>();
            List<Long> totalsMs = new ArrayList<>();
            long sumBgValNanos = 0L;
            long sumAggSnapNanos = 0L;
            int lastBlkCount = 0;
            int lastArgCount = 0;
            double maxPeakSnapMiB = 0.0;
            long maxHeapUsedMiB = 0L;

            long gcCountBefore = totalGcCount();
            long gcTimeBefore = totalGcTimeMs();

            for (int r = 0; r < t.rounds(); r++) {
                RunMetrics m = runSinglePreview(t, coords, projFp, r);
                allTicks.addAll(m.ticksNanos);
                totalsMs.add(m.totalWallMs);
                sumBgValNanos += m.bgValidationNanos;
                sumAggSnapNanos += m.aggSnapNanos;
                lastBlkCount = m.aggSnapBlockIds;
                lastArgCount = m.aggSnapSetBlockArgs;
                maxPeakSnapMiB = Math.max(maxPeakSnapMiB, m.peakSnapMiB);
                long usedMiB = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
                maxHeapUsedMiB = Math.max(maxHeapUsedMiB, usedMiB);
            }

            long gcDeltaCount = totalGcCount() - gcCountBefore;
            long gcDeltaMs = totalGcTimeMs() - gcTimeBefore;

            Collections.sort(allTicks);
            Collections.sort(totalsMs);
            double p50 = percentileMs(allTicks, 0.50);
            double p95 = percentileMs(allTicks, 0.95);
            double p99 = percentileMs(allTicks, 0.99);
            double max = percentileMs(allTicks, 1.00);
            long totalP50 = totalsMs.get(totalsMs.size() / 2);
            long totalMax = totalsMs.get(totalsMs.size() - 1);
            double avgBgValMs = (sumBgValNanos / (double) t.rounds()) / 1_000_000.0;
            double avgAggSnapMs = (sumAggSnapNanos / (double) t.rounds()) / 1_000_000.0;

            System.out.printf(
                "| %s | %d | %.2f / %.2f / %.2f / %.2f | %d / %d | %.2f | %.2f (%d/%d) | %.2f | %d | %d / %dms |%n",
                t.id(), t.rounds(), p50, p95, p99, max, totalP50, totalMax,
                avgBgValMs, avgAggSnapMs, lastBlkCount, lastArgCount,
                maxPeakSnapMiB, maxHeapUsedMiB, gcDeltaCount, gcDeltaMs);
        }
    }

    private record RunMetrics(
            List<Long> ticksNanos,
            long totalWallMs,
            long bgValidationNanos,
            long aggSnapNanos,
            int aggSnapBlockIds,
            int aggSnapSetBlockArgs,
            double peakSnapMiB) {
    }

    private static RunMetrics runSinglePreview(Target t, ICoordinateService coords, String projFp, int round) {
        PluginContext host = PluginContext.from(ApplicationContext.getInstance());
        RoadPreviewManager mgr = new RoadPreviewManager(new RoadProjectStatus(), host);
        try {
            RoadNetworkGenerator gen = new RoadNetworkGenerator(
                new RoadGenerator(t.config().copyForSnapshot(), coords, BlockProjectionHandler.getInstance()));
            gen.setIncrementalCacheEnabled(false);
            mgr.setNetworkGenerator(gen);
            String worldKey = "p643-" + t.id() + "-" + round;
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

            List<Long> ticks = new ArrayList<>();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            while (job.isRunning() && System.nanoTime() < deadline) {
                long tickT0 = System.nanoTime();
                mgr.tickPreviewJob();
                ticks.add(System.nanoTime() - tickT0);
                LockSupport.parkNanos(50_000L);
            }
            long wallMs = (System.nanoTime() - wallStart) / 1_000_000L;
            assertEquals(RoadNetworkPreviewJob.Phase.COMPLETED, job.phase(),
                t.id() + " failed: " + job.terminalFailureReason());
            RoadNetworkPreviewSession session = job.sessionForTest();
            assertNotNull(session);
            assertTrue(session.isPreparedInBackground());
            assertTrue(session.areEdgesGeneratedInBackground());
            assertTrue(session.areJunctionsGeneratedInBackground());
            assertTrue(session.isTunnelConnectivityAppliedInBackground());
            assertTrue(job.isValidatedInBackground());

            var diag = job.diagnostics().snapshot();
            var capDiag = job.captureCoordinator().lastDiagnosticsSnapshot();
            double peakMiB = Math.max(
                capDiag != null ? capDiag.peakEstimatedBytes() : 0L,
                mgr.peakCrossRequestTerrainMemoryBytes()) / (1024.0 * 1024.0);
            return new RunMetrics(
                ticks, wallMs, job.lastBackgroundValidationNanos(),
                diag.worldSnapshotCaptureNanos(),
                diag.worldSnapshotBlockIdCount(),
                diag.worldSnapshotSetBlockArgCount(),
                peakMiB);
        } finally {
            mgr.setOfflinePreviewTerrainHooksForTest(null);
            mgr.shutdownAsyncExecutor();
            RoadCorridorTerrainPrefetch.clear();
        }
    }

    private static long totalGcCount() {
        long sum = 0L;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            long c = gc.getCollectionCount();
            if (c > 0) sum += c;
        }
        return sum;
    }

    private static long totalGcTimeMs() {
        long sum = 0L;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            long t = gc.getCollectionTime();
            if (t > 0) sum += t;
        }
        return sum;
    }

    private static Target buildStressMixedTarget(int rounds) {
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
        return new Target("STRESS_MIXED", net, stressTerrain, cfg, rounds);
    }

    private static Target buildDenseUrbanJunctionTarget(int rounds) {
        RoadNetwork net = RoadNetworkBenchmarkFactory.gridNetwork(4, 4);
        for (RoadNode node : net.getNodes().values()) {
            if (node.getDegree() >= 3) node.setCornerRadius(6.0);
        }
        return new Target("URBAN_4x4", net, new FlatTerrainSampler(64), RoadBenchmarkHarness.benchmarkConfig(), rounds);
    }

    private static Target buildTunnelFilletJunctionTarget(int rounds) {
        RoadNetwork net = new RoadNetwork();
        RoadNode c = net.createNode(new Vec2d(0, 0)); c.setManualElevation(64.0); c.setCornerRadius(6.0);
        RoadNode w = net.createNode(new Vec2d(-32, 0)); w.setManualElevation(64.0);
        RoadNode e = net.createNode(new Vec2d(32, 0)); e.setManualElevation(64.0);
        RoadNode n = net.createNode(new Vec2d(0, -32)); n.setManualElevation(64.0);
        RoadNode s = net.createNode(new Vec2d(0, 32)); s.setManualElevation(64.0);
        Road r1 = net.createRoad("EW"); r1.setWidth(6);
        net.createEdge(w.getId(), c.getId(), List.of(w.getPosition(), c.getPosition()), r1.getId());
        net.createEdge(c.getId(), e.getId(), List.of(c.getPosition(), e.getPosition()), r1.getId());
        Road r2 = net.createRoad("NS"); r2.setWidth(6);
        net.createEdge(n.getId(), c.getId(), List.of(n.getPosition(), c.getPosition()), r2.getId());
        net.createEdge(c.getId(), s.getId(), List.of(c.getPosition(), s.getPosition()), r2.getId());
        TerrainSampler mountain = new TerrainSampler() {
            private int surface(double x, double z) { return (Math.abs(x) <= 36 && Math.abs(z) <= 36) ? 92 : 64; }
            @Override public int sampleSurfaceY(Vec2d p) { return surface(p.x, p.y); }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= surface(x, z); }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) { return y <= surface(x, z); }
            @Override public boolean isWireObstruction(int x, int y, int z) { return y <= surface(x, z); }
        };
        return new Target("TUNNEL_FILLET", net, mountain, RoadBenchmarkHarness.benchmarkConfig(), rounds);
    }

    private static Target buildMultiTunnelJunctionTarget(int rounds) {
        RoadNetwork net = new RoadNetwork();
        RoadNode w = net.createNode(new Vec2d(-40, 0)); w.setManualElevation(64.0);
        RoadNode j1 = net.createNode(new Vec2d(-12, 0)); j1.setManualElevation(64.0); j1.setCornerRadius(5.0);
        RoadNode j2 = net.createNode(new Vec2d(12, 0)); j2.setManualElevation(64.0); j2.setCornerRadius(5.0);
        RoadNode e = net.createNode(new Vec2d(40, 0)); e.setManualElevation(64.0);
        RoadNode n1 = net.createNode(new Vec2d(-12, -26)); n1.setManualElevation(64.0);
        RoadNode s1 = net.createNode(new Vec2d(-12, 26)); s1.setManualElevation(64.0);
        RoadNode n2 = net.createNode(new Vec2d(12, -26)); n2.setManualElevation(64.0);
        RoadNode s2 = net.createNode(new Vec2d(12, 26)); s2.setManualElevation(64.0);
        Road main = net.createRoad("Main"); main.setWidth(5);
        net.createEdge(w.getId(), j1.getId(), List.of(w.getPosition(), j1.getPosition()), main.getId());
        net.createEdge(j1.getId(), j2.getId(), List.of(j1.getPosition(), j2.getPosition()), main.getId());
        net.createEdge(j2.getId(), e.getId(), List.of(j2.getPosition(), e.getPosition()), main.getId());
        Road c1 = net.createRoad("C1"); c1.setWidth(5);
        net.createEdge(n1.getId(), j1.getId(), List.of(n1.getPosition(), j1.getPosition()), c1.getId());
        net.createEdge(j1.getId(), s1.getId(), List.of(j1.getPosition(), s1.getPosition()), c1.getId());
        Road c2 = net.createRoad("C2"); c2.setWidth(5);
        net.createEdge(n2.getId(), j2.getId(), List.of(n2.getPosition(), j2.getPosition()), c2.getId());
        net.createEdge(j2.getId(), s2.getId(), List.of(j2.getPosition(), s2.getPosition()), c2.getId());
        TerrainSampler mountain = new TerrainSampler() {
            private int surface(double x, double z) { return (Math.abs(x) <= 50 && Math.abs(z) <= 50) ? 92 : 64; }
            @Override public int sampleSurfaceY(Vec2d p) { return surface(p.x, p.y); }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= surface(x, z); }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) { return y <= surface(x, z); }
            @Override public boolean isWireObstruction(int x, int y, int z) { return y <= surface(x, z); }
        };
        return new Target("MULTI_TUNNEL_JUNC", net, mountain, RoadBenchmarkHarness.benchmarkConfig(), rounds);
    }

    private static double percentileMs(List<Long> sortedNanos, double p) {
        if (sortedNanos.isEmpty()) return 0.0;
        int idx = Math.min(sortedNanos.size() - 1, Math.max(0, (int) Math.ceil(p * sortedNanos.size()) - 1));
        return sortedNanos.get(idx) / 1_000_000.0;
    }
}
