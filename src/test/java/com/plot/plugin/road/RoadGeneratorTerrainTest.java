package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.pipeline.construction.RoadConstructionHeuristics;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import net.minecraft.util.math.Vec3i;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoadGeneratorTerrainTest {

    @Test
    void targetHeightAtNodeUsesFlatTerrainElevation() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        RoadGenerator generator = new RoadGenerator(config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        TerrainSampler terrain = new FlatTerrainSampler(72);

        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(20, 0));
        var edge = network.createEdge(start.getId(), end.getId(), List.of(new Vec2d(0, 0), new Vec2d(20, 0)));

        assertEquals(72, generator.getTargetHeightAtNode(edge, start, network, terrain));
        assertEquals(72, generator.getTargetHeightAtNode(edge, end, network, terrain));
    }

    @Test
    void manualElevationOverridesTerrainSampling() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        RoadGenerator generator = new RoadGenerator(config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        TerrainSampler terrain = new FlatTerrainSampler(64);

        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(new Vec2d(0, 0));
        start.setManualElevation(88.0);
        RoadNode end = network.createNode(new Vec2d(15, 0));
        var edge = network.createEdge(start.getId(), end.getId(), List.of(new Vec2d(0, 0), new Vec2d(15, 0)));

        assertEquals(88, generator.getTargetHeightAtNode(edge, start, network, terrain));
    }

    @Test
    void junctionTargetHeightAveragesConnectedEdgesOnFlatTerrain() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        RoadGenerator generator = new RoadGenerator(config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        TerrainSampler terrain = new FlatTerrainSampler(70);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        RoadNode north = network.createNode(new Vec2d(0, 12));
        RoadNode east = network.createNode(new Vec2d(12, 0));
        RoadNode west = network.createNode(new Vec2d(-12, 0));

        network.createEdge(junction.getId(), north.getId(), List.of(new Vec2d(0, 0), new Vec2d(0, 12)));
        network.createEdge(junction.getId(), east.getId(), List.of(new Vec2d(0, 0), new Vec2d(12, 0)));
        network.createEdge(junction.getId(), west.getId(), List.of(new Vec2d(0, 0), new Vec2d(-12, 0)));

        assertEquals(70, generator.computeJunctionTargetHeight(junction, network, terrain));
    }

    @Test
    void networkNodeElevationsForceConnectedEdgesToMeetAtJunction() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        config.setMaxSlope(100.0f); // 允许端点完全对齐到决议标高
        RoadGenerator generator = new RoadGenerator(config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        // 南北向高、东西向低，自然高程在路口会不一致
        TerrainSampler terrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d planPoint) {
                return Math.abs(planPoint.y) >= Math.abs(planPoint.x) ? 80 : 70;
            }

            @Override
            public boolean isSolidBlock(int worldX, int y, int worldZ) {
                return true;
            }
        };

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        RoadNode north = network.createNode(new Vec2d(0, 20));
        RoadNode east = network.createNode(new Vec2d(20, 0));
        RoadNode west = network.createNode(new Vec2d(-20, 0));

        var northEdge = network.createEdge(
            junction.getId(), north.getId(), List.of(new Vec2d(0, 0), new Vec2d(0, 20)));
        var eastEdge = network.createEdge(
            junction.getId(), east.getId(), List.of(new Vec2d(0, 0), new Vec2d(20, 0)));
        network.createEdge(
            junction.getId(), west.getId(), List.of(new Vec2d(0, 0), new Vec2d(-20, 0)));

        int naturalNorth = generator.getTargetHeightAtNode(northEdge, junction, network, terrain);
        int naturalEast = generator.getTargetHeightAtNode(eastEdge, junction, network, terrain);
        assertTrue(Math.abs(naturalNorth - naturalEast) > 2, "precondition: natural heights should disagree");

        var nodeElevations = generator.resolveNetworkNodeElevations(network, terrain);
        int unified = nodeElevations.get(junction.getId());
        assertEquals(generator.computeJunctionTargetHeight(junction, network, terrain), unified);

        var northResult = generator.generateEdge(
            network, northEdge, junction, north, terrain, nodeElevations);
        var eastResult = generator.generateEdge(
            network, eastEdge, junction, east, terrain, nodeElevations);

        assertEquals(unified, (int) northResult.profileBuildHeights.getFirst());
        assertEquals(unified, (int) eastResult.profileBuildHeights.getFirst());
    }

    @Test
    void overpassRoadBlocksStayAtElevatedSnapNotUnderpassNodeY() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        config.setMaxSlope(100.0f);
        config.setDefaultCrossingClearance(3.0);
        config.setIncludeSidewalk(false);
        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        TerrainSampler terrain = new FlatTerrainSampler(70);

        SimpleCrossFixture fixture = SimpleCrossFixture.create();
        fixture.network().setNodeGradeSeparation(fixture.junction().getId(), true, fixture.roadB().getId(), 3.0);

        var nodeElevations = generator.resolveNetworkNodeElevations(fixture.network(), terrain);
        int underpassY = nodeElevations.get(fixture.junction().getId());
        var elevatedEdge = fixture.edgeForRoad(fixture.roadB());
        RoadNode farNode = fixture.network().getNode(elevatedEdge.getEndNodeId());
        if (farNode.getId().equals(fixture.junction().getId())) {
            farNode = fixture.network().getNode(elevatedEdge.getStartNodeId());
        }

        RoadGenerationResult elevated = generator.generateEdge(
            fixture.network(), elevatedEdge, fixture.junction(), farNode, terrain, nodeElevations);

        int elevatedY = (int) elevated.profileBuildHeights.getFirst();
        assertTrue(elevatedY > underpassY, "solver should lift the overpass above the underpass layer");
        assertFalse(elevated.roadBlocks.isEmpty());

        int nearJunctionY = elevated.roadBlocks.stream()
            .filter(pos -> Math.abs(pos.getX()) <= 1 && Math.abs(pos.getZ()) <= 1)
            .mapToInt(net.minecraft.util.math.BlockPos::getY)
            .max()
            .orElseThrow();
        assertEquals(elevatedY, nearJunctionY);
        assertTrue(nearJunctionY > underpassY);
    }

    @Test
    void generateFromPathPointsPlacesRoadAtFlatTerrainElevation() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        config.setIncludeSidewalk(false);
        RoadGenerator generator = new RoadGenerator(config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());

        RoadGenerationResult result = generator.generateFromPathPoints(
            List.of(new Vec2d(0, 0), new Vec2d(8, 0)),
            new FlatTerrainSampler(64));

        assertFalse(result.roadBlocks.isEmpty());
        assertTrue(result.roadBlocks.stream().allMatch(pos -> pos.getY() == 64));
        assertTrue(result.pathLength > 0);
    }

    @Test
    void bridgeSegmentsRemainSuspendedInsteadOfBeingFilledAsRoadbed() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        config.setRoadWidth(5);
        config.setIncludeSidewalk(false);
        config.setIncludeShoulder(true);
        config.setTerrainStyle(com.plot.plugin.road.terrain.RoadTerrainStyle.SMOOTH);
        RoadGenerator generator = new RoadGenerator(config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        TerrainSampler valley = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d planPoint) {
                return planPoint.x >= 5 && planPoint.x <= 15 ? 48 : 64;
            }

            @Override
            public boolean isSolidBlock(int worldX, int y, int worldZ) {
                return y <= (worldX >= 5 && worldX <= 15 ? 48 : 64);
            }
        };

        RoadGenerationResult result = generator.generateFromPathPoints(
            List.of(new Vec2d(0, 0), new Vec2d(20, 0)), valley, 64);

        assertTrue(result.bridgeLength > 0, "valley should be classified as a bridge run");
        assertTrue(result.bridgeCount > 0);
        assertEquals(0, result.fillVolume,
            "bridge runs must not be filled to deck elevation by ordinary roadbed grading");
        assertTrue(result.roadBlocks.stream().allMatch(pos -> pos.getY() == 64),
            "a level design profile must produce one continuous deck elevation");
        long supportStations = result.bridgeBlocks.stream()
            .filter(pos -> pos.getY() < 63)
            .map(Vec3i::getX)
            .collect(Collectors.toSet())
            .size();
        assertTrue(supportStations <= 4,
            "pillar spacing must continue across sampled segments instead of restarting every metre");
    }

    @Test
    void costSelectedBridgeStillGetsDeckAndPillarsBelowHeightThreshold() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        config.setRoadWidth(3);
        config.setIncludeSidewalk(false);
        config.setIncludeShoulder(false);
        config.setTerrainStyle(com.plot.plugin.road.terrain.RoadTerrainStyle.SMOOTH);
        RoadGenerator generator = new RoadGenerator(
            config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());

        RoadGenerationResult result = generator.generateFromPathPoints(
            List.of(new Vec2d(0, 0), new Vec2d(12, 0)),
            new FlatTerrainSampler(61),
            64);

        assertTrue(result.constructionTypes.contains(RoadConstructionType.BRIDGE));
        assertEquals(1, result.bridgeCount);
        assertTrue(result.bridgeBlocks.stream().anyMatch(pos -> pos.getY() == 63),
            "bridge deck plate or pillar must support a cost-selected bridge");
        assertTrue(result.bridgeBlocks.stream().anyMatch(pos -> pos.getY() == 62),
            "pillars must not be rejected by the height threshold after BRIDGE is finalized");
    }

    @Test
    void bridgePillarsReachBedBelowWaterAndCanBeDisabled() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        config.setRoadWidth(3);
        config.setIncludeSidewalk(false);
        config.setIncludeShoulder(false);
        config.setTerrainStyle(com.plot.plugin.road.terrain.RoadTerrainStyle.BALANCED);
        TerrainSampler water = new TerrainSampler() {
            @Override public int sampleSurfaceY(Vec2d point) { return 50; }
            @Override public int sampleColumnTopY(Vec2d point) { return 63; }
            @Override public boolean isSolidBlock(int x, int y, int z) { return y <= 50; }
        };
        RoadGenerator generator = new RoadGenerator(
            config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());

        RoadGenerationResult supported = generator.generateFromPathPoints(
            List.of(new Vec2d(0, 0), new Vec2d(12, 0)), water, 64);
        assertTrue(supported.bridgeBlocks.stream().anyMatch(pos -> pos.getY() == 51),
            "pillars must continue through water and stop on the bed");
        assertTrue(supported.bridgeBlocks.stream().noneMatch(pos -> pos.getY() <= 50),
            "the bed itself must remain the pillar foundation");

        config.setGenerateBridgePillars(false);
        RoadGenerationResult unsupported = generator.generateFromPathPoints(
            List.of(new Vec2d(0, 0), new Vec2d(12, 0)), water, 64);
        assertTrue(unsupported.bridgeBlocks.stream().noneMatch(pos -> pos.getY() < 63),
            "disabling pillars must leave only the deck structure above the opening");
    }

    @Test
    void targetHeightDoesNotFollowSteepTerrainFully() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        config.setMaxSlope(10.0f);
        RoadGenerator generator = new RoadGenerator(config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        TerrainSampler risingTerrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d planPoint) {
                return 64 + (int) Math.round(planPoint.x);
            }

            @Override
            public boolean isSolidBlock(int worldX, int y, int worldZ) {
                return true;
            }
        };

        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(100, 0));
        var edge = network.createEdge(start.getId(), end.getId(), List.of(new Vec2d(0, 0), new Vec2d(100, 0)));

        int endHeight = generator.getTargetHeightAtNode(edge, end, network, risingTerrain);
        int naturalGround = risingTerrain.sampleSurfaceY(end.getPosition());
        assertTrue(endHeight < naturalGround);
        assertTrue(endHeight >= risingTerrain.sampleSurfaceY(start.getPosition()));
    }

    @Test
    void junctionGeneratorUsesTerrainSamplerWithoutWorld() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        RoadGenerator generator = new RoadGenerator(config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadJunctionGenerator junctionGenerator = new RoadJunctionGenerator(generator);
        TerrainSampler terrain = new FlatTerrainSampler(65);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        RoadNode north = network.createNode(new Vec2d(0, 10));
        RoadNode east = network.createNode(new Vec2d(10, 0));
        RoadNode west = network.createNode(new Vec2d(-10, 0));

        network.createEdge(junction.getId(), north.getId(), List.of(new Vec2d(0, 0), new Vec2d(0, 10)));
        network.createEdge(junction.getId(), east.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)));
        network.createEdge(junction.getId(), west.getId(), List.of(new Vec2d(0, 0), new Vec2d(-10, 0)));

        JunctionBlocks blocks = junctionGenerator.generateJunction(junction, network, terrain);

        assertFalse(blocks.isEmpty());
        assertTrue(blocks.getSolids().primitives().stream().allMatch(p -> p.elevation() == 65));
    }

    @Test
    void junctionFillCoversWorldCellsWhenProjectionIsScaled() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        var identity = com.plot.test.world.IdentityCoordinateService.INSTANCE;
        var far = com.plot.test.scale.ScaleInvarianceProjections.FAR;
        RoadGenerator identityGenerator = new RoadGenerator(
            config, identity, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadGenerator farGenerator = new RoadGenerator(
            config, far, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        TerrainSampler terrain = new FlatTerrainSampler(65);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        RoadNode north = network.createNode(new Vec2d(0, 10));
        RoadNode east = network.createNode(new Vec2d(10, 0));
        RoadNode west = network.createNode(new Vec2d(-10, 0));
        network.createEdge(junction.getId(), north.getId(), List.of(new Vec2d(0, 0), new Vec2d(0, 10)));
        network.createEdge(junction.getId(), east.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)));
        network.createEdge(junction.getId(), west.getId(), List.of(new Vec2d(0, 0), new Vec2d(-10, 0)));

        var identityBlocks = new RoadJunctionGenerator(identityGenerator).generateJunction(junction, network, terrain);
        var farBlocks = new RoadJunctionGenerator(farGenerator).generateJunction(junction, network, terrain);
        // Pavement fill only — marking overlays vary with surface-index evidence and must not
        // decide whether scaled projection expands the plaza stamp.
        var identityPavement = identityBlocks.getSolids().primitives().stream()
            .filter(p -> p.layer() != com.plot.plugin.road.solid.RoadSolidLayer.MARKING)
            .toList();
        var farPavement = farBlocks.getSolids().primitives().stream()
            .filter(p -> p.layer() != com.plot.plugin.road.solid.RoadSolidLayer.MARKING)
            .toList();
        var identityPos = com.plot.plugin.road.solid.RoadVoxelRasterizer.rasterize(identityPavement, identity);
        var farPos = com.plot.plugin.road.solid.RoadVoxelRasterizer.rasterize(farPavement, far);

        assertFalse(identityPos.isEmpty());
        // World-cell plaza stamping keeps coverage from shrinking under FAR; for this compact
        // T the pave set may match 1:1, while larger canvases still expand (see scale suite).
        assertTrue(farPos.size() >= identityPos.size(),
            "scaled projection must not lose junction fill coverage vs identity");
    }

    @Test
    void gradeSeparationElevatesCrossingRoadByClearance() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        config.setDefaultCrossingClearance(3.0);
        RoadGenerator generator = new RoadGenerator(config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        TerrainSampler terrain = new FlatTerrainSampler(70);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        RoadNode north = network.createNode(new Vec2d(0, 12));
        RoadNode south = network.createNode(new Vec2d(0, -12));
        RoadNode east = network.createNode(new Vec2d(12, 0));
        RoadNode west = network.createNode(new Vec2d(-12, 0));

        Road roadA = network.createRoad("road-a");
        roadA.setName("Main");
        Road roadB = network.createRoad("road-b");
        roadB.setName("Cross");

        var northEdge = network.createEdge(
            junction.getId(), north.getId(), List.of(new Vec2d(0, 0), new Vec2d(0, 12)), roadA.getId());
        network.createEdge(
            junction.getId(), south.getId(), List.of(new Vec2d(0, 0), new Vec2d(0, -12)), roadA.getId());
        var eastEdge = network.createEdge(
            junction.getId(), east.getId(), List.of(new Vec2d(0, 0), new Vec2d(12, 0)), roadB.getId());
        network.createEdge(
            junction.getId(), west.getId(), List.of(new Vec2d(0, 0), new Vec2d(-12, 0)), roadB.getId());

        assertTrue(network.setNodeGradeSeparation(junction.getId(), true, roadB.getId(), 3.0));

        int underpassHeight = generator.getTargetHeightAtNode(northEdge, junction, network, terrain);
        int elevatedHeight = generator.getTargetHeightAtNode(eastEdge, junction, network, terrain);

        assertEquals(70, underpassHeight);
        // Explicit 3.0 is raised to underpass tunnel clearHeight + support depth + pavement (default 5+1+1).
        assertEquals(77, elevatedHeight);
    }

    @Test
    void gradeSeparationKeepsHeightsConsistentOnBothSubEdges() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        config.setDefaultCrossingClearance(4.0);
        RoadGenerator generator = new RoadGenerator(config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        TerrainSampler terrain = new FlatTerrainSampler(68);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        RoadNode north = network.createNode(new Vec2d(0, 10));
        RoadNode south = network.createNode(new Vec2d(0, -10));
        RoadNode east = network.createNode(new Vec2d(10, 0));
        RoadNode west = network.createNode(new Vec2d(-10, 0));

        Road roadA = network.createRoad("road-a");
        Road roadB = network.createRoad("road-b");

        network.createEdge(
            junction.getId(), north.getId(), List.of(new Vec2d(0, 0), new Vec2d(0, 10)), roadA.getId());
        var southEdge = network.createEdge(
            junction.getId(), south.getId(), List.of(new Vec2d(0, 0), new Vec2d(0, -10)), roadA.getId());
        var eastEdge = network.createEdge(
            junction.getId(), east.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)), roadB.getId());
        var westEdge = network.createEdge(
            junction.getId(), west.getId(), List.of(new Vec2d(0, 0), new Vec2d(-10, 0)), roadB.getId());

        network.setNodeGradeSeparation(junction.getId(), true, roadB.getId(), 4.0);

        int eastAtJunction = generator.getTargetHeightAtNode(eastEdge, junction, network, terrain);
        int westAtJunction = generator.getTargetHeightAtNode(westEdge, junction, network, terrain);
        int southAtJunction = generator.getTargetHeightAtNode(southEdge, junction, network, terrain);

        assertEquals(eastAtJunction, westAtJunction);
        assertEquals(68, southAtJunction);
        // Explicit 4.0 is raised to underpass tunnel clearHeight + support depth + pavement (default 5+1+1).
        assertEquals(75, eastAtJunction);
    }

    @Test
    void manualElevationIsLowerDeckBaseWithGradeSeparation() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        config.setDefaultCrossingClearance(3.0);
        RoadGenerator generator = new RoadGenerator(config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        TerrainSampler terrain = new FlatTerrainSampler(70);

        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        junction.setManualElevation(80.0);
        RoadNode north = network.createNode(new Vec2d(0, 12));
        RoadNode south = network.createNode(new Vec2d(0, -12));
        RoadNode east = network.createNode(new Vec2d(12, 0));
        RoadNode west = network.createNode(new Vec2d(-12, 0));
        Road roadA = network.createRoad("road-a");
        Road roadB = network.createRoad("road-b");

        var eastEdge = network.createEdge(
            junction.getId(), east.getId(), List.of(new Vec2d(0, 0), new Vec2d(12, 0)), roadB.getId());
        network.createEdge(
            junction.getId(), west.getId(), List.of(new Vec2d(0, 0), new Vec2d(-12, 0)), roadB.getId());
        var northEdge = network.createEdge(
            junction.getId(), north.getId(), List.of(new Vec2d(0, 0), new Vec2d(0, 12)), roadA.getId());
        network.createEdge(
            junction.getId(), south.getId(), List.of(new Vec2d(0, 0), new Vec2d(0, -12)), roadA.getId());
        network.setNodeGradeSeparation(junction.getId(), true, roadB.getId(), 3.0);

        // 下穿 = 手动标高；上跨 = 手动标高 + max(显式净空, 下穿隧道净高 + 承重层)
        assertEquals(80, generator.getTargetHeightAtNode(northEdge, junction, network, terrain));
        assertEquals(87, generator.getTargetHeightAtNode(eastEdge, junction, network, terrain));
    }

    @Test
    void resolveElevatedRoadIdAutoSelectsHigherNaturalRoad() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        RoadGenerator generator = new RoadGenerator(config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        TerrainSampler terrain = directionalTerrain(64, 80);

        SimpleCrossFixture fixture = SimpleCrossFixture.create();
        fixture.network().setNodeGradeSeparation(fixture.junction().getId(), true, null, 3.0);

        assertEquals(fixture.roadA().getId(), generator.resolveElevatedRoadId(
            fixture.junction(), fixture.network(), terrain));
    }

    @Test
    void resolveElevatedRoadIdAutoFollowsTerrainSwap() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        RoadGenerator generator = new RoadGenerator(config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        TerrainSampler terrain = directionalTerrain(80, 64);

        SimpleCrossFixture fixture = SimpleCrossFixture.create();
        fixture.network().setNodeGradeSeparation(fixture.junction().getId(), true, null, 3.0);

        assertEquals(fixture.roadB().getId(), generator.resolveElevatedRoadId(
            fixture.junction(), fixture.network(), terrain));
    }

    @Test
    void gradeSeparationRejectedForNonSimpleCrossing() {
        RoadNetwork network = new RoadNetwork();
        RoadNode junction = network.createNode(new Vec2d(0, 0));
        RoadNode north = network.createNode(new Vec2d(0, 10));
        RoadNode east = network.createNode(new Vec2d(10, 0));
        RoadNode west = network.createNode(new Vec2d(-10, 0));
        Road roadA = network.createRoad("road-a");
        Road roadB = network.createRoad("road-b");
        network.createEdge(junction.getId(), north.getId(), List.of(new Vec2d(0, 0), new Vec2d(0, 10)), roadA.getId());
        network.createEdge(junction.getId(), east.getId(), List.of(new Vec2d(0, 0), new Vec2d(10, 0)), roadB.getId());
        network.createEdge(junction.getId(), west.getId(), List.of(new Vec2d(0, 0), new Vec2d(-10, 0)), roadB.getId());

        assertFalse(network.setNodeGradeSeparation(junction.getId(), true, roadA.getId(), 3.0));
        assertFalse(junction.isGradeSeparated());
    }

    @Test
    void staleElevatedRoadIdIgnoredWhenGradeSeparationDisabled() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        RoadGenerator generator = new RoadGenerator(config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        TerrainSampler terrain = new FlatTerrainSampler(70);

        SimpleCrossFixture fixture = SimpleCrossFixture.create();
        fixture.junction().setGradeSeparated(false);
        fixture.junction().setElevatedRoadId(fixture.roadB().getId());

        int underpassHeight = generator.getTargetHeightAtNode(
            fixture.edgeForRoad(fixture.roadA()), fixture.junction(), fixture.network(), terrain);
        int crossingHeight = generator.getTargetHeightAtNode(
            fixture.edgeForRoad(fixture.roadB()), fixture.junction(), fixture.network(), terrain);

        assertEquals(70, underpassHeight);
        assertEquals(70, crossingHeight);
    }

    private static TerrainSampler directionalTerrain(int horizontalHeight, int verticalHeight) {
        return new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d planPoint) {
                return horizontalHeight;
            }

            @Override
            public int sampleCrossSectionGroundY(Vec2d center, Vec2d tangent, double halfWidth) {
                if (tangent != null && Math.abs(tangent.x) >= Math.abs(tangent.y)) {
                    return horizontalHeight;
                }
                return verticalHeight;
            }

            @Override
            public java.util.OptionalInt sampleLoadedCrossSectionGroundY(
                    Vec2d center, Vec2d tangent, double halfWidth) {
                return java.util.OptionalInt.of(sampleCrossSectionGroundY(center, tangent, halfWidth));
            }

            @Override
            public boolean isSolidBlock(int worldX, int y, int worldZ) {
                return true;
            }
        };
    }

    private record SimpleCrossFixture(
            RoadNetwork network,
            RoadNode junction,
            Road roadA,
            Road roadB) {
        static SimpleCrossFixture create() {
            RoadNetwork network = new RoadNetwork();
            RoadNode junction = network.createNode(new Vec2d(0, 0));
            RoadNode north = network.createNode(new Vec2d(0, 12));
            RoadNode south = network.createNode(new Vec2d(0, -12));
            RoadNode east = network.createNode(new Vec2d(12, 0));
            RoadNode west = network.createNode(new Vec2d(-12, 0));
            Road roadA = network.createRoad("road-a");
            Road roadB = network.createRoad("road-b");
            network.createEdge(
                junction.getId(), north.getId(), List.of(new Vec2d(0, 0), new Vec2d(0, 12)), roadA.getId());
            network.createEdge(
                junction.getId(), south.getId(), List.of(new Vec2d(0, 0), new Vec2d(0, -12)), roadA.getId());
            network.createEdge(
                junction.getId(), east.getId(), List.of(new Vec2d(0, 0), new Vec2d(12, 0)), roadB.getId());
            network.createEdge(
                junction.getId(), west.getId(), List.of(new Vec2d(0, 0), new Vec2d(-12, 0)), roadB.getId());
            return new SimpleCrossFixture(network, junction, roadA, roadB);
        }

        com.plot.plugin.road.model.RoadEdge edgeForRoad(Road road) {
            return network.getEdgesAtNode(junction.getId()).stream()
                .filter(edge -> road.getId().equals(edge.getRoadId()))
                .findFirst()
                .orElseThrow();
        }
    }
}
