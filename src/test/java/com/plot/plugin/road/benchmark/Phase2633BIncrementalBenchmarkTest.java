package com.plot.plugin.road.benchmark;

import com.plot.api.geometry.Vec2d;
import com.plot.core.material.MaterialMix;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.RoadNetworkPreviewSession;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.pipeline.RoadIncrementalGenerationCache;
import com.plot.test.world.IdentityCoordinateService;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.6.3.3B / 2.6.3.3B.1 (IGA06 / Section 9) 增量生成性能基准：
 * 同进程对照禁用缓存冷生成、启用缓存冷生成、重复生成、单边编辑与单路口编辑耗时，
 * 并分解缓存键计算、缓存写入复制、缓存读取复制、全网聚合耗时与近似缓存方块记录总量。
 */
@Tag("benchmark")
class Phase2633BIncrementalBenchmarkTest {

    @Test
    void iga06IncrementalGenerationBenchmarkSuite() {
        // Lightweight JIT warmup so first scenario is not skewed by classloading
        RoadNetwork warmupNet = RoadNetworkBenchmarkFactory.chainNetwork(20);
        RoadNetworkGenerator warmupGen = new RoadNetworkGenerator(new RoadGenerator(
            new RoadSystemConfig("warmup"), IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
        warmupGen.generatePreview(warmupNet, new FlatTerrainSampler(64));
        warmupGen.clearIncrementalCache();

        String[] scenarioIds = {"N01", "N03", "N05", "G02", "G03"};
        System.out.println("=== Phase 2.6.3.3B.1 (Section 9) Incremental Generation Benchmark ===");
        System.out.println("Scenario | ColdOffMs | ColdOnMs (KeyMs/WrCopyMs) | RepeatMs (Speedup, KeyMs/RdCopyMs/MergeMs) | EdgeEditMs (E:Hit/Miss, J:Hit/Miss, M:MergeMs) | JuncEditMs (E:Hit/Miss, J:Hit/Miss, M:MergeMs) | CachedEntries(E/J) | ApproxCachedRecs | DigestDiffs");
        for (String id : scenarioIds) {
            RoadNetwork network;
            RoadSystemConfig config;
            TerrainSampler terrain;
            if (id.equals("N01")) {
                network = RoadNetworkBenchmarkFactory.chainNetwork(100);
                config = new RoadSystemConfig("benchmark");
                terrain = new FlatTerrainSampler(64);
            } else if (id.equals("N03")) {
                network = RoadNetworkBenchmarkFactory.chainNetwork(1000);
                config = new RoadSystemConfig("benchmark");
                terrain = new FlatTerrainSampler(64);
            } else if (id.equals("N05")) {
                network = RoadNetworkBenchmarkFactory.chainNetwork(5000);
                config = new RoadSystemConfig("benchmark");
                terrain = new FlatTerrainSampler(64);
            } else {
                RoadBenchmarkScenarioCatalog.ScenarioSpec spec = RoadBenchmarkScenarioCatalog.findById(id);
                network = spec.networkSupplier().get();
                config = spec.config();
                terrain = spec.terrain();
            }

            // 0. Disabled-cache cold baseline in the same process
            RoadNetworkGenerator coldOffGen = new RoadNetworkGenerator(
                new RoadGenerator(config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
            coldOffGen.setIncrementalCacheEnabled(false);
            TimingOnly coldOff = runTimedPreviewDropResult(coldOffGen, network, terrain);

            RoadNetworkGenerator incGen = new RoadNetworkGenerator(
                new RoadGenerator(config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
            incGen.setIncrementalCacheEnabled(true);

            // 1. Enabled-cache cold pass
            TimingOnly coldOn = runTimedPreviewDropResult(incGen, network, terrain);
            RoadIncrementalGenerationCache.StatsSnapshot coldOnStats = incGen.incrementalCache().stats();

            // 2. Repeat same input
            incGen.incrementalCache().resetStats();
            TimingOnly repeat = runTimedPreviewDropResult(incGen, network, terrain);
            RoadIncrementalGenerationCache.StatsSnapshot repeatStats = incGen.incrementalCache().stats();
            assertEquals(0L, repeatStats.edgeMisses(), id + " repeat must have 0 edge misses");
            assertEquals(0L, repeatStats.junctionMisses(), id + " repeat must have 0 junction misses");

            // 3. Single-edge / single-road edit
            RoadNetwork edgeEditNet = network.deepCopy();
            if (edgeEditNet.getRoads().size() > 1) {
                Road r0 = edgeEditNet.getRoads().values().iterator().next();
                r0.getCrossSection().getCarriageway().setMaterial(MaterialMix.single("minecraft:deepslate_bricks"));
            } else {
                RoadEdge midEdge = edgeEditNet.getEdges().values().stream()
                    .skip(edgeEditNet.getEdges().size() / 2)
                    .findFirst()
                    .orElseThrow();
                RoadNode targetNode = edgeEditNet.getNode(midEdge.getStartNodeId());
                targetNode.setPosition(targetNode.getPosition().add(new Vec2d(0.0, 2.0)));
            }
            incGen.incrementalCache().resetStats();
            TimingWithDigest edgeEdit = runTimedPreviewWithDigest(incGen, edgeEditNet, terrain);
            RoadIncrementalGenerationCache.StatsSnapshot edgeEditStats = incGen.incrementalCache().stats();

            // 4. Single-junction edit (applicable to G02 / G03)
            String juncEditSummary = "N/A";
            RoadNetwork juncEditNet = null;
            GenerationResultDigest juncEditDigest = null;
            if (id.startsWith("G")) {
                juncEditNet = network.deepCopy();
                RoadNode jNode = juncEditNet.getNodes().values().stream()
                    .filter(n -> n.getDegree() >= 4)
                    .findFirst()
                    .orElseThrow();
                jNode.setCornerRadius(6.0);
                incGen.incrementalCache().resetStats();
                TimingWithDigest juncEdit = runTimedPreviewWithDigest(incGen, juncEditNet, terrain);
                RoadIncrementalGenerationCache.StatsSnapshot jStats = incGen.incrementalCache().stats();
                juncEditDigest = juncEdit.digest();
                juncEditSummary = String.format(Locale.ROOT, "%.2f ms (E:%d/%d, J:%d/%d, M:%.2f ms)",
                    juncEdit.totalMs(), jStats.edgeHits(), jStats.edgeMisses(),
                    jStats.junctionHits(), jStats.junctionMisses(), juncEdit.mergeMs());
            }

            RoadIncrementalGenerationCache.StatsSnapshot finalStats = incGen.incrementalCache().stats();
            // Release incremental cache before running uncached cold digest check so peak heap stays low
            incGen.clearIncrementalCache();

            GenerationResultDigest expectedEditDigest = GenerationResultDigest.capture(
                coldOffGen.generatePreview(edgeEditNet, terrain));
            List<String> diffs = edgeEdit.digest().diff(expectedEditDigest, 20);
            assertEquals(List.of(), diffs, id + " incremental edge-edit must have 0 diffs vs uncached cold");

            if (juncEditNet != null && juncEditDigest != null) {
                GenerationResultDigest expectedJuncDigest = GenerationResultDigest.capture(
                    coldOffGen.generatePreview(juncEditNet, terrain));
                List<String> jDiffs = juncEditDigest.diff(expectedJuncDigest, 20);
                assertEquals(List.of(), jDiffs, id + " incremental junction-edit must have 0 diffs vs uncached cold");
            }

            double repeatSpeedup = repeat.totalMs() > 0.0 ? coldOff.totalMs() / repeat.totalMs() : 0.0;
            System.out.printf(Locale.ROOT,
                "%s | %.2f ms | %.2f ms (K:%.2f/W:%.2f) | %.2f ms (%.2fx, K:%.2f/R:%.2f/M:%.2f) | %.2f ms (E:%d/%d, J:%d/%d, M:%.2f) | %s | %d/%d | %d | %d%n",
                id,
                coldOff.totalMs(),
                coldOn.totalMs(),
                coldOnStats.keyComputeNanos() / 1_000_000.0,
                coldOnStats.cacheWriteCopyNanos() / 1_000_000.0,
                repeat.totalMs(),
                repeatSpeedup,
                repeatStats.keyComputeNanos() / 1_000_000.0,
                repeatStats.cacheReadCopyNanos() / 1_000_000.0,
                repeat.mergeMs(),
                edgeEdit.totalMs(),
                edgeEditStats.edgeHits(),
                edgeEditStats.edgeMisses(),
                edgeEditStats.junctionHits(),
                edgeEditStats.junctionMisses(),
                edgeEdit.mergeMs(),
                juncEditSummary,
                finalStats.cachedEdgeCount(),
                finalStats.cachedJunctionCount(),
                finalStats.approximateCachedRecords(),
                diffs.size());
            assertTrue(repeatStats.edgeHits() > 0, id + " must record edge hits");
        }
    }

    private record TimingOnly(double totalMs, double mergeMs) {
    }

    private record TimingWithDigest(double totalMs, double mergeMs, GenerationResultDigest digest) {
    }

    private static TimingOnly runTimedPreviewDropResult(
            RoadNetworkGenerator generator,
            RoadNetwork network,
            TerrainSampler terrain) {
        long t0 = System.nanoTime();
        RoadNetworkPreviewSession session = generator.beginPreviewSession(network, terrain);
        generator.preparePreviewSession(session);
        while (session.hasMoreEdges()) {
            generator.tickPreviewSessionEdges(session, Integer.MAX_VALUE);
        }
        while (session.hasMoreJunctions()) {
            generator.tickPreviewSessionJunctions(session, Integer.MAX_VALUE);
        }
        generator.applyPreviewSessionTunnelConnectivity(session);
        while (session.aggregationStep() != RoadNetworkPreviewSession.AggregationStep.DONE) {
            generator.tickPreviewSessionAggregation(session, Long.MAX_VALUE);
        }
        long elapsedNanos = System.nanoTime() - t0;
        double mergeMs = session.stageTimings().mergeTotalNanos() / 1_000_000.0;
        return new TimingOnly(elapsedNanos / 1_000_000.0, mergeMs);
    }

    private static TimingWithDigest runTimedPreviewWithDigest(
            RoadNetworkGenerator generator,
            RoadNetwork network,
            TerrainSampler terrain) {
        long t0 = System.nanoTime();
        RoadNetworkPreviewSession session = generator.beginPreviewSession(network, terrain);
        generator.preparePreviewSession(session);
        while (session.hasMoreEdges()) {
            generator.tickPreviewSessionEdges(session, Integer.MAX_VALUE);
        }
        while (session.hasMoreJunctions()) {
            generator.tickPreviewSessionJunctions(session, Integer.MAX_VALUE);
        }
        generator.applyPreviewSessionTunnelConnectivity(session);
        while (session.aggregationStep() != RoadNetworkPreviewSession.AggregationStep.DONE) {
            generator.tickPreviewSessionAggregation(session, Long.MAX_VALUE);
        }
        long elapsedNanos = System.nanoTime() - t0;
        double mergeMs = session.stageTimings().mergeTotalNanos() / 1_000_000.0;
        GenerationResultDigest digest = GenerationResultDigest.capture(session.completedPreview());
        return new TimingWithDigest(elapsedNanos / 1_000_000.0, mergeMs, digest);
    }
}
