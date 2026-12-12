package com.plot.plugin.bridge;

import com.plot.api.world.IBlockPlacementService;
import com.plot.api.world.IBlockPlacementService.*;
import com.plot.core.command.Command;
import com.plot.plugin.bridge.BridgePlacementPlan.Key;
import net.minecraft.util.math.BlockPos;
import java.util.*;
import java.util.function.Consumer;

/** One confirmed snapshot. Undo and redo operate exclusively on observed, successful positions. */
final class BridgeBuild implements Command {
    interface Access {
        boolean valid(Key key, boolean building);
        String before(BlockPos pos);
        boolean observed(BlockPos pos, String state);
    }

    private final IBlockPlacementService scheduler;
    private final Access access;
    private final Key key;
    private final String title;
    private final Date timestamp = new Date();
    private List<BlockWrite> applied = List.of();
    private List<BlockWrite> originals = List.of();
    private boolean stop;
    private boolean running;
    private int total;
    private ExecutionResult result;

    BridgeBuild(IBlockPlacementService scheduler, Access access, Key key, String title) {
        this.scheduler = scheduler;
        this.access = access;
        this.key = key;
        this.title = title;
    }

    static List<BlockWrite> writes(BridgePlacementPlan plan) {
        return plan.writes().stream().map(w ->
            new BlockWrite(new BlockPos(w.x(), w.y(), w.z()), w.state())).toList();
    }

    void start(BridgePlacementPlan plan, UUID token, Consumer<Command> history) {
        if (!plan.isUsableFor(key, token) || total != 0) throw new IllegalStateException("expired");
        List<BlockWrite> request = writes(plan);
        submit(request, null, done -> {
            List<BlockWrite> after = new ArrayList<>(), before = new ArrayList<>();
            for (int i : done.successfulWriteIndices()) {
                var write = request.get(i);
                after.add(write);
                before.add(new BlockWrite(write.pos(), done.capturedBaselinesAtWriteTime().get(i)));
            }
            applied = List.copyOf(after);
            originals = List.copyOf(before);
            if (!after.isEmpty()) history.accept(this);
        });
    }

    private void submit(List<BlockWrite> request, List<BlockWrite> expected, Consumer<ExecutionResult> complete) {
        boolean building = expected == null;
        if (running || scheduler.isBusy() || !scheduler.supportsCheckedWrites()) throw new IllegalStateException("busy");
        if (!access.valid(key, building) || request.isEmpty()) throw new IllegalStateException("expired");
        Map<BlockPos, String> match = new HashMap<>();
        if (!building) {
            for (BlockWrite w : expected) {
                if (!w.blockId().equals(access.before(w.pos()))) throw new IllegalStateException("changed");
                match.put(w.pos(), w.blockId());
            }
        }
        stop = false;
        running = true;
        total = request.size();
        result = null;
        try {
            scheduler.enqueueChecked(request, new WriteGuard() {
                public boolean cancelled() { return stop || !access.valid(key, building); }
                public String baseline(BlockWrite write) {
                    String value = access.before(write.pos());
                    return building || Objects.equals(value, match.get(write.pos())) ? value : null;
                }
                public boolean observed(BlockWrite write) {
                    return access.observed(write.pos(), write.blockId());
                }
            }, done -> {
                result = done;
                running = false;
                complete.accept(done);
            });
        } catch (RuntimeException error) {
            running = false;
            throw error;
        }
    }

    private void replay(boolean undo) {
        List<BlockWrite> target = undo ? originals : applied;
        // Keep the original journal across partial replays. Only retry outstanding positions.
        List<BlockWrite> source = undo ? applied : originals;
        List<BlockWrite> remaining = new ArrayList<>(), expected = new ArrayList<>();
        if (running || !access.valid(key, false)) throw new IllegalStateException("expired");
        for (int i = 0; i < target.size(); i++) {
            BlockWrite write = target.get(i);
            if (write.blockId().equals(access.before(write.pos()))) continue;
            remaining.add(write);
            expected.add(source.get(i));
        }
        if (!remaining.isEmpty()) submit(remaining, expected, done -> result = done);
    }

    boolean running() { return running; }
    void cancel() { stop = true; }
    ExecutionResult result() { return result; }
    ProgressSnapshot progress() { return running ? scheduler.getProgressSnapshot() : null; }

    @Override public void execute() { redo(); }
    @Override public void undo() { replay(true); }
    @Override public void redo() { replay(false); }
    @Override public String getDescription() { return title; }
    @Override public String getDetailedDescription() { return title + " (" + applied.size() + ")"; }
    @Override public Date getTimestamp() { return new Date(timestamp.getTime()); }
}
