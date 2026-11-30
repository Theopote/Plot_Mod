package com.plot.plugin.road.pipeline.corridor;

import com.plot.api.geometry.Vec2d;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.alignment.RoadJunctionCenterlineResolver;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadLoopSeam;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.RoadTopologyMode;
import com.plot.plugin.road.model.section.RoadCrossSection;
import com.plot.plugin.road.model.section.RoadVariableCrossSections;
import com.plot.plugin.road.model.section.StationCrossSection;
import com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidLayerPriority;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.5.3.2-A — sidewalk / bike lane geometry, ownership and continuity (SB01–SB05).
 */
class SidewalkBikeLaneContinuityTest {

    @Test
    void roadPriorityStrictlyBeatsBikeLane() {
        assertTrue(RoadSolidLayerPriority.of(RoadSolidLayer.ROAD)
            > RoadSolidLayerPriority.of(RoadSolidLayer.BIKE_LANE));
        assertTrue(RoadSolidLayerPriority.of(RoadSolidLayer.BIKE_LANE)
            > RoadSolidLayerPriority.of(RoadSolidLayer.SIDEWALK));
    }

    /** SB01: mask must keep ROAD when bike tries to last-write the same column. */
    @Test
    void surfaceMaskKeepsCarriagewayWhenBikeWritesSameColumn() {
        RoadSurfaceMask mask = new RoadSurfaceMask();
        ColumnKey key = new ColumnKey(10, 0);
        mask.put(key, new SurfaceCell(new Vec2d(10, 0), 64, RoadSolidLayer.ROAD, "minecraft:stone"));
        mask.put(key, new SurfaceCell(new Vec2d(10, 0), 64, RoadSolidLayer.BIKE_LANE, "minecraft:blue_concrete"));
        SurfaceCell cell = mask.get(key);
        assertNotNull(cell);
        assertEquals(RoadSolidLayer.ROAD, cell.layer());
        assertEquals("minecraft:stone", cell.materialId());
    }

    /** SB01: sharp U-bend — bike must not replace ROAD columns inside the carriageway footprint. */
    @Test
    void sharpBendBikeLaneDoesNotOverwriteCarriageway() {
        RoadGenerationResult result = generatePolyline(List.of(
            new Vec2d(0, 0), new Vec2d(30, 0), new Vec2d(30, 4), new Vec2d(0, 4)),
            fullBands(false), false);
        Map<BlockPos, String> road = materialByPosition(result, RoadSolidLayer.ROAD);
        Map<BlockPos, String> bike = materialByPosition(result, RoadSolidLayer.BIKE_LANE);
        assertFalse(road.isEmpty(), "carriageway must exist");
        assertFalse(bike.isEmpty(), "bike lane must exist outside carriageway");
        for (BlockPos bikePos : bike.keySet()) {
            assertFalse(road.containsKey(bikePos),
                "bike must not share BlockPos with ROAD: " + bikePos);
        }
        // Interior of the lower approach must remain ROAD, not bike.
        assertEquals("minecraft:smooth_stone", roadMaterialAt(result, 15, 0));
    }

    /** SB02: generated even-width columns match signed lateral map. */
    @Test
    void evenWidthStraightPlacesDistinctOuterBandMaterials() {
        RoadGenerationResult result = generatePolyline(
            List.of(new Vec2d(0, 0), new Vec2d(40, 0)), fullBands(false), false);
        assertEquals("minecraft:smooth_stone", layerMaterialAt(result, 20, 0, RoadSolidLayer.ROAD));
        assertEquals("minecraft:andesite", layerMaterialAt(result, 20, -3, RoadSolidLayer.SHOULDER));
        assertEquals("minecraft:andesite", layerMaterialAt(result, 20, 4, RoadSolidLayer.SHOULDER));
        assertEquals("minecraft:blue_concrete", layerMaterialAt(result, 20, -5, RoadSolidLayer.BIKE_LANE));
        assertEquals("minecraft:blue_concrete", layerMaterialAt(result, 20, 6, RoadSolidLayer.BIKE_LANE));
        assertEquals("minecraft:stone_bricks", layerMaterialAt(result, 20, -8, RoadSolidLayer.SIDEWALK));
        assertEquals("minecraft:stone_bricks", layerMaterialAt(result, 20, 9, RoadSolidLayer.SIDEWALK));
    }

    /** SB02 / reverse storage: same BlockPos→layer/material map. */
    @Test
    void reverseStorageKeepsOuterBandMaterialMap() {
        List<Vec2d> design = List.of(new Vec2d(0, 0), new Vec2d(20, 0), new Vec2d(28, 8), new Vec2d(40, 8));
        RoadGenerationResult forward = generatePolyline(design, fullBands(false), false);
        RoadGenerationResult reverse = generatePolyline(design, fullBands(false), true);
        assertEquals(materialByPosition(forward, RoadSolidLayer.ROAD),
            materialByPosition(reverse, RoadSolidLayer.ROAD));
        assertEquals(materialByPosition(forward, RoadSolidLayer.BIKE_LANE),
            materialByPosition(reverse, RoadSolidLayer.BIKE_LANE));
        assertEquals(materialByPosition(forward, RoadSolidLayer.SIDEWALK),
            materialByPosition(reverse, RoadSolidLayer.SIDEWALK));
        assertEquals(materialByPosition(forward, RoadSolidLayer.SHOULDER),
            materialByPosition(reverse, RoadSolidLayer.SHOULDER));
    }

    /** SB03: disabled bike/sidewalk leave no placements of those layers. */
    @Test
    void disabledOuterBandsProduceNoPlacements() {
        RoadCrossSection section = new RoadCrossSection();
        section.getCarriageway().setWidth(6);
        section.getShoulder().setEnabled(true);
        section.getShoulder().setWidth(1);
        section.getBikeLane().setEnabled(false);
        section.getSidewalk().setEnabled(false);
        RoadGenerationResult result = generatePolyline(
            List.of(new Vec2d(0, 0), new Vec2d(30, 0)), section, false);
        assertTrue(materialByPosition(result, RoadSolidLayer.BIKE_LANE).isEmpty());
        assertTrue(materialByPosition(result, RoadSolidLayer.SIDEWALK).isEmpty());
        assertFalse(materialByPosition(result, RoadSolidLayer.SHOULDER).isEmpty());
    }

    /**
     * SB04: unequal crossroads — sidewalk of wide road must not claim narrow ROAD columns;
     * both roads keep sidewalk materials where they own the outer band.
     */
    @Test
    void unequalCrossroadsOuterBandsRespectCarriagewayPriority() {
        RoadSystemConfig config = baseConfig();
        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setManualElevation(64.0);
        junction.setCornerRadius(4.0);
        RoadNode east = network.createNode(new Vec2d(40, 0));
        RoadNode north = network.createNode(new Vec2d(0, 40));
        Road wide = network.createRoad("wide");
        applyBands(wide, 10, 1, 2, 3);
        wide.setDesignEntryNodeId(junction.getId());
        Road narrow = network.createRoad("narrow");
        applyBands(narrow, 6, 1, 0, 2);
        narrow.setDesignEntryNodeId(junction.getId());
        RoadEdge wideEdge = network.createEdge(
            junction.getId(), east.getId(),
            List.of(junction.getPosition(), east.getPosition()), wide.getId());
        RoadEdge narrowEdge = network.createEdge(
            junction.getId(), north.getId(),
            List.of(junction.getPosition(), north.getPosition()), narrow.getId());

        var centerlines = RoadJunctionCenterlineResolver.forNetwork(network);
        // Near narrow centerline inside its carriageway → ROAD even when wide sidewalk is closer in plan.
        Vec2d onNarrowRoad = new Vec2d(1.0, 12.0);
        assertEquals(RoadSolidLayer.ROAD,
            JunctionCrossSectionFill.resolveSurfaceLayer(
                onNarrowRoad, junction.getId(), List.of(wideEdge, narrowEdge),
                network, config, 1.0, centerlines));

        RoadGenerator generator = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        var preview = new RoadNetworkGenerator(generator)
            .generatePreview(network, new FlatTerrainSampler(64));
        assertNotNull(preview);
        RoadGenerationResult aggregate = preview.aggregate();
        assertFalse(materialByPosition(aggregate, RoadSolidLayer.SIDEWALK).isEmpty(),
            "junction network must stamp sidewalk");
        // Carriageway columns must not be sidewalk/bike at mid-approach of each arm.
        assertEquals(RoadSolidLayer.ROAD, aggregate.placementLayers.entrySet().stream()
            .filter(e -> e.getKey().getX() == 20 && Math.abs(e.getKey().getZ()) <= 1
                && !"minecraft:air".equals(aggregate.placementRecords.get(e.getKey()).newBlockId))
            .map(Map.Entry::getValue)
            .findFirst()
            .orElse(null));
        assertEquals(RoadSolidLayer.ROAD, aggregate.placementLayers.entrySet().stream()
            .filter(e -> e.getKey().getZ() == 20 && Math.abs(e.getKey().getX()) <= 1
                && !"minecraft:air".equals(aggregate.placementRecords.get(e.getKey()).newBlockId))
            .map(Map.Entry::getValue)
            .findFirst()
            .orElse(null));
    }

    /** SB04: diagonal unequal crossroads must still respect carriageway ownership (ROAD beats bike/sidewalk). */
    @Test
    void diagonalUnequalCrossroadsOuterBandsRespectCarriagewayPriority() {
        double radians = Math.toRadians(30.0);
        RoadSystemConfig config = baseConfig();
        RoadNetwork network = new RoadNetwork();

        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setManualElevation(64.0);
        junction.setCornerRadius(4.0);

        RoadNode east = network.createNode(rotate(new Vec2d(40, 0), radians));
        RoadNode west = network.createNode(rotate(new Vec2d(-40, 0), radians));
        RoadNode north = network.createNode(rotate(new Vec2d(0, 40), radians));
        RoadNode south = network.createNode(rotate(new Vec2d(0, -40), radians));

        Road wide = network.createRoad("wide-diag");
        applyBands(wide, 10, 1, 2, 3);
        wide.setDesignEntryNodeId(junction.getId());
        Road narrow = network.createRoad("narrow-diag");
        applyBands(narrow, 6, 1, 0, 2);
        narrow.setDesignEntryNodeId(junction.getId());

        RoadEdge wideEdge = network.createEdge(
            junction.getId(), east.getId(),
            List.of(junction.getPosition(), east.getPosition()), wide.getId());
        RoadEdge narrowEdge = network.createEdge(
            junction.getId(), north.getId(),
            List.of(junction.getPosition(), north.getPosition()), narrow.getId());

        var centerlines = RoadJunctionCenterlineResolver.forNetwork(network);
        // Axis-aligned sample point (1,12) inside the narrow arm: rotate it with the whole network.
        Vec2d onNarrowRoad = rotate(new Vec2d(1.0, 12.0), radians);
        assertEquals(RoadSolidLayer.ROAD,
            JunctionCrossSectionFill.resolveSurfaceLayer(
                onNarrowRoad, junction.getId(), List.of(wideEdge, narrowEdge),
                network, config, 1.0, centerlines));

        RoadGenerator generator = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        var preview = new RoadNetworkGenerator(generator)
            .generatePreview(network, new FlatTerrainSampler(64));
        assertNotNull(preview);
        RoadGenerationResult aggregate = preview.aggregate();

        assertFalse(materialByPosition(aggregate, RoadSolidLayer.BIKE_LANE).isEmpty(),
            "diagonal junction must stamp some bike lane");
        assertFalse(materialByPosition(aggregate, RoadSolidLayer.SIDEWALK).isEmpty(),
            "diagonal junction must stamp some sidewalk");

        int x = (int) Math.round(onNarrowRoad.x);
        int z = (int) Math.round(onNarrowRoad.y);
        assertTrue(hasLayerAt(aggregate, x, z, RoadSolidLayer.ROAD),
            "junction ROAD must win at the chosen narrow-carriageway point");
        assertFalse(hasLayerAt(aggregate, x, z, RoadSolidLayer.BIKE_LANE),
            "bike lane must not overwrite ROAD at the expected narrow-carriageway point");
        assertFalse(hasLayerAt(aggregate, x, z, RoadSolidLayer.SIDEWALK),
            "sidewalk must not overwrite ROAD at the expected narrow-carriageway point");
    }

    /** SB05: STEP sidewalk 0→4 and bike 1→3 — columns change together without ROAD intrusion. */
    @Test
    void stepWidenOuterBandsWithoutInvadingCarriageway() {
        RoadCrossSection narrow = sectionBands(6, 1, 1, 0, "minecraft:smooth_stone",
            "minecraft:andesite", "minecraft:blue_concrete", "minecraft:stone_bricks");
        RoadCrossSection wide = sectionBands(6, 1, 3, 4, "minecraft:smooth_stone",
            "minecraft:andesite", "minecraft:light_blue_concrete", "minecraft:bricks");
        RoadGenerationResult result = generateVariable(
            List.of(new Vec2d(0, 0), new Vec2d(60, 0)),
            List.of(StationCrossSection.at(30, wide)),
            narrow,
            VariableCrossSectionTransitionMode.STEP,
            false);

        assertTrue(materialByPosition(result, RoadSolidLayer.SIDEWALK).isEmpty()
                || !hasLayerAt(result, 20, -8, RoadSolidLayer.SIDEWALK),
            "before STEP sidewalk width 0 must not pave outer sidewalk");
        assertEquals("minecraft:blue_concrete",
            layerMaterialAt(result, 20, -4, RoadSolidLayer.BIKE_LANE));
        assertEquals("minecraft:light_blue_concrete",
            layerMaterialAt(result, 40, -6, RoadSolidLayer.BIKE_LANE));
        assertEquals("minecraft:bricks",
            layerMaterialAt(result, 40, -9, RoadSolidLayer.SIDEWALK));
        // Carriageway column stays ROAD after widen.
        assertEquals("minecraft:smooth_stone",
            layerMaterialAt(result, 40, 0, RoadSolidLayer.ROAD));
        Map<BlockPos, String> road = materialByPosition(result, RoadSolidLayer.ROAD);
        for (BlockPos bikePos : materialByPosition(result, RoadSolidLayer.BIKE_LANE).keySet()) {
            assertFalse(road.containsKey(bikePos), "STEP widen bike must not claim ROAD cells");
        }
    }

    /** SB05: SMOOTH sidewalk 4→0 disappears without residual bricks in late stations. */
    @Test
    void smoothSidewalkCollapseRemovesOuterMaterial() {
        RoadCrossSection withSw = sectionBands(6, 1, 1, 4, "minecraft:smooth_stone",
            "minecraft:andesite", "minecraft:blue_concrete", "minecraft:bricks");
        RoadCrossSection noSw = sectionBands(6, 1, 1, 0, "minecraft:smooth_stone",
            "minecraft:andesite", "minecraft:blue_concrete", "minecraft:bricks");
        RoadGenerationResult result = generateVariable(
            List.of(new Vec2d(0, 0), new Vec2d(60, 0)),
            List.of(StationCrossSection.at(0, withSw), StationCrossSection.at(50, noSw)),
            withSw,
            VariableCrossSectionTransitionMode.SMOOTH,
            false);
        assertEquals("minecraft:bricks",
            layerMaterialAt(result, 5, 9, RoadSolidLayer.SIDEWALK));
        assertFalse(hasLayerAt(result, 55, 9, RoadSolidLayer.SIDEWALK),
            "after SMOOTH collapse outer sidewalk column must be empty");
    }

    /** SB05: STEP reverse storage must keep outer-band material maps identical. */
    @Test
    void stepWidenOuterBandsReverseStorageKeepsOuterBandMaterials() {
        RoadCrossSection narrow = sectionBands(6, 1, 1, 0,
            "minecraft:smooth_stone",
            "minecraft:andesite",
            "minecraft:blue_concrete_base",
            "minecraft:bricks_base");
        RoadCrossSection wide = sectionBands(6, 1, 3, 4,
            "minecraft:smooth_stone",
            "minecraft:andesite",
            "minecraft:light_blue_concrete_wide",
            "minecraft:bricks_wide");

        var forward = generateVariable(
            List.of(new Vec2d(0, 0), new Vec2d(60, 0)),
            List.of(StationCrossSection.at(30, wide)),
            narrow,
            VariableCrossSectionTransitionMode.STEP,
            false);
        var reverse = generateVariable(
            List.of(new Vec2d(0, 0), new Vec2d(60, 0)),
            List.of(StationCrossSection.at(30, wide)),
            narrow,
            VariableCrossSectionTransitionMode.STEP,
            true);

        assertEquals(materialByPosition(forward, RoadSolidLayer.BIKE_LANE),
            materialByPosition(reverse, RoadSolidLayer.BIKE_LANE),
            "bike material map must match under reverse storage");
        assertEquals(materialByPosition(forward, RoadSolidLayer.SIDEWALK),
            materialByPosition(reverse, RoadSolidLayer.SIDEWALK),
            "sidewalk material map must match under reverse storage");
    }

    /** SB05: LOOP seam changes outer-band ownership without residual columns. */
    @Test
    void loopSeamChangesBikeAndSidewalkOuterBands() {
        RoadSystemConfig config = baseConfig();
        RoadCrossSection base = sectionBands(6, 1, 1, 0,
            "minecraft:smooth_stone",
            "minecraft:andesite",
            "minecraft:blue_concrete_base",
            "minecraft:bricks_base");
        RoadCrossSection wide = sectionBands(6, 1, 3, 4,
            "minecraft:smooth_stone",
            "minecraft:andesite",
            "minecraft:light_blue_concrete_wide",
            "minecraft:bricks_wide");

        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(60, 0));
        RoadNode b = network.createNode(new Vec2d(60, 40));
        RoadNode c = network.createNode(new Vec2d(0, 40));

        Road road = network.createRoad("loop-bands");
        road.setWidth(6);
        road.setDesignEntryNodeId(start.getId());
        road.setCrossSection(base.copy());
        road.setVariableCrossSections(new RoadVariableCrossSections(List.of(
            StationCrossSection.at(100, wide)
        ), VariableCrossSectionTransitionMode.STEP));
        road.setTopologyMode(RoadTopologyMode.LOOP);

        RoadEdge seamEdge = network.createEdge(
            start.getId(), end.getId(),
            List.of(start.getPosition(), end.getPosition()), road.getId());
        network.createEdge(end.getId(), b.getId(),
            List.of(end.getPosition(), b.getPosition()), road.getId());
        network.createEdge(b.getId(), c.getId(),
            List.of(b.getPosition(), c.getPosition()), road.getId());
        network.createEdge(c.getId(), start.getId(),
            List.of(c.getPosition(), start.getPosition()), road.getId());

        road.setLoopSeam(RoadLoopSeam.onSegment(new Vec2d(30, 0), seamEdge.getId(), 0.5));

        RoadGenerator generator = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        var preview = new RoadNetworkGenerator(generator)
            .generatePreview(network, new FlatTerrainSampler(64));
        assertNotNull(preview);
        var aggregate = preview.aggregate();

        // Before seam: bike is wide (z=+7 and -7), sidewalk exists (z=+8 and -10).
        assertEquals("minecraft:light_blue_concrete_wide",
            layerMaterialAt(aggregate, 29, 7, RoadSolidLayer.BIKE_LANE));
        // Even-width outer bands are asymmetric: for bikeLaneWidth=3 with shoulder=1 on
        // the negative side the band occupies z=-6..-4 (not -7..-5).
        assertEquals("minecraft:light_blue_concrete_wide",
            layerMaterialAt(aggregate, 29, -6, RoadSolidLayer.BIKE_LANE));
        assertEquals("minecraft:bricks_wide",
            layerMaterialAt(aggregate, 29, 8, RoadSolidLayer.SIDEWALK));
        assertEquals("minecraft:bricks_wide",
            layerMaterialAt(aggregate, 29, -10, RoadSolidLayer.SIDEWALK));

        // On/after seam: bike is base only (z=+5 and -4), sidewalk absent.
        assertEquals("minecraft:blue_concrete_base",
            layerMaterialAt(aggregate, 30, 5, RoadSolidLayer.BIKE_LANE));
        assertEquals("minecraft:blue_concrete_base",
            layerMaterialAt(aggregate, 30, -4, RoadSolidLayer.BIKE_LANE));
        assertFalse(hasLayerAt(aggregate, 30, 7, RoadSolidLayer.BIKE_LANE));
        assertFalse(hasLayerAt(aggregate, 30, -6, RoadSolidLayer.BIKE_LANE));
        assertFalse(hasLayerAt(aggregate, 30, 8, RoadSolidLayer.SIDEWALK));
        assertFalse(hasLayerAt(aggregate, 30, -10, RoadSolidLayer.SIDEWALK));
    }

    private static RoadCrossSection fullBands(boolean reverseMaterials) {
        return sectionBands(6, 1, 2, 3,
            reverseMaterials ? "minecraft:cobblestone" : "minecraft:smooth_stone",
            "minecraft:andesite",
            "minecraft:blue_concrete",
            "minecraft:stone_bricks");
    }

    private static RoadCrossSection sectionBands(
            int roadW, int shoulderW, int bikeW, int sidewalkW,
            String roadMat, String shoulderMat, String bikeMat, String sidewalkMat) {
        RoadCrossSection section = new RoadCrossSection();
        section.getCarriageway().setWidth(roadW);
        section.getCarriageway().setMaterial(roadMat);
        section.getShoulder().setEnabled(shoulderW > 0);
        section.getShoulder().setWidth(Math.max(0, shoulderW));
        section.getShoulder().setMaterial(shoulderMat);
        section.getBikeLane().setEnabled(bikeW > 0);
        section.getBikeLane().setWidth(Math.max(0, bikeW));
        section.getBikeLane().setMaterial(bikeMat);
        section.getSidewalk().setEnabled(sidewalkW > 0);
        section.getSidewalk().setWidth(Math.max(0, sidewalkW));
        section.getSidewalk().setMaterial(sidewalkMat);
        return section;
    }

    private static void applyBands(Road road, int roadW, int shoulderW, int bikeW, int sidewalkW) {
        road.setWidth(roadW);
        road.setIncludeShoulder(shoulderW > 0);
        road.setShoulderWidth(shoulderW);
        road.setIncludeBikeLane(bikeW > 0);
        if (bikeW > 0) {
            road.setBikeLaneWidth(bikeW);
        }
        road.setIncludeSidewalk(sidewalkW > 0);
        if (sidewalkW > 0) {
            road.setSidewalkWidth(sidewalkW);
        }
        road.getCrossSection().getCarriageway().setMaterial("minecraft:smooth_stone");
        road.getCrossSection().getShoulder().setMaterial("minecraft:andesite");
        road.getCrossSection().getBikeLane().setMaterial("minecraft:blue_concrete");
        road.getCrossSection().getSidewalk().setMaterial("minecraft:stone_bricks");
    }

    private static RoadSystemConfig baseConfig() {
        RoadSystemConfig config = new RoadSystemConfig("sidewalk-bike");
        config.setRoadWidth(6);
        config.setIncludeShoulder(true);
        config.setShoulderWidth(1);
        config.setIncludeBikeLane(false);
        config.setIncludeSidewalk(false);
        config.setIncludeSlopeBatter(false);
        config.setPathSampleDistance(5.0);
        config.setDefaultCornerRadius(4.0f);
        return config;
    }

    private static RoadGenerationResult generatePolyline(
            List<Vec2d> designPoints, RoadCrossSection template, boolean reversedStorage) {
        RoadSystemConfig config = baseConfig();
        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(designPoints.getFirst());
        RoadNode end = network.createNode(designPoints.getLast());
        Road road = network.createRoad("bands");
        road.setDesignEntryNodeId(start.getId());
        road.setCrossSection(template.copy());
        RoadNode from = reversedStorage ? end : start;
        RoadNode to = reversedStorage ? start : end;
        java.util.ArrayList<Vec2d> centerline = new java.util.ArrayList<>(designPoints);
        if (reversedStorage) {
            java.util.Collections.reverse(centerline);
        }
        RoadEdge edge = network.createEdge(from.getId(), to.getId(), centerline, road.getId());
        return new RoadGenerator(config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance())
            .generateEdge(network, edge, from, to, new FlatTerrainSampler(64), null);
    }

    private static RoadGenerationResult generateVariable(
            List<Vec2d> designPoints,
            List<StationCrossSection> events,
            RoadCrossSection base,
            VariableCrossSectionTransitionMode mode,
            boolean reversedStorage) {
        RoadSystemConfig config = baseConfig();
        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(designPoints.getFirst());
        RoadNode end = network.createNode(designPoints.getLast());
        Road road = network.createRoad("vcs-bands");
        road.setDesignEntryNodeId(start.getId());
        road.setCrossSection(base.copy());
        road.setVariableCrossSections(new RoadVariableCrossSections(events, mode));
        RoadNode from = reversedStorage ? end : start;
        RoadNode to = reversedStorage ? start : end;
        java.util.ArrayList<Vec2d> centerline = new java.util.ArrayList<>(designPoints);
        if (reversedStorage) {
            java.util.Collections.reverse(centerline);
        }
        RoadEdge edge = network.createEdge(from.getId(), to.getId(), centerline, road.getId());
        return new RoadGenerator(config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance())
            .generateEdge(network, edge, from, to, new FlatTerrainSampler(64), null);
    }

    private static Vec2d rotate(Vec2d p, double radians) {
        if (p == null) return null;
        double c = Math.cos(radians);
        double s = Math.sin(radians);
        return new Vec2d(p.x * c - p.y * s, p.x * s + p.y * c);
    }

    private static Map<BlockPos, String> materialByPosition(
            RoadGenerationResult result, RoadSolidLayer layer) {
        Map<BlockPos, String> map = new TreeMap<>((a, b) -> {
            int c = Integer.compare(a.getX(), b.getX());
            if (c != 0) return c;
            c = Integer.compare(a.getY(), b.getY());
            if (c != 0) return c;
            return Integer.compare(a.getZ(), b.getZ());
        });
        for (var entry : result.placementLayers.entrySet()) {
            if (entry.getValue() != layer) {
                continue;
            }
            var record = result.placementRecords.get(entry.getKey());
            if (record == null || "minecraft:air".equals(record.newBlockId)) {
                continue;
            }
            map.put(entry.getKey(), record.newBlockId);
        }
        return map;
    }

    private static String layerMaterialAt(
            RoadGenerationResult result, int x, int z, RoadSolidLayer layer) {
        for (var entry : result.placementLayers.entrySet()) {
            if (entry.getValue() != layer) {
                continue;
            }
            BlockPos pos = entry.getKey();
            if (pos.getX() != x || pos.getZ() != z) {
                continue;
            }
            var record = result.placementRecords.get(pos);
            if (record == null || "minecraft:air".equals(record.newBlockId)) {
                continue;
            }
            return record.newBlockId;
        }
        return null;
    }

    private static String roadMaterialAt(RoadGenerationResult result, int x, int z) {
        return layerMaterialAt(result, x, z, RoadSolidLayer.ROAD);
    }

    private static boolean hasLayerAt(RoadGenerationResult result, int x, int z, RoadSolidLayer layer) {
        return layerMaterialAt(result, x, z, layer) != null;
    }
}
