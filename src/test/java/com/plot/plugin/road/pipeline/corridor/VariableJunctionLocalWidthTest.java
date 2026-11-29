package com.plot.plugin.road.pipeline.corridor;

import com.plot.api.geometry.Vec2d;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.JunctionPreviewGeometry;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadJunctionGeometry;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadModelUtils;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.RoadCrossSection;
import com.plot.plugin.road.model.section.RoadVariableCrossSections;
import com.plot.plugin.road.model.section.StationCrossSection;
import com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.test.world.IdentityCoordinateService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.ToDoubleFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * VCS-T10: main 6→14 meets crossroad 8; junction consumers use node/inlet local width.
 */
class VariableJunctionLocalWidthTest {

    @Test
    void wideningMainAtJunctionUsesInletWidthNotEdgeStart() {
        Fixture fixture = crossroads();
        ResolvedAtNode wide = inletWidth(fixture, fixture.mainEast, fixture.junction.getId());
        ResolvedAtNode cross = inletWidth(fixture, fixture.crossNorth, fixture.junction.getId());
        assertEquals(14, wide.width, "main inlet at junction must be widened section");
        assertEquals(8, cross.width);

        ToDoubleFunction<RoadEdge> half = JunctionPreviewGeometry.hardSurfaceHalfWidth(
            fixture.network, fixture.config, fixture.junction.getId());
        assertTrue(half.applyAsDouble(fixture.mainEast) > half.applyAsDouble(fixture.crossNorth) - 1e-6);

        double radius = RoadJunctionGeometry.resolveEffectiveJunctionRadius(
            List.of(fixture.mainWest, fixture.mainEast, fixture.crossNorth, fixture.crossSouth),
            half,
            RoadJunctionGeometry.DEFAULT_JUNCTION_RADIUS);
        assertTrue(radius >= 7.0, "plaza radius must reflect 14-wide inlet, got " + radius);
    }

    @Test
    void openTerrainJunctionStillGeneratesPavement() {
        Fixture fixture = crossroads();
        RoadGenerator generator = new RoadGenerator(
            fixture.config,
            IdentityCoordinateService.INSTANCE,
            BlockProjectionHandler.getInstance());
        var result = generator.generateEdge(
            fixture.network,
            fixture.mainEast,
            fixture.junction,
            fixture.east,
            new FlatTerrainSampler(64),
            null);
        long roadCells = result.placementLayers.values().stream()
            .filter(layer -> layer == RoadSolidLayer.ROAD)
            .count();
        assertTrue(roadCells > 20, "widening approach must stamp pavement");
    }

    private record Fixture(
            RoadNetwork network,
            RoadSystemConfig config,
            RoadNode junction,
            RoadNode west,
            RoadNode east,
            RoadNode north,
            RoadNode south,
            RoadEdge mainWest,
            RoadEdge mainEast,
            RoadEdge crossNorth,
            RoadEdge crossSouth) {
    }

    private record ResolvedAtNode(int width) {
    }

    private static ResolvedAtNode inletWidth(Fixture fixture, RoadEdge edge, String nodeId) {
        return new ResolvedAtNode(
            RoadModelUtils.resolveCrossSectionAtNode(
                fixture.network, edge, nodeId, fixture.config).carriagewayWidth);
    }

    private static Fixture crossroads() {
        RoadSystemConfig config = new RoadSystemConfig("vcs-junction");
        config.setRoadWidth(6);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setIncludeBikeLane(false);
        config.setIncludeSlopeBatter(false);
        config.setDefaultCornerRadius(4.0f);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setManualElevation(64.0);
        junction.setCornerRadius(4.0);
        RoadNode west = network.createNode(new Vec2d(-40, 0));
        RoadNode east = network.createNode(new Vec2d(40, 0));
        RoadNode north = network.createNode(new Vec2d(0, 40));
        RoadNode south = network.createNode(new Vec2d(0, -40));

        Road main = network.createRoad("main");
        main.setWidth(6);
        main.setDesignEntryNodeId(west.getId());
        RoadCrossSection wide = new RoadCrossSection();
        wide.getCarriageway().setWidth(14);
        main.setVariableCrossSections(new RoadVariableCrossSections(List.of(
            StationCrossSection.at(30, wide)
        ), VariableCrossSectionTransitionMode.STEP));

        Road cross = network.createRoad("cross");
        cross.setWidth(8);

        RoadEdge mainWest = network.createEdge(
            west.getId(), junction.getId(),
            List.of(west.getPosition(), junction.getPosition()), main.getId());
        RoadEdge mainEast = network.createEdge(
            junction.getId(), east.getId(),
            List.of(junction.getPosition(), east.getPosition()), main.getId());
        RoadEdge crossNorth = network.createEdge(
            junction.getId(), north.getId(),
            List.of(junction.getPosition(), north.getPosition()), cross.getId());
        RoadEdge crossSouth = network.createEdge(
            south.getId(), junction.getId(),
            List.of(south.getPosition(), junction.getPosition()), cross.getId());

        return new Fixture(
            network, config, junction, west, east, north, south,
            mainWest, mainEast, crossNorth, crossSouth);
    }
}
