package com.plot.plugin.road.pipeline.crosssection;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadConstructionType;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.model.section.BridgePierStyle;
import com.plot.plugin.road.pipeline.CrossSectionBuildContext;
import com.plot.plugin.road.pipeline.corridor.GradeSeparationBuildContext;
import com.plot.plugin.road.pipeline.geometry.PathSegment;
import com.plot.plugin.road.pipeline.profile.BuildHeightProfile;
import com.plot.plugin.road.pipeline.profile.DesignElevationSource;
import com.plot.plugin.road.pipeline.profile.SegmentHeightInfo;
import com.plot.plugin.road.pipeline.profile.environment.WaterCrossing;
import com.plot.plugin.road.pipeline.profile.environment.WaterCrossingStrategy;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidModel;
import com.plot.core.terrain.TerrainSampler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BridgeStructureGeneratorTest {

    private static final BridgeStructureGenerator.Host TEST_HOST = new BridgeStructureGenerator.Host() {
        @Override
        public String resolveBlockId(String material) {
            if (BridgeStructureGenerator.PIER_MATERIAL.equals(material)) {
                return "minecraft:stone_bricks";
            }
            if (BridgeStructureGenerator.DECK_SLAB_MATERIAL.equals(material)) {
                return "minecraft:stone";
            }
            return material;
        }

        @Override
        public int snapEndpointElevation(Vec2d center, int targetY) {
            return targetY;
        }
    };

    @Test
    void plansAbutmentsAtCrossingBoundaries() {
        WaterCrossing bridge = new WaterCrossing(
            0.0, 5.0, 25.0, 30.0,
            10.0, 20.0, 20.0, 10.0, 14.0,
            68, 68, 69, WaterCrossingStrategy.BRIDGE);
        List<PathSegment> segments = List.of(new PathSegment(new Vec2d(0, 0), new Vec2d(30, 0)));
        List<SegmentHeightInfo> heightInfos = List.of(
            new SegmentHeightInfo(
                segments.getFirst(), 68, 68, 69, 69, 70, 70, 70, 70, 30.0));
        List<RoadConstructionType> types = List.of(RoadConstructionType.BRIDGE);
        ResolvedCrossSection section = ResolvedCrossSection.fromConfig(new RoadSystemConfig("bridge-structure"));

        List<BridgeStructureGenerator.StructureStation> stations =
            BridgeStructureGenerator.planStructureStations(
                types,
                segments,
                heightInfos,
                CrossSectionBuildContext.fixed(section),
                1.0,
                List.of(bridge));

        assertTrue(stations.stream().anyMatch(station ->
            station.kind() == BridgeStructureGenerator.StructureKind.ABUTMENT
                && Math.abs(station.worldStation() - 5.0) < 1e-6));
        assertTrue(stations.stream().anyMatch(station ->
            station.kind() == BridgeStructureGenerator.StructureKind.ABUTMENT
                && Math.abs(station.worldStation() - 25.0) < 1e-6));
    }

    @Test
    void generatesWiderAbutmentThanInteriorPier() {
        RoadSolidModel solids = new RoadSolidModel();
        List<PathSegment> segments = List.of(new PathSegment(new Vec2d(0, 0), new Vec2d(30, 0)));
        List<SegmentHeightInfo> heightInfos = List.of(
            new SegmentHeightInfo(
                segments.getFirst(), 50, 50, 69, 69, 64, 64, 64, 64, 30.0));
        WaterCrossing bridge = new WaterCrossing(
            0.0, 5.0, 25.0, 30.0,
            10.0, 20.0, 20.0, 10.0, 14.0,
            68, 68, 69, WaterCrossingStrategy.BRIDGE);
        ResolvedCrossSection section = ResolvedCrossSection.fromConfig(new RoadSystemConfig("bridge-structure"));
        TerrainSampler terrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d point) {
                return 50;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= 50;
            }
        };

        BridgeStructureGenerator.generate(
            TEST_HOST,
            solids,
            List.of(RoadConstructionType.BRIDGE),
            segments,
            heightInfos,
            CrossSectionBuildContext.fixed(section),
            terrain,
            1.0,
            DesignElevationSource.inactive(),
            BuildHeightProfile.inactive(),
            List.of(bridge));

        long abutmentCapWidth = solids.primitives().stream()
            .filter(primitive -> primitive.layer() == RoadSolidLayer.BRIDGE)
            .filter(primitive -> primitive.elevation() == 63)
            .map(primitive -> Math.round(primitive.planPoint().x * 10.0))
            .distinct()
            .count();
        assertTrue(abutmentCapWidth >= 3, "abutment cap should span the road envelope");
    }

    @Test
    void longBridgePierSpacingRemainsUniformAcrossPathSegments() {
        WaterCrossing longBridge = new WaterCrossing(
            0.0, 0.0, 60.0, 66.0,
            0.0, 60.0, 60.0, 10.0, 14.0,
            68, 68, 69, WaterCrossingStrategy.LONG_BRIDGE);
        List<PathSegment> segments = List.of(
            new PathSegment(new Vec2d(0, 0), new Vec2d(7, 0)),
            new PathSegment(new Vec2d(7, 0), new Vec2d(25, 0)),
            new PathSegment(new Vec2d(25, 0), new Vec2d(60, 0)));
        List<SegmentHeightInfo> heightInfos = List.of(
            new SegmentHeightInfo(segments.get(0), 50, 50, 69, 69, 64, 64, 64, 64, 7.0),
            new SegmentHeightInfo(segments.get(1), 50, 50, 69, 69, 64, 64, 64, 64, 18.0),
            new SegmentHeightInfo(segments.get(2), 50, 50, 69, 69, 64, 64, 64, 64, 35.0));
        ResolvedCrossSection section = ResolvedCrossSection.fromConfig(new RoadSystemConfig("bridge-structure"));

        List<BridgeStructureGenerator.StructureStation> stations =
            BridgeStructureGenerator.planStructureStations(
                List.of(
                    RoadConstructionType.BRIDGE,
                    RoadConstructionType.BRIDGE,
                    RoadConstructionType.BRIDGE),
                segments,
                heightInfos,
                CrossSectionBuildContext.fixed(section),
                1.0,
                List.of(longBridge));

        List<Double> pierStations = stations.stream()
            .filter(station -> station.kind() == BridgeStructureGenerator.StructureKind.INTERIOR_PIER)
            .map(BridgeStructureGenerator.StructureStation::worldStation)
            .sorted()
            .collect(Collectors.toList());

        assertEquals(4, pierStations.size(), "long bridge span should produce evenly spaced interior piers");
        for (int i = 1; i < pierStations.size(); i++) {
            double spacing = pierStations.get(i) - pierStations.get(i - 1);
            assertEquals(12.0, spacing, 0.25, "pier spacing must stay uniform across path segment boundaries");
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {2.0, 2.5})
    void longBridgePierSpacingUsesWorldUnitsWhenCanvasScaleIsNotOne(double unitsPerBlock) {
        WaterCrossing longBridge = new WaterCrossing(
            0.0, 0.0, 60.0, 66.0,
            0.0, 60.0, 60.0, 10.0, 14.0,
            68, 68, 69, WaterCrossingStrategy.LONG_BRIDGE);
        double endCanvas = 60.0 * unitsPerBlock;
        List<PathSegment> segments = List.of(
            new PathSegment(new Vec2d(0, 0), new Vec2d(7.0 * unitsPerBlock, 0)),
            new PathSegment(new Vec2d(7.0 * unitsPerBlock, 0), new Vec2d(25.0 * unitsPerBlock, 0)),
            new PathSegment(new Vec2d(25.0 * unitsPerBlock, 0), new Vec2d(endCanvas, 0)));
        List<SegmentHeightInfo> heightInfos = List.of(
            new SegmentHeightInfo(segments.get(0), 50, 50, 69, 69, 64, 64, 64, 64, 7.0),
            new SegmentHeightInfo(segments.get(1), 50, 50, 69, 69, 64, 64, 64, 64, 18.0),
            new SegmentHeightInfo(segments.get(2), 50, 50, 69, 69, 64, 64, 64, 64, 35.0));
        ResolvedCrossSection section = ResolvedCrossSection.fromConfig(new RoadSystemConfig("bridge-structure"));

        List<BridgeStructureGenerator.StructureStation> stations =
            BridgeStructureGenerator.planStructureStations(
                List.of(
                    RoadConstructionType.BRIDGE,
                    RoadConstructionType.BRIDGE,
                    RoadConstructionType.BRIDGE),
                segments,
                heightInfos,
                CrossSectionBuildContext.fixed(section),
                unitsPerBlock,
                List.of(longBridge));

        List<Double> pierStations = stations.stream()
            .filter(station -> station.kind() == BridgeStructureGenerator.StructureKind.INTERIOR_PIER)
            .map(BridgeStructureGenerator.StructureStation::worldStation)
            .sorted()
            .collect(Collectors.toList());

        assertEquals(4, pierStations.size(),
            "long bridge should place four interior piers at 12-block spacing");
        assertEquals(12.0, pierStations.get(0), 0.25);
        assertEquals(24.0, pierStations.get(1), 0.25);
        assertEquals(36.0, pierStations.get(2), 0.25);
        assertEquals(48.0, pierStations.get(3), 0.25);
    }

    @Test
    void narrowRoadUsesSinglePierColumn() {
        RoadSolidModel solids = new RoadSolidModel();
        List<PathSegment> segments = List.of(new PathSegment(new Vec2d(0, 0), new Vec2d(20, 0)));
        List<SegmentHeightInfo> heightInfos = List.of(
            new SegmentHeightInfo(
                segments.getFirst(), 50, 50, 69, 69, 64, 64, 64, 64, 20.0));
        WaterCrossing bridge = new WaterCrossing(
            0.0, 5.0, 15.0, 20.0,
            8.0, 12.0, 10.0, 10.0, 14.0,
            68, 68, 69, WaterCrossingStrategy.BRIDGE);
        RoadSystemConfig config = new RoadSystemConfig("bridge-structure");
        config.setRoadWidth(3);
        config.setIncludeShoulder(false);
        ResolvedCrossSection section = ResolvedCrossSection.fromConfig(config);

        BridgeStructureGenerator.generate(
            TEST_HOST,
            solids,
            List.of(RoadConstructionType.BRIDGE),
            segments,
            heightInfos,
            CrossSectionBuildContext.fixed(section),
            flatBed(50),
            1.0,
            DesignElevationSource.inactive(),
            BuildHeightProfile.inactive(),
            List.of(bridge));

        long interiorPierColumns = solids.primitives().stream()
            .filter(primitive -> primitive.layer() == RoadSolidLayer.BRIDGE)
            .filter(primitive -> primitive.elevation() >= 51 && primitive.elevation() <= 62)
            .filter(primitive -> Math.abs(primitive.planPoint().x - 10.0) < 1.0)
            .map(primitive -> Math.round(primitive.planPoint().y * 10.0))
            .distinct()
            .count();
        assertEquals(1, interiorPierColumns, "narrow road should use a single pier column");
    }

    @Test
    void singlePierStyleForcesOneColumnOnWideRoad() {
        RoadSolidModel solids = new RoadSolidModel();
        List<PathSegment> segments = List.of(new PathSegment(new Vec2d(0, 0), new Vec2d(20, 0)));
        List<SegmentHeightInfo> heightInfos = List.of(
            new SegmentHeightInfo(
                segments.getFirst(), 50, 50, 69, 69, 64, 64, 64, 64, 20.0));
        WaterCrossing bridge = new WaterCrossing(
            0.0, 5.0, 15.0, 20.0,
            8.0, 12.0, 10.0, 10.0, 14.0,
            68, 68, 69, WaterCrossingStrategy.BRIDGE);
        RoadSystemConfig config = new RoadSystemConfig("bridge-structure");
        config.setRoadWidth(7);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        ResolvedCrossSection section = ResolvedCrossSection.fromConfig(config);

        BridgeStructureGenerator.generate(
            TEST_HOST,
            solids,
            List.of(RoadConstructionType.BRIDGE),
            segments,
            heightInfos,
            CrossSectionBuildContext.fixed(section),
            flatBed(50),
            1.0,
            DesignElevationSource.inactive(),
            BuildHeightProfile.inactive(),
            List.of(bridge),
            GradeSeparationBuildContext.NONE,
            6.0,
            BridgeStructureGenerator.PIER_MATERIAL,
            BridgePierStyle.SINGLE);

        long interiorPierColumns = solids.primitives().stream()
            .filter(primitive -> primitive.layer() == RoadSolidLayer.BRIDGE)
            .filter(primitive -> primitive.elevation() >= 51 && primitive.elevation() <= 62)
            .filter(primitive -> Math.abs(primitive.planPoint().x - 10.0) < 1.0)
            .map(primitive -> Math.round(primitive.planPoint().y * 10.0))
            .distinct()
            .count();
        assertEquals(1, interiorPierColumns, "SINGLE pier style should keep one column on wide roads");
    }

    @Test
    void wideRoadPierCapMatchesBridgeDeckWidth() {
        RoadSolidModel solids = new RoadSolidModel();
        List<PathSegment> segments = List.of(new PathSegment(new Vec2d(0, 0), new Vec2d(20, 0)));
        List<SegmentHeightInfo> heightInfos = List.of(
            new SegmentHeightInfo(
                segments.getFirst(), 50, 50, 69, 69, 64, 64, 64, 64, 20.0));
        WaterCrossing bridge = new WaterCrossing(
            0.0, 5.0, 15.0, 20.0,
            8.0, 12.0, 10.0, 10.0, 14.0,
            68, 68, 69, WaterCrossingStrategy.BRIDGE);
        RoadSystemConfig config = new RoadSystemConfig("bridge-structure");
        config.setRoadWidth(7);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        ResolvedCrossSection section = ResolvedCrossSection.fromConfig(config);

        BridgeStructureGenerator.generate(
            TEST_HOST,
            solids,
            List.of(RoadConstructionType.BRIDGE),
            segments,
            heightInfos,
            CrossSectionBuildContext.fixed(section),
            flatBed(50),
            1.0,
            DesignElevationSource.inactive(),
            BuildHeightProfile.inactive(),
            List.of(bridge));

        long pierCapWidth = solids.primitives().stream()
            .filter(primitive -> primitive.layer() == RoadSolidLayer.BRIDGE)
            .filter(primitive -> primitive.elevation() == 63)
            .filter(primitive -> Math.abs(primitive.planPoint().x - 10.0) < 1.5)
            .map(primitive -> Math.round(primitive.planPoint().y * 10.0))
            .distinct()
            .count();
        assertEquals(
            com.plot.plugin.road.geometry.RoadCorridorWidth.bridgeDeckWidthBlocks(section),
            pierCapWidth,
            "interior pier deck slab should span the bridge deck envelope");
    }

    @Test
    void pierCapSpansFullBridgeDeckWhenSidewalkEnabled() {
        RoadSolidModel solids = new RoadSolidModel();
        List<PathSegment> segments = List.of(new PathSegment(new Vec2d(0, 0), new Vec2d(20, 0)));
        List<SegmentHeightInfo> heightInfos = List.of(
            new SegmentHeightInfo(
                segments.getFirst(), 50, 50, 69, 69, 64, 64, 64, 64, 20.0));
        WaterCrossing bridge = new WaterCrossing(
            0.0, 5.0, 15.0, 20.0,
            8.0, 12.0, 10.0, 10.0, 14.0,
            68, 68, 69, WaterCrossingStrategy.BRIDGE);
        RoadSystemConfig config = new RoadSystemConfig("bridge-structure");
        config.setRoadWidth(5);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(true);
        config.setSidewalkWidth(2);
        ResolvedCrossSection section = ResolvedCrossSection.fromConfig(config);

        BridgeStructureGenerator.generate(
            TEST_HOST,
            solids,
            List.of(RoadConstructionType.BRIDGE),
            segments,
            heightInfos,
            CrossSectionBuildContext.fixed(section),
            flatBed(50),
            1.0,
            DesignElevationSource.inactive(),
            BuildHeightProfile.inactive(),
            List.of(bridge));

        long pierCapWidth = solids.primitives().stream()
            .filter(primitive -> primitive.layer() == RoadSolidLayer.BRIDGE)
            .filter(primitive -> primitive.elevation() == 63)
            .filter(primitive -> Math.abs(primitive.planPoint().x - 10.0) < 1.5)
            .map(primitive -> Math.round(primitive.planPoint().y * 10.0))
            .distinct()
            .count();
        assertEquals(
            com.plot.plugin.road.geometry.RoadCorridorWidth.bridgeDeckWidthBlocks(section),
            pierCapWidth,
            "interior pier deck slab should span the full bridge deck envelope");
    }

    @Test
    void abutmentExtendsTwoBlocksLandward() {
        RoadSolidModel solids = new RoadSolidModel();
        List<PathSegment> segments = List.of(new PathSegment(new Vec2d(0, 0), new Vec2d(30, 0)));
        List<SegmentHeightInfo> heightInfos = List.of(
            new SegmentHeightInfo(
                segments.getFirst(), 50, 50, 69, 69, 64, 64, 64, 64, 30.0));
        WaterCrossing bridge = new WaterCrossing(
            0.0, 5.0, 25.0, 30.0,
            10.0, 20.0, 20.0, 10.0, 14.0,
            68, 68, 69, WaterCrossingStrategy.BRIDGE);
        ResolvedCrossSection section = ResolvedCrossSection.fromConfig(new RoadSystemConfig("bridge-structure"));

        BridgeStructureGenerator.generate(
            TEST_HOST,
            solids,
            List.of(RoadConstructionType.BRIDGE),
            segments,
            heightInfos,
            CrossSectionBuildContext.fixed(section),
            flatBed(50),
            1.0,
            DesignElevationSource.inactive(),
            BuildHeightProfile.inactive(),
            List.of(bridge));

        assertTrue(hasSupportColumn(solids, 5, 51),
            "approach abutment should include the crossing face");
        assertTrue(hasSupportColumn(solids, 4, 51),
            "approach abutment should extend one block toward land");
        assertTrue(hasSupportColumn(solids, 25, 51),
            "exit abutment should include the crossing face");
        assertTrue(hasSupportColumn(solids, 26, 51),
            "exit abutment should extend one block toward land");
    }

    @Test
    void pierColumnsUseDifferentMaterialThanDeckSlab() {
        RoadSolidModel solids = new RoadSolidModel();
        List<PathSegment> segments = List.of(new PathSegment(new Vec2d(0, 0), new Vec2d(20, 0)));
        List<SegmentHeightInfo> heightInfos = List.of(
            new SegmentHeightInfo(
                segments.getFirst(), 50, 50, 69, 69, 64, 64, 64, 64, 20.0));
        WaterCrossing bridge = new WaterCrossing(
            0.0, 5.0, 15.0, 20.0,
            8.0, 12.0, 10.0, 10.0, 14.0,
            68, 68, 69, WaterCrossingStrategy.BRIDGE);

        BridgeStructureGenerator.generate(
            TEST_HOST,
            solids,
            List.of(RoadConstructionType.BRIDGE),
            segments,
            heightInfos,
            CrossSectionBuildContext.fixed(ResolvedCrossSection.fromConfig(new RoadSystemConfig("bridge-structure"))),
            flatBed(50),
            1.0,
            DesignElevationSource.inactive(),
            BuildHeightProfile.inactive(),
            List.of(bridge));

        assertTrue(solids.primitives().stream().anyMatch(primitive ->
            primitive.layer() == RoadSolidLayer.BRIDGE
                && primitive.elevation() >= 51
                && primitive.elevation() <= 62
                && "minecraft:stone_bricks".equals(primitive.materialId())));
        assertTrue(solids.primitives().stream().anyMatch(primitive ->
            primitive.layer() == RoadSolidLayer.BRIDGE
                && primitive.elevation() == 63
                && "minecraft:stone".equals(primitive.materialId())));
    }

    @Test
    void longBridgeThickensPierAlongRoadAxis() {
        RoadSolidModel solids = new RoadSolidModel();
        List<PathSegment> segments = List.of(new PathSegment(new Vec2d(0, 0), new Vec2d(60, 0)));
        List<SegmentHeightInfo> heightInfos = List.of(
            new SegmentHeightInfo(
                segments.getFirst(), 50, 50, 69, 69, 64, 64, 64, 64, 60.0));
        WaterCrossing longBridge = new WaterCrossing(
            0.0, 0.0, 60.0, 66.0,
            0.0, 60.0, 60.0, 10.0, 14.0,
            68, 68, 69, WaterCrossingStrategy.LONG_BRIDGE);

        BridgeStructureGenerator.generate(
            TEST_HOST,
            solids,
            List.of(RoadConstructionType.BRIDGE),
            segments,
            heightInfos,
            CrossSectionBuildContext.fixed(ResolvedCrossSection.fromConfig(new RoadSystemConfig("bridge-structure"))),
            flatBed(50),
            1.0,
            DesignElevationSource.inactive(),
            BuildHeightProfile.inactive(),
            List.of(longBridge));

        assertTrue(hasSupportColumn(solids, 12, 51));
        assertTrue(hasSupportColumn(solids, 13, 51),
            "long bridge pier should thicken by one block along the road axis");
        assertTrue(hasSupportColumn(solids, 24, 51));
        assertTrue(hasSupportColumn(solids, 25, 51));
    }

    @ParameterizedTest
    @EnumSource(BridgePierStyle.class)
    void conflictingHeavyPierIsSkippedAsAGroupButKeepsItsDeckCap(BridgePierStyle style) {
        var segment = new PathSegment(new Vec2d(0, 0), new Vec2d(60, 0));
        var heights = new SegmentHeightInfo(segment, 50, 50, 69, 69, 64, 64, 64, 64, 60.0);
        var crossing = new WaterCrossing(0.0, 0.0, 60.0, 66.0,
            0.0, 60.0, 60.0, 10.0, 14.0, 68, 68, 69, WaterCrossingStrategy.LONG_BRIDGE);
        var config = new RoadSystemConfig("bridge-structure");
        config.setRoadWidth(12);
        var section = CrossSectionBuildContext.fixed(ResolvedCrossSection.fromConfig(config));
        // Only the extra heavy-pier disk intersects this zone. Skipping individual
        // blocks would still leave a disconnected stub above the protected volume.
        var polygon = List.of(new Vec2d(12.75, -6), new Vec2d(14, -6),
            new Vec2d(14, 6), new Vec2d(12.75, 6));
        var grade = new GradeSeparationBuildContext(true, List.of(
            new GradeSeparationBuildContext.ProtectedUnderpassZone(polygon, 56, 50)));
        var solids = new RoadSolidModel();
        BridgeStructureGenerator.generate(TEST_HOST, solids, List.of(RoadConstructionType.BRIDGE),
            List.of(segment), List.of(heights), section, flatBed(50), 1.0,
            DesignElevationSource.inactive(), BuildHeightProfile.inactive(), List.of(crossing),
            grade, BridgeStructureGenerator.DEFAULT_PIER_SPACING_BLOCKS, BridgeStructureGenerator.PIER_MATERIAL, style, 1, 1);

        assertFalse(solids.primitives().stream().anyMatch(p ->
            p.planPoint().x >= 11 && p.planPoint().x <= 14 && "minecraft:stone_bricks".equals(p.materialId())));
        assertTrue(solids.primitives().stream().anyMatch(p ->
            Math.abs(p.planPoint().x - 12) < 1e-6 && p.elevation() == 63 && "minecraft:stone".equals(p.materialId())));
        assertTrue(hasSupportColumn(solids, 24, 51), "unobstructed next pier must stay complete");
    }

    @Test
    void interiorPierIncludesCapCourse() {
        RoadSolidModel solids = new RoadSolidModel();
        List<PathSegment> segments = List.of(new PathSegment(new Vec2d(0, 0), new Vec2d(12, 0)));
        List<SegmentHeightInfo> heightInfos = List.of(
            new SegmentHeightInfo(
                segments.getFirst(), 61, 61, null, null, 64, 64, 64, 64, 12.0));
        ResolvedCrossSection section = ResolvedCrossSection.fromConfig(new RoadSystemConfig("bridge-structure"));

        BridgeStructureGenerator.generate(
            TEST_HOST,
            solids,
            List.of(RoadConstructionType.BRIDGE),
            segments,
            heightInfos,
            CrossSectionBuildContext.fixed(section),
            new TerrainSampler() {
                @Override
                public int sampleSurfaceY(Vec2d point) {
                    return 61;
                }

                @Override
                public boolean isSolidBlock(int x, int y, int z) {
                    return y <= 61;
                }
            },
            1.0,
            DesignElevationSource.inactive(),
            BuildHeightProfile.inactive(),
            List.of());

        assertTrue(solids.primitives().stream().anyMatch(
            primitive -> primitive.layer() == RoadSolidLayer.BRIDGE && primitive.elevation() == 63),
            "interior pier should include a deck cap course");
    }

    private static TerrainSampler flatBed(int bedY) {
        return new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d point) {
                return bedY;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= bedY;
            }
        };
    }

    @Test
    void customPierSpacingChangesInteriorStations() {
        WaterCrossing bridge = new WaterCrossing(
            0.0, 0.0, 36.0, 40.0,
            0.0, 36.0, 36.0, 10.0, 14.0,
            68, 68, 69, WaterCrossingStrategy.BRIDGE);
        List<PathSegment> segments = List.of(new PathSegment(new Vec2d(0, 0), new Vec2d(40, 0)));
        List<SegmentHeightInfo> heightInfos = List.of(
            new SegmentHeightInfo(
                segments.getFirst(), 50, 50, 69, 69, 64, 64, 64, 64, 40.0));
        ResolvedCrossSection section = ResolvedCrossSection.fromConfig(new RoadSystemConfig("bridge-structure"));
        List<RoadConstructionType> types = List.of(RoadConstructionType.BRIDGE);

        // 最小间距已抬到 6（=默认），不能再用 <6 的“更密”间距；改为默认 vs 更疏。
        List<Double> defaultPiers = BridgeStructureGenerator.planStructureStations(
                types, segments, heightInfos, CrossSectionBuildContext.fixed(section), 1.0, List.of(bridge))
            .stream()
            .filter(station -> station.kind() == BridgeStructureGenerator.StructureKind.INTERIOR_PIER)
            .map(BridgeStructureGenerator.StructureStation::worldStation)
            .sorted()
            .collect(Collectors.toList());
        List<Double> sparsePiers = BridgeStructureGenerator.planStructureStations(
                types, segments, heightInfos, CrossSectionBuildContext.fixed(section), 1.0, List.of(bridge), 12.0)
            .stream()
            .filter(station -> station.kind() == BridgeStructureGenerator.StructureKind.INTERIOR_PIER)
            .map(BridgeStructureGenerator.StructureStation::worldStation)
            .sorted()
            .collect(Collectors.toList());

        assertTrue(defaultPiers.size() > sparsePiers.size(),
            "wider spacing should place fewer interior piers");
        assertEquals(5, defaultPiers.size());
        assertEquals(2, sparsePiers.size());
    }

    @Test
    void customPierMaterialIsResolved() {
        RoadSolidModel solids = new RoadSolidModel();
        List<PathSegment> segments = List.of(new PathSegment(new Vec2d(0, 0), new Vec2d(24, 0)));
        List<SegmentHeightInfo> heightInfos = List.of(
            new SegmentHeightInfo(
                segments.getFirst(), 50, 50, 69, 69, 64, 64, 64, 64, 24.0));
        WaterCrossing bridge = new WaterCrossing(
            0.0, 2.0, 20.0, 24.0,
            4.0, 18.0, 14.0, 10.0, 14.0,
            68, 68, 69, WaterCrossingStrategy.BRIDGE);
        ResolvedCrossSection section = ResolvedCrossSection.fromConfig(new RoadSystemConfig("bridge-structure"));

        BridgeStructureGenerator.generate(
            TEST_HOST,
            solids,
            List.of(RoadConstructionType.BRIDGE),
            segments,
            heightInfos,
            CrossSectionBuildContext.fixed(section),
            flatBed(50),
            1.0,
            DesignElevationSource.inactive(),
            BuildHeightProfile.inactive(),
            List.of(bridge),
            GradeSeparationBuildContext.NONE,
            6.0,
            "minecraft:polished_deepslate");

        assertTrue(solids.primitives().stream().anyMatch(primitive ->
            primitive.layer() == RoadSolidLayer.BRIDGE
                && "minecraft:polished_deepslate".equals(primitive.materialId())));
    }

    @Test
    void curvedOrientedEdgeUsesWorldBlockPierSpacingNotCanvasUnits() {
        double scale = 3.368;
        // 3 short curved segments totaling 60 world blocks (≈ 202.08 canvas units)
        List<PathSegment> segments = List.of(
            new PathSegment(new Vec2d(0, 0), new Vec2d(20.0 * scale, 0)),
            new PathSegment(new Vec2d(20.0 * scale, 0), new Vec2d(35.0 * scale, 15.0 * scale)),
            new PathSegment(new Vec2d(35.0 * scale, 15.0 * scale), new Vec2d(50.0 * scale, 30.0 * scale)));
        List<SegmentHeightInfo> heightInfos = segments.stream()
            .map(seg -> new SegmentHeightInfo(seg, 50, 50, 69, 69, 64, 64, 64, 64, seg.distance))
            .toList();
        RoadSystemConfig cfg = new RoadSystemConfig("bridge-structure");
        var network = new com.plot.plugin.road.model.RoadNetwork();
        var road = network.createRoad("r1");
        var n1 = network.createNode(new Vec2d(0, 0));
        var n2 = network.createNode(new Vec2d(50.0 * scale, 30.0 * scale));
        var edge = network.createEdge(
            n1.getId(), n2.getId(),
            List.of(new Vec2d(0, 0), new Vec2d(20.0 * scale, 0),
                new Vec2d(35.0 * scale, 15.0 * scale), new Vec2d(50.0 * scale, 30.0 * scale)),
            road.getId());
        var vcs = new com.plot.plugin.road.model.section.RoadVariableCrossSections();
        vcs.addStation(new com.plot.plugin.road.model.section.StationCrossSection(0.0, road.getCrossSection().copy()));
        road.setVariableCrossSections(vcs);
        CrossSectionBuildContext ctx = CrossSectionBuildContext.forEdge(network, edge, cfg);
        assertTrue(ctx.orientedSegment() != null, "real network edge must have orientedSegment");

        List<BridgeStructureGenerator.StructureStation> stations =
            BridgeStructureGenerator.planStructureStations(
                List.of(RoadConstructionType.BRIDGE, RoadConstructionType.BRIDGE, RoadConstructionType.BRIDGE),
                segments,
                heightInfos,
                ctx,
                scale,
                List.of(),
                15.0);

        List<Double> geomDists = stations.stream()
            .filter(s -> s.kind() == BridgeStructureGenerator.StructureKind.INTERIOR_PIER)
            .map(BridgeStructureGenerator.StructureStation::geometryDistance)
            .sorted()
            .toList();
        assertTrue(geomDists.size() >= 3, "expected at least 3 piers across ~62 blocks at 15-block spacing");
        for (int i = 1; i < geomDists.size(); i++) {
            double spacingBlocks = (geomDists.get(i) - geomDists.get(i - 1)) / scale;
            assertEquals(15.0, spacingBlocks, 0.25,
                "pier geometryDistance must advance by pierSpacingBlocks * scale, not raw worldStation");
        }
    }

    private static boolean hasSupportColumn(RoadSolidModel solids, int x, int minY) {
        return solids.primitives().stream().anyMatch(primitive ->
            primitive.layer() == RoadSolidLayer.BRIDGE
                && Math.abs(primitive.planPoint().x - x) < 0.5
                && primitive.elevation() == minY
                && "minecraft:stone_bricks".equals(primitive.materialId()));
    }
}
