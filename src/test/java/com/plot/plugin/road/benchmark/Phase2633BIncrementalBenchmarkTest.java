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
 * Phase 2.6.3.3B (IGA06) 增量生成性能基准：
 * 在 N01 / N03 / N05 / G02 / G03 上实测冷生成、同输入重复生成、单边编辑与单路口编辑耗时、
 * 命中/未命中统计、聚合耗时及与无缓存冷生成的 {@link GenerationResultDigest} 0 差异。
 */
@Tag("benchmark")
class Phase2633BIncrementalBenchmarkTest {

    @Test
    void iga06IncrementalGenerationBenchmarkSuite() {
        // Lightweight JIT warmup so N01 cold time is not skewed by classloading
        RoadNetwork warmupNet = RoadNetworkBenchmarkFactory.chainNetwork(20);
        RoadNetworkGenerator warmupGen = new RoadNetworkGenerator(new RoadGenerator(
            new RoadSystemConfig("warmup"), IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
        warmupGen.generatePreview(warmupNet, new FlatTerrainSampler(64));
        warmupGen.clearIncrementalCache();

        String[] scenarioIds = {"N01", "N03", "N05", "G02", "G03"};
        System.out.println("=== Phase 2.6.3.3B (IGA06) Incremental Generation Benchmark ===");
        System.out.println("Scenario | ColdMs | RepeatMs (Speedup) | EdgeEditMs (EdgeHit/Miss, JuncHit/Miss, MergeMs) | JuncEditMs (EdgeHit/Miss, JuncHit/Miss, MergeMs) | DigestDiffs");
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

            RoadNetworkGenerator incGen = new RoadNetworkGenerator(
                new RoadGenerator(config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
            incGen.setIncrementalCacheEnabled(true);

            // 1. Cold pass (do not retain PreviewResult in memory for N05/G03 heap headroom)
            TimingOnly cold = runTimedPreviewDropResult(incGen, network, terrain);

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
                // Single-road chain (N01/N03/N05): perturb one interior node slightly so only its 2 incident edges change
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

            // Release incremental cache before running uncached cold digest check so peak heap stays low
            incGen.clearIncrementalCache();

            RoadNetworkGenerator coldCheck = new RoadNetworkGenerator(
                new RoadGenerator(config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
            coldCheck.setIncrementalCacheEnabled(false);
            GenerationResultDigest expectedEditDigest = GenerationResultDigest.capture(
                coldCheck.generatePreview(edgeEditNet, terrain));
            List<String> diffs = edgeEdit.digest().diff(expectedEditDigest, 20);
            assertEquals(List.of(), diffs, id + " incremental edge-edit must have 0 diffs vs uncached cold");

            if (juncEditNet != null && juncEditDigest != null) {
                GenerationResultDigest expectedJuncDigest = GenerationResultDigest.capture(
                    coldCheck.generatePreview(juncEditNet, terrain));
                List<String> jDiffs = juncEditDigest.diff(expectedJuncDigest, 20);
                assertEquals(List.of(), jDiffs, id + " incremental junction-edit must have 0 diffs vs uncached cold");
            }

            double repeatSpeedup = repeat.totalMs() > 0.0 ? cold.totalMs() / repeat.totalMs() : 0.0;
            System.out.printf(Locale.ROOT,
                "%s | %.2f ms | %.2f ms (%.2fx) | %.2f ms (E:%d/%d, J:%d/%d, M:%.2f ms) | %s | %d%n",
                id,
                cold.totalMs(),
                repeat.totalMs(),
                repeatSpeedup,
                edgeEdit.totalMs(),
                edgeEditStats.edgeHits(),
                edgeEditStats.edgeMisses(),
                edgeEditStats.junctionHits(),
                edgeEditStats.junctionMisses(),
                edgeEdit.mergeMs(),
                juncEditSummary,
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
