package com.plot.plugin.bridge;

import org.junit.jupiter.api.Test;

class PierDesignerTest {
    @Test void p301_disabled() throws Exception { PierChecks.disabled(); }
    @Test void p302_store() throws Exception { PierChecks.store(); }
    @Test void p303_automatic() throws Exception { PierChecks.automatic(); }
    @Test void p304_manual() throws Exception { PierChecks.manual(); }
    @Test void p305_stations() throws Exception { PierChecks.stations(); }
    @Test void p306_shortSpan() throws Exception { PierChecks.shortSpan(); }
    @Test void p307_single() throws Exception { PierChecks.single(); }
    @Test void p308_twins() throws Exception { PierChecks.twins(); }
    @Test void p309_wall() throws Exception { PierChecks.wall(); }
    @Test void p310_slabContact() throws Exception { PierChecks.slabContact(); }
    @Test void p311_boxContact() throws Exception { PierChecks.boxContact(); }
    @Test void p312_twinContact() throws Exception { PierChecks.twinContact(); }
    @Test void p313_reverse() throws Exception { PierChecks.reverse(); }
    @Test void p314_coverage() throws Exception { PierChecks.coverage(); }
    @Test void p315_flat() throws Exception { PierChecks.flat(); }
    @Test void p316_steps() throws Exception { PierChecks.steps(); }
    @Test void p317_missing() throws Exception { PierChecks.missing(); }
    @Test void p318_water() throws Exception { PierChecks.water(); }
    @Test void p319_stale() throws Exception { PierChecks.stale(); }
    @Test void p320_overlap() throws Exception { PierChecks.overlap(); }
    @Test void p321_budget() throws Exception { PierChecks.budget(); }
    @Test void p322_materials() throws Exception { PierChecks.materials(); }
    @Test void p323_pipeline() throws Exception { PierChecks.pipeline(); }
    @Test void p324_counts() throws Exception { PierChecks.counts(); }
}
