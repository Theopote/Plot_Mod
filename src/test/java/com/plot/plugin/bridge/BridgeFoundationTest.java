package com.plot.plugin.bridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

class BridgeFoundationTest {
    @Test void bh01DisabledSaveAs(@TempDir Path dir) throws Exception { ClosureChecks.disabledSaveAs(dir); }
    @Test void bh02Reload(@TempDir Path dir) throws Exception { ClosureChecks.reload(dir); }
    @Test void bh03StaleSource(@TempDir Path dir) throws Exception { ClosureChecks.staleSource(dir); }
    @Test void bh04Recovery(@TempDir Path dir) throws Exception { ClosureChecks.recovery(dir); }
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
