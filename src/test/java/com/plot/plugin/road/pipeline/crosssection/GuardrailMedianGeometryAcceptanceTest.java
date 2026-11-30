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

    @Test
    void atGradeJunctionMedianDoesNotOccupyPlazaFootprint() {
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
    void gmc01ProtectAllowsDeckSupportButBlocksClearanceIntrusion() {
        List<Vec2d> polygon = List.of(
            new Vec2d(-2, -2), new Vec2d(2, -2), new Vec2d(2, 2), new Vec2d(-2, 2));
        // floorY = elevated pavement authority Y=76; support at 75; clearance top 74.
        GradeSeparationBuildContext ctx = new GradeSeparationBuildContext(
            true, List.of(new GradeSeparationBuildContext.ProtectedUnderpassZone(polygon, 76, 70)));
        Vec2d onDeck = new Vec2d(0, 0);
        assertFalse(
            RoadCrossSectionBuilder.intrudesUnderpassBelowDeckSupport(ctx, onDeck, 76, 75),
            "necessary support band under elevated authority must remain");
        assertTrue(
            RoadCrossSectionBuilder.intrudesUnderpassBelowDeckSupport(ctx, onDeck, 76, 73),
            "underlay deeper than support band must be blocked");
        assertTrue(
            RoadCrossSectionBuilder.intrudesUnderpassBelowDeckSupport(ctx, onDeck, 73, 72),
            "foreign surface claiming clearance Y must be blocked");
        assertFalse(
            RoadCrossSectionBuilder.intrudesUnderpassBelowDeckSupport(ctx, new Vec2d(10, 10), 76, 75),
            "outside protected polygon must not trigger");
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
    void gmc03StepMedianAndCenterlineOffClearsPriorStacks() {
        RoadGenerationResult result = generateMedianStep(
            false,
            medianSection(3, CenterLineStyle.DOUBLE_SOLID, true),
            StationCrossSection.at(20, medianSection(0, CenterLineStyle.NONE, false)));
        assertMedianHeightAtX(result, 10, 3);
        assertEquals(0, medianColumnsBetween(result, 22, 40).size(),
            "GMC03: median+centerline off must clear columns after STEP");
    }

    @Test
    void gmc02ReverseStorageMatchesForwardMedianBlocks() {
        RoadCrossSection tall = medianSection(3, CenterLineStyle.DOUBLE_SOLID, true);
        RoadCrossSection shortMedian = medianSection(1, CenterLineStyle.DOUBLE_SOLID, true);
        RoadGenerationResult forward = generateMedianStep(
            false, tall, StationCrossSection.at(20, shortMedian));
        RoadGenerationResult reverse = generateMedianStep(
            true, tall, StationCrossSection.at(20, shortMedian));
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
     * GMC05: edge results locate elevated owner columns; aggregate alone proves final support.
     * {@code wideDeck} applies highway outer bands as a separate acceptance from original R11.
     */
    private static void assertR11ElevatedDeckSupportAndClearance(boolean wideDeck) {
        RoadGoldenScenario scenario = RoadGoldenScenarioFactory.r11GradeSeparated();
        Road elevated = scenario.network().getRoads().values().stream()
            .filter(road -> "ns".equals(road.getId()))
            .findFirst()
            .orElseThrow();
        if (wideDeck) {
            for (Road road : scenario.network().getRoads().values()) {
                RoadStyleCatalog.highway().applyTo(road);
            }
        }
        Set<String> elevatedEdgeIds = new HashSet<>();
        for (RoadEdge edge : scenario.network().getEdges().values()) {
            if (elevated.getId().equals(edge.getRoadId())) {
                elevatedEdgeIds.add(edge.getId());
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

        int maxElevatedRoadY = Integer.MIN_VALUE;
        for (String edgeId : elevatedEdgeIds) {
            RoadGenerationResult edge = run.edgeResults().get(edgeId);
            for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
                if (entry.getValue() != RoadSolidLayer.ROAD) {
                    continue;
                }
                BlockPos pos = entry.getKey();
                if (Math.abs(pos.getX()) <= 3) {
                    maxElevatedRoadY = Math.max(maxElevatedRoadY, pos.getY());
                }
            }
        }
        assertTrue(maxElevatedRoadY >= 73, "elevated ROAD surface required, maxY=" + maxElevatedRoadY);

        int floatingDeck = 0;
        int supportedDeck = 0;
        for (String edgeId : elevatedEdgeIds) {
            RoadGenerationResult edge = run.edgeResults().get(edgeId);
            for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
                // GMC05: elevated carriageway owner columns only.
                if (entry.getValue() != RoadSolidLayer.ROAD) {
                    continue;
                }
                BlockPos pos = entry.getKey();
                if (Math.abs(pos.getX()) > 3 || pos.getY() < maxElevatedRoadY) {
                    continue;
                }
                // Owner scope from elevated edge; support evidence only from final aggregate.
                BlockPos below = pos.down();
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
        }
        assertTrue(supportedDeck > 0, "elevated ROAD deck must exist");
        assertEquals(0, floatingDeck,
            "GMC05: elevated ROAD must keep aggregate BRIDGE underlay with placementRecord");

        if (wideDeck) {
            // NS elevated road: X is lateral — outer shoulder/bike/sidewalk sit beyond |x|<=3.
            int floatingOuter = 0;
            int supportedOuter = 0;
            for (String edgeId : elevatedEdgeIds) {
                RoadGenerationResult edge = run.edgeResults().get(edgeId);
                for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
                    if (!isHardDeck(entry.getValue()) || entry.getValue() == RoadSolidLayer.ROAD) {
                        continue;
                    }
                    BlockPos pos = entry.getKey();
                    if (Math.abs(pos.getX()) < 3 || Math.abs(pos.getX()) > 12) {
                        continue;
                    }
                    if (Math.abs(pos.getZ()) > 8 || pos.getY() < maxElevatedRoadY - 1) {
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
                "GMC05: wide-deck outer bands must keep aggregate structural underlay");
        }

        // Under-deck clearance: no solid BRIDGE/SUBGRADE residue in reserved headroom.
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
                "GMC05: clearance must not retain solid structure at " + pos + ", layer=" + layer);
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
