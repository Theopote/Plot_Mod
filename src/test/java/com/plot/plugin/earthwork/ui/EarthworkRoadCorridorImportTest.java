package com.plot.plugin.earthwork.ui;

import com.plot.api.geometry.Vec2d;
import com.plot.core.geometry.RegionGeometry;
import com.plot.plugin.earthwork.model.EarthworkProject;
import com.plot.plugin.earthwork.model.EarthworkProjectHistory;
import com.plot.plugin.earthwork.model.GradingZone;
import com.plot.plugin.road.geometry.RoadCorridorGeometry;
import com.plot.plugin.road.geometry.RoadCorridorGeometryBuilder;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EarthworkRoadCorridorImportTest {

    @Test
    void invalidRoadCorridorPreservesZoneAndHistory() {
        EarthworkProject project = new EarthworkProject();
        EarthworkProjectHistory history = new EarthworkProjectHistory();
        List<Vec2d> outer = List.of(new Vec2d(0, 0), new Vec2d(20, 0),
            new Vec2d(20, 20), new Vec2d(0, 20));
        List<Vec2d> hole = List.of(new Vec2d(4, 4), new Vec2d(16, 4),
            new Vec2d(16, 16), new Vec2d(4, 16));
        GradingZone zone = new GradingZone("existing", RegionGeometry.of(outer, List.of(hole)));
        project.getActiveSite().addZone(zone);
        RoadCorridorGeometry inverted = new RoadCorridorGeometry(
            List.of(), List.of(), List.of(), List.of(hole, outer), true, List.of());
        RegionGeometry rejected = RoadCorridorGeometryBuilder.toRegionGeometry(inverted);

        assertFalse(EarthworkEditPanel.replaceRoadCorridorGeometry(zone, rejected, project, history));
        assertEquals(outer, zone.getGeometry().outerRing());
        assertEquals(List.of(hole), zone.getGeometry().holes());
        assertFalse(history.canUndo());
        assertFalse(history.canRedo());

        RegionGeometry valid = RoadCorridorGeometryBuilder.toRegionGeometry(
            RoadCorridorGeometryBuilder.build(outer, 2.0, true));
        assertTrue(EarthworkEditPanel.replaceRoadCorridorGeometry(zone, valid, project, history));
        assertEquals(valid.outerRing(), zone.getGeometry().outerRing());
        assertEquals(valid.holes(), zone.getGeometry().holes());
        assertTrue(history.canUndo());
    }
}
