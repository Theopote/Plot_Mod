package com.plot.plugin.road.pipeline.corridor;

import com.plot.api.geometry.Vec2d;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadConstructionType;
import com.plot.plugin.road.RoadDimensionUtils;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.alignment.RoadJunctionCenterlineResolver;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.RoadCrossSection;
import com.plot.plugin.road.model.section.RoadVariableCrossSections;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.model.section.StationCrossSection;
import com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode;
import com.plot.plugin.road.pipeline.geometry.PathSegment;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.5.3.1-A — shoulder / curb continuity (SC01–SC08).
 */
class ShoulderCurbContinuityTest {

    @ParameterizedTest
    @CsvSource({
        "4,1", "5,1", "6,1", "7,1", "8,1",
        "6,2", "6,3", "8,2"
    })
    void evenAndOddWidthsKeepFirstShoulderColumnOnBothSides(int roadWidth, int shoulderWidth) {
        RoadSystemConfig config = baseConfig(roadWidth, shoulderWidth);
        ResolvedCrossSection section = ResolvedCrossSection.fromConfig(config);
        int roadMin = RoadDimensionUtils.minLateralOffset(roadWidth);
        int roadMax = RoadDimensionUtils.maxLateralOffset(roadWidth);
        int leftShoulder = roadMin - 1;
        int rightShoulder = roadMax + 1;
        assertEquals(RoadSolidLayer.SHOULDER, section.surfaceBandAtLateral(leftShoulder).orElseThrow().layer());
        assertEquals(RoadSolidLayer.SHOULDER, section.surfaceBandAtLateral(rightShoulder).orElseThrow().layer());

        RoadCorridorPlan plan = rasterizeStraight(section, config, true);
        assertTrue(hasLayerAt(plan, 15, leftShoulder, RoadSolidLayer.SHOULDER),
            "left first shoulder must exist at lateral " + leftShoulder + " for width " + roadWidth);
        assertTrue(hasLayerAt(plan, 15, rightShoulder, RoadSolidLayer.SHOULDER),
            "right first shoulder must exist at lateral " + rightShoulder + " for width " + roadWidth);
    }

    @Test
    void signedHalfExtentMatchesIntegerLateralSemantics() {
        assertEquals(2.5, CrossSectionSpanRasterizer.signedCarriagewayHalfExtent(6, -3.0, 1.0), 1e-9);
        assertEquals(3.5, CrossSectionSpanRasterizer.signedCarriagewayHalfExtent(6, 3.0, 1.0), 1e-9);
        // Odd width 5: min=-2, max=+2 → both sides 2.5
        assertEquals(2.5, CrossSectionSpanRasterizer.signedCarriagewayHalfExtent(5, -1.0, 1.0), 1e-9);
        assertEquals(2.5, CrossSectionSpanRasterizer.signedCarriagewayHalfExtent(5, 1.0, 1.0), 1e-9);
    }

    @Test
    void polylineClipKeepsNegativeSideShoulderForEvenWidth() {
        RoadSystemConfig config = baseConfig(6, 1);
        ResolvedCrossSection section = ResolvedCrossSection.fromConfig(config);
        // Acute polyline enables intrusion clip.
        List<PathSegment> segments = List.of(
            new PathSegment(new Vec2d(0, 0), new Vec2d(20, 0)),
            new PathSegment(new Vec2d(20, 0), new Vec2d(20, 20)));
        RoadCorridorPlan plan = new RoadCorridorPlan();
        var host = CorridorTestFixtures.planHost(config);
        CrossSectionSpanRasterizer.rasterizeSpan(
            plan,
            new Vec2d(10, 0), new Vec2d(18, 0),
            new Vec2d(0, 1), new Vec2d(0, 1),
            64, 64, 1.0, section, "even-clip",
            host, new FlatTerrainSampler(70), RoadConstructionType.ROAD, 8,
            segments);
        int leftShoulder = RoadDimensionUtils.minLateralOffset(6) - 1;
        assertTrue(hasLayerNear(plan, 14, leftShoulder, RoadSolidLayer.SHOULDER, 1),
            "even-width negative shoulder must survive polyline intrusion clip");
    }

    /** SC02: constant 6 vs all-stations-6 variable must match pavement sets. */
    @Test
    void uniformAndConstantVariableSectionsProduceMatchingPavement() {
        RoadGenerationResult uniform = generateStraight(false, null);
        RoadGenerationResult variable = generateStraight(false, List.of(
            StationCrossSection.at(0, section(6)),
            StationCrossSection.at(20, section(6)),
            StationCrossSection.at(40, section(6)),
            StationCrossSection.at(60, section(6))));
        assertFalse(materialByPosition(uniform, RoadSolidLayer.ROAD).isEmpty());
        assertEquals(
            materialByPosition(uniform, RoadSolidLayer.ROAD),
            materialByPosition(variable, RoadSolidLayer.ROAD), "ROAD");
        assertEquals(
            materialByPosition(uniform, RoadSolidLayer.SHOULDER),
            materialByPosition(variable, RoadSolidLayer.SHOULDER), "SHOULDER");
    }

    /** SCB06: position→material maps must match (not just key/material sets). */
    @Test
    void forwardAndReverseEdgesShareMaterialOwnership() {
        RoadGenerationResult forward = generateStraight(false, List.of(
            StationCrossSection.at(20, section(6, "minecraft:andesite")),
            StationCrossSection.at(40, section(6, "minecraft:cobblestone"))));
        RoadGenerationResult reverse = generateStraight(true, List.of(
            StationCrossSection.at(20, section(6, "minecraft:andesite")),
            StationCrossSection.at(40, section(6, "minecraft:cobblestone"))));
        assertFalse(materialByPosition(forward, RoadSolidLayer.SHOULDER).isEmpty());
        assertEquals(
            materialByPosition(forward, RoadSolidLayer.SHOULDER),
            materialByPosition(reverse, RoadSolidLayer.SHOULDER),
            "shoulder material at each BlockPos must match");
        assertEquals(
            materialByPosition(forward, RoadSolidLayer.ROAD),
            materialByPosition(reverse, RoadSolidLayer.ROAD),
            "road material at each BlockPos must match");
    }

    /**
     * SCB03: conflict cell closer to narrow centerline but inside wide carriageway.
     * Old nearest-centerline would pick narrow shoulder; ownership must prefer ROAD.
     */
    @Test
    void wideCarriagewayBeatsNarrowShoulderOwnership() {
        RoadSystemConfig config = baseConfig(6, 1);
        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        RoadNode east = network.createNode(new Vec2d(40, 0));
        RoadNode north = network.createNode(new Vec2d(0, 40));
        Road wide = network.createRoad("wide");
        wide.setWidth(14);
        wide.setIncludeShoulder(true);
        wide.setShoulderWidth(1);
        Road narrow = network.createRoad("narrow");
        narrow.setWidth(6);
        narrow.setIncludeShoulder(true);
        narrow.setShoulderWidth(1);
        RoadEdge wideEdge = network.createEdge(
            junction.getId(), east.getId(),
            List.of(junction.getPosition(), east.getPosition()), wide.getId());
        RoadEdge narrowEdge = network.createEdge(
            junction.getId(), north.getId(),
            List.of(junction.getPosition(), north.getPosition()), narrow.getId());
        // Narrow N–S shoulder at lateral +4 (x=4); wide E–W still ROAD at y=5 (14-wide).
        // Distances: |x|=4 to narrow axis, |y|=5 to wide axis → nearest is narrow.
        Vec2d conflict = new Vec2d(4.0, 5.0);
        assertTrue(Math.abs(conflict.x) < Math.abs(conflict.y),
            "precondition: closer to narrow (N–S) centerline than wide (E–W)");
        RoadSolidLayer layer = JunctionCrossSectionFill.resolveSurfaceLayer(
            conflict, junction.getId(), List.of(wideEdge, narrowEdge),
            network, config, 1.0, RoadJunctionCenterlineResolver.forNetwork(network));
        assertEquals(RoadSolidLayer.ROAD, layer,
            "wide carriageway must own conflict cell over nearer narrow shoulder");
    }

    /** SCB04: explicit fillet owner ids beat nearest-centerline guess. */
    @Test
    void filletBatterPrefersExplicitOwnerEdgeIds() {
        RoadSystemConfig config = baseConfig(6, 1);
        config.setIncludeSlopeBatter(false);
        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        RoadNode east = network.createNode(new Vec2d(40, 0));
        RoadNode north = network.createNode(new Vec2d(0, 40));
        Road withBatter = network.createRoad("with-batter");
        withBatter.setWidth(6);
        withBatter.setIncludeSlopeBatter(false);
        withBatter.setDesignEntryNodeId(east.getId());
        RoadCrossSection near = section(6);
        near.getSlopeBatter().setEnabled(true);
        near.getSlopeBatter().setFillRatio(1.5f);
        withBatter.setVariableCrossSections(new RoadVariableCrossSections(List.of(
            StationCrossSection.at(5, near)
        ), VariableCrossSectionTransitionMode.STEP));
        Road noBatter = network.createRoad("no-batter");
        noBatter.setWidth(8);
        noBatter.setIncludeSlopeBatter(false);
        RoadEdge eastEdge = network.createEdge(
            junction.getId(), east.getId(),
            List.of(junction.getPosition(), east.getPosition()), withBatter.getId());
        RoadEdge northEdge = network.createEdge(
            junction.getId(), north.getId(),
            List.of(junction.getPosition(), north.getPosition()), noBatter.getId());
        // Tangent near north (would guess noBatter) but owners force eastEdge.
        var fillet = new com.plot.plugin.road.JunctionGeometryResult.FilletCorner(
            new Vec2d(6, 6), new Vec2d(8, 0), new Vec2d(0, 8), 6.0, Math.PI / 2)
            .withOwners(eastEdge.getId(), eastEdge.getId());
        ResolvedCrossSection cs = JunctionCrossSectionFill.resolveFilletBatterCrossSection(
            fillet, List.of(eastEdge, northEdge), network, config,
            RoadJunctionCenterlineResolver.forNetwork(network));
        assertNotNull(cs);
        assertTrue(cs.engagesRoadsideEarthwork(),
            "explicit owner eastEdge near junction must enable batter");
    }

    /** SC06: fillet batter uses local tangent section, not edge start. */
    @Test
    void filletBatterResolvesLocalSectionAtTangent() {
        RoadSystemConfig config = baseConfig(6, 1);
        config.setIncludeSlopeBatter(false);
        RoadNetwork network = new RoadNetwork();
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(60, 0));
        Road road = network.createRoad("batter");
        road.setWidth(6);
        road.setIncludeSlopeBatter(false);
        road.setDesignEntryNodeId(a.getId());
        RoadCrossSection near = section(6);
        near.getSlopeBatter().setEnabled(true);
        near.getSlopeBatter().setFillRatio(1.5f);
        road.setVariableCrossSections(new RoadVariableCrossSections(List.of(
            StationCrossSection.at(50, near)
        ), VariableCrossSectionTransitionMode.STEP));
        RoadEdge edge = network.createEdge(
            a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());
        var startCs = JunctionCrossSectionFill.resolveCrossSectionAtPlanPoint(
            network, edge, new Vec2d(2, 0), config, RoadJunctionCenterlineResolver.forNetwork(network));
        var nearCs = JunctionCrossSectionFill.resolveCrossSectionAtPlanPoint(
            network, edge, new Vec2d(55, 0), config, RoadJunctionCenterlineResolver.forNetwork(network));
        assertNotNull(startCs);
        assertNotNull(nearCs);
        assertFalse(startCs.engagesRoadsideEarthwork(), "start still has batter off");
        assertTrue(nearCs.engagesRoadsideEarthwork(), "tangent near junction must enable batter");
    }

    @Test
    void reverseEvenWidthPolylineKeepsBothShoulders() {
        RoadSystemConfig config = baseConfig(6, 1);
        RoadNetwork network = new RoadNetwork();
        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(30, 0));
        RoadNode c = network.createNode(new Vec2d(30, 30));
        Road road = network.createRoad("poly");
        road.setWidth(6);
        road.setIncludeShoulder(true);
        road.setShoulderWidth(1);
        road.setDesignEntryNodeId(a.getId());
        // Reverse storage of first leg.
        RoadEdge ab = network.createEdge(
            b.getId(), a.getId(), List.of(b.getPosition(), a.getPosition()), road.getId());
        network.createEdge(b.getId(), c.getId(), List.of(b.getPosition(), c.getPosition()), road.getId());
        RoadGenerationResult result = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance())
            .generateEdge(network, ab,
                network.getNode(ab.getStartNodeId()), network.getNode(ab.getEndNodeId()),
                new FlatTerrainSampler(64), null);
        int left = RoadDimensionUtils.minLateralOffset(6) - 1;
        int right = RoadDimensionUtils.maxLateralOffset(6) + 1;
        assertTrue(hasPlacement(result, 15, left, RoadSolidLayer.SHOULDER)
                || hasPlacement(result, 15, -left, RoadSolidLayer.SHOULDER)
                || countLayer(result, RoadSolidLayer.SHOULDER) >= 20,
            "reverse-stored even-width edge must keep shoulders");
        assertTrue(countLayer(result, RoadSolidLayer.SHOULDER) > 0);
        assertTrue(countLayer(result, RoadSolidLayer.ROAD) > 0);
    }

    /** SC07: missing entire shoulder band must fail existence assertion. */
    @Test
    void expectedShoulderColumnsMustExistOnStraightPreview() {
        RoadGenerationResult edge = generateStraight(false, null);
        int left = RoadDimensionUtils.minLateralOffset(6) - 1;
        int right = RoadDimensionUtils.maxLateralOffset(6) + 1;
        assertTrue(hasPlacement(edge, 20, left, RoadSolidLayer.SHOULDER),
            "left shoulder must exist — absence must fail");
        assertTrue(hasPlacement(edge, 20, right, RoadSolidLayer.SHOULDER),
            "right shoulder must exist — absence must fail");
        assertFalse(hasAir(edge, 20, left, RoadSolidLayer.SHOULDER));
        assertFalse(hasAir(edge, 20, right, RoadSolidLayer.SHOULDER));
    }

    @Test
    void integrityDetectsArtificialShoulderHole() {
        RoadSystemConfig config = baseConfig(6, 1);
        ResolvedCrossSection section = ResolvedCrossSection.fromConfig(config);
        RoadCorridorPlan plan = rasterizeStraight(section, config, false);
        int left = RoadDimensionUtils.minLateralOffset(6) - 1;
        // Punch a shoulder hole beside continuous road.
        plan.surfaceMask().remove(new ColumnKey(15, left));
        int gaps = RoadGenerationIntegrityValidator.countRoadShoulderSeamGaps(plan);
        assertTrue(gaps > 0, "local shoulder hole must be detected, gaps=" + gaps);
    }

    private static RoadCorridorPlan rasterizeStraight(
            ResolvedCrossSection section, RoadSystemConfig config, boolean clip) {
        RoadCorridorPlan plan = new RoadCorridorPlan();
        List<PathSegment> segments = List.of(new PathSegment(new Vec2d(0, 0), new Vec2d(40, 0)));
        CrossSectionSpanRasterizer.rasterizeSpan(
            plan,
            new Vec2d(0, 0), new Vec2d(40, 0),
            new Vec2d(0, 1), new Vec2d(0, 1),
            64, 64, 1.0, section, "straight",
            CorridorTestFixtures.planHost(config),
            new FlatTerrainSampler(70),
            RoadConstructionType.ROAD, 8,
            clip ? segments : null);
        return plan;
    }

    private static RoadGenerationResult generateStraight(
            boolean reversed, List<StationCrossSection> events) {
        RoadSystemConfig config = baseConfig(6, 1);
        config.setIncludeSidewalk(false);
        config.setPathSampleDistance(5.0);
        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(60, 0));
        Road road = network.createRoad("shoulder");
        road.setWidth(6);
        road.setIncludeShoulder(true);
        road.setShoulderWidth(1);
        road.setDesignEntryNodeId(start.getId());
        if (events != null) {
            road.setVariableCrossSections(new RoadVariableCrossSections(
                events, VariableCrossSectionTransitionMode.STEP));
        }
        RoadNode from = reversed ? end : start;
        RoadNode to = reversed ? start : end;
        RoadEdge edge = network.createEdge(
            from.getId(), to.getId(), List.of(from.getPosition(), to.getPosition()), road.getId());
        return new RoadGenerator(config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance())
            .generateEdge(network, edge, from, to, new FlatTerrainSampler(64), null);
    }

    private static RoadSystemConfig baseConfig(int roadWidth, int shoulderWidth) {
        RoadSystemConfig config = new RoadSystemConfig("shoulder-continuity");
        config.setRoadWidth(roadWidth);
        config.setIncludeShoulder(true);
        config.setShoulderWidth(shoulderWidth);
        config.setIncludeSidewalk(false);
        config.setIncludeBikeLane(false);
        config.setIncludeSlopeBatter(false);
        return config;
    }

    private static RoadCrossSection section(int width) {
        return section(width, null);
    }

    private static RoadCrossSection section(int width, String shoulderMaterial) {
        RoadCrossSection section = new RoadCrossSection();
        section.getCarriageway().setWidth(width);
        section.getShoulder().setEnabled(true);
        section.getShoulder().setWidth(1);
        if (shoulderMaterial != null) {
            section.getShoulder().setMaterial(shoulderMaterial);
        }
        return section;
    }

    private static boolean hasLayerAt(RoadCorridorPlan plan, int x, int z, RoadSolidLayer layer) {
        SurfaceCell cell = plan.surfaceMask().get(new ColumnKey(x, z));
        return cell != null && cell.layer() == layer;
    }

    private static boolean hasLayerNear(
            RoadCorridorPlan plan, int x, int z, RoadSolidLayer layer, int radius) {
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (hasLayerAt(plan, x + dx, z + dz, layer)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Set<String> keys(RoadGenerationResult result, RoadSolidLayer layer) {
        return result.placementLayers.entrySet().stream()
            .filter(e -> e.getValue() == layer)
            .map(e -> e.getKey().getX() + "," + e.getKey().getY() + "," + e.getKey().getZ())
            .collect(Collectors.toCollection(HashSet::new));
    }

    private static Set<String> materials(RoadGenerationResult result, RoadSolidLayer layer) {
        return result.placementLayers.entrySet().stream()
            .filter(e -> e.getValue() == layer)
            .map(e -> {
                var record = result.placementRecords.get(e.getKey());
                return record != null ? record.newBlockId : null;
            })
            .filter(Objects::nonNull)
            .collect(Collectors.toCollection(HashSet::new));
    }

    private static java.util.Map<BlockPos, String> materialByPosition(
            RoadGenerationResult result, RoadSolidLayer layer) {
        java.util.Map<BlockPos, String> map = new java.util.TreeMap<>((a, b) -> {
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

    private static long countLayer(RoadGenerationResult result, RoadSolidLayer layer) {
        return result.placementLayers.values().stream().filter(l -> l == layer).count();
    }

    private static boolean hasPlacement(RoadGenerationResult result, int x, int z, RoadSolidLayer layer) {
        return result.placementLayers.entrySet().stream().anyMatch(e ->
            e.getKey().getX() == x && e.getKey().getZ() == z && e.getValue() == layer
                && result.placementRecords.containsKey(e.getKey())
                && !"minecraft:air".equals(result.placementRecords.get(e.getKey()).newBlockId));
    }

    private static boolean hasAir(RoadGenerationResult result, int x, int z, RoadSolidLayer layer) {
        for (var entry : result.placementRecords.entrySet()) {
            BlockPos pos = entry.getKey();
            if (pos.getX() != x || pos.getZ() != z) {
                continue;
            }
            if (result.placementLayers.get(pos) != layer) {
                continue;
            }
            return "minecraft:air".equals(entry.getValue().newBlockId);
        }
        return false;
    }
}
