package com.plot.plugin.bridge;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.plot.plugin.bridge.BeamSectionTest.*;
import static com.plot.plugin.bridge.BridgeProject.*;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeStayTest {
    @Test void anchorsClearLanesAndSurviveReversal(@TempDir java.nio.file.Path dir) throws Exception {
        var store = new BridgeStore(dir, "stay", "stay.plot");
        var project = store.load();
        for (var id : STAY_PRESETS) for (int dz : new int[]{0, 18}) {
            var s = PRESETS.get(id);
            var d = design(s, -36, 0, 36, dz);
            project = project.add(d);
            var p = plan(d);
            assertEquals(p.writes(), plan(d.edit("reverse", d.alignment().reversed(), 64, s)).writes());
            assertTrue(p.count(Role.TOWER) > 0 && p.count(Role.STAY) > 0);
            var waves = BridgeBuild.executionWaves(p);
            if (!s.crossSection().hasRailings()) {
                assertEquals(p.count(Role.STAY), waves.getLast().size());
                assertEquals(p.count(Role.TOWER), waves.get(waves.size() - 2).size());
                for (int index : waves.getLast()) assertEquals(Role.STAY, p.roles().get(p.writes().get(index)));
            } else {
                assertTrue(p.count(Role.RAILING) > 0);
            }
            var partition = new BridgeCrossSection.Partition(d);
            p.roles().forEach((w, role) -> {
                if (w.y() >= 64 && w.y() < 68)
                    assertFalse(s.crossSection().bands().get(partition.index(w.x(), w.z())).passable());
            });
            for (int i = 2; i <= s.stay().count(); i++)
                assertTrue(s.stay().anchorHeight(i) > s.stay().anchorHeight(i - 1));
            assertThrows(IllegalArgumentException.class, () -> plan(design(s, 0, 0, 20, 0)));
        }
        store.save(project);
        assertEquals(project, store.load());
    }
}
