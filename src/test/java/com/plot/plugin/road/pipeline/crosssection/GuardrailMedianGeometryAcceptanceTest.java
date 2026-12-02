package com.plot.plugin.road.pipeline.crosssection;

import com.plot.api.geometry.Vec2d;
import com.plot.core.command.BlockRecord;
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
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.model.section.CrossSectionGeometryRules;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.model.section.RoadCrossSection;
import com.plot.plugin.road.model.section.RoadVariableCrossSections;
import com.plot.plugin.road.model.section.StationCrossSection;
import com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode;
import com.plot.plugin.road.pipeline.corridor.GradeSeparationBuildContext;
import com.plot.plugin.road.pipeline.corridor.JunctionTerrainClearance;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.style.RoadStyleCatalog;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GMB05/GMB06: placementRecords regression for guardrail & median final acceptance.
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

        Set<Integer> sides = new HashSet<>();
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
            sides.add(pos.getZ());
            assertTrue(hasStructuralDeckSupport(edge, pos),
                "guardrail base must rest on structural deck at " + pos);
            checked++;
        }
        assertTrue(checked > 0, "even-width bridge must place supported guardrails");
        assertTrue(sides.contains(minLat), "negative-side guardrail required");
        assertTrue(sides.contains(maxLat), "positive-side guardrail required");
        assertEquals(0, edge.unsupportedPavementCount);
    }

    @Test
    void fullDeckBridgeUnderlaySupportsOuterBandsColumnByColumn() {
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

        int floating = 0;
        Set<Integer> underlayZ = new HashSet<>();
        for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
            RoadSolidLayer layer = entry.getValue();
            if (!isHardDeck(layer)) {
                continue;
            }
            BlockPos pos = entry.getKey();
            if (pos.getX() < 12 || pos.getX() > 18) {
                continue;
            }
            if (pos.getZ() < minLat || pos.getZ() > maxLat) {
                continue;
            }
            if (!hasStructuralSupportBelow(edge, pos)) {
                floating++;
            }
            BlockPos below = pos.down();
            if (edge.placementLayers.get(below) == RoadSolidLayer.BRIDGE) {
                underlayZ.add(below.getZ());
            }
        }
        assertEquals(0, floating, "each hard deck cell in valley must have structural support below");
        assertTrue(underlayZ.contains(minLat), "underlay must reach negative outer deck " + minLat);
        assertTrue(underlayZ.contains(maxLat), "underlay must reach positive outer deck " + maxLat);
        assertEquals(0, edge.unsupportedPavementCount);
    }

    @Test
    void curvedBridgeWithSidewalkKeepsSupportedOuterBands() {
        // Phase 2.5.3.1: curve/abutment wedges can keep OPEN+ROAD clearance while spanning the
        // valley — outer sidewalk must still receive deck underlay (same arc+valley as below).
        RoadSystemConfig config = bridgeConfig(5);
        config.setIncludeBridgeGuardrail(true);
        config.setIncludeSidewalk(true);
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("curve-bridge-sidewalk");
        road.setIncludeBridgeGuardrail(true);
        road.setIncludeSidewalk(true);
        road.setSidewalkWidth(3);
        List<Vec2d> arc = List.of(
            new Vec2d(0, 0),
            new Vec2d(8, 0),
            new Vec2d(16, 4),
            new Vec2d(24, 4),
            new Vec2d(30, 0));
        RoadNode start = network.createNode(arc.getFirst());
        RoadNode end = network.createNode(arc.getLast());
        network.createEdge(start.getId(), end.getId(), arc, road.getId());

        RoadGenerationResult edge = preview(network, config, valleyTerrain());

        int floating = 0;
        int sidewalkChecked = 0;
        for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
            RoadSolidLayer layer = entry.getValue();
            if (!isHardDeck(layer)) {
                continue;
            }
            BlockPos pos = entry.getKey();
            if (pos.getX() < 8 || pos.getX() > 22) {
                continue;
            }
            if (layer == RoadSolidLayer.SIDEWALK) {
                sidewalkChecked++;
            }
            if (!hasStructuralSupportBelow(edge, pos)) {
                floating++;
            }
        }
        assertTrue(sidewalkChecked > 0, "precondition: curved bridge sidewalk present over valley");
        assertEquals(0, floating,
            "curved bridge hard deck (incl. sidewalk) must stay supported over valley");
        assertEquals(0, edge.unsupportedPavementCount,
            "OPEN wedge columns over bridge-scale void must still get deck underlay");
    }

    @Test
    void curvedBridgeGuardrailsStayContinuousOnBothSides() {
        RoadSystemConfig config = bridgeConfig(5);
        config.setIncludeBridgeGuardrail(true);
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

        RoadGenerationResult edge = preview(network, config, valleyTerrain());

        int endCapAcrossDeck = 0;
        for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
            if (entry.getValue() != RoadSolidLayer.GUARDRAIL) {
                continue;
            }
            BlockPos pos = entry.getKey();
            if ((pos.getX() <= 1 || pos.getX() >= 29) && Math.abs(pos.getZ()) <= 1) {
                endCapAcrossDeck++;
            }
        }
        assertEquals(0, endCapAcrossDeck,
            "bridge ends must not emit transverse closing guardrails on centerline");

        int stationsChecked = 0;
        int stationsMissingSide = 0;
        int interiorRails = 0;
        for (int x = 10; x <= 20; x++) {
            TreeSet<Integer> hardZ = new TreeSet<>();
            Set<Integer> railZ = new HashSet<>();
            for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
                BlockPos pos = entry.getKey();
                if (pos.getX() != x) {
                    continue;
                }
                if (isHardDeck(entry.getValue())) {
                    hardZ.add(pos.getZ());
                }
                if (entry.getValue() == RoadSolidLayer.GUARDRAIL && hasStructuralDeckSupport(edge, pos)) {
                    railZ.add(guardrailBase(edge, pos).getZ());
                }
            }
            if (hardZ.size() < 2) {
                continue;
            }
            stationsChecked++;
            int minZ = hardZ.first();
            int maxZ = hardZ.last();
            boolean hasMin = railZ.stream().anyMatch(z -> Math.abs(z - minZ) <= 0);
            boolean hasMax = railZ.stream().anyMatch(z -> Math.abs(z - maxZ) <= 0);
            if (!hasMin || !hasMax) {
                stationsMissingSide++;
            }
            for (int z : railZ) {
                // Allow edge thickness of 1; deeper interior columns are the GMB01 failure mode.
                if (z >= minZ + 2 && z <= maxZ - 2) {
                    interiorRails++;
                }
            }
        }
        assertTrue(stationsChecked >= 5, "need enough curved bridge stations, got " + stationsChecked);
        assertTrue(stationsMissingSide <= 2,
            "curved bridge sides must stay continuous; missing-side stations="
                + stationsMissingSide + "/" + stationsChecked);
        assertEquals(0, interiorRails, "GMB01: guardrails must not sit in deck interior");
    }

    @ParameterizedTest
    @CsvSource({"false,20", "false,60", "true,60"})
    void atGradeJunctionMedianDoesNotOccupyPlazaFootprint(boolean tJunction, int length) {
        RoadGoldenScenario scenario = tJunction
            ? RoadGoldenScenarioFactory.r03TJunction() : RoadGoldenScenarioFactory.r04CrossJunction();
        RoadNetwork network = scenario.network();
        if (length > 20) {
            network = new RoadNetwork();
            var center = network.createNode(new Vec2d(0, 0));
            List<Vec2d> directions = List.of(new Vec2d(0, length), new Vec2d(length, 0),
                new Vec2d(0, -length), new Vec2d(-length, 0));
            for (var point : directions.subList(0, tJunction ? 3 : 4)) {
                var end = network.createNode(point);
                var arm = network.createRoad("arm-" + point);
                network.createEdge(center.getId(), end.getId(), List.of(center.getPosition(), point), arm.getId());
            }
        }
        RoadSystemConfig config = scenario.config();
        config.setIncludeMedian(true);
        for (Road road : network.getRoads().values()) {
            RoadStyleCatalog.highway().applyTo(road);
            road.setIncludeMedian(true);
            road.getCrossSection().getStreetFurniture().setRoadLampPlacement(
                new com.plot.plugin.road.lamp.RoadLampPlacement(
                    com.plot.plugin.road.lamp.RoadLampPresets.ALL.getFirst().style(),
                    com.plot.plugin.road.lamp.RoadLampPlacement.Sides.MEDIAN, 8, 0, 2, true, false));
        }

        RoadBenchmarkHarness.PreviewRun run = RoadBenchmarkHarness.generatePreview(
            network,
            new RoadGenerator(config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()),
            scenario.terrain());

        int medianInPlaza = 0;
        for (var entry : run.aggregate().placementLayers.entrySet()) {
            if (entry.getValue() != RoadSolidLayer.MEDIAN) {
                continue;
            }
            BlockPos pos = entry.getKey();
            if (Math.abs(pos.getX()) <= 6 && Math.abs(pos.getZ()) <= 6) {
                medianInPlaza++;
            }
        }
        assertEquals(0, medianInPlaza, "GMB04: at-grade plaza must stay clear of median");
        if (length > 20) {
            assertTrue(run.aggregate().placementLayers.containsValue(RoadSolidLayer.MEDIAN));
            assertFalse(run.aggregate().acceptedRoadLamps.isEmpty());
        }
        assertTrue(run.aggregate().acceptedRoadLamps.stream().noneMatch(lamp ->
            Math.abs(lamp.support().getX()) <= 6 && Math.abs(lamp.support().getZ()) <= 6));
    }

    @Test
    void elevatedCrossingKeepsUpperMedianOnElevatedOwnerAndY() {
        RoadGoldenScenario scenario = RoadGoldenScenarioFactory.r11GradeSeparated();
        RoadSystemConfig config = scenario.config();
        Road elevated = null;
        for (Road road : scenario.network().getRoads().values()) {
            RoadStyleCatalog.highway().applyTo(road);
            road.setIncludeMedian(true);
            if ("ns".equals(road.getId())) {
                elevated = road;
            }
        }
        assertTrue(elevated != null, "precondition: R11 ns elevated road");

        Set<String> elevatedEdgeIds = new HashSet<>();
        for (RoadEdge edge : scenario.network().getEdges().values()) {
            if (elevated.getId().equals(edge.getRoadId())) {
                elevatedEdgeIds.add(edge.getId());
            }
        }
        assertFalse(elevatedEdgeIds.isEmpty(), "ns road must own edges");

        RoadBenchmarkHarness.PreviewRun run = RoadBenchmarkHarness.generatePreview(
            scenario.network(),
            new RoadGenerator(config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()),
            scenario.terrain());

        int medianOnElevated = 0;
        int maxElevatedRoadY = Integer.MIN_VALUE;
        for (String edgeId : elevatedEdgeIds) {
            RoadGenerationResult edgeResult = run.edgeResults().get(edgeId);
            assertTrue(edgeResult != null, "missing edge result for " + edgeId);
            for (Map.Entry<BlockPos, RoadSolidLayer> entry : edgeResult.placementLayers.entrySet()) {
                BlockPos pos = entry.getKey();
                if (Math.abs(pos.getX()) > 2 || Math.abs(pos.getZ()) > 6) {
                    continue;
                }
                if (entry.getValue() == RoadSolidLayer.ROAD) {
                    maxElevatedRoadY = Math.max(maxElevatedRoadY, pos.getY());
                }
            }
        }
        assertTrue(maxElevatedRoadY >= 73,
            "elevated ROAD surface must sit above lower grade, maxY=" + maxElevatedRoadY);

        for (String edgeId : elevatedEdgeIds) {
            RoadGenerationResult edgeResult = run.edgeResults().get(edgeId);
            for (Map.Entry<BlockPos, RoadSolidLayer> entry : edgeResult.placementLayers.entrySet()) {
                if (entry.getValue() != RoadSolidLayer.MEDIAN) {
                    continue;
                }
                BlockPos pos = entry.getKey();
                if (Math.abs(pos.getX()) > 2 || Math.abs(pos.getZ()) > 6) {
                    continue;
                }
                BlockPos base = pos;
                while (edgeResult.placementLayers.get(base.down()) == RoadSolidLayer.MEDIAN) {
                    base = base.down();
                }
                RoadSolidLayer support = edgeResult.placementLayers.get(base.down());
                if (support != RoadSolidLayer.ROAD && support != RoadSolidLayer.MARKING) {
                    continue;
                }
                int deckY = base.getY() - 1;
                if (deckY < maxElevatedRoadY) {
                    // Approach / lower residual on same edge — skip; require elevated band.
                    continue;
                }
                assertEquals(maxElevatedRoadY, deckY,
                    "elevated median must sit on elevated deck Y, deckY="
                        + deckY + " elevatedRoadY=" + maxElevatedRoadY);
                // Confirm in final aggregate.
                BlockRecord record = run.aggregate().placementRecords.get(base);
                assertTrue(record != null && !"minecraft:air".equals(record.newBlockId),
                    "aggregate must keep elevated median at " + base);
                medianOnElevated++;
            }
        }
        assertTrue(medianOnElevated > 0,
            "GMB06: elevated continuous road must retain median on upper deck");

        // Aggregate: lower clearance under crossing stays free of solid BRIDGE intrusions.
        int clearanceTop = maxElevatedRoadY - JunctionTerrainClearance.ELEVATED_DECK_SUPPORT_DEPTH - 1;
        for (int y = 71; y <= clearanceTop; y++) {
            for (int x = -2; x <= 2; x++) {
                BlockPos clearance = new BlockPos(x, y, 0);
                BlockRecord record = run.aggregate().placementRecords.get(clearance);
                RoadSolidLayer layer = run.aggregate().placementLayers.get(clearance);
                if (record == null) {
                    continue;
                }
                assertFalse(layer == RoadSolidLayer.BRIDGE
                        && !"minecraft:air".equals(record.newBlockId),
                    "lower clearance must not contain solid BRIDGE at " + clearance);
            }
        }
    }

    @Test
    void medianStacksAtConfiguredHeightOnCarriageway() {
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
        assertEquals(3, resolved.medianHeight);

        Map<Long, TreeSet<Integer>> ysByColumn = new HashMap<>();
        for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
            if (entry.getValue() != RoadSolidLayer.MEDIAN) {
                continue;
            }
            BlockPos pos = entry.getKey();
            if (Math.abs(pos.getX() - 20) > 6 || !resolved.occupiesMedianColumn(pos.getZ())) {
                continue;
            }
            long key = (((long) pos.getX()) << 32) ^ (pos.getZ() & 0xffffffffL);
            ysByColumn.computeIfAbsent(key, ignored -> new TreeSet<>()).add(pos.getY());
        }
        assertFalse(ysByColumn.isEmpty(), "median columns must exist");
        for (Map.Entry<Long, TreeSet<Integer>> column : ysByColumn.entrySet()) {
            TreeSet<Integer> ys = column.getValue();
            assertEquals(3, ys.size(), "median height must be 3 stacked blocks, got " + ys);
            int min = ys.first();
            assertEquals(Set.of(min, min + 1, min + 2), ys, "median Y stack must be contiguous");
            int x = (int) (column.getKey() >> 32);
            int z = (int) (column.getKey() & 0xffffffffL);
            BlockPos base = new BlockPos(x, min, z);
            RoadSolidLayer support = edge.placementLayers.get(base.down());
            assertTrue(
                support == RoadSolidLayer.ROAD || support == RoadSolidLayer.MARKING,
                "median base must sit on carriageway at " + base.down() + ", got " + support);
        }
    }

    @Test
    void asymmetricLanesKeepMedianAndCenterMarkingOnSameColumns() {
        RoadSystemConfig config = new RoadSystemConfig("asymmetric-median");
        config.setIncludeSlopeBatter(false);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setIncludeBikeLane(false);

        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("asymmetric");
        road.setLaneCount(2);
        road.getCrossSection().getCarriageway().setLaneWidthAt(0, 2);
        road.getCrossSection().getCarriageway().setLaneWidthAt(1, 4);
        road.setCenterLineStyle(CenterLineStyle.SINGLE_DASHED);
        road.setLaneDividers(true);
        road.setIncludeMedian(true);
        road.getCrossSection().getCarriageway().syncDerivedWidth(CenterLineStyle.SINGLE_DASHED, true, 0);

        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(40, 0));
        network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());

        RoadGenerationResult edge = preview(network, config, new FlatTerrainSampler(64));
        ResolvedCrossSection resolved = ResolvedCrossSection.resolve(road.getCrossSection(), config);
        int[] centerCols = CrossSectionGeometryRules.centerMarkingLateralRange(
            resolved.laneWidths, resolved.centerLineStyle, resolved.laneDividers);
        assertEquals(-1, centerCols[0], "2+4+1 center seam occupies -1");
        assertEquals(-1, centerCols[1]);
        assertEquals(centerCols[0], resolved.medianMinLateral);
        assertEquals(centerCols[1], resolved.medianMaxLateral);

        Set<Integer> markingZ = new HashSet<>();
        Set<Integer> medianZ = new HashSet<>();
        for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
            BlockPos pos = entry.getKey();
            if (Math.abs(pos.getX() - 20) > 4) {
                continue;
            }
            if (entry.getValue() == RoadSolidLayer.MARKING) {
                markingZ.add(pos.getZ());
            }
            if (entry.getValue() == RoadSolidLayer.MEDIAN) {
                medianZ.add(pos.getZ());
            }
        }
        assertTrue(markingZ.contains(-1), "center marking must land on -1, got " + markingZ);
        assertFalse(markingZ.contains(1), "center marking must not mirror to +1, got " + markingZ);
        assertTrue(medianZ.contains(-1), "median must land on -1, got " + medianZ);
        assertFalse(medianZ.contains(1), "median must not mirror to +1, got " + medianZ);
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

    @Test
    void gmd02ProtectUsesActualSurfaceAuthorityForFloorYTolerance() {
        List<Vec2d> polygon = List.of(
            new Vec2d(-2, -2), new Vec2d(2, -2), new Vec2d(2, 2), new Vec2d(-2, 2));
        // zone.floorY = 76; support depth = 1. Final pass keys clearTo off actual pavement Y.
        GradeSeparationBuildContext ctx = new GradeSeparationBuildContext(
            true, List.of(new GradeSeparationBuildContext.ProtectedUnderpassZone(polygon, 76, 70)));
        Vec2d onDeck = new Vec2d(0, 0);
        // surfaceY = floorY+1 → underlay at floorY (above zone support) allowed
        assertFalse(
            RoadCrossSectionBuilder.intrudesUnderpassBelowDeckSupport(ctx, onDeck, 77, 76),
            "surface floorY+1: direct underlay allowed");
        // surfaceY = floorY → standard support
        assertFalse(
            RoadCrossSectionBuilder.intrudesUnderpassBelowDeckSupport(ctx, onDeck, 76, 75),
            "surface floorY: standard support allowed");
        // surfaceY = floorY-1 → actual deck authority drops; underlay at 74 is support for Y=75
        assertFalse(
            RoadCrossSectionBuilder.intrudesUnderpassBelowDeckSupport(ctx, onDeck, 75, 74),
            "surface floorY-1: support follows actual surface (clearance shrinks with deck)");
        // deeper than actual support band still blocked
        assertTrue(
            RoadCrossSectionBuilder.intrudesUnderpassBelowDeckSupport(ctx, onDeck, 75, 73),
            "surface floorY-1: underlay deeper than actual support blocked");
        assertTrue(
            RoadCrossSectionBuilder.intrudesUnderpassBelowDeckSupport(ctx, onDeck, 76, 73),
            "underlay deeper than support band must be blocked");
        // Elevated own-edge ramps inside the underpass polygon use local surfaceY authority
        // (crest floorY must not starve ramp bearing slabs).
        assertFalse(
            RoadCrossSectionBuilder.intrudesUnderpassBelowDeckSupport(ctx, onDeck, 74, 73),
            "elevated ramp support at surfaceY-1 must be allowed even when |ΔfloorY|>1");
        assertFalse(
            RoadCrossSectionBuilder.intrudesUnderpassBelowDeckSupport(ctx, onDeck, 72, 71),
            "deeper elevated ramp still seats local underlay");
        assertTrue(
            RoadCrossSectionBuilder.intrudesUnderpassBelowDeckSupport(ctx, onDeck, 72, 70),
            "elevated ramp underlay deeper than local support band must be blocked");
        assertFalse(
            RoadCrossSectionBuilder.intrudesUnderpassBelowDeckSupport(ctx, new Vec2d(10, 10), 76, 75),
            "outside protected polygon must not trigger");
        GradeSeparationBuildContext lowerCtx = new GradeSeparationBuildContext(
            false, List.of(new GradeSeparationBuildContext.ProtectedUnderpassZone(polygon, 76, 70)));
        assertTrue(
            RoadCrossSectionBuilder.intrudesUnderpassBelowDeckSupport(lowerCtx, onDeck, 74, 73),
            "non-elevated foreign surface underlay below zone.floorY stays blocked");
    }

    @Test
    void gme01SameSampleDisableMustNotCancelLiveEnableOnSharedWorldColumn() {
        // Simulate diagonal snap: enable at col 0 and disable at neighboring col map to same key.
        // Production path uses liveColumns to skip self-tombstones; arbitration alone would drop enable.
        var enable = new RoadCrossSectionBuilder.MedianColumnCandidate(
            new Vec2d(0.35, 0.35), 64, 3, "minecraft:stone", 20.0, true);
        var disable = new RoadCrossSectionBuilder.MedianColumnCandidate(
            new Vec2d(-0.35, -0.35), 64, 0, null, 20.0, false);
        assertTrue(
            RoadCrossSectionBuilder.preferMedianCandidate(disable, enable),
            "precondition: equal-station disable beats enable in arbitration");
        // Diagonal road: live enable columns are recorded first; disable for other laterals that
        // snap into the same BlockPos must be skipped (covered by generateMedianBlocks liveColumns).
        // Integration: skewed edge keeps median stacks continuous.
        RoadSystemConfig config = new RoadSystemConfig("gme01-diagonal");
        config.setIncludeSlopeBatter(false);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setIncludeBikeLane(false);
        config.setPathSampleDistance(1.0);
        RoadNetwork network = new RoadNetwork();
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(40, 24));
        Road road = network.createRoad("diag-median");
        road.setCrossSection(medianSection(3, CenterLineStyle.DOUBLE_SOLID, true).copy());
        road.setDesignEntryNodeId(a.getId());
        network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());
        RoadGenerationResult edge = preview(network, config, new FlatTerrainSampler(64));
        long median = countLayer(edge, RoadSolidLayer.MEDIAN);
        assertTrue(median >= 30,
            "GME01: diagonal road must keep continuous median stacks, got " + median);
    }

    @Test
    void gmd01PreferMedianDisableBeatsEnableAtEqualStationRegardlessOfOrder() {
        var enable = new RoadCrossSectionBuilder.MedianColumnCandidate(
            new Vec2d(0, 0), 64, 3, "minecraft:stone", 20.0, true);
        var disable = new RoadCrossSectionBuilder.MedianColumnCandidate(
            new Vec2d(0, 0), 64, 0, null, 20.0, false);
        assertTrue(
            RoadCrossSectionBuilder.preferMedianCandidate(disable, enable),
            "disable must beat enable at equal station");
        assertFalse(
            RoadCrossSectionBuilder.preferMedianCandidate(enable, disable),
            "enable must not replace disable at equal station");
        var laterDisable = new RoadCrossSectionBuilder.MedianColumnCandidate(
            new Vec2d(0, 0), 64, 0, null, 20.25, false);
        var earlierEnable = new RoadCrossSectionBuilder.MedianColumnCandidate(
            new Vec2d(0, 0), 64, 3, "minecraft:stone", 19.75, true);
        assertTrue(
            RoadCrossSectionBuilder.preferMedianCandidate(laterDisable, earlierEnable),
            "later disable station must clear earlier enable");
        assertFalse(
            RoadCrossSectionBuilder.preferMedianCandidate(earlierEnable, laterDisable),
            "earlier enable must not beat later disable");
        // LOOP seam: station near L vs near 0 → LOOP_ZERO (0) wins
        var nearLength = new RoadCrossSectionBuilder.MedianColumnCandidate(
            new Vec2d(0, 0), 64, 3, "minecraft:stone", 99.0, true);
        var nearZero = new RoadCrossSectionBuilder.MedianColumnCandidate(
            new Vec2d(0, 0), 64, 1, "minecraft:andesite", 0.0, true);
        assertTrue(
            RoadCrossSectionBuilder.preferMedianCandidate(nearZero, nearLength, true, 100.0),
            "LOOP_ZERO side must beat near-L across seam");
        assertFalse(
            RoadCrossSectionBuilder.preferMedianCandidate(nearLength, nearZero, true, 100.0),
            "near-L must not beat LOOP_ZERO across seam");
    }

    @Test
    void gmc02StepMedianHeightDropLeavesNoTallResidue() {
        RoadGenerationResult result = generateMedianStep(
            false,
            medianSection(3, CenterLineStyle.DOUBLE_SOLID, true),
            StationCrossSection.at(20, medianSection(1, CenterLineStyle.DOUBLE_SOLID, true)));
        assertMedianHeightAtX(result, 10, 3);
        assertMedianHeightAtX(result, 30, 1);
        assertFalse(hasMedianTallerThan(result, 22, 40, 1),
            "GMC02: after STEP height drop, no residual 2+/3 stacks");
    }

    @Test
    void gmd01StepMedianCloseAtNonIntegerBoundaryClearsForwardAndReverse() {
        RoadCrossSection on = medianSection(3, CenterLineStyle.DOUBLE_SOLID, true);
        RoadCrossSection off = medianSection(0, CenterLineStyle.NONE, false);
        RoadGenerationResult forward = generateMedianStep(
            false, on, StationCrossSection.at(19.75, off));
        RoadGenerationResult reverse = generateMedianStep(
            true, on, StationCrossSection.at(19.75, off));
        assertMedianHeightAtX(forward, 10, 3);
        assertMedianHeightAtX(reverse, 10, 3);
        // Boundary world columns at/after STEP must have no median (not only x>=22).
        assertEquals(0, medianColumnsBetween(forward, 20, 40).size(),
            "GMD01: forward close must clear from STEP boundary world columns");
        assertEquals(0, medianColumnsBetween(reverse, 20, 40).size(),
            "GMD01: reverse close must clear from STEP boundary world columns");
        assertEquals(
            medianBlockKeys(forward),
            medianBlockKeys(reverse),
            "GMD01: forward/reverse close must emit identical MEDIAN sets");
        assertEquals(
            medianMaterialByPos(forward),
            medianMaterialByPos(reverse),
            "GMD01: forward/reverse close materials must match");
    }

    @Test
    void gmc02ReverseStorageMatchesForwardMedianBlocks() {
        RoadCrossSection tall = medianSection(3, CenterLineStyle.DOUBLE_SOLID, true);
        RoadCrossSection shortMedian = medianSection(1, CenterLineStyle.DOUBLE_SOLID, true);
        RoadGenerationResult forward = generateMedianStep(
            false, tall, StationCrossSection.at(20.25, shortMedian));
        RoadGenerationResult reverse = generateMedianStep(
            true, tall, StationCrossSection.at(20.25, shortMedian));
        assertEquals(
            medianBlockKeys(forward),
            medianBlockKeys(reverse),
            "GMC02: forward/reverse storage must emit identical MEDIAN BlockPos sets");
        assertEquals(
            medianMaterialByPos(forward),
            medianMaterialByPos(reverse),
            "GMC02: forward/reverse median materials must match");
    }

    @Test
    void gmd01LoopSeamMedianFollowsLoopZeroOwnership() {
        RoadSystemConfig config = new RoadSystemConfig("gmd-loop-median");
        config.setIncludeSlopeBatter(false);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setIncludeBikeLane(false);
        config.setPathSampleDistance(2.0);
        RoadNetwork network = new RoadNetwork();
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(40, 0));
        RoadNode c = network.createNode(new Vec2d(40, 40));
        RoadNode d = network.createNode(new Vec2d(0, 40));
        Road road = network.createRoad("loop-median");
        // 0-side / baseline: short median. L-side event at station 100: tall median.
        road.setCrossSection(medianSection(1, CenterLineStyle.SINGLE_DASHED, true).copy());
        road.getCrossSection().getStreetFurniture().setRoadLampPlacement(
            new com.plot.plugin.road.lamp.RoadLampPlacement(
                com.plot.plugin.road.lamp.RoadLampPresets.ALL.getFirst().style(),
                com.plot.plugin.road.lamp.RoadLampPlacement.Sides.MEDIAN, 8, 0, 2, true, false));
        road.setDesignEntryNodeId(a.getId());
        road.setTopologyMode(com.plot.plugin.road.model.RoadTopologyMode.LOOP);
        road.setVariableCrossSections(new RoadVariableCrossSections(
            List.of(StationCrossSection.at(100, medianSection(3, CenterLineStyle.DOUBLE_SOLID, true))),
            VariableCrossSectionTransitionMode.STEP));
        RoadEdge ab = network.createEdge(
            a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());
        network.createEdge(b.getId(), c.getId(), List.of(b.getPosition(), c.getPosition()), road.getId());
        network.createEdge(c.getId(), d.getId(), List.of(c.getPosition(), d.getPosition()), road.getId());
        network.createEdge(d.getId(), a.getId(), List.of(d.getPosition(), a.getPosition()), road.getId());
        road.setLoopSeam(com.plot.plugin.road.model.RoadLoopSeam.onSegment(
            new Vec2d(20, 0), ab.getId(), 0.5));

        RoadBenchmarkHarness.PreviewRun run = RoadBenchmarkHarness.generatePreview(
            network,
            new RoadGenerator(config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance()),
            new FlatTerrainSampler(64));
        Map<Integer, TreeSet<Integer>> heightByX = new HashMap<>();
        for (RoadGenerationResult edge : run.edgeResults().values()) {
            for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
                if (entry.getValue() != RoadSolidLayer.MEDIAN) {
                    continue;
                }
                BlockPos pos = entry.getKey();
                if (Math.abs(pos.getZ()) > 2) {
                    continue;
                }
                heightByX.computeIfAbsent(pos.getX(), ignored -> new TreeSet<>()).add(pos.getY());
            }
        }
        assertFalse(heightByX.isEmpty(), "loop must place some median");
        // Match ShoulderCurbContinuityTest: west of seam (toward L) keeps tall; east uses 0-side base.
        TreeSet<Integer> east = heightByX.getOrDefault(30, new TreeSet<>());
        TreeSet<Integer> west = heightByX.getOrDefault(10, new TreeSet<>());
        assertFalse(east.isEmpty(), "LOOP_ZERO side must place median east of seam");
        assertFalse(west.isEmpty(), "L-side must place median west of seam");
        assertEquals(1, east.size(), "LOOP_ZERO side median height should be 1, got " + east);
        assertEquals(3, west.size(), "L-side median height should be 3, got " + west);
        var aggregate = run.aggregate();
        var seamLamps = aggregate.acceptedRoadLamps.stream()
            .filter(lamp -> Math.abs(lamp.support().getZ()) <= 2
                && lamp.support().getX() >= 8 && lamp.support().getX() <= 32).toList();
        assertTrue(seamLamps.stream().anyMatch(lamp -> lamp.support().getX() < 20));
        assertTrue(seamLamps.stream().anyMatch(lamp -> lamp.support().getX() > 20));
        for (var lamp : seamLamps) {
            var base = com.plot.plugin.road.pipeline.corridor.MedianSupport.pavementBelow(aggregate, lamp.foundation());
            assertNotNull(base);
            assertTrue(lamp.voxels().stream().allMatch(voxel ->
                aggregate.placementRecords.get(voxel.position()).newBlockId.equals(voxel.block())));
        }
        assertTrue(aggregate.placementLayers.entrySet().stream().anyMatch(entry ->
            entry.getValue() == RoadSolidLayer.MARKING && Math.abs(entry.getKey().getZ()) <= 2
            && Math.abs(entry.getKey().getX() - 20) <= 3));
    }

    @Test
    void gmc04StepWidenNarrowMovesGuardrailToDeckEdge() {
        RoadCrossSection narrow = bridgeSection(6);
        RoadCrossSection wide = bridgeSection(14);
        // Valley span is x∈[8,22] — keep both STEP events inside the bridge so rails exist.
        RoadGenerationResult result = generateBridgeStep(
            false,
            narrow,
            List.of(
                StationCrossSection.at(12, wide),
                StationCrossSection.at(18.5, narrow)));
        Set<Integer> before = guardrailZAtX(result, 10);
        Set<Integer> mid = guardrailZAtX(result, 15);
        Set<Integer> after = guardrailZAtX(result, 20);
        ResolvedCrossSection narrowResolved = ResolvedCrossSection.resolve(narrow, bridgeConfig(6));
        ResolvedCrossSection wideResolved = ResolvedCrossSection.resolve(wide, bridgeConfig(6));
        int narrowMax = RoadDimensionUtils.maxLateralOffset(
            RoadCorridorWidth.bridgeDeckWidthBlocks(narrowResolved));
        int wideMax = RoadDimensionUtils.maxLateralOffset(
            RoadCorridorWidth.bridgeDeckWidthBlocks(wideResolved));
        assertFalse(before.isEmpty(), "narrow approach must place guardrails, got " + before);
        assertFalse(mid.isEmpty(), "wide STEP must place guardrails, got " + mid);
        assertTrue(mid.stream().anyMatch(z -> Math.abs(z) >= wideMax - 1),
            "wide STEP must move guardrail outward, got " + mid + " wideMax=" + wideMax);
        assertTrue(after.stream().anyMatch(z -> Math.abs(z) <= narrowMax + 1),
            "narrowing STEP must pull guardrail back, got " + after + " narrowMax=" + narrowMax);
    }

    @Test
    void r08R10R11DeckUnderlaysAreStructuralAndNotOrphaned() {
        assertDeckUnderlaysStructural(RoadGoldenScenarioFactory.r08Bridge());
        assertDeckUnderlaysStructural(RoadGoldenScenarioFactory.r10WaterCrossing());
        assertR11ElevatedDeckSupportAndClearance(false);
    }

    @Test
    void r11WideDeckAggregateSupportAndClearance() {
        assertR11ElevatedDeckSupportAndClearance(true);
    }

    /**
     * GMD03: elevated/lower Edge IDs locate footprints; aggregate proves support + overlap clearance.
     * {@code wideDeck} applies highway outer bands as a separate acceptance from original R11.
     */
    private static void assertR11ElevatedDeckSupportAndClearance(boolean wideDeck) {
        RoadGoldenScenario scenario = RoadGoldenScenarioFactory.r11GradeSeparated();
        Road elevated = scenario.network().getRoads().values().stream()
            .filter(road -> "ns".equals(road.getId()))
            .findFirst()
            .orElseThrow();
        Road lower = scenario.network().getRoads().values().stream()
            .filter(road -> !"ns".equals(road.getId()))
            .findFirst()
            .orElseThrow();
        if (wideDeck) {
            for (Road road : scenario.network().getRoads().values()) {
                RoadStyleCatalog.highway().applyTo(road);
            }
        }
        Set<String> elevatedEdgeIds = new HashSet<>();
        Set<String> lowerEdgeIds = new HashSet<>();
        for (RoadEdge edge : scenario.network().getEdges().values()) {
            if (elevated.getId().equals(edge.getRoadId())) {
                elevatedEdgeIds.add(edge.getId());
            }
            if (lower.getId().equals(edge.getRoadId())) {
                lowerEdgeIds.add(edge.getId());
            }
        }
        RoadBenchmarkHarness.PreviewRun run = RoadBenchmarkHarness.generatePreview(
            scenario.network(),
            new RoadGenerator(
                scenario.config(),
                IdentityCoordinateService.INSTANCE,
                BlockProjectionHandler.getInstance()),
            scenario.terrain());
        RoadGenerationResult aggregate = run.aggregate();

        // Footprints from owner edges (XZ of hard pavement), then verify on aggregate.
        Map<Long, Integer> elevatedRoadY = new HashMap<>();
        Map<Long, Integer> lowerRoadY = new HashMap<>();
        collectRoadFootprintYs(run, elevatedEdgeIds, elevatedRoadY);
        collectRoadFootprintYs(run, lowerEdgeIds, lowerRoadY);
        assertFalse(elevatedRoadY.isEmpty(), "elevated ROAD footprint required");
        assertFalse(lowerRoadY.isEmpty(), "lower ROAD footprint required");

        int maxElevatedRoadY = elevatedRoadY.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        assertTrue(maxElevatedRoadY >= 73, "elevated ROAD surface required, maxY=" + maxElevatedRoadY);

        int floatingDeck = 0;
        int supportedDeck = 0;
        for (Map.Entry<Long, Integer> entry : elevatedRoadY.entrySet()) {
            int y = entry.getValue();
            if (y < maxElevatedRoadY) {
                continue; // skip approach ramps below crest
            }
            int x = (int) (entry.getKey() >> 32);
            int z = (int) (entry.getKey() & 0xffffffffL);
            BlockPos surface = new BlockPos(x, y, z);
            BlockPos below = surface.down();
            // Confirm aggregate still has the elevated surface.
            BlockRecord surfaceRecord = aggregate.placementRecords.get(surface);
            RoadSolidLayer surfaceLayer = aggregate.placementLayers.get(surface);
            assertTrue(surfaceRecord != null && !"minecraft:air".equals(surfaceRecord.newBlockId),
                "GMD03: elevated surface must exist in aggregate at " + surface);
            assertTrue(surfaceLayer == RoadSolidLayer.ROAD || isHardDeck(surfaceLayer),
                "GMD03: elevated surface layer at " + surface);
            RoadSolidLayer supportLayer = aggregate.placementLayers.get(below);
            BlockRecord supportRecord = aggregate.placementRecords.get(below);
            boolean supported = supportLayer == RoadSolidLayer.BRIDGE
                && supportRecord != null
                && isStructuralMaterial(supportRecord.newBlockId);
            if (supported) {
                supportedDeck++;
            } else {
                floatingDeck++;
            }
        }
        assertTrue(supportedDeck > 0, "elevated ROAD deck must exist");
        assertEquals(0, floatingDeck,
            "GMD03: elevated crest ROAD must keep aggregate BRIDGE underlay with placementRecord");

        if (wideDeck) {
            int floatingOuter = 0;
            int supportedOuter = 0;
            for (String edgeId : elevatedEdgeIds) {
                RoadGenerationResult edge = run.edgeResults().get(edgeId);
                for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
                    if (!isHardDeck(entry.getValue()) || entry.getValue() == RoadSolidLayer.ROAD) {
                        continue;
                    }
                    BlockPos pos = entry.getKey();
                    if (pos.getY() < maxElevatedRoadY - 1) {
                        continue;
                    }
                    BlockPos below = pos.down();
                    RoadSolidLayer supportLayer = aggregate.placementLayers.get(below);
                    BlockRecord supportRecord = aggregate.placementRecords.get(below);
                    boolean supported = (supportLayer == RoadSolidLayer.BRIDGE
                            || isHardDeck(supportLayer))
                        && supportRecord != null
                        && isStructuralMaterial(supportRecord.newBlockId);
                    if (supported) {
                        supportedOuter++;
                    } else {
                        floatingOuter++;
                    }
                }
            }
            assertTrue(supportedOuter > 0, "wide-deck outer bands must exist on elevated road");
            assertEquals(0, floatingOuter,
                "GMD03: wide-deck outer bands must keep aggregate structural underlay");
        }

        // GMD03: every XZ where elevated crest overlaps lower pavement — support + clearance.
        int overlapChecked = 0;
        int supportDepth = JunctionTerrainClearance.ELEVATED_DECK_SUPPORT_DEPTH;
        for (Map.Entry<Long, Integer> elev : elevatedRoadY.entrySet()) {
            Integer lowY = lowerRoadY.get(elev.getKey());
            if (lowY == null) {
                continue;
            }
            int elevY = elev.getValue();
            if (elevY < maxElevatedRoadY || elevY <= lowY + supportDepth + 1) {
                continue;
            }
            int x = (int) (elev.getKey() >> 32);
            int z = (int) (elev.getKey() & 0xffffffffL);
            overlapChecked++;
            BlockPos lowerSurface = new BlockPos(x, lowY, z);
            BlockRecord lowerRecord = aggregate.placementRecords.get(lowerSurface);
            assertTrue(lowerRecord != null && !"minecraft:air".equals(lowerRecord.newBlockId),
                "GMD03: lower road must remain at overlap " + lowerSurface);

            BlockPos support = new BlockPos(x, elevY - supportDepth, z);
            BlockRecord supportRecord = aggregate.placementRecords.get(support);
            RoadSolidLayer supportLayer = aggregate.placementLayers.get(support);
            assertTrue(supportRecord != null && isStructuralMaterial(supportRecord.newBlockId),
                "GMD03: overlap support record required at " + support);
            assertEquals(RoadSolidLayer.BRIDGE, supportLayer,
                "GMD03: overlap support must be BRIDGE at " + support);

            int clearanceTop = elevY - supportDepth - 1;
            for (int y = lowY + 1; y <= clearanceTop; y++) {
                BlockPos clearance = new BlockPos(x, y, z);
                BlockRecord record = aggregate.placementRecords.get(clearance);
                RoadSolidLayer layer = aggregate.placementLayers.get(clearance);
                boolean solidPlacement = record != null
                    && !"minecraft:air".equals(record.newBlockId)
                    && (layer == RoadSolidLayer.BRIDGE
                        || layer == RoadSolidLayer.SUBGRADE
                        || layer == RoadSolidLayer.MEDIAN
                        || layer == RoadSolidLayer.GUARDRAIL);
                assertFalse(solidPlacement,
                    "GMD03: overlap clearance must stay free at " + clearance
                        + " layer=" + layer
                        + " block=" + (record != null ? record.newBlockId : null));
                // Missing record: FlatTerrainSampler / R11 flat terrain is below lower road —
                // treat as empty air only when terrain surface is at or below lower pavement.
                if (record == null) {
                    int terrainY = scenario.terrain().sampleSurfaceY(new Vec2d(x, z));
                    assertTrue(terrainY <= lowY,
                        "GMD03: missing clearance record at " + clearance
                            + " but terrain Y=" + terrainY + " exceeds lower road");
                }
            }
        }
        assertTrue(overlapChecked > 0, "GMD03: must find elevated/lower overlap columns");

        // Historical under-deck intrusion regression (keep).
        for (BlockPos pos : List.of(
                new BlockPos(0, 71, 6), new BlockPos(0, 71, 12), new BlockPos(0, 71, 18),
                new BlockPos(0, 72, 6), new BlockPos(0, 72, 12), new BlockPos(0, 72, 18),
                new BlockPos(0, 73, 6), new BlockPos(0, 73, 12),
                new BlockPos(0, 74, 6))) {
            BlockRecord record = aggregate.placementRecords.get(pos);
            RoadSolidLayer layer = aggregate.placementLayers.get(pos);
            assertTrue(record == null || "minecraft:air".equals(record.newBlockId),
                "under-deck intrusion must stay cleared at " + pos);
            assertFalse(layer == RoadSolidLayer.BRIDGE || layer == RoadSolidLayer.SUBGRADE,
                "GMD03: clearance must not retain solid structure at " + pos + ", layer=" + layer);
        }
    }

    private static void collectRoadFootprintYs(
            RoadBenchmarkHarness.PreviewRun run,
            Set<String> edgeIds,
            Map<Long, Integer> outMaxY) {
        for (String edgeId : edgeIds) {
            RoadGenerationResult edge = run.edgeResults().get(edgeId);
            if (edge == null) {
                continue;
            }
            for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
                if (entry.getValue() != RoadSolidLayer.ROAD) {
                    continue;
                }
                BlockPos pos = entry.getKey();
                long key = (((long) pos.getX()) << 32) ^ (pos.getZ() & 0xffffffffL);
                outMaxY.merge(key, pos.getY(), Math::max);
            }
        }
    }

    private static void assertDeckUnderlaysStructural(RoadGoldenScenario scenario) {
        RoadGenerationResult edge = preview(
            scenario.network(), scenario.config(), scenario.terrain());
        int orphanBridge = 0;
        int checkedSlabs = 0;
        for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
            if (entry.getValue() != RoadSolidLayer.BRIDGE) {
                continue;
            }
            BlockPos pos = entry.getKey();
            BlockRecord record = edge.placementRecords.get(pos);
            if (record != null && !isStructuralMaterial(record.newBlockId)) {
                orphanBridge++;
                continue;
            }
            // Near-surface slab: hard deck / facility within support depth above.
            boolean deckAbove = false;
            for (int dy = 1; dy <= JunctionTerrainClearance.ELEVATED_DECK_SUPPORT_DEPTH + 1; dy++) {
                RoadSolidLayer above = edge.placementLayers.get(pos.up(dy));
                if (isHardDeck(above)
                        || above == RoadSolidLayer.GUARDRAIL
                        || above == RoadSolidLayer.MARKING
                        || above == RoadSolidLayer.MEDIAN) {
                    deckAbove = true;
                    break;
                }
            }
            if (deckAbove) {
                checkedSlabs++;
                continue;
            }
            // Deep pier stacks: another BRIDGE above, no hard deck nearby — allowed.
            if (edge.placementLayers.get(pos.up()) == RoadSolidLayer.BRIDGE) {
                continue;
            }
            orphanBridge++;
        }
        assertTrue(checkedSlabs > 0, scenario.id() + " must emit near-surface deck slabs");
        assertEquals(0, orphanBridge,
            scenario.id() + " BRIDGE must be structural deck slab or pier, not orphan");
        assertEquals(0, edge.unsupportedPavementCount, scenario.id() + " unsupported pavement");
    }

    private static boolean hasStructuralDeckSupport(RoadGenerationResult edge, BlockPos guardrailPos) {
        return hasStructuralSupportBelow(edge, guardrailBase(edge, guardrailPos));
    }

    private static boolean hasStructuralSupportBelow(RoadGenerationResult edge, BlockPos surfacePos) {
        BlockPos below = surfacePos.down();
        RoadSolidLayer support = edge.placementLayers.get(below);
        if (support == RoadSolidLayer.ROAD
                || support == RoadSolidLayer.SHOULDER
                || support == RoadSolidLayer.SIDEWALK
                || support == RoadSolidLayer.BIKE_LANE
                || support == RoadSolidLayer.BRIDGE
                || support == RoadSolidLayer.SUBGRADE) {
            BlockRecord record = edge.placementRecords.get(below);
            // GMC05: missing record is not evidence of structural support.
            return record != null && isStructuralMaterial(record.newBlockId);
        }
        return false;
    }

    private static boolean isStructuralMaterial(String blockId) {
        if (blockId == null || blockId.isBlank() || "minecraft:air".equals(blockId)) {
            return false;
        }
        // Prefer shared terrain-residue gate; keep a small fluid/plant blacklist.
        if (com.plot.plugin.road.pipeline.corridor.RoadSurfacePlacementPass
                .isTerrainResidueBlock(blockId)) {
            return false;
        }
        String id = blockId.toLowerCase();
        return !(id.contains("water")
            || id.contains("lava")
            || id.contains("bubble")
            || id.contains("kelp")
            || id.contains("seagrass")
            || id.contains("torch")
            || id.contains("flower")
            || id.contains("snow")
            || id.contains("carpet"));
    }

    private static BlockPos guardrailBase(RoadGenerationResult edge, BlockPos pos) {
        BlockPos base = pos;
        while (edge.placementLayers.get(base.down()) == RoadSolidLayer.GUARDRAIL) {
            base = base.down();
        }
        return base;
    }

    private static boolean isHardDeck(RoadSolidLayer layer) {
        return layer == RoadSolidLayer.ROAD
            || layer == RoadSolidLayer.SHOULDER
            || layer == RoadSolidLayer.SIDEWALK
            || layer == RoadSolidLayer.BIKE_LANE;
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

    private static RoadCrossSection medianSection(
            int height, CenterLineStyle center, boolean enableMedian) {
        RoadCrossSection section = new RoadCrossSection();
        section.getCarriageway().setWidth(8);
        section.getCarriageway().setLaneCount(2);
        section.getCarriageway().setLaneWidthAt(0, 3);
        section.getCarriageway().setLaneWidthAt(1, 3);
        section.getMarkings().setCenterLineStyle(center);
        section.getMarkings().setLaneDividers(true);
        section.getCarriageway().syncDerivedWidth(center, true, 0);
        section.getMedian().setEnabled(enableMedian && height > 0);
        section.getMedian().setHeight(Math.max(1, height));
        section.getMedian().setMaterial("minecraft:stone_brick_wall");
        section.getShoulder().setEnabled(false);
        section.getSidewalk().setEnabled(false);
        section.getBikeLane().setEnabled(false);
        return section;
    }

    private static RoadCrossSection bridgeSection(int width) {
        RoadCrossSection section = new RoadCrossSection();
        section.getCarriageway().setWidth(width);
        section.getShoulder().setEnabled(false);
        section.getSidewalk().setEnabled(false);
        section.getBikeLane().setEnabled(false);
        section.getMedian().setEnabled(false);
        return section;
    }

    private static RoadGenerationResult generateMedianStep(
            boolean reversed,
            RoadCrossSection baseline,
            StationCrossSection... events) {
        RoadSystemConfig config = new RoadSystemConfig("gmc-median-step");
        config.setIncludeSlopeBatter(false);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setIncludeBikeLane(false);
        config.setPathSampleDistance(2.0);
        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(60, 0));
        Road road = network.createRoad("median-step");
        road.setCrossSection(baseline.copy());
        road.setDesignEntryNodeId(start.getId());
        road.setVariableCrossSections(new RoadVariableCrossSections(
            List.of(events), VariableCrossSectionTransitionMode.STEP));
        RoadNode from = reversed ? end : start;
        RoadNode to = reversed ? start : end;
        network.createEdge(from.getId(), to.getId(),
            List.of(from.getPosition(), to.getPosition()), road.getId());
        return preview(network, config, new FlatTerrainSampler(64));
    }

    private static RoadGenerationResult generateBridgeStep(
            boolean reversed,
            RoadCrossSection baseline,
            List<StationCrossSection> events) {
        RoadSystemConfig config = bridgeConfig(6);
        config.setPathSampleDistance(2.0);
        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(60, 0));
        Road road = network.createRoad("bridge-step");
        road.setCrossSection(baseline.copy());
        road.setIncludeBridgeGuardrail(true);
        road.setDesignEntryNodeId(start.getId());
        road.setVariableCrossSections(new RoadVariableCrossSections(
            events, VariableCrossSectionTransitionMode.STEP));
        RoadNode from = reversed ? end : start;
        RoadNode to = reversed ? start : end;
        network.createEdge(from.getId(), to.getId(),
            List.of(from.getPosition(), to.getPosition()), road.getId());
        return preview(network, config, valleyTerrain());
    }

    private static void assertMedianHeightAtX(RoadGenerationResult result, int x, int expectedHeight) {
        Map<Integer, TreeSet<Integer>> byZ = new HashMap<>();
        for (Map.Entry<BlockPos, RoadSolidLayer> entry : result.placementLayers.entrySet()) {
            if (entry.getValue() != RoadSolidLayer.MEDIAN) {
                continue;
            }
            BlockPos pos = entry.getKey();
            if (Math.abs(pos.getX() - x) > 1) {
                continue;
            }
            byZ.computeIfAbsent(pos.getZ(), ignored -> new TreeSet<>()).add(pos.getY());
        }
        assertFalse(byZ.isEmpty(), "median expected near x=" + x);
        for (TreeSet<Integer> ys : byZ.values()) {
            assertEquals(expectedHeight, ys.size(),
                "median height near x=" + x + " expected " + expectedHeight + ", got " + ys);
        }
    }

    private static boolean hasMedianTallerThan(
            RoadGenerationResult result, int xMin, int xMax, int maxHeight) {
        Map<Long, TreeSet<Integer>> columns = medianColumnsBetween(result, xMin, xMax);
        for (TreeSet<Integer> ys : columns.values()) {
            if (ys.size() > maxHeight) {
                return true;
            }
        }
        return false;
    }

    private static Map<Long, TreeSet<Integer>> medianColumnsBetween(
            RoadGenerationResult result, int xMin, int xMax) {
        Map<Long, TreeSet<Integer>> columns = new HashMap<>();
        for (Map.Entry<BlockPos, RoadSolidLayer> entry : result.placementLayers.entrySet()) {
            if (entry.getValue() != RoadSolidLayer.MEDIAN) {
                continue;
            }
            BlockPos pos = entry.getKey();
            if (pos.getX() < xMin || pos.getX() > xMax) {
                continue;
            }
            long key = (((long) pos.getX()) << 32) ^ (pos.getZ() & 0xffffffffL);
            columns.computeIfAbsent(key, ignored -> new TreeSet<>()).add(pos.getY());
        }
        return columns;
    }

    private static Set<String> medianBlockKeys(RoadGenerationResult result) {
        return result.placementLayers.entrySet().stream()
            .filter(entry -> entry.getValue() == RoadSolidLayer.MEDIAN)
            .map(entry -> entry.getKey().getX() + "," + entry.getKey().getY() + "," + entry.getKey().getZ())
            .collect(Collectors.toCollection(TreeSet::new));
    }

    private static Map<String, String> medianMaterialByPos(RoadGenerationResult result) {
        Map<String, String> materials = new HashMap<>();
        for (Map.Entry<BlockPos, RoadSolidLayer> entry : result.placementLayers.entrySet()) {
            if (entry.getValue() != RoadSolidLayer.MEDIAN) {
                continue;
            }
            BlockPos pos = entry.getKey();
            BlockRecord record = result.placementRecords.get(pos);
            materials.put(
                pos.getX() + "," + pos.getY() + "," + pos.getZ(),
                record != null ? Objects.toString(record.newBlockId, "") : "");
        }
        return materials;
    }

    private static Set<Integer> guardrailZAtX(RoadGenerationResult result, int x) {
        Set<Integer> zs = new HashSet<>();
        for (Map.Entry<BlockPos, RoadSolidLayer> entry : result.placementLayers.entrySet()) {
            if (entry.getValue() != RoadSolidLayer.GUARDRAIL) {
                continue;
            }
            BlockPos pos = entry.getKey();
            if (Math.abs(pos.getX() - x) <= 1) {
                zs.add(pos.getZ());
            }
        }
        return zs;
    }
}
