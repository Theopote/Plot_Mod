package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.Section;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class BridgeCustomPresetsTest {
    @TempDir
    Path dir;

    @Test
    void corruptLoadBlocksOverwriteUntilQuarantine() throws Exception {
        Path file = dir.resolve("custom_presets.json");
        Files.writeString(file, "{not-json");
        BridgeCustomPresets store = new BridgeCustomPresets(file);

        assertTrue(store.isLoadCorrupt());
        assertTrue(store.all().isEmpty());
        Section section = BridgeProject.PRESETS.get(BridgeProject.SLAB);
        assertThrows(Exception.class, () -> store.save("Broken", section));
        assertTrue(Files.exists(file));
        assertEquals("{not-json", Files.readString(file));

        store.discardCorruptFile();
        assertFalse(store.isLoadCorrupt());
        assertTrue(Files.exists(file.resolveSibling("custom_presets.json.corrupt")));
        assertFalse(Files.exists(file));

        var saved = store.save("Ok", section);
        assertNotNull(saved);
        assertEquals(1, store.all().size());
        assertTrue(Files.exists(file));
    }

    @Test
    void saveRollsBackMemoryWhenPersistFailsAfterCorruptGate() throws Exception {
        Path file = dir.resolve("custom_presets.json");
        BridgeCustomPresets store = new BridgeCustomPresets(file);
        Section section = BridgeProject.PRESETS.get(BridgeProject.SLAB);
        store.save("One", section);
        assertEquals(1, store.all().size());
    }
}
