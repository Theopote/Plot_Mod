package com.plot.plugin.bridge;

import org.junit.jupiter.api.Test;

class HistoryIntegrationTest {
    @Test void b133_redoBranch() throws Exception { new HistoryChecks().redoBranch(); }
    @Test void b134_undoBranch() throws Exception { new HistoryChecks().undoBranch(); }
    @Test void b135_jump() throws Exception { new HistoryChecks().jump(); }
    @Test void b136_jumpFailure() throws Exception { new HistoryChecks().jumpFailure(); }
    @Test void b137_layers() throws Exception { new HistoryChecks().layers(); }
    @Test void b138_legacy() throws Exception { new HistoryChecks().legacy(); }
    @Test void b139_reservation() throws Exception { new HistoryChecks().reservation(); }
    @Test void b140_switchOwner() throws Exception { new HistoryChecks().switchOwner(); }
    @Test void b141_journal() throws Exception { new HistoryChecks().journal(); }
    @Test void b142_overlap() throws Exception { new HistoryChecks().overlap(); }
    @Test void b143_disable() throws Exception { new HistoryChecks().disable(); }
    @Test void b144_clean() throws Exception { new HistoryChecks().clean(); }
}
