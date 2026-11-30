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
import java.util.Set;
import java.util.TreeSet;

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
    void r08R10R11DeckUnderlaysAreStructuralAndNotOrphaned() {
        assertDeckUnderlaysStructural(RoadGoldenScenarioFactory.r08Bridge());
        assertDeckUnderlaysStructural(RoadGoldenScenarioFactory.r10WaterCrossing());
        assertR11ElevatedDeckSupportAndClearance();
    }

    private static void assertR11ElevatedDeckSupportAndClearance() {
        RoadGoldenScenario scenario = RoadGoldenScenarioFactory.r11GradeSeparated();
        Road elevated = scenario.network().getRoads().values().stream()
            .filter(road -> "ns".equals(road.getId()))
            .findFirst()
            .orElseThrow();
        for (Road road : scenario.network().getRoads().values()) {
            RoadStyleCatalog.highway().applyTo(road);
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

        int floatingDeck = 0;
        int supportedDeck = 0;
        for (String edgeId : elevatedEdgeIds) {
            RoadGenerationResult edge = run.edgeResults().get(edgeId);
            for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
                if (!isHardDeck(entry.getValue())) {
                    continue;
                }
                BlockPos pos = entry.getKey();
                if (Math.abs(pos.getX()) > 3) {
                    continue;
                }
                if (hasStructuralSupportBelow(edge, pos)
                        || hasStructuralSupportBelow(run.aggregate(), pos)) {
                    supportedDeck++;
                } else {
                    floatingDeck++;
                }
            }
        }
        assertTrue(supportedDeck > 0, "elevated hard deck must exist");
        assertEquals(0, floatingDeck, "GMB07: elevated hard deck must keep structural underlay");

        // Known historical under-deck intrusions must stay cleared.
        for (BlockPos pos : List.of(
                new BlockPos(0, 71, 6), new BlockPos(0, 71, 12), new BlockPos(0, 71, 18),
                new BlockPos(0, 72, 6), new BlockPos(0, 72, 12), new BlockPos(0, 72, 18),
                new BlockPos(0, 73, 6), new BlockPos(0, 73, 12),
                new BlockPos(0, 74, 6))) {
            BlockRecord record = run.aggregate().placementRecords.get(pos);
            assertTrue(record == null || "minecraft:air".equals(record.newBlockId),
                "under-deck intrusion must stay cleared at " + pos);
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
            return record == null || isStructuralMaterial(record.newBlockId);
        }
        return false;
    }

    private static boolean isStructuralMaterial(String blockId) {
        if (blockId == null || blockId.isBlank() || "minecraft:air".equals(blockId)) {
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
            || id.contains("grass")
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
}
