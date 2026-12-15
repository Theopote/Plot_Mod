package com.plot.plugin.road.pipeline.e2e;

import com.plot.api.geometry.Vec2d;
import com.plot.core.command.BlockRecord;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.golden.RoadGoldenHarness;
import com.plot.plugin.road.golden.RoadGoldenScenario;
import com.plot.plugin.road.golden.RoadGoldenScenarioFactory;
import com.plot.plugin.road.RoadPlacementSeamAssertions;
import com.plot.plugin.road.RoadPlacementSeamAssertions.StationPavement;
import com.plot.plugin.road.lamp.RoadLampCompiler;
import com.plot.plugin.road.lamp.RoadLampPlacement;
import com.plot.plugin.road.lamp.RoadLampPlanner;
import com.plot.plugin.road.lamp.RoadLampPresets;
import com.plot.plugin.road.lamp.RoadLampStyle;
import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.model.section.Median;
import com.plot.plugin.road.model.section.RoadCrossSection;
import com.plot.plugin.road.model.section.RoadVariableCrossSections;
import com.plot.plugin.road.model.section.StationCrossSection;
import com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode;
import com.plot.plugin.road.pipeline.corridor.ColumnKey;
import com.plot.plugin.road.pipeline.corridor.FinalPlacementAcceptanceValidator;
import com.plot.plugin.road.pipeline.corridor.RoadPavementSupportMaterials;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.5.3.1 — bridge × guardrail × streetlight joint acceptance on the production harness.
 * <p>
 * Does not invent new architecture: asserts structural support, non-overwrite of deck, and
 * lamp foundations after full preview (cross-section → rasterize → seal → lamp pass → acceptance).
 */
class Phase2531BridgeFacilityJointAcceptanceTest {

    private static final RoadLampStyle STYLE = RoadLampPresets.ALL.getFirst().style();

    @Test
    void straightBridgeKeepsSupportedGuardrailsAndOptInDeckLamps() {
        RoadGenerationResult result = runBridgeWithFacilities(RoadGoldenScenarioFactory.r08Bridge());
        assertBridgeFamily(result);
        assertSupportedGuardrailsOnDeckSpan(result, 10, 20);
        assertOptInLampsDoNotOverwriteDeck(result);
        assertLampBasesHaveSupport(result);
        assertEquals(0, result.unsupportedPavementCount);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void curvedBridgeKeepsContinuousGuardrailsWithOptInLamps(boolean reverseBends) {
        // Same X-aligned arc + valley used by GuardrailMedianGeometryAcceptanceTest, plus opt-in lamps.
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("curve-bridge");
        List<Vec2d> arc = reverseBends ? List.of(
            new Vec2d(0, 0), new Vec2d(8, 0), new Vec2d(14, 2),
            new Vec2d(20, 2), new Vec2d(26, 0), new Vec2d(30, 0)) : List.of(
            new Vec2d(0, 0),
            new Vec2d(8, 0),
            new Vec2d(16, 4),
            new Vec2d(24, 4),
            new Vec2d(30, 0));
        RoadNode start = network.createNode(arc.getFirst());
        RoadNode end = network.createNode(arc.getLast());
        network.createEdge(start.getId(), end.getId(), arc, road.getId());

        RoadSystemConfig config = RoadGoldenScenarioFactory.r08Bridge().config();
        RoadGoldenScenario scenario = new RoadGoldenScenario(
            "P2531-curve-bridge",
            "curved bridge facilities",
            network,
            valleyTerrain(),
            config);
        RoadGenerationResult result = runBridgeWithFacilities(scenario);
        assertBridgeFamily(result);
        assertContinuousRails(result, 10, 20);
        assertSupportedGuardrailsOnDeckSpan(result, 10, 20);
        assertOptInLampsDoNotOverwriteDeck(result);
        assertLampBasesHaveSupport(result);
        assertEquals(0, result.unsupportedPavementCount,
            "curved bridge deck must stay supported with lamps+guardrails");
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result));
    }

    @Test
    void enabledApproachLampsRespectBridgeOptIn() {
        RoadGoldenScenario scenario = longBridgeApproaches();
        for (Road road : scenario.network().getRoads().values()) {
            road.setIncludeBridgeGuardrail(true);
            road.setIncludeSidewalk(true);
            road.setSidewalkWidth(3);
            road.getCrossSection().getStreetFurniture().setRoadLampPlacement(
                new RoadLampPlacement(STYLE, RoadLampPlacement.Sides.BOTH, 8, 1, 2, true, false));
        }
        RoadGenerationResult disabled = RoadGoldenHarness.run(scenario).preview().aggregate();
        assertBridgeFamily(disabled);
        assertLampBasesHaveSupport(disabled);
        assertTrue(disabled.acceptedRoadLamps.stream().anyMatch(lamp -> lamp.support().getX() < 16));
        assertTrue(disabled.acceptedRoadLamps.stream().anyMatch(lamp -> lamp.support().getX() > 44));
        assertTrue(disabled.acceptedRoadLamps.stream().noneMatch(lamp ->
            lamp.bridgeDeck() || (lamp.support().getX() >= 24 && lamp.support().getX() <= 36)));
        var enabled = runBridgeWithFacilities(scenario);
        assertOptInLampsDoNotOverwriteDeck(enabled);
        assertTrue(enabled.acceptedRoadLamps.stream().anyMatch(lamp ->
            lamp.bridgeDeck() && lamp.support().getX() >= 24 && lamp.support().getX() <= 36));
    }

    @ParameterizedTest
    @EnumSource(VariableCrossSectionTransitionMode.class)
    void widthTransitionKeepsSupportedRailsAndOptInLamps(VariableCrossSectionTransitionMode mode) {
        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(60, 0));
        start.setManualElevation(64.0, ManualElevationOrigin.USER);
        end.setManualElevation(70.0, ManualElevationOrigin.USER);
        Road road = network.createRoad("bridge-step");
        // Match GMC04 STEP geometry; enable sidewalk + lamps as the joint facility under test.
        RoadCrossSection narrow = carriagewaySection(6, true);
        RoadCrossSection wide = carriagewaySection(18, true);
        road.setCrossSection(narrow.copy());
        road.setIncludeBridgeGuardrail(true);
        road.setIncludeSidewalk(true);
        road.setSidewalkWidth(2);
        road.setDesignEntryNodeId(start.getId());
        road.setVariableCrossSections(new RoadVariableCrossSections(
            List.of(StationCrossSection.at(12, wide), StationCrossSection.at(18.5, narrow)),
            mode));
        road.getCrossSection().getStreetFurniture().setRoadLampPlacement(
            new RoadLampPlacement(STYLE, RoadLampPlacement.Sides.BOTH, 8, 1, 2, true, true));
        network.createEdge(start.getId(), end.getId(),
            List.of(start.getPosition(), end.getPosition()), road.getId());

        RoadSystemConfig config = new RoadSystemConfig("P2531-step-bridge");
        config.setTerrainStyle(com.plot.plugin.road.terrain.RoadTerrainStyle.SMOOTH);
        config.setIncludeSlopeBatter(false);
        config.setIncludeShoulder(false);
        config.setIncludeBikeLane(false);
        config.setIncludeBridgeGuardrail(true);
        config.setPathSampleDistance(2.0);
        RoadGenerationResult result = RoadGoldenHarness.run(
            new RoadGoldenScenario("P2531-step-bridge", "STEP widen/narrow bridge facilities",
                network, valleyTerrain(), config)).preview().aggregate();

        assertBridgeFamily(result);
        assertSupportedGuardrailsOnDeckSpan(result, 10, 20);
        assertContinuousRails(result, 10, 20);
        assertOptInLampsDoNotOverwriteDeck(result);
        assertLampBasesHaveSupport(result);
        assertEquals(0, result.unsupportedPavementCount,
            "STEP widen/narrow must keep deck/sidewalk supported");
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result));
    }

    @Test
    void slopedBridgeFollowsLocalPavementHeight() {
        var scenario = RoadGoldenScenarioFactory.r08Bridge();
        var edge = scenario.network().getEdges().values().iterator().next();
        scenario.network().getNode(edge.getStartNodeId()).setManualElevation(64.0, ManualElevationOrigin.USER);
        scenario.network().getNode(edge.getEndNodeId()).setManualElevation(73.0, ManualElevationOrigin.USER);
        var result = runBridgeWithFacilities(scenario);
        assertContinuousRails(result, 10, 20);
        assertSupportedGuardrailsOnDeckSpan(result, 10, 20);
        assertTrue(result.placementLayers.keySet().stream()
            .filter(pos -> result.placementLayers.get(pos) == RoadSolidLayer.GUARDRAIL && pos.getX() >= 10 && pos.getX() <= 20)
            .map(pos -> guardrailBase(result, pos).getY()).distinct().count() > 1);
        assertOptInLampsDoNotOverwriteDeck(result);
        assertLampBasesHaveSupport(result);
    }

    @Test
    void bridgeHeadTransitionKeepsDeckRailsAndApproachLamps() {
        RoadGoldenScenario scenario = longBridgeApproaches();
        RoadGenerationResult result = runBridgeWithFacilities(scenario);
        RoadEdge edge = scenario.network().getEdges().values().iterator().next();
        List<StationPavement> samples = RoadPlacementSeamAssertions.sampleAlongEdgeCenterline(
            scenario.network(), edge, result, 1.0);
        assertTrue(samples.stream().anyMatch(StationPavement::hasBridgeMember));
        RoadPlacementSeamAssertions.assertBridgeHeadSeams(samples, 2, 1);

        assertSupportedGuardrailsOnDeckSpan(result, 24, 36);
        assertLampBasesHaveSupport(result);
        assertTrue(result.acceptedRoadLamps.stream().anyMatch(lamp ->
            !lamp.bridgeDeck() && lamp.support().getX() < 16), "near-side bridge approach lamp missing");
        assertTrue(result.acceptedRoadLamps.stream().anyMatch(lamp ->
            !lamp.bridgeDeck() && lamp.support().getX() > 44), "far-side bridge approach lamp missing");
        assertEquals(0, result.unsupportedPavementCount);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result));
    }

    @Test
    void medianLampsOnBridgeDeckSitOnRaisedMedianNotCarriageway() {
        RoadGoldenScenario scenario = RoadGoldenScenarioFactory.r08Bridge();
        for (Road road : scenario.network().getRoads().values()) {
            road.setIncludeBridgeGuardrail(true);
            road.setIncludeSidewalk(true);
            road.setSidewalkWidth(2);
            var section = road.getCrossSection();
            section.getCarriageway().setLaneCount(2);
            section.getCarriageway().setDefaultLaneWidth(3);
            section.getCarriageway().syncDerivedWidth(CenterLineStyle.DOUBLE_SOLID, false, 0);
            section.getMarkings().setCenterLineStyle(CenterLineStyle.DOUBLE_SOLID);
            section.setMedian(new Median(true, 2, 3, "minecraft:stone_bricks"));
            section.getStreetFurniture().setRoadLampPlacement(
                new RoadLampPlacement(STYLE, RoadLampPlacement.Sides.MEDIAN, 8, 0, 2, true, true));
        }
        RoadGenerationResult result = RoadGoldenHarness.run(scenario).preview().aggregate();
        assertBridgeFamily(result);
        assertTrue(countLayer(result, RoadSolidLayer.GUARDRAIL) > 0);
        assertLampBasesHaveSupport(result);
        assertTrue(result.acceptedRoadLamps.stream().allMatch(lamp ->
            lamp.supportLayer() == RoadSolidLayer.MEDIAN
                && result.placementLayers.get(lamp.support()) == RoadSolidLayer.MEDIAN),
            "all median lamps must sit on the raised median");
        assertOptInLampsDoNotOverwriteDeck(result);
        assertEquals(0, result.unsupportedPavementCount);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result));
    }

    @Test
    void gradeSeparatedElevatedDeckRailsAndLampsStayAboveLowerRoad() {
        RoadGoldenScenario scenario = RoadGoldenScenarioFactory.r11GradeSeparated();
        Road elevated = scenario.network().getRoads().values().stream()
            .filter(road -> "ns".equals(road.getId()))
            .findFirst()
            .orElseThrow();
        elevated.setIncludeBridgeGuardrail(true);
        elevated.setIncludeSidewalk(true);
        elevated.setSidewalkWidth(2);
        elevated.getCrossSection().getStreetFurniture().setRoadLampPlacement(
            new RoadLampPlacement(STYLE, RoadLampPlacement.Sides.BOTH, 8, 1, 2, true, true));

        RoadGenerationResult result = RoadGoldenHarness.run(scenario).preview().aggregate();
        assertTrue(countLayer(result, RoadSolidLayer.GUARDRAIL) > 0);
        assertOptInLampsDoNotOverwriteDeck(result);
        assertLampBasesHaveSupport(result);

        int lowerRoadY = Integer.MAX_VALUE;
        int upperRoadY = Integer.MIN_VALUE;
        for (var entry : result.placementLayers.entrySet()) {
            if (entry.getValue() != RoadSolidLayer.ROAD) {
                continue;
            }
            int y = entry.getKey().getY();
            lowerRoadY = Math.min(lowerRoadY, y);
            upperRoadY = Math.max(upperRoadY, y);
        }
        assertTrue(upperRoadY >= lowerRoadY + 2,
            "grade-sep must produce distinct lower/upper decks, lower=" + lowerRoadY
                + " upper=" + upperRoadY);

        Set<ColumnKey> lowerColumns = new HashSet<>();
        for (var entry : result.placementLayers.entrySet()) {
            BlockPos pos = entry.getKey();
            if (entry.getValue() == RoadSolidLayer.ROAD && pos.getY() <= lowerRoadY + 1) {
                lowerColumns.add(new ColumnKey(pos.getX(), pos.getZ()));
            }
        }
        for (var lamp : result.acceptedRoadLamps) {
            BlockPos support = lamp.support();
            if (lowerColumns.contains(new ColumnKey(support.getX(), support.getZ()))) {
                assertTrue(support.getY() > lowerRoadY + 1,
                    "lamp foundation must sit above the lower-road envelope at " + support);
            }
        }
        for (var entry : result.placementLayers.entrySet()) {
            if (entry.getValue() != RoadSolidLayer.GUARDRAIL) {
                continue;
            }
            BlockPos pos = entry.getKey();
            if (lowerColumns.contains(new ColumnKey(pos.getX(), pos.getZ()))) {
                assertTrue(pos.getY() > lowerRoadY + 2,
                    "guardrail must not occupy lower-road headroom at " + pos);
            }
        }
        assertEquals(0, result.unsupportedPavementCount);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result));
    }

    @Test
    void sameEdgeUsesTheLocalRoleAtTwoGradeSeparatedJunctions() {
        var fixture = RoadGoldenScenarioFactory.r11GradeSeparated();
        var network = fixture.network();
        // Keep the original six-block deck separation for this 100-block mixed-role fixture.
        var underpassStyle = fixture.config().getTunnelStyle().copy();
        underpassStyle.setClearHeight(4);
        network.getRoad("ew").setTunnelStyle(underpassStyle);
        network.getRoad("ns").setTunnelStyle(underpassStyle.copy());
        var upperJunction = network.getNodes().values().stream()
            .filter(RoadNode::isGradeSeparated).findFirst().orElseThrow();
        var formerNorthEdge = network.getEdges().values().stream()
            .filter(edge -> edge.getStartNodeId().equals(upperJunction.getId()) && edge.getRoadId().equals("ns"))
            .findFirst().orElseThrow();
        network.removeEdge(formerNorthEdge.getId());
        var lowerJunction = network.createNode(new Vec2d(0, 100));
        network.createEdge(upperJunction.getId(), lowerJunction.getId(),
            List.of(upperJunction.getPosition(), lowerJunction.getPosition()), "ns");
        var north = network.createNode(new Vec2d(0, 125));
        network.createEdge(lowerJunction.getId(), north.getId(),
            List.of(lowerJunction.getPosition(), north.getPosition()), "ns");
        var crossing = network.createRoad("second-crossing");
        for (int x : new int[]{-25, 25}) {
            var arm = network.createNode(new Vec2d(x, 100));
            network.createEdge(arm.getId(), lowerJunction.getId(),
                List.of(arm.getPosition(), lowerJunction.getPosition()), crossing.getId());
        }
        assertTrue(network.setNodeGradeSeparation(lowerJunction.getId(), true, crossing.getId(), 3.0));

        var throughRoad = network.getRoad("ns");
        throughRoad.setLaneCount(2);
        throughRoad.setCenterLineStyle(CenterLineStyle.DOUBLE_SOLID);
        throughRoad.getCrossSection().setMedian(new Median(true, 2, 1, "minecraft:stone_bricks"));
        throughRoad.setIncludeSidewalk(true);
        throughRoad.setSidewalkWidth(3);
        throughRoad.setIncludeBridgeGuardrail(true);
        throughRoad.getCrossSection().getStreetFurniture().setRoadLampPlacement(
            new RoadLampPlacement(STYLE, RoadLampPlacement.Sides.BOTH, 8, 1, 2, true, false));
        var preview = RoadGoldenHarness.run(fixture).preview();
        var mixedEdge = network.getEdges().values().stream().filter(edge ->
            edge.getStartNodeId().equals(upperJunction.getId()) && edge.getEndNodeId().equals(lowerJunction.getId()))
            .findFirst().orElseThrow();
        var geometry = preview.edgeResults().get(mixedEdge.getId());
        assertNotNull(geometry);
        var pavement = geometry.expectedRoadSurfaces.values().stream()
            .filter(cell -> cell.isCarriageway() && cell.position().getX() == 0)
            .map(cell -> cell.position()).toList();
        assertTrue(pavement.stream().anyMatch(pos -> pos.getZ() <= 5 && pos.getY() > 70
            && geometry.placementLayers.get(pos.down()) == RoadSolidLayer.BRIDGE),
            "upper endpoint needs a generated local bearing layer");
        var middle = pavement.stream().filter(pos -> pos.getZ() >= 45 && pos.getZ() <= 55).toList();
        assertFalse(middle.isEmpty());
        assertTrue(middle.stream().allMatch(pos -> Math.abs(pos.getY() - 70) <= 1
            && geometry.placementLayers.get(pos.down()) != RoadSolidLayer.BRIDGE
            && !geometry.expectedBridgeDeckSurfaces.contains(geometry.expectedRoadSurfaces.get(pos))),
            () -> "middle must stay at grade without bridge deck work: " + middle);
        assertTrue(geometry.placementLayers.entrySet().stream().noneMatch(entry ->
            entry.getValue() == RoadSolidLayer.GUARDRAIL && entry.getKey().getZ() >= 45 && entry.getKey().getZ() <= 55));
        assertTrue(preview.aggregate().acceptedRoadLamps.stream().anyMatch(lamp ->
            lamp.foundation().roadId().equals(mixedEdge.getId()) && lamp.support().getZ() >= 40
                && lamp.support().getZ() <= 60 && !lamp.bridgeDeck()));
        assertTrue(geometry.expectedRoadSurfaces.values().stream().anyMatch(cell ->
            cell.layer() == RoadSolidLayer.MEDIAN && cell.position().getZ() <= 5));
        assertTrue(geometry.expectedRoadSurfaces.values().stream().anyMatch(cell ->
            cell.layer() == RoadSolidLayer.MEDIAN && cell.position().getZ() >= 45 && cell.position().getZ() <= 55));
        assertTrue(preview.aggregate().expectedRoadSurfaces.values().stream().noneMatch(cell ->
            cell.layer() == RoadSolidLayer.MEDIAN && cell.roadId().equals(mixedEdge.getId())
                && cell.position().getZ() == 100 && cell.position().getY() <= 71));
        var lowerApproach = pavement.stream().filter(pos -> pos.getZ() >= 97).toList();
        assertFalse(lowerApproach.isEmpty(), "mixed edge must reach the lower junction");
        assertTrue(lowerApproach.stream().allMatch(pos ->
            geometry.placementLayers.get(pos.down()) != RoadSolidLayer.BRIDGE),
            () -> "lower approach placements: " + lowerApproach.stream()
                .map(pos -> pos + " below=" + geometry.placementLayers.get(pos.down())
                    + " cap=" + geometry.openRoadClearanceTops.get(pos)).toList());
        assertTrue(lowerApproach.stream().anyMatch(pos -> geometry.openRoadClearanceTops.getOrDefault(pos, 99) <= 74),
            "lower approach must retain a clearance cap under the other road");
    }

    @Test
    void bridgeThenTunnelKeepsDeckRailsAndPortalApproachLamps() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("bridge-tunnel");
        road.setIncludeBridgeGuardrail(true);
        road.setIncludeSidewalk(true);
        road.setSidewalkWidth(2);
        road.getCrossSection().getStreetFurniture().setRoadLampPlacement(
            new RoadLampPlacement(STYLE, RoadLampPlacement.Sides.BOTH, 8, 1, 2, true, true));
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode mid = network.createNode(new Vec2d(30, 0));
        RoadNode b = network.createNode(new Vec2d(60, 0));
        a.setManualElevation(64.0, ManualElevationOrigin.USER);
        mid.setManualElevation(64.0, ManualElevationOrigin.USER);
        b.setManualElevation(64.0, ManualElevationOrigin.USER);
        network.createEdge(a.getId(), mid.getId(),
            List.of(a.getPosition(), mid.getPosition()), road.getId());
        network.createEdge(mid.getId(), b.getId(),
            List.of(mid.getPosition(), b.getPosition()), road.getId());

        TerrainSampler terrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d p) {
                if (p.x >= 8 && p.x <= 22) {
                    return 50; // valley → bridge
                }
                if (p.x >= 38) {
                    return 72; // mountain → tunnel
                }
                return 64;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= sampleSurfaceY(new Vec2d(x, z));
            }
        };
        RoadSystemConfig config = new RoadSystemConfig("P2531-bridge-tunnel");
        config.setTerrainStyle(com.plot.plugin.road.terrain.RoadTerrainStyle.SMOOTH);
        config.setIncludeSlopeBatter(false);
        config.setIncludeShoulder(false);
        config.setIncludeBikeLane(false);
        config.setIncludeBridgeGuardrail(true);
        RoadGenerationResult result = RoadGoldenHarness.run(
            new RoadGoldenScenario("P2531-bridge-tunnel", "bridge then tunnel facilities",
                network, terrain, config)).preview().aggregate();

        assertBridgeFamily(result);
        assertTrue(result.constructionTypes.stream().anyMatch(type -> type.isTunnelFamily())
                || result.tunnelCount > 0
                || !result.tunnelBlocks.isEmpty(),
            () -> "tunnel segment required, types=" + result.constructionTypes);
        assertSupportedGuardrailsOnDeckSpan(result, 10, 20);
        assertOptInLampsDoNotOverwriteDeck(result);
        assertLampBasesHaveSupport(result);
        assertTrue(result.acceptedRoadLamps.stream().anyMatch(lamp ->
            !lamp.bridgeDeck() && lamp.support().getX() > 22 && lamp.support().getX() < 38),
            "portal approach needs a lamp outside the cavity");
        assertFalse(result.expectedTunnelCavity.isEmpty(), "the fixture must exercise an actual cavity");
        assertTrue(result.expectedTunnelCavity.stream().noneMatch(result.expectedRoadSurfaces::containsKey),
            "the bridge-to-tunnel transition must keep designed pavement and cavity voxels disjoint");
        assertTrue(result.streetlightBlocks.stream().noneMatch(result.expectedTunnelCavity::contains));
        assertTrue(result.streetlightBlocks.stream().noneMatch(result.expectedTunnelLining::contains));
        // Portal/tunnel cavity columns are excluded from pavement-support checks; require the
        // remaining hard deck (bridge + open approaches) to stay fully supported.
        assertEquals(0, result.unsupportedPavementCount,
            "bridge×tunnel joint must not leave floating open/bridge pavement");
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result));
    }

    @Test
    void valleyTJunctionApproachKeepsBridgeRailsClearOfPlaza() {
        RoadNetwork network = new RoadNetwork();
        Road arm0 = network.createRoad("arm-0");
        Road arm1 = network.createRoad("arm-1");
        Road arm2 = network.createRoad("arm-2");
        for (Road road : List.of(arm0, arm1, arm2)) {
            road.setIncludeBridgeGuardrail(true);
            road.setIncludeSidewalk(true);
            road.setSidewalkWidth(2);
            road.getCrossSection().getStreetFurniture().setRoadLampPlacement(
                new RoadLampPlacement(STYLE, RoadLampPlacement.Sides.BOTH, 8, 1, 2, true, true));
        }
        RoadNode center = network.createNode(new Vec2d(0, 0));
        RoadNode east = network.createNode(new Vec2d(30, 0));
        RoadNode west = network.createNode(new Vec2d(-30, 0));
        RoadNode north = network.createNode(new Vec2d(0, 30));
        network.createEdge(center.getId(), east.getId(),
            List.of(center.getPosition(), east.getPosition()), arm0.getId());
        network.createEdge(center.getId(), west.getId(),
            List.of(center.getPosition(), west.getPosition()), arm1.getId());
        network.createEdge(center.getId(), north.getId(),
            List.of(center.getPosition(), north.getPosition()), arm2.getId());

        TerrainSampler terrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d p) {
                // Valley on the east approach so arm-0 becomes a bridge into the T.
                return p.x >= 8 && p.x <= 22 ? 50 : 64;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= sampleSurfaceY(new Vec2d(x, z));
            }
        };
        RoadSystemConfig config = new RoadSystemConfig("P2531-t-bridge");
        config.setTerrainStyle(com.plot.plugin.road.terrain.RoadTerrainStyle.SMOOTH);
        config.setIncludeSlopeBatter(false);
        config.setIncludeShoulder(false);
        config.setIncludeBikeLane(false);
        config.setIncludeBridgeGuardrail(true);
        RoadGenerationResult result = RoadGoldenHarness.run(
            new RoadGoldenScenario("P2531-t-bridge", "T-junction valley approach facilities",
                network, terrain, config)).preview().aggregate();

        assertBridgeFamily(result);
        assertSupportedGuardrailsOnDeckSpan(result, 10, 20);
        int plazaCoreGuardrails = 0;
        for (var entry : result.placementLayers.entrySet()) {
            if (entry.getValue() != RoadSolidLayer.GUARDRAIL) {
                continue;
            }
            BlockPos pos = entry.getKey();
            // Core plaza only — mouth columns at |x|/|z|≈4 may host approach rails.
            if (Math.abs(pos.getX()) <= 2 && Math.abs(pos.getZ()) <= 2) {
                plazaCoreGuardrails++;
            }
        }
        assertEquals(0, plazaCoreGuardrails, "bridge guardrails must not invade T-junction plaza core");
        assertOptInLampsDoNotOverwriteDeck(result);
        assertEquals(0, result.unsupportedPavementCount);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result));
    }

    @Test
    void asymmetricBridgeKeepsSupportedOuterRailsAndSidewalkLamps() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("asymmetric-bridge");
        road.setLaneCount(2);
        road.getCrossSection().getCarriageway().setLaneWidthAt(0, 2);
        road.getCrossSection().getCarriageway().setLaneWidthAt(1, 5);
        road.setCenterLineStyle(CenterLineStyle.SINGLE_DASHED);
        road.getCrossSection().getCarriageway()
            .syncDerivedWidth(CenterLineStyle.SINGLE_DASHED, false, 0);
        road.setIncludeBridgeGuardrail(true);
        road.setIncludeSidewalk(true);
        road.setSidewalkWidth(2);
        road.getCrossSection().getStreetFurniture().setRoadLampPlacement(
            new RoadLampPlacement(STYLE, RoadLampPlacement.Sides.BOTH, 8, 1, 2, true, true));
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(30, 0));
        network.createEdge(a.getId(), b.getId(),
            List.of(a.getPosition(), b.getPosition()), road.getId());

        RoadSystemConfig config = RoadGoldenScenarioFactory.r08Bridge().config();
        RoadGenerationResult result = RoadGoldenHarness.run(
            new RoadGoldenScenario("P2531-asym-bridge", "asymmetric lanes bridge facilities",
                network, valleyTerrain(), config)).preview().aggregate();

        assertBridgeFamily(result);
        assertSupportedGuardrailsOnDeckSpan(result, 10, 20);
        assertOptInLampsDoNotOverwriteDeck(result);
        assertLampBasesHaveSupport(result);
        assertEquals(0, result.unsupportedPavementCount);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result));
    }

    private static RoadGenerationResult runBridgeWithFacilities(RoadGoldenScenario scenario) {
        for (Road road : scenario.network().getRoads().values()) {
            road.setIncludeBridgeGuardrail(true);
            road.setIncludeSidewalk(true);
            road.setSidewalkWidth(3);
            road.getCrossSection().getStreetFurniture().setRoadLampPlacement(
                new RoadLampPlacement(STYLE, RoadLampPlacement.Sides.BOTH, 8, 1, 2, true, true));
        }
        return RoadGoldenHarness.run(scenario).preview().aggregate();
    }

    private static RoadCrossSection carriagewaySection(int width, boolean sidewalk) {
        RoadCrossSection section = new RoadCrossSection();
        section.getCarriageway().setWidth(width);
        section.getShoulder().setEnabled(false);
        section.getBikeLane().setEnabled(false);
        section.getMedian().setEnabled(false);
        section.getSidewalk().setEnabled(sidewalk);
        if (sidewalk) {
            section.getSidewalk().setWidth(2);
        }
        return section;
    }

    private static void assertBridgeFamily(RoadGenerationResult result) {
        assertTrue(result.constructionTypes.stream().anyMatch(type -> type.isBridgeFamily()),
            () -> "expected bridge family, types=" + result.constructionTypes);
        assertFalse(result.bridgeBlocks.isEmpty(), "bridge solids required");
    }

    private static void assertSupportedGuardrailsOnDeckSpan(
            RoadGenerationResult result, int minX, int maxX) {
        int checked = 0;
        for (var entry : result.placementLayers.entrySet()) {
            if (entry.getValue() != RoadSolidLayer.GUARDRAIL) {
                continue;
            }
            BlockPos pos = entry.getKey();
            if (pos.getX() < minX || pos.getX() > maxX) {
                continue;
            }
            BlockPos base = guardrailBase(result, pos);
            assertTrue(hasStructuralSupportBelow(result, base),
                "floating guardrail at " + base);
            checked++;
        }
        assertTrue(checked > 0, "expected guardrails in span [" + minX + "," + maxX + "]");
    }

    private static void assertContinuousRails(RoadGenerationResult result, int minX, int maxX) {
        Set<BlockPos> remaining = new HashSet<>();
        result.placementLayers.forEach((pos, layer) -> {
            if (layer == RoadSolidLayer.GUARDRAIL && pos.getX() >= minX && pos.getX() <= maxX) {
                remaining.add(guardrailBase(result, pos));
            }
        });
        int sides = 0;
        while (!remaining.isEmpty()) {
            var queue = new ArrayDeque<BlockPos>();
            var first = remaining.iterator().next();
            remaining.remove(first);
            queue.add(first);
            Set<Integer> columns = new HashSet<>();
            while (!queue.isEmpty()) {
                var pos = queue.remove();
                columns.add(pos.getX());
                for (var adjacent : List.of(pos.north(), pos.south(), pos.west(), pos.east())) {
                    for (int dy = -1; dy <= 1; dy++) {
                        var next = adjacent.up(dy);
                        if (remaining.remove(next)) {
                            queue.add(next);
                        }
                    }
                }
            }
            assertEquals(maxX - minX + 1, columns.size(),
                "connected side starting at " + first + " must cover the whole span: " + columns);
            sides++;
        }
        assertEquals(2, sides, "both sides must stay continuous and separate");
    }

    private static void assertOptInLampsDoNotOverwriteDeck(RoadGenerationResult result) {
        assertTrue(result.acceptedRoadLamps.stream().anyMatch(RoadLampPlanner.Candidate::bridgeDeck),
            "opt-in lamps must place on the actual bridge deck");
        for (BlockPos deck : result.bridgeBlocks) {
            assertNotEquals(RoadSolidLayer.STREETLIGHT, result.placementLayers.get(deck),
                "lamp must not replace structural bridge cell " + deck);
        }
    }

    private static void assertLampBasesHaveSupport(RoadGenerationResult result) {
        assertFalse(result.acceptedRoadLamps.isEmpty(), "expected complete lamps");
        assertEquals(result.streetlightCount, result.acceptedRoadLamps.size());
        Set<BlockPos> expectedVoxels = new HashSet<>();
        for (var lamp : result.acceptedRoadLamps) {
            BlockPos support = lamp.support();
            BlockRecord record = result.placementRecords.get(support);
            assertNotNull(record, "missing lamp support at " + support);
            assertEquals(lamp.foundation(), result.expectedRoadSurfaces.get(support));
            assertEquals(lamp.supportLayer(), result.placementLayers.get(support));
            assertTrue(RoadPavementSupportMaterials.isGeneratedStructuralSupport(lamp.supportLayer(), record.newBlockId),
                "non-bearing lamp support at " + support);
            assertEquals(RoadLampCompiler.compile(STYLE).size(), lamp.voxels().size());
            assertTrue(lamp.voxels().stream().anyMatch(voxel -> voxel.position().equals(support.up())));
            for (var voxel : lamp.voxels()) {
                BlockRecord placed = result.placementRecords.get(voxel.position());
                assertNotNull(placed, "missing lamp voxel at " + voxel.position());
                assertEquals(voxel.block(), placed.newBlockId);
                assertEquals(RoadSolidLayer.STREETLIGHT, result.placementLayers.get(voxel.position()));
                assertTrue(expectedVoxels.add(voxel.position()), "lamps overlap at " + voxel.position());
            }
        }
        assertEquals(expectedVoxels, Set.copyOf(result.streetlightBlocks), "unexpected or partial lamps");
    }

    private static int countLayer(RoadGenerationResult result, RoadSolidLayer layer) {
        int n = 0;
        for (RoadSolidLayer value : result.placementLayers.values()) {
            if (value == layer) {
                n++;
            }
        }
        return n;
    }

    private static BlockPos guardrailBase(RoadGenerationResult result, BlockPos pos) {
        BlockPos base = pos;
        while (result.placementLayers.get(base.down()) == RoadSolidLayer.GUARDRAIL) {
            base = base.down();
        }
        return base;
    }

    private static boolean hasStructuralSupportBelow(RoadGenerationResult result, BlockPos surfacePos) {
        BlockPos below = surfacePos.down();
        RoadSolidLayer support = result.placementLayers.get(below);
        if (support != RoadSolidLayer.ROAD
                && support != RoadSolidLayer.SHOULDER
                && support != RoadSolidLayer.SIDEWALK
                && support != RoadSolidLayer.BIKE_LANE
                && support != RoadSolidLayer.BRIDGE
                && support != RoadSolidLayer.SUBGRADE) {
            return false;
        }
        BlockRecord record = result.placementRecords.get(below);
        return record != null && record.newBlockId != null && !"minecraft:air".equals(record.newBlockId);
    }

    private static RoadGoldenScenario longBridgeApproaches() {
        var network = new RoadNetwork();
        var road = network.createRoad("long-approaches");
        var start = network.createNode(new Vec2d(0, 0));
        var end = network.createNode(new Vec2d(60, 0));
        start.setManualElevation(64.0, ManualElevationOrigin.USER);
        end.setManualElevation(64.0, ManualElevationOrigin.USER);
        network.createEdge(start.getId(), end.getId(), List.of(start.getPosition(), end.getPosition()), road.getId());
        TerrainSampler terrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d pos) {
                return pos.x >= 22 && pos.x <= 38 ? 50 : 64;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= sampleSurfaceY(new Vec2d(x, z));
            }
        };
        return new RoadGoldenScenario("P2531-long-bridge-approaches", "bridge and ground approaches",
            network, terrain, RoadGoldenScenarioFactory.r08Bridge().config());
    }

    private static TerrainSampler valleyTerrain() {
        return new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d p) {
                return p.x >= 8 && p.x <= 22 ? 50 : 64;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= sampleSurfaceY(new Vec2d(x, z));
            }
        };
    }
}
