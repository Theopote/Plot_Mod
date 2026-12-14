package com.plot.plugin.bridge;

import org.junit.jupiter.api.Test;

class GirderDesignerTest {
    @Test void g201_slab() { GirderChecks.slab(); }
    @Test void g202_legacy() throws Exception { GirderChecks.legacy(); }
    @Test void g203_roles() { GirderChecks.roles(); }
    @Test void g204_solid() { GirderChecks.solid(); }
    @Test void g205_hollow() { GirderChecks.hollow(); }
    @Test void g206_noAir() { GirderChecks.noAir(); }
    @Test void g207_twins() { GirderChecks.twins(); }
    @Test void g208_webs() { GirderChecks.webs(); }
    @Test void g209_anglesConnected() { GirderChecks.anglesConnected(); }
    @Test void g210_reversed() { GirderChecks.reversed(); }
    @Test void g211_fractional() { GirderChecks.fractional(); }
    @Test void g212_parity() { GirderChecks.parity(); }
    @Test void g213_contact() { GirderChecks.contact(); }
    @Test void g214_invalid() { GirderChecks.invalid(); }
    @Test void g215_combinedBudget() { GirderChecks.combinedBudget(); }
    @Test void g216_minimumY() { GirderChecks.minimumY(); }
    @Test void g217_girderMaterial() { GirderChecks.girderMaterial(); }
    @Test void g218_unique() { GirderChecks.unique(); }
    @Test void g219_expired() { GirderChecks.expired(); }
    @Test void g220_pipeline() { GirderChecks.pipeline(); }
}
