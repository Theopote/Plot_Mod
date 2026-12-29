package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeSupports.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.plot.plugin.bridge.BeamSectionTest.*;
import static com.plot.plugin.bridge.BridgeProject.*;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeArchTest {
    @Test void curvesMatchIndependentReference() {
        for (var id : ARCH_PRESETS) {
            var arch = PRESETS.get(id).arch();
            int rise = arch.rise();
            assertEquals(0, arch.height(0, 32));
            assertEquals(rise, arch.height(16, 32), 1e-9);
            for (int i = 0; i <= 320; i++) {
                double x = i / 10.0 - 16;
                double r = (256.0 + rise * rise) / (2.0 * rise);
                double y = switch (arch.shape()) {
                    case CIRCULAR -> rise - r + Math.sqrt(r * r - x * x);
                    case PARABOLA -> rise * (1 - x * x / 256);
                    case SEMI_ELLIPSE -> rise * Math.sqrt(1 - x * x / 256);
                };
                assertEquals(y, arch.height(i / 10.0, 32), 1e-8);
            }
        }
    }

    @Test void ribsAreConnectedAndOpeningsRemainClear(@TempDir java.nio.file.Path dir) throws Exception {
        var store = new BridgeStore(dir, "arches", "arches.plot");
        var project = store.load();
        for (var id : ARCH_PRESETS) for (int dz : new int[]{0, 12}) {
            var d = design(PRESETS.get(id), -18, -6, 18, -6 + dz);
            project = project.add(d);
            var p = plan(d);
            assertEquals(p.writes(), plan(d.edit("reverse", d.alignment().reversed(), 64, d.section())).writes());
            assertTrue(p.count(Role.ARCH_LINK) > 0);
            if (d.section().abutment() != null) assertTrue(p.count(Role.ABUTMENT_BODY) > 0);
            var ring = new HashSet<List<Integer>>();
            p.roles().forEach((w, role) -> {
                if (role == Role.ARCH_RING) ring.add(List.of(w.x(), w.y(), w.z()));
                if (d.section().spanCount() == 1 && Math.abs(w.x()) <= 2) assertTrue(w.y() > 55);
                if (d.section().arch().through() && dz == 0 && w.y() >= 64)
                    assertTrue(Math.abs(w.z() + 6) >= 4);
            });
            int components = 0;
            while (!ring.isEmpty()) {
                var queue = new ArrayDeque<List<Integer>>();
                queue.add(ring.iterator().next());
                components++;
                while (!queue.isEmpty()) {
                    var c = queue.remove();
                    if (!ring.remove(c)) continue;
                    for (int axis = 0; axis < 3; axis++) for (int delta : new int[]{-1, 1}) {
                        var next = new ArrayList<>(c);
                        next.set(axis, next.get(axis) + delta);
                        queue.add(next);
                    }
                }
            }
            int minComp = d.section().arch().paired() ? 2 : 1;
            int maxComp = d.section().spanCount() * minComp;
            assertTrue(components >= minComp && components <= maxComp);
        }
        store.save(project);
        assertEquals(project, store.load());
    }

    @Test void invalidScalePathGroundAndHeadroomFailClosed() {
        var s = PRESETS.get(THROUGH_ARCH);
        assertThrows(IllegalArgumentException.class, () -> plan(design(s, 0, 0, 8, 0)));
        var d = design(s, 0, 0, 36, 0);
        assertThrows(IllegalArgumentException.class, () -> plan(d.edit("grade", d.alignment(), 64, s,
            new BridgeProfile(65, List.of()))));
        var site = new ApproachChecks.LandSite();
        site.overlay = (c, y) -> c.equals(new Cell(16, 0)) && y == 65 ? Sample.of(Kind.PROTECTED, "minecraft:stone") : null;
        assertEquals("arch_clearance", assertThrows(Problem.class, () ->
            BridgePlanner.plan(d, SlabChecks.key(d), SlabChecks.JOB, site)).getMessage());
        site.overlay = (c, y) -> null;
        var p = BridgePlanner.plan(d, SlabChecks.key(d), SlabChecks.JOB, site);
        site.height = c -> c.equals(new Cell(0, 0)) ? 47 : 48;
        assertFalse(p.terrain().groundIntact(site));
    }
}
