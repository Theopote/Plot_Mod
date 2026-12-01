package com.plot.plugin.road.lamp;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.config.RoadSystemConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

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
    void lfa06EqualErrorPrefersHigherPhysicalStationNotSectionStation() {
        var section = ResolvedCrossSection.fromConfig(new RoadSystemConfig("lamp-slot"));
        // Same physical station after LOOP seam move must not reshuffle via section station.
        var earlierPhysical = new RoadLampPlanner.Sample(
            new Vec2d(0, 0), new Vec2d(0, 1), 0.25, 10.0, 100.0, 64, section);
        var laterPhysical = new RoadLampPlanner.Sample(
            new Vec2d(1, 0), new Vec2d(0, 1), 0.25, 20.0, 5.0, 64, section);
        assertTrue(RoadLampPlanner.preferLampSample(laterPhysical, earlierPhysical));
        assertFalse(RoadLampPlanner.preferLampSample(earlierPhysical, laterPhysical));

        var nearer = new RoadLampPlanner.Sample(
            new Vec2d(0, 0), new Vec2d(0, 1), 0.1, 5.0, 0.0, 64, section);
        assertTrue(RoadLampPlanner.preferLampSample(nearer, laterPhysical));
    }

    @Test
    void lfa06EqualPhysicalUsesDeterministicCenterTiebreak() {
        var section = ResolvedCrossSection.fromConfig(new RoadSystemConfig("lamp-bend"));
        var leftBend = new RoadLampPlanner.Sample(
            new Vec2d(0, 0), new Vec2d(-1, 0), 0.2, 12.0, 12.0, 64, section);
        var rightBend = new RoadLampPlanner.Sample(
            new Vec2d(1, 0), new Vec2d(0, 1), 0.2, 12.0, 12.0, 64, section);
        assertTrue(RoadLampPlanner.preferLampSample(rightBend, leftBend));
        assertFalse(RoadLampPlanner.preferLampSample(leftBend, rightBend));
    }

    @Test
    void lfa05ExclusionPolygonsGateFoundationColumnOnly() {
        List<List<Vec2d>> polygons = List.of(List.of(
            new Vec2d(-1, -1), new Vec2d(1, -1), new Vec2d(1, 1), new Vec2d(-1, 1)));
        Vec2d inside = new Vec2d(0, 0);
        assertTrue(RoadLampPlanner.excludedByJunctionPolygon(true, inside, polygons));
        assertFalse(RoadLampPlanner.excludedByJunctionPolygon(false, inside, polygons),
            "high overhang arms must not be rejected by 2D exclusion polygons");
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
