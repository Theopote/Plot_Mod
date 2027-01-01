package com.plot.plugin.bridge;

import com.plot.infrastructure.event.block.GhostBlockManager;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.*;
import java.lang.management.ManagementFactory;
import java.util.*;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static com.plot.plugin.bridge.BeamSectionTest.design;
import static com.plot.plugin.bridge.BridgeProject.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("benchmark")
final class BridgePerformanceTest {
    private static final class CountingLand extends ApproachChecks.LandSite {
        int probes;
        @Override public Sample probe(Cell cell, int y) {
            probes++;
            return super.probe(cell, y);
        }
    }

    private static final class Samples {
        final List<Long> values = new ArrayList<>();
        long percentile(double fraction) {
            if (values.isEmpty()) return -1;
            values.sort(Long::compare);
            return values.get((int) Math.ceil(values.size() * fraction) - 1);
        }
        String micros() { return percentile(.5) / 1000 + "/" + percentile(.95) / 1000; }
    }

    @Test void boundedPlanningAndPublication() {
        System.out.printf("Host %s %s JDK=%s CPU=%s threads=%d worker=%s%n", System.getProperty("os.name"),
            System.getProperty("os.arch"), Runtime.version(), System.getenv("PROCESSOR_IDENTIFIER"),
            Runtime.getRuntime().availableProcessors(), Thread.currentThread().getName());
        var slab = PRESETS.get(SLAB);
        var medium = new Section(Structure.BEAM_SLAB, 1, 21, 2, slab.materials());
        var small = design(slab, -18, 0, 18, 0);
        var curve = new Alignment(Space.WORLD_XZ, -250, 0, 0, 250,
            new BridgePath.Shape(List.of(new BridgePath.Point(0, 0)), 60));
        var thick = new Section(Structure.BEAM_SLAB, 1, 21, 5, slab.materials());
        measure("slab36", List.of(small), 40, false);
        measure("wide195", List.of(design(medium, -97, 0, 98, 0)), 20, false);
        measure("wide196", List.of(design(medium, -98, 0, 98, 0)), 20, false);
        measure("columns780", List.of(design(medium, -390, 0, 390, 0)), 5, false);
        measure("columns782", List.of(design(medium, -391, 0, 391, 0)), 5, true);
        measure("writes780x5", List.of(design(thick, -390, 0, 390, 0)), 5, true);
        measure("bend500", List.of(small.edit("bend", curve, 64, medium)), 10, false);
        measure("truss500", List.of(design(PRESETS.get(WARREN), -250, 0, 250, 0)), 30, true);
        var styles = new ArrayList<Design>();
        for (var id : new TreeSet<>(PRESETS.keySet())) {
            var s = PRESETS.get(id);
            int half = s.stay() == null ? 18 : 36;
            styles.add(design(s, -half, 0, half, 0));
        }
        measure("styles30", styles, 30, false);
        var history = new Samples();
        for (int i = 0; i < 20; i++) {
            long start = System.nanoTime();
            RailingTest.verifyHistory(small, "benchmark");
            history.values.add(System.nanoTime() - start);
        }
        System.out.println("History20 simulated build/undo/redo us=" + history.micros());
    }

    private static void measure(String name, List<Design> designs, int rounds, boolean reject) {
        var ghosts = GhostBlockManager.createIsolatedForTest();
        var road = com.plot.api.world.GhostBlockOwners.ROAD;
        var bridge = com.plot.api.world.GhostBlockOwners.BRIDGE;
        ghosts.addGhostBlock(road, net.minecraft.util.math.BlockPos.ORIGIN, "minecraft:stone");
        var preview = new BridgePreview(ghosts);
        var bean = ManagementFactory.getPlatformMXBean(com.sun.management.ThreadMXBean.class);
        var wall = new Samples();
        var cpu = new Samples();
        var allocation = new Samples();
        var cancel = new Samples();
        long heap = 0;
        int maxReads = 0, maxWrites = 0, candidates = 0;
        var reasons = new TreeSet<String>();
        for (int i = -5; i < rounds; i++) {
            var d = designs.get(Math.floorMod(i, designs.size()));
            var site = new CountingLand();
            var token = preview.begin();
            long bytes = bean.getCurrentThreadAllocatedBytes(), ticks = bean.getCurrentThreadCpuTime();
            long start = System.nanoTime();
            try {
                var layout = BridgePlanner.prepare(d);
                candidates = Math.max(candidates, layout.size());
                var plan = layout.finish(SlabChecks.key(d), token, site);
                assertFalse(reject, name);
                preview.publish(plan, plan.key());
                assertSame(plan, preview.require(plan.key()));
                assertEquals(plan.writes().size(), ghosts.getVisibleGhostBlockCount(bridge));
                maxWrites = Math.max(maxWrites, plan.writes().size());
            } catch (IllegalArgumentException invalid) {
                if (!reject) throw invalid;
                reasons.add(invalid.getMessage());
                assertTrue(Set.of("budget", "truss_size").contains(invalid.getMessage()), invalid.getMessage());
                assertNull(preview.current());
                assertEquals(0, site.probes);
            } finally {
                long end = System.nanoTime();
                long used = bean.getCurrentThreadCpuTime() - ticks;
                long allocated = bean.getCurrentThreadAllocatedBytes() - bytes;
                long beforeClear = System.nanoTime();
                preview.clear();
                long cleared = System.nanoTime() - beforeClear;
                assertNull(preview.current());
                assertNull(preview.token());
                assertEquals(0, ghosts.getVisibleGhostBlockCount(bridge));
                assertEquals(1, ghosts.getVisibleGhostBlockCount(road));
                assertTrue(ghosts.areIndicesConsistent());
                assertTrue(BridgeCutOutlineStore.current().isEmpty());
                if (i >= 0) {
                    wall.values.add(end - start);
                    cpu.values.add(used);
                    allocation.values.add(allocated);
                    cancel.values.add(cleared);
                    maxReads = Math.max(maxReads, site.probes);
                    heap = Math.max(heap, ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
                }
            }
        }
        System.out.printf("%s rounds=%d wall_us=%s cpu_us=%s clear_us=%s alloc_p95_B=%d sampled_heap_B=%d reads=%d layout=%d writes=%d refused=%s%n",
            name, rounds, wall.micros(), cpu.micros(), cancel.micros(), allocation.percentile(.95),
            heap, maxReads, candidates, maxWrites, reasons);
    }
}
