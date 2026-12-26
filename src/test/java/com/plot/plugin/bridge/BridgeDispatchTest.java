package com.plot.plugin.bridge;

import com.plot.infrastructure.event.block.BlockPlacementScheduler;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeDispatchTest {
    private final BlockPlacementScheduler queue = new BlockPlacementScheduler();
    private final Map<BlockPos, String> world = new HashMap<>();
    private final List<com.plot.core.command.Command> history = new ArrayList<>();
    private final BridgePlacementPlan plan = BeamSectionTest.plan(BeamSectionTest.design(
        BridgeProject.PRESETS.get(BridgeProject.SLAB), 0, 0, 24, 0));
    private boolean valid = true;
    private Runnable onRead;
    private final BridgeBuild job = new BridgeBuild(queue, new BridgeBuild.Access() {
        public boolean valid(BridgePlacementPlan.Key key, boolean building) { return valid; }
        public String before(BlockPos pos) {
            if (onRead != null) {
                var action = onRead;
                onRead = null;
                action.run();
            }
            return world.getOrDefault(pos, "minecraft:air");
        }
        public boolean observed(BlockPos pos, String state) { return state.equals(world.get(pos)); }
    }, plan.key(), "dispatch");

    BridgeDispatchTest() {
        queue.setBlockWriterForTest((pos, state) -> { world.put(pos.toImmutable(), state); return true; });
    }

    private void drain() {
        for (int i = 0; i < 2000 && (queue.isBusy() || job.running()); i++) queue.tickForTest();
        assertFalse(job.running() || queue.isBusy());
    }

    @Test void cancellationInsideBaselinePreventsEvenTheFirstSend() {
        job.start(plan, plan.job(), history::add);
        onRead = job::cancel;
        drain();
        assertTrue(world.isEmpty());
        assertTrue(history.isEmpty());
        assertTrue(job.result().cancelled());
    }

    @Test void replayLosingWorldDuringDispatchDoesNotAdvanceAndCanRetry() {
        job.start(plan, plan.job(), history::add);
        drain();
        var built = Map.copyOf(world);
        assertFalse(built.isEmpty());
        var settled = new ArrayList<Boolean>();
        job.replay(true, settled::add);
        onRead = () -> valid = false;
        drain();
        assertEquals(List.of(false), settled);
        assertEquals(built, world);
        valid = true;
        job.replay(true, settled::add);
        drain();
        assertTrue(world.values().stream().allMatch("minecraft:air"::equals));
        job.replay(false, settled::add);
        drain();
        assertEquals(List.of(false, true, true), settled);
        assertEquals(built, world);
        assertEquals(1, history.size());
    }
}
