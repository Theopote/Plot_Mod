package com.plot.plugin.road.terrain;

import com.plot.api.geometry.Vec2d;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.alignment.RoadPlanGeometry;
import com.plot.plugin.road.benchmark.RoadBenchmarkHarness;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.6.3.2 Section 9 地形采样与预取缓存性能基准。
 */
@Tag("benchmark")
class Phase2632TerrainPrefetchBenchmarkTest {

    @Test
    void measureTerrainSamplingProbeAndLocalInvalidationAcrossScenarios() {
        RoadSystemConfig config = RoadBenchmarkHarness.benchmarkConfig();
        TerrainSampler flat = new FlatTerrainSampler(64);

        Map<String, RoadNetwork> scenarios = new LinkedHashMap<>();
        scenarios.put("NORMAL_ROAD_80M", singleRoad(80, 7));
        scenarios.put("WIDE_ROAD_80M_W15", singleRoad(80, 15));
        scenarios.put("COMPLEX_JUNCTION", complexJunction());
        scenarios.put("LONG_TUNNEL_200M", singleRoad(200, 9));
        scenarios.put("G02_GRID_10x10", gridNetwork(10, 10, 20));
        scenarios.put("G03_GRID_20x20", gridNetwork(20, 20, 20));
        scenarios.put("N05_CHAIN_5000", chainNetwork(5000, 10));

        System.out.println("=== Phase 2.6.3.2 Terrain Sampling & Prefetch Metrics ===");
        for (var entry : scenarios.entrySet()) {
            String name = entry.getKey();
            RoadNetwork net = entry.getValue();

            // Warmup
            RoadWorldTerrainProbe.collectProbeStationsWithNormals(net, 2.0, RoadWorldTerrainProbe.MAX_PROBE_STATIONS);

            // 1) Measure optimized TCA05 probe vs dense reference
            long t0 = System.nanoTime();
            List<RoadWorldTerrainProbe.ProbeStation> optStations =
                RoadWorldTerrainProbe.collectProbeStationsWithNormals(net, 2.0, RoadWorldTerrainProbe.MAX_PROBE_STATIONS);
            long optProbeNs = System.nanoTime() - t0;

            long t1 = System.nanoTime();
            int denseAllocated = denseReferenceAllocatedCount(net, 2.0);
            long denseProbeNs = System.nanoTime() - t1;

            // 2) Measure corridor column collection & 24,000 cap truncation
            long t2 = System.nanoTime();
            var collected = RoadCorridorTerrainPrefetch.collectProfileSampleColumns(
                net, IdentityCoordinateService.INSTANCE, config, (p, s) -> 1.0);
            long collectNs = System.nanoTime() - t2;

            // 3) Measure local chunk invalidation evicted columns vs total columns
            RoadCorridorTerrainPrefetch.clear();
            RoadCorridorTerrainPrefetch.resetMetricsForTest();
            PrefetchedGroundTerrainSampler.Builder builder = new PrefetchedGroundTerrainSampler.Builder();
            for (BlockPos c : collected.columns()) {
                builder.putGround(c.getX(), c.getZ(), 64);
            }
            RoadCorridorTerrainPrefetch.installCacheEntryForTest(
                "bench-" + name, "bench|minecraft:overworld", "minecraft:overworld",
                collected.columns(), builder, collected.truncated());
            BlockPos firstCol = collected.columns().getFirst();
            RoadCorridorTerrainPrefetch.notifyWorldBlockChanged("minecraft:overworld",
                new BlockPos(firstCol.getX(), 64, firstCol.getZ()));
            long evictedCols = RoadCorridorTerrainPrefetch.metricsSnapshot().lastLocalEvictedColumns();
            int remainingCols = RoadCorridorTerrainPrefetch.cachedKnownColumnCountForTest();

            // 4) Measure surfaceFingerprint
            long t3 = System.nanoTime();
            long fp = RoadWorldTerrainProbe.surfaceFingerprint(net, flat, config);
            long fpNs = System.nanoTime() - t3;

            System.out.printf(
                "[TCA-BENCH] %-18s edges=%-4d cols=%-5d trunc=%-5s collectMs=%6.2f | probeOptMs=%5.2f (alloc=%3d) vs denseMs=%5.2f (alloc=%-6d) | fpMs=%5.2f | localEvict=%-3d/%-5d (keep=%.1f%%) fp=%x%n",
                name,
                net.getEdges().size(),
                collected.columns().size(),
                collected.truncated(),
                collectNs / 1e6,
                optProbeNs / 1e6,
                optStations.size(),
                denseProbeNs / 1e6,
                denseAllocated,
                fpNs / 1e6,
                evictedCols,
                collected.columns().size(),
                collected.columns().isEmpty() ? 0.0 : (remainingCols * 100.0 / collected.columns().size()),
                fp);
            assertTrue(optStations.size() <= RoadWorldTerrainProbe.MAX_PROBE_STATIONS);
        }
        RoadCorridorTerrainPrefetch.clear();
    }

    private static int denseReferenceAllocatedCount(RoadNetwork network, double step) {
        double sampleStep = Math.max(0.5, step);
        List<RoadWorldTerrainProbe.ProbeStation> dense = new ArrayList<>();
        List<RoadEdge> edges = new ArrayList<>(network.getEdges().values());
        edges.sort(Comparator.comparing(e -> e != null && e.getId() != null ? e.getId() : ""));
        for (RoadEdge edge : edges) {
            List<Vec2d> path = RoadPlanGeometry.resolveEdgeCenterline(network, edge);
            if (path.size() < 2) {
                continue;
            }
            for (int i = 1; i < path.size(); i++) {
                Vec2d prev = path.get(i - 1);
                Vec2d curr = path.get(i);
                double len = prev.distance(curr);
                if (len < 1e-9) {
                    continue;
                }
                Vec2d tangent = curr.subtract(prev).normalize();
                Vec2d left = new Vec2d(-tangent.y, tangent.x);
                int segments = Math.max(1, (int) Math.ceil(len / sampleStep));
                if (i == 1) {
                    dense.add(new RoadWorldTerrainProbe.ProbeStation(prev, left));
                }
                for (int s = 1; s <= segments; s++) {
                    dense.add(new RoadWorldTerrainProbe.ProbeStation(prev.lerp(curr, (double) s / segments), left));
                }
            }
        }
        return dense.size();
    }

    private static RoadNetwork singleRoad(double len, int width) {
        RoadNetwork net = new RoadNetwork();
        Road r = net.createRoad("r");
        r.setWidth(width);
        RoadNode a = net.createNode(new Vec2d(0, 0));
        RoadNode b = net.createNode(new Vec2d(len, 0));
        net.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), r.getId());
        return net;
    }

    private static RoadNetwork complexJunction() {
        RoadNetwork net = new RoadNetwork();
        Road r1 = net.createRoad("ew");
        Road r2 = net.createRoad("ns");
        Road r3 = net.createRoad("diag");
        r1.setWidth(9);
        r2.setWidth(9);
        r3.setWidth(7);
        RoadNode c = net.createNode(new Vec2d(0, 0));
        RoadNode w = net.createNode(new Vec2d(-40, 0));
        RoadNode e = net.createNode(new Vec2d(40, 0));
        RoadNode n = net.createNode(new Vec2d(0, -40));
        RoadNode s = net.createNode(new Vec2d(0, 40));
        RoadNode ne = net.createNode(new Vec2d(30, -30));
        net.createEdge(w.getId(), c.getId(), List.of(w.getPosition(), c.getPosition()), r1.getId());
        net.createEdge(c.getId(), e.getId(), List.of(c.getPosition(), e.getPosition()), r1.getId());
        net.createEdge(n.getId(), c.getId(), List.of(n.getPosition(), c.getPosition()), r2.getId());
        net.createEdge(c.getId(), s.getId(), List.of(c.getPosition(), s.getPosition()), r2.getId());
        net.createEdge(c.getId(), ne.getId(), List.of(c.getPosition(), ne.getPosition()), r3.getId());
        return net;
    }

    private static RoadNetwork gridNetwork(int rows, int cols, double spacing) {
        RoadNetwork net = new RoadNetwork();
        RoadNode[][] nodes = new RoadNode[rows][cols];
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                nodes[r][c] = net.createNode(new Vec2d(c * spacing, r * spacing));
            }
        }
        for (int r = 0; r < rows; r++) {
            Road road = net.createRoad("h-" + r);
            for (int c = 0; c < cols - 1; c++) {
                net.createEdge(nodes[r][c].getId(), nodes[r][c + 1].getId(),
                    List.of(nodes[r][c].getPosition(), nodes[r][c + 1].getPosition()), road.getId());
            }
        }
        for (int c = 0; c < cols; c++) {
            Road road = net.createRoad("v-" + c);
            for (int r = 0; r < rows - 1; r++) {
                net.createEdge(nodes[r][c].getId(), nodes[r + 1][c].getId(),
                    List.of(nodes[r][c].getPosition(), nodes[r + 1][c].getPosition()), road.getId());
            }
        }
        return net;
    }

    private static RoadNetwork chainNetwork(int edgeCount, double spacing) {
        RoadNetwork net = new RoadNetwork();
        Road road = net.createRoad("chain");
        RoadNode prev = net.createNode(new Vec2d(0, 0));
        for (int i = 1; i <= edgeCount; i++) {
            RoadNode curr = net.createNode(new Vec2d(i * spacing, 0));
            net.createEdge(prev.getId(), curr.getId(), List.of(prev.getPosition(), curr.getPosition()), road.getId());
            prev = curr;
        }
        return net;
    }
}
