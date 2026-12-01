package com.plot.plugin.road.pipeline.facility;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadConstructionType;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.facility.RoadFacilityKind;
import com.plot.plugin.road.model.facility.RoadFacilitySide;
import com.plot.plugin.road.model.facility.RoadStationFacilities;
import com.plot.plugin.road.model.facility.StationFacilityRun;
import com.plot.plugin.road.pipeline.CrossSectionBuildContext;
import com.plot.plugin.road.station.OrientedRoadSegment;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.pipeline.geometry.PathSegment;
import com.plot.plugin.road.pipeline.profile.BuildHeightProfile;
import com.plot.plugin.road.pipeline.profile.DesignElevationSource;
import com.plot.plugin.road.pipeline.profile.SegmentHeightInfo;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidModel;
import com.plot.core.terrain.FlatTerrainSampler;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoadStationFacilityGeneratorTest {

    @Test
    void generateAlongStationsPlacesGuardrailAndRetainingWall() {
        RoadSolidModel solids = new RoadSolidModel();
        Road road = new Road("r1");
        road.setStationFacilities(new RoadStationFacilities(List.of(
            StationFacilityRun.of(0.0, 20.0, RoadFacilityKind.GUARDRAIL, RoadFacilitySide.LEFT),
            new StationFacilityRun(
                0.0, 20.0, RoadFacilityKind.RETAINING_WALL, RoadFacilitySide.RIGHT, null, 8.0)
        )));

        PathSegment segment = new PathSegment(new Vec2d(0, 0), new Vec2d(20, 0));
        List<PathSegment> segments = List.of(segment);
        // Elevated deck over lower terrain so retaining walls have a real gap to cover.
        List<SegmentHeightInfo> heightInfos = List.of(new SegmentHeightInfo(segment, 70, 70, 70, 70, 0.0));

        RoadStationFacilityGenerator.generateAlongStations(
            solids,
            segments,
            heightInfos,
            CrossSectionBuildContext.fixed(sectionWithoutExtras()),
            new com.plot.plugin.road.pipeline.StationFacilityBuildContext(
                null, road, new OrientedRoadSegment("edge", true, null, null, 0.0, 20.0)),
            20.0,
            StationFacilityJunctionTrim.FacilityEndpointTrim.NONE,
            1.0,
            DesignElevationSource.inactive(),
            BuildHeightProfile.inactive(),
            material -> material,
            (center, targetY) -> targetY,
            null,
            new FlatTerrainSampler(64));

        assertTrue(solids.count(RoadSolidLayer.GUARDRAIL) > 0);
        assertTrue(solids.count(RoadSolidLayer.RETAINING_WALL) >= 4);
        assertTrue(solids.byLayer(RoadSolidLayer.RETAINING_WALL).stream()
            .allMatch(voxel -> voxel.elevation() < 70),
            "LFA02: retaining wall must not occupy pavement Y");
        assertTrue(solids.byLayer(RoadSolidLayer.RETAINING_WALL).stream()
            .allMatch(voxel -> voxel.elevation() >= 65),
            "LFA01: wall must sit on terrain without floating gap");
        assertTrue(solids.byLayer(RoadSolidLayer.GUARDRAIL).stream()
            .allMatch(voxel -> voxel.elevation() == 71),
            "LFA03: guardrail sits on design surface Y+1 when corridor mask absent");
    }

    @Test
    void lfa01ShortWallWithoutFillSupportIsSkipped() {
        RoadSolidModel solids = new RoadSolidModel();
        // Road 75, terrain 64, height 3 → would float 8 blocks without embankment evidence.
        RoadStationFacilityGenerator.stackRetainingWall(
            solids, new Vec2d(0, 3), 75, 3, "minecraft:cobblestone", new FlatTerrainSampler(64));
        assertEquals(0, solids.count(RoadSolidLayer.RETAINING_WALL));
    }

    @Test
    void lfc01SurfaceCellAloneDoesNotCountAsEmbankmentSupport() {
        RoadSolidModel solids = new RoadSolidModel();
        var plan = new com.plot.plugin.road.pipeline.corridor.RoadCorridorPlan();
        plan.surfaceMask().put(
            new com.plot.plugin.road.pipeline.corridor.ColumnKey(0, 3),
            new com.plot.plugin.road.pipeline.corridor.SurfaceCell(
                new Vec2d(0, 3), 75, RoadSolidLayer.ROAD, "minecraft:stone"));
        RoadStationFacilityGenerator.stackRetainingWall(
            solids,
            new Vec2d(0, 3),
            75,
            3,
            "minecraft:cobblestone",
            new FlatTerrainSampler(64),
            plan,
            point -> new net.minecraft.util.math.BlockPos(
                (int) Math.floor(point.x), 0, (int) Math.floor(point.y)),
            (point, y) -> false);
        assertEquals(0, solids.count(RoadSolidLayer.RETAINING_WALL),
            "pavement mask without subgrade must not authorize a floating short wall");
    }

    @Test
    void lfc01WallWithStructuralFillStopsUnderPavement() {
        RoadSolidModel solids = new RoadSolidModel();
        var plan = new com.plot.plugin.road.pipeline.corridor.RoadCorridorPlan();
        plan.surfaceMask().put(
            new com.plot.plugin.road.pipeline.corridor.ColumnKey(0, 3),
            new com.plot.plugin.road.pipeline.corridor.SurfaceCell(
                new Vec2d(0, 3), 75, RoadSolidLayer.ROAD, "minecraft:stone"));
        // Actual embankment under the future wall base (Y=71 supports wall 72–74).
        solids.add(new Vec2d(0, 3), 71, RoadSolidLayer.SUBGRADE, "minecraft:dirt");
        RoadStationFacilityGenerator.ColumnResolver columns = point ->
            new net.minecraft.util.math.BlockPos((int) Math.floor(point.x), 0, (int) Math.floor(point.y));
        RoadStationFacilityGenerator.stackRetainingWall(
            solids,
            new Vec2d(0, 3),
            75,
            3,
            "minecraft:cobblestone",
            new FlatTerrainSampler(64),
            plan,
            columns,
            (point, y) -> RoadStationFacilityGenerator.hasStructuralSupportAt(
                point, y, solids, null, columns, null));
        var walls = solids.byLayer(RoadSolidLayer.RETAINING_WALL);
        assertEquals(3, walls.size());
        assertTrue(walls.stream().allMatch(v -> v.elevation() >= 72 && v.elevation() <= 74));
        assertTrue(walls.stream().noneMatch(v -> v.elevation() == 75));
    }

    @Test
    void lfc02MissingPavementSkipsRetainingWallInProduction() {
        RoadSolidModel solids = new RoadSolidModel();
        var plan = new com.plot.plugin.road.pipeline.corridor.RoadCorridorPlan();
        RoadStationFacilityGenerator.stackRetainingWall(
            solids,
            new Vec2d(0, 3),
            75,
            8,
            "minecraft:cobblestone",
            new FlatTerrainSampler(64),
            plan,
            point -> new net.minecraft.util.math.BlockPos(
                (int) Math.floor(point.x), 0, (int) Math.floor(point.y)));
        assertEquals(0, solids.count(RoadSolidLayer.RETAINING_WALL),
            "corridor mode without edge pavement must not fall back to targetY");
    }

    @Test
    void generateAlongStationsSkipsBridgeAndTunnelSegments() {
        RoadSolidModel solids = new RoadSolidModel();
        Road road = new Road("r1");
        road.setStationFacilities(new RoadStationFacilities(List.of(
            StationFacilityRun.of(0.0, 60.0, RoadFacilityKind.GUARDRAIL, RoadFacilitySide.BOTH)
        )));

        PathSegment roadSeg = new PathSegment(new Vec2d(0, 0), new Vec2d(20, 0));
        PathSegment bridgeSeg = new PathSegment(new Vec2d(20, 0), new Vec2d(40, 0));
        PathSegment tunnelSeg = new PathSegment(new Vec2d(40, 0), new Vec2d(60, 0));
        List<PathSegment> segments = List.of(roadSeg, bridgeSeg, tunnelSeg);
        List<SegmentHeightInfo> heightInfos = List.of(
            new SegmentHeightInfo(roadSeg, 64, 64, 64, 64, 0.0),
            new SegmentHeightInfo(bridgeSeg, 64, 64, 64, 64, 0.0),
            new SegmentHeightInfo(tunnelSeg, 64, 64, 64, 64, 0.0));

        RoadStationFacilityGenerator.generateAlongStations(
            solids,
            segments,
            heightInfos,
            CrossSectionBuildContext.fixed(sectionWithoutExtras()),
            road,
            new OrientedRoadSegment("edge", true, null, null, 0.0, 60.0),
            60.0,
            60.0,
            StationFacilityJunctionTrim.FacilityEndpointTrim.NONE,
            1.0,
            DesignElevationSource.inactive(),
            BuildHeightProfile.inactive(),
            material -> material,
            (center, targetY) -> targetY,
            List.of(RoadConstructionType.ROAD, RoadConstructionType.BRIDGE, RoadConstructionType.TUNNEL));

        assertTrue(solids.count(RoadSolidLayer.GUARDRAIL) > 0);
        assertTrue(solids.byLayer(RoadSolidLayer.GUARDRAIL).stream()
            .allMatch(voxel -> voxel.planPoint().x <= 20.0 + 1e-3));
    }

    @Test
    void generateEdgePlacesGuardrailBlocks() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setPathSampleDistance(5.0);

        RoadGenerator generator = new RoadGenerator(
            config, com.plot.test.world.IdentityCoordinateService.INSTANCE, com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());

        RoadNetwork network = new RoadNetwork();
        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(40, 0));
        Road road = network.createRoad("guard");
        road.setStationFacilities(new RoadStationFacilities(List.of(
            StationFacilityRun.of(0.0, 40.0, RoadFacilityKind.GUARDRAIL, RoadFacilitySide.BOTH)
        )));
        RoadEdge edge = network.createEdge(
            start.getId(), end.getId(), List.of(new Vec2d(0, 0), new Vec2d(40, 0)), road.getId());

        RoadGenerationResult result = generator.generateEdge(
            network, edge, start, end, new FlatTerrainSampler(64), null);

        long guardrailPlacements = result.placementRecords.values().stream()
            .map(record -> record.newBlockId)
            .filter(id -> id.contains("fence"))
            .count();
        assertTrue(guardrailPlacements > 0);
    }

    private static RoadGenerationResult generateSingleEdge(
            RoadGenerator generator,
            RoadNetwork network,
            FlatTerrainSampler terrain) {
        RoadEdge edge = network.getEdges().values().iterator().next();
        RoadNode start = network.getNode(edge.getStartNodeId());
        RoadNode end = network.getNode(edge.getEndNodeId());
        return generator.generateEdge(network, edge, start, end, terrain, null);
    }

    private static ResolvedCrossSection sectionWithoutExtras() {
        RoadSystemConfig config = new RoadSystemConfig("test");
        config.setRoadWidth(6);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        return ResolvedCrossSection.fromConfig(config);
    }
}
