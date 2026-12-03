package com.plot.plugin.road.benchmark;

import com.plot.api.geometry.Vec2d;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode;
import com.plot.plugin.road.pipeline.RoadEdgeStageProfiler;
import com.plot.plugin.road.terrain.RoadTerrainStyle;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Phase 2.6.2.1 深度剖析运行器：
 * 输出 PFB01 单边内部各阶段耗时分布与对照实验 A–F，支持挂载 JFR 采样。
 */
public final class RoadEdgeProfilingRunner {

    private RoadEdgeProfilingRunner() {
    }

    public static void main(String[] args) {
        System.out.println("=== PFB01: Single-Edge Internal Stage Breakdown ===");
        profileScenario("N01", () -> RoadNetworkBenchmarkFactory.chainNetwork(100),
            new FlatTerrainSampler(64), RoadBenchmarkHarness.benchmarkConfig());
        profileScenario("N02", () -> RoadNetworkBenchmarkFactory.chainNetwork(500),
            new FlatTerrainSampler(64), RoadBenchmarkHarness.benchmarkConfig());
        profileScenario("G02", () -> RoadNetworkBenchmarkFactory.gridNetwork(10, 10),
            new FlatTerrainSampler(64), RoadBenchmarkHarness.benchmarkConfig());
        var c04s = RoadBenchmarkScenarioCatalog.findById("C04_SMOOTH");
        profileScenario("C04_SMOOTH", c04s.networkSupplier(), c04s.terrain(), c04s.config());
        var m03 = RoadBenchmarkScenarioCatalog.findById("M03");
        profileScenario("M03", m03.networkSupplier(), m03.terrain(), m03.config());
        var f02 = RoadBenchmarkScenarioCatalog.findById("F02");
        profileScenario("F02", f02.networkSupplier(), f02.terrain(), f02.config());

        System.out.println();
        System.out.println("=== Controlled Experiments A-F ===");
        TerrainSampler flat = new FlatTerrainSampler(64);
        RoadSystemConfig baseCfg = RoadBenchmarkHarness.benchmarkConfig();

        // A vs B: 1 Road with N edges vs N Roads with 1 edge each
        profileScenario("EXP-A-1Road-50Edges", () -> RoadNetworkBenchmarkFactory.chainNetwork(50), flat, baseCfg);
        profileScenario("EXP-B-50Roads-1Edge", () -> multiRoadChain(50), flat, baseCfg);
        profileScenario("EXP-A-1Road-100Edges", () -> RoadNetworkBenchmarkFactory.chainNetwork(100), flat, baseCfg);
        profileScenario("EXP-B-100Roads-1Edge", () -> multiRoadChain(100), flat, baseCfg);

        // C: Fixed 1 edge, increasing geometric length
        profileScenario("EXP-C-Len40m", () -> straightSingleEdge(40.0, 1), flat, baseCfg);
        profileScenario("EXP-C-Len120m", () -> straightSingleEdge(120.0, 1), flat, baseCfg);
        profileScenario("EXP-C-Len240m", () -> straightSingleEdge(240.0, 1), flat, baseCfg);

        // D: Fixed length 120m, increasing path segment count
        profileScenario("EXP-D-120m-1seg", () -> straightSingleEdge(120.0, 1), flat, baseCfg);
        profileScenario("EXP-D-120m-20seg", () -> straightSingleEdge(120.0, 20), flat, baseCfg);
        profileScenario("EXP-D-120m-60seg", () -> straightSingleEdge(120.0, 60), flat, baseCfg);
        profileScenario("EXP-D-120m-120seg", () -> straightSingleEdge(120.0, 120), flat, baseCfg);

        // E: Same S-curve & terrain, fixed vs STEP vs SMOOTH cross-section
        profileScenario("EXP-E-Fixed", RoadBenchmarkScenarioCatalog::multiSegmentSCurve, flat, baseCfg);
        profileScenario("EXP-E-STEP", () -> RoadBenchmarkScenarioCatalog.variableCrossSection(VariableCrossSectionTransitionMode.STEP), flat, baseCfg);
        profileScenario("EXP-E-SMOOTH", () -> RoadBenchmarkScenarioCatalog.variableCrossSection(VariableCrossSectionTransitionMode.SMOOTH), flat, baseCfg);

        // F: Same 120m path, flat vs slope vs bridge vs tunnel
        profileScenario("EXP-F-Flat", () -> straightSingleEdgeFixedY(120.0, 64), flat, baseCfg);
        profileScenario("EXP-F-SideSlope", () -> straightSingleEdgeFixedY(120.0, 64),
            RoadBenchmarkScenarioCatalog.sideSlopeTerrain(64, 6), baseCfg);
        profileScenario("EXP-F-Bridge", () -> straightSingleEdgeFixedY(120.0, 64),
            RoadBenchmarkScenarioCatalog.valleyTerrain(64, 48, 20, 100), RoadBenchmarkScenarioCatalog.bridgeConfig());
        profileScenario("EXP-F-Tunnel", () -> straightSingleEdgeFixedY(120.0, 64),
            RoadBenchmarkScenarioCatalog.mountainTerrain(64, 90, 12, 108), RoadBenchmarkScenarioCatalog.tunnelConfig(true));
    }

    private static void profileScenario(
            String id,
            Supplier<RoadNetwork> networkSupplier,
            TerrainSampler terrain,
            RoadSystemConfig config) {
        RoadNetwork network = networkSupplier.get();
        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            BlockProjectionHandler.getInstance());

        // Warmup once without profiler
        RoadEdgeStageProfiler.reset(false);
        RoadBenchmarkHarness.generatePreview(network, generator, terrain);

        // Measured run with profiler enabled
        RoadEdgeStageProfiler.reset(true);
        RoadBenchmarkHarness.PreviewRun run = RoadBenchmarkHarness.generatePreview(network, generator, terrain);
        Map<String, RoadEdgeStageProfiler.StageStat> stats = RoadEdgeStageProfiler.snapshot();
        RoadEdgeStageProfiler.reset(false);

        double totalPreviewMs = run.totalPreviewNanos() / 1_000_000.0;
        double edgeGenMs = run.stageTimings().edgeGenerationNanos() / 1_000_000.0;
        int placements = run.aggregate().placementRecords.size();

        System.out.printf(Locale.ROOT,
            "[EdgeProfile] %s roads=%d edges=%d placements=%d previewMs=%.2f edgeGenMs=%.2f%n",
            id, network.getRoads().size(), network.getEdges().size(), placements, totalPreviewMs, edgeGenMs);

        for (var stat : stats.values()) {
            if ("pipeline-total".equals(stat.stage())) {
                continue;
            }
            double pct = edgeGenMs > 0.0 ? (stat.totalMs() * 100.0 / edgeGenMs) : 0.0;
            if (stat.totalMs() >= 0.5 || pct >= 1.0) {
                System.out.printf(Locale.ROOT,
                    "    %-28s calls=%-4d total=%8.2f ms (%5.1f%%) avg=%6.3f ms max=%7.2f ms%n",
                    stat.stage(), stat.calls(), stat.totalMs(), pct, stat.avgMs(), stat.maxMs());
            }
        }
    }

    private static RoadNetwork multiRoadChain(int edgeCount) {
        RoadNetwork network = new RoadNetwork();
        RoadNode previous = network.createNode(new Vec2d(0, 0));
        for (int i = 0; i < edgeCount; i++) {
            Road road = network.createRoad("road-" + i);
            double x = (i + 1) * 10.0;
            RoadNode next = network.createNode(new Vec2d(x, 0));
            network.createEdge(
                previous.getId(),
                next.getId(),
                List.of(new Vec2d(previous.getPosition().x, 0), new Vec2d(x, 0)),
                road.getId());
            previous = next;
        }
        return network;
    }

    private static RoadNetwork straightSingleEdge(double length, int segments) {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("single-edge");
        List<Vec2d> pts = new ArrayList<>(segments + 1);
        for (int i = 0; i <= segments; i++) {
            pts.add(new Vec2d(length * i / segments, 0.0));
        }
        RoadNode a = network.createNode(pts.getFirst());
        RoadNode b = network.createNode(pts.getLast());
        network.createEdge(a.getId(), b.getId(), pts, road.getId());
        return network;
    }

    private static RoadNetwork straightSingleEdgeFixedY(double length, int y) {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("single-edge-fixed-y");
        road.setTerrainStyle(RoadTerrainStyle.SMOOTH);
        RoadNode a = network.createNode(new Vec2d(0.0, 0.0));
        RoadNode b = network.createNode(new Vec2d(length, 0.0));
        a.setManualElevation((double) y, ManualElevationOrigin.USER);
        b.setManualElevation((double) y, ManualElevationOrigin.USER);
        network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());
        return network;
    }
}
