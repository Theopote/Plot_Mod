package com.plot.plugin.road.benchmark;

import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.RoadNetworkPreviewSession;
import com.plot.plugin.road.async.CapturedWorldBlockSnapshot;
import com.plot.plugin.road.async.RoadPreviewAsyncExecutor;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.async.RoadPreviewFrameDiagnostics;
import com.plot.plugin.road.async.RoadPreviewRequest;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.6.4.1 / 2.6.4.2A (APA03–APA05 / Section 11) 主线程帧耗时、后台迁移前后对比与 Ghost 准备诊断基线测试。
 */
@Tag("benchmark")
class Phase2641FrameTimeDiagnosticsBenchmarkTest {

    @Test
    void apa03To05MeasureMainThreadFrameTimeAndGhostBreakdown() throws Exception {
        System.out.println("=== Phase 2.6.4.2A Main-Thread Frame-Time Diagnostics: Main-Thread-Only vs Hybrid Background (A+B+C+D+E) ===");
        System.out.println("Nominal budget: GenTick=8.00 ms, GhostTick=6.00 ms (offline headless JVM, excludes Minecraft rendering/chunk IO)");
        System.out.println("Scenario | Mode | TotalWallMs | MainThreadSumMs | ReqCapMs | WorldSnapMs | BgQueueMs | BgComputeMs | DeliverMs | PrepareMs | MaxEdgeMs | MaxValMs | Ticks(Over8ms) | MainTick P50 / P95 / Max (ms)");

        // Warmup
        measureMainThreadOnly("WARMUP", RoadNetworkBenchmarkFactory.chainNetwork(30),
            new RoadSystemConfig("warm"), new FlatTerrainSampler(64), false);

        RoadPreviewAsyncExecutor executor = new RoadPreviewAsyncExecutor("Bench-2642A-Worker");
        try {
            for (String id : List.of("G02", "G03", "M03", "M04")) {
                RoadBenchmarkScenarioCatalog.ScenarioSpec spec = RoadBenchmarkScenarioCatalog.findById(id);
                measureMainThreadOnly(id, spec.networkSupplier().get(), spec.config(), spec.terrain(), true);
                measureHybridBackground(id, spec.networkSupplier().get(), spec.config(), spec.terrain(), executor);
            }
            RoadNetwork n05a = RoadNetworkBenchmarkFactory.chainNetwork(5000);
            RoadNetwork n05b = RoadNetworkBenchmarkFactory.chainNetwork(5000);
            measureMainThreadOnly("N05", n05a, new RoadSystemConfig("n05"), new FlatTerrainSampler(64), true);
            measureHybridBackground("N05", n05b, new RoadSystemConfig("n05"), new FlatTerrainSampler(64), executor);
        } finally {
            executor.shutdown();
        }
    }

    private static void measureMainThreadOnly(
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
        diag.recordChunkFootprint(fpElapsed);
        diag.recordTick(fpElapsed);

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
        RoadNetworkGenerator.PreviewResult result = session.completedPreview();
        assertNotNull(result);
        long ghostT0 = System.nanoTime();
        List<Map<BlockPos, String>> batches = RoadPreviewAsyncExecutor.buildGhostUploadBatchesPure(
            result.aggregate(), 512, RoadPreviewCancellationToken.none());
        long ghostElapsed = System.nanoTime() - ghostT0;
        diag.recordTick(ghostElapsed);
        assertTrue(batches.size() >= 0);

        double totalWallMs = (System.nanoTime() - totalT0) / 1_000_000.0;
        if (print) {
            printLine(label, "MAIN_ONLY", totalWallMs, diag.snapshot());
        }
    }

    private static void measureHybridBackground(
            String label,
            RoadNetwork network,
            RoadSystemConfig config,
            TerrainSampler terrain,
            RoadPreviewAsyncExecutor executor) throws Exception {
        RoadPreviewFrameDiagnostics diag = new RoadPreviewFrameDiagnostics(2L);
        long totalT0 = System.nanoTime();

        long capT0 = System.nanoTime();
        long seq = executor.nextRequestSeq();
        RoadPreviewRequest req = RoadPreviewRequest.capture(
            seq, network, config, IdentityCoordinateService.INSTANCE, "bench", 1L, "w", 1L, 0L, true);
        long capElapsed = System.nanoTime() - capT0;
        diag.recordRequestCapture(capElapsed);
        diag.recordTick(capElapsed);

        // Background C+D (Footprint + Crossing Reconcile + Materialize)
        var topoDone = runBg(executor, seq, req.cancellationToken(),
            tok -> RoadNetworkGenerator.preparePreviewTopologyPure(
                req.networkSnapshotCopy(), req.coordinateSnapshot(), req.configSnapshotCopy(), tok));
        diag.recordBackgroundTask(topoDone.queueNanos(), topoDone.computeNanos());

        long deliv1T0 = System.nanoTime();
        RoadNetworkGenerator gen = req.createIsolatedGenerator(BlockProjectionHandler.getInstance(), null);
        gen.setIncrementalCacheEnabled(false);
        RoadNetworkPreviewSession session = gen.beginPreviewSessionFromPreparedTopology(
            req.networkSnapshotCopy(), topoDone.result(), terrain, req.incrementalCacheClearEpoch());
        session.bindFrameDiagnostics(diag);
        long deliv1Elapsed = System.nanoTime() - deliv1T0;
        diag.recordMainThreadDelivery(deliv1Elapsed);
        diag.recordTick(deliv1Elapsed);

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

        // Main-thread world snapshot capture -> Background B+E (Profiles + Merge)
        long snapT0 = System.nanoTime();
        CapturedWorldBlockSnapshot worldSnap = gen.captureWorldSnapshotForAggregation(session);
        long snapElapsed = System.nanoTime() - snapT0;
        diag.recordWorldSnapshotCapture(
            snapElapsed,
            worldSnap.capturedBlockIdCount(),
            worldSnap.capturedSetBlockArgCount(),
            worldSnap.totalRawQueryCount());
        diag.recordTick(snapElapsed);

        // APB11: 使用同一个 request.requestSeq() 顺序执行 Topology -> Aggregation -> Ghost Prep
        var aggDone = runBg(executor, seq, req.cancellationToken(),
            tok -> gen.computeProfilesAndMergePure(session, worldSnap, tok));
        diag.recordBackgroundTask(aggDone.queueNanos(), aggDone.computeNanos());

        long deliv2T0 = System.nanoTime();
        gen.applyPreparedAggregationToSession(session, aggDone.result());
        long deliv2Elapsed = System.nanoTime() - deliv2T0;
        diag.recordMainThreadDelivery(deliv2Elapsed);
        diag.recordTick(deliv2Elapsed);

        while (true) {
            long t0 = System.nanoTime();
            boolean done = gen.tickPreviewSessionAggregation(session, 8_000_000L);
            diag.recordTick(System.nanoTime() - t0);
            if (done) break;
        }
        RoadNetworkGenerator.PreviewResult result = session.completedPreview();
        assertNotNull(result);

        // Background A (Ghost pure batch prep, same requestSeq!)
        RoadGenerationResult agg = result.aggregate();
        var ghostDone = runBg(executor, seq, req.cancellationToken(),
            tok -> RoadPreviewAsyncExecutor.buildGhostUploadBatchesPure(agg, 512, tok));
        diag.recordBackgroundTask(ghostDone.queueNanos(), ghostDone.computeNanos());

        double totalWallMs = (System.nanoTime() - totalT0) / 1_000_000.0;
        printLine(label, "HYBRID_2642A", totalWallMs, diag.snapshot());
    }

    private static <T> RoadPreviewAsyncExecutor.CompletedTask<T> runBg(
            RoadPreviewAsyncExecutor executor,
            long seq,
            RoadPreviewCancellationToken token,
            java.util.function.Function<RoadPreviewCancellationToken, T> work) throws Exception {
        AtomicReference<RoadPreviewAsyncExecutor.CompletedTask<T>> ref = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        executor.submitLatest(seq, token, work, done -> {
            ref.set(done);
            latch.countDown();
        });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (latch.getCount() > 0 && System.nanoTime() < deadline) {
            executor.drainMainThreadDeliveries();
            Thread.sleep(1);
        }
        assertTrue(latch.await(1, TimeUnit.SECONDS));
        return ref.get();
    }

    private static void printLine(
            String label,
            String mode,
            double totalWallMs,
            RoadPreviewFrameDiagnostics.Snapshot snap) {
        var t = snap.allTicksSummary();
        System.out.printf(Locale.ROOT,
            "%s | %s | %.2f ms | %.2f ms | %.2f ms | %.2f ms (id=%d/arg=%d/raw=%d) | %.2f ms | %.2f ms | %.2f ms | %.2f ms | %.2f ms | %.2f ms | %d(%d) | %.2f / %.2f / %.2f ms%n",
            label,
            mode,
            totalWallMs,
            t.totalMs(),
            snap.requestCaptureNanos() / 1_000_000.0,
            snap.worldSnapshotCaptureNanos() / 1_000_000.0,
            snap.worldSnapshotBlockIdCount(),
            snap.worldSnapshotSetBlockArgCount(),
            snap.worldSnapshotRawQueryCount(),
            snap.backgroundQueueNanos() / 1_000_000.0,
            snap.backgroundComputeNanos() / 1_000_000.0,
            snap.mainThreadDeliveryNanos() / 1_000_000.0,
            snap.prepareTotalNanos() / 1_000_000.0,
            snap.maxSingleEdgeNanos() / 1_000_000.0,
            snap.maxValidationTickNanos() / 1_000_000.0,
            t.sampleCount(),
            t.overBudgetCount(),
            t.p50Ms(),
            t.p95Ms(),
            t.maxMs());
    }
}
