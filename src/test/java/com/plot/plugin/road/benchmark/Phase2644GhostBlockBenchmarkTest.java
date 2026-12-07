package com.plot.plugin.road.benchmark;

import com.plot.api.world.GhostBlockOwners;
import com.plot.infrastructure.event.block.GhostBlockManager;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.4.4 (G44-07): {@link GhostBlockManager} 数据管理与跨 Owner 查询性能基准。
 * <p>
 * 覆盖规模：1,000 / 10,000 / 50,000 / 100,000 / 250,000 / 500,000 个 Ghost 方块，
 * 统计 add / replace / clearOwner / clearAll / ownerQuery(miss & hit) / JVM Heap / GC，
 * 以及多 Owner 压力场景下小型 Owner（100 格 LINE_TO_BLOCK）查询不随大型 ROAD Owner 线性增长。
 * <p>
 * 运行：{@code ./gradlew benchmarkTest --tests com.plot.plugin.road.benchmark.Phase2644GhostBlockBenchmarkTest --no-daemon}
 */
@Tag("benchmark")
class Phase2644GhostBlockBenchmarkTest {

    private static final int[] SCALES = {1_000, 10_000, 50_000, 100_000, 250_000, 500_000};

    @Test
    void benchmarkGhostBlockManagerScalesAndMultiOwnerQueryIsolation() {
        Runtime rt = Runtime.getRuntime();
        System.out.println("=== Phase 2.6.4.4 (G44-07) GhostBlockManager Benchmark ===");
        System.out.printf(Locale.ROOT, "Env: Java %s | CPUs=%d | MaxHeap=%d MiB%n",
            System.getProperty("java.version"), rt.availableProcessors(), rt.maxMemory() / (1024 * 1024));

        // 1 轮预热
        runSingleScale(10_000, false);

        System.out.println("| Scale | Add (ms) | Replace (ms) | OwnerQuery Miss (ms) | OwnerQuery Hit (us) | ClearOwner (ms) | ClearAll (ms) | HeapUsed (MiB) | GC (cnt/ms) |");
        System.out.println("|---:|---:|---:|---:|---:|---:|---:|---:|---:|");

        for (int scale : SCALES) {
            runSingleScale(scale, true);
        }

        // 多 Owner 压力测试：LINE_TO_BLOCK (100 格) 查询耗时在 ROAD = 1,000 vs 100,000 vs 500,000 下保持常数级
        System.out.println("\n=== Multi-Owner Small Query Isolation (LINE_TO_BLOCK = 100 blocks) ===");
        System.out.println("| Road Scale | LineToBlock Query Miss (us) | LineToBlock Query Hit x1000 (us) |");
        System.out.println("|---:|---:|---:|");
        Map<BlockPos, String> lineBatch = buildBatch(100, 1_000_000);
        for (int roadScale : new int[]{1_000, 100_000, 500_000}) {
            GhostBlockManager mgr = GhostBlockManager.createIsolatedForTest();
            mgr.addGhostBlocks(GhostBlockOwners.ROAD, buildBatch(roadScale, 0));
            mgr.addGhostBlocks(GhostBlockOwners.LINE_TO_BLOCK, lineBatch);

            long t0 = System.nanoTime();
            List<GhostBlockManager.GhostBlock> first = mgr.getVisibleGhostBlocks(GhostBlockOwners.LINE_TO_BLOCK);
            long missUs = (System.nanoTime() - t0) / 1_000L;
            assertEquals(100, first.size());

            long hitT0 = System.nanoTime();
            for (int i = 0; i < 1000; i++) {
                List<GhostBlockManager.GhostBlock> hit = mgr.getVisibleGhostBlocks(GhostBlockOwners.LINE_TO_BLOCK);
                assertEquals(100, hit.size());
            }
            long hit1000Us = (System.nanoTime() - hitT0) / 1_000L;

            System.out.printf(Locale.ROOT, "| %,d | %d | %d |%n", roadScale, missUs, hit1000Us);
            // 即使 ROAD 达 500,000 格，LINE_TO_BLOCK 100 格首次查询仍应远低于 5ms（旧 O(N) 全局扫描需数十 ms）
            assertTrue(missUs < 10_000L, "Small owner query must not scale linearly with 500k ROAD blocks: " + missUs + " us");
            mgr.clearAllGhostBlocks();
        }
    }

    private static void runSingleScale(int scale, boolean print) {
        Map<BlockPos, String> batchA = buildBatch(scale, 0);
        Map<BlockPos, String> batchB = buildBatch(scale, 10_000_000);
        GhostBlockManager mgr = GhostBlockManager.createIsolatedForTest();

        long[] gcBefore = snapshotGc();

        long t0 = System.nanoTime();
        mgr.addGhostBlocks(GhostBlockOwners.ROAD, batchA);
        double addMs = (System.nanoTime() - t0) / 1_000_000.0;
        assertEquals(scale, mgr.getVisibleGhostBlockCount(GhostBlockOwners.ROAD));

        long t1 = System.nanoTime();
        mgr.replaceGhostBlocks(GhostBlockOwners.ROAD, batchB);
        double replaceMs = (System.nanoTime() - t1) / 1_000_000.0;

        long t2 = System.nanoTime();
        List<GhostBlockManager.GhostBlock> vis = mgr.getVisibleGhostBlocks(GhostBlockOwners.ROAD);
        double queryMissMs = (System.nanoTime() - t2) / 1_000_000.0;
        assertEquals(scale, vis.size());

        long t3 = System.nanoTime();
        List<GhostBlockManager.GhostBlock> visHit = mgr.getVisibleGhostBlocks(GhostBlockOwners.ROAD);
        double queryHitUs = (System.nanoTime() - t3) / 1_000.0;
        assertSame(vis, visHit);

        Runtime rt = Runtime.getRuntime();
        long heapUsedMiB = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);

        long t4 = System.nanoTime();
        mgr.clearGhostBlocks(GhostBlockOwners.ROAD);
        double clearOwnerMs = (System.nanoTime() - t4) / 1_000_000.0;
        assertEquals(0, mgr.getVisibleGhostBlockCount(GhostBlockOwners.ROAD));

        mgr.addGhostBlocks(GhostBlockOwners.ROAD, batchA);
        long t5 = System.nanoTime();
        mgr.clearAllGhostBlocks();
        double clearAllMs = (System.nanoTime() - t5) / 1_000_000.0;
        assertEquals(0, mgr.getVisibleGhostBlockCount());
        assertTrue(mgr.areIndicesConsistent());

        long[] gcAfter = snapshotGc();
        long gcCnt = gcAfter[0] - gcBefore[0];
        long gcMs = gcAfter[1] - gcBefore[1];

        if (print) {
            System.out.printf(Locale.ROOT,
                "| %,d | %.2f | %.2f | %.2f | %.1f | %.2f | %.2f | %d | %d / %d |%n",
                scale, addMs, replaceMs, queryMissMs, queryHitUs, clearOwnerMs, clearAllMs,
                heapUsedMiB, gcCnt, gcMs);
        }
    }

    private static Map<BlockPos, String> buildBatch(int count, int xOffset) {
        Map<BlockPos, String> map = new LinkedHashMap<>(count * 4 / 3 + 1);
        for (int i = 0; i < count; i++) {
            map.put(new BlockPos(xOffset + (i & 1023), 64 + ((i >>> 10) & 31), i >>> 15), "minecraft:stone");
        }
        return map;
    }

    private static long[] snapshotGc() {
        long count = 0;
        long timeMs = 0;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            long c = gc.getCollectionCount();
            long t = gc.getCollectionTime();
            if (c > 0) count += c;
            if (t > 0) timeMs += t;
        }
        return new long[]{count, timeMs};
    }
}
