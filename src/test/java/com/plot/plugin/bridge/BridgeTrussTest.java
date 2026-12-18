package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeTruss.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.plot.plugin.bridge.BeamSectionTest.*;
import static com.plot.plugin.bridge.BridgeProject.*;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeTrussTest {
    @Test void graphIdentitiesAndWebDirections() {
        for (var id : TRUSS_PRESETS) {
            var t = PRESETS.get(id).truss();
            var graph = t.graph(2);
            assertEquals(graph, t.graph(2));
            assertEquals(52, new HashSet<>(graph.nodes()).size());
            var seen = new HashSet<Set<Node>>();
            var golden = new StringBuilder();
            for (var edge : graph.edges()) {
                assertTrue(graph.nodes().containsAll(List.of(edge.a(), edge.b())));
                assertTrue(seen.add(Set.of(edge.a(), edge.b())));
                if (edge.part() == Part.DIAGONAL && edge.a().side() == 1 && edge.a().index() < 6)
                    golden.append(edge.a().high() ? "-" : "+");
            }
            assertEquals(switch (t.pattern()) {
                case WARREN -> "+-+-+-";
                case PRATT -> "---+++";
                case HOWE -> "+++---";
            }, golden.toString());
        }
    }

    @Test void lineIsMinimalFaceConnectedAndReversible() {
        var random = new Random(12345);
        for (int i = 0; i < 100; i++) {
            var a = new BridgeRod(0, 0, 0);
            var b = new BridgeRod(random.nextInt(81)-40, random.nextInt(41)-20, random.nextInt(81)-40);
            var cells = new ArrayList<BridgeRod>();
            var reverse = new ArrayList<BridgeRod>();
            BridgeRod.trace(a, b, cells::add);
            BridgeRod.trace(b, a, reverse::add);
            assertEquals(cells, reverse);
            assertEquals(1 + Math.abs(b.x()) + Math.abs(b.y()) + Math.abs(b.z()), cells.size());
            for (int j = 1; j < cells.size(); j++) {
                var p = cells.get(j - 1);
                var q = cells.get(j);
                assertEquals(1, Math.abs(p.x()-q.x()) + Math.abs(p.y()-q.y()) + Math.abs(p.z()-q.z()));
            }
        }
    }

    @Test void presetsSurviveRotationReversalAndStorage(@TempDir java.nio.file.Path dir) throws Exception {
        var store = new BridgeStore(dir, "trusses", "truss.plot");
        var project = store.load();
        for (String id : TRUSS_PRESETS) for (int dz : new int[]{0, 12, -21}) {
            var d = design(PRESETS.get(id), -19, -7, 19, -7 + dz);
            project = project.add(d);
            var p = plan(d);
            assertEquals(p.writes(), plan(d.edit("reverse", d.alignment().reversed(), 64, d.section())).writes());
            for (Role role : List.of(Role.TRUSS_CHORD, Role.TRUSS_WEB, Role.TRUSS_CROSS))
                assertTrue(p.count(role) > 0);
            if (dz == 0) for (var w : p.writes()) {
                if (Math.abs(w.z() + 7) < 3) assertFalse(w.y() >= 64 && w.y() < 68);
                if (w.x() == -17 && w.z() == -2) assertNotEquals(67, w.y());
            }
        }
        store.save(project);
        assertEquals(project, store.load());
    }

    @Test void equalMaterialsDoNotCollapseSemanticRoles() {
        var s = PRESETS.get(HOWE);
        var palette = new EnumMap<Role, String>(Role.class);
        s.structure().roles().forEach(role -> palette.put(role, "minecraft:stone"));
        var uniform = new Section(s.structure(), 1, s.width(), s.thickness(), palette, null, null,
            null, s.abutment(), null, null, null, null, s.truss());
        var a = plan(design(s, 0, 0, 38, 0));
        var b = plan(design(uniform, 0, 0, 38, 0));
        for (var role : s.structure().roles()) assertEquals(a.count(role), b.count(role));
        assertEquals(b.roles().size(), b.writes().size());
    }

    @Test void sharedSupportNodesAndSmallScaleRejection() {
        var s = PRESETS.get(PRATT);
        var support = new SupportSpec(LayoutMode.MANUAL, 0, Pier.SINGLE, 2, 2, 0, 11, 2, 1,
            "minecraft:stone", "minecraft:cobblestone", false);
        var multi = new Section(s.structure(), 2, s.width(), s.thickness(), s.materials(),
            null, null, support, s.abutment(), null, null, null, null, s.truss());
        var d = design(multi, -36, 0, 36, 0);
        var p = plan(d);
        assertTrue(p.count(Role.PIER_CAP) > 0);
        assertEquals(1, p.terrain().layout().stations().size());
        assertThrows(IllegalArgumentException.class, () -> plan(design(s, -8, 0, 8, 0)));
    }
}
