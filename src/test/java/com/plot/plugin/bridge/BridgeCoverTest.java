package com.plot.plugin.bridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.plot.plugin.bridge.BeamSectionTest.*;
import static com.plot.plugin.bridge.BridgeProject.*;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeCoverTest {
    @Test void continuousRoofClearPassageAndSeparateWaves(@TempDir java.nio.file.Path dir) throws Exception {
        var store = new BridgeStore(dir, "cover", "cover.plot");
        var project = store.load();
        for (var id : COVER_PRESETS) for (int dz : new int[]{0, 12}) {
            var s = PRESETS.get(id);
            var d = design(s, -16, 0, 16, dz);
            project = project.add(d);
            var p = plan(d);
            assertEquals(p.writes(), plan(d.edit("reverse", d.alignment().reversed(), 64, s)).writes());
            assertTrue(p.count(Role.ROOF) >= p.count(Role.DECK_SURFACE));
            assertTrue(p.count(Role.COVER_POST) > 0);
            var waves = BridgeBuild.executionWaves(p);
            assertEquals(p.count(Role.ROOF), waves.getLast().size());
            assertEquals(p.count(Role.COVER_POST), waves.get(waves.size() - 2).size());
            if (dz == 0) for (var w : p.writes()) if (Math.abs(w.z()) <= 2)
                assertFalse(w.y() >= 64 && w.y() < 68);
            assertThrows(IllegalArgumentException.class, () -> plan(d.edit("curve", BridgeCurveTest.bend(12), 64, s)));
        }
        store.save(project);
        assertEquals(project, store.load());
    }
}
