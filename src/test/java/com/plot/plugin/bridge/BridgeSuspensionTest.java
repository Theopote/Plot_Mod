package com.plot.plugin.bridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.plot.plugin.bridge.BeamSectionTest.*;
import static com.plot.plugin.bridge.BridgeProject.*;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeSuspensionTest {
    @Test void sharedCableAndHangerAnchors(@TempDir java.nio.file.Path dir) throws Exception {
        var store = new BridgeStore(dir, "suspension", "bridge.plot");
        var project = store.load();
        for (var id : SUSPENSION_PRESETS) for (int dz : new int[]{0, 18}) {
            var s = PRESETS.get(id);
            var d = design(s, -36, 0, 36, dz);
            project = project.add(d);
            var cable = s.stay().suspension();
            int h = s.stay().height();
            assertEquals(h, cable.elevation(0, h));
            assertEquals(h - cable.sag(), cable.elevation(.5, h));
            assertEquals(h, cable.elevation(1, h));
            var p = plan(d);
            assertEquals(p.writes(), plan(d.edit("reverse", d.alignment().reversed(), 64, s)).writes());
            var waves = BridgeBuild.executionWaves(p);
            if (!s.crossSection().hasRailings()) {
                assertEquals(p.count(Role.HANGER), waves.getLast().size());
                assertEquals(p.count(Role.MAIN_CABLE), waves.get(waves.size() - 2).size());
            } else {
                assertTrue(p.count(Role.RAILING) > 0);
            }
            if (dz == 0) assertEquals(4 * cable.anchorHeight() * cable.anchorWidth() * cable.anchorDepth(),
                p.count(Role.ANCHORAGE));
            assertTrue(p.count(Role.ANCHORAGE) >= 4 * cable.anchorHeight());
            assertTrue(p.count(Role.HANGER) > 0);
            p.roles().forEach((w, role) -> {
                if (role != Role.HANGER) return;
                for (int delta : new int[]{-1, 1})
                    assertTrue(p.writes().stream().anyMatch(other -> other.x() == w.x() && other.z() == w.z()
                        && other.y() == w.y() + delta));
            });
        }
        store.save(project);
        assertEquals(project, store.load());
    }

    @Test void invalidClearanceAndDenseHangersAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new BridgeSuspension(7, 3, 2).elevation(.5, 10));
        assertThrows(IllegalArgumentException.class, () -> new BridgeSuspension(3, 1, 2));
        assertThrows(IllegalArgumentException.class, () -> plan(design(PRESETS.get(SUSPENSION_PRESETS.getFirst()), 0, 0, 18, 0)));
    }
}
