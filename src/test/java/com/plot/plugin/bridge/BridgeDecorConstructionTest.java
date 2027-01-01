package com.plot.plugin.bridge;

import com.plot.core.command.Command;
import com.plot.infrastructure.event.block.BlockPlacementScheduler;
import com.plot.plugin.bridge.BridgeProject.*;
import static com.plot.plugin.bridge.BridgeProject.*;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

final class BridgeDecorConstructionTest {
    @Test
    void portalLightsBuildUndoAndRedo() {
        var slab = PRESETS.get(SLAB);
        var decor = new BridgeDecor(false, false, true, "minecraft:lantern");
        var section = new Section(slab.structure(), slab.spanCount(), slab.width(), slab.thickness(),
            slab.materials(), null, null, null, null, null, null, null, null, null, null, null, null, decor);
        var d = BeamSectionTest.design(section, 0, 0, 32, 0);
        var plan = BridgePlanner.plan(d, SlabChecks.key(d), SlabChecks.JOB, new ApproachChecks.LandSite());
        assertTrue(plan.count(Role.LIGHT) > 0, "expected portal lights");
        assertTrue(plan.count(Role.COVER_POST) > 0, "expected lamp posts");

        var queue = new BlockPlacementScheduler();
        Map<BlockPos, String> world = new HashMap<>();
        queue.setBlockWriterForTest((pos, state) -> {
            world.put(pos.toImmutable(), state);
            return true;
        });
        List<Command> history = new ArrayList<>();
        var job = new BridgeBuild(queue, new BridgeBuild.Access() {
            @Override public boolean valid(BridgePlacementPlan.Key key, boolean building) { return true; }
            @Override public String before(BlockPos pos) { return world.getOrDefault(pos, "minecraft:air"); }
            @Override public boolean observed(BlockPos pos, String state) { return state.equals(world.get(pos)); }
        }, plan.key(), "decor");

        job.start(plan, plan.job(), history::add);
        drain(queue, job);
        assertFalse(job.result().cancelled());
        assertEquals(plan.writes().size(), world.size());
        for (var w : plan.writes()) {
            assertEquals(w.state(), world.get(new BlockPos(w.x(), w.y(), w.z())));
        }
        var built = Map.copyOf(world);

        var settled = new ArrayList<Boolean>();
        job.replay(true, settled::add);
        drain(queue, job);
        assertEquals(List.of(true), settled);
        assertTrue(world.values().stream().allMatch("minecraft:air"::equals));

        job.replay(false, settled::add);
        drain(queue, job);
        assertEquals(List.of(true, true), settled);
        assertEquals(built, world);
    }

    private static void drain(BlockPlacementScheduler queue, BridgeBuild job) {
        for (int i = 0; i < 5000 && (queue.isBusy() || job.running()); i++) queue.tickForTest();
        assertFalse(job.running() || queue.isBusy());
    }
}