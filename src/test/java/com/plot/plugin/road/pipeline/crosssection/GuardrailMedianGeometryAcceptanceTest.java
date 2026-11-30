package com.plot.plugin.road.pipeline.crosssection;

import com.plot.api.geometry.Vec2d;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadDimensionUtils;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.benchmark.RoadBenchmarkHarness;
import com.plot.plugin.road.geometry.RoadCorridorWidth;
import com.plot.plugin.road.golden.RoadGoldenScenario;
import com.plot.plugin.road.golden.RoadGoldenScenarioFactory;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.style.RoadStyleCatalog;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GM08: placementRecords / placementLayers regression for guardrail & median geometry.
 */
class GuardrailMedianGeometryAcceptanceTest {

    @Test
    void evenWidthBridgeGuardrailsSitOnSupportedDeckColumns() {
        RoadSystemConfig config = bridgeConfig(6);
        config.setIncludeShoulder(false);
        config.setIncludeBikeLane(false);
        config.setIncludeSidewalk(false);
        RoadGenerationResult edge = previewStraightBridge(config);
        ResolvedCrossSection section = ResolvedCrossSection.fromConfig(config);
        int deckWidth = RoadCorridorWidth.bridgeDeckWidthBlocks(section);
        int minLat = RoadDimensionUtils.minLateralOffset(deckWidth);
        int maxLat = RoadDimensionUtils.maxLateralOffset(deckWidth);

        int checked = 0;
        for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
            if (entry.getValue() != RoadSolidLayer.GUARDRAIL) {
                continue;
            }
            BlockPos pos = entry.getKey();
            if (pos.getX() < 10 || pos.getX() > 20) {
                continue;
            }
            assertTrue(pos.getZ() == minLat || pos.getZ() == maxLat,
                "guardrail Z must be outermost deck column, got " + pos.getZ());
            BlockPos below = pos.down();
            while (edge.placementLayers.get(below) == RoadSolidLayer.GUARDRAIL) {
                below = below.down();
            }
            RoadSolidLayer support = edge.placementLayers.get(below);
            assertTrue(
                support == RoadSolidLayer.ROAD
                    || support == RoadSolidLayer.SHOULDER
                    || support == RoadSolidLayer.SIDEWALK
                    || support == RoadSolidLayer.BIKE_LANE
                    || support == RoadSolidLayer.BRIDGE,
                "guardrail base must rest on deck, got " + support + " at " + below);
            checked++;
        }
        assertTrue(checked > 0, "even-width bridge must place supported guardrails");
        assertEquals(0, edge.unsupportedPavementCount);
    }

    @Test
    void fullDeckBridgeUnderlaySupportsOuterBands() {
        RoadSystemConfig config = bridgeConfig(6);
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("bridge-full-deck");
        road.setIncludeBridgeGuardrail(true);
        road.setIncludeShoulder(true);
        road.setShoulderWidth(1);
        road.setIncludeBikeLane(true);
        road.setBikeLaneWidth(2);
        road.setIncludeSidewalk(true);
        road.setSidewalkWidth(2);
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(30, 0));
        network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());

        RoadGenerationResult edge = preview(network, config, valleyTerrain());
        ResolvedCrossSection section = ResolvedCrossSection.resolve(road.getCrossSection(), config);
        int deckWidth = RoadCorridorWidth.bridgeDeckWidthBlocks(section);
        int minLat = RoadDimensionUtils.minLateralOffset(deckWidth);
        int maxLat = RoadDimensionUtils.maxLateralOffset(deckWidth);
        assertTrue(section.outerBandBlockCount() >= 5,
            "precondition: shoulder+bike+sidewalk outer bands present");

        Set<Integer> underlayZ = new HashSet<>();
        for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
            if (entry.getValue() != RoadSolidLayer.BRIDGE) {
                continue;
            }
            BlockPos pos = entry.getKey();
            if (pos.getX() < 12 || pos.getX() > 18) {
                continue;
            }
            underlayZ.add(pos.getZ());
        }
        assertTrue(underlayZ.contains(minLat),
            "underlay must reach negative outer deck " + minLat
                + " deckWidth=" + deckWidth
                + " underlayZ=" + underlayZ
                + " outerBand=" + section.outerBandBlockCount());
        assertTrue(underlayZ.contains(maxLat),
            "underlay must reach positive outer deck " + maxLat
                + " underlayZ=" + underlayZ);
        assertEquals(0, edge.unsupportedPavementCount,
            "full hard deck columns must have structural support");
    }

    @Test
    void curvedBridgePlacesContinuousGuardrailsWithoutClosingEnds() {
        RoadSystemConfig config = bridgeConfig(5);
        config.setIncludeBridgeGuardrail(true);
        TerrainSampler valley = valleyTerrain();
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

        RoadGenerationResult edge = preview(network, config, valley);
        long guardrails = edge.placementLayers.values().stream()
            .filter(layer -> layer == RoadSolidLayer.GUARDRAIL)
            .count();
        assertTrue(guardrails > 8, "curved bridge must keep continuous guardrails");

        // Ends must not form a transverse wall across the deck.
        int endCapAcrossDeck = 0;
        for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
            if (entry.getValue() != RoadSolidLayer.GUARDRAIL) {
                continue;
            }
            BlockPos pos = entry.getKey();
            if (pos.getX() <= 1 || pos.getX() >= 29) {
                if (Math.abs(pos.getZ()) <= 1) {
                    endCapAcrossDeck++;
                }
            }
        }
        assertEquals(0, endCapAcrossDeck,
            "bridge ends must not emit transverse closing guardrails on centerline");
    }

    @Test
    void atGradeJunctionMedianDoesNotOccupyPlazaCore() {
        RoadGoldenScenario scenario = RoadGoldenScenarioFactory.r04CrossJunction();
        RoadSystemConfig config = scenario.config();
        config.setIncludeMedian(true);
        for (Road road : scenario.network().getRoads().values()) {
            RoadStyleCatalog.highway().applyTo(road);
            road.setIncludeMedian(true);
        }

        RoadBenchmarkHarness.PreviewRun run = RoadBenchmarkHarness.generatePreview(
            scenario.network(),
            new RoadGenerator(config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()),
            scenario.terrain());

        int medianInCore = 0;
        for (RoadGenerationResult edge : run.edgeResults().values()) {
            for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
                if (entry.getValue() != RoadSolidLayer.MEDIAN) {
                    continue;
                }
                BlockPos pos = entry.getKey();
                if (Math.abs(pos.getX()) <= 2 && Math.abs(pos.getZ()) <= 2) {
                    medianInCore++;
                }
            }
        }
        assertEquals(0, medianInCore, "GM04: at-grade plaza core must stay clear of median");
    }

    @Test
    void elevatedCrossingKeepsUpperMedianContinuous() {
        RoadGoldenScenario scenario = RoadGoldenScenarioFactory.r11GradeSeparated();
        RoadSystemConfig config = scenario.config();
        for (Road road : scenario.network().getRoads().values()) {
            RoadStyleCatalog.highway().applyTo(road);
            road.setIncludeMedian(true);
        }

        RoadBenchmarkHarness.PreviewRun run = RoadBenchmarkHarness.generatePreview(
            scenario.network(),
            new RoadGenerator(config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()),
            scenario.terrain());

        int medianOnElevated = 0;
        for (RoadGenerationResult edge : run.edgeResults().values()) {
            for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
                if (entry.getValue() != RoadSolidLayer.MEDIAN) {
                    continue;
                }
                BlockPos pos = entry.getKey();
                // NS elevated corridor around the crossing.
                if (Math.abs(pos.getX()) <= 2 && Math.abs(pos.getZ()) <= 6) {
                    medianOnElevated++;
                }
            }
        }
        assertTrue(medianOnElevated > 0,
            "GM04: elevated continuous road must retain median across lower plaza");
    }

    @Test
    void medianStacksOnActualCarriagewaySurface() {
        RoadSystemConfig config = new RoadSystemConfig("median-support");
        config.setIncludeSlopeBatter(false);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setIncludeBikeLane(false);
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("median");
        RoadStyleCatalog.highway().applyTo(road);
        road.setIncludeMedian(true);
        road.setMedianHeight(3);
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(40, 0));
        network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());

        RoadGenerationResult edge = preview(network, config, new FlatTerrainSampler(64));
        ResolvedCrossSection resolved = ResolvedCrossSection.resolve(road.getCrossSection(), config);
        assertTrue(resolved.includeMedian);

        int checked = 0;
        for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
            if (entry.getValue() != RoadSolidLayer.MEDIAN) {
                continue;
            }
            BlockPos pos = entry.getKey();
            if (Math.abs(pos.getX() - 20) > 6) {
                continue;
            }
            if (!resolved.occupiesMedianColumn(pos.getZ())) {
                continue;
            }
            BlockPos below = pos.down();
            while (edge.placementLayers.get(below) == RoadSolidLayer.MEDIAN) {
                below = below.down();
            }
            RoadSolidLayer support = edge.placementLayers.get(below);
            assertTrue(
                support == RoadSolidLayer.ROAD || support == RoadSolidLayer.MARKING,
                "GM05: median base must sit on carriageway (ROAD/MARKING), got "
                    + support + " at " + below);
            checked++;
        }
        assertTrue(checked > 0, "median columns must exist above carriageway");
    }

    @Test
    void medianLateralsMatchCenterMarkingRangeWithoutMirrorFlip() {
        RoadSystemConfig config = new RoadSystemConfig("median-lateral");
        config.setIncludeSlopeBatter(false);
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("median");
        RoadStyleCatalog.highway().applyTo(road);
        road.setIncludeMedian(true);
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(40, 0));
        network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());

        RoadGenerationResult edge = preview(network, config, new FlatTerrainSampler(64));
        ResolvedCrossSection resolved = ResolvedCrossSection.resolve(road.getCrossSection(), config);

        Set<Integer> medianZ = new HashSet<>();
        for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
            if (entry.getValue() != RoadSolidLayer.MEDIAN) {
                continue;
            }
            BlockPos pos = entry.getKey();
            if (Math.abs(pos.getX() - 20) > 4) {
                continue;
            }
            medianZ.add(pos.getZ());
        }
        assertFalse(medianZ.isEmpty());
        for (int z : medianZ) {
            assertTrue(resolved.occupiesMedianColumn(z),
                "GM06: median Z=" + z + " must stay inside ["
                    + resolved.medianMinLateral + "," + resolved.medianMaxLateral + "]");
        }
    }

    @Test
    void disabledGuardrailAndMedianEmitNoFacilityLayers() {
        RoadSystemConfig config = bridgeConfig(5);
        config.setIncludeBridgeGuardrail(false);
        config.setIncludeMedian(false);
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("plain");
        road.setIncludeBridgeGuardrail(false);
        road.setIncludeMedian(false);
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(30, 0));
        network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());

        RoadGenerationResult edge = preview(network, config, valleyTerrain());
        assertEquals(0, countLayer(edge, RoadSolidLayer.GUARDRAIL));
        assertEquals(0, countLayer(edge, RoadSolidLayer.MEDIAN));
    }

    private static RoadSystemConfig bridgeConfig(int roadWidth) {
        RoadSystemConfig config = new RoadSystemConfig("gm-bridge");
        config.setTerrainStyle(com.plot.plugin.road.terrain.RoadTerrainStyle.SMOOTH);
        config.setIncludeSlopeBatter(false);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setIncludeBikeLane(false);
        config.setRoadWidth(roadWidth);
        config.setIncludeBridgeGuardrail(true);
        config.setBridgeGuardrailHeightBlocks(2);
        return config;
    }

    private static RoadGenerationResult previewStraightBridge(RoadSystemConfig config) {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("bridge");
        road.setIncludeBridgeGuardrail(true);
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(30, 0));
        network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());
        return preview(network, config, valleyTerrain());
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

    private static RoadGenerationResult preview(
            RoadNetwork network,
            RoadSystemConfig config,
            TerrainSampler terrain) {
        RoadGenerator generator = new RoadGenerator(
            config,
            IdentityCoordinateService.INSTANCE,
            BlockProjectionHandler.getInstance());
        return RoadBenchmarkHarness.generatePreview(network, generator, terrain)
            .edgeResults().values().iterator().next();
    }

    private static long countLayer(RoadGenerationResult edge, RoadSolidLayer layer) {
        return edge.placementLayers.values().stream().filter(layer::equals).count();
    }
}
