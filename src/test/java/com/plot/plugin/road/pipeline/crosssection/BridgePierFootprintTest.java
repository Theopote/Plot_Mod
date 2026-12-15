package com.plot.plugin.road.pipeline.crosssection;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadConstructionType;
import com.plot.plugin.road.model.section.BridgePierStyle;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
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

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BridgePierFootprintTest {

    private static final BridgeStructureGenerator.Host HOST = new BridgeStructureGenerator.Host() {
        @Override
        public String resolveBlockId(String material) {
            return material != null && !material.isBlank() ? material : "minecraft:stone";
        }

        @Override
        public int snapEndpointElevation(Vec2d center, int targetY) {
            return targetY;
        }
    };

    @Test
    void singlePierDiameterThreeSpansThreeLateralColumns() {
        Set<Long> laterals = generateInteriorLaterals(BridgePierStyle.SINGLE, 3, 1, 7);
        assertEquals(Set.of(-10L, 0L, 10L), laterals);
    }

    @Test
    void singlePierDiameterTwoHasAlongRoadThickness() {
        // 圆柱直径 2：沿路也应有厚度，不能只是横向一片。
        Set<Long> along = generateInteriorAlongRoad(BridgePierStyle.SINGLE, 2, 1, 7);
        assertTrue(along.size() >= 2, "cylindrical pier must span multiple stations along the road");
    }

    @Test
    void doublePierIsSymmetricAboutCenterline() {
        // 偏移=柱间空隙 3、直径 1 → 柱心在 ±2（中间空隙恰 3 格）
        Set<Long> laterals = generateInteriorLaterals(BridgePierStyle.DOUBLE, 1, 3, 7);
        assertEquals(Set.of(-20L, 20L), laterals);
    }

    @Test
    void doublePiersKeepAnEmptyBlockBetweenRoundedShafts() {
        for (int angle : List.of(0, 15, 30, 45, 60, 75, 135)) {
            double dx = Math.cos(Math.toRadians(angle)), dz = Math.sin(Math.toRadians(angle));
            for (int diameter : List.of(1, 2, 3)) {
                var center = new Vec2d(10.49, 0.49);
                var half = new Vec2d(10 * dx, 10 * dz);
                var segment = new PathSegment(center.add(half.multiply(-1)), center.add(half));
                var solids = generateInteriorSolids(BridgePierStyle.DOUBLE, diameter, 1, 2 * diameter + 1, segment);
                var shafts = solids.primitives().stream()
                    .filter(p -> p.elevation() == 55 && p.layer() == RoadSolidLayer.BRIDGE)
                    .map(p -> p.planPoint())
                    .filter(p -> Math.abs((p.x - center.x) * dx + (p.y - center.y) * dz) < 3)
                    .collect(Collectors.partitioningBy(p -> (p.y - center.y) * dx > (p.x - center.x) * dz));
                String label = "angle=" + angle + ", diameter=" + diameter;
                assertTrue(shafts.values().stream().noneMatch(List::isEmpty), label);
                for (var a : shafts.get(true)) {
                    for (var b : shafts.get(false)) {
                        assertTrue(Math.abs(Math.round(a.x) - Math.round(b.x)) >= 2
                            || Math.abs(Math.round(a.y) - Math.round(b.y)) >= 2, label);
                    }
                }
            }
        }
    }

    private static Set<Long> generateInteriorLaterals(
            BridgePierStyle style,
            int diameter,
            int offset,
            int roadWidth) {
        RoadSolidModel solids = generateInteriorSolids(style, diameter, offset, roadWidth);
        Set<Long> laterals = solids.primitives().stream()
            .filter(primitive -> primitive.layer() == RoadSolidLayer.BRIDGE)
            .filter(primitive -> primitive.elevation() >= 51 && primitive.elevation() <= 62)
            .filter(primitive -> Math.abs(primitive.planPoint().x - 10.0) < 1.0)
            .map(primitive -> Math.round(primitive.planPoint().y * 10.0))
            .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
        assertTrue(laterals.size() >= 1);
        return laterals;
    }

    private static Set<Long> generateInteriorAlongRoad(
            BridgePierStyle style,
            int diameter,
            int offset,
            int roadWidth) {
        RoadSolidModel solids = generateInteriorSolids(style, diameter, offset, roadWidth);
        return solids.primitives().stream()
            .filter(primitive -> primitive.layer() == RoadSolidLayer.BRIDGE)
            .filter(primitive -> primitive.elevation() >= 51 && primitive.elevation() <= 62)
            .filter(primitive -> Math.abs(primitive.planPoint().y) < 1.5)
            .map(primitive -> Math.round(primitive.planPoint().x))
            .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
    }

    private static RoadSolidModel generateInteriorSolids(
            BridgePierStyle style,
            int diameter,
            int offset,
            int roadWidth) {
        return generateInteriorSolids(style, diameter, offset, roadWidth,
            new PathSegment(new Vec2d(0, 0), new Vec2d(20, 0)));
    }

    private static RoadSolidModel generateInteriorSolids(
            BridgePierStyle style, int diameter, int offset, int roadWidth, PathSegment segment) {
        RoadSolidModel solids = new RoadSolidModel();
        List<PathSegment> segments = List.of(segment);
        List<SegmentHeightInfo> heightInfos = List.of(
            new SegmentHeightInfo(segments.getFirst(), 50, 50, 69, 69, 64, 64, 64, 64, 20.0));
        WaterCrossing bridge = new WaterCrossing(
            0.0, 5.0, 15.0, 20.0,
            8.0, 12.0, 10.0, 10.0, 14.0,
            68, 68, 69, WaterCrossingStrategy.BRIDGE);
        RoadSystemConfig config = new RoadSystemConfig("pier-footprint");
        config.setRoadWidth(roadWidth);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        ResolvedCrossSection section = ResolvedCrossSection.fromConfig(config);

        BridgeStructureGenerator.generate(
            HOST,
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
            style,
            diameter,
            offset);
        return solids;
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
}
