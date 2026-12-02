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
        ClearanceCell bridge = new ClearanceCell(
            new Vec2d(0, 0), 70, 74,
            RoadCorridorConstructionMode.BRIDGE, RoadConstructionType.BRIDGE, null, null);
        assertTrue(RoadCrossSectionBuilder.needsBridgeDeckUnderlay(bridge, false, 70, 67, 3),
            "deep gap under a classified bridge must receive a deck slab");
        assertTrue(RoadCrossSectionBuilder.needsBridgeDeckUnderlay(bridge, false, 70, 68, 3));
        assertTrue(RoadCrossSectionBuilder.needsBridgeDeckUnderlay(bridge, false, 70, 69, 3),
            "1-block seat still needs generated slab — BRIDGE integrity rejects terrain");
        assertTrue(RoadCrossSectionBuilder.needsBridgeDeckUnderlay(bridge, false, 70, 70, 3),
            "at-grade abutment still needs generated slab under pavement");
        assertTrue(RoadCrossSectionBuilder.needsBridgeDeckUnderlay(bridge, false, 70, 71, 3),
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
