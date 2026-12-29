package com.plot.plugin.bridge;

import com.plot.api.world.RoadSectionView;
import com.plot.core.context.ApplicationContext;
import com.plot.plugin.bridge.BridgeOwnership.Change;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.plot.plugin.bridge.BridgeOwnership.Action.*;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeOwnershipTest {
    @TempDir Path dir;

    private RoadSectionView source(String world, long revision) {
        return new RoadSectionView("project", dir.resolve("a.plot").toString(), world, "dim", "projection",
            "road", "edge", revision, 0, 0, 80, 0, 63, 7, 0, 80,
            new RoadSectionView.Bands(0, 0, 0, 0, 0, "paving"), List.of());
    }

    private BridgeSession open() throws IOException {
        return new BridgeSession(dir, "project", dir.resolve("a.plot").toString());
    }

    @Test void displayWatchCoalescesReadsAndDetectsAnotherSessionChangingOwnership() throws Exception {
        var session = open();
        var road = source("world", 1);
        var design = BridgeRoadImport.create("A", road);
        session.commit(session.project().add(design));
        var store = session.ownership(road);
        var tasks = new java.util.ArrayDeque<Runnable>();
        var watch = new BridgeOwnership.Watch(store, store.bindReview(design), tasks::add);
        var current = BridgeOwnership.Watch.Status.CURRENT;
        assertEquals(current, watch.poll(-10));
        assertEquals(current, watch.poll(0));
        assertEquals(1, tasks.size());
        tasks.remove().run();
        assertEquals(current, watch.poll(100));
        assertTrue(tasks.isEmpty());
        var other = open().ownership(road);
        other.commit(other.read(), design, TAKE, () -> road, () -> {});
        assertEquals(current, watch.poll(1_000_000_000L));
        assertEquals(current, watch.poll(3_000_000_000L));
        assertEquals(1, tasks.size());
        tasks.remove().run();
        assertEquals(BridgeOwnership.Watch.Status.CHANGED, watch.poll(3_000_000_001L));
        assertTrue(tasks.isEmpty());
        var refreshed = new BridgeOwnership.Watch(store, store.bindReview(design), Runnable::run);
        refreshed.poll(0);
        assertEquals(current, refreshed.poll(1));
        try (var files = Files.walk(dir)) {
            var journal = files.filter(p -> p.getParent().endsWith("ownership") && p.toString().endsWith(".json"))
                .findFirst().orElseThrow();
            Files.writeString(journal, "{");
            refreshed.poll(1_000_000_000L);
            assertEquals(BridgeOwnership.Watch.Status.INVALID, refreshed.poll(1_000_000_001L));
            assertEquals("{", Files.readString(journal));
        }
    }

    @Test void jointReservationSerializesReleaseAndRejectsReplacedInputs() throws Exception {
        var session = open();
        var road = source("world", 1);
        var live = new AtomicReference<>(road);
        var design = BridgeRoadImport.create("A", road);
        session.commit(session.project().add(design));
        var store = session.ownership(road);
        var key = new BridgePlacementPlan.Key(session.identity().toString(), design.id(), design.revision(),
            road.world(), road.dimension(), "session", road.projection(), "flat", "palette", "slab", "checked");
        var inactive = store.new Reservation(design, store.bindReview(design), road, live::get);
        assertThrows(IOException.class, () -> inactive.acquire(key));
        var taken = store.commit(store.read(), design, TAKE, live::get, () -> {});
        var expected = store.bindReview(design);
        var claim = store.new Reservation(design, expected, road, live::get);
        var second = open().ownership(road);
        try (var held = claim.acquire(key)) {
            assertTrue(held.isOpen());
            assertThrows(IOException.class, () -> second.commit(taken, design, RELEASE, live::get, () -> {}));
            assertEquals(taken, second.read());
        }
        live.set(source("world", 1));
        assertEquals(road, live.get());
        assertThrows(IOException.class, () -> claim.acquire(key));
        live.set(road);
        second.commit(taken, design, RELEASE, live::get, () -> {});
        assertThrows(IOException.class, () -> claim.acquire(key));
        var released = store.new Reservation(design, store.bindReview(design), road, live::get);
        assertThrows(IOException.class, () -> released.acquire(key));
        assertTrue(store.read().active().isEmpty());
    }

    @Test void finalReservationReadCannotHideAnotherSessionsSave() throws Exception {
        var session = open();
        var road = source("world", 1);
        var design = BridgeRoadImport.create("A", road);
        session.commit(session.project().add(design));
        var store = session.ownership(road);
        var taken = store.commit(store.read(), design, TAKE, () -> road, () -> {});
        var other = open();
        var key = new BridgePlacementPlan.Key(session.identity().toString(), design.id(), design.revision(),
            road.world(), road.dimension(), "session", road.projection(), "flat", "palette", "slab", "checked");
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        var claim = store.new Reservation(design, store.bindReview(design), road, () -> {
            if (reads.incrementAndGet() == 2)
                assertDoesNotThrow(() -> other.commit(other.project().add(BridgeRoadImport.create("B", road))));
            return road;
        });
        assertTrue(claim.persisted());
        assertThrows(IOException.class, () -> claim.acquire(key));
        assertEquals(2, reads.get());
        assertFalse(claim.persisted());
        assertEquals(taken, store.read());
        var fresh = other.ownership(road);
        try (var held = fresh.new Reservation(design, fresh.bindReview(design), road, () -> road).acquire(key)) {
            assertTrue(held.isOpen());
        }
    }

    @Test void verificationReservationPreservesRedoAndRejectsNestedEdits() throws Exception {
        var host = ApplicationContext.getInstance().getCommandService();
        host.clear();
        try {
            var s = open();
            var road = source("world", 1);
            var d = BridgeRoadImport.create("A", road);
            s.commit(s.project().add(d));
            var store = s.ownership(road);
            var history = store.new History(host, () -> road);
            assertTrue(history.submit(d, Change.TAKE, () -> {}));
            assertTrue(host.undo());
            var before = store.read();
            var generation = host.generation();
            var index = host.getCurrentIndex();
            assertEquals("checked", BridgeRoadWindow.check(host, generation, () -> {
                assertFalse(host.editsAllowed());
                assertFalse(history.submit(d, Change.TAKE, () -> {}));
                assertFalse(host.redo());
                assertThrows(IllegalStateException.class, () ->
                    BridgeRoadWindow.check(host, generation, () -> fail("nested read")));
                return "checked";
            }));
            assertThrows(IllegalArgumentException.class, () -> BridgeRoadWindow.check(host, generation,
                () -> { throw new IllegalArgumentException("road_source"); }));
            assertTrue(host.editsAllowed());
            assertEquals(index, host.getCurrentIndex());
            assertEquals(before, store.read());
            assertTrue(host.redo());
            assertEquals(1, store.review(d).active());
            var replacement = host.peekUndoCommand();
            assertThrows(IllegalArgumentException.class, () -> BridgeRoadWindow.check(host, generation, () -> {
                host.clear();
                host.reservePlacement(replacement);
                return "stale";
            }));
            assertFalse(host.editsAllowed());
            host.releasePlacement(replacement);
            assertThrows(IllegalArgumentException.class, () ->
                BridgeRoadWindow.check(host, generation, () -> fail("expired read")));
            assertTrue(host.editsAllowed());
        } finally {
            host.clear();
        }
    }

    @Test void historyResetInsideFinalRoadReadCannotPublishOwnership() throws Exception {
        resetOnFinalRead("take");
    }

    @Test void historyResetInsideFinalRoadReadCannotPublishUndo() throws Exception {
        resetOnFinalRead("undo");
    }

    @Test void historyResetInsideFinalRoadReadCannotPublishRedo() throws Exception {
        resetOnFinalRead("redo");
    }

    private void resetOnFinalRead(String operation) throws Exception {
        var host = ApplicationContext.getInstance().getCommandService();
        host.clear();
        try {
            var s = open();
            var road = source("world", 1);
            var d = BridgeRoadImport.create("A", road);
            s.commit(s.project().add(d));
            var store = s.ownership(road);
            var armed = new java.util.concurrent.atomic.AtomicBoolean();
            var staged = new java.util.concurrent.atomic.AtomicBoolean();
            var reads = new java.util.concurrent.atomic.AtomicInteger();
            var history = store.new History(host, () -> {
                if (staged.get() && reads.incrementAndGet() == 2) host.clear();
                return road;
            });
            BridgeOwnership.BeforePublish stage = () -> staged.set(armed.get());
            if (!operation.equals("take")) assertTrue(history.submit(d, Change.TAKE, stage));
            if (operation.equals("redo")) assertTrue(host.undo());
            var before = store.read();
            armed.set(true);
            switch (operation) {
                case "take" -> assertFalse(history.submit(d, Change.TAKE, stage));
                case "undo" -> assertFalse(host.undo());
                case "redo" -> assertFalse(host.redo());
                default -> fail(operation);
            }
            assertEquals(2, reads.get());
            assertEquals(before, store.read());
            assertEquals(0, host.size());
            assertTrue(host.editsAllowed());
            var fresh = store.new History(host, () -> road);
            var action = before.active().isEmpty() ? Change.TAKE : Change.RELEASE;
            assertTrue(fresh.submit(d, action, () -> {}));
            assertTrue(host.undo());
            assertEquals(before.active(), store.read().active());
        } finally {
            host.clear();
        }
    }

    @Test void historyResetDuringStagingAbortsAndReleasesReservation() throws Exception {
        var host = ApplicationContext.getInstance().getCommandService();
        host.clear();
        try {
            var s = open();
            var road = source("world", 1);
            var d = BridgeRoadImport.create("A", road);
            s.commit(s.project().add(d));
            var store = s.ownership(road);
            var before = store.read();
            var history = store.new History(host, () -> road);
            assertFalse(history.submit(d, Change.TAKE, () -> {
                assertFalse(host.editsAllowed());
                assertFalse(history.submit(d, Change.TAKE, () -> {}));
                host.clear();
            }));
            assertEquals(before, store.read());
            assertEquals(0, host.size());
            assertTrue(host.editsAllowed());
            assertFalse(history.submit(d, Change.TAKE, () -> {}));
            var fresh = store.new History(host, () -> road);
            assertTrue(fresh.submit(d, Change.TAKE, () -> {}));
            assertEquals(1, host.size());
            assertEquals(1, store.review(d).active());
        } finally {
            host.clear();
        }
    }

    @Test void hostReplaysMultipleClaimsAndRefusesExternalPublication() throws Exception {
        var host = ApplicationContext.getInstance().getCommandService();
        host.clear();
        try {
            var s = open();
            var road = source("world", 1);
            var a = BridgeRoadImport.create("A", road.slice(0, 30));
            var b = BridgeRoadImport.create("B", road.slice(30, 60));
            s.commit(s.project().add(a).add(b));
            var store = s.ownership(road);
            var history = store.new History(host, () -> road);
            assertTrue(history.submit(a, Change.TAKE, () -> {}));
            assertTrue(history.submit(b, Change.TAKE, () -> {}));
            assertEquals(2, host.size());
            assertTrue(host.undo());
            assertEquals(1, store.review(a).active());
            assertTrue(host.undo());
            assertTrue(store.read().active().isEmpty());
            assertTrue(host.redo());
            assertTrue(host.redo());
            assertEquals(2, open().ownership(road).read().active().size());
            var other = open().ownership(road);
            var external = other.commit(other.read(), a, RELEASE, () -> road, () -> {});
            int index = host.getCurrentIndex();
            assertFalse(host.undo());
            assertEquals(index, host.getCurrentIndex());
            assertEquals(external, store.read());
            host.clear();
            assertFalse(history.submit(b, Change.RELEASE, () -> {}));
        } finally {
            host.clear();
        }
    }

    @Test void relinkIsOneHistoryStepAndOneAtomicPublication() throws Exception {
        var host = ApplicationContext.getInstance().getCommandService();
        host.clear();
        try {
            var s = open();
            var original = source("world", 1);
            var d = BridgeRoadImport.create("A", original.slice(0, 30));
            s.commit(s.project().add(d));
            var store = s.ownership(original);
            var before = store.commit(store.read(), d, TAKE, () -> original, () -> {});
            var updated = source("world", 2);
            var synced = BridgeRoadImport.resync(d, updated);
            s.commit(s.project().replace(synced));
            assertTrue(store.review(synced).stale());
            var history = store.new History(host, () -> updated);
            assertFalse(history.submit(synced, Change.RELINK, () -> { throw new IOException("disk"); }));
            assertEquals(0, host.size());
            assertEquals(before, store.read());
            assertTrue(history.submit(synced, Change.RELINK, () -> {}));
            assertEquals(1, host.size());
            assertEquals(3, store.read().events().size());
            assertEquals(1, store.review(synced).active());
            assertTrue(host.undo());
            assertTrue(store.review(synced).stale());
            assertEquals(before.active(), store.read().active());
            assertTrue(host.redo());
            assertEquals(1, store.review(synced).active());
            assertTrue(history.submit(synced, Change.RELEASE, () -> {}));
            assertTrue(store.read().active().isEmpty());
            assertTrue(host.undo());
            assertTrue(host.undo());
            assertTrue(history.submit(synced, Change.RELEASE, () -> {}));
            assertFalse(host.canRedo());
            assertTrue(open().ownership(updated).read().active().isEmpty());
            assertEquals(s.project(), open().project());
        } finally {
            host.clear();
        }
    }

    @Test void refusedReplayPreservesPointerAndDataOnFailureOrRecapture() throws Exception {
        var host = ApplicationContext.getInstance().getCommandService();
        host.clear();
        try {
            var s = open();
            var live = new AtomicReference<>(source("world", 1));
            var d = BridgeRoadImport.create("A", live.get());
            s.commit(s.project().add(d));
            var store = s.ownership(live.get());
            var history = store.new History(host, live::get);
            var fail = new java.util.concurrent.atomic.AtomicBoolean();
            assertTrue(history.submit(d, Change.TAKE, () -> {
                if (fail.get()) throw new IOException("save failed");
            }));
            var active = store.read();
            int index = host.getCurrentIndex();
            fail.set(true);
            assertFalse(host.undo());
            assertEquals(index, host.getCurrentIndex());
            assertEquals(active, store.read());
            fail.set(false);
            assertTrue(host.undo());
            var released = store.read();
            live.set(source("world", 1));
            assertFalse(host.redo());
            assertEquals(index - 1, host.getCurrentIndex());
            assertEquals(released, store.read());
        } finally {
            host.clear();
        }
    }

    @Test void serializesCompetingClaimsPreservesAdjacentAndRecordsRelease() throws Exception {
        var s = open();
        var road = source("world", 1);
        var first = BridgeRoadImport.create("first", road.slice(5, 35));
        var other = BridgeRoadImport.create("other", road.slice(34, 50));
        var adjacent = BridgeRoadImport.create("touch", road.slice(35, 70));
        s.commit(s.project().add(first).add(other).add(adjacent));
        var store = s.ownership(road);
        var empty = store.read();
        var claimed = store.commit(empty, first, TAKE, () -> road, () -> {});
        assertEquals(claimed, open().ownership(road).read());
        assertEquals(1, store.review(other).competing());
        assertEquals(0, store.review(adjacent).competing());
        assertThrows(IOException.class, () -> store.commit(empty, adjacent, TAKE, () -> road, () -> {}));
        assertThrows(IllegalArgumentException.class, () -> store.commit(claimed, other, TAKE, () -> road, () -> {}));
        var beforeAdjacent = store.bindReview(first);
        var both = store.commit(claimed, adjacent, TAKE, () -> road, () -> {});
        var afterAdjacent = store.bindReview(first);
        assertEquals(beforeAdjacent.summary(), afterAdjacent.summary());
        assertNotEquals(beforeAdjacent, afterAdjacent);
        assertEquals(afterAdjacent, open().ownership(road).bindReview(first));
        assertThrows(IllegalArgumentException.class, () -> store.commit(both, other, RELEASE, () -> road, () -> {}));
        var released = store.commit(both, first, RELEASE, () -> road, () -> {});
        assertEquals(1, released.active().size());
        assertTrue(released.active().containsKey(adjacent.id()));
        assertEquals(new BridgeOwnership.Review(0, 0, 1, false), open().ownership(road).review(first));
        assertTrue(s.ownership(source("world2", 1)).read().events().isEmpty());
        assertEquals(s.project(), open().project());
        var plan = BeamSectionTest.plan(first);
        assertFalse(plan.isEligibleForConstruction(plan.key(), plan.job()));
    }

    @Test void failedPublishAndReplacedPreviewLeavePriorJournalIntact() throws Exception {
        var s = open();
        var road = source("world", 1);
        var d = BridgeRoadImport.create("bridge", road);
        s.commit(s.project().add(d));
        var store = s.ownership(road);
        var initial = store.read();
        assertThrows(IOException.class, () -> store.commit(initial, d, TAKE, () -> road,
            () -> { throw new IOException("injected save failure"); }));
        assertEquals(initial, store.read());
        var active = store.commit(initial, d, TAKE, () -> road, () -> {});
        var live = new AtomicReference<>(road);
        assertThrows(IOException.class, () -> store.commit(active, d, RELEASE, live::get,
            () -> live.set(source("world", 1))));
        assertThrows(IOException.class, () -> store.commit(active, d, RELEASE, () -> source("world", 2), () -> {}));
        assertThrows(IOException.class, () -> store.commit(active, d, RELEASE, () -> road,
            () -> { throw new IOException("injected release failure"); }));
        assertEquals(active, open().ownership(road).read());
        try (var files = Files.list(dir.resolve("ownership"))) {
            assertFalse(files.anyMatch(p -> p.toString().endsWith(".tmp")));
        }
    }

    @Test void competingPublisherAndProjectReplacementFailClosed() throws Exception {
        var s = open();
        var road = source("world", 1);
        var d = BridgeRoadImport.create("bridge", road);
        s.commit(s.project().add(d));
        var store = s.ownership(road);
        var current = store.read();
        var concurrent = open();
        assertThrows(IOException.class, () -> store.commit(current, d, TAKE, () -> road, () -> {
            assertThrows(IOException.class, () -> concurrent.ownership(road).commit(current, d, TAKE, () -> road, () -> {}));
            concurrent.commit(concurrent.project().add(BridgeRoadImport.create("new", road)));
        }));
        assertEquals(current, store.read());
        var elsewhere = new BridgeSession(dir, "project", dir.resolve("b.plot").toString());
        assertThrows(IllegalArgumentException.class, () -> elsewhere.ownership(road));
        assertThrows(IllegalArgumentException.class, () -> new BridgeSession(dir, "project", null).ownership(road));
    }

    @Test void corruptJournalIsNeverSilentlyReplaced() throws Exception {
        var s = open();
        var road = source("world", 1);
        var d = BridgeRoadImport.create("bridge", road);
        s.commit(s.project().add(d));
        var store = s.ownership(road);
        var journal = store.commit(store.read(), d, TAKE, () -> road, () -> {});
        Path file;
        try (var files = Files.list(dir.resolve("ownership"))) {
            file = files.filter(p -> p.toString().endsWith(".json")).findFirst().orElseThrow();
        }
        Files.writeString(file, "{bad");
        assertThrows(IOException.class, store::read);
        assertThrows(IOException.class, () -> store.commit(journal, d, RELEASE, () -> road, () -> {}));
        assertEquals("{bad", Files.readString(file));
        Files.delete(file);
        assertThrows(IOException.class, () -> open().ownership(road).read());
    }

    @Test void editingSameSessionWhilePublishingInvalidatesClaim() throws Exception {
        var s = open();
        var road = source("world", 1);
        var d = BridgeRoadImport.create("bridge", road.slice(1, 30));
        s.commit(s.project().add(d));
        var store = s.ownership(road);
        var initial = store.read();
        assertThrows(IOException.class, () -> store.commit(initial, d, TAKE, () -> road,
            () -> s.commit(s.project().add(BridgeRoadImport.create("competitor", road.slice(5, 35))))));
        assertEquals(initial, open().ownership(road).read());
    }

    @Test void disjointClaimsCannotMixSourceRevisionsOfOneEdge() throws Exception {
        var s = open();
        var old = source("world", 1);
        var changed = source("world", 2);
        var first = BridgeRoadImport.create("first", old.slice(0, 30));
        var next = BridgeRoadImport.create("next", changed.slice(30, 60));
        s.commit(s.project().add(first).add(next));
        var store = s.ownership(old);
        var active = store.commit(store.read(), first, TAKE, () -> old, () -> {});
        assertEquals(new BridgeOwnership.Review(0, 1, 0, true), store.review(next));
        assertThrows(IllegalArgumentException.class, () -> store.commit(active, next, TAKE, () -> changed, () -> {}));
        assertEquals(active, store.read());
    }
}
