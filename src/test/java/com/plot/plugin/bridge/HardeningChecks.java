package com.plot.plugin.bridge;

import com.plot.infrastructure.event.EventBus;
import com.plot.infrastructure.event.project.ProjectLoadedEvent;
import com.plot.infrastructure.event.project.ProjectSavedEvent;
import com.plot.plugin.bridge.BridgePlacementPlan.*;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSession.Identity;
import java.io.IOException;
import static com.plot.plugin.bridge.BridgeCoordinator.Reason.*;
import java.nio.file.*;
import java.util.*;
import static com.plot.plugin.bridge.BridgeSession.Failure.*;

final class HardeningChecks {
    private static final String ID = UUID.randomUUID().toString();
    private static final String OTHER = UUID.randomUUID().toString();
    private static final Identity DRAFT = new Identity(ID, null);
    private static final Identity A = new Identity(ID, "projects/A.json");
    private static final Identity B = new Identity(ID, "projects/B.json");
    private static final BridgeProject ONE = BridgeProject.empty().add(Design.draft("桥一"));
    private static final BridgeProject TWO = BridgeProject.empty().add(Design.draft("桥二"));

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    private static void reject(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected rejection");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage() != null);
        }
    }

    static void recovery(Path dir) throws IOException {
        var c = new BridgeCoordinator(dir);
        c.open(DRAFT, CONTEXT);
        c.active().commit(ONE);
        c.open(new Identity(OTHER, ""), CONTEXT);
        check(c.active().project().bridges().isEmpty());
        c.active().commit(TWO);
        c.open(DRAFT, CONTEXT);
        check(c.active().project().equals(ONE));
        c.detach();
        // First host save while disabled. Even a fresh instance must recover the original UUID.
        c = new BridgeCoordinator(dir);
        c.open(A, CONTEXT);
        check(c.active().project().equals(ONE) && !c.active().temporary());
        check(Files.notExists(new BridgeStore(dir, DRAFT).file()));
        var prior = c.active();
        c.open(new Identity(ID, "projects/sub/.././A.json"), SAVE);
        check(c.active() == prior);
        c.open(new Identity(OTHER, A.path()), CONTEXT);
        check(c.active().project().equals(TWO));
        c.open(A, CONTEXT);
        check(c.active().project().equals(ONE));
    }

    static void transactions(Path dir) throws IOException {
        var c = new BridgeCoordinator(dir);
        c.open(DRAFT, CONTEXT);
        c.active().commit(ONE);
        Path target = new BridgeStore(dir, A).file();
        Path obstruction = Files.createDirectory(target.resolveSibling(target.getFileName() + ".tmp"));
        c.open(A, SAVE);
        check(c.active() == null && c.failure() == MIGRATION_FAILED);
        check(new BridgeSession(dir, DRAFT).project().equals(ONE));
        check(Files.isDirectory(obstruction));
        Files.delete(obstruction);
        c.retry();
        check(c.active().project().equals(ONE) && c.failure() == null);

        var conflict = new BridgeSession(dir, B);
        conflict.commit(TWO);
        Path dest = new BridgeStore(dir, B).file();
        String original = Files.readString(dest);
        c.open(B, SAVE, A);
        check(c.failure() == MIGRATION_FAILED && c.active() == null);
        c.detach();
        c.open(B, CONTEXT);
        c.retry();
        check(c.failure() == MIGRATION_FAILED && Files.readString(dest).equals(original));
        check(new BridgeSession(dir, A).project().equals(ONE));
        Files.move(dest, dir.resolve("conflict-preserved.json"));
        obstruction = Files.createDirectory(dest.resolveSibling(dest.getFileName() + ".tmp"));
        c.retry();
        check(c.failure() == MIGRATION_FAILED && Files.notExists(dest));
        check(Files.isDirectory(obstruction));
        Files.delete(obstruction);
        c.retry();
        check(c.active().project().equals(ONE) && c.active().identity().equals(B));
        c.active().commit(TWO);
        check(new BridgeSession(dir, A).project().equals(ONE));
        check(new BridgeSession(dir, B).project().equals(TWO));
    }

    static void storage(Path dir) throws IOException {
        var c = new BridgeCoordinator(dir);
        c.open(A, CONTEXT);
        c.active().commit(ONE);
        Path file = new BridgeStore(dir, A).file();
        String original = Files.readString(file);
        Files.writeString(file, "external");
        try {
            c.active().commit(TWO);
            throw new AssertionError("Unexpected write");
        } catch (IOException expected) {
            check(c.failure() == SAVE_FAILED && c.active().project().equals(ONE));
        }
        c.open(A, SAVE);
        c.retry();
        check(c.failure() == SAVE_FAILED && Files.readString(file).equals("external"));
        c.detach();
        c.open(A, CONTEXT);
        check(c.failure() == LOAD_FAILED && c.active() == null);
        Files.writeString(file, "{\"schemaVersion\":2,\"schemaVersion\":1,\"bridges\":[]}");
        c.retry();
        check(c.failure() == LOAD_FAILED && c.active() == null);
        Files.writeString(file, original);
        c.retry();
        c.active().commit(TWO);
        check(Files.readString(file.resolveSibling(file.getFileName() + ".bak")).equals(original));
        check(c.failure() == null);
    }

    static void lifecycle() {
        var bus = EventBus.getInstance();
        var seen = new ArrayList<BridgeProjectEvents.Change>();
        var events = new BridgeProjectEvents(bus, seen::add);
        Object before = new Object();
        // Restart during synchronous publication. The old listener is still in the bus snapshot.
        bus.subscribe(before, ProjectLoadedEvent.class, e -> {
            events.close();
            events.start();
        });
        try (events) {
            events.start();
            bus.publish(new ProjectLoadedEvent(ID, A.path()));
            check(seen.isEmpty());
            bus.unsubscribeOwner(before);
            bus.publish(new ProjectSavedEvent(OTHER, B.path()));
            check(seen.equals(List.of(new BridgeProjectEvents.Change(OTHER, B.path(), BridgeProjectEvents.Kind.SAVE))));
        } finally {
            bus.unsubscribeOwner(before);
        }
    }

    static void contracts() {
        var d = ONE.bridges().getFirst();
        var m = d.section().materials();
        reject(() -> new Section(Structure.BEAM_SLAB, Integer.MAX_VALUE, 1, 1, m));
        reject(() -> new Section(Structure.BEAM_SLAB, 1, Double.MAX_VALUE, 1, m));
        reject(() -> new Section(Structure.BEAM_SLAB, 1, 1, 257, m));
        reject(() -> new Alignment(Space.WORLD_XZ, 0, 0, 65537, 0));
        reject(() -> d.edit("x", new Alignment(Space.WORLD_XZ, 0, 0, 60000, 0), 64,
                new Section(Structure.BEAM_SLAB, 2, 100, 10, m)));
        reject(() -> Design.draft("桥".repeat(171)));
        check(Design.draft("桥".repeat(170)).name().length() == 170);
        var key = new Key(ID, d.id(), 1, "w", "d", "s", "p", "t", "m", "a", "b");
        var job = UUID.randomUUID();
        var x = List.of(new Write(0, 0, 0, "minecraft:oak_slab[type=top,waterlogged=false]"));
        var y = List.of(new Write(0, 0, 0, "minecraft:oak_slab[waterlogged=false,type=top]"));
        var plan = new BridgePlacementPlan(key, job, x, List.of());
        check(!plan.isUsableFor(key, job));
        check(x.equals(y) && plan.writeHash().equals(new BridgePlacementPlan(key, job, y, List.of()).writeHash()));
        for (Diagnostic error : Diagnostic.values()) {
            check(!new BridgePlacementPlan(key, job, x, List.of(error), MaterialStatus.VERIFIED).isUsableFor(key, job));
        }
        check(new Write(1, 2, 3, "custom:unknown").state().equals("custom:unknown"));
    }

    public static void main(String[] args) throws Exception {
        recovery(Files.createTempDirectory("bridge-recovery"));
        transactions(Files.createTempDirectory("bridge-migration"));
        storage(Files.createTempDirectory("bridge-storage"));
        lifecycle();
        contracts();
        System.out.println("5 hardening check groups passed");
    }
}
