package com.plot.plugin.road.pipeline.e2e;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.golden.RoadGoldenHarness;
import com.plot.plugin.road.golden.RoadGoldenScenario;
import com.plot.plugin.road.golden.RoadGoldenScenarioFactory;
import com.plot.plugin.road.lamp.RoadLampPlacement;
import com.plot.plugin.road.lamp.RoadLampPresets;
import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.model.section.Median;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
import com.plot.plugin.road.pipeline.corridor.FinalPlacementAcceptanceValidator;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class Phase2532MedianFacilityJointAcceptanceTest {
    @Test
    void medianDesignSurvivesLightingToggleAndDetectsMissingTop() {
        var fixture = RoadGoldenScenarioFactory.r01StraightFlat();
        var road = fixture.network().getRoads().values().iterator().next();
        road.setLaneCount(2);
        road.setCenterLineStyle(CenterLineStyle.DOUBLE_SOLID);
        road.getCrossSection().setMedian(new Median(true, 2, 3, "minecraft:stone_bricks"));
        var dark = RoadGoldenHarness.run(fixture).preview().aggregate();
        var planned = medianDesign(dark);
        assertFalse(planned.isEmpty());
        road.getCrossSection().getStreetFurniture().setRoadLampPlacement(new RoadLampPlacement(
            RoadLampPresets.ALL.getFirst().style(), RoadLampPlacement.Sides.MEDIAN, 8, 0, 2, true, false));
        var lit = RoadGoldenHarness.run(fixture).preview().aggregate();
        assertEquals(planned, medianDesign(lit));
        assertFalse(lit.acceptedRoadLamps.isEmpty());
        assertEquals(0, lit.finalMedianMismatchCount);
        assertEquals(0, lit.unsupportedFinalMedianColumnCount);
        for (var lamp : lit.acceptedRoadLamps) {
            assertTrue(planned.contains(lamp.foundation()));
            assertFalse(planned.stream().anyMatch(cell -> cell.position().equals(lamp.support().up())));
            for (var voxel : lamp.voxels()) {
                assertEquals(voxel.block(), lit.placementRecords.get(voxel.position()).newBlockId);
            }
        }
        var top = lit.acceptedRoadLamps.getFirst().support();
        lit.placementRecords.remove(top);
        lit.placementLayers.remove(top);
        FinalPlacementAcceptanceValidator.applyToAggregate(lit);
        assertEquals(1, lit.finalMedianMismatchCount);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(lit));
    }

    @Test
    void centralTracksSuppressLegacyRaisedMedianAndItsLamps() {
        var fixture = RoadGoldenScenarioFactory.r01StraightFlat();
        var road = fixture.network().getRoads().values().iterator().next();
        road.setLaneCount(2);
        road.setCenterLineStyle(CenterLineStyle.RAIL);
        road.getCrossSection().setMedian(new Median(true, 1, 3, "minecraft:stone_bricks"));
        road.getCrossSection().getStreetFurniture().setRoadLampPlacement(new RoadLampPlacement(
            RoadLampPresets.ALL.getFirst().style(), RoadLampPlacement.Sides.MEDIAN, 8, 0, 2, true, false));
        var result = RoadGoldenHarness.run(fixture).preview().aggregate();
        assertTrue(medianDesign(result).isEmpty());
        assertFalse(result.placementLayers.containsValue(RoadSolidLayer.MEDIAN));
        assertTrue(result.acceptedRoadLamps.isEmpty());
        assertFalse(result.expectedRailRuns.isEmpty());

        road.setIncludeSidewalk(true);
        road.setSidewalkWidth(3);
        road.getCrossSection().getStreetFurniture().setRoadLampPlacement(new RoadLampPlacement(
            RoadLampPresets.ALL.getFirst().style(), RoadLampPlacement.Sides.BOTH, 8, 1, 2, true, false));
        var roadside = RoadGoldenHarness.run(fixture).preview().aggregate();
        assertFalse(roadside.acceptedRoadLamps.isEmpty());
        assertTrue(roadside.acceptedRoadLamps.stream().allMatch(lamp ->
            lamp.supportLayer() == RoadSolidLayer.SIDEWALK || lamp.supportLayer() == RoadSolidLayer.SHOULDER));
        assertFalse(roadside.expectedRailRuns.isEmpty());
        assertTrue(roadside.railBlockCount > 1);
        assertEquals(1, roadside.railComponentCount);
        assertEquals(0, roadside.railRunBreakCount);
        assertEquals(0, roadside.railExpectedRunBreakCount);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode.class)
    void medianHeightTransitionSeatsCompleteLampsOnBothHeights(
            com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode mode) {
        var fixture = RoadGoldenScenarioFactory.r01StraightFlat();
        var road = fixture.network().getRoads().values().iterator().next();
        road.setLaneCount(2);
        road.setCenterLineStyle(CenterLineStyle.DOUBLE_SOLID);
        var high = road.getCrossSection();
        high.setMedian(new Median(true, 2, 3, "minecraft:stone_bricks"));
        high.getStreetFurniture().setRoadLampPlacement(new RoadLampPlacement(
            RoadLampPresets.ALL.getFirst().style(), RoadLampPlacement.Sides.MEDIAN, 8, 0, 2, true, false));
        var low = high.copy();
        low.getCarriageway().setLaneWidthAt(0, 4);
        low.getCarriageway().setLaneWidthAt(1, 6);
        low.getCarriageway().syncDerivedWidth(CenterLineStyle.DOUBLE_SOLID, false, 0);
        low.setMedian(new Median(true, 2, 1, "minecraft:polished_andesite"));
        var edge = fixture.network().getEdges().values().iterator().next();
        road.setDesignEntryNodeId(edge.getStartNodeId());
        road.setVariableCrossSections(new com.plot.plugin.road.model.section.RoadVariableCrossSections(
            java.util.List.of(com.plot.plugin.road.model.section.StationCrossSection.at(8, high.copy()),
                com.plot.plugin.road.model.section.StationCrossSection.at(16, low)), mode));
        var result = RoadGoldenHarness.run(fixture).preview().aggregate();
        Set<Integer> heights = new java.util.HashSet<>();
        for (var lamp : result.acceptedRoadLamps) {
            int height = 0;
            var pos = lamp.support();
            while (result.placementLayers.get(pos) == RoadSolidLayer.MEDIAN) {
                height++;
                pos = pos.down();
            }
            heights.add(height);
            if (height == 1 && lamp.support().getX() >= 16) {
                assertEquals("minecraft:polished_andesite", lamp.foundation().materialId());
            }
            for (var voxel : lamp.voxels()) {
                assertEquals(voxel.block(), result.placementRecords.get(voxel.position()).newBlockId);
            }
        }
        assertTrue(heights.containsAll(Set.of(1, 3)), () -> "lamp foundation heights: " + heights);
        assertEquals(0, result.finalMedianMismatchCount);
    }

    @Test
    void slopeAndBendsKeepMarkingsAtThePavementElevation() {
        var flat = RoadGoldenScenarioFactory.r01StraightFlat();
        var network = new RoadNetwork();
        var road = network.createRoad("sloped-median");
        road.setLaneCount(3);
        road.setCenterLineStyle(CenterLineStyle.DOUBLE_SOLID);
        road.getCrossSection().setMedian(new Median(true, 2, 2, "minecraft:stone_bricks"));
        var points = List.of(new Vec2d(0, 0), new Vec2d(12, 5), new Vec2d(23, 6), new Vec2d(35, 0));
        var start = network.createNode(points.getFirst());
        var end = network.createNode(points.getLast());
        start.setManualElevation(64.0, ManualElevationOrigin.USER);
        end.setManualElevation(68.0, ManualElevationOrigin.USER);
        network.createEdge(start.getId(), end.getId(), points, road.getId());
        var result = RoadGoldenHarness.run(new RoadGoldenScenario(
            "P2532-sloped-markings", "sloped median and markings", network, flat.terrain(), flat.config()))
            .preview().aggregate();
        var markings = result.placementLayers.entrySet().stream()
            .filter(entry -> entry.getValue() == RoadSolidLayer.MARKING).map(java.util.Map.Entry::getKey).toList();
        assertFalse(markings.isEmpty());
        assertTrue(markings.stream().map(pos -> pos.getY()).distinct().count() > 1);
        assertTrue(markings.stream().allMatch(pos -> {
            var pavement = result.expectedRoadSurfaces.get(pos);
            return pavement != null && pavement.isCarriageway();
        }));
        assertTrue(markings.stream().anyMatch(pos -> result.placementLayers.get(pos.up()) == RoadSolidLayer.MEDIAN));
        assertEquals(0, result.finalMedianMismatchCount);
    }

    private static Set<ExpectedRoadSurface> medianDesign(RoadGenerationResult result) {
        return result.expectedRoadSurfaces.values().stream()
            .filter(cell -> cell.layer() == RoadSolidLayer.MEDIAN).collect(Collectors.toSet());
    }
}
