package com.plot.plugin.bridge;

import com.plot.api.world.RoadSectionView;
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
        var both = store.commit(claimed, adjacent, TAKE, () -> road, () -> {});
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
