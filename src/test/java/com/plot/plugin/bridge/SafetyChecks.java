package com.plot.plugin.bridge;

import com.plot.core.context.ApplicationContext;
import com.plot.core.command.CommandService;
import com.plot.infrastructure.event.block.BlockPlacementScheduler;
import net.minecraft.util.math.BlockPos;
import java.util.*;
import static com.plot.plugin.bridge.SlabChecks.*;

final class SafetyChecks implements BridgeBuild.Access {
    private static final String AIR = "minecraft:air";
    private final CommandService history = ApplicationContext.getInstance().getCommandService();
    private final BlockPlacementScheduler queue = new BlockPlacementScheduler();
    private final BridgePlacementPlan plan = plan(design(0, 0, 45, 0, 1, 1));
    private final BlockPos first = BridgeBuild.writes(plan).getFirst().pos();
    private final Map<BlockPos, String> world = new HashMap<>();
    private final BridgeBuild build = new BridgeBuild(queue, this, plan.key(), "safety");
    private boolean connected = true, project = true, fail, delay;
    private int sends;

    SafetyChecks() {
        history.clear();
        queue.setBlockWriterForTest((pos, value) -> {
            if (fail && pos.equals(first)) return false;
            if (!delay || !pos.equals(first)) world.put(pos, value);
            sends++;
            return true;
        });
    }

    public boolean valid(BridgePlacementPlan.Key key, boolean building) {
        return connected && project && key.equals(plan.key());
    }
    public String before(BlockPos pos) { return world.getOrDefault(pos, AIR); }
    public boolean observed(BlockPos pos, String state) { return connected && state.equals(before(pos)); }
    private void start() { build.startOwned(plan, JOB, history); }
    private void drain() {
        for (int i = 0; i < 120 && queue.isBusy(); i++) queue.tickForTest();
        check(!queue.isBusy() && !history.replayPending());
    }

    void unchanged() {
        world.put(first, SURFACE);
        start();
        drain();
        check(build.result().unchanged() == 1 && build.result().failed() == 0 && sends == 44);
        check(history.undo());
        drain();
        check(before(first).equals(SURFACE) && sends == 88);
    }
    void noHistory() {
        BridgeBuild.writes(plan).forEach(w -> world.put(w.pos(), w.blockId()));
        start();
        drain();
        check(history.size() == 0 && sends == 0 && build.result().isFullSuccess()
            && build.result().unchanged() == 45 && !build.result().isTotalFailure());
    }
    void cancelAll() {
        delay = true;
        start();
        queue.tickForTest();
        check(queue.cancelAll() && queue.isBusy() && history.size() == 0);
        queue.tickForTest();
        check(build.running() && build.progress().awaiting() == 1);
        world.put(first, SURFACE);
        delay = false;
        drain();
        check(sends == 40 && build.result().success() == 40 && build.result().unexecuted() == 5);
        check(history.undo());
        drain();
        check(world.values().stream().allMatch(AIR::equals));
        // Legacy jobs still complete cancellation synchronously.
        var legacy = new java.util.concurrent.atomic.AtomicReference<com.plot.api.world.IBlockPlacementService.ExecutionResult>();
        queue.enqueue(BridgeBuild.writes(plan), legacy::set);
        queue.tickForTest();
        check(queue.cancelAll() && !queue.isBusy() && legacy.get().cancelled()
            && legacy.get().success() == 40 && legacy.get().unconfirmedIndices().isEmpty());
    }
    void timeout() {
        delay = true;
        start();
        drain();
        var r = build.result();
        check(r.sent() == 40 && r.failed() == 0 && r.success() == 39 && r.unexecuted() == 5);
        check(r.unconfirmedIndices().equals(List.of(0)) && r.capturedBaselinesAtWriteTime().getFirst().equals(AIR));
        world.put(first, SURFACE);
        delay = false;
        check(history.undo());
        drain();
        check(before(first).equals(SURFACE) && sends == 79);
    }
    void cursor() {
        start();
        drain();
        check(history.undo() && history.replayPending() && history.getCurrentIndex() == 0);
        check(history.pendingCommand() == build && !history.undo() && !history.redo());
        queue.tickForTest();
        check(history.getCurrentIndex() == 0);
        drain();
        check(history.getCurrentIndex() == -1 && history.redo() && history.getCurrentIndex() == -1);
        drain();
        check(history.getCurrentIndex() == 0 && world.values().stream().allMatch(SURFACE::equals));
        check(history.undo());
        queue.tickForTest();
        history.clear();
        drain();
        check(history.getCurrentIndex() == -1 && history.size() == 0 && build.result().cancelled());
    }
    void undoRetry() {
        start();
        drain();
        fail = true;
        check(history.undo());
        drain();
        check(history.getCurrentIndex() == 0 && before(first).equals(SURFACE) && sends == 89);
        fail = false;
        check(history.undo());
        drain();
        check(history.getCurrentIndex() == -1 && sends == 90 && world.values().stream().allMatch(AIR::equals));
        check(history.redo());
        drain();
        delay = true;
        check(history.undo());
        drain();
        check(history.getCurrentIndex() == 0 && build.result().unconfirmedIndices().size() == 1);
        int issued = sends;
        check(!history.undo() && sends == issued && !history.replayPending());
        world.put(first, AIR);
        check(history.undo());
        drain();
        check(history.getCurrentIndex() == -1 && sends == issued + 5);
    }
    void redoRetry() {
        start();
        drain();
        check(history.undo());
        drain();
        fail = true;
        check(history.redo());
        drain();
        check(history.getCurrentIndex() == -1 && before(first).equals(AIR) && sends == 134);
        fail = false;
        check(history.redo());
        drain();
        check(history.getCurrentIndex() == 0 && sends == 135 && world.values().stream().allMatch(SURFACE::equals));
    }
    void switchProject() {
        start();
        queue.tickForTest();
        project = false;
        history.clear();
        drain();
        check(history.size() == 0 && build.orphaned() && sends == 40 && build.result().cancelled());
    }
    void transaction() {
        start();
        history.beginTransaction();
        drain();
        check(history.isInTransaction() && history.size() == 1);
        history.rollbackTransaction();
        check(history.peekUndoCommand() == build && !queue.isBusy());
        int[] value = {0};
        var sync = new com.plot.core.command.Command() {
            public void execute() { value[0]++; }
            public void undo() { value[0]--; }
            public void redo() { execute(); }
            public String getDescription() { return "sync"; }
            public String getDetailedDescription() { return getDescription(); }
        };
        history.beginTransaction();
        check(history.execute(sync));
        history.commitTransaction();
        check(history.undo() && value[0] == 0 && history.peekUndoCommand() == build);
        check(history.redo() && value[0] == 1 && history.getCurrentIndex() == 1);
    }
    void hide() {
        var runtime = new BridgeRuntime(ApplicationContext.getInstance().createPluginContext(), null);
        runtime.start(build, plan, JOB);
        queue.tickForTest();
        runtime.invalidate();
        drain();
        check(sends == 45 && build.result().isFullSuccess() && history.peekUndoCommand() == build);
        check(history.undo());
        queue.tickForTest();
        runtime.dispose();
        drain();
        check(sends == 85 && build.result().cancelled() && history.getCurrentIndex() == 0);
    }
    void disconnect() {
        start();
        queue.tickForTest();
        connected = false;
        drain();
        check(history.size() == 0 && sends == 40 && build.result().unconfirmedIndices().size() == 40
            && build.result().failed() == 0 && build.result().unexecuted() == 5);
    }
    public static void main(String[] args) {
        new SafetyChecks().unchanged();
        new SafetyChecks().noHistory();
        new SafetyChecks().cancelAll();
        new SafetyChecks().timeout();
        new SafetyChecks().cursor();
        new SafetyChecks().undoRetry();
        new SafetyChecks().redoRetry();
        new SafetyChecks().switchProject();
        new SafetyChecks().transaction();
        new SafetyChecks().hide();
        new SafetyChecks().disconnect();
        System.out.println("B121-B131 passed");
    }
}
