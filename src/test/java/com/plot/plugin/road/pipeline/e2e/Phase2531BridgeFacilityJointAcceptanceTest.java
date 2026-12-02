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
import com.plot.plugin.road.lamp.RoadLampPlacement;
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
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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

    @Test
    void curvedBridgeKeepsContinuousGuardrailsWithOptInLamps() {
        // Same X-aligned arc + valley used by GuardrailMedianGeometryAcceptanceTest, plus opt-in lamps.
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("curve-bridge");
        List<Vec2d> arc = List.of(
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
        int guardrails = countLayer(result, RoadSolidLayer.GUARDRAIL);
        assertTrue(guardrails > 8, "curved bridge must emit continuous guardrails, got=" + guardrails);
        assertSupportedGuardrailsOnDeckSpan(result, 10, 20);
        assertOptInLampsDoNotOverwriteDeck(result);
        assertLampBasesHaveSupport(result);
        assertEquals(0, result.unsupportedPavementCount,
            "curved bridge deck must stay supported with lamps+guardrails");
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result));
    }

    @Test
    void defaultBridgeDoesNotPlaceDeckLampsUntilOptIn() {
        RoadGoldenScenario scenario = RoadGoldenScenarioFactory.r08Bridge();
        for (Road road : scenario.network().getRoads().values()) {
            road.setIncludeBridgeGuardrail(true);
            road.setIncludeSidewalk(true);
            road.setSidewalkWidth(3);
            // lamps remain default (bridgeAllowed=false)
        }
        RoadGenerationResult disabled = RoadGoldenHarness.run(scenario).preview().aggregate();
        assertBridgeFamily(disabled);
        assertTrue(countLayer(disabled, RoadSolidLayer.GUARDRAIL) > 0);
        assertEquals(0, disabled.streetlightCount,
            "bridge lamps must stay opt-in; default must not light the deck");
    }

    @Test
    void stepWidenNarrowBridgeKeepsSupportedRailsAndOptInLamps() {
        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(60, 0));
        Road road = network.createRoad("bridge-step");
        // Match GMC04 STEP geometry; enable sidewalk + lamps as the joint facility under test.
        RoadCrossSection narrow = carriagewaySection(6, false);
        RoadCrossSection wide = carriagewaySection(14, false);
        road.setCrossSection(narrow.copy());
        road.setIncludeBridgeGuardrail(true);
        road.setIncludeSidewalk(true);
        road.setSidewalkWidth(2);
        road.setDesignEntryNodeId(start.getId());
        road.setVariableCrossSections(new RoadVariableCrossSections(
            List.of(StationCrossSection.at(12, wide), StationCrossSection.at(18.5, narrow)),
            VariableCrossSectionTransitionMode.STEP));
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
        assertOptInLampsDoNotOverwriteDeck(result);
        assertLampBasesHaveSupport(result);
        assertEquals(0, result.unsupportedPavementCount,
            "STEP widen/narrow must keep deck/sidewalk supported");
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result));
    }

    @Test
    void bridgeHeadTransitionKeepsDeckRailsAndApproachLamps() {
        RoadGoldenScenario scenario = RoadGoldenScenarioFactory.r08Bridge();
        RoadGenerationResult result = runBridgeWithFacilities(scenario);
        RoadEdge edge = scenario.network().getEdges().values().iterator().next();
        List<StationPavement> samples = RoadPlacementSeamAssertions.sampleAlongEdgeCenterline(
            scenario.network(), edge, result, 1.0);
        assertTrue(samples.stream().anyMatch(StationPavement::hasBridgeMember));
        RoadPlacementSeamAssertions.assertBridgeHeadSeams(samples, 2, 1);

        int deckRails = 0;
        int approachLamps = 0;
        for (var entry : result.placementLayers.entrySet()) {
            BlockPos pos = entry.getKey();
            if (entry.getValue() == RoadSolidLayer.GUARDRAIL && pos.getX() >= 10 && pos.getX() <= 20) {
                deckRails++;
            }
        }
        for (BlockPos base : result.streetlightBlocks) {
            if (base.getX() < 7 || base.getX() > 23) {
                RoadSolidLayer below = result.placementLayers.get(base.down());
                if (below == RoadSolidLayer.SIDEWALK || below == RoadSolidLayer.SHOULDER) {
                    approachLamps++;
                }
            }
        }
        assertTrue(deckRails > 0, "deck span must keep bridge guardrails");
        assertTrue(approachLamps > 0 || result.streetlightCount > 0,
            "opt-in lamps must appear on approach and/or deck sidewalk");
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
        List<BlockPos> medianBases = result.streetlightBlocks.stream()
            .filter(pos -> result.placementLayers.get(pos.down()) == RoadSolidLayer.MEDIAN)
            .toList();
        assertFalse(medianBases.isEmpty(), "median lamps must sit on raised median top");
        assertTrue(medianBases.stream().noneMatch(pos ->
                result.placementLayers.get(pos.down()) == RoadSolidLayer.ROAD),
            "median lamps must not anchor on carriageway");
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
        assertTrue(countLayer(result, RoadSolidLayer.GUARDRAIL) > 0
                || !result.bridgeBlocks.isEmpty()
                || result.constructionTypes.stream().anyMatch(type -> type.isBridgeFamily()),
            () -> "elevated deck facilities required, types=" + result.constructionTypes);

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
        for (BlockPos lamp : result.streetlightBlocks) {
            if (!lowerColumns.contains(new ColumnKey(lamp.getX(), lamp.getZ()))) {
                continue; // approach lamps at grade are outside the lower-road footprint
            }
            assertTrue(lamp.getY() > lowerRoadY + 2,
                "lamp foundation must not sit in lower-road envelope at " + lamp);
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

    private static void assertOptInLampsDoNotOverwriteDeck(RoadGenerationResult result) {
        assertTrue(result.streetlightCount > 0, "opt-in bridge lamps must place");
        for (BlockPos deck : result.bridgeBlocks) {
            assertNotEquals(RoadSolidLayer.STREETLIGHT, result.placementLayers.get(deck),
                "lamp must not replace structural bridge cell " + deck);
        }
    }

    private static void assertLampBasesHaveSupport(RoadGenerationResult result) {
        List<BlockPos> bases = result.streetlightBlocks.stream()
            .filter(pos -> {
                RoadSolidLayer below = result.placementLayers.get(pos.down());
                return below == RoadSolidLayer.SIDEWALK
                    || below == RoadSolidLayer.SHOULDER
                    || below == RoadSolidLayer.BRIDGE
                    || below == RoadSolidLayer.ROAD
                    || below == RoadSolidLayer.MEDIAN;
            })
            .toList();
        assertFalse(bases.isEmpty(), "lamp foundations must sit on hard deck/sidewalk");
        for (BlockPos base : bases) {
            BlockPos support = base.down();
            BlockRecord record = result.placementRecords.get(support);
            assertTrue(record != null && !"minecraft:air".equals(record.newBlockId),
                "lamp foundation unsupported at " + base);
            assertTrue(result.placementRecords.containsKey(base)
                    || result.placementLayers.get(base) == RoadSolidLayer.STREETLIGHT
                    || result.streetlightBlocks.contains(base),
                "lamp foundation cell missing at " + base);
        }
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
