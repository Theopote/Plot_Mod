package com.plot.plugin.road.benchmark;

import com.plot.core.material.MaterialMix;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.pipeline.RoadIncrementalGenerationCache;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.test.world.IdentityCoordinateService;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.6.3.4 (MCA05): 内存峰值、50/100 轮连续编辑压力与清理释放基准。
 * <p>
 * 覆盖 G02、G03、M03（长隧道）与 F02（铁路混合），记录实际堆占用、GC 次数/耗时、
 * 缓存重量/峰值重量、淘汰数、旧世代清理数、命中率及清空后堆释放。
 */
@Tag("benchmark")
class Phase2634MemoryAndCapacityBenchmarkTest {

    private static final String[] MATERIALS = {
        "minecraft:stone",
        "minecraft:deepslate_bricks",
        "minecraft:smooth_stone",
        "minecraft:cobblestone",
        "minecraft:polished_andesite"
    };

    @Test
    void mca05Continuous50And100RoundEditMemoryAndEvictionStress() {
        System.out.println("=== Phase 2.6.3.4 (MCA05) Continuous Edit Memory & Capacity Stress ===");
        System.out.println("Scenario | Rounds | AvgEditMs | HitRate% | FinalWeight / PeakWeight | Evictions | OversizeRej | StalePurged | HeapBeforeMB -> PeakMB -> AfterClearMB | GC(cnt/ms)");

        runContinuousEditStress("G02", 50);
        runContinuousEditStress("G02", 100);
        runContinuousEditStress("G03", 50);
        runContinuousEditStress("M03_TUNNEL", 50);
        runContinuousEditStress("F02_RAIL", 50);
    }

    private static void runContinuousEditStress(String label, int rounds) {
        String catalogId = label.contains("_") ? label.substring(0, label.indexOf('_')) : label;
        RoadBenchmarkScenarioCatalog.ScenarioSpec spec = RoadBenchmarkScenarioCatalog.findById(catalogId);
        RoadNetwork network = spec.networkSupplier().get();
        RoadSystemConfig config = spec.config();
        // Wrap deterministic scenario terrain with explicit identity so M03/F02 also exercise incremental cache in offline stress test
        TerrainSampler baseTerrain = spec.terrain();
        TerrainSampler stableTerrain = baseTerrain.incrementalCacheTerrainIdentity() != null
            ? baseTerrain
            : new TerrainSampler() {
                @Override public int worldBottomY() { return baseTerrain.worldBottomY(); }
                @Override public int worldTopExclusiveY() { return baseTerrain.worldTopExclusiveY(); }
                @Override public int sampleSurfaceY(com.plot.api.geometry.Vec2d p) { return baseTerrain.sampleSurfaceY(p); }
                @Override public java.util.OptionalInt findExposedWaterSurface(com.plot.api.geometry.Vec2d p) { return baseTerrain.findExposedWaterSurface(p); }
                @Override public boolean isSolidBlock(int x, int y, int z) { return baseTerrain.isSolidBlock(x, y, z); }
                @Override public boolean isFluidBlock(int x, int y, int z) { return baseTerrain.isFluidBlock(x, y, z); }
                @Override public boolean isGravityAffectedBlock(int x, int y, int z) { return baseTerrain.isGravityAffectedBlock(x, y, z); }
                @Override public String incrementalCacheTerrainIdentity() { return "offline-bench:" + catalogId; }
            };

        RoadNetworkGenerator gen = new RoadNetworkGenerator(new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()));
        gen.setIncrementalCacheEnabled(true);

        List<Road> roads = new ArrayList<>(network.getRoads().values());
        List<RoadNode> junctions = network.getNodes().values().stream()
            .filter(n -> n.getDegree() >= 3)
            .toList();

        double heapBeforeMb = settledHeapMb();
        long gcCountBefore = totalGcCount();
        long gcTimeBefore = totalGcTimeMs();

        // Initial cold pass
        gen.generatePreview(network, stableTerrain);
        gen.incrementalCache().resetStats();

        double peakHeapMb = heapBeforeMb;
        long editNanos = 0L;
        for (int r = 0; r < rounds; r++) {
            // Every 25 rounds simulate a terrain epoch bump to exercise MCA04 active stale-epoch purge!
            if (r > 0 && r % 25 == 0) {
                RoadCorridorTerrainPrefetch.notifyWorldTerrainChanged();
            } else if (!junctions.isEmpty() && r % 3 == 0) {
                RoadNode j = junctions.get(r % junctions.size());
                j.setCornerRadius((double) (2 + (r % 5)));
            } else {
                Road road = roads.get(r % roads.size());
                road.getCrossSection().getCarriageway().setMaterial(
                    MaterialMix.single(MATERIALS[r % MATERIALS.length]));
            }
            long t0 = System.nanoTime();
            gen.generatePreview(network, stableTerrain);
            editNanos += System.nanoTime() - t0;
            peakHeapMb = Math.max(peakHeapMb, currentHeapMb());
        }

        RoadIncrementalGenerationCache.StatsSnapshot st = gen.incrementalCache().stats();
        long totalLookups = st.edgeHits() + st.edgeMisses() + st.junctionHits() + st.junctionMisses();
        double hitRate = totalLookups > 0
            ? 100.0 * (st.edgeHits() + st.junctionHits()) / totalLookups
            : 0.0;

        // Clear cache and measure heap release
        gen.clearIncrementalCache();
        assertEquals(0L, gen.incrementalCache().stats().currentTotalWeight());
        double heapAfterClearMb = settledHeapMb();
        long gcDeltaCount = totalGcCount() - gcCountBefore;
        long gcDeltaMs = totalGcTimeMs() - gcTimeBefore;

        System.out.printf(Locale.ROOT,
            "%s | %d | %.2f ms | %.1f%% | %d / %d | %d | %d | %d | %.1f -> %.1f -> %.1f MB | %d / %d ms%n",
            label,
            rounds,
            (editNanos / 1_000_000.0) / rounds,
            hitRate,
            st.currentTotalWeight(),
            st.peakTotalWeight(),
            st.evictionCount(),
            st.oversizeRejectionCount(),
            st.staleEpochPurgeCount(),
            heapBeforeMb,
            peakHeapMb,
            heapAfterClearMb,
            gcDeltaCount,
            gcDeltaMs);

        assertTrue(st.currentTotalWeight() <= RoadIncrementalGenerationCache.DEFAULT_MAX_TOTAL_WEIGHT,
            label + " cache weight must never exceed total budget");
        assertTrue(st.staleEpochPurgeCount() > 0,
            label + " 50/100-round stress must exercise active stale-epoch purge");
    }

    private static double currentHeapMb() {
        Runtime rt = Runtime.getRuntime();
        return (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0);
    }

    private static double settledHeapMb() {
        System.gc();
        try {
            Thread.sleep(30L);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        return currentHeapMb();
    }

    private static long totalGcCount() {
        long sum = 0L;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            long c = bean.getCollectionCount();
            if (c > 0) sum += c;
        }
        return sum;
    }

    private static long totalGcTimeMs() {
        long sum = 0L;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            long t = bean.getCollectionTime();
            if (t > 0) sum += t;
        }
        return sum;
    }
}
