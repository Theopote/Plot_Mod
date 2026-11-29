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
import com.plot.plugin.road.model.RoadModelUtils;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.RoadCrossSection;
import com.plot.plugin.road.model.section.RoadVariableCrossSections;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.model.section.StationCrossSection;
import com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode;
import com.plot.plugin.road.pipeline.CrossSectionBuildContext;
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

    /** SC02 / SCD05: constant 6 vs all-stations-6 variable — straight and polyline. */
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

        List<Vec2d> bent = List.of(new Vec2d(0, 0), new Vec2d(20, 0), new Vec2d(28, 8), new Vec2d(40, 8));
        PolylineFixture uniformPoly = generatePolyline(false, bent, false);
        PolylineFixture variablePoly = generatePolylineWithStations(false, bent, List.of(
            StationCrossSection.at(0, section(6)),
            StationCrossSection.at(20, section(6)),
            StationCrossSection.at(40, section(6))));
        assertEquals(
            materialByPosition(uniformPoly.result(), RoadSolidLayer.ROAD),
            materialByPosition(variablePoly.result(), RoadSolidLayer.ROAD),
            "polyline ROAD: fixed vs constant-variable");
        assertEquals(
            materialByPosition(uniformPoly.result(), RoadSolidLayer.SHOULDER),
            materialByPosition(variablePoly.result(), RoadSolidLayer.SHOULDER),
            "polyline SHOULDER: fixed vs constant-variable");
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
     * SCC04.2: conflict closer to narrow centerline; preconditions prove narrow=SHOULDER,
     * wide=ROAD alone, then both → ROAD (carriageway priority).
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
        // Must sit longitudinally on BOTH edges (x>0,y>0). N–S left=−X ⇒ lateral −3 = 6-wide shoulder.
        // E–W left=+Y ⇒ lateral +4 inside 14-wide carriageway. Nearer to narrow (|x|=3 < |y|=4).
        Vec2d conflict = new Vec2d(3.0, 4.0);
        assertTrue(Math.abs(conflict.x) < Math.abs(conflict.y),
            "precondition: closer to narrow (N–S) centerline than wide (E–W)");
        var centerlines = RoadJunctionCenterlineResolver.forNetwork(network);
        assertEquals(RoadSolidLayer.SHOULDER,
            JunctionCrossSectionFill.resolveSurfaceLayer(
                conflict, junction.getId(), List.of(narrowEdge), network, config, 1.0, centerlines),
            "precondition: narrow alone classifies conflict as SHOULDER");
        assertEquals(RoadSolidLayer.ROAD,
            JunctionCrossSectionFill.resolveSurfaceLayer(
                conflict, junction.getId(), List.of(wideEdge), network, config, 1.0, centerlines),
            "precondition: wide alone classifies conflict as ROAD");
        assertEquals(RoadSolidLayer.ROAD,
            JunctionCrossSectionFill.resolveSurfaceLayer(
                conflict, junction.getId(), List.of(wideEdge, narrowEdge), network, config, 1.0, centerlines),
            "both roads: carriageway priority must win over nearer shoulder");
    }

    /**
     * SCC04.3: without owners, geometry picks noBatter (disabled); with explicit owners,
     * batter-enabled eastEdge wins — distinguishes old vs new algorithm.
     */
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
        withBatter.setDesignEntryNodeId(junction.getId());
        RoadCrossSection near = section(6);
        near.getSlopeBatter().setEnabled(true);
        near.getSlopeBatter().setFillRatio(1.5f);
        near.getSlopeBatter().setFillMaterial("minecraft:dirt");
        withBatter.setVariableCrossSections(new RoadVariableCrossSections(List.of(
            StationCrossSection.at(2, near)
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
        var centerlines = RoadJunctionCenterlineResolver.forNetwork(network);
        // Both tangents near north → geometry owners are northEdge (batter off).
        var filletNoOwners = new com.plot.plugin.road.JunctionGeometryResult.FilletCorner(
            new Vec2d(2, 8), new Vec2d(1, 10), new Vec2d(3, 12), 6.0, Math.PI / 2);
        ResolvedCrossSection geometric = JunctionCrossSectionFill.resolveFilletBatterCrossSection(
            filletNoOwners, List.of(eastEdge, northEdge), network, config, centerlines);
        assertTrue(geometric == null || !geometric.engagesRoadsideEarthwork(),
            "precondition: geometric owners near north must not enable batter");
        var filletOwned = filletNoOwners.withOwners(eastEdge.getId(), eastEdge.getId());
        ResolvedCrossSection owned = JunctionCrossSectionFill.resolveFilletBatterCrossSection(
            filletOwned, List.of(eastEdge, northEdge), network, config, centerlines);
        assertNotNull(owned);
        assertTrue(owned.engagesRoadsideEarthwork(),
            "explicit eastEdge owners must enable batter where geometry would not");
        assertEquals("minecraft:dirt", owned.fillSlopeMaterial);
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

    /**
     * SCD01: design direction fixed; only Edge storage direction flips (single reverse in helper).
     */
    @Test
    void reverseEvenWidthPolylineKeepsBothShoulders() {
        List<Vec2d> designPoints = List.of(
            new Vec2d(0, 0), new Vec2d(20, 0), new Vec2d(28, 8), new Vec2d(40, 8));
        PolylineFixture forward = generatePolyline(false, designPoints, false);
        PolylineFixture reverse = generatePolyline(true, designPoints, false);
        assertStorageDirectionIsolation(forward, reverse, designPoints);
        assertFalse(materialByPosition(forward.result(), RoadSolidLayer.SHOULDER).isEmpty());
        assertEquals(
            materialByPosition(forward.result(), RoadSolidLayer.SHOULDER),
            materialByPosition(reverse.result(), RoadSolidLayer.SHOULDER),
            "multi-vertex forward/reverse shoulders must match by BlockPos");
        assertEquals(
            materialByPosition(forward.result(), RoadSolidLayer.ROAD),
            materialByPosition(reverse.result(), RoadSolidLayer.ROAD),
            "multi-vertex forward/reverse roads must match by BlockPos");
        assertShoulderColumn(forward.result(), 10, -3, 64);
        assertShoulderColumn(forward.result(), 10, 4, 64);
        assertShoulderColumn(reverse.result(), 10, -3, 64);
        assertShoulderColumn(reverse.result(), 10, 4, 64);
    }

    /** SCD01: lamps must not flip shoulders for forward or reverse storage. */
    @Test
    void ordinaryLinearDirectionIndependentOfLamps() {
        List<Vec2d> designPoints = List.of(new Vec2d(0, 0), new Vec2d(20, 0), new Vec2d(30, 10));
        for (boolean reversed : new boolean[] {false, true}) {
            PolylineFixture plain = generatePolyline(reversed, designPoints, false);
            PolylineFixture withLamps = generatePolyline(reversed, designPoints, true);
            assertEquals(reversed,
                !plain.edge().getStartNodeId().equals(plain.road().getDesignEntryNodeId()),
                "storage isolation for reversed=" + reversed);
            assertFalse(materialByPosition(plain.result(), RoadSolidLayer.SHOULDER).isEmpty());
            assertEquals(
                materialByPosition(plain.result(), RoadSolidLayer.SHOULDER),
                materialByPosition(withLamps.result(), RoadSolidLayer.SHOULDER),
                "lamp binding must not change shoulder for reversed=" + reversed);
            assertEquals(
                materialByPosition(plain.result(), RoadSolidLayer.ROAD),
                materialByPosition(withLamps.result(), RoadSolidLayer.ROAD),
                "lamp binding must not change road for reversed=" + reversed);
        }
    }

    /**
     * SCC04.5: LOOP seam splits one approach edge — junction local width must differ on each side,
     * and full network construction must stamp plaza solids at the spur junction.
     */
    @Test
    void loopSeamApproachUsesDifferentSectionsAtJunction() {
        RoadSystemConfig config = baseConfig(6, 1);
        config.setDefaultCornerRadius(4.0f);
        RoadNetwork network = new RoadNetwork();
        RoadNode a = network.createNode(new Vec2d(0, 0));
        a.setManualElevation(64.0);
        a.setCornerRadius(4.0);
        RoadNode b = network.createNode(new Vec2d(60, 0));
        RoadNode c = network.createNode(new Vec2d(60, 40));
        RoadNode d = network.createNode(new Vec2d(0, 40));
        RoadNode spur = network.createNode(new Vec2d(0, -30));
        Road loop = network.createRoad("loop");
        loop.setWidth(6);
        loop.setIncludeShoulder(true);
        loop.setShoulderWidth(1);
        loop.setDesignEntryNodeId(a.getId());
        loop.setTopologyMode(com.plot.plugin.road.model.RoadTopologyMode.LOOP);
        RoadCrossSection wide = section(14, "minecraft:andesite");
        wide.getCarriageway().setMaterial("minecraft:smooth_stone");
        loop.setVariableCrossSections(new RoadVariableCrossSections(List.of(
            StationCrossSection.at(100, wide)
        ), VariableCrossSectionTransitionMode.STEP));
        RoadEdge ab = network.createEdge(
            a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), loop.getId());
        network.createEdge(b.getId(), c.getId(), List.of(b.getPosition(), c.getPosition()), loop.getId());
        network.createEdge(c.getId(), d.getId(), List.of(c.getPosition(), d.getPosition()), loop.getId());
        network.createEdge(d.getId(), a.getId(), List.of(d.getPosition(), a.getPosition()), loop.getId());
        loop.setLoopSeam(com.plot.plugin.road.model.RoadLoopSeam.onSegment(
            new Vec2d(30, 0), ab.getId(), 0.5));
        Road spurRoad = network.createRoad("spur");
        spurRoad.setWidth(6);
        spurRoad.setIncludeShoulder(true);
        spurRoad.setShoulderWidth(1);
        network.createEdge(a.getId(), spur.getId(), List.of(a.getPosition(), spur.getPosition()), spurRoad.getId());

        assertEquals(14, RoadModelUtils.resolveCrossSectionAlongApproach(
            network, ab, a.getId(), 20.0, config).carriagewayWidth,
            "west of LOOP seam (toward L) must keep wide section");
        assertEquals(6, RoadModelUtils.resolveCrossSectionAlongApproach(
            network, ab, a.getId(), 35.0, config).carriagewayWidth,
            "east of LOOP seam (0-side) must use base section");
        // Seam itself: STEP ZERO/LENGTH ownership — on/after seam uses base (0-side).
        assertEquals(6, RoadModelUtils.resolveCrossSectionAlongApproach(
            network, ab, a.getId(), 30.0, config).carriagewayWidth,
            "LOOP seam station itself must use 0-side base width");
        double wideHalf = RoadDimensionUtils.halfExtentFromCenter(16); // 14 + 2×shoulder
        double baseHalf = RoadDimensionUtils.halfExtentFromCenter(8);  // 6 + 2×shoulder
        assertEquals(wideHalf,
            com.plot.plugin.road.RoadJunctionGeometry.halfWidthAlongApproach(
                network, config, ab, a.getId(), baseHalf).applyAsDouble(20.0),
            1e-6, "geometry half-width west of seam must match wide hard surface");
        assertEquals(baseHalf,
            com.plot.plugin.road.RoadJunctionGeometry.halfWidthAlongApproach(
                network, config, ab, a.getId(), baseHalf).applyAsDouble(35.0),
            1e-6, "geometry half-width east of seam must match base hard surface");
        assertEquals(baseHalf,
            com.plot.plugin.road.RoadJunctionGeometry.halfWidthAlongApproach(
                network, config, ab, a.getId(), baseHalf).applyAsDouble(30.0),
            1e-6, "geometry half-width at seam must match 0-side base");

        var centerlines = RoadJunctionCenterlineResolver.forNetwork(network);
        assertEquals(14, JunctionCrossSectionFill.resolveCrossSectionAtPlanPoint(
            network, ab, new Vec2d(26, 0), config, centerlines).carriagewayWidth);
        assertEquals(6, JunctionCrossSectionFill.resolveCrossSectionAtPlanPoint(
            network, ab, new Vec2d(30, 0), config, centerlines).carriagewayWidth);
        assertEquals(6, JunctionCrossSectionFill.resolveCrossSectionAtPlanPoint(
            network, ab, new Vec2d(34, 0), config, centerlines).carriagewayWidth);

        RoadGenerator generator = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        var preview = new com.plot.plugin.road.RoadNetworkGenerator(generator)
            .generatePreview(network, new FlatTerrainSampler(64));
        assertNotNull(preview);
        var junctionBlocks = preview.networkResult().getJunctionResults().get(a.getId());
        assertNotNull(junctionBlocks);
        assertFalse(junctionBlocks.isEmpty(), "LOOP spur junction must stamp plaza / approach solids");
        long junctionRoad = junctionBlocks.getSolids().primitives().stream()
            .filter(p -> p.layer() == RoadSolidLayer.ROAD)
            .count();
        assertTrue(junctionRoad > 10, "LOOP junction must pave road cells, got " + junctionRoad);

        var abResult = preview.edgeResults().get(ab.getId());
        assertNotNull(abResult);
        int wideOuterRoad = RoadDimensionUtils.maxLateralOffset(14);
        int baseOuterRoad = RoadDimensionUtils.maxLateralOffset(6);
        assertTrue(hasPlacement(abResult, 26, wideOuterRoad, RoadSolidLayer.ROAD),
            "west of seam must pave wide outer ROAD column");
        assertFalse(hasPlacement(abResult, 34, wideOuterRoad, RoadSolidLayer.ROAD),
            "east of seam must not keep wide outer ROAD column");
        assertTrue(hasPlacement(abResult, 34, baseOuterRoad, RoadSolidLayer.ROAD)
                || hasPlacement(abResult, 34, 0, RoadSolidLayer.ROAD),
            "east of seam must still pave base carriageway");
    }

    /**
     * SCC04.6: graded road — both shoulder columns exist at design Y along the profile.
     */
    @Test
    void gradedShouldersLandAtDesignElevations() {
        RoadSystemConfig config = baseConfig(6, 1);
        config.setIncludeSidewalk(false);
        config.setMaxSlope(100);
        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(60, 0));
        Road road = network.createRoad("graded");
        road.setWidth(6);
        road.setIncludeShoulder(true);
        road.setShoulderWidth(1);
        road.setDesignEntryNodeId(start.getId());
        road.setVerticalMode(com.plot.plugin.road.vertical.RoadVerticalMode.MANUAL_PROFILE);
        road.setVerticalAlignment(new com.plot.plugin.road.vertical.RoadVerticalAlignment(List.of(
            com.plot.plugin.road.vertical.PointOfVerticalIntersection.of(0, 64),
            com.plot.plugin.road.vertical.PointOfVerticalIntersection.of(60, 70))));
        RoadEdge edge = network.createEdge(
            start.getId(), end.getId(), List.of(start.getPosition(), end.getPosition()), road.getId());
        road.setVerticalMode(com.plot.plugin.road.vertical.RoadVerticalMode.FIT_TERRAIN);
        road.setProfileSource(com.plot.plugin.road.vertical.ProfileSource.EDITED);
        com.plot.plugin.road.vertical.ResolvedProfileAuthority.markEditedProfileConfirmed(network, road);

        RoadGenerationResult result = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance())
            .generateEdge(network, edge, start, end, new FlatTerrainSampler(64), null);

        int left = RoadDimensionUtils.minLateralOffset(6) - 1;
        int right = RoadDimensionUtils.maxLateralOffset(6) + 1;
        assertShoulderMatchesRoadY(result, 10, left);
        assertShoulderMatchesRoadY(result, 10, right);
        assertShoulderMatchesRoadY(result, 50, left);
        assertShoulderMatchesRoadY(result, 50, right);
    }

    /**
     * SCD03/SCD04: densify and endpoint overhang — same ownership with sparse/dense sampling,
     * including a cell just past a long-segment endpoint within world tolerance.
     */
    @Test
    void densifyDoesNotChangeBandOwnership() {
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
        List<Vec2d> denseEast = new java.util.ArrayList<>();
        List<Vec2d> denseNorth = new java.util.ArrayList<>();
        for (int i = 0; i <= 40; i++) {
            denseEast.add(new Vec2d(i, 0));
            denseNorth.add(new Vec2d(0, i));
        }
        Vec2d conflict = new Vec2d(3.0, 4.0);
        // Past east endpoint by 0.5 world units — within 0.75 tolerance; must still classify.
        Vec2d pastEnd = new Vec2d(40.5, 2.0);
        java.util.function.Function<RoadEdge, List<Vec2d>> sparse = RoadEdge::getCenterlinePoints;
        java.util.function.Function<RoadEdge, List<Vec2d>> dense = e -> {
            if (e.getId().equals(wideEdge.getId())) {
                return denseEast;
            }
            if (e.getId().equals(narrowEdge.getId())) {
                return denseNorth;
            }
            return e.getCenterlinePoints();
        };
        RoadSolidLayer sparseLayer = JunctionCrossSectionFill.resolveSurfaceLayer(
            conflict, junction.getId(), List.of(wideEdge, narrowEdge), network, config, 1.0, sparse);
        RoadSolidLayer denseLayer = JunctionCrossSectionFill.resolveSurfaceLayer(
            conflict, junction.getId(), List.of(wideEdge, narrowEdge), network, config, 1.0, dense);
        assertEquals(sparseLayer, denseLayer, "sparse vs dense centerlines must agree on ownership");
        assertEquals(RoadSolidLayer.ROAD, denseLayer,
            "densified conflict must still be ROAD under carriageway priority");
        assertEquals(
            JunctionCrossSectionFill.resolveSurfaceLayer(
                pastEnd, junction.getId(), List.of(wideEdge), network, config, 1.0, sparse),
            JunctionCrossSectionFill.resolveSurfaceLayer(
                pastEnd, junction.getId(), List.of(wideEdge), network, config, 1.0, dense),
            "endpoint overhang ownership must be densify-invariant");
        // Non-1:1 canvas: tolerance is 0.75 world blocks → 1.5 canvas when unitsPerBlock=2.
        // Overhang 1.0 canvas past end is rejected at scale 1 but accepted at scale 2.
        Vec2d onePast = new Vec2d(41.0, 2.0);
        RoadSolidLayer scale1 = JunctionCrossSectionFill.resolveSurfaceLayer(
            onePast, junction.getId(), List.of(wideEdge), network, config, 1.0, sparse);
        RoadSolidLayer scale2 = JunctionCrossSectionFill.resolveSurfaceLayer(
            onePast, junction.getId(), List.of(wideEdge), network, config, 2.0, sparse);
        // At scale 2 the same canvas overhang is within world tolerance; band stays ROAD.
        assertEquals(RoadSolidLayer.ROAD, scale2,
            "unitsPerBlock=2 must treat 1.0 canvas overhang as on-approach");
        // scale1 may still fall back to ROAD when ownership is empty — assert densify parity instead.
        assertEquals(scale1,
            JunctionCrossSectionFill.resolveSurfaceLayer(
                onePast, junction.getId(), List.of(wideEdge), network, config, 1.0, dense),
            "1.0 overhang at scale 1 must be densify-invariant");
    }

    /** SCD04: acute polyline fold — forward vs reverse storage agree at the vertex column. */
    @Test
    void acuteVertexProjectionAgreesForwardAndReverse() {
        List<Vec2d> design = List.of(new Vec2d(0, 0), new Vec2d(20, 0), new Vec2d(20, 20));
        PolylineFixture forward = generatePolyline(false, design, false);
        PolylineFixture reverse = generatePolyline(true, design, false);
        assertStorageDirectionIsolation(forward, reverse, design);
        assertEquals(
            materialByPosition(forward.result(), RoadSolidLayer.SHOULDER),
            materialByPosition(reverse.result(), RoadSolidLayer.SHOULDER),
            "acute fold shoulders must match under storage reverse");
        assertEquals(
            materialByPosition(forward.result(), RoadSolidLayer.ROAD),
            materialByPosition(reverse.result(), RoadSolidLayer.ROAD),
            "acute fold roads must match under storage reverse");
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

    /**
     * {@code points} is always the design-direction coordinate sequence.
     * Only this helper may reverse storage (nodes + centerline once).
     */
    private static PolylineFixture generatePolyline(
            boolean reversedStorage, List<Vec2d> points, boolean enableLamps) {
        return generatePolylineWithStations(reversedStorage, points, null, enableLamps);
    }

    private static PolylineFixture generatePolylineWithStations(
            boolean reversedStorage, List<Vec2d> points, List<StationCrossSection> events) {
        return generatePolylineWithStations(reversedStorage, points, events, false);
    }

    private static PolylineFixture generatePolylineWithStations(
            boolean reversedStorage,
            List<Vec2d> points,
            List<StationCrossSection> events,
            boolean enableLamps) {
        RoadSystemConfig config = baseConfig(6, 1);
        config.setIncludeSidewalk(false);
        config.setPathSampleDistance(5.0);
        RoadNetwork network = new RoadNetwork();
        Vec2d first = points.getFirst();
        Vec2d last = points.getLast();
        RoadNode start = network.createNode(first);
        RoadNode end = network.createNode(last);
        Road road = network.createRoad("poly-shoulder");
        road.setWidth(6);
        road.setIncludeShoulder(true);
        road.setShoulderWidth(1);
        // Design entry always first point of the design-direction sequence.
        road.setDesignEntryNodeId(start.getId());
        if (events != null) {
            road.setVariableCrossSections(new RoadVariableCrossSections(
                events, VariableCrossSectionTransitionMode.STEP));
        }
        if (enableLamps) {
            var style = com.plot.plugin.road.lamp.RoadLampPresets.ALL.getFirst().style();
            road.getCrossSection().getStreetFurniture().setRoadLampPlacement(
                new com.plot.plugin.road.lamp.RoadLampPlacement(
                    style, com.plot.plugin.road.lamp.RoadLampPlacement.Sides.BOTH,
                    16, 0, 2, true, false));
        }
        RoadNode from = reversedStorage ? end : start;
        RoadNode to = reversedStorage ? start : end;
        List<Vec2d> centerline = new java.util.ArrayList<>(points);
        if (reversedStorage) {
            java.util.Collections.reverse(centerline);
        }
        RoadEdge edge = network.createEdge(from.getId(), to.getId(), centerline, road.getId());
        RoadGenerationResult result = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance())
            .generateEdge(network, edge, from, to, new FlatTerrainSampler(64), null);
        return new PolylineFixture(network, edge, road, result, config, reversedStorage);
    }

    private record PolylineFixture(
            RoadNetwork network,
            RoadEdge edge,
            Road road,
            RoadGenerationResult result,
            RoadSystemConfig config,
            boolean reversedStorage) {
    }

    private static void assertStorageDirectionIsolation(
            PolylineFixture forward, PolylineFixture reverse, List<Vec2d> designPoints) {
        assertEquals(designPoints.getFirst(),
            forward.network().getNode(forward.road().getDesignEntryNodeId()).getPosition(),
            "forward design entry must be design origin");
        assertEquals(designPoints.getFirst(),
            reverse.network().getNode(reverse.road().getDesignEntryNodeId()).getPosition(),
            "reverse design entry must stay at design origin");
        assertEquals(forward.road().getDesignEntryNodeId(), forward.edge().getStartNodeId(),
            "forward storage starts at design entry");
        assertEquals(reverse.road().getDesignEntryNodeId(), reverse.edge().getEndNodeId(),
            "reverse storage ends at design entry");
        assertTrue(forward.edge().getStartNodeId().equals(forward.road().getDesignEntryNodeId()));
        assertFalse(reverse.edge().getStartNodeId().equals(reverse.road().getDesignEntryNodeId()),
            "reverse storage must start opposite design entry");
        var forwardCtx = CrossSectionBuildContext.forEdge(
            forward.network(), forward.edge(), forward.config());
        var reverseCtx = CrossSectionBuildContext.forEdge(
            reverse.network(), reverse.edge(), reverse.config());
        assertTrue(forwardCtx.samplingOriented().forward(), "forward chain binding");
        assertFalse(reverseCtx.samplingOriented().forward(), "reverse chain binding");
        List<Vec2d> forwardCl = forward.edge().getCenterlinePoints();
        List<Vec2d> reverseCl = reverse.edge().getCenterlinePoints();
        assertEquals(designPoints.size(), forwardCl.size());
        assertEquals(designPoints.size(), reverseCl.size());
        for (int i = 0; i < designPoints.size(); i++) {
            assertEquals(designPoints.get(i).x, forwardCl.get(i).x, 1e-9);
            assertEquals(designPoints.get(i).y, forwardCl.get(i).y, 1e-9);
            assertEquals(designPoints.get(designPoints.size() - 1 - i).x, reverseCl.get(i).x, 1e-9);
            assertEquals(designPoints.get(designPoints.size() - 1 - i).y, reverseCl.get(i).y, 1e-9);
        }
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

    private static void assertShoulderColumn(
            RoadGenerationResult result, int x, int z, int expectedY) {
        BlockPos found = null;
        String material = null;
        for (var entry : result.placementLayers.entrySet()) {
            if (entry.getValue() != RoadSolidLayer.SHOULDER) {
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
            found = pos;
            material = record.newBlockId;
            break;
        }
        assertNotNull(found, "shoulder missing at (" + x + ",*," + z + ")");
        assertNotNull(material);
        assertEquals(expectedY, found.getY(),
            "shoulder Y at (" + x + "," + z + ") material=" + material);
    }

    private static void assertShoulderMatchesRoadY(RoadGenerationResult result, int x, int z) {
        Integer roadY = null;
        Integer shoulderY = null;
        String shoulderMaterial = null;
        for (var entry : result.placementLayers.entrySet()) {
            BlockPos pos = entry.getKey();
            if (pos.getX() != x) {
                continue;
            }
            var record = result.placementRecords.get(pos);
            if (record == null || "minecraft:air".equals(record.newBlockId)) {
                continue;
            }
            if (entry.getValue() == RoadSolidLayer.ROAD && Math.abs(pos.getZ()) <= 2) {
                if (roadY == null || pos.getY() > roadY) {
                    roadY = pos.getY();
                }
            }
            if (entry.getValue() == RoadSolidLayer.SHOULDER && pos.getZ() == z) {
                shoulderY = pos.getY();
                shoulderMaterial = record.newBlockId;
            }
        }
        assertNotNull(roadY, "road surface missing near x=" + x);
        assertNotNull(shoulderY, "shoulder missing at (" + x + ",*," + z + ")");
        assertNotNull(shoulderMaterial);
        assertEquals(roadY, shoulderY,
            "shoulder Y must match carriageway design Y at x=" + x + " z=" + z);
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
