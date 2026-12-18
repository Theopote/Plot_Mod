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
    @Test void everyRegisteredPresetHasRealWritesAndBothTranslations(@TempDir Path dir) throws Exception {
        var ids = new ArrayList<String>();
        for (var family : List.of(BEAM_PRESETS, ARCH_PRESETS, FRAME_PRESETS, TRUSS_PRESETS,
                STAY_PRESETS, SUSPENSION_PRESETS, TRESTLE_PRESETS, COVER_PRESETS)) ids.addAll(family);
        assertEquals(30, ids.size());
        assertEquals(PRESETS.keySet(), Set.copyOf(ids));
        var store = new BridgeStore(dir, "catalog", "catalog.plot");
        var project = store.load();
        var root = Path.of("src/main/resources/assets/plot/lang");
        var en = JsonParser.parseString(Files.readString(root.resolve("en_us.json"))).getAsJsonObject();
        var zh = JsonParser.parseString(Files.readString(root.resolve("zh_cn.json"))).getAsJsonObject();
        var rows = new ArrayList<String>();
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
            for (var role : s.structure().roles()) assertTrue(p.count(role) > 0, id + " " + role);
            var waves = BridgeBuild.executionWaves(p);
            BridgeSupports.assertWaveCover(p.writes().size(), waves);
            assertEquals(p.writeHash(), plan(d).writeHash());
            project = project.add(d);
            rows.add("| " + zh.get(key).getAsString() + " | " + en.get(key).getAsString() + " | " + id
                + " | " + length + " × " + (int) s.width() + " | " + p.writes().size() + " | " + waves.size() + " |");
        }
        store.save(project);
        assertEquals(project, store.load());
        rows.forEach(System.out::println);
    }
}
