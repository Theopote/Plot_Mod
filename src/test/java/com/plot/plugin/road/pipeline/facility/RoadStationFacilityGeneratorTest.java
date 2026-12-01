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
import com.plot.core.terrain.TerrainSampler;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
        var index = RoadStationFacilityGenerator.StructuralSupportIndex.build(solids, null, null);
        RoadStationFacilityGenerator.stackRetainingWall(
            solids,
            new Vec2d(0, 3),
            75,
            3,
            "minecraft:cobblestone",
            new FlatTerrainSampler(64),
            plan,
            columns,
            (point, y) -> index.hasSupport(point, y, columns));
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
    void lfd01SupportIndexScansPrimitivesOnce() {
        RoadSolidModel solids = new RoadSolidModel();
        for (int i = 0; i < 4_000; i++) {
            solids.add(new Vec2d(i, 0), 64, RoadSolidLayer.SUBGRADE, "minecraft:dirt");
        }
        var index = RoadStationFacilityGenerator.StructuralSupportIndex.build(solids, null, null);
        assertEquals(4_000, index.primitiveScanCount());
        assertEquals(4_000, index.size());
        RoadStationFacilityGenerator.ColumnResolver columns = point ->
            new net.minecraft.util.math.BlockPos(
                (int) Math.round(point.x), 0, (int) Math.round(point.y));
        int hits = 0;
        for (int q = 0; q < 2_000; q++) {
            if (index.hasSupport(new Vec2d(q, 0), 64, columns)) {
                hits++;
            }
        }
        assertEquals(2_000, hits);
        assertEquals(4_000, index.primitiveScanCount(), "queries must not rescan primitives");
    }

    @Test
    void lfd02AirSubgradeIsNotEffectiveSupport() {
        RoadSolidModel solids = new RoadSolidModel();
        solids.add(new Vec2d(0, 3), 71, RoadSolidLayer.SUBGRADE, "minecraft:air");
        var index = RoadStationFacilityGenerator.StructuralSupportIndex.build(solids, null, null);
        RoadStationFacilityGenerator.ColumnResolver columns = point ->
            new net.minecraft.util.math.BlockPos(
                (int) Math.round(point.x), 0, (int) Math.round(point.y));
        assertFalse(index.hasSupport(new Vec2d(0, 3), 71, columns));
        assertTrue(index.isCleared(new Vec2d(0, 3), 71, columns));
    }

    @Test
    void lfe02TunnelClearanceBeatsSubgradeFillInSupportIndex() {
        RoadSolidModel solids = new RoadSolidModel();
        solids.add(new Vec2d(0, 3), 71, RoadSolidLayer.SUBGRADE, "minecraft:dirt");
        solids.add(new Vec2d(0, 3), 71, RoadSolidLayer.TUNNEL, "minecraft:air");
        var index = RoadStationFacilityGenerator.StructuralSupportIndex.build(solids, null, null);
        RoadStationFacilityGenerator.ColumnResolver columns = point ->
            new net.minecraft.util.math.BlockPos(
                (int) Math.round(point.x), 0, (int) Math.round(point.y));
        assertFalse(index.hasSupport(new Vec2d(0, 3), 71, columns),
            "TUNNEL air must defeat SUBGRADE dirt under placement competition");
        assertTrue(index.isCleared(new Vec2d(0, 3), 71, columns));
    }

    @Test
    void lfe01NeedsRetainingWallSupportOnlyForWallRuns() {
        Road road = new Road("r1");
        road.setStationFacilities(new RoadStationFacilities(List.of(
            StationFacilityRun.of(0.0, 10.0, RoadFacilityKind.GUARDRAIL, RoadFacilitySide.LEFT))));
        OrientedRoadSegment oriented = new OrientedRoadSegment("e1", true, "n0", "n1", 0.0, 10.0);
        var ctx = new com.plot.plugin.road.pipeline.StationFacilityBuildContext(null, road, oriented);
        assertFalse(RoadStationFacilityGenerator.needsRetainingWallSupport(ctx));

        road.setStationFacilities(new RoadStationFacilities(List.of(
            StationFacilityRun.of(0.0, 10.0, RoadFacilityKind.GUARDRAIL, RoadFacilitySide.LEFT),
            new StationFacilityRun(
                0.0, 10.0, RoadFacilityKind.RETAINING_WALL, RoadFacilitySide.RIGHT, null, 2.0))));
        assertTrue(RoadStationFacilityGenerator.needsRetainingWallSupport(
            new com.plot.plugin.road.pipeline.StationFacilityBuildContext(null, road, oriented)));
    }

    @Test
    void lfd02FlushedPlacementRecordsCountAsSupport() {
        var result = new RoadGenerationResult(10);
        var pos = new net.minecraft.util.math.BlockPos(0, 71, 3);
        result.placementLayers.put(pos, RoadSolidLayer.SUBGRADE);
        result.recordPlacementOverride(pos, "minecraft:dirt", "minecraft:coarse_dirt");
        var index = RoadStationFacilityGenerator.StructuralSupportIndex.build(null, result, null);
        RoadStationFacilityGenerator.ColumnResolver columns = point ->
            new net.minecraft.util.math.BlockPos(
                (int) Math.round(point.x), 0, (int) Math.round(point.y));
        assertTrue(index.hasSupport(new Vec2d(0, 3), 71, columns));
    }

    @Test
    void lfd03WaterSurfaceRejectsTerrainSitWall() {
        RoadSolidModel solids = new RoadSolidModel();
        var plan = new com.plot.plugin.road.pipeline.corridor.RoadCorridorPlan();
        plan.surfaceMask().put(
            new com.plot.plugin.road.pipeline.corridor.ColumnKey(0, 3),
            new com.plot.plugin.road.pipeline.corridor.SurfaceCell(
                new Vec2d(0, 3), 70, RoadSolidLayer.ROAD, "minecraft:stone"));
        TerrainSampler waterTerrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d planPoint) {
                return 64;
            }

            @Override
            public boolean isSolidBlock(int worldX, int y, int worldZ) {
                return false;
            }

            @Override
            public java.util.OptionalInt findExposedWaterSurface(Vec2d planPoint) {
                return java.util.OptionalInt.of(64);
            }
        };
        RoadStationFacilityGenerator.stackRetainingWall(
            solids,
            new Vec2d(0, 3),
            70,
            8,
            "minecraft:cobblestone",
            waterTerrain,
            plan,
            point -> new net.minecraft.util.math.BlockPos(
                (int) Math.floor(point.x), 0, (int) Math.floor(point.y)),
            (point, y) -> false);
        assertEquals(0, solids.count(RoadSolidLayer.RETAINING_WALL),
            "water at support elevation must not authorize a terrain-sit wall");
    }

    @Test
    void lfd04ForeignPavementElevationSkipsFacilityEdge() {
        RoadSolidModel solids = new RoadSolidModel();
        var plan = new com.plot.plugin.road.pipeline.corridor.RoadCorridorPlan();
        plan.surfaceMask().put(
            new com.plot.plugin.road.pipeline.corridor.ColumnKey(0, 3),
            new com.plot.plugin.road.pipeline.corridor.SurfaceCell(
                new Vec2d(0, 3), 90, RoadSolidLayer.ROAD, "minecraft:stone"));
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
            (point, y) -> true);
        assertEquals(0, solids.count(RoadSolidLayer.RETAINING_WALL),
            "pavement far from station design Y must not own the facility edge");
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
