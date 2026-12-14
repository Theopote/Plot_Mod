package com.plot.plugin.bridge;

import org.junit.jupiter.api.Test;

class GeometryHotfixTest {
    @Test void g221_endpoints() throws Exception { GeometryChecks.endpoints(); }
    @Test void g222_subset() throws Exception { GeometryChecks.subset(); }
    @Test void g223_randomSections() throws Exception { GeometryChecks.randomSections(); }
    @Test void g224_large() throws Exception { GeometryChecks.large(); }
    @Test void g225_continuity() throws Exception { GeometryChecks.continuity(); }
    @Test void g226_slabBaseline() throws Exception { GeometryChecks.slabBaseline(); }
    @Test void g227_keep() throws Exception { GeometryChecks.keep(); }
    @Test void g228_reset() throws Exception { GeometryChecks.reset(); }
    @Test void g229_counts() throws Exception { GeometryChecks.counts(); }
}
