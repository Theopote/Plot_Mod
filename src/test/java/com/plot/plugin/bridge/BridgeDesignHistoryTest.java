package com.plot.plugin.bridge;

import com.plot.api.world.RoadSectionView;
import com.plot.core.context.ApplicationContext;
import com.plot.core.context.PluginContext;
import com.plot.plugin.bridge.BridgeProject.Design;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeDesignHistoryTest {
    @TempDir Path dir;
    private BridgeSession session;
    private BridgePanel panel;

    private void open(Design design) throws Exception {
        session = new BridgeSession(dir, "p", dir.resolve("p.plot").toString());
        session.commit(session.project().add(design));
        panel = new BridgePanel(session, PluginContext.from(ApplicationContext.getInstance()));
    }

    private Design current() { return session.project().bridges().getFirst(); }

    private void rename(String name) {
        panel.edit(() -> current().edit(name, current().alignment(), current().elevation(), current().section()));
    }

    private RoadSectionView road(int y, long revision) {
        return new RoadSectionView("p", dir.resolve("p.plot").toString(), "world", "dim", "projection",
            "road", "edge", revision, 0, 0, 80, 0, y, 7, 0, 80,
            new RoadSectionView.Bands(0, 0, 0, 0, 0, "stone"), List.of());
    }

    @Test void undoSyncRestoresTheMatchingSourceAndKeepsRevisionMonotonic() throws Exception {
        var original = BridgeRoadImport.create("bridge", road(63, 1).slice(10, 50));
        open(original);
        panel.edit(() -> BridgeRoadImport.resync(original, road(68, 2)));
        var synced = current();
        assertEquals(69, synced.elevation());
        assertTrue(panel.undoDesign());
        assertEquals(original.source(), current().source());
        assertEquals(original.elevation(), current().elevation());
        assertEquals(synced.revision() + 1, current().revision());
        assertTrue(BeamSectionTest.plan(current()).importOnly());
        assertTrue(panel.redoDesign());
        assertEquals(synced.source(), current().source());
        assertEquals(synced.elevation(), current().elevation());
        assertEquals(synced.revision() + 2, current().revision());
        assertEquals(session.project(), new BridgeSession(dir, "p", dir.resolve("p.plot").toString()).project());
    }

    @Test void failedSaveDoesNotConsumeUndoOrRedoOrDiscardTheRedoBranch() throws Exception {
        open(Design.draft("A"));
        rename("B");
        var file = new BridgeStore(dir, session.identity()).file();
        var savedB = Files.readString(file);
        Files.writeString(file, "external");
        assertFalse(panel.undoDesign());
        assertTrue(panel.canUndoDesign());
        assertFalse(panel.canRedoDesign());
        assertEquals("B", current().name());
        assertEquals("external", Files.readString(file));
        Files.writeString(file, savedB);
        assertTrue(panel.undoDesign());
        var savedA = Files.readString(file);
        Files.writeString(file, "external");
        rename("C");
        assertFalse(panel.redoDesign());
        assertTrue(panel.canRedoDesign());
        assertFalse(panel.canUndoDesign());
        assertEquals("A", current().name());
        Files.writeString(file, savedA);
        assertTrue(panel.redoDesign());
        assertEquals("B", current().name());
        assertTrue(panel.undoDesign());
        rename("D");
        assertFalse(panel.canRedoDesign());
    }

    @Test void pendingWorldPlacementBlocksDesignEditsAndReplay() throws Exception {
        var fixture = new SafetyChecks();
        open(Design.draft("A"));
        rename("B");
        fixture.history.reservePlacement(fixture.build);
        try {
            rename("C");
            assertFalse(panel.undoDesign());
            assertEquals("B", current().name());
            assertFalse(fixture.history.editsAllowed());
        } finally {
            fixture.history.releasePlacement(fixture.build);
        }
        assertTrue(panel.undoDesign());
        assertEquals("A", current().name());
        assertEquals(0, fixture.history.size());
    }

    @Test void boundedHistoryCannotOverwriteAReplacementDesign() throws Exception {
        open(Design.draft("0"));
        for (int i = 1; i <= 41; i++) rename(Integer.toString(i));
        for (int i = 40; i >= 1; i--) {
            assertTrue(panel.undoDesign());
            assertEquals(Integer.toString(i), current().name());
        }
        assertFalse(panel.canUndoDesign());
        assertTrue(panel.canRedoDesign());
        var replacement = current().edit("external", current().alignment(), current().elevation(), current().section());
        session.commit(session.project().replace(replacement));
        assertFalse(panel.redoDesign());
        assertEquals(replacement, current());
    }
}
