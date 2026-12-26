package com.plot.plugin.bridge;

import com.plot.api.world.IBlockPlacementService.BlockWrite;
import com.plot.api.world.IBlockPlacementService.ExecutionResult;
import com.plot.api.world.IBlockPlacementService.WriteGuard;
import com.plot.api.world.RoadSectionView.Cell;
import com.plot.api.world.RoadSectionView.Position;
import com.plot.core.command.BlockRecord;
import com.plot.core.command.commands.GenerateRoadCommand;
import net.minecraft.util.math.BlockPos;
import com.plot.plugin.bridge.BridgeRoadCandidates.Occupancy;
import java.util.*;
import java.util.function.*;

/** Additional constraints on a checked writer. Does not grant construction eligibility. */
final class BridgeRoadBatch {
    private final Map<Position, String> targets = new HashMap<>();
    private final Set<Position> protectedAir;
    private final List<BlockWrite> complete;
    private final BridgePlacementPlan.Key key;
    private final UUID job;
    private List<BlockWrite> unresolved = List.of();
    private boolean detached;
    private final Map<Position, String> originals = new LinkedHashMap<>();
    private final Set<Position> applied = new HashSet<>();
    private boolean uncertain;
    private final BooleanSupplier current;
    private final Function<Position, Occupancy> inspect;

    enum Mode { BUILD, UNDO, REDO }

    BridgeRoadBatch(BridgePlacementPlan plan, Map<Position, Cell> full, BridgeRoadImport.Partition split,
                    BridgeRoadCandidates pair, BridgeRoadCandidates.Recheck check,
                    BooleanSupplier current, Function<Position, Occupancy> inspect) {
        BridgeRoadAudit.verify(plan, full, split, pair, check);
        key = plan.key();
        job = plan.job();
        this.current = Objects.requireNonNull(current);
        this.inspect = Objects.requireNonNull(inspect);
        protectedAir = check.omittedClears();
        pair.road().forEach((p, cell) -> {
            if (!protectedAir.contains(p)) targets.put(p, cell.target());
        });
        pair.bridge().forEach((p, write) -> targets.put(p, write.state()));
        var road = new ArrayList<BlockRecord>();
        full.forEach((p, cell) -> {
            if (pair.road().containsKey(p) && !protectedAir.contains(p))
                road.add(new BlockRecord(new BlockPos(p.x(), p.y(), p.z()), null, cell.target()));
        });
        var ordered = new ArrayList<BlockWrite>();
        for (var record : GenerateRoadCommand.orderForWorldConstruction(road))
            ordered.add(new BlockWrite(record.pos, record.newBlockId));
        var bridge = BridgeBuild.writes(plan);
        for (var wave : BridgeBuild.executionWaves(plan))
            for (int i : wave) {
                var write = bridge.get(i);
                if (pair.bridge().containsKey(at(write))) ordered.add(write);
            }
        if (ordered.size() != targets.size()) throw new IllegalArgumentException("road_source");
        complete = List.copyOf(ordered);
    }

    List<BlockWrite> completePlan() { return complete; }

    /** Diagnostic only. Never use a detached receipt to resume writes in a new session. */
    record Receipt(BridgePlacementPlan.Key key, UUID job, Map<Position, String> originals,
                   Set<Position> applied, List<BlockWrite> unresolved, boolean detached, boolean uncertain) {}

    Receipt receipt() {
        if (active != null) throw new IllegalStateException("busy");
        return new Receipt(key, job, Map.copyOf(originals), Set.copyOf(applied), unresolved, !live(), uncertain);
    }

    private static Position at(BlockWrite write) {
        var p = write.pos();
        return new Position(p.getX(), p.getY(), p.getZ());
    }

    private boolean permitted(Mode mode, BlockWrite write) {
        var p = at(write);
        if (!targets.containsKey(p)) return false;
        return switch (mode) {
            case BUILD -> !originals.containsKey(p) && targets.get(p).equals(write.blockId());
            case UNDO -> applied.contains(p) && originals.get(p).equals(write.blockId());
            case REDO -> originals.containsKey(p) && !applied.contains(p) && targets.get(p).equals(write.blockId());
        };
    }

    private Attempt active;
    private com.plot.core.command.CommandService owner;
    private long generation;

    private boolean live() {
        if (!detached && ((owner != null && owner.generation() != generation) || !current.getAsBoolean()))
            detached = true;
        return !detached;
    }

    /** One history entry for both sides. The caller supplies a checked, authorized transport. */
    final class History implements com.plot.core.command.CommandService.AsyncReplay {
        private final BiConsumer<Attempt, Consumer<ExecutionResult>> launch;
        private final Function<Mode, WriteGuard> guards;

        History(BiConsumer<Attempt, Consumer<ExecutionResult>> launch, Function<Mode, WriteGuard> guards) {
            this.launch = Objects.requireNonNull(launch);
            this.guards = Objects.requireNonNull(guards);
        }

        void start(com.plot.core.command.CommandService host, List<BlockWrite> writes) {
            if (owner != null || active != null || !originals.isEmpty()) throw new IllegalStateException("expired");
            if (!complete.equals(writes)) throw new IllegalArgumentException("road_source");
            host.reservePlacement(this);
            owner = host;
            generation = host.generation();
            try {
                submit(Mode.BUILD, complete, ignored -> {
                    try {
                        if (!originals.isEmpty() && live()) host.recordIndependent(this, generation);
                    } finally {
                        host.releasePlacement(this);
                    }
                });
            } catch (RuntimeException error) {
                host.releasePlacement(this);
                if (!uncertain && originals.isEmpty()) owner = null;
                throw error;
            }
        }

        private void submit(Mode mode, List<BlockWrite> writes, Consumer<Boolean> done) {
            var attempt = begin(mode, writes, guards.apply(mode));
            try {
                launch.accept(attempt, result -> {
                    if (active != attempt) return;
                    boolean ok = false;
                    try {
                        attempt.settle(result);
                        ok = !uncertain && live() && result.isFullSuccess();
                    } finally {
                        done.accept(ok);
                    }
                });
            } catch (RuntimeException error) {
                if (active == attempt) {
                    active = null;
                    uncertain = !attempt.sent.isEmpty();
                }
                throw error;
            }
        }

        @Override public void replay(boolean undo, Consumer<Boolean> settled) {
            if (owner == null || owner.pendingCommand() != this) throw new IllegalStateException("expired");
            var writes = remaining(undo);
            if (writes.isEmpty()) {
                settled.accept(true);
                return;
            }
            submit(undo ? Mode.UNDO : Mode.REDO, writes, ok ->
                settled.accept(ok && (undo ? applied.isEmpty() : applied.size() == originals.size())));
        }

        @Override public boolean supportsHistoryJump() { return false; }
        @Override public void execute() { throw new UnsupportedOperationException(); }
        @Override public void undo() { throw new UnsupportedOperationException(); }
        @Override public void redo() { throw new UnsupportedOperationException(); }
        @Override public String getDescription() { return "Bridge and road"; }
        @Override public String getDetailedDescription() { return getDescription(); }
    }

    /** Preserve send order across partial retries, irrespective of readback order. */
    List<BlockWrite> remaining(boolean undo) {
        if (active != null || uncertain || !live()) throw new IllegalStateException("road_source");
        var result = new ArrayList<BlockWrite>();
        originals.forEach((p, before) -> {
            if (applied.contains(p) == undo) result.add(new BlockWrite(
                new net.minecraft.util.math.BlockPos(p.x(), p.y(), p.z()), undo ? before : targets.get(p)));
        });
        if (undo) Collections.reverse(result);
        return List.copyOf(result);
    }

    Attempt begin(Mode mode, List<BlockWrite> request, WriteGuard delegate) {
        if (active != null || uncertain || request.isEmpty() || !live())
            throw new IllegalStateException("road_source");
        var seen = new HashSet<Position>();
        var frozen = request.stream().map(w -> new BlockWrite(w.pos().toImmutable(), w.blockId())).toList();
        for (var w : frozen)
            if (!permitted(mode, w) || !seen.add(at(w))) throw new IllegalArgumentException("road_source");
        return active = new Attempt(mode, frozen, Objects.requireNonNull(delegate));
    }

    final class Attempt implements WriteGuard {
        private final Mode mode;
        private final List<BlockWrite> writes;
        private final WriteGuard delegate;
        private final Set<BlockWrite> confirmed = new HashSet<>();
        private final Map<Integer, String> sent = new HashMap<>();
        private int next, end;
        private boolean stopped;

        List<BlockWrite> writes() { return writes; }

        private Attempt(Mode mode, List<BlockWrite> writes, WriteGuard delegate) {
            this.mode = mode;
            this.writes = writes;
            this.delegate = delegate;
        }

        public boolean cancelled() {
            if (active != this || !live() || delegate.cancelled()) stopped = true;
            return stopped;
        }

        public boolean beforeBatch(List<BlockWrite> upcoming) {
            if (cancelled() || next != end || upcoming.isEmpty() || upcoming.size() > writes.size() - next
                    || !writes.subList(next, next + upcoming.size()).equals(upcoming)) return false;
            for (var p : protectedAir) if (inspect.apply(p) != Occupancy.AIR) return false;
            if (!delegate.beforeBatch(upcoming) || cancelled()) return false;
            end += upcoming.size();
            return true;
        }

        public String baseline(BlockWrite write) {
            if (!cancelled() && next < end && writes.get(next).equals(write)) {
                String value = delegate.baseline(write);
                var p = at(write);
                if (value != null && !value.isBlank() && !cancelled() && (mode == Mode.BUILD
                        || value.equals(mode == Mode.UNDO ? targets.get(p) : originals.get(p)))) {
                    sent.put(next++, value);
                    return value;
                }
            }
            stopped = true;
            return null;
        }

        public boolean observed(BlockWrite write) {
            if (active != this || !live() || !delegate.observed(write)) return false;
            confirmed.add(write);
            return true;
        }

        void settle(ExecutionResult result) {
            if (active != this) throw new IllegalStateException("expired");
            active = null;
            uncertain = true;
            var indices = new TreeSet<>(result.successfulWriteIndices());
            if (result.total() != writes.size() || indices.size() != result.success()
                    || indices.size() != result.successfulWriteIndices().size()
                    || confirmed.size() != indices.size()
                    || result.capturedBaselinesAtWriteTime().size() != writes.size())
                throw new IllegalArgumentException("road_source");
            for (int i : indices)
                if (!sent.containsKey(i) || !confirmed.contains(writes.get(i))
                        || !sent.get(i).equals(result.capturedBaselinesAtWriteTime().get(i)))
                    throw new IllegalArgumentException("road_source");
            for (int i : indices) {
                var p = at(writes.get(i));
                if (mode == Mode.BUILD) originals.put(p, sent.get(i));
                if (mode == Mode.UNDO) applied.remove(p);
                else applied.add(p);
            }
            unresolved = result.unconfirmedIndices().stream().map(writes::get).toList();
            uncertain = !unresolved.isEmpty();
        }
    }
}
