package com.plot.plugin.bridge;

import org.junit.jupiter.api.Test;

class ConstructionSafetyTest {
    @Test void b121_unchanged() { new SafetyChecks().unchanged(); }
    @Test void b122_noHistory() { new SafetyChecks().noHistory(); }
    @Test void b123_cancelAll() { new SafetyChecks().cancelAll(); }
    @Test void b124_timeout() { new SafetyChecks().timeout(); }
    @Test void b125_cursor() { new SafetyChecks().cursor(); }
    @Test void b126_undoRetry() { new SafetyChecks().undoRetry(); }
    @Test void b127_redoRetry() { new SafetyChecks().redoRetry(); }
    @Test void b128_switchProject() { new SafetyChecks().switchProject(); }
    @Test void b129_transaction() { new SafetyChecks().transaction(); }
    @Test void b130_hide() { new SafetyChecks().hide(); }
    @Test void b131_disconnect() { new SafetyChecks().disconnect(); }
    @Test void b132_registry() throws Exception { RegistryIsolationChecks.main(new String[0]); }
}
