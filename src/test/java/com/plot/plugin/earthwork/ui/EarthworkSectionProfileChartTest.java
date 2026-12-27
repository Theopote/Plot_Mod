package com.plot.plugin.earthwork.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for Earthwork section profile chart mirroring and cut/fill zero-crossing math.
 */
class EarthworkSectionProfileChartTest {

    @Test
    void profileChartXMirrorsWhenViewFlipped() {
        float xStartNormal = EarthworkInsightCharts.profileChartX(0.0, 0.0, 100.0, 40f, 200f, false);
        float xEndNormal = EarthworkInsightCharts.profileChartX(100.0, 0.0, 100.0, 40f, 200f, false);
        assertEquals(40f, xStartNormal, 1e-4f);
        assertEquals(240f, xEndNormal, 1e-4f);

        float xStartFlipped = EarthworkInsightCharts.profileChartX(0.0, 0.0, 100.0, 40f, 200f, true);
        float xEndFlipped = EarthworkInsightCharts.profileChartX(100.0, 0.0, 100.0, 40f, 200f, true);
        float xQuarterFlipped = EarthworkInsightCharts.profileChartX(25.0, 0.0, 100.0, 40f, 200f, true);
        assertEquals(240f, xStartFlipped, 1e-4f);
        assertEquals(40f, xEndFlipped, 1e-4f);
        assertEquals(190f, xQuarterFlipped, 1e-4f);
    }

    @Test
    void zeroCrossingTSplitsCutFillTransitionsAccurately() {
        assertEquals(0.5, EarthworkInsightCharts.zeroCrossingT(4.0, -4.0), 1e-9);
        assertEquals(0.25, EarthworkInsightCharts.zeroCrossingT(-2.0, 6.0), 1e-9);
        assertTrue(Double.isNaN(EarthworkInsightCharts.zeroCrossingT(4.0, 2.0)));
        assertTrue(Double.isNaN(EarthworkInsightCharts.zeroCrossingT(-3.0, -1.0)));
        assertTrue(Double.isNaN(EarthworkInsightCharts.zeroCrossingT(0.0, 5.0)));
        assertTrue(Double.isNaN(EarthworkInsightCharts.zeroCrossingT(0.0, 0.0)));
    }
}
