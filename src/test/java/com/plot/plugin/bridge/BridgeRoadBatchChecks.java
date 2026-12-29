package com.plot.plugin.bridge;

import com.plot.api.world.IBlockPlacementService.*;
import com.plot.api.world.RoadSectionView.*;
import com.plot.infrastructure.event.block.BlockPlacementScheduler;
import com.plot.plugin.bridge.BridgeRoadCandidates.Occupancy;
import net.minecraft.util.math.BlockPos;
import java.util.*;
import static com.plot.plugin.bridge.BridgeRoadBatch.Mode.*;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeRoadBatchChecks {
    static void interrupt(BridgePlacementPlan plan, Map<Position, Cell> full, BridgeRoadImport.Partition split,
                          BridgeRoadCandidates pair, BridgeRoadCandidates.Recheck clear, java.nio.file.Path directory,
                          BridgeOwnership.Reservation claim) throws Exception {
        var recovery = new BridgeRecovery(directory);
        var world = new HashMap<BlockPos, String>();
        var queue = new BlockPlacementScheduler();
        queue.setBlockWriterForTest((p, state) -> { world.put(p, state); return true; });
        var guard = new WriteGuard() {
            public boolean cancelled() { return false; }
            public String baseline(BlockWrite w) { return world.getOrDefault(w.pos(), "minecraft:air"); }
            public boolean observed(BlockWrite w) { return w.blockId().equals(world.get(w.pos())); }
        };
        var valid = new java.util.concurrent.atomic.AtomicBoolean(true);
        var batch = new BridgeRoadBatch(plan, full, split, pair, clear, valid::get,
            p -> world.containsKey(pos(p)) ? Occupancy.OCCUPIED : Occupancy.AIR);
        var writes = new ArrayList<BlockWrite>();
        pair.road().forEach((p, c) -> {
            if (writes.size() < 20 && "ROAD".equals(c.role()) && !clear.omittedClears().contains(p))
                writes.add(new BlockWrite(pos(p), c.target()));
        });
        assertEquals(20, writes.size());
        pair.bridge().forEach((p, w) -> {
            if (writes.size() < 41) writes.add(new BlockWrite(pos(p), w.state()));
        });
        assertEquals(41, writes.size());
        for (var pending : List.of(List.of(0), List.of(2), List.of(-1), List.of(1, 1), List.<Integer>of())) {
            var invalid = new BridgeRoadBatch(plan, full, split, pair, clear, valid::get, p -> Occupancy.AIR);
            var sample = writes.subList(0, 2);
            var attempt = invalid.begin(BUILD, sample, guard);
            assertTrue(attempt.beforeBatch(sample));
            var bases = sample.stream().map(attempt::baseline).toList();
            world.put(sample.getFirst().pos(), sample.getFirst().blockId());
            assertTrue(attempt.observed(sample.getFirst()));
            assertThrows(IllegalArgumentException.class, () -> attempt.settle(
                new ExecutionResult(1, 0, 2, true, List.of(0), bases, 0, pending)));
            assertTrue(invalid.receipt().uncertain());
            assertTrue(invalid.receipt().originals().isEmpty());
            assertTrue(invalid.receipt().applied().isEmpty());
            assertThrows(IllegalStateException.class, () -> invalid.begin(BUILD, sample, guard));
            world.clear();
        }
        var protectedPos = pos(clear.omittedClears().iterator().next());
        var host = com.plot.core.context.ApplicationContext.getInstance().getCommandService();
        host.clear();
        try {
            var forged = new BridgeRoadBatch(plan, full, split, pair, clear, valid::get, p -> Occupancy.AIR);
            var journalPath = directory.resolve("forged");
            var fakeHistory = forged.new History(claim, new BridgeRecovery(journalPath), (attempt, done) -> {
                int count = attempt.writes().size();
                assertFalse(attempt.beforeBatch(attempt.writes()));
                done.accept(new ExecutionResult(0, 0, count, false, List.of(),
                    Collections.nCopies(count, ""), count, List.of()));
            }, mode -> guard);
            assertThrows(IllegalArgumentException.class, () -> fakeHistory.start(host, forged.completePlan()));
            assertTrue(forged.receipt().uncertain());
            assertTrue(host.editsAllowed());
            assertEquals(0, host.size());
            assertThrows(IllegalStateException.class, () ->
                new BridgeRecovery(journalPath).check(plan.key(), forged.completePlan()));
            var joint = new BridgeRoadBatch(plan, full, split, pair, clear, valid::get,
                p -> world.containsKey(pos(p)) ? Occupancy.OCCUPIED : Occupancy.AIR);
            var reject = new java.util.concurrent.atomic.AtomicBoolean(true);
            var obstructAtCompletion = new java.util.concurrent.atomic.AtomicBoolean();
            var history = joint.new History(claim, recovery, (attempt, done) -> {
                if (reject.getAndSet(false)) throw new IllegalStateException("busy");
                queue.enqueueChecked(attempt.writes(), attempt, result -> {
                    if (obstructAtCompletion.getAndSet(false)) world.put(protectedPos, "minecraft:gold_block");
                    done.accept(result);
                    done.accept(result);
                });
            }, mode -> guard);
            var complete = joint.completePlan();
            assertEquals(pair.bridge().size() + pair.road().size() - clear.omittedClears().size(), complete.size());
            assertThrows(IllegalArgumentException.class, () -> history.start(host, writes));
            assertThrows(IllegalArgumentException.class, () -> history.start(host, complete.reversed()));
            var altered = new ArrayList<>(complete);
            altered.set(0, new BlockWrite(complete.getFirst().pos(), "minecraft:diamond_block"));
            assertThrows(IllegalArgumentException.class, () -> history.start(host, altered));
            assertThrows(IllegalStateException.class, () -> history.start(host, complete));
            assertTrue(host.editsAllowed());
            assertEquals(0, host.size());
            assertTrue(world.isEmpty());
            recovery.check(plan.key(), complete);
            var delayedAtClearance = List.of(new BlockWrite(protectedPos, "minecraft:stone"));
            var old = recovery.prepare(plan.key(), "older-plan", "joint_BUILD", delayedAtClearance, delayedAtClearance);
            assertEquals("review_writes", assertThrows(IllegalStateException.class,
                () -> history.start(host, complete)).getMessage());
            assertFalse(queue.isBusy());
            assertTrue(host.editsAllowed());
            recovery.release(old);
            history.start(host, complete);
            assertThrows(java.nio.channels.OverlappingFileLockException.class, () -> claim.acquire(plan.key()));
            assertFalse(host.editsAllowed());
            var restart = new BridgeRecovery(directory);
            assertEquals("review_writes", assertThrows(IllegalStateException.class,
                () -> restart.check(plan.key(), delayedAtClearance)).getMessage());
            var key = plan.key();
            var reconnect = new BridgePlacementPlan.Key("another-project", java.util.UUID.randomUUID(), 1,
                key.world().replaceFirst("#c[0-9]+$", "") + "#c999", key.dimension(), "reconnected",
                key.projection(), key.terrain(), key.materials(), key.algorithm(), key.policy());
            assertEquals("review_writes", assertThrows(IllegalStateException.class,
                () -> restart.check(reconnect, List.of(complete.getLast()))).getMessage());
            var otherDimension = new BridgePlacementPlan.Key(key.project(), key.bridge(), key.revision(),
                key.world(), key.dimension() + "_other", key.session(), key.projection(), key.terrain(),
                key.materials(), key.algorithm(), key.policy());
            restart.check(otherDimension, complete);
            assertThrows(IllegalStateException.class, () ->
                restart.prepare(key, "collision", "joint_BUILD", complete, complete));
            drain(queue);
            restart.check(reconnect, complete);
            restart.check(reconnect, delayedAtClearance);
            var actual = complete.stream().filter(w -> !"minecraft:air".equals(w.blockId())).toList();
            assertTrue(actual.stream().allMatch(guard::observed));
            assertFalse(world.containsKey(protectedPos));
            assertEquals(1, host.size());
            assertEquals(0, host.getCurrentIndex());
            assertTrue(host.undo());
            queue.tickForTest();
            assertThrows(IllegalStateException.class, () -> restart.check(reconnect, complete));
            assertEquals(0, host.getCurrentIndex());
            world.put(protectedPos, "minecraft:gold_block");
            queue.tickForTest();
            assertTrue(host.recoveryRequired());
            assertEquals(0, host.getCurrentIndex());
            assertEquals(actual.size() - 40, joint.remaining(true).size());
            assertEquals(actual.get(actual.size() - 41).pos(), joint.remaining(true).getFirst().pos());
            assertEquals("minecraft:gold_block", world.remove(protectedPos));
            reject.set(true);
            assertFalse(host.retryRecovery());
            assertTrue(host.recoveryRequired());
            assertEquals(0, host.getCurrentIndex());
            assertEquals(actual.size() - 40, joint.remaining(true).size());
            obstructAtCompletion.set(true);
            assertTrue(host.retryRecovery());
            drain(queue);
            assertTrue(host.recoveryRequired());
            assertTrue(joint.remaining(true).isEmpty());
            assertEquals(0, host.getCurrentIndex());
            host.retryRecovery();
            assertTrue(host.recoveryRequired());
            assertEquals("minecraft:gold_block", world.remove(protectedPos));
            assertTrue(host.retryRecovery());
            assertEquals(-1, host.getCurrentIndex());
            assertFalse(host.recoveryRequired());
            assertEquals(actual, joint.remaining(false));
            var replayed = new ArrayList<BlockWrite>();
            queue.setBlockWriterForTest((p, state) -> {
                replayed.add(new BlockWrite(p.toImmutable(), state));
                world.put(p, state);
                return true;
            });
            assertTrue(host.redo());
            assertThrows(IllegalStateException.class, () -> restart.check(reconnect, complete));
            queue.tickForTest();
            // The history ledger settles only after the scheduler stops.
            var outstanding = actual.stream().dropWhile(guard::observed).toList();
            assertFalse(outstanding.isEmpty());
            assertTrue(outstanding.size() < actual.size());
            var occupied = outstanding.getFirst().pos();
            world.put(occupied, "minecraft:gold_block");
            drain(queue);
            assertTrue(host.recoveryRequired());
            assertEquals(-1, host.getCurrentIndex());
            assertEquals(outstanding, joint.remaining(false));
            assertTrue(host.retryRecovery());
            drain(queue);
            assertTrue(host.recoveryRequired());
            assertEquals(-1, host.getCurrentIndex());
            assertEquals(outstanding, joint.remaining(false));
            assertEquals("minecraft:gold_block", world.remove(occupied));
            assertTrue(host.retryRecovery());
            drain(queue);
            assertFalse(host.recoveryRequired());
            assertTrue(joint.remaining(false).isEmpty());
            assertEquals(actual, replayed);
            queue.setBlockWriterForTest((p, state) -> { world.put(p, state); return true; });
            assertEquals(0, host.getCurrentIndex());
            assertTrue(actual.stream().allMatch(guard::observed));
            assertTrue(host.undo());
            host.clear();
            queue.tickForTest();
            assertTrue(actual.stream().allMatch(guard::observed));
            assertEquals(0, host.size());
            assertTrue(host.editsAllowed());
            for (boolean undo : List.of(true, false)) {
                world.clear();
                var journal = new BridgeRecovery(directory.resolve(undo ? "leave-undo" : "leave-redo"));
                var selected = new java.util.concurrent.atomic.AtomicReference<>(key);
                var replay = new BridgeRoadBatch(plan, full, split, pair, clear,
                    () -> key.equals(selected.get()), p -> Occupancy.AIR);
                var command = replay.new History(claim, journal, (attempt, done) ->
                    queue.enqueueChecked(attempt.writes(), attempt, done), mode -> guard);
                command.start(host, replay.completePlan());
                drain(queue);
                assertTrue(host.undo());
                if (!undo) {
                    drain(queue);
                    assertTrue(host.redo());
                }
                var beforeReplay = Map.copyOf(world);
                queue.tickForTest();
                assertNotEquals(beforeReplay, world);
                selected.set(otherDimension);
                world.clear();
                drain(queue);
                assertTrue(world.isEmpty());
                assertTrue(replay.receipt().detached());
                assertTrue(host.recoveryRequired());
                assertEquals(undo ? 0 : -1, host.getCurrentIndex());
                journal.check(otherDimension, complete);
                assertThrows(IllegalStateException.class, () -> journal.check(key, complete));
                selected.set(key);
                assertFalse(host.retryRecovery());
                assertFalse(queue.isBusy());
                assertTrue(world.isEmpty());
                host.clear();
            }
            world.clear();
            var revision = new java.util.concurrent.atomic.AtomicLong(1);
            var stale = new BridgeRoadBatch(plan, full, split, pair, clear,
                () -> revision.get() == 1, p -> Occupancy.AIR);
            var staleHistory = stale.new History(claim, new BridgeRecovery(directory.resolve("stale")),
                (attempt, done) -> queue.enqueueChecked(attempt.writes(), attempt, done), mode -> new WriteGuard() {
                    public boolean cancelled() { return false; }
                    public String baseline(BlockWrite w) {
                        revision.incrementAndGet();
                        return guard.baseline(w);
                    }
                    public boolean observed(BlockWrite w) { return guard.observed(w); }
                });
            staleHistory.start(host, stale.completePlan());
            drain(queue);
            assertEquals(2, revision.get());
            assertTrue(stale.receipt().detached());
            assertTrue(stale.receipt().originals().isEmpty());
            assertTrue(world.isEmpty());
            assertEquals(0, host.size());
            assertTrue(host.editsAllowed());

            // A read can return the requested state while switching to a different road revision.
            var capture = new java.util.concurrent.atomic.AtomicBoolean(true);
            var changed = new BridgeRoadBatch(plan, full, split, pair, clear, capture::get, p -> Occupancy.AIR);
            var readDir = directory.resolve("changed-during-read");
            var readHistory = changed.new History(claim, new BridgeRecovery(readDir), (attempt, done) ->
                queue.enqueueChecked(attempt.writes(), attempt, done), mode -> new WriteGuard() {
                    public boolean cancelled() { return false; }
                    public String baseline(BlockWrite write) { return guard.baseline(write); }
                    public boolean observed(BlockWrite write) {
                        boolean matched = guard.observed(write);
                        capture.set(false);
                        return matched;
                    }
                });
            readHistory.start(host, changed.completePlan());
            queue.tickForTest();
            var dispatched = Map.copyOf(world);
            assertFalse(dispatched.isEmpty());
            drain(queue);
            assertEquals(dispatched, world);
            var interruptedRead = changed.receipt();
            assertTrue(interruptedRead.detached());
            assertTrue(interruptedRead.uncertain());
            assertTrue(interruptedRead.originals().isEmpty());
            assertTrue(interruptedRead.applied().isEmpty());
            assertEquals(dispatched.size(), interruptedRead.unresolved().size());
            assertEquals(0, host.size());
            assertTrue(host.editsAllowed());
            var readRestart = new BridgeRecovery(readDir);
            assertThrows(IllegalStateException.class, () -> readRestart.check(plan.key(), changed.completePlan()));
            try (var paths = java.nio.file.Files.list(readDir)) {
                var entries = paths.filter(path -> path.getFileName().toString().endsWith(".json")).toList();
                assertEquals(1, entries.size());
                var entry = readRestart.read(entries.getFirst());
                assertEquals("DETACHED", entry.recoveryStatus());
                assertTrue(entry.confirmedWrites().isEmpty());
                assertEquals(dispatched.size(), entry.unconfirmedWrites().size());
                for (var change : entry.unconfirmedWrites()) {
                    assertEquals("minecraft:air", change.before());
                    assertEquals(dispatched.get(change.position()), change.target());
                }
            }
            world.clear();
            var selectedRevision = new java.util.concurrent.atomic.AtomicBoolean(true);
            var beforeSend = new BridgeRoadBatch(plan, full, split, pair, clear, selectedRevision::get,
                p -> Occupancy.AIR);
            var lastCheck = beforeSend.begin(BUILD, writes, new WriteGuard() {
                private boolean read;
                public boolean cancelled() {
                    if (read) selectedRevision.set(false);
                    return false;
                }
                public String baseline(BlockWrite write) {
                    read = true;
                    return guard.baseline(write);
                }
                public boolean observed(BlockWrite write) { return guard.observed(write); }
            });
            queue.enqueueChecked(writes, lastCheck, lastCheck::settle);
            drain(queue);
            assertFalse(selectedRevision.get());
            assertTrue(world.isEmpty());
            assertTrue(beforeSend.receipt().detached());
            assertTrue(beforeSend.receipt().unresolved().isEmpty());

            // A clearance cell can become occupied while the transport validates the batch.
            var seamConflict = new BridgeRoadBatch(plan, full, split, pair, clear, valid::get,
                p -> world.containsKey(pos(p)) ? Occupancy.OCCUPIED : Occupancy.AIR);
            var race = seamConflict.begin(BUILD, writes, new WriteGuard() {
                public boolean cancelled() { return false; }
                public boolean beforeBatch(List<BlockWrite> upcoming) {
                    world.put(protectedPos, "minecraft:gold_block");
                    return true;
                }
                public String baseline(BlockWrite write) { return guard.baseline(write); }
                public boolean observed(BlockWrite write) { return guard.observed(write); }
            });
            queue.enqueueChecked(writes, race, race::settle);
            drain(queue);
            assertEquals(Map.of(protectedPos, "minecraft:gold_block"), world);
            assertTrue(seamConflict.receipt().originals().isEmpty());
            assertTrue(seamConflict.receipt().unresolved().isEmpty());
            world.clear();

            var switched = new BridgeRoadBatch(plan, full, split, pair, clear, valid::get,
                p -> Occupancy.AIR);
            var interrupted = switched.new History(claim, recovery, (attempt, done) ->
                queue.enqueueChecked(attempt.writes(), attempt, done), mode -> guard);
            interrupted.start(host, switched.completePlan());
            queue.tickForTest();
            queue.tickForTest();
            assertThrows(IllegalStateException.class, switched::receipt);
            var sent = Map.copyOf(world);
            valid.set(false);
            drain(queue);
            valid.set(true);
            var receipt = switched.receipt();
            assertTrue(receipt.detached());
            assertTrue(receipt.uncertain());
            assertEquals(plan.job(), receipt.job());
            assertEquals(plan.key(), receipt.key());
            assertEquals(40, receipt.applied().size());
            assertEquals(40, receipt.originals().size());
            assertEquals(40, receipt.unresolved().size());
            var reopened = new BridgeRecovery(directory);
            try (var files = java.nio.file.Files.newDirectoryStream(directory, "*.json")) {
                boolean found = false;
                for (var path : files) {
                    var entry = reopened.read(path);
                    if (!entry.recoveryStatus().equals("DETACHED") || !entry.operationType().equals("joint_BUILD")) continue;
                    assertTrue(entry.belongsTo(plan.key()));
                    assertEquals(40, entry.confirmedWrites().size());
                    assertEquals(40, entry.unconfirmedWrites().size());
                    found = true;
                }
                assertTrue(found);
            }
            assertThrows(IllegalStateException.class, () -> reopened.check(plan.key(), switched.completePlan()));
            var broken = java.nio.file.Files.createDirectory(directory.resolve("broken"));
            java.nio.file.Files.writeString(broken.resolve("damaged.json"), "{");
            var invalid = assertThrows(IllegalStateException.class, () ->
                new BridgeRecovery(broken).check(plan.key(), switched.completePlan()));
            assertEquals("journal_error", invalid.getMessage());
            assertThrows(UnsupportedOperationException.class, receipt.originals()::clear);
            assertEquals(sent, world);
            assertEquals(0, host.size());
            assertTrue(host.editsAllowed());
            assertThrows(IllegalStateException.class, () -> switched.remaining(true));
            world.clear();
        } finally {
            host.clear();
        }
        assertThrows(IllegalArgumentException.class, () -> batch.begin(BUILD,
            List.of(new BlockWrite(protectedPos, "minecraft:air")), guard));
        var delayed = new java.util.concurrent.atomic.AtomicBoolean(true);
        var build = batch.begin(BUILD, writes, new WriteGuard() {
            public boolean cancelled() { return false; }
            public String baseline(BlockWrite w) { return guard.baseline(w); }
            public boolean observed(BlockWrite w) {
                return !(delayed.get() && w.equals(writes.get(19))) && guard.observed(w);
            }
        });
        queue.enqueueChecked(writes, build, build::settle);
        queue.tickForTest();
        assertEquals(20, world.size());
        for (int i = 0; i < 3; i++) queue.tickForTest();
        assertTrue(queue.isBusy());
        assertEquals(20, world.size());
        assertFalse(world.containsKey(writes.get(20).pos()));
        delayed.set(false);
        world.put(protectedPos, "minecraft:gold_block");
        queue.tickForTest();
        assertFalse(queue.isBusy());
        assertFalse(world.containsKey(writes.getLast().pos()));
        var undo = writes.stream().map(w -> new BlockWrite(w.pos(), "minecraft:air")).toList();
        assertThrows(IllegalArgumentException.class, () -> batch.begin(UNDO, undo, guard));
        var confirmed = undo.subList(0, 20).reversed();
        var blocked = batch.begin(UNDO, confirmed, guard);
        queue.enqueueChecked(confirmed, blocked, blocked::settle);
        queue.tickForTest();
        assertEquals("minecraft:gold_block", world.remove(protectedPos));
        assertTrue(world.values().stream().noneMatch("minecraft:air"::equals));
        var reverse = batch.begin(UNDO, confirmed, guard);
        queue.enqueueChecked(confirmed, reverse, reverse::settle);
        queue.tickForTest();
        queue.tickForTest();
        assertTrue(world.values().stream().allMatch("minecraft:air"::equals));
        var redo = writes.subList(0, 20);
        var forward = batch.begin(REDO, redo, guard);
        queue.enqueueChecked(redo, forward, forward::settle);
        queue.tickForTest();
        queue.tickForTest();
        assertTrue(redo.stream().allMatch(guard::observed));
        world.put(confirmed.getFirst().pos(), "minecraft:diamond_block");
        var conflict = batch.begin(UNDO, confirmed, guard);
        queue.enqueueChecked(confirmed, conflict, conflict::settle);
        queue.tickForTest();
        assertFalse(queue.isBusy());
        assertEquals("minecraft:diamond_block", world.get(confirmed.getFirst().pos()));
        assertTrue(world.values().stream().noneMatch("minecraft:air"::equals));
        var tail = List.of(writes.getLast());
        queue.setBlockWriterForTest((p, state) -> true); // Dispatch succeeds but readback never confirms.
        var pending = batch.begin(BUILD, tail, guard);
        queue.enqueueChecked(tail, pending, pending::settle);
        for (int i = 0; i < 110 && queue.isBusy(); i++) queue.tickForTest();
        assertFalse(queue.isBusy());
        assertThrows(IllegalStateException.class, () -> batch.begin(BUILD, tail, guard));
        assertThrows(IllegalStateException.class, () -> batch.begin(UNDO, confirmed, guard));
    }

    private static void drain(BlockPlacementScheduler queue) {
        for (int i = 0; i < 2000 && queue.isBusy(); i++) queue.tickForTest();
        assertFalse(queue.isBusy());
    }

    private static BlockPos pos(Position p) { return new BlockPos(p.x(), p.y(), p.z()); }
}
