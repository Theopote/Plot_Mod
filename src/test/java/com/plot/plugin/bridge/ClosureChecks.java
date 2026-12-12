package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeSession.Identity;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static com.plot.plugin.bridge.BridgeCoordinator.Reason.*;
import static com.plot.plugin.bridge.BridgeSession.Failure.*;

/** BH-01..04. Also executable with a local JDK when the Gradle distribution is unavailable. */
final class ClosureChecks {
    private static final String ID = UUID.randomUUID().toString();
    private static final Identity A = new Identity(ID, "plot-a.json");
    private static final Identity B = new Identity(ID, "plot-b.json");
    private static final BridgeProject ONE = BridgeProject.empty().add(BridgeProject.Design.draft("一"));
    private static final BridgeProject TWO = BridgeProject.empty().add(BridgeProject.Design.draft("二"));

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    static void disabledSaveAs(Path dir) throws IOException {
        var c = new BridgeCoordinator(dir);
        c.open(A, ENABLE);
        c.active().commit(ONE);
        c.detach();
        c.open(B, ENABLE);
        check(c.active().project().equals(BridgeProject.empty()));
        c.detach();
        c.open(B, ENABLE, A);
        check(c.active().project().equals(ONE));
        c.active().commit(TWO);
        c.detach();
        c.open(B, ENABLE, A);
        check(c.active().project().equals(TWO));
        check(new BridgeSession(dir, A).project().equals(ONE));
        c.open(new Identity(ID, "plot-c.json"), LOAD);
        check(c.canImport());
        c.importFrom(A.path());
        check(c.active().project().equals(ONE) && !c.canImport());
        Path original = new BridgeStore(dir, A).file();
        String valid = Files.readString(original);
        Files.writeString(original, "{");
        c.open(new Identity(ID, "plot-d.json"), ENABLE, A);
        check(c.stale() && c.failure() == MIGRATION_FAILED && c.active() == null);
        Files.writeString(original, valid);
        c.useLatest();
        check(c.active().project().equals(ONE) && c.failure() == null);
        c.open(new Identity(UUID.randomUUID().toString(), B.path()), ENABLE, A);
        check(c.active().project().bridges().isEmpty());
    }

    static void reload(Path dir) throws IOException {
        var c = new BridgeCoordinator(dir);
        c.open(A, ENABLE);
        c.active().commit(ONE);
        var first = c.active();
        new BridgeSession(dir, A).commit(TWO);
        c.open(A, CONTEXT);
        check(c.active() == first);
        c.open(A, LOAD);
        check(c.active() != first && c.active().project().equals(TWO));
        Path file = new BridgeStore(dir, A).file();
        Files.writeString(file, "{");
        c.open(A, LOAD);
        check(c.active() == null && c.failure() == LOAD_FAILED);
        Files.writeString(file, Files.readString(file.resolveSibling(file.getFileName() + ".bak")));
        c.open(A, LOAD);
        check(c.active().project().equals(ONE) && c.cause() == null);
    }

    static void staleSource(Path dir) throws IOException {
        var c = new BridgeCoordinator(dir);
        c.open(A, ENABLE);
        c.active().commit(ONE);
        Path file = new BridgeStore(dir, B).file();
        Path blocker = Files.createDirectory(file.resolveSibling(file.getFileName() + ".tmp"));
        c.open(B, SAVE, A);
        check(c.failure() == MIGRATION_FAILED);
        c.open(A, LOAD);
        c.active().commit(TWO);
        Files.delete(blocker);
        c.open(B, LOAD);
        c.retry();
        check(c.stale() && A.equals(c.pendingSource()) && Files.notExists(file));
        c.useLatest();
        check(c.active().project().equals(TWO) && c.pendingSource() == null && c.cause() == null);
        c.open(A, LOAD);
        c.active().commit(ONE);
        c.open(B, SAVE, A);
        check(c.failure() == MIGRATION_FAILED);
        c.useLatest();
        check(c.failure() == MIGRATION_FAILED && new BridgeSession(dir, B).project().equals(TWO));
        c.cancelMigration();
        check(c.pendingSource() == null && c.active().project().equals(TWO));
        c.open(B, LOAD);
        check(c.failure() == null && c.active().project().equals(TWO));
        check(new BridgeSession(dir, A).project().equals(ONE));
    }

    static void recovery(Path dir) throws IOException {
        var c = new BridgeCoordinator(dir);
        c.open(A, ENABLE);
        c.active().commit(ONE);
        Path file = new BridgeStore(dir, A).file();
        String original = Files.readString(file);
        Files.writeString(file, "external");
        try {
            c.active().commit(TWO);
            throw new AssertionError();
        } catch (IOException expected) {
            check(c.failure() == SAVE_FAILED && c.active().project().equals(ONE));
        }
        c.open(A, SAVE);
        check(c.failure() == SAVE_FAILED && c.cause() != null);
        Files.writeString(file, original);
        c.retry();
        check(c.failure() == null && c.cause() == null && c.active().failure() == null);
        Files.writeString(file, "external again");
        c.open(A, SAVE);
        check(c.failure() == SAVE_FAILED);
        Files.writeString(file, original);
        c.active().commit(TWO);
        check(c.failure() == null && c.cause() == null);
        check(new BridgeSession(dir, A).project().equals(TWO));
    }

    public static void main(String[] args) throws Exception {
        disabledSaveAs(Files.createTempDirectory("bh01"));
        reload(Files.createTempDirectory("bh02"));
        staleSource(Files.createTempDirectory("bh03"));
        recovery(Files.createTempDirectory("bh04"));
        System.out.println("BH-01..04 passed");
    }
}
