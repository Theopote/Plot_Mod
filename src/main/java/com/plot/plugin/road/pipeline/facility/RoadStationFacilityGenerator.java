package com.plot.plugin.road.pipeline.facility;

import com.plot.api.geometry.Vec2d;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.road.RoadConstructionType;
import com.plot.plugin.road.RoadDimensionUtils;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.facility.RoadFacilitySide;
import com.plot.plugin.road.model.facility.StationFacilityRun;
import com.plot.plugin.road.model.facility.StationFacilityResolver;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.pipeline.CrossSectionBuildContext;
import com.plot.plugin.road.pipeline.RoadGenerationPipelineContext;
import com.plot.plugin.road.pipeline.StationFacilityBuildContext;
import com.plot.plugin.road.pipeline.construction.RoadConstructionClassifier;
import com.plot.plugin.road.station.OrientedRoadSegment;
import com.plot.plugin.road.pipeline.geometry.PathSegment;
import com.plot.plugin.road.pipeline.geometry.PathSegmentGeometry;
import com.plot.plugin.road.pipeline.profile.BuildHeightProfile;
import com.plot.plugin.road.pipeline.profile.DesignElevationSource;
import com.plot.plugin.road.pipeline.profile.SegmentHeightInfo;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidModel;

import java.util.List;

/**
 * 沿桩号采样放置挡土墙、护栏等附属设施 voxel。
 */
public final class RoadStationFacilityGenerator {

    private static final String DEFAULT_GUARDRAIL_MATERIAL = "minecraft:oak_fence";
    private static final String DEFAULT_RETAINING_WALL_MATERIAL = "minecraft:cobblestone";
    private static final double DEFAULT_RETAINING_WALL_HEIGHT = 2.0;

    private RoadStationFacilityGenerator() {
    }

    public static void generate(RoadGenerationPipelineContext ctx, RoadGenerationPipelineContext.Host host) {
        StationFacilityBuildContext stationContext = ctx.request().stationFacilities();
        if (!stationContext.isActive()) {
            return;
        }

        List<RoadConstructionType> constructionTypes =
            ctx.detection() != null ? ctx.detection().constructionTypes() : null;
        generateAlongStations(
            ctx.solids(),
            ctx.segments(),
            ctx.heightInfos(),
            ctx.request().crossSections(),
            stationContext,
            ctx.pathLength(),
            StationFacilityJunctionTrim.forEdge(
                stationContext.network(),
                stationContext.road(),
                stationContext.network().getEdge(stationContext.edgeId()),
                ctx.request().crossSection(),
                host.config(),
                ctx.unitsPerBlock()),
            ctx.unitsPerBlock(),
            ctx.request().designElevation(),
            ctx.buildProfile(),
            host::resolveBlockId,
            host::snapEndpointElevation,
            constructionTypes,
            ctx.terrain());
    }

    static void generateAlongStations(
            RoadSolidModel solids,
            List<PathSegment> segments,
            List<SegmentHeightInfo> heightInfos,
            CrossSectionBuildContext crossSections,
            Road road,
            OrientedRoadSegment oriented,
            double roadEndStation,
            double edgeLength,
            StationFacilityJunctionTrim.FacilityEndpointTrim trim,
            double unitsPerBlock,
            DesignElevationSource designElevation,
            BuildHeightProfile buildProfile,
            MaterialResolver materialResolver,
            ElevationSnapper elevationSnapper) {
        generateAlongStations(
            solids, segments, heightInfos, crossSections, road, oriented, roadEndStation, edgeLength,
            trim, unitsPerBlock, designElevation, buildProfile, materialResolver, elevationSnapper, null);
    }

    static void generateAlongStations(
            RoadSolidModel solids,
            List<PathSegment> segments,
            List<SegmentHeightInfo> heightInfos,
            CrossSectionBuildContext crossSections,
            Road road,
            OrientedRoadSegment oriented,
            double roadEndStation,
            double edgeLength,
            StationFacilityJunctionTrim.FacilityEndpointTrim trim,
            double unitsPerBlock,
            DesignElevationSource designElevation,
            BuildHeightProfile buildProfile,
            MaterialResolver materialResolver,
            ElevationSnapper elevationSnapper,
            List<RoadConstructionType> constructionTypes) {
        generateAlongStations(
            solids, segments, heightInfos, crossSections,
            new StationFacilityBuildContext(null, road, oriented),
            edgeLength > 0.0 ? edgeLength : roadEndStation,
            trim, unitsPerBlock, designElevation, buildProfile,
            materialResolver, elevationSnapper, constructionTypes, null);
    }

    static void generateAlongStations(
            RoadSolidModel solids,
            List<PathSegment> segments,
            List<SegmentHeightInfo> heightInfos,
            CrossSectionBuildContext crossSections,
            StationFacilityBuildContext stationContext,
            double edgeLength,
            StationFacilityJunctionTrim.FacilityEndpointTrim trim,
            double unitsPerBlock,
            DesignElevationSource designElevation,
            BuildHeightProfile buildProfile,
            MaterialResolver materialResolver,
            ElevationSnapper elevationSnapper,
            List<RoadConstructionType> constructionTypes) {
        generateAlongStations(
            solids, segments, heightInfos, crossSections, stationContext, edgeLength, trim,
            unitsPerBlock, designElevation, buildProfile, materialResolver, elevationSnapper,
            constructionTypes, null);
    }

    static void generateAlongStations(
            RoadSolidModel solids,
            List<PathSegment> segments,
            List<SegmentHeightInfo> heightInfos,
            CrossSectionBuildContext crossSections,
            StationFacilityBuildContext stationContext,
            double edgeLength,
            StationFacilityJunctionTrim.FacilityEndpointTrim trim,
            double unitsPerBlock,
            DesignElevationSource designElevation,
            BuildHeightProfile buildProfile,
            MaterialResolver materialResolver,
            ElevationSnapper elevationSnapper,
            List<RoadConstructionType> constructionTypes,
            TerrainSampler terrain) {
        if (trim == null) {
            trim = StationFacilityJunctionTrim.FacilityEndpointTrim.NONE;
        }
        if (solids == null || segments == null || heightInfos == null || crossSections == null
                || stationContext == null
                || stationContext.road() == null
                || stationContext.oriented() == null) {
            return;
        }
        Road road = stationContext.road();
        OrientedRoadSegment oriented = stationContext.oriented();
        double roadEndStation = stationContext.roadEndStation() > 0.0
            ? stationContext.roadEndStation()
            : edgeLength;

        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        double geometryLocalBase = 0.0;
        for (int i = 0; i < segments.size() && i < heightInfos.size(); i++) {
            PathSegment segment = segments.get(i);
            SegmentHeightInfo info = heightInfos.get(i);
            // 桥/隧/洞门/桥台：跳过护栏与挡土墙，避免穿入净空或与桥护栏重叠。
            RoadConstructionType constructionType =
                RoadConstructionClassifier.constructionTypeAt(constructionTypes, i);
            if (constructionType.isStructure()) {
                geometryLocalBase += segment.distance;
                continue;
            }
            OrientedRoadSegment sliceForNormal = stationContext.sliceContaining(geometryLocalBase);
            boolean forward = sliceForNormal != null ? sliceForNormal.forward() : oriented.forward();
            Vec2d leftNormal = PathSegmentGeometry.chainLeftNormal(segment, forward);
            int samples = Math.max(2, (int) Math.ceil(segment.distance / scale));
            for (int j = 0; j <= samples; j++) {
                double t = (double) j / samples;
                Vec2d center = segment.start.lerp(segment.end, t);
                double geometryLocal = geometryLocalBase + segment.distance * t;
                double worldStation = geometryLocal / scale;
                var resolvedY = DesignElevationSource.resolveTargetElevation(
                    designElevation,
                    buildProfile,
                    info,
                    geometryLocal,
                    t,
                    worldStation);
                if (resolvedY.isEmpty()) {
                    continue;
                }
                int targetY = elevationSnapper.snap(center, resolvedY.getAsInt());
                double chainage = stationContext.chainageAtGeometryLocal(geometryLocal);
                if (!Double.isFinite(chainage)) {
                    continue;
                }
                ResolvedCrossSection crossSection = crossSections.resolve(chainage);
                if (!trim.shouldPlace(geometryLocal, edgeLength)) {
                    continue;
                }
                // LF06: signed integer edge columns (no shared max+0.5 on both sides).
                int leftLat = RoadDimensionUtils.maxLateralOffset(crossSection.carriagewayWidth)
                    + crossSection.outerBandBlockCount();
                int rightLat = RoadDimensionUtils.minLateralOffset(crossSection.carriagewayWidth)
                    - crossSection.outerBandBlockCount();
                placeActiveFacilities(
                    solids,
                    center,
                    leftNormal,
                    targetY,
                    chainage,
                    road,
                    roadEndStation,
                    leftLat * scale,
                    rightLat * scale,
                    materialResolver,
                    terrain);
            }
            geometryLocalBase += segment.distance;
        }
    }

    private static void placeActiveFacilities(
            RoadSolidModel solids,
            Vec2d center,
            Vec2d leftNormal,
            int targetY,
            double chainage,
            Road road,
            double roadEndStation,
            double leftOffset,
            double rightOffset,
            MaterialResolver materialResolver,
            TerrainSampler terrain) {
        for (StationFacilityRun run : StationFacilityResolver.activeAt(road, chainage, roadEndStation)) {
            switch (run.getKind()) {
                case GUARDRAIL -> placeGuardrail(
                    solids, center, leftNormal, targetY, run, leftOffset, rightOffset, materialResolver);
                case RETAINING_WALL -> placeRetainingWall(
                    solids, center, leftNormal, targetY, run, leftOffset, rightOffset, materialResolver, terrain);
                default -> {
                }
            }
        }
    }

    private static void placeGuardrail(
            RoadSolidModel solids,
            Vec2d center,
            Vec2d leftNormal,
            int targetY,
            StationFacilityRun run,
            double leftOffset,
            double rightOffset,
            MaterialResolver materialResolver) {
        String blockId = resolveMaterial(run, DEFAULT_GUARDRAIL_MATERIAL, materialResolver);
        placeOnSides(
            solids,
            center,
            leftNormal,
            targetY + 1,
            run.getSide(),
            leftOffset,
            rightOffset,
            RoadSolidLayer.GUARDRAIL,
            blockId);
    }

    private static void placeRetainingWall(
            RoadSolidModel solids,
            Vec2d center,
            Vec2d leftNormal,
            int targetY,
            StationFacilityRun run,
            double leftOffset,
            double rightOffset,
            MaterialResolver materialResolver,
            TerrainSampler terrain) {
        String blockId = resolveMaterial(run, DEFAULT_RETAINING_WALL_MATERIAL, materialResolver);
        double height = run.getHeight() != null ? run.getHeight() : DEFAULT_RETAINING_WALL_HEIGHT;
        int blockCount = Math.max(1, (int) Math.ceil(height));
        placeRetainingWallSide(solids, center, leftNormal, targetY, run.getSide(),
            leftOffset, rightOffset, blockCount, blockId, terrain);
    }

    private static void placeRetainingWallSide(
            RoadSolidModel solids,
            Vec2d center,
            Vec2d leftNormal,
            int targetY,
            RoadFacilitySide side,
            double leftOffset,
            double rightOffset,
            int blockCount,
            String blockId,
            TerrainSampler terrain) {
        switch (side) {
            case LEFT -> stackRetainingWall(
                solids, center.add(leftNormal.multiply(leftOffset)), targetY, blockCount, blockId, terrain);
            case RIGHT -> stackRetainingWall(
                solids, center.add(leftNormal.multiply(rightOffset)), targetY, blockCount, blockId, terrain);
            case BOTH -> {
                stackRetainingWall(
                    solids, center.add(leftNormal.multiply(leftOffset)), targetY, blockCount, blockId, terrain);
                stackRetainingWall(
                    solids, center.add(leftNormal.multiply(rightOffset)), targetY, blockCount, blockId, terrain);
            }
            default -> {
            }
        }
    }

    /**
     * LF07: sit on terrain when present; never bury below ground or float with a gap above it.
     * Wall tops out at the road edge Y and does not expand earthwork.
     */
    private static void stackRetainingWall(
            RoadSolidModel solids,
            Vec2d planPoint,
            int targetY,
            int blockCount,
            String blockId,
            TerrainSampler terrain) {
        int groundY = terrain != null ? terrain.sampleSurfaceY(planPoint) : targetY - blockCount;
        int topY = targetY;
        // Sit on terrain when present; shorten rather than bury or float.
        int baseY = Math.max(groundY + 1, topY - blockCount + 1);
        if (baseY > topY) {
            return;
        }
        for (int y = baseY; y <= topY; y++) {
            solids.add(planPoint, y, RoadSolidLayer.RETAINING_WALL, blockId);
        }
    }

    private static void placeOnSides(
            RoadSolidModel solids,
            Vec2d center,
            Vec2d leftNormal,
            int elevation,
            RoadFacilitySide side,
            double leftOffset,
            double rightOffset,
            RoadSolidLayer layer,
            String blockId) {
        switch (side) {
            case LEFT -> solids.add(center.add(leftNormal.multiply(leftOffset)), elevation, layer, blockId);
            case RIGHT -> solids.add(center.add(leftNormal.multiply(rightOffset)), elevation, layer, blockId);
            case BOTH -> {
                solids.add(center.add(leftNormal.multiply(leftOffset)), elevation, layer, blockId);
                solids.add(center.add(leftNormal.multiply(rightOffset)), elevation, layer, blockId);
            }
            default -> {
            }
        }
    }

    private static String resolveMaterial(
            StationFacilityRun run,
            String defaultMaterial,
            MaterialResolver materialResolver) {
        String material = run.getMaterial();
        if (material == null || material.isBlank()) {
            material = defaultMaterial;
        }
        return materialResolver.resolve(material);
    }

    @FunctionalInterface
    interface MaterialResolver {
        String resolve(String material);
    }

    @FunctionalInterface
    interface ElevationSnapper {
        int snap(Vec2d center, int targetY);
    }
}
