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
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.4.2B.4.3 (B43-11): 隧道路口壳层及连通性后台迁移性能复测基准（离线模拟，非真机 FPS）。
 * <p>
 * 覆盖 G02、G03、M03、M04、N05、STRESS_MIXED、URBAN_4x4、TUNNEL_FILLET，
 * 重点验证 TUNNEL_FILLET 场景此前报告的 43.56 ms Connectivity 尖峰消除情况。
 */
@Tag("benchmark")
class Phase2642B43PerformanceBenchmarkTest {

    private record Target(String id, RoadNetwork network, TerrainSampler terrain, RoadSystemConfig config) {
    }

    @Test
    void benchmarkB42MainConnectivityVsB43BackgroundConnectivity() {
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
        targets.add(buildDenseUrbanJunctionTarget());
        targets.add(buildTunnelFilletJunctionTarget());

        System.out.println("=== Phase 2.6.4.2B.4.3 Background Tunnel Shell + Connectivity Benchmark (Offline) ===");
        System.out.println("| Scenario | MainConn ms | BgShell ms | BgConn ms | ConnInput ms | ConnDeliver ms | Job Tick P50/P95/Max ms | Total ms | PeakSnap MiB | WorldReads |");
        System.out.println("|---|---:|---:|---:|---:|---:|---|---:|---:|---:|");

        for (Target t : targets) {
            // 1. 原主线程 Shell + Connectivity 基线耗时
            RoadNetworkGenerator syncGen = new RoadNetworkGenerator(
                new RoadGenerator(t.config().copyForSnapshot(), coords, BlockProjectionHandler.getInstance()));
            syncGen.setIncrementalCacheEnabled(false);
            RoadNetworkPreviewSession syncSession = syncGen.beginPreviewSession(t.network().snapshot(), t.terrain());
            syncGen.preparePreviewSession(syncSession);
            while (syncSession.hasMoreEdges()) {
                syncGen.tickPreviewSessionEdges(syncSession, Integer.MAX_VALUE);
            }
            while (syncSession.hasMoreJunctions()) {
                syncGen.tickPreviewSessionJunctions(syncSession, Integer.MAX_VALUE);
            }
            long syncConnT0 = System.nanoTime();
            syncGen.applyPreviewSessionTunnelConnectivity(syncSession);
            double mainConnMs = (System.nanoTime() - syncConnT0) / 1_000_000.0;

            // 2. B.4.3 真实 RoadPreviewManager + RoadNetworkPreviewJob（全后台 Prepare/Edges/Junctions/Connectivity/Aggregate）
            AtomicLong worldReads = new AtomicLong(0L);
            TerrainSampler countingTerrain = countingTerrainSampler(t.terrain(), worldReads);
            RoadTerrainSnapshotDiagnostics.VoxelFlagsReader baseReader =
                RoadTerrainSnapshotDiagnostics.fromTerrainSampler(t.terrain());
            RoadTerrainSnapshotDiagnostics.VoxelFlagsReader countingReader = (x, y, z) -> {
                worldReads.incrementAndGet();
                return baseReader.readVoxelFlags(x, y, z);
            };

            PluginContext host = PluginContext.from(ApplicationContext.getInstance());
            RoadPreviewManager mgr = new RoadPreviewManager(new RoadProjectStatus(), host);
            try {
                mgr.setNetworkGenerator(new RoadNetworkGenerator(
                    new RoadGenerator(t.config().copyForSnapshot(), coords, BlockProjectionHandler.getInstance())));
                String worldKey = "b43-bench-" + t.id();
                mgr.setWorldKeyLookup(() -> worldKey);
                mgr.setOfflinePreviewTerrainHooksForTest(new RoadPreviewManager.OfflinePreviewTerrainHooks(
                    () -> new ProductionContext(
                        worldKey,
                        "minecraft:overworld",
                        RoadCorridorTerrainPrefetch.worldTerrainEpoch(),
                        projFp),
                    () -> countingTerrain,
                    () -> countingReader,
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
                assertTrue(session.areJunctionsGeneratedInBackground());
                assertTrue(session.isTunnelConnectivityAppliedInBackground());
                assertEquals(1, session.tunnelShellInvocationCount());
                assertEquals(1, session.tunnelConnectivityInvocationCount());

                double bgShellMs = job.lastBackgroundShellNanos() / 1_000_000.0;
                double bgConnMs = job.lastBackgroundConnectivityNanos() / 1_000_000.0;
                double connInputMs = job.lastBackgroundConnectivityInputNanos() / 1_000_000.0;
                double connDeliverMs = job.lastBackgroundConnectivityDeliveryNanos() / 1_000_000.0;
                var capDiag = job.captureCoordinator().lastDiagnosticsSnapshot();
                double peakMiB = Math.max(
                    capDiag != null ? capDiag.peakEstimatedBytes() : 0L,
                    mgr.peakCrossRequestTerrainMemoryBytes()) / (1024.0 * 1024.0);

                Collections.sort(fullJobTicks);
                double p50 = percentileMs(fullJobTicks, 0.50);
                double p95 = percentileMs(fullJobTicks, 0.95);
                double max = percentileMs(fullJobTicks, 1.00);

                System.out.printf(
                    "| %s | %.2f | %.2f | %.2f | %.3f | %.3f | %.2f / %.2f / %.2f | %d | %.2f | %d |%n",
                    t.id(), mainConnMs, bgShellMs, bgConnMs, connInputMs, connDeliverMs,
                    p50, p95, max, wallMs, peakMiB, worldReads.get());
            } finally {
                mgr.setOfflinePreviewTerrainHooksForTest(null);
                mgr.shutdownAsyncExecutor();
            }
        }
    }

    private static TerrainSampler countingTerrainSampler(TerrainSampler delegate, AtomicLong counter) {
        return new TerrainSampler() {
            @Override public int sampleSurfaceY(Vec2d p) { counter.incrementAndGet(); return delegate.sampleSurfaceY(p); }
            @Override public int sampleColumnTopY(Vec2d p) { counter.incrementAndGet(); return delegate.sampleColumnTopY(p); }
            @Override public boolean isChunkLoaded(int x, int z) { return delegate.isChunkLoaded(x, z); }
            @Override public boolean isSolidBlock(int x, int y, int z) { counter.incrementAndGet(); return delegate.isSolidBlock(x, y, z); }
            @Override public boolean isFluidBlock(int x, int y, int z) { counter.incrementAndGet(); return delegate.isFluidBlock(x, y, z); }
            @Override public boolean isGravityAffectedBlock(int x, int y, int z) { counter.incrementAndGet(); return delegate.isGravityAffectedBlock(x, y, z); }
            @Override public boolean isRoadClearableDecoration(int x, int y, int z) { counter.incrementAndGet(); return delegate.isRoadClearableDecoration(x, y, z); }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) { counter.incrementAndGet(); return delegate.isConstructionVolumeObstruction(x, y, z); }
            @Override public boolean isWireObstruction(int x, int y, int z) { counter.incrementAndGet(); return delegate.isWireObstruction(x, y, z); }
        };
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

    private static Target buildDenseUrbanJunctionTarget() {
        RoadNetwork net = RoadNetworkBenchmarkFactory.gridNetwork(4, 4);
        for (RoadNode node : net.getNodes().values()) {
            if (node.getDegree() >= 3) {
                node.setCornerRadius(6.0);
            }
        }
        return new Target("URBAN_4x4", net, new FlatTerrainSampler(64), RoadBenchmarkHarness.benchmarkConfig());
    }

    private static Target buildTunnelFilletJunctionTarget() {
        RoadNetwork net = new RoadNetwork();
        RoadNode c = net.createNode(new Vec2d(0, 0));
        c.setManualElevation(64.0);
        c.setCornerRadius(6.0);
        RoadNode w = net.createNode(new Vec2d(-32, 0));
        w.setManualElevation(64.0);
        RoadNode e = net.createNode(new Vec2d(32, 0));
        e.setManualElevation(64.0);
        RoadNode n = net.createNode(new Vec2d(0, -32));
        n.setManualElevation(64.0);
        RoadNode s = net.createNode(new Vec2d(0, 32));
        s.setManualElevation(64.0);
        Road r1 = net.createRoad("EW");
        r1.setWidth(6);
        net.createEdge(w.getId(), c.getId(), List.of(w.getPosition(), c.getPosition()), r1.getId());
        net.createEdge(c.getId(), e.getId(), List.of(c.getPosition(), e.getPosition()), r1.getId());
        Road r2 = net.createRoad("NS");
        r2.setWidth(6);
        net.createEdge(n.getId(), c.getId(), List.of(n.getPosition(), c.getPosition()), r2.getId());
        net.createEdge(c.getId(), s.getId(), List.of(c.getPosition(), s.getPosition()), r2.getId());

        TerrainSampler mountain = new TerrainSampler() {
            private int surface(double x, double z) {
                return (Math.abs(x) <= 36 && Math.abs(z) <= 36) ? 92 : 64;
            }
            @Override public int sampleSurfaceY(Vec2d p) { return surface(p.x, p.y); }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= surface(x, z); }
            @Override public boolean isConstructionVolumeObstruction(int x, int y, int z) { return y <= surface(x, z); }
            @Override public boolean isWireObstruction(int x, int y, int z) { return y <= surface(x, z); }
        };
        return new Target("TUNNEL_FILLET", net, mountain, RoadBenchmarkHarness.benchmarkConfig());
    }

    private static double percentileMs(List<Long> sortedNanos, double p) {
        if (sortedNanos.isEmpty()) return 0.0;
        int idx = Math.min(sortedNanos.size() - 1, Math.max(0, (int) Math.ceil(p * sortedNanos.size()) - 1));
        return sortedNanos.get(idx) / 1_000_000.0;
    }
}
