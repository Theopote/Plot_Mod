package com.plot.plugin.bridge;

import com.plot.api.world.IBlockPlacementService;
import com.plot.api.world.IBlockPlacementService.*;
import com.plot.core.command.Command;
import com.plot.core.command.CommandService;
import com.plot.plugin.bridge.BridgePlacementPlan.Key;
import net.minecraft.util.math.BlockPos;
import java.util.*;
import java.util.function.Consumer;

/** One confirmed snapshot. Undo and redo operate exclusively on observed, successful positions. */
final class BridgeBuild implements CommandService.AsyncReplay {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(BridgeBuild.class);
    private final Set<BlockPos> uncertainReplay = new HashSet<>();
    private String operation = "construction";
    private BridgeRecovery journal;
    private String planHash;
    private boolean journalFailed;
    boolean journalFailed() { return journalFailed; }
    BridgeBuild withJournal(BridgeRecovery journal) {
        this.journal = journal;
        return this;
    }
    private boolean orphaned;
    private CommandService owner;
    private long generation;

    String operation() { return operation; }
    boolean ownedHere() { return current() && access.owns(key); }
    boolean orphaned() { return orphaned; }
    void detach() { cancel(); }

    private boolean current() {
        return owner == null || generation == owner.generation();
    }

    void startOwned(BridgePlacementPlan plan, UUID token, CommandService history) {
        if (total != 0) throw new IllegalStateException("expired");
        history.reservePlacement(this);
        owner = history;
        generation = history.generation();
        try {
            start(plan, token, ignored -> {
                orphaned = !ownedHere() || !history.recordIndependent(this, generation);
                if (orphaned) {
                    for (int i = 0; i < applied.size(); i++)
                        audit("DETACHED", applied.get(i), originals.get(i).blockId());
                }
            });
        } catch (RuntimeException error) {
            history.releasePlacement(this);
            throw error;
        }
    }

    private void audit(String status, BlockWrite write, String before) {
        LOG.warn("Bridge recovery {} {} {} position={} before={} target={}",
            status, operation, key, write.pos(), before, write.blockId());
    }

    interface Access {
        boolean valid(Key key, boolean building);
        default boolean owns(Key key) { return valid(key, false); }
        String before(BlockPos pos);
        default boolean safeToPlace(BlockPos pos) { return true; }
        default boolean safeToPlace(BlockPos pos, BridgeSupports.Batch batch) { return safeToPlace(pos); }
        /** Optional redo preflight for remaining lower-structure writes. */
        default void admitRedo(List<BlockWrite> remaining) {}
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
        planHash = plan.writeHash();
        List<BlockWrite> request = writes(plan);
        if (journal != null) journal.check(key, request);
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
        BridgeSupports.Batch batch = new BridgeSupports.Batch();
        try {
            scheduler.enqueueChecked(request, new WriteGuard() {
                public boolean cancelled() { return stop || !current() || !access.valid(key, building); }
                public String baseline(BlockWrite write) {
                    // The scheduler polls cancellation between batches. Do not send the rest
                    // of this batch after a failed support check.
                    if (stop) return null;
                    if ((building || "redo_action".equals(operation))
                            && !access.safeToPlace(write.pos(), batch)) {
                        stop = true;
                        return null;
                    }
                    String value = access.before(write.pos());
                    return building || Objects.equals(value, match.get(write.pos())) ? value : null;
                }
                public boolean observed(BlockWrite write) {
                    return access.observed(write.pos(), write.blockId());
                }
            }, done -> {
                result = done;
                running = false;
                for (int i : done.unconfirmedIndices()) {
                    var write = request.get(i);
                    if (!building) uncertainReplay.add(write.pos());
                    audit("UNCONFIRMED", write, done.capturedBaselinesAtWriteTime().get(i));
                }
                if (!building && (!current() || !access.owns(key))) {
                    for (int i : done.successfulWriteIndices())
                        audit("DETACHED", request.get(i), done.capturedBaselinesAtWriteTime().get(i));
                }
                boolean detached = !ownedHere();
                if (journal != null) {
                    try {
                        journal.save(key, planHash, operation, request, done, detached);
                    } catch (java.io.IOException | RuntimeException error) {
                        journalFailed = true;
                        LOG.error("Cannot persist bridge recovery for {}", key, error);
                    }
                }
                try {
                    complete.accept(done);
                } finally {
                    if (building && owner != null) owner.releasePlacement(this);
                }
            });
        } catch (RuntimeException error) {
            running = false;
            throw error;
        }
    }

    @Override public void replay(boolean undo, Consumer<Boolean> settled) {
        List<BlockWrite> target = undo ? originals : applied;
        // Keep the original journal across partial replays. Only retry outstanding positions.
        List<BlockWrite> source = undo ? applied : originals;
        List<BlockWrite> remaining = new ArrayList<>(), expected = new ArrayList<>();
        if (running || !current() || !access.valid(key, false)) throw new IllegalStateException("expired");
        for (int i = 0; i < target.size(); i++) {
            BlockWrite write = target.get(i);
            if (write.blockId().equals(access.before(write.pos()))) {
                // Keep late positions protected until the whole replay is settled.
                continue;
            }
            // Retry may observe a late result but must never resend a timed-out command.
            if (uncertainReplay.contains(write.pos())) throw new IllegalStateException("unconfirmed");
            remaining.add(write);
            expected.add(source.get(i));
        }
        operation = undo ? "undo_action" : "redo_action";
        if (remaining.isEmpty()) {
            result = new ExecutionResult(0, 0, target.size(), false, List.of(), List.of(), target.size(), List.of());
            uncertainReplay.clear();
            settled.accept(true);
        } else {
            if (!undo) access.admitRedo(remaining);
            submit(remaining, expected, done -> {
                boolean success = done.isFullSuccess() && ownedHere();
                if (success) uncertainReplay.clear();
                settled.accept(success);
            });
        }
    }

    boolean running() { return running; }
    void cancel() { stop = true; }
    ExecutionResult result() { return result; }
    ProgressSnapshot progress() { return running ? scheduler.getProgressSnapshot() : null; }

    @Override public void execute() { redo(); }
    @Override public void undo() { replay(true, ignored -> {}); }
    @Override public void redo() { replay(false, ignored -> {}); }
    @Override public String getDescription() { return title; }
    @Override public String getDetailedDescription() { return title + " (" + applied.size() + ")"; }
    @Override public Date getTimestamp() { return new Date(timestamp.getTime()); }
}
