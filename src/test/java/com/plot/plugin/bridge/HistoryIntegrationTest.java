package com.plot.plugin.bridge;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HistoryIntegrationTest {
    @Test void constructionUndoAndRedoReserveBeforeFirstPacket(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) {
        var f = new SafetyChecks();
        f.build.withJournal(new BridgeRecovery(directory));
        var writes = BridgeBuild.writes(f.plan);
        for (int step = 0; step < 3; step++) {
            int sent = f.sends;
            if (step == 0) f.start();
            else assertTrue(step == 1 ? f.history.undo() : f.history.redo());
            assertEquals(sent, f.sends);
            var restarted = new BridgeRecovery(directory);
            assertEquals("review_writes", assertThrows(IllegalStateException.class,
                () -> restarted.check(f.plan.key(), writes)).getMessage());
            f.drain();
            assertTrue(f.sends > sent);
            assertFalse(f.build.journalFailed());
            restarted.check(f.plan.key(), writes);
        }
    }

    @Test void undoMustRecheckPositionsAlreadyRestoredBeforeDispatch() {
        var f = new SafetyChecks();
        f.start();
        f.drain();
        f.world.put(f.first, SafetyChecks.AIR);
        assertTrue(f.history.undo());
        f.queue.tickForTest();
        assertTrue(f.history.replayPending());
        assertFalse(f.history.undo());
        f.world.put(f.first, "minecraft:gold_block");
        f.drain();
        assertTrue(f.history.recoveryRequired());
        assertSame(f.build, f.history.peekUndoCommand());
        assertTrue(f.build.result().cancelled());
        assertEquals("minecraft:gold_block", f.before(f.first));
        int sent = f.sends;
        f.world.put(f.first, SafetyChecks.AIR);
        assertTrue(f.history.retryRecovery());
        f.drain();
        assertEquals(sent, f.sends);
        assertTrue(f.history.canRedo());
        assertFalse(f.history.recoveryRequired());
    }

    @Test void projectSwitchDuringRedoKeepsDetachedJournalOutOfNewHistory(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
        var app = com.plot.core.context.ApplicationContext.getInstance();
        var previous = app.getCurrentProject();
        var f = new SafetyChecks();
        var journal = new BridgeRecovery(directory);
        f.build.withJournal(journal);
        try {
            f.start();
            f.drain();
            assertTrue(f.history.undo());
            f.drain();
            assertTrue(f.history.redo());
            f.queue.tickForTest();
            assertTrue(f.history.replayPending());
            int sent = f.sends;
            var snapshot = java.util.Map.copyOf(f.world);
            app.setCurrentProject(new com.plot.core.model.Project("replacement"));
            f.project = false;
            f.drain();
            assertEquals(sent, f.sends);
            assertEquals(snapshot, f.world);
            assertEquals(0, f.history.size());
            assertTrue(f.history.editsAllowed());
            assertTrue(f.build.result().cancelled());
            assertThrows(IllegalStateException.class, f.build::redo);
            try (var files = java.nio.file.Files.list(directory)) {
                var paths = files.filter(pth -> pth.toString().endsWith(".json")).toList();
                assertEquals(1, paths.size());
                var entry = journal.read(paths.getFirst());
                assertEquals("DETACHED", entry.recoveryStatus());
                assertEquals("redo_action", entry.operationType());
                assertEquals(f.plan.key().project(), entry.projectIdentity());
                assertEquals(f.build.result().success(), entry.confirmedWrites().size());
                assertEquals(f.build.result().unconfirmedIndices().size(), entry.unconfirmedWrites().size());
                assertEquals(sent - 2 * f.plan.writes().size(),
                    entry.confirmedWrites().size() + entry.unconfirmedWrites().size());
            }
        } finally {
            app.setCurrentProject(previous);
        }
    }

    @Test void b133_redoBranch() throws Exception { new HistoryChecks().redoBranch(); }
    @Test void b134_undoBranch() throws Exception { new HistoryChecks().undoBranch(); }
    @Test void b135_jump() throws Exception { new HistoryChecks().jump(); }
    @Test void b136_jumpFailure() throws Exception { new HistoryChecks().jumpFailure(); }
    @Test void b137_layers() throws Exception { new HistoryChecks().layers(); }
    @Test void b138_legacy() throws Exception { new HistoryChecks().legacy(); }
    @Test void b139_reservation() throws Exception { new HistoryChecks().reservation(); }
    @Test void b140_switchOwner() throws Exception { new HistoryChecks().switchOwner(); }
    @Test void b141_journal() throws Exception { new HistoryChecks().journal(); }
    @Test void b142_overlap() throws Exception { new HistoryChecks().overlap(); }
    @Test void b143_disable() throws Exception { new HistoryChecks().disable(); }
    @Test void b144_clean() throws Exception { new HistoryChecks().clean(); }
}
