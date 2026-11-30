package com.plot.plugin.road.lamp;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.config.RoadSystemConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoadLampPlannerStationSampleTest {

    @Test
    void halfSpacingTiesPreferTheEarlierIntegerSample() {
        assertEquals(4, RoadLampPlanner.nearestStationSample(4.5));
        assertEquals(-5, RoadLampPlanner.nearestStationSample(-4.5));
        assertEquals(4, RoadLampPlanner.nearestStationSample(4.0));
        assertEquals(5, RoadLampPlanner.nearestStationSample(4.6));
    }

    @Test
    void lf04EqualErrorPrefersHigherSectionStation() {
        var section = ResolvedCrossSection.fromConfig(new RoadSystemConfig("lamp-slot"));
        var earlier = new RoadLampPlanner.Sample(new Vec2d(0, 0), new Vec2d(0, 1), 0.25, 10.0, section);
        var later = new RoadLampPlanner.Sample(new Vec2d(1, 0), new Vec2d(0, 1), 0.25, 20.0, section);
        assertTrue(RoadLampPlanner.preferLampSample(later, earlier));
        assertFalse(RoadLampPlanner.preferLampSample(earlier, later));
        var nearer = new RoadLampPlanner.Sample(new Vec2d(0, 0), new Vec2d(0, 1), 0.1, 5.0, section);
        assertTrue(RoadLampPlanner.preferLampSample(nearer, later));
    }

    @ParameterizedTest
    @ValueSource(ints = {9, 11, 15})
    void oddSpacingStaggeredPreviewOffsetsMatchPlannerQuantization(int spacing) {
        double phase = spacing / 2.0;
        assertEquals(phase, new RoadLampPlacement(
            RoadLampPresets.ALL.getFirst().style(),
            RoadLampPlacement.Sides.STAGGERED,
            spacing,
            0,
            2,
            true,
            false).rightSidePhase());
        assertNotEquals((int) Math.round(phase), RoadLampPlanner.nearestStationSample(phase));

        for (int z = -spacing; z <= spacing; z += spacing) {
            int station = z;
            int previewRight = RoadLampPlanner.nearestStationSample(station + phase);
            assertEquals((int) Math.floor(station + phase), previewRight,
                "spacing=" + spacing + " z=" + station + " phase=" + phase);
            assertNotEquals((int) Math.round(station + phase), previewRight,
                "Math.round drifts for odd spacing at z=" + station);
        }
    }
}
