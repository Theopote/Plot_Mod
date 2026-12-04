package com.plot.plugin.road.benchmark;

import com.plot.api.geometry.Vec2d;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.pipeline.RoadEdgeStageProfiler;
import com.plot.test.world.IdentityCoordinateService;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.Locale;

/**
 * PIC04: 极限规模冷启动专项诊断（独立运行 N04 / N05，对照 1-Road-N-Edges vs N-Roads-1-Edge）。
 */
@Tag("benchmark")
class Phase2631ColdStartDiagnosisTest {

    @Test
    void pic04CompareSingleRoadChainVsIndependentRoadsAt2500And5000() {
        measureCase("N04_1ROAD_2500", () -> RoadNetworkBenchmarkFactory.chainNetwork(2500));
        measureCase("N04_2500ROADS", () -> independentRoadsNetwork(2500));
        measureCase("N05_1ROAD_5000", () -> RoadNetworkBenchmarkFactory.chainNetwork(5000));
        measureCase("N05_5000ROADS", () -> independentRoadsNetwork(5000));
    }

    private static RoadNetwork independentRoadsNetwork(int edgeCount) {
        RoadNetwork network = new RoadNetwork();
        for (int i = 0; i < edgeCount; i++) {
            Road road = network.createRoad("ind-road-" + i);
            road.setWidth(5);
            double x0 = i * 20.0;
            double z = (i % 50) * 16.0;
            RoadNode a = network.createNode(new Vec2d(x0, z));
            RoadNode b = network.createNode(new Vec2d(x0 + 10.0, z));
            network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());
        }
        return network;
    }

    private static void measureCase(String label, java.util.function.Supplier<RoadNetwork> supplier) {
        RoadNetwork network = supplier.get();
        RoadGenerator gen = new RoadGenerator(
            RoadBenchmarkHarness.benchmarkConfig(),
            IdentityCoordinateService.INSTANCE,
            BlockProjectionHandler.getInstance());
        RoadNetworkGenerator netGen = new RoadNetworkGenerator(gen);
        var terrain = new FlatTerrainSampler(64);

        // 1 warmup + 2 measured runs
        netGen.generatePreviewTimed(network, terrain);
        System.gc();

        for (int run = 1; run <= 2; run++) {
            long gcCount0 = totalGcCount();
            long gcTime0 = totalGcTimeMs();
            RoadEdgeStageProfiler.reset(true);
            long t0 = System.nanoTime();
            var timed = netGen.generatePreviewTimed(network, terrain);
            double totalMs = (System.nanoTime() - t0) / 1_000_000.0;
            var snap = RoadEdgeStageProfiler.snapshot();
            RoadEdgeStageProfiler.reset(false);
            long gcCount = totalGcCount() - gcCount0;
            long gcTime = totalGcTimeMs() - gcTime0;
            var st = timed.stageTimings();
            int edges = network.getEdges().size();
            System.out.printf(Locale.ROOT,
                "[PIC04] %s run=%d edges=%d placements=%d totalMs=%.2f prepMs=%.2f edgeGenMs=%.2f (avgEdge=%.3fms) mergeMs=%.2f valMs=%.2f gcCount=%d gcMs=%d%n",
                label, run, edges, timed.preview().aggregate().placementRecords.size(),
                totalMs,
                st.prepareSessionNanos() / 1_000_000.0,
                st.edgeGenerationNanos() / 1_000_000.0,
                (st.edgeGenerationNanos() / 1_000_000.0) / Math.max(1, edges),
                st.mergeTotalNanos() / 1_000_000.0,
                st.validateTotalNanos() / 1_000_000.0,
                gcCount, gcTime);
            if (run == 2) {
                snap.entrySet().stream()
                    .sorted((a, b) -> Long.compare(b.getValue().totalNanos(), a.getValue().totalNanos()))
                    .limit(6)
                    .forEach(e -> System.out.printf(Locale.ROOT,
                        "  top-stage %-30s totalMs=%8.2f calls=%d%n",
                        e.getKey(), e.getValue().totalNanos() / 1_000_000.0, e.getValue().calls()));
            }
        }
    }

    private static long totalGcCount() {
        long sum = 0;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            long c = bean.getCollectionCount();
            if (c > 0) {
                sum += c;
            }
        }
        return sum;
    }

    private static long totalGcTimeMs() {
        long sum = 0;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            long t = bean.getCollectionTime();
            if (t > 0) {
                sum += t;
            }
        }
        return sum;
    }
}
