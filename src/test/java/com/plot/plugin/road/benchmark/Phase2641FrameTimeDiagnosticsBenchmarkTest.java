package com.plot.plugin.road.benchmark;

import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.RoadNetworkPreviewSession;
import com.plot.plugin.road.async.RoadPreviewAsyncExecutor;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.async.RoadPreviewFrameDiagnostics;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.6.4.1 (APA03 / APA04 / APA05 / Section 11) 主线程帧耗时、超预算次数与 Ghost 准备诊断基线测试。
 */
@Tag("benchmark")
class Phase2641FrameTimeDiagnosticsBenchmarkTest {

    @Test
    void apa03To05MeasureMainThreadFrameTimeAndGhostBreakdown() {
        System.out.println("=== Phase 2.6.4.1 (APA03–APA05) Main-Thread Frame-Time & Ghost Diagnostics Baseline ===");
        System.out.println("Nominal budget: GenTick=8.00 ms, GhostTick=6.00 ms (offline headless JVM, excludes Minecraft rendering/chunk IO)");
        System.out.println("Scenario | TotalGenMs | FootprintMs | BeginMs | PrepareMs | MaxEdgeMs | MaxJuncMs | MergeMs | MaxValMs | Ticks (Over8ms) | Tick P50 / P95 / P99 / Max (ms) | GhostConvertMs (Blocks)");

        // Warmup
        measureScenario("WARMUP", RoadNetworkBenchmarkFactory.chainNetwork(30),
            new RoadSystemConfig("warm"), new FlatTerrainSampler(64), false);

        for (String id : List.of("G02", "G03", "M03", "M04")) {
            RoadBenchmarkScenarioCatalog.ScenarioSpec spec = RoadBenchmarkScenarioCatalog.findById(id);
            measureScenario(id, spec.networkSupplier().get(), spec.config(), spec.terrain(), true);
        }
        measureScenario("N05", RoadNetworkBenchmarkFactory.chainNetwork(5000),
            new RoadSystemConfig("n05"), new FlatTerrainSampler(64), true);
    }

    private static void measureScenario(
            String label,
            RoadNetwork network,
            RoadSystemConfig config,
            TerrainSampler terrain,
            boolean print) {
        RoadNetworkGenerator gen = new RoadNetworkGenerator(new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
        gen.setIncrementalCacheEnabled(false);

        RoadPreviewFrameDiagnostics diag = new RoadPreviewFrameDiagnostics(1L);
        long totalT0 = System.nanoTime();

        long fpT0 = System.nanoTime();
        RoadCorridorTerrainPrefetch.computeConservativeNetworkChunkFootprint(
            network, IdentityCoordinateService.INSTANCE, config, 1);
        long fpElapsed = System.nanoTime() - fpT0;

        long bsT0 = System.nanoTime();
        RoadNetworkPreviewSession session = gen.beginPreviewSession(network, terrain);
        long bsElapsed = System.nanoTime() - bsT0;
        diag.recordBeginSession(bsElapsed);
        diag.recordTick(bsElapsed);
        session.bindFrameDiagnostics(diag);

        long prepT0 = System.nanoTime();
        gen.preparePreviewSession(session);
        diag.recordTick(System.nanoTime() - prepT0);

        while (session.hasMoreEdges()) {
            long t0 = System.nanoTime();
            gen.tickPreviewSessionEdges(session, RoadNetworkGenerator.PREVIEW_EDGES_PER_TICK, 8_000_000L);
            diag.recordTick(System.nanoTime() - t0);
        }
        while (session.hasMoreJunctions()) {
            long t0 = System.nanoTime();
            gen.tickPreviewSessionJunctions(session, RoadNetworkGenerator.PREVIEW_JUNCTIONS_PER_TICK, 8_000_000L);
            diag.recordTick(System.nanoTime() - t0);
        }
        while (true) {
            long t0 = System.nanoTime();
            boolean done = gen.tickPreviewSessionTunnelConnectivity(session, 8_000_000L);
            diag.recordTick(System.nanoTime() - t0);
            if (done) break;
        }
        while (true) {
            long t0 = System.nanoTime();
            boolean done = gen.tickPreviewSessionAggregation(session, 8_000_000L);
            diag.recordTick(System.nanoTime() - t0);
            if (done) break;
        }
        double totalGenMs = (System.nanoTime() - totalT0) / 1_000_000.0;
        RoadNetworkGenerator.PreviewResult result = session.completedPreview();
        assertNotNull(result);

        // 测量纯 Ghost 批次数据转换成本（可安全迁移后台线程）
        RoadGenerationResult agg = result.aggregate();
        long ghostConvT0 = System.nanoTime();
        List<Map<BlockPos, String>> batches = RoadPreviewAsyncExecutor.buildGhostUploadBatchesPure(
            agg, 512, RoadPreviewCancellationToken.none());
        long ghostConvNanos = System.nanoTime() - ghostConvT0;
        diag.recordGhostBeginConvert(ghostConvNanos, agg.placementRecords.size());
        assertTrue(batches.size() >= 0);

        if (print) {
            RoadPreviewFrameDiagnostics.Snapshot snap = diag.snapshot();
            var t = snap.allTicksSummary();
            System.out.printf(Locale.ROOT,
                "%s | %.2f ms | %.2f ms | %.2f ms | %.2f ms | %.2f ms | %.2f ms | %.2f ms | %.2f ms | %d (%d) | %.2f / %.2f / %.2f / %.2f ms | %.2f ms (%d)%n",
                label,
                totalGenMs,
                fpElapsed / 1_000_000.0,
                snap.beginSessionNanos() / 1_000_000.0,
                snap.prepareTotalNanos() / 1_000_000.0,
                snap.maxSingleEdgeNanos() / 1_000_000.0,
                snap.maxSingleJunctionNanos() / 1_000_000.0,
                snap.aggregationMergeNanos() / 1_000_000.0,
                snap.maxValidationTickNanos() / 1_000_000.0,
                t.sampleCount(),
                t.overBudgetCount(),
                t.p50Ms(),
                t.p95Ms(),
                t.p99Ms(),
                t.maxMs(),
                ghostConvNanos / 1_000_000.0,
                agg.placementRecords.size());
        }
    }
}
