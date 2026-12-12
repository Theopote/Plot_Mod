package com.plot.plugin.road.pipeline.profile;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.model.RoadNetwork;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AutomaticNodeElevationContinuityTest {
    @Test
    void movesSoftEndpointsAsWellAsInteriorNodesIntoOneFeasibleRoad() {
        var f = fixture();
        var solved = AutomaticNodeElevationContinuity.project(f.network, f.constraints, f.heights);
        assertTrue(Math.abs(solved.get(f.a) - solved.get(f.b)) <= 1);
        assertTrue(Math.abs(solved.get(f.b) - solved.get(f.c)) <= 1);
        assertNotEquals(80, solved.get(f.a));
        assertNotEquals(40, solved.get(f.c));
    }

    @Test
    void oneHardAnchorDrivesSoftNodesWithoutMovingTheUserLock() {
        var f = fixture();
        f.network.getNode(f.a).setManualElevation(80.0);
        var solved = AutomaticNodeElevationContinuity.project(f.network, f.constraints, f.heights);
        assertEquals(80, solved.get(f.a));
        assertTrue(solved.get(f.b) >= 79);
        assertTrue(solved.get(f.c) >= 78);
    }

    @Test
    void conflictingHardAnchorsAreNotSilentlyChanged() {
        var f = fixture();
        f.network.getNode(f.a).setManualElevation(80.0);
        f.network.getNode(f.c).setManualElevation(40.0);
        assertEquals(f.heights, AutomaticNodeElevationContinuity.project(f.network, f.constraints, f.heights));
    }

    @Test
    void softFreeNodeAdjacentToGradeSeparatedOverpassLiftsIntoFeasibleApproachRange() {
        var network = new RoadNetwork();
        var overpassRoad = network.createRoad("overpass");
        var underpassRoad = network.createRoad("underpass");
        var freeStart = network.createNode(new Vec2d(0, 0));
        var gsJunction = network.createNode(new Vec2d(100, 0));
        var freeEnd = network.createNode(new Vec2d(200, 0));
        var underStart = network.createNode(new Vec2d(100, -50));
        var underEnd = network.createNode(new Vec2d(100, 50));
        network.createEdge(freeStart.getId(), gsJunction.getId(),
            List.of(freeStart.getPosition(), gsJunction.getPosition()), overpassRoad.getId());
        network.createEdge(gsJunction.getId(), freeEnd.getId(),
            List.of(gsJunction.getPosition(), freeEnd.getPosition()), overpassRoad.getId());
        network.createEdge(underStart.getId(), gsJunction.getId(),
            List.of(underStart.getPosition(), gsJunction.getPosition()), underpassRoad.getId());
        network.createEdge(gsJunction.getId(), underEnd.getId(),
            List.of(gsJunction.getPosition(), underEnd.getPosition()), underpassRoad.getId());
        network.setNodeGradeSeparation(gsJunction.getId(), true, overpassRoad.getId(), 9.0);

        var constraints = Map.of(
            freeStart.getId(), List.of(new JunctionFeasibleElevationResolver.ApproachConstraint(gsJunction.getId(), 100, 10)),
            freeEnd.getId(), List.of(new JunctionFeasibleElevationResolver.ApproachConstraint(gsJunction.getId(), 100, 10)));
        var heights = new LinkedHashMap<>(Map.of(
            freeStart.getId(), 73,
            gsJunction.getId(), 87,
            freeEnd.getId(), 92));
        var gsAnchors = List.of(
            new AutomaticNodeElevationContinuity.GradeSeparatedBoundaryAnchor(freeStart.getId(), 96, 10),
            new AutomaticNodeElevationContinuity.GradeSeparatedBoundaryAnchor(freeEnd.getId(), 96, 10));

        var solved = AutomaticNodeElevationContinuity.project(network, constraints, heights, gsAnchors);
        // freeStart (73) was 23 blocks below overpass target 96 (maxRise=10), so it lifts to 86;
        // freeEnd (92) is already within 10 blocks of 96, so it stays at 92; gsJunction stays 87.
        assertEquals(86, solved.get(freeStart.getId()));
        assertEquals(92, solved.get(freeEnd.getId()));
        assertEquals(87, solved.get(gsJunction.getId()));
    }

    private record Fixture(RoadNetwork network,
            Map<String, List<JunctionFeasibleElevationResolver.ApproachConstraint>> constraints,
            Map<String, Integer> heights, String a, String b, String c) { }

    private static Fixture fixture() {
        var network = new RoadNetwork();
        var road = network.createRoad("auto");
        var a = network.createNode(new Vec2d(0, 0));
        var b = network.createNode(new Vec2d(20, 0));
        var c = network.createNode(new Vec2d(40, 0));
        network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());
        network.createEdge(b.getId(), c.getId(), List.of(b.getPosition(), c.getPosition()), road.getId());
        var constraints = Map.of(
            a.getId(), List.of(new JunctionFeasibleElevationResolver.ApproachConstraint(b.getId(), 20, 5)),
            b.getId(), List.of(new JunctionFeasibleElevationResolver.ApproachConstraint(a.getId(), 20, 5),
                new JunctionFeasibleElevationResolver.ApproachConstraint(c.getId(), 20, 5)),
            c.getId(), List.of(new JunctionFeasibleElevationResolver.ApproachConstraint(b.getId(), 20, 5)));
        return new Fixture(network, constraints,
            new LinkedHashMap<>(Map.of(a.getId(), 80, b.getId(), 60, c.getId(), 40)), a.getId(), b.getId(), c.getId());
    }
}
