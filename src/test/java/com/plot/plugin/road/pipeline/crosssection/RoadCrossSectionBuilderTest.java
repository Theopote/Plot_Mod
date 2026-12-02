package com.plot.plugin.road.pipeline.crosssection;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.RoadConstructionType;
import com.plot.plugin.road.pipeline.corridor.ClearanceCell;
import com.plot.plugin.road.pipeline.corridor.RoadCorridorConstructionMode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoadCrossSectionBuilderTest {

    @Test
    void classifiedBridgeGetsDeckUnderlayThroughAtGradeAbutment() {
        assertTrue(RoadCrossSectionBuilder.shouldPlaceDeckUnderlay(70, 67),
            "deep gap under a classified bridge must receive a deck slab");
        assertTrue(RoadCrossSectionBuilder.shouldPlaceDeckUnderlay(70, 68));
        assertTrue(RoadCrossSectionBuilder.shouldPlaceDeckUnderlay(70, 69),
            "1-block seat still needs generated slab — BRIDGE integrity rejects terrain");
        assertTrue(RoadCrossSectionBuilder.shouldPlaceDeckUnderlay(70, 70),
            "at-grade abutment still needs generated slab under pavement");
        assertTrue(RoadCrossSectionBuilder.shouldPlaceDeckUnderlay(70, 71),
            "cut abutment still needs generated slab — BRIDGE integrity rejects terrain");
    }

    @Test
    void openClearanceOverBridgeScaleVoidStillNeedsDeckUnderlay() {
        ClearanceCell openRoad = new ClearanceCell(
            new Vec2d(8, -4), 56, 60,
            RoadCorridorConstructionMode.OPEN, RoadConstructionType.ROAD, null, null);
        assertTrue(RoadCrossSectionBuilder.needsBridgeDeckUnderlay(
                openRoad, false, 56, 50, 3),
            "OPEN wedge over valley past bridgeThreshold must still seat a deck slab");
        assertFalse(RoadCrossSectionBuilder.needsBridgeDeckUnderlay(
                openRoad, false, 56, 54, 3),
            "OPEN with fillable gap stays on subgrade path — no forced bridge underlay");
    }
}
