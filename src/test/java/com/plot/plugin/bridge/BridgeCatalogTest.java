package com.plot.plugin.bridge;

import com.google.gson.JsonParser;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.plot.plugin.bridge.BeamSectionTest.*;
import static com.plot.plugin.bridge.BridgeProject.*;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeCatalogTest {
    @Test void explicitFitKeepsLockedStationsAndDoesNotMutateTheOriginal() {
        var original = design(PRESETS.get(WALL), -24, 0, 24, 0);
        var spans = BridgeSpans.equal(3, List.of());
        var locked = new BridgeSpans(spans.marks().stream()
            .map(m -> new BridgeSpans.Mark(m.id(), m.fraction(), true)).toList(), spans.zones());
        var d = original.edit(original.name(), original.alignment(), 64, original.section(), null, locked);
        assertFalse(BridgePathFit.applicable(d));
        var frame = d.applyPreset(STRAIGHT_FRAME);
        var fitted = frame.edit(frame.name(), frame.alignment(), frame.elevation(), BridgePathFit.fit(frame));
        assertEquals(locked, fitted.spans());
        assertEquals(original.alignment(), fitted.alignment());
        assertEquals(PRESETS.get(WALL), original.section());
    }
    @Test void fittingPreservesPathMaterialsAndIndependentDesignFields() {
        int styles = 0;
        for (var s : PRESETS.values()) {
            int half = s.stay() == null ? 18 : 36;
            var d = design(s, -half, 0, half, 0);
            if (!BridgePathFit.applicable(d)) continue;
            var fitted = BridgePathFit.fit(d);
            assertEquals(s.materials(), fitted.materials());
            assertEquals(s.crossSection(), fitted.crossSection());
            assertEquals(s.width(), fitted.width());
            var next = d.edit(d.name(), d.alignment(), d.elevation(), fitted);
            assertEquals(d.id(), next.id());
            assertEquals(d.alignment(), next.alignment());
            assertEquals(d.profile(), next.profile());
            assertEquals(d.spans(), next.spans());
            assertFalse(plan(next).writes().isEmpty());
            styles++;
        }
        assertTrue(styles >= 24);
        var shortTruss = design(PRESETS.get(WARREN), 0, 0, 16, 0);
        assertEquals(2, BridgePathFit.fit(shortTruss).truss().panels());
        assertThrows(IllegalArgumentException.class, () -> BridgePathFit.fit(design(PRESETS.get(WARREN), 0, 0, 5, 0)));
    }
    @Test void everyRegisteredPresetHasRealWritesAndBothTranslations(@TempDir Path dir) throws Exception {
        var ids = new ArrayList<String>();
        for (var family : List.of(BEAM_PRESETS, ARCH_PRESETS, FRAME_PRESETS, TRUSS_PRESETS,
                STAY_PRESETS, SUSPENSION_PRESETS, TRESTLE_PRESETS, COVER_PRESETS)) ids.addAll(family);
        assertEquals(50, ids.size());
        assertEquals(PRESETS.keySet(), Set.copyOf(ids));
        var store = new BridgeStore(dir, "catalog", "catalog.plot");
        var project = store.load();
        var root = Path.of("src/main/resources/assets/plot/lang");
        var en = JsonParser.parseString(Files.readString(root.resolve("en_us.json"))).getAsJsonObject();
        var zh = JsonParser.parseString(Files.readString(root.resolve("zh_cn.json"))).getAsJsonObject();
        var views = new LinkedHashMap<String, String>();
        var rows = new ArrayList<String>();
        record Voxel(int x, int y, int z) {}
        var shapes = new HashMap<Set<Voxel>, String>();
        for (var id : ids) {
            var s = PRESETS.get(id);
            int length = s.stay() == null ? 36 : 72;
            String key = "plugin.bridge." + id;
            assertTrue(en.has(key) && zh.has(key), id);
            var d = design(s, -length / 2, 0, length / 2, 0);
            var p = plan(d);
            assertTrue(p.isEligibleForConstruction(p.key(), p.job()), id);
            assertFalse(p.writes().isEmpty());
            assertEquals(p.writes().size(), p.roles().size());
            var shape = new HashSet<Voxel>();
            for (var w : p.writes()) shape.add(new Voxel(w.x(), w.y(), w.z()));
            assertEquals(p.writes().size(), shape.size(), id);
            assertNull(shapes.putIfAbsent(Set.copyOf(shape), id), id + " duplicates an existing shape");
            for (var role : s.structure().roles()) {
                if (role == Role.BRACE && s.trestle() != null && s.trestle().brace() == BridgeTrestle.Brace.NONE) continue;
                assertTrue(p.count(role) > 0, id + " " + role);
            }
            var waves = BridgeBuild.executionWaves(p);
            BridgeSupports.assertWaveCover(p.writes().size(), waves);
            assertEquals(p.writeHash(), plan(d).writeHash());
            project = project.add(d);
            var materials = new TreeSet<String>();
            var image = new TreeMap<Integer, char[]>(Comparator.reverseOrder());
            for (var w : p.writes()) {
                materials.add(w.state().replace("minecraft:", ""));
                int x = w.x() + length / 2;
                if (x < 0 || x >= length) continue;
                var line = image.computeIfAbsent(w.y(), y -> new char[length]);
                line[x] = (char) Math.max(line[x], p.roles().get(w) == Role.DECK_SURFACE ? '2' : '1');
            }
            var projection = String.join("/", image.values().stream()
                .map(line -> new String(line).replace((char) 0, '0')).toList());
            views.put(id, projection);
            System.out.println("VIEW " + id + "=" + projection);
            rows.add("| " + zh.get(key).getAsString() + " | " + en.get(key).getAsString() + " | " + id
                + " | " + length + " × " + (int) s.width() + " | " + p.writes().size() + " | " + waves.size() + " | " + String.join(", ", materials) + " |");
        }
        store.save(project);
        assertEquals(project, store.load());
        var catalog = Files.readAllLines(Path.of("docs/bridge/BRIDGE_PRESET_CATALOG.md")).stream()
            .filter(line -> line.startsWith("| ") && line.contains(" | bridge.")).toList();
        assertEquals(rows, catalog, "Regenerate the catalog from the verified plans");
        rows.forEach(System.out::println);
        views.forEach((id, view) -> assertEquals(view, BridgePresetViews.projection(id), id));
    }
}
