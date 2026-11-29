package com.plot.plugin.road.pipeline;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.RoadLoopSeam;
import com.plot.plugin.road.model.RoadTopologyMode;
import com.plot.plugin.road.earthwork.RoadEarthworkCorridorResolver;
import com.plot.plugin.road.model.section.RoadCrossSection;
import com.plot.plugin.road.model.section.RoadVariableCrossSections;
import com.plot.plugin.road.model.section.StationCrossSection;
import com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.core.terrain.FlatTerrainSampler;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VariableCrossSectionGenerationTest {

    @Test
    void widerSegmentProducesMoreCarriagewayBlocks() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        config.setRoadWidth(6);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setPathSampleDistance(5.0);

        RoadGenerator generator = new RoadGenerator(
            config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        FlatTerrainSampler terrain = new FlatTerrainSampler(64);

        RoadGenerationResult narrow = generateEdge(generator, buildRoadWithStationAt(200.0, 6), terrain, 0, 100);
        RoadGenerationResult wide = generateEdge(generator, buildRoadWithStationAt(100.0, 14), terrain, 100, 150);

        assertTrue(wide.roadBlocks.size() > narrow.roadBlocks.size());
    }

    @Test
    void crossSectionContextResolvesAlongChainage() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        RoadNetwork network = new RoadNetwork();
        RoadNode n1 = network.createNode(new Vec2d(0, 0));
        RoadNode n2 = network.createNode(new Vec2d(100, 0));
        RoadNode n3 = network.createNode(new Vec2d(150, 0));
        Road road = network.createRoad("r1");
        road.setWidth(6);
        road.setVariableCrossSections(new RoadVariableCrossSections(List.of(
            StationCrossSection.at(100.0, sectionWithWidth(12))
        )));
        RoadEdge tail = network.createEdge(
            n2.getId(), n3.getId(), List.of(new Vec2d(100, 0), new Vec2d(150, 0)), road.getId());
        network.createEdge(
            n1.getId(), n2.getId(), List.of(new Vec2d(0, 0), new Vec2d(100, 0)), road.getId());

        CrossSectionBuildContext context = CrossSectionBuildContext.forEdge(network, tail, config);
        assertTrue(context.isVariable());
        assertTrue(context.resolve(120.0).carriagewayWidth > context.resolve(80.0).carriagewayWidth);
    }

    @Test
    void stepWideningAndNarrowingOnSameEdgeUseTheirOwnColumns() {
        Fixture road = straight(false, VariableCrossSectionTransitionMode.STEP,
            List.of(StationCrossSection.at(20, sectionWithWidth(14)),
                StationCrossSection.at(31.5, sectionWithWidth(10)),
                StationCrossSection.at(41, sectionWithWidth(6))));
        RoadGenerationResult result = road.generate();
        assertWidth(result, 18, 6);
        assertWidth(result, 19, 6);
        assertWidth(result, 20, 14);
        assertWidth(result, 21, 14);
        assertWidth(result, 30, 14);
        assertWidth(result, 32, 10);
        assertWidth(result, 40, 10);
        assertWidth(result, 41, 6);
        assertWidth(result, 42, 6);
        assertTrue(road.context().mandatoryGeometryLocals().contains(31.5));
    }

    @Test
    void smoothWidthAndSidewalkGrowAndShrinkByLocalStation() {
        RoadCrossSection wide = withSidewalk(14, 3, "minecraft:bricks");
        RoadCrossSection narrow = withSidewalk(6, 1, "minecraft:stone");
        wide.getShoulder().setEnabled(true);
        wide.getShoulder().setWidth(3);
        wide.getShoulder().setMaterial("minecraft:andesite");
        narrow.getShoulder().setEnabled(true);
        narrow.getShoulder().setWidth(1);
        narrow.getShoulder().setMaterial("minecraft:cobblestone");
        Fixture road = straight(false, VariableCrossSectionTransitionMode.SMOOTH,
            List.of(StationCrossSection.at(10, narrow), StationCrossSection.at(30, wide),
                StationCrossSection.at(50, narrow)));
        RoadGenerationResult result = road.generate();
        assertWidth(result, 10, 6);
        assertWidth(result, 20, 10);
        assertWidth(result, 30, 14);
        assertWidth(result, 40, 10);
        assertWidth(result, 50, 6);
        assertEquals(2, columnsAt(result, 10, RoadSolidLayer.SIDEWALK).size());
        assertEquals(4, columnsAt(result, 20, RoadSolidLayer.SIDEWALK).size());
        assertEquals(6, columnsAt(result, 30, RoadSolidLayer.SIDEWALK).size());
        assertEquals(4, columnsAt(result, 40, RoadSolidLayer.SIDEWALK).size());
        assertEquals(2, columnsAt(result, 50, RoadSolidLayer.SIDEWALK).size());
        assertEquals(2, columnsAt(result, 10, RoadSolidLayer.SHOULDER).size());
        assertEquals(4, columnsAt(result, 20, RoadSolidLayer.SHOULDER).size());
        assertEquals(6, columnsAt(result, 30, RoadSolidLayer.SHOULDER).size());
        assertEquals(4, columnsAt(result, 40, RoadSolidLayer.SHOULDER).size());
        assertEquals(2, columnsAt(result, 50, RoadSolidLayer.SHOULDER).size());
        assertEquals(Set.of("minecraft:cobblestone"), materialsAt(result, 10, RoadSolidLayer.SHOULDER));
        assertEquals(Set.of("minecraft:andesite"), materialsAt(result, 30, RoadSolidLayer.SHOULDER));
        assertEquals(Set.of("minecraft:stone"), materialsAt(result, 10, RoadSolidLayer.SIDEWALK));
        assertEquals(Set.of("minecraft:bricks"), materialsAt(result, 30, RoadSolidLayer.SIDEWALK));
        assertEquals(Set.of("minecraft:stone"), materialsAt(result, 50, RoadSolidLayer.SIDEWALK));
    }

    @Test
    void reversingEdgeStorageRetainsCanonicalEventsAndPavingColumns() {
        var events = List.of(StationCrossSection.at(19.5, sectionWithWidth(14)),
            StationCrossSection.at(37, sectionWithWidth(6)));
        Fixture forward = straight(false, VariableCrossSectionTransitionMode.STEP, events);
        Fixture reverse = straight(true, VariableCrossSectionTransitionMode.STEP, events);
        assertTrue(reverse.context().mandatoryGeometryLocals().contains(40.5));
        var forwardResult = forward.generate();
        var reverseResult = reverse.generate();
        for (int x = 1; x < 60; x++) {
            assertEquals(columnsAt(forwardResult, x, RoadSolidLayer.ROAD),
                columnsAt(reverseResult, x, RoadSolidLayer.ROAD), "station " + x);
        }
    }

    @Test
    void endpointEventBelongsToItsCanonicalStationOnBothEdges() {
        Fixture road = straight(false, VariableCrossSectionTransitionMode.STEP,
            List.of(StationCrossSection.at(60, sectionWithWidth(14))));
        var tail = road.network.createNode(new Vec2d(80, 0));
        RoadEdge continuation = road.network.createEdge(road.edge.getEndNodeId(), tail.getId(),
            List.of(new Vec2d(60, 0), tail.getPosition()), road.edge.getRoadId());
        assertWidth(road.generate(), 59, 6);
        assertWidth(new Fixture(road.network, continuation, road.config).generate(), 61, 14);
    }

    @Test
    void loopStepUsesDifferentSectionsOnEachSideOfInteriorSeam() {
        Fixture fixture = straight(false, VariableCrossSectionTransitionMode.STEP,
            List.of(StationCrossSection.at(100, sectionWithWidth(14))));
        Road road = fixture.network.getRoadForEdge(fixture.edge);
        road.setTopologyMode(RoadTopologyMode.LOOP);
        var b = fixture.network.createNode(new Vec2d(60, 40));
        var c = fixture.network.createNode(new Vec2d(0, 40));
        fixture.network.createEdge(fixture.edge.getEndNodeId(), b.getId(),
            List.of(new Vec2d(60, 0), b.getPosition()), road.getId());
        fixture.network.createEdge(b.getId(), c.getId(), List.of(b.getPosition(), c.getPosition()), road.getId());
        fixture.network.createEdge(c.getId(), fixture.edge.getStartNodeId(),
            List.of(c.getPosition(), new Vec2d(0, 0)), road.getId());
        road.setLoopSeam(RoadLoopSeam.onSegment(new Vec2d(28.5, 0), fixture.edge.getId(), 28.5 / 60));

        var context = fixture.context();
        assertTrue(context.mandatoryGeometryLocals().stream().anyMatch(local -> Math.abs(local - 28.5) < 1e-6));
        assertEquals(14, context.resolve(context.sectionStationAtGeometryLocal(26)).carriagewayWidth);
        assertEquals(6, context.resolve(context.sectionStationAtGeometryLocal(30)).carriagewayWidth);
        // Seam column ownership: L-side just before seam keeps wide; 0-side on/after is base.
        assertEquals(14, context.resolve(context.sectionStationAtGeometryLocal(28)).carriagewayWidth);
        assertEquals(6, context.resolve(context.sectionStationAtGeometryLocal(29)).carriagewayWidth);
        var result = fixture.generate();
        assertWidth(result, 26, 14);
        assertWidth(result, 28, 14);
        assertWidth(result, 29, 6);
        assertWidth(result, 30, 6);
    }

    @Test
    void loopIntegerSeam_assignsColumnsOnEachSide() {
        Fixture fixture = straight(false, VariableCrossSectionTransitionMode.STEP,
            List.of(StationCrossSection.at(100, sectionWithWidth(14))));
        Road road = fixture.network.getRoadForEdge(fixture.edge);
        road.setTopologyMode(RoadTopologyMode.LOOP);
        var b = fixture.network.createNode(new Vec2d(60, 40));
        var c = fixture.network.createNode(new Vec2d(0, 40));
        fixture.network.createEdge(fixture.edge.getEndNodeId(), b.getId(),
            List.of(new Vec2d(60, 0), b.getPosition()), road.getId());
        fixture.network.createEdge(b.getId(), c.getId(), List.of(b.getPosition(), c.getPosition()), road.getId());
        fixture.network.createEdge(c.getId(), fixture.edge.getStartNodeId(),
            List.of(c.getPosition(), new Vec2d(0, 0)), road.getId());
        road.setLoopSeam(RoadLoopSeam.onSegment(new Vec2d(30, 0), fixture.edge.getId(), 30.0 / 60));

        var context = fixture.context();
        assertEquals(14, context.resolve(context.sectionStationAtGeometryLocal(29)).carriagewayWidth);
        assertEquals(6, context.resolve(context.sectionStationAtGeometryLocal(30)).carriagewayWidth);
        assertEquals(6, context.resolve(context.sectionStationAtGeometryLocal(31)).carriagewayWidth);
        var result = fixture.generate();
        assertWidth(result, 29, 14);
        assertWidth(result, 30, 6);
        assertWidth(result, 31, 6);
    }

    /** VCSC03: non-integer STEP narrowing — final voxel columns, not only resolve(). */
    @Test
    void nonIntegerStepNarrowing_assignsVoxelColumns() {
        Fixture road = straight(false, VariableCrossSectionTransitionMode.STEP,
            List.of(StationCrossSection.at(20.5, sectionWithWidth(14)),
                StationCrossSection.at(35.5, sectionWithWidth(6))));
        var result = road.generate();
        assertWidth(result, 20, 6);
        assertWidth(result, 21, 14);
        assertWidth(result, 35, 14);
        assertWidth(result, 36, 6);
    }

    /** VCSC03: 45° diagonal STEP width change — columns follow world X samples. */
    @Test
    void diagonalStepWidening_retainsLocalColumns() {
        Fixture fixture = straight(false, VariableCrossSectionTransitionMode.STEP,
            List.of(StationCrossSection.at(28.28, sectionWithWidth(14))));
        var start = fixture.network.getNode(fixture.edge.getStartNodeId());
        var end = fixture.network.getNode(fixture.edge.getEndNodeId());
        end.setPosition(new Vec2d(42, 42));
        fixture.edge.setCenterlinePoints(List.of(start.getPosition(), end.getPosition()));
        var result = fixture.generate();
        long narrow = result.placementLayers.entrySet().stream()
            .filter(e -> e.getValue() == RoadSolidLayer.ROAD && e.getKey().getX() <= 10)
            .count();
        long wide = result.placementLayers.entrySet().stream()
            .filter(e -> e.getValue() == RoadSolidLayer.ROAD && e.getKey().getX() >= 25)
            .count();
        assertTrue(narrow > 0, "diagonal approach must pave before STEP");
        assertTrue(wide > narrow, "diagonal after STEP must pave a wider footprint");
    }

    /** VCSC03: reversed LOOP integer seam — same column ownership as forward storage. */
    @Test
    void reverseLoopIntegerSeam_assignsColumnsOnEachSide() {
        // Edge stored end→start (60→0); design entry remains geometric origin (0,0).
        Fixture fixture = straight(true, VariableCrossSectionTransitionMode.STEP,
            List.of(StationCrossSection.at(100, sectionWithWidth(14))));
        Road road = fixture.network.getRoadForEdge(fixture.edge);
        road.setTopologyMode(RoadTopologyMode.LOOP);
        var origin = fixture.network.getNode(road.getDesignEntryNodeId());
        var far = fixture.network.getNode(
            fixture.edge.getStartNodeId().equals(origin.getId())
                ? fixture.edge.getEndNodeId()
                : fixture.edge.getStartNodeId());
        var b = fixture.network.createNode(new Vec2d(60, 40));
        var c = fixture.network.createNode(new Vec2d(0, 40));
        fixture.network.createEdge(far.getId(), b.getId(),
            List.of(far.getPosition(), b.getPosition()), road.getId());
        fixture.network.createEdge(b.getId(), c.getId(), List.of(b.getPosition(), c.getPosition()), road.getId());
        fixture.network.createEdge(c.getId(), origin.getId(),
            List.of(c.getPosition(), origin.getPosition()), road.getId());
        // Reversed edge geometry local 0 is at x=60; seam at world x=30 → local 30.
        road.setLoopSeam(RoadLoopSeam.onSegment(new Vec2d(30, 0), fixture.edge.getId(), 0.5));

        var result = fixture.generate();
        // World columns (not geometry-local indices): west of seam stays wide, on/after is base.
        assertWidth(result, 29, 14);
        assertWidth(result, 30, 6);
        assertWidth(result, 31, 6);
    }

    /** VCSC03: STEP seam changes width, shoulder and material together. */
    @Test
    void stepSeam_changesWidthShoulderAndMaterialTogether() {
        RoadCrossSection wide = withSidewalk(14, 2, "minecraft:bricks");
        wide.getShoulder().setEnabled(true);
        wide.getShoulder().setWidth(2);
        wide.getShoulder().setMaterial("minecraft:andesite");
        wide.getCarriageway().setMaterial("minecraft:smooth_stone");
        RoadCrossSection narrow = withSidewalk(6, 1, "minecraft:stone");
        narrow.getShoulder().setEnabled(true);
        narrow.getShoulder().setWidth(1);
        narrow.getShoulder().setMaterial("minecraft:cobblestone");
        narrow.getCarriageway().setMaterial("minecraft:gravel");
        Fixture road = straight(false, VariableCrossSectionTransitionMode.STEP,
            List.of(StationCrossSection.at(25, wide), StationCrossSection.at(40, narrow)));
        var result = road.generate();
        assertWidth(result, 24, 6);
        assertWidth(result, 25, 14);
        assertWidth(result, 40, 6);
        assertEquals(Set.of("minecraft:andesite"), materialsAt(result, 25, RoadSolidLayer.SHOULDER));
        assertEquals(Set.of("minecraft:cobblestone"), materialsAt(result, 40, RoadSolidLayer.SHOULDER));
        assertEquals(Set.of("minecraft:bricks"), materialsAt(result, 25, RoadSolidLayer.SIDEWALK));
        assertEquals(Set.of("minecraft:stone"), materialsAt(result, 40, RoadSolidLayer.SIDEWALK));
        assertEquals(4, columnsAt(result, 25, RoadSolidLayer.SIDEWALK).size());
        assertEquals(2, columnsAt(result, 40, RoadSolidLayer.SIDEWALK).size());
        assertEquals(4, columnsAt(result, 25, RoadSolidLayer.SHOULDER).size());
        assertEquals(2, columnsAt(result, 40, RoadSolidLayer.SHOULDER).size());
    }

    @Test
    void stepEnterEventsAreProducedBeforeLeave() {
        Fixture fixture = straight(false, VariableCrossSectionTransitionMode.STEP,
            List.of(StationCrossSection.at(20, sectionWithWidth(14))));
        var context = fixture.context();
        // ENTER densify is ownership metadata — force-sample list keeps the leave station only.
        assertTrue(context.mandatoryGeometryLocals().stream()
            .anyMatch(local -> Math.abs(local - 20.0) < 1e-6));
        assertEquals(6, context.resolve(context.sectionStationAtGeometryLocal(19.99)).carriagewayWidth);
        assertEquals(14, context.resolve(context.sectionStationAtGeometryLocal(20.0)).carriagewayWidth);
    }

    @Test
    void invalidVariableDefinition_failsEdgeGeneration() {
        Fixture fixture = straight(false, VariableCrossSectionTransitionMode.STEP,
            List.of(StationCrossSection.at(20, sectionWithWidth(14)),
                StationCrossSection.at(20, sectionWithWidth(6))));
        assertTrue(fixture.context().isVariableInvalid());
        var outcome = new RoadGenerator(fixture.config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance())
            .generateEdgeOutcome(fixture.network, fixture.edge,
                fixture.network.getNode(fixture.edge.getStartNodeId()),
                fixture.network.getNode(fixture.edge.getEndNodeId()),
                new FlatTerrainSampler(64), null);
        assertTrue(outcome.isFailed() || outcome.isSkipped(),
            "illegal VCS must not succeed construction");
    }

    /** Illegal VCS fails its edge/junction but must not poison a separate valid road. */
    @Test
    void illegalVariableSection_skipsOwnJunction_keepsNeighborRoad() {
        var config = new RoadSystemConfig("illegal-isolation");
        config.setRoadWidth(6);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setIncludeSlopeBatter(false);
        config.setPathSampleDistance(5.0);

        RoadNetwork network = new RoadNetwork();
        RoadNode jBad = network.createNode(new Vec2d(0, 0));
        jBad.setManualElevation(64.0);
        RoadNode badWest = network.createNode(new Vec2d(-30, 0));
        RoadNode badEast = network.createNode(new Vec2d(30, 0));
        Road bad = network.createRoad("bad");
        bad.setWidth(6);
        bad.setVariableCrossSections(new RoadVariableCrossSections(List.of(
            StationCrossSection.at(15, sectionWithWidth(14)),
            StationCrossSection.at(15, sectionWithWidth(6))
        ), VariableCrossSectionTransitionMode.STEP));
        RoadEdge badWestEdge = network.createEdge(
            badWest.getId(), jBad.getId(),
            List.of(badWest.getPosition(), jBad.getPosition()), bad.getId());
        network.createEdge(
            jBad.getId(), badEast.getId(),
            List.of(jBad.getPosition(), badEast.getPosition()), bad.getId());

        RoadNode goodA = network.createNode(new Vec2d(0, 40));
        RoadNode goodB = network.createNode(new Vec2d(40, 40));
        Road good = network.createRoad("good");
        good.setWidth(8);
        RoadEdge goodEdge = network.createEdge(
            goodA.getId(), goodB.getId(),
            List.of(goodA.getPosition(), goodB.getPosition()), good.getId());

        var generator = new RoadGenerator(config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        var preview = new com.plot.plugin.road.RoadNetworkGenerator(generator)
            .generatePreview(network, new FlatTerrainSampler(64));

        assertTrue(preview.networkResult().getFailedEdgeIds().contains(badWestEdge.getId())
                || preview.edgeResults().get(badWestEdge.getId()) == null
                || preview.edgeResults().get(badWestEdge.getId()).roadBlocks.isEmpty(),
            "illegal edge must fail or produce no pavement");
        assertTrue(preview.networkResult().getSkippedJunctionIds().contains(jBad.getId())
                || !preview.networkResult().getJunctionResults().containsKey(jBad.getId()),
            "junction attached to illegal edges should be skipped");
        var goodResult = preview.edgeResults().get(goodEdge.getId());
        assertTrue(goodResult != null && goodResult.roadBlocks.size() > 10,
            "neighbor valid road must still generate");
    }

    @Test
    void unequalWidthUProducesPavingOnBothArmsAndRetainsUnobstructedShoulders() {
        var narrow = withSidewalk(6, 2, "minecraft:stone");
        narrow.getShoulder().setEnabled(true);
        narrow.getShoulder().setWidth(2);
        var wide = withSidewalk(14, 2, "minecraft:bricks");
        wide.getShoulder().setEnabled(true);
        wide.getShoulder().setWidth(2);
        var fixture = straight(false, VariableCrossSectionTransitionMode.STEP,
            List.of(StationCrossSection.at(0, narrow), StationCrossSection.at(54, wide)));
        var start = fixture.network.getNode(fixture.edge.getStartNodeId());
        var end = fixture.network.getNode(fixture.edge.getEndNodeId());
        end.setPosition(new Vec2d(0, 14));
        fixture.edge.setCenterlinePoints(List.of(start.getPosition(), new Vec2d(40, 0),
            new Vec2d(40, 14), end.getPosition()));

        var result = fixture.generate();
        for (int x : List.of(10, 15, 20)) {
            var road = columnsAt(result, x, RoadSolidLayer.ROAD);
            var shoulder = columnsAt(result, x, RoadSolidLayer.SHOULDER);
            var sidewalk = columnsAt(result, x, RoadSolidLayer.SIDEWALK);
            assertTrue(road.containsAll(Set.of(-2, -1, 0, 1, 2, 3, 7, 8, 9, 10, 11, 12, 13,
                14, 15, 16, 17, 18, 19, 20)), "carriageways at x=" + x);
            assertTrue(shoulder.containsAll(Set.of(-4, -3, 21, 22)), "outer shoulders at x=" + x);
            assertTrue(sidewalk.containsAll(Set.of(-6, -5, 23, 24)), "outer sidewalks at x=" + x);
            assertFalse(sidewalk.contains(7), "narrow sidewalk must not occupy wide pavement");
        }
    }

    @Test
    void earthworkTracksLocalWidthAndMarginEvenOnReversedEdge() {
        Fixture road = straight(true, VariableCrossSectionTransitionMode.STEP,
            List.of(StationCrossSection.at(20, sectionWithWidth(14)),
                StationCrossSection.at(41, sectionWithWidth(6))));
        var region = RoadEarthworkCorridorResolver.resolveRegion(road.network, road.edge, road.config, 2);
        assertFalse(region.isEmpty());
        assertTrue(region.contains(new Vec2d(10, 5)));
        assertFalse(region.contains(new Vec2d(10, 6)));
        assertTrue(region.contains(new Vec2d(30, 9)));
        assertFalse(region.contains(new Vec2d(30, 10)));
        assertFalse(region.contains(new Vec2d(50, 6)));
    }

    @Test
    void earthworkRejectsAmbiguousVariableStations() {
        Fixture road = straight(false, VariableCrossSectionTransitionMode.STEP,
            List.of(StationCrossSection.at(20, sectionWithWidth(14)),
                StationCrossSection.at(20, sectionWithWidth(6))));
        assertTrue(RoadEarthworkCorridorResolver.resolveRegion(road.network, road.edge, road.config, 2).isEmpty());
    }

    private record Fixture(RoadNetwork network, RoadEdge edge, RoadSystemConfig config) {
        CrossSectionBuildContext context() {
            return CrossSectionBuildContext.forEdge(network, edge, config);
        }

        RoadGenerationResult generate() {
            var generator = new RoadGenerator(config, com.plot.test.world.IdentityCoordinateService.INSTANCE,
                com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
            return generator.generateEdge(network, edge, network.getNode(edge.getStartNodeId()),
                network.getNode(edge.getEndNodeId()), new FlatTerrainSampler(64), null);
        }
    }

    private static Fixture straight(boolean reversed, VariableCrossSectionTransitionMode mode,
                                    List<StationCrossSection> events) {
        var config = new RoadSystemConfig("variable-local");
        config.setRoadWidth(6);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setIncludeBikeLane(false);
        config.setIncludeSlopeBatter(false);
        config.setPathSampleDistance(5.0);
        var network = new RoadNetwork();
        var start = network.createNode(new Vec2d(0, 0));
        var end = network.createNode(new Vec2d(60, 0));
        var road = network.createRoad("local");
        road.setWidth(6);
        road.setDesignEntryNodeId(start.getId());
        road.setVariableCrossSections(new RoadVariableCrossSections(events, mode));
        var from = reversed ? end : start;
        var to = reversed ? start : end;
        return new Fixture(network, network.createEdge(from.getId(), to.getId(),
            List.of(from.getPosition(), to.getPosition()), road.getId()), config);
    }

    private static Set<Integer> columnsAt(RoadGenerationResult result, int x, RoadSolidLayer layer) {
        return result.placementLayers.entrySet().stream()
            .filter(entry -> entry.getKey().getX() == x && entry.getValue() == layer)
            .map(entry -> entry.getKey().getZ())
            .collect(Collectors.toSet());
    }

    private static Set<String> materialsAt(RoadGenerationResult result, int x, RoadSolidLayer layer) {
        return result.placementLayers.entrySet().stream()
            .filter(entry -> entry.getKey().getX() == x && entry.getValue() == layer)
            .map(entry -> result.placementRecords.get(entry.getKey()).newBlockId)
            .collect(Collectors.toSet());
    }

    private static void assertWidth(RoadGenerationResult result, int station, int width) {
        var actual = columnsAt(result, station, RoadSolidLayer.ROAD);
        Set<Integer> expected = java.util.stream.IntStream.rangeClosed(
            com.plot.plugin.road.RoadDimensionUtils.minLateralOffset(width),
            com.plot.plugin.road.RoadDimensionUtils.maxLateralOffset(width)).boxed().collect(Collectors.toSet());
        assertEquals(expected, actual, "carriageway columns at station " + station);
    }

    private static RoadCrossSection withSidewalk(int width, int sidewalkWidth, String material) {
        var section = sectionWithWidth(width);
        section.getSidewalk().setEnabled(true);
        section.getSidewalk().setWidth(sidewalkWidth);
        section.getSidewalk().setMaterial(material);
        return section;
    }

    private static RoadGenerationResult generateEdge(
            RoadGenerator generator,
            RoadNetwork network,
            FlatTerrainSampler terrain,
            double stationStart,
            double stationEnd) {
        RoadEdge edge = network.getEdges().values().stream()
            .filter(candidate -> {
                double start = com.plot.plugin.road.station.RoadStationing.segmentStartStation(
                    network, network.getRoad(candidate.getRoadId()), candidate.getId());
                return start >= stationStart - 1e-6 && start < stationEnd - 1e-6;
            })
            .findFirst()
            .orElseThrow();
        RoadNode start = network.getNode(edge.getStartNodeId());
        RoadNode end = network.getNode(edge.getEndNodeId());
        return generator.generateEdge(network, edge, start, end, terrain, null);
    }

    private static RoadNetwork buildRoadWithStationAt(double stationMeters, int widthAtStation) {
        RoadNetwork network = new RoadNetwork();
        RoadNode n1 = network.createNode(new Vec2d(0, 0));
        RoadNode n2 = network.createNode(new Vec2d(100, 0));
        RoadNode n3 = network.createNode(new Vec2d(150, 0));
        Road road = network.createRoad("var");
        road.setWidth(6);
        road.setVariableCrossSections(new RoadVariableCrossSections(List.of(
            StationCrossSection.at(stationMeters, sectionWithWidth(widthAtStation))
        )));
        network.createEdge(
            n1.getId(), n2.getId(), List.of(new Vec2d(0, 0), new Vec2d(100, 0)), road.getId());
        network.createEdge(
            n2.getId(), n3.getId(), List.of(new Vec2d(100, 0), new Vec2d(150, 0)), road.getId());
        return network;
    }

    private static RoadCrossSection sectionWithWidth(int width) {
        RoadCrossSection section = new RoadCrossSection();
        section.getCarriageway().setWidth(width);
        return section;
    }
}
