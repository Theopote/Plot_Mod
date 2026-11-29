package com.plot.plugin.road.earthwork;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.core.geometry.RegionGeometry;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.geometry.RoadCorridorGeometry;
import com.plot.plugin.road.geometry.RoadCorridorGeometryBuilder;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.RoadTopologyMode;
import com.plot.plugin.road.model.section.RoadVariableCrossSections;
import com.plot.plugin.road.model.section.StationCrossSection;
import com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode;
import com.plot.plugin.road.model.section.RoadCrossSection;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoadEarthworkCorridorResolverTest {

    @Test
    void buildCorridorPolygonForStraightCenterline() {
        List<Vec2d> centerline = List.of(new Vec2d(0, 0), new Vec2d(10, 0));
        List<Vec2d> polygon = RoadEarthworkCorridorResolver.buildCorridorPolygon(centerline, 3.0);

        assertTrue(polygon.size() >= 4);
        assertTrue(polygon.stream().anyMatch(point -> Math.abs(point.y - 3.0) < 1e-6));
        assertTrue(polygon.stream().anyMatch(point -> Math.abs(point.y + 3.0) < 1e-6));
    }

    @Test
    void buildCorridorGeometryForClosedRectangle_returnsOuterRing() {
        List<Vec2d> centerline = List.of(
            new Vec2d(0, 0),
            new Vec2d(20, 0),
            new Vec2d(20, 10),
            new Vec2d(0, 10),
            new Vec2d(0, 0));
        RoadCorridorGeometry geometry = RoadEarthworkCorridorResolver.buildCorridorGeometry(
            centerline, 3.0, true);

        assertTrue(geometry.closed());
        assertEquals(geometry.outerContour(), RoadEarthworkCorridorResolver.buildCorridorPolygon(
            centerline, 3.0, true));
        assertFalse(geometry.innerHole().isEmpty());
    }

    /** CG-T05: LOOP road membership does not close a single open edge. */
    @Test
    void loopRoadSingleEdge_staysOpenForEarthwork() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("loop");
        road.setTopologyMode(RoadTopologyMode.LOOP);
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(20, 0));
        RoadNode c = network.createNode(new Vec2d(20, 20));
        RoadNode d = network.createNode(new Vec2d(0, 20));
        RoadEdge ab = network.createEdge(
            a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());
        network.createEdge(b.getId(), c.getId(), List.of(b.getPosition(), c.getPosition()), road.getId());
        network.createEdge(c.getId(), d.getId(), List.of(c.getPosition(), d.getPosition()), road.getId());
        network.createEdge(d.getId(), a.getId(), List.of(d.getPosition(), a.getPosition()), road.getId());

        assertFalse(RoadEarthworkCorridorResolver.isEdgeCorridorClosed(network, ab));

        RoadSystemConfig config = new RoadSystemConfig("earthwork-edge");
        config.setRoadWidth(6);
        RegionGeometry region = RoadEarthworkCorridorResolver.resolveRegion(network, ab, config, 0);
        assertFalse(region.isEmpty());
        assertFalse(region.hasHoles(), "single open edge must not invent a closed hole");
    }

    @Test
    void distinctNodeIdsRemainOpenInsideEndpointTolerance() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("near-open");
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(0.2, 0.1));
        List<Vec2d> points = List.of(start.getPosition(), new Vec2d(20, 0),
            new Vec2d(20, 20), end.getPosition());
        RoadEdge edge = network.createEdge(start.getId(), end.getId(), points, road.getId());
        assertTrue(RoadCorridorGeometryBuilder.isGeometricallyClosed(points));
        assertFalse(RoadEarthworkCorridorResolver.isEdgeCorridorClosed(network, edge));
    }

    /** CG-T06: closed corridor region preserves hole and clears prior geometry on replace. */
    @Test
    void closedCorridorRegion_includesHoleAndRejectsInterior() {
        List<Vec2d> centerline = List.of(
            new Vec2d(0, 0),
            new Vec2d(30, 0),
            new Vec2d(30, 20),
            new Vec2d(0, 20),
            new Vec2d(0, 0));
        RoadCorridorGeometry geometry = RoadEarthworkCorridorResolver.buildCorridorGeometry(
            centerline, 3.0, true);
        RegionGeometry region = RoadCorridorGeometryBuilder.toRegionGeometry(geometry);

        assertFalse(region.isEmpty());
        assertTrue(region.hasHoles());
        assertFalse(region.contains(new Vec2d(15, 10)),
            "loop interior must be excluded by hole");
        assertTrue(region.contains(new Vec2d(15, -2.0)), "corridor band should remain selectable");

        // Import contract: setGeometry replaces outer+holes (no stale prior holes).
        com.plot.plugin.earthwork.model.GradingZone zone = new com.plot.plugin.earthwork.model.GradingZone(
            "corridor",
            RegionGeometry.of(
                List.of(new Vec2d(-50, -50), new Vec2d(50, -50), new Vec2d(50, 50), new Vec2d(-50, 50)),
                List.of(List.of(
                    new Vec2d(-10, -10), new Vec2d(10, -10), new Vec2d(10, 10), new Vec2d(-10, 10)))));
        assertTrue(zone.getGeometry().hasHoles());
        zone.setGeometry(region);
        assertEquals(region.outerRing().size(), zone.getGeometry().outerRing().size());
        assertTrue(zone.getGeometry().hasHoles());
        assertFalse(zone.getGeometry().contains(new Vec2d(15, 10)));
        assertFalse(
            zone.getGeometry().contains(new Vec2d(-10, -10))
                && !region.contains(new Vec2d(-10, -10)),
            "prior unrelated hole/outer must be cleared by full replace");
    }

    /** VCS-T09: 1:1 identity keeps block half-width as canvas distance. */
    @Test
    void earthworkScale_identityKeepsBlockHalfWidth() {
        Fixture fixture = uniformRoad(12);
        RegionGeometry region = RoadEarthworkCorridorResolver.resolveRegion(
            fixture.network, fixture.edge, fixture.config, 0,
            SnapshotCoordinateService.uniformScale(1.0));
        assertFalse(region.isEmpty());
        // roadWidth 12 → half 6 canvas units at 1:1
        assertTrue(region.contains(new Vec2d(20, 5.5)));
        assertFalse(region.contains(new Vec2d(20, 6.5)));
    }

    /** VCS-T09: 1:4 scale converts block half-width (+ margin) into canvas units. */
    @Test
    void earthworkScale_oneToFourShrinksCorridorToCanvasUnits() {
        // 1 canvas unit = 4 blocks → canvasUnitsPerBlock = 0.25
        Fixture fixture = uniformRoad(12);
        RegionGeometry region = RoadEarthworkCorridorResolver.resolveRegion(
            fixture.network, fixture.edge, fixture.config, 0,
            SnapshotCoordinateService.uniformScale(4.0));
        assertFalse(region.isEmpty());
        // halfWidth blocks=6 → canvas 1.5; total corridor ~3 canvas units
        assertTrue(region.contains(new Vec2d(20, 1.4)));
        assertFalse(region.contains(new Vec2d(20, 2.0)),
            "must not treat block half-width as canvas distance at 1:4");
    }

    /** VCS-T09: variable local width + margin also scales. */
    @Test
    void earthworkScale_variableWidthAndMarginScaleTogether() {
        Fixture fixture = variableRoad();
        var scale14 = SnapshotCoordinateService.uniformScale(4.0);
        RegionGeometry region = RoadEarthworkCorridorResolver.resolveRegion(
            fixture.network, fixture.edge, fixture.config, 2, scale14);
        assertFalse(region.isEmpty());
        // At station ~10: width 6 + margin 2 → half 5 blocks → 1.25 canvas
        assertTrue(region.contains(new Vec2d(10, 1.2)));
        assertFalse(region.contains(new Vec2d(10, 2.0)));
        // At station ~30: width 14 + margin 2 → half 9 blocks → 2.25 canvas
        assertTrue(region.contains(new Vec2d(30, 2.2)));
        assertFalse(region.contains(new Vec2d(30, 3.5)));
    }

    private record Fixture(RoadNetwork network, RoadEdge edge, RoadSystemConfig config) {
    }

    private static Fixture uniformRoad(int roadWidth) {
        RoadSystemConfig config = new RoadSystemConfig("earthwork-scale");
        config.setRoadWidth(roadWidth);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setIncludeBikeLane(false);
        config.setIncludeSlopeBatter(false);
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("scale");
        road.setWidth(roadWidth);
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(40, 0));
        RoadEdge edge = network.createEdge(
            a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());
        return new Fixture(network, edge, config);
    }

    private static Fixture variableRoad() {
        RoadSystemConfig config = new RoadSystemConfig("earthwork-scale-var");
        config.setRoadWidth(6);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setIncludeBikeLane(false);
        config.setIncludeSlopeBatter(false);
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("scale-var");
        road.setWidth(6);
        RoadCrossSection wide = new RoadCrossSection();
        wide.getCarriageway().setWidth(14);
        road.setVariableCrossSections(new RoadVariableCrossSections(List.of(
            StationCrossSection.at(20, wide)
        ), VariableCrossSectionTransitionMode.STEP));
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(40, 0));
        road.setDesignEntryNodeId(a.getId());
        RoadEdge edge = network.createEdge(
            a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());
        return new Fixture(network, edge, config);
    }
}
