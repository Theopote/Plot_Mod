package com.plot.plugin.bridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

class BridgeFoundationTest {
    @Test void builtinMetadata() throws Exception { BuiltinChecks.main(new String[0]); }
    @Test void designAndPreset() { BridgeChecks.design(); }
    @Test void projectIsolation(@TempDir Path dir) throws Exception { BridgeChecks.sessions(dir); }
    @Test void protectedFiles(@TempDir Path dir) throws Exception { BridgeChecks.protection(dir); }
    @Test void canonicalWrites() { BridgeChecks.writes(); }
    @Test void staleJobs() { BridgeChecks.identity(); }
}
