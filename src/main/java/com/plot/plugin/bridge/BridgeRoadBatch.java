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
    private final List<BlockWrite> recoveryScope;
    private final Map<Position, Integer> stages = new HashMap<>();
    private final BridgePlacementPlan.Key key;
    private final UUID job;
    private final String planHash;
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
        for (var record : GenerateRoadCommand.orderForWorldConstruction(road)) {
            ordered.add(new BlockWrite(record.pos, record.newBlockId));
            stages.put(at(ordered.getLast()), "minecraft:air".equals(record.newBlockId) ? 1 : 0);
        }
        var bridge = BridgeBuild.writes(plan);
        int stage = 1;
        for (var wave : BridgeBuild.executionWaves(plan)) {
            stage++;
            for (int i : wave) {
                var write = bridge.get(i);
                if (pair.bridge().containsKey(at(write))) {
                    ordered.add(write);
                    stages.put(at(write), stage);
                }
            }
        }
        if (ordered.size() != targets.size()) throw new IllegalArgumentException("road_source");
        complete = List.copyOf(ordered);
        // Delayed packets at omitted clear targets can invalidate the clearance survey.
        // Include them in conflict detection only, never in the dispatch list.
        for (var p : protectedAir)
            ordered.add(new BlockWrite(new BlockPos(p.x(), p.y(), p.z()), pair.road().get(p).target()));
        recoveryScope = List.copyOf(ordered);
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            for (var w : complete) {
                var p = w.pos();
                var line = stages.get(at(w)) + ":" + p.getX() + "," + p.getY() + "," + p.getZ()
                    + ":" + w.blockId() + "\n";
                digest.update(line.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            planHash = HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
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
    private BridgeOwnership.Reservation reservation;
    private long generation;

    private boolean live() {
        if (!detached && (!current.getAsBoolean() || (owner != null
                && (!reservation.current(key) || owner.generation() != generation))))
            detached = true;
        return !detached;
    }

    private boolean liveAtBoundary() {
        if (live() && reservation != null && !reservation.persisted()) detached = true;
        return !detached;
    }

    private boolean clearanceIntact() {
        for (var p : protectedAir) if (inspect.apply(p) != Occupancy.AIR) return false;
        return true;
    }

    /** One history entry for both sides. The caller supplies a checked, authorized transport. */
    final class History implements com.plot.core.command.CommandService.AsyncReplay {
        private final BiConsumer<Attempt, Consumer<ExecutionResult>> launch;
        private final Function<Mode, WriteGuard> guards;
        private final BridgeRecovery recovery;
        private final BridgeOwnership.Reservation claim;

        History(BridgeOwnership.Reservation claim, BridgeRecovery recovery,
                BiConsumer<Attempt, Consumer<ExecutionResult>> launch, Function<Mode, WriteGuard> guards) {
            this.claim = Objects.requireNonNull(claim);
            this.recovery = Objects.requireNonNull(recovery);
            this.launch = Objects.requireNonNull(launch);
            this.guards = Objects.requireNonNull(guards);
        }

        void start(com.plot.core.command.CommandService host, List<BlockWrite> writes) {
            if (owner != null || active != null || !originals.isEmpty()) throw new IllegalStateException("expired");
            if (!complete.equals(writes)) throw new IllegalArgumentException("road_source");
            host.reservePlacement(this);
            reservation = claim;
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
            java.nio.channels.FileChannel lock;
            try {
                lock = claim.acquire(key);
            } catch (java.io.IOException | java.nio.channels.OverlappingFileLockException error) {
                throw new IllegalStateException("road_ownership_invalid", error);
            }
            try {
                submitLocked(mode, writes, ok -> {
                    releaseClaim(lock);
                    done.accept(ok && !uncertain);
                });
            } catch (RuntimeException error) {
                releaseClaim(lock);
                throw error;
            }
        }

        private void releaseClaim(java.nio.channels.FileChannel lock) {
            try {
                lock.close();
            } catch (java.io.IOException error) {
                uncertain = true;
                System.getLogger(BridgeRoadBatch.class.getName()).log(System.Logger.Level.ERROR,
                    "Cannot release ownership journal for " + job, error);
            }
        }

        private void submitLocked(Mode mode, List<BlockWrite> writes, Consumer<Boolean> done) {
            var attempt = begin(mode, writes, guards.apply(mode));
            BridgeRecovery.Entry pending;
            try {
                pending = recovery.prepare(key, planHash, "joint_" + mode.name(), recoveryScope, attempt.writes);
            } catch (RuntimeException failure) {
                active = null;
                throw failure;
            }
            try {
                if (!live()) throw new IllegalStateException("road_source");
                launch.accept(attempt, result -> {
                    if (active != attempt) return;
                    boolean ok = false;
                    try {
                        attempt.settle(result);
                        try {
                            // No next batch will recheck omitted clears after the final readback.
                            if (result.isFullSuccess() && live() && !clearanceIntact())
                                result = new ExecutionResult(result.success(), result.failed(), result.total(), true,
                                    result.successfulWriteIndices(), result.capturedBaselinesAtWriteTime(),
                                    result.unchanged(), result.unconfirmedIndices());
                            boolean expired = !liveAtBoundary();
                            recovery.save(key, planHash, "joint_" + mode.name(), attempt.writes, result, expired);
                            recovery.release(pending);
                            ok = !uncertain && !expired && result.isFullSuccess();
                        } catch (java.io.IOException | RuntimeException failure) {
                            uncertain = true;
                            System.getLogger(BridgeRoadBatch.class.getName()).log(System.Logger.Level.ERROR,
                                "Joint recovery journal failed for " + job, failure);
                        }
                    } finally {
                        done.accept(ok);
                    }
                });
            } catch (RuntimeException error) {
                if (active == attempt) {
                    active = null;
                    uncertain = !attempt.sent.isEmpty();
                    if (!uncertain) {
                        try {
                            recovery.release(pending);
                        } catch (java.io.IOException failure) {
                            uncertain = true;
                            error.addSuppressed(failure);
                        }
                    }
                }
                throw error;
            }
        }

        @Override public void replay(boolean undo, Consumer<Boolean> settled) {
            if (owner == null || owner.pendingCommand() != this) throw new IllegalStateException("expired");
            var writes = remaining(undo);
            if (writes.isEmpty()) {
                settled.accept(clearanceIntact() && liveAtBoundary());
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
        private int next, end, baselineCalls;
        private boolean stopped;

        List<BlockWrite> writes() { return writes; }

        private Attempt(Mode mode, List<BlockWrite> writes, WriteGuard delegate) {
            this.mode = mode;
            this.writes = writes;
            this.delegate = delegate;
        }

        public boolean cancelled() {
            if (stopped || active != this || !live()) {
                stopped = true;
                return true;
            }
            boolean cancelled = delegate.cancelled();
            // The delegate may refresh the selected road during this last check before dispatch.
            if (cancelled || active != this || !live()) stopped = true;
            return stopped;
        }

        public int batchSize(List<BlockWrite> upcoming) {
            int limit = delegate.batchSize(upcoming);
            if (limit < 1 || limit > upcoming.size()) return 0;
            var stage = stages.get(at(upcoming.getFirst()));
            for (int i = 1; i < limit; i++)
                if (!Objects.equals(stage, stages.get(at(upcoming.get(i))))) return i;
            return limit;
        }

        public boolean beforeBatch(List<BlockWrite> upcoming) {
            if (confirmed.size() != sent.size()) return false;
            if (cancelled() || next != end || upcoming.isEmpty() || upcoming.size() > writes.size() - next
                    || !writes.subList(next, next + upcoming.size()).equals(upcoming)) return false;
            var stage = stages.get(at(upcoming.getFirst()));
            for (var write : upcoming)
                if (!Objects.equals(stage, stages.get(at(write)))) return false;
            if (!clearanceIntact() || !delegate.beforeBatch(upcoming) || cancelled()) return false;
            if (!clearanceIntact() || active != this || !liveAtBoundary()) return false;
            end += upcoming.size();
            return true;
        }

        public String baseline(BlockWrite write) {
            baselineCalls++;
            if (!cancelled() && next < end && writes.get(next).equals(write)) {
                String value = delegate.baseline(write);
                var p = at(write);
                if (value != null && !value.isBlank() && !cancelled() && (mode == Mode.BUILD
                        || value.equals(mode == Mode.UNDO ? targets.get(p) : originals.get(p)))) {
                    if (!value.equals(write.blockId())) sent.put(next, value);
                    next++;
                    return value;
                }
            }
            stopped = true;
            return null;
        }

        public boolean observed(BlockWrite write) {
            if (active != this || !live()) return false;
            boolean matched = delegate.observed(write);
            // The world or road owner can change during readback. Never credit the old batch.
            if (active != this || !live() || !matched) return false;
            confirmed.add(write);
            return true;
        }

        void settle(ExecutionResult result) {
            if (active != this) throw new IllegalStateException("expired");
            active = null;
            uncertain = true;
            var indices = new TreeSet<>(result.successfulWriteIndices());
            var pending = new HashSet<>(result.unconfirmedIndices());
            if (result.total() != writes.size() || indices.size() != result.success()
                    || indices.size() != result.successfulWriteIndices().size()
                    || pending.size() != result.unconfirmedIndices().size()
                    || !Collections.disjoint(indices, pending)
                    || result.unchanged() != next - sent.size()
                    || baselineCalls > end || result.failed() < 0
                    || result.failed() != baselineCalls - result.unchanged() - indices.size() - pending.size()
                    || (!result.cancelled() && baselineCalls != writes.size())
                    || confirmed.size() != indices.size()
                    || result.capturedBaselinesAtWriteTime().size() != writes.size())
                throw new IllegalArgumentException("road_source");
            for (int i : indices)
                if (!sent.containsKey(i) || !confirmed.contains(writes.get(i))
                        || !sent.get(i).equals(result.capturedBaselinesAtWriteTime().get(i)))
                    throw new IllegalArgumentException("road_source");
            // Validate the entire receipt before changing either side of the undo ledger.
            for (int i : pending)
                if (!sent.containsKey(i) || !sent.get(i).equals(result.capturedBaselinesAtWriteTime().get(i)))
                    throw new IllegalArgumentException("road_source");
            var outstanding = result.unconfirmedIndices().stream().map(writes::get).toList();
            for (int i : indices) {
                var p = at(writes.get(i));
                if (mode == Mode.BUILD) originals.put(p, sent.get(i));
                if (mode == Mode.UNDO) applied.remove(p);
                else applied.add(p);
            }
            unresolved = outstanding;
            uncertain = !unresolved.isEmpty();
        }
    }
}
