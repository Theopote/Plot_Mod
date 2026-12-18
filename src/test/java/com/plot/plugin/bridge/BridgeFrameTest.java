package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeSupports.Cell;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.plot.plugin.bridge.BeamSectionTest.*;
import static com.plot.plugin.bridge.BridgeProject.*;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeFrameTest {
    @Test void haunchesHaveSmoothEndpoints() {
        var f = PRESETS.get(V_FRAME).frame();
        assertEquals(f.maximum(), f.depthAt(0));
        assertEquals(f.minimum(), f.depthAt(f.transition()));
        assertEquals(f.minimum(), f.depthAt(1000));
        assertEquals(2, f.depthAt(3));
        for (int i = 0; i < 60; i++) assertTrue(f.depthAt(i / 10.0) >= f.depthAt((i + 1) / 10.0));
    }

    @Test void legsMeetBothCapAndGirderAcrossEntireInterfaces(@TempDir java.nio.file.Path dir) throws Exception {
        var store = new BridgeStore(dir, "frames", "frame.plot");
        var project = store.load();
        for (String id : FRAME_PRESETS) for (int dz : new int[]{0, 12}) {
            var d = design(PRESETS.get(id), -18, -6, 18, -6 + dz);
            project = project.add(d);
            var p = plan(d);
            assertEquals(p.writes(), plan(d.edit("reverse", d.alignment().reversed(), 64, d.section())).writes());
            var levels = BridgePlanner.BeamLevels.of(d);
            var base = new HashSet<Cell>();
            var top = new HashSet<Cell>();
            var undersides = new HashMap<Cell, Integer>();
            p.roles().forEach((w, role) -> {
                var c = new Cell(w.x(), w.z());
                if (role == Role.MAIN_GIRDER) undersides.merge(c, w.y(), Math::min);
                if (role == Role.FRAME_LEG) {
                    if (w.y() == levels.bearingY()) base.add(c);
                    if (w.y() == levels.bearingY() + 5) top.add(c);
                }
            });
            assertTrue(p.terrain().layout().stations().getFirst().cap().containsAll(base));
            assertFalse(base.isEmpty());
            assertFalse(top.isEmpty());
            for (var cell : top) assertTrue(p.writes().stream().anyMatch(w ->
                w.x() == cell.x() && w.z() == cell.z() && w.y() == undersides.get(cell) - 1
                && p.roles().get(w) == Role.FRAME_LEG));
            if (id.equals(V_FRAME)) assertTrue(top.size() > base.size());
            if (id.equals(PORTAL_FRAME)) assertEquals(base, top);
            assertTrue(undersides.containsValue(59));
            assertTrue(undersides.containsValue(61));
            BridgeSupports.assertWaveCover(p.writes().size(), BridgeSupports.waves(p));
        }
        store.save(project);
        assertEquals(project, store.load());
    }

    @Test void incompatibleFrameCannotBecomeAnOrdinaryBeam() {
        var s = PRESETS.get(V_FRAME);
        assertThrows(IllegalArgumentException.class, () -> plan(design(s, 0, 0, 20, 0)));
        assertThrows(IllegalArgumentException.class, () -> plan(Design.draft("curve")
            .edit("curve", BridgeCurveTest.bend(12), 64, s)));
    }
}
