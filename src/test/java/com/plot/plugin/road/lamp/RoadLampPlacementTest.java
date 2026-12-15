package com.plot.plugin.road.lamp;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.golden.RoadGoldenHarness;
import com.plot.plugin.road.golden.RoadGoldenScenario;
import com.plot.plugin.road.golden.RoadGoldenScenarioFactory;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.pipeline.corridor.ClearancePurpose;
import com.plot.plugin.road.pipeline.corridor.ColumnKey;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RoadLampPlacementTest {
    private static final RoadLampStyle STYLE = RoadLampPresets.ALL.getFirst().style();
    private static final RoadLampPlacement PLACEMENT =
        new RoadLampPlacement(STYLE, RoadLampPlacement.Sides.BOTH, 8, 0, 2, true, false);

    @Test
    void medianLampRejectsAnIntactTopAboveAMissingMiddle() {
        var result = new RoadGenerationResult(0);
        var base = new BlockPos(0, 64, 0);
        for (int dy = 0; dy <= 3; dy++) {
            var pos = base.up(dy);
            var layer = dy == 0 ? RoadSolidLayer.ROAD : RoadSolidLayer.MEDIAN;
            result.recordExpectedRoadSurface(new ExpectedRoadSurface(pos, "minecraft:stone", layer, "edge"));
            if (dy != 2) {
                result.recordPlacementOverride(pos, "minecraft:air", "minecraft:stone");
                result.placementLayers.put(pos, layer);
            }
        }
        var top = base.up(3);
        var voxels = RoadLampCompiler.position(RoadLampCompiler.compile(STYLE), top.up(), 1, 0);
        result.roadLampCandidates.add(new RoadLampPlanner.Candidate(result.expectedRoadSurfaces.get(top), false, voxels));
        RoadLampPlacementPass.apply(result, Set.of(), pos -> "minecraft:air");
        assertTrue(result.acceptedRoadLamps.isEmpty());
        assertTrue(result.streetlightBlocks.isEmpty());
    }

    @Test
    void supportsStraightCurvedAndSlopedPavement() {
        for (var scenario : List.of(RoadGoldenScenarioFactory.r01StraightFlat(),
                RoadGoldenScenarioFactory.r02Curved(), RoadGoldenScenarioFactory.r06Sloped())) {
            var result = run(scenario).aggregate();
            var bases = result.streetlightBlocks.stream()
                .filter(pos -> result.placementLayers.get(pos.down()) == RoadSolidLayer.SIDEWALK)
                .toList();
            assertFalse(bases.isEmpty(), scenario.toString());
            assertEquals(result.streetlightCount, bases.size());
            for (var base : bases) {
                for (var voxel : RoadLampCompiler.position(RoadLampCompiler.compile(STYLE), base, 1, 0)) {
                    assertEquals(voxel.block(), result.placementRecords.get(voxel.position()).newBlockId);
                }
            }
        }
    }

    @Test
    void curvedRoadKeepsBothRowsOnScheduleWhenPreferredSupportsAreBlocked() {
        var result = run(RoadGoldenScenarioFactory.r02Curved()).aggregate();
        var lamps = List.copyOf(result.acceptedRoadLamps);
        assertEquals(8, lamps.size(), () -> lamps.stream().map(l -> l.support()).toList().toString());
        for (var lamp : lamps) {
            var test = new RoadGenerationResult(10);
            test.roadLampCandidates.add(lamp);
            var choices = new java.util.ArrayList<>(lamp.alternatives());
            choices.add(lamp);
            for (var choice : choices) {
                test.recordExpectedRoadSurface(choice.foundation());
                test.recordPlacementOverride(choice.support(), "minecraft:air", choice.foundation().materialId());
                test.placementLayers.put(choice.support(), choice.supportLayer());
            }
            RoadLampPlacementPass.apply(test, Set.of(), pos ->
                pos.equals(lamp.support().up()) ? "minecraft:stone" : "minecraft:air");
            assertEquals(1, test.streetlightCount, lamp.support().toString());
            var moved = test.acceptedRoadLamps.getFirst().support();
            assertNotEquals(lamp.support(), moved);
            assertTrue(moved.getSquaredDistance(lamp.support()) <= 16);
            assertFalse(test.streetlightBlocks.contains(lamp.support().up()));
        }
    }

    @Test
    void shortConnectedEdgesKeepTheSameLightingScheduleAroundABend() {
        var base = RoadGoldenScenarioFactory.r02Curved();
        var network = new RoadNetwork();
        var road = network.createRoad("arc");
        var point = new Vec2d(40, 0);
        var node = network.createNode(point);
        for (int i = 1; i <= 24; i++) {
            double angle = Math.PI * i / 24;
            var next = new Vec2d(40 * Math.cos(angle), 40 * Math.sin(angle));
            var end = network.createNode(next);
            network.createEdge(node.getId(), end.getId(), List.of(point, next), road.getId());
            node = end;
            point = next;
        }
        var lamps = run(new RoadGoldenScenario("arc", "connected arc", network, base.terrain(), base.config()))
            .aggregate().acceptedRoadLamps;
        var stations = lamps.stream().map(l -> 40 * Math.atan2(l.support().getZ(), l.support().getX()))
            .sorted().toList();
        assertEquals(30, stations.size(), stations::toString);
        // The physical walk may begin at either end of the arc.
        for (int i = 2; i < stations.size(); i++) {
            assertEquals(8, stations.get(i) - stations.get(i - 2), 2.5, stations::toString);
        }
    }

    @Test
    void avoidsIntersectionFootprintsAndTunnelInterior() {
        for (var scenario : List.of(RoadGoldenScenarioFactory.r03TJunction(),
                RoadGoldenScenarioFactory.r04CrossJunction(), RoadGoldenScenarioFactory.r11GradeSeparated())) {
            var preview = run(scenario);
            for (var junction : preview.junctionResults().values()) {
                var reserved = junction.constructionContext().footprint().clearance();
                assertTrue(preview.aggregate().streetlightBlocks.stream()
                    .noneMatch(pos -> reserved.contains(new ColumnKey(pos.getX(), pos.getZ()))));
            }
        }
        var tunnel = run(RoadGoldenScenarioFactory.r09Tunnel()).aggregate();
        assertFalse(tunnel.expectedTunnelLining.isEmpty(), tunnel.constructionTypes.toString());
        var tunnelColumns = tunnel.expectedTunnelLining.stream().map(pos -> pos.getX()).collect(java.util.stream.Collectors.toSet());
        assertTrue(tunnel.streetlightBlocks.stream().noneMatch(pos -> tunnelColumns.contains(pos.getX())),
            () -> tunnel.constructionTypes + " lamps=" + tunnel.streetlightBlocks + " tunnel=" + tunnelColumns);
    }

    @Test
    void followsVariableWidthAndSkipsMissingSidewalkAndShoulder() {
        var variable = RoadGoldenScenarioFactory.r01StraightFlat();
        var road = variable.network().getRoads().values().iterator().next();
        road.setWidth(6);
        var wider = road.getCrossSection().copy();
        wider.getCarriageway().setWidth(14);
        wider.getSidewalk().setEnabled(true);
        wider.getSidewalk().setWidth(3);
        road.setVariableCrossSections(new com.plot.plugin.road.model.section.RoadVariableCrossSections(List.of(
            com.plot.plugin.road.model.section.StationCrossSection.at(12, wider))));
        var result = run(variable).aggregate();
        var bases = result.streetlightBlocks.stream()
            .filter(pos -> result.placementLayers.get(pos.down()) == RoadSolidLayer.SIDEWALK).toList();
        assertEquals(6, bases.size());
        int narrow = bases.stream().filter(pos -> pos.getX() < 12).mapToInt(pos -> Math.abs(pos.getZ())).max().orElseThrow();
        int wide = bases.stream().filter(pos -> pos.getX() >= 12).mapToInt(pos -> Math.abs(pos.getZ())).max().orElseThrow();
        assertTrue(wide > narrow);
        var section = wider.resolve(variable.config());
        assertNull(RoadLampPlanner.supportLayer(section, 1, section.outerBandBlockCount() + 1));

        var noPavement = RoadGoldenScenarioFactory.r01StraightFlat();
        var bare = noPavement.network().getRoads().values().iterator().next();
        bare.setIncludeSidewalk(false);
        bare.getCrossSection().getShoulder().setEnabled(false);
        bare.getCrossSection().getStreetFurniture().setRoadLampPlacement(PLACEMENT);
        assertEquals(0, RoadGoldenHarness.run(noPavement).preview().aggregate().streetlightCount);
    }

    @Test
    void staggeredCantileversPointInwardAtHalfSpacingOffsets() {
        var scenario = RoadGoldenScenarioFactory.r01StraightFlat();
        var road = scenario.network().getRoads().values().iterator().next();
        var cantilever = RoadLampPresets.ALL.get(1).style();
        road.setIncludeSidewalk(true);
        road.setSidewalkWidth(3);
        road.getCrossSection().getStreetFurniture().setRoadLampPlacement(
            new RoadLampPlacement(cantilever, RoadLampPlacement.Sides.STAGGERED, 8, 0, 2, true, false));
        var result = RoadGoldenHarness.run(scenario).preview().aggregate();
        var bases = result.streetlightBlocks.stream().filter(pos ->
            result.placementLayers.get(pos.down()) == RoadSolidLayer.SIDEWALK).toList();
        assertEquals(List.of(4, 8, 12, 16, 20, 24, 28), bases.stream().map(BlockPos::getX).sorted().toList());
        for (var base : bases) {
            int inward = -Integer.signum(base.getZ());
            for (var voxel : RoadLampCompiler.position(RoadLampCompiler.compile(cantilever), base, 0, inward)) {
                assertEquals(voxel.block(), result.placementRecords.get(voxel.position()).newBlockId);
            }
        }
    }

    @Test
    void oddSpacingStaggerAnchorsPreferEarlierHalfGridSample() {
        for (int spacing : List.of(9, 11, 15)) {
            var scenario = RoadGoldenScenarioFactory.r01StraightFlat();
            var road = scenario.network().getRoads().values().iterator().next();
            var cantilever = RoadLampPresets.ALL.get(1).style();
            road.setIncludeSidewalk(true);
            road.setSidewalkWidth(3);
            road.getCrossSection().getStreetFurniture().setRoadLampPlacement(
                new RoadLampPlacement(cantilever, RoadLampPlacement.Sides.STAGGERED, spacing, 0, 2, true, false));
            var result = RoadGoldenHarness.run(scenario).preview().aggregate();
            var xs = result.streetlightBlocks.stream()
                .filter(pos -> result.placementLayers.get(pos.down()) == RoadSolidLayer.SIDEWALK)
                .map(BlockPos::getX)
                .distinct()
                .sorted()
                .toList();
            assertFalse(xs.isEmpty(), () -> "spacing=" + spacing);

            double phase = spacing / 2.0;
            int plannerPhaseAnchor = RoadLampPlanner.nearestStationSample(phase);
            int roundedPhaseAnchor = (int) Math.round(phase);
            assertNotEquals(plannerPhaseAnchor, roundedPhaseAnchor);

            for (int x : xs) {
                boolean left = x % spacing == 0;
                boolean right = false;
                for (int k = -1; k <= xs.getLast() / spacing + 1; k++) {
                    if (x == RoadLampPlanner.nearestStationSample(k * spacing + phase)) {
                        right = true;
                        break;
                    }
                }
                assertTrue(left || right, () -> "spacing=" + spacing + " x=" + x + " xs=" + xs);
            }
            assertTrue(xs.contains(plannerPhaseAnchor) || xs.stream().anyMatch(x -> x % spacing == 0),
                () -> "spacing=" + spacing + " xs=" + xs);
            assertFalse(xs.contains(roundedPhaseAnchor),
                () -> "spacing=" + spacing + " should not use Math.round bias at " + roundedPhaseAnchor + " xs=" + xs);
        }
    }

    @Test
    void curvedCantileversFaceBackTowardTheCarriageway() {
        var scenario = RoadGoldenScenarioFactory.r02Curved();
        var road = scenario.network().getRoads().values().iterator().next();
        var cantilever = RoadLampPresets.ALL.get(1).style();
        road.setIncludeSidewalk(true);
        road.setSidewalkWidth(3);
        road.getCrossSection().getStreetFurniture().setRoadLampPlacement(
            new RoadLampPlacement(cantilever, RoadLampPlacement.Sides.BOTH, 8, 0, 2, true, false));
        var result = RoadGoldenHarness.run(scenario).preview().aggregate();
        var bases = result.streetlightBlocks.stream().filter(pos ->
            result.placementLayers.get(pos.down()) == RoadSolidLayer.SIDEWALK).toList();
        assertFalse(bases.isEmpty());
        int obliqueBases = 0;
        for (var base : bases) {
            double radialX = base.getX() - 15;
            double radialZ = base.getZ();
            if (Math.abs(radialX) < 2 || Math.abs(radialZ) < 2) continue;
            obliqueBases++;
            double radiusError = Math.hypot(radialX, radialZ) - 12.0;
            var tips = result.streetlightBlocks.stream().filter(pos -> pos.getY() == base.getY() + cantilever.height()
                && Math.abs(pos.getX() - base.getX()) + Math.abs(pos.getZ() - base.getZ()) == 3).toList();
            assertTrue(tips.stream().anyMatch(tip -> radiusError
                * (radialX * (tip.getX() - base.getX()) + radialZ * (tip.getZ() - base.getZ())) < 0), base.toString());
        }
        assertTrue(obliqueBases >= 2);
    }

    @Test
    void stationConfigDoesNotOverrideTheRoadLevelLighting() {
        var scenario = RoadGoldenScenarioFactory.r01StraightFlat();
        var road = scenario.network().getRoads().values().iterator().next();
        road.setIncludeSidewalk(true);
        road.setSidewalkWidth(3);
        road.getCrossSection().getStreetFurniture().setRoadLampPlacement(PLACEMENT);
        var station = road.getCrossSection().copy();
        station.getStreetFurniture().setRoadLampPlacement(new RoadLampPlacement(
            RoadLampPresets.ALL.get(1).style(), RoadLampPlacement.Sides.RIGHT, 16, 0, 2, false, false));
        road.setVariableCrossSections(new com.plot.plugin.road.model.section.RoadVariableCrossSections(List.of(
            com.plot.plugin.road.model.section.StationCrossSection.at(12, station))));
        var result = RoadGoldenHarness.run(scenario).preview().aggregate();
        assertEquals(6, result.streetlightCount);
        assertEquals(6 * RoadLampCompiler.compile(STYLE).size(), result.streetlightBlocks.size());
    }

    @Test
    void bridgePlacementIsOptInAndKeepsTheDeckAndItsGuards() {
        var defaultBridge = RoadGoldenScenarioFactory.r08Bridge();
        var disabled = run(defaultBridge).aggregate();
        assertTrue(disabled.constructionTypes.stream().anyMatch(type -> type.isBridgeFamily()),
            disabled.constructionTypes.toString());

        var allowedBridge = RoadGoldenScenarioFactory.r08Bridge();
        var road = allowedBridge.network().getRoads().values().iterator().next();
        road.setIncludeSidewalk(true);
        road.setSidewalkWidth(4);
        road.getCrossSection().getStreetFurniture().setRoadLampPlacement(
            new RoadLampPlacement(STYLE, RoadLampPlacement.Sides.BOTH, 8, 1, 2, true, true));
        var withLamps = RoadGoldenHarness.run(allowedBridge).preview().aggregate();
        assertTrue(withLamps.streetlightCount > disabled.streetlightCount,
            () -> "default=" + disabled.streetlightBlocks + " enabled=" + withLamps.streetlightBlocks);
        for (var pos : withLamps.bridgeBlocks) {
            assertNotEquals(RoadSolidLayer.STREETLIGHT, withLamps.placementLayers.get(pos));
        }
    }

    @Test
    void locatesTopOfRaisedMedian() {
        var scenario = RoadGoldenScenarioFactory.r01StraightFlat();
        var road = scenario.network().getRoads().values().iterator().next();
        // 隔离带只能落在中央标线上：至少双车道 + 双黄，路灯立在标线上方的隔离带顶。
        var section = road.getCrossSection();
        section.getCarriageway().setLaneCount(2);
        section.getCarriageway().setDefaultLaneWidth(3);
        section.getCarriageway().syncDerivedWidth(
            com.plot.plugin.road.model.section.CenterLineStyle.DOUBLE_SOLID, false, 0);
        section.getMarkings().setCenterLineStyle(
            com.plot.plugin.road.model.section.CenterLineStyle.DOUBLE_SOLID);
        section.setMedian(new com.plot.plugin.road.model.section.Median(true, 2, 3, "minecraft:stone_bricks"));
        section.getStreetFurniture().setRoadLampPlacement(
            new RoadLampPlacement(STYLE, RoadLampPlacement.Sides.MEDIAN, 8, 0, 2, true, false));
        var result = RoadGoldenHarness.run(scenario).preview().aggregate();
        var bases = result.streetlightBlocks.stream()
            .filter(pos -> result.placementLayers.get(pos.down()) == RoadSolidLayer.MEDIAN).toList();
        assertEquals(3, bases.size());
        assertTrue(bases.stream().allMatch(pos -> pos.getY() == bases.getFirst().getY()
            && (pos.getZ() == 0 || pos.getZ() == 1)));
    }

    @Test
    void lf01AsymmetricMedianLampsUseMedianSpanNotGeometricZero() {
        var scenario = RoadGoldenScenarioFactory.r01StraightFlat();
        var road = scenario.network().getRoads().values().iterator().next();
        var section = road.getCrossSection();
        section.getCarriageway().setLaneCount(2);
        section.getCarriageway().setLaneWidthAt(0, 2);
        section.getCarriageway().setLaneWidthAt(1, 4);
        section.getMarkings().setCenterLineStyle(
            com.plot.plugin.road.model.section.CenterLineStyle.SINGLE_DASHED);
        section.getMarkings().setLaneDividers(true);
        section.getCarriageway().syncDerivedWidth(
            com.plot.plugin.road.model.section.CenterLineStyle.SINGLE_DASHED, true, 0);
        section.setMedian(new com.plot.plugin.road.model.section.Median(true, 1, 3, "minecraft:stone_bricks"));
        section.getStreetFurniture().setRoadLampPlacement(
            new RoadLampPlacement(STYLE, RoadLampPlacement.Sides.MEDIAN, 8, 0, 2, true, false));
        var resolved = com.plot.plugin.road.model.section.ResolvedCrossSection.resolve(
            section, scenario.config());
        int expectedLat = RoadLampPlanner.medianLateralOffset(resolved);
        assertEquals(resolved.medianMinLateral, expectedLat);
        assertEquals(resolved.medianMaxLateral, expectedLat);
        assertNotEquals(0, expectedLat, "asymmetric 2+4 center seam is not at 0");
        assertEquals(expectedLat, RoadLampPlanner.lateralOffset(resolved, 0, 0));

        var result = RoadGoldenHarness.run(scenario).preview().aggregate();
        var bases = result.streetlightBlocks.stream()
            .filter(pos -> result.placementLayers.get(pos.down()) == RoadSolidLayer.MEDIAN)
            .toList();
        assertFalse(bases.isEmpty(), "median lamps must generate on asymmetric center span");
        assertTrue(bases.stream().allMatch(pos -> pos.getZ() == expectedLat),
            "lamp bases must sit on median column " + expectedLat + ", got "
                + bases.stream().map(BlockPos::getZ).toList());
        assertTrue(bases.stream().noneMatch(pos -> pos.getZ() == 0 && expectedLat != 0),
            "must not anchor at geometric 0 when median is offset");
    }

    @Test
    void lf05OverhangArmMayEnterJunctionColumnIfFoundationIsOutside() {
        var support = new BlockPos(5, 64, 0);
        var voxels = List.of(
            new RoadLampCompiler.Voxel(support.up(), "minecraft:stone"),
            new RoadLampCompiler.Voxel(new BlockPos(0, 70, 0), "minecraft:glowstone"));
        var result = new RoadGenerationResult(10);
        result.recordPlacementOverride(support, "minecraft:dirt", "minecraft:stone");
        result.placementLayers.put(support, RoadSolidLayer.SIDEWALK);
        result.roadLampCandidates.add(sidewalkCandidate(result, support, voxels));
        // Junction excludes XZ=(0,0) which only the high arm occupies — foundation is clear.
        RoadLampPlacementPass.apply(result, Set.of(new ColumnKey(0, 0)), pos -> "minecraft:air");
        assertEquals(1, result.streetlightCount, "high arm over junction column must not reject whole lamp");
        assertEquals(2, result.streetlightBlocks.size());
    }

    @Test
    void lfa05PlannerExclusionPolygonsDoNotRejectNonFoundationArms() {
        List<List<com.plot.api.geometry.Vec2d>> polygons = List.of(List.of(
            new com.plot.api.geometry.Vec2d(-0.5, -0.5),
            new com.plot.api.geometry.Vec2d(0.5, -0.5),
            new com.plot.api.geometry.Vec2d(0.5, 0.5),
            new com.plot.api.geometry.Vec2d(-0.5, 0.5)));
        var armPlan = new com.plot.api.geometry.Vec2d(0, 0);
        assertFalse(RoadLampPlanner.excludedByJunctionPolygon(false, armPlan, polygons),
            "planner must allow high arms over exclusion polygons when foundation is outside");
        assertTrue(RoadLampPlanner.excludedByJunctionPolygon(true, armPlan, polygons));
    }

    @Test
    void aLateConflictRejectsWholeLampAndPreservesUndoBaseline() {
        var support = new BlockPos(2, 64, 2);
        var voxels = RoadLampCompiler.position(RoadLampCompiler.compile(STYLE), support.up(), 1, 0);
        var result = new RoadGenerationResult(10);
        result.recordPlacementOverride(support, "minecraft:dirt", "minecraft:stone");
        result.placementLayers.put(support, RoadSolidLayer.SIDEWALK);
        var blocked = voxels.getLast().position();
        result.recordPlacementOverride(blocked, "minecraft:stone", "minecraft:air");
        result.placementClearancePurposes.put(blocked, ClearancePurpose.TUNNEL_INTERIOR);
        var candidate = sidewalkCandidate(result, support, voxels);
        result.roadLampCandidates.add(candidate);
        RoadLampPlacementPass.apply(result, Set.of(), pos -> "minecraft:air");
        assertEquals(2, result.placementRecords.size());
        assertEquals(0, result.streetlightCount);

        result.placementClearancePurposes.put(blocked, ClearancePurpose.SLOPE_EXCAVATION);
        result.roadLampCandidates.add(candidate);
        RoadLampPlacementPass.apply(result, Set.of(), pos -> "minecraft:air");
        assertEquals(0, result.streetlightCount);

        result.placementClearancePurposes.put(blocked, ClearancePurpose.ROAD_HEADROOM);
        result.roadLampCandidates.add(candidate);
        RoadLampPlacementPass.apply(result, Set.of(), pos -> "minecraft:air");
        assertEquals(1, result.streetlightCount);
        assertEquals("minecraft:stone", result.placementRecords.get(blocked).previousBlockId);
        assertEquals(voxels.stream().map(RoadLampCompiler.Voxel::position).toList(), result.streetlightBlocks);
    }

    @Test
    void intersectingCandidatesFromTwoEdgesOnlyCommitOneCompleteLamp() {
        var shape = RoadLampCompiler.compile(RoadLampPresets.ALL.get(1).style());
        var leftBase = new BlockPos(0, 64, 0);
        var rightBase = new BlockPos(6, 64, 0);
        var left = edgeWithLamp(leftBase, RoadLampCompiler.position(shape, leftBase.up(), 1, 0));
        var right = edgeWithLamp(rightBase, RoadLampCompiler.position(shape, rightBase.up(), -1, 0));
        var merged = new RoadGenerationResult(0);
        merged.mergeFrom(left);
        merged.mergeFrom(right);
        RoadLampPlacementPass.apply(merged, Set.of(), pos -> "minecraft:air");
        assertEquals(1, merged.streetlightCount);
        assertEquals(shape.size(), merged.streetlightBlocks.size());
        assertFalse(merged.placementRecords.containsKey(rightBase.up()));
    }

    @Test
    void nonBearingOrForeignSidewalkCancelsTheWholeLamp() {
        var support = new BlockPos(2, 64, 2);
        var voxels = RoadLampCompiler.position(RoadLampCompiler.compile(STYLE), support.up(), 1, 0);
        var result = edgeWithLamp(support, voxels);
        var lamp = result.roadLampCandidates.getFirst();

        result.recordPlacementOverride(support, "minecraft:air", "minecraft:torch");
        RoadLampPlacementPass.apply(result, Set.of(), pos -> "minecraft:air");
        assertTrue(result.streetlightBlocks.isEmpty());

        result.recordPlacementOverride(support, "minecraft:air", "minecraft:stone");
        result.recordExpectedRoadSurface(new ExpectedRoadSurface(
            support, "minecraft:stone", RoadSolidLayer.SIDEWALK, "other-edge"));
        result.roadLampCandidates.add(lamp);
        RoadLampPlacementPass.apply(result, Set.of(), pos -> "minecraft:air");
        assertTrue(result.streetlightBlocks.isEmpty());
        assertEquals(Set.of(support), result.placementRecords.keySet());
    }

    private static RoadLampPlanner.Candidate sidewalkCandidate(
            RoadGenerationResult result, BlockPos base, List<RoadLampCompiler.Voxel> voxels) {
        var foundation = new ExpectedRoadSurface(base, "minecraft:stone", RoadSolidLayer.SIDEWALK, "edge");
        result.recordExpectedRoadSurface(foundation);
        return new RoadLampPlanner.Candidate(foundation, false, voxels);
    }

    private static RoadGenerationResult edgeWithLamp(BlockPos base, List<RoadLampCompiler.Voxel> voxels) {
        var edge = new RoadGenerationResult(10);
        edge.recordPlacementOverride(base, "minecraft:air", "minecraft:stone");
        edge.placementLayers.put(base, RoadSolidLayer.SIDEWALK);
        edge.roadLampCandidates.add(sidewalkCandidate(edge, base, voxels));
        return edge;
    }

    @Test
    void configurationsSurviveProjectRoundTripAndHistorySnapshots() throws Exception {
        var network = RoadGoldenScenarioFactory.r01StraightFlat().network();
        var road = network.getRoads().values().iterator().next();
        assertNull(RoadNetwork.fromJson(network.toJson()).getRoad(road.getId())
            .getCrossSection().getStreetFurniture().getRoadLampPlacement());
        road.getCrossSection().getStreetFurniture().setRoadLampPlacement(PLACEMENT);
        for (var restored : List.of(RoadNetwork.fromJson(network.toJson()), network.snapshot())) {
            assertEquals(PLACEMENT, restored.getRoad(road.getId())
                .getCrossSection().getStreetFurniture().getRoadLampPlacement());
        }
    }

    private static com.plot.plugin.road.benchmark.RoadBenchmarkHarness.PreviewRun run(RoadGoldenScenario scenario) {
        scenario.network().getRoads().values().forEach(road -> {
            road.setIncludeSidewalk(true);
            road.setSidewalkWidth(3);
            road.getCrossSection().getStreetFurniture().setRoadLampPlacement(PLACEMENT);
        });
        return RoadGoldenHarness.run(scenario).preview();
    }
}
