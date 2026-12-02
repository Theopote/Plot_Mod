package com.plot.plugin.road.pipeline.e2e;

import com.plot.api.geometry.Vec2d;
import com.plot.core.command.BlockRecord;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.golden.RoadGoldenHarness;
import com.plot.plugin.road.golden.RoadGoldenScenario;
import com.plot.plugin.road.golden.RoadGoldenScenarioFactory;
import com.plot.plugin.road.lamp.RoadLampCompiler;
import com.plot.plugin.road.lamp.RoadLampPlacement;
import com.plot.plugin.road.lamp.RoadLampPresets;
import com.plot.plugin.road.lamp.RoadLampStyle;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.pipeline.corridor.FinalPlacementAcceptanceValidator;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.List;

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
            // Compiled lamp voxels above the foundation must still be present.
            for (var voxel : RoadLampCompiler.position(
                    RoadLampCompiler.compile(STYLE), base, 1, 0)) {
                BlockRecord lamp = result.placementRecords.get(voxel.position());
                assertTrue(lamp != null && voxel.block().equals(lamp.newBlockId),
                    "incomplete lamp at " + voxel.position());
            }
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
