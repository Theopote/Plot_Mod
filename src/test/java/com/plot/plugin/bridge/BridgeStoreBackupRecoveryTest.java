package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.Design;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class BridgeStoreBackupRecoveryTest {
    @TempDir
    Path dir;

    @Test
    void loadRecoversFromBakAndQuarantinesCorruptPrimary() throws Exception {
        var store = new BridgeStore(dir, "bak-recovery", "bak-recovery.plot");
        var good = store.load().add(Design.draft("Keep Me"));
        store.save(good);
        // First save has no prior file, so no .bak; second save creates one.
        store.save(good);

        Path file = store.file();
        Path bak = Path.of(file.toString() + ".bak");
        assertTrue(Files.isRegularFile(bak), "second save should create .bak");

        Files.writeString(file, "{not-valid-bridge-json");
        var reopened = new BridgeStore(dir, "bak-recovery", "bak-recovery.plot");
        var recovered = reopened.load();

        assertTrue(reopened.recoveredFromBackup());
        assertEquals(1, recovered.bridges().size());
        assertEquals("Keep Me", recovered.bridges().getFirst().name());
        assertTrue(Files.isRegularFile(file));
        try (var stream = Files.list(file.getParent())) {
            assertTrue(stream.anyMatch(p -> p.getFileName().toString().startsWith(file.getFileName() + ".corrupt")));
        }
    }
}
