package com.plot.plugin.road.pipeline.corridor;

import com.plot.api.geometry.Vec2d;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.JunctionPreviewGeometry;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadJunctionGeometry;
import com.plot.plugin.road.RoadNetworkGenerator;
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
 * VCS-T10 / VCSB07: mainWest starts at 6 and is 14 at the junction — that is the distinguishing case.
 */
class VariableJunctionLocalWidthTest {

    @Test
    void mainWest_edgeStartIsNarrow_nodeWidthIsWide() {
        Fixture fixture = crossroads();
        assertEquals(6, edgeStartWidth(fixture, fixture.mainWest),
            "mainWest starts west of the widen station");
        assertEquals(14, nodeWidth(fixture, fixture.mainWest),
            "mainWest at junction must resolve the widened section");
        assertEquals(14, nodeWidth(fixture, fixture.mainEast));
        assertEquals(8, nodeWidth(fixture, fixture.crossNorth));
    }

    @Test
    void alongApproach_differsFromNodeOnWideningArm() {
        Fixture fixture = crossroads();
        // Far from junction (near west end): still base 6.
        int far = RoadModelUtils.resolveCrossSectionAlongApproach(
            fixture.network, fixture.mainWest, fixture.junction.getId(), 35.0, fixture.config)
            .carriagewayWidth;
        int near = RoadModelUtils.resolveCrossSectionAlongApproach(
            fixture.network, fixture.mainWest, fixture.junction.getId(), 2.0, fixture.config)
            .carriagewayWidth;
        assertEquals(6, far, "35m out from junction should still be base width");
        assertEquals(14, near, "2m out from junction should already be widened");
    }

    @Test
    void wideningMainAtJunctionUsesInletWidthNotEdgeStart() {
        Fixture fixture = crossroads();
        assertEquals(6, edgeStartWidth(fixture, fixture.mainWest));
        assertEquals(14, nodeWidth(fixture, fixture.mainWest));

        ToDoubleFunction<RoadEdge> half = JunctionPreviewGeometry.hardSurfaceHalfWidth(
            fixture.network, fixture.config, fixture.junction.getId());
        assertTrue(half.applyAsDouble(fixture.mainWest) > half.applyAsDouble(fixture.crossNorth) - 1e-6,
            "mainWest node half-width must beat crossroad");

        double radius = RoadJunctionGeometry.resolveEffectiveJunctionRadius(
            List.of(fixture.mainWest, fixture.mainEast, fixture.crossNorth, fixture.crossSouth),
            half,
            RoadJunctionGeometry.DEFAULT_JUNCTION_RADIUS);
        assertTrue(radius >= 7.0, "plaza radius must reflect 14-wide inlet, got " + radius);
    }

    @Test
    void openTerrainJunctionNetworkGeneratesFilletPavement() {
        Fixture fixture = crossroads();
        RoadGenerator generator = new RoadGenerator(
            fixture.config,
            IdentityCoordinateService.INSTANCE,
            BlockProjectionHandler.getInstance());
        RoadNetworkGenerator networkGenerator = new RoadNetworkGenerator(generator);
        var preview = networkGenerator.generatePreview(fixture.network, new FlatTerrainSampler(64));
        assertTrue(preview != null && !preview.edgeResults().isEmpty());

        long roadCells = preview.edgeResults().values().stream()
            .flatMap(result -> result.placementLayers.entrySet().stream())
            .filter(entry -> entry.getValue() == RoadSolidLayer.ROAD)
            .count();
        assertTrue(roadCells > 80, "full network preview must stamp multi-arm pavement, got " + roadCells);

        // mainWest must carry both narrow and wide columns (not only the east arm).
        var west = preview.edgeResults().get(fixture.mainWest.getId());
        assertTrue(west != null && !west.placementLayers.isEmpty(), "mainWest must generate");
        boolean hasNarrowBand = west.placementLayers.keySet().stream()
            .anyMatch(pos -> pos.getX() <= -30 && Math.abs(pos.getZ()) <= 3);
        boolean hasWideNearJunction = west.placementLayers.keySet().stream()
            .anyMatch(pos -> pos.getX() >= -8 && pos.getX() <= -1 && Math.abs(pos.getZ()) >= 5);
        assertTrue(hasNarrowBand, "mainWest far approach should keep narrow pavement");
        assertTrue(hasWideNearJunction, "mainWest near junction should widen");

        var junctionBlocks = preview.networkResult().getJunctionResults().get(fixture.junction.getId());
        assertTrue(junctionBlocks != null && !junctionBlocks.isEmpty(),
            "junctionResults must contain plaza / fillet solids");
        var footprint = junctionBlocks.constructionContext() != null
            ? junctionBlocks.constructionContext().footprint()
            : null;
        assertTrue(footprint != null && !footprint.filletAdditions().isEmpty(),
            "widening crossroads must stamp fillet addition columns");
        long junctionRoad = junctionBlocks.getSolids().primitives().stream()
            .filter(p -> p.layer() == RoadSolidLayer.ROAD)
            .count();
        assertTrue(junctionRoad > 20, "junction must pave road cells for fillets/plaza, got " + junctionRoad);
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

    private static int edgeStartWidth(Fixture fixture, RoadEdge edge) {
        return RoadModelUtils.resolveCrossSection(fixture.network, edge, fixture.config).carriagewayWidth;
    }

    private static int nodeWidth(Fixture fixture, RoadEdge edge) {
        return RoadModelUtils.resolveCrossSectionAtNode(
            fixture.network, edge, fixture.junction.getId(), fixture.config).carriagewayWidth;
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
