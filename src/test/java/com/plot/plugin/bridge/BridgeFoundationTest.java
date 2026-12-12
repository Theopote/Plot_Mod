package com.plot.plugin.bridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

class BridgeFoundationTest {
    @Test void recovery(@TempDir Path dir) throws Exception { HardeningChecks.recovery(dir); }
    @Test void transactions(@TempDir Path dir) throws Exception { HardeningChecks.transactions(dir); }
    @Test void storage(@TempDir Path dir) throws Exception { HardeningChecks.storage(dir); }
    @Test void lifecycle() { HardeningChecks.lifecycle(); }
    @Test void budgetsAndMaterials() { HardeningChecks.contracts(); }
    @Test void builtinMetadata() throws Exception { BuiltinChecks.main(new String[0]); }
    @Test void designAndPreset() { BridgeChecks.design(); }
    @Test void projectIsolation(@TempDir Path dir) throws Exception { BridgeChecks.sessions(dir); }
    @Test void protectedFiles(@TempDir Path dir) throws Exception { BridgeChecks.protection(dir); }
    @Test void canonicalWrites() { BridgeChecks.writes(); }
    @Test void staleJobs() { BridgeChecks.identity(); }
}
