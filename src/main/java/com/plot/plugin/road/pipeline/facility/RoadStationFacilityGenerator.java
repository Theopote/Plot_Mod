package com.plot.plugin.road.pipeline.facility;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.core.command.BlockRecord;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.road.RoadConstructionType;
import com.plot.plugin.road.RoadDimensionUtils;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.facility.RoadFacilityKind;
import com.plot.plugin.road.model.facility.RoadFacilitySide;
import com.plot.plugin.road.model.facility.StationFacilityRun;
import com.plot.plugin.road.model.facility.StationFacilityResolver;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.pipeline.CrossSectionBuildContext;
import com.plot.plugin.road.pipeline.RoadGenerationPipelineContext;
import com.plot.plugin.road.pipeline.RoadPathStationSampler;
import com.plot.plugin.road.pipeline.StationFacilityBuildContext;
import com.plot.plugin.road.pipeline.construction.RoadConstructionClassifier;
import com.plot.plugin.road.pipeline.corridor.ClearanceCell;
import com.plot.plugin.road.pipeline.corridor.ClearancePurpose;
import com.plot.plugin.road.pipeline.corridor.ColumnKey;
import com.plot.plugin.road.pipeline.corridor.RoadCorridorConstructionMode;
import com.plot.plugin.road.pipeline.corridor.RoadCorridorPlan;
import com.plot.plugin.road.pipeline.corridor.SurfaceCell;
import com.plot.plugin.road.station.OrientedRoadSegment;
import com.plot.plugin.road.pipeline.geometry.PathSegment;
import com.plot.plugin.road.pipeline.profile.BuildHeightProfile;
import com.plot.plugin.road.pipeline.profile.DesignElevationSource;
import com.plot.plugin.road.pipeline.profile.SegmentHeightInfo;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadPlacementRecorder;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidMaterialPriority;
import com.plot.plugin.road.solid.RoadSolidModel;
import com.plot.plugin.road.solid.RoadSolidPrimitive;
import com.plot.plugin.road.solid.RoadVoxelRasterizer;
import net.minecraft.util.math.BlockPos;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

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
        // LFE01: retaining walls only — skip unused index for guardrail-only / no-wall edges.
        StructuralSupportLookup supportLookup = needsRetainingWallSupport(stationContext)
            ? lazySupportLookup(
                ctx.solids(), ctx.result(), host.coordinateTransformer(), host::canvasToBlockPos)
            : null;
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
            ctx.terrain(),
            ctx.corridorPlan(),
            host::canvasToBlockPos,
            supportLookup);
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
            List<RoadConstructionType> constructionTypes,
            TerrainSampler terrain) {
        generateAlongStations(
            solids, segments, heightInfos, crossSections, stationContext, edgeLength, trim,
            unitsPerBlock, designElevation, buildProfile, materialResolver, elevationSnapper,
            constructionTypes, terrain, null, null, null);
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
            TerrainSampler terrain,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver,
            StructuralSupportLookup supportLookup) {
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
        List<Double> mandatoryLocals = facilityMandatoryLocals(
            crossSections, stationContext, road, roadEndStation);

        // LFC03: reuse corridor sampler + mandatory STEP/facility events; gate by local edge
        // clearance instead of rejecting whole structure segments up front.
        RoadPathStationSampler.forEachLocated(
            segments,
            heightInfos,
            oriented.forward(),
            stationContext::chainageAtGeometryLocal,
            unitsPerBlock,
            designElevation,
            buildProfile,
            elevationSnapper::snap,
            trim,
            false,
            mandatoryLocals,
            (center, leftNormal, targetY, chainage, segmentIndex, geometryLocal) -> {
                // Without corridor column modes, keep legacy segment-structure skip as a
                // fail-closed fallback. Production prefers local clearance at the edge.
                if (corridorPlan == null
                        && RoadConstructionClassifier.constructionTypeAt(constructionTypes, segmentIndex)
                            .isStructure()) {
                    return;
                }
                double sectionChainage = crossSections.sectionStationAtGeometryLocal(geometryLocal);
                ResolvedCrossSection crossSection = crossSections.resolve(sectionChainage);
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
                    scale,
                    materialResolver,
                    terrain,
                    corridorPlan,
                    columnResolver,
                    supportLookup);
            });
    }

    private static List<Double> facilityMandatoryLocals(
            CrossSectionBuildContext crossSections,
            StationFacilityBuildContext stationContext,
            Road road,
            double roadEndStation) {
        TreeSet<Double> locals = new TreeSet<>();
        for (Double local : crossSections.mandatoryGeometryLocals()) {
            if (local != null && Double.isFinite(local)) {
                locals.add(local);
            }
        }
        for (StationFacilityRun run : road.getStationFacilities().sortedRuns()) {
            addFacilityStationLocal(locals, stationContext, run.getStartStation());
            double end = run.getEndStation() != null ? run.getEndStation() : roadEndStation;
            addFacilityStationLocal(locals, stationContext, end);
        }
        return List.copyOf(locals);
    }

    private static void addFacilityStationLocal(
            TreeSet<Double> locals,
            StationFacilityBuildContext stationContext,
            double roadStation) {
        if (!Double.isFinite(roadStation)) {
            return;
        }
        for (OrientedRoadSegment slice : stationContext.slices()) {
            slice.geometryLocalAtRoadStation(roadStation).ifPresent(locals::add);
        }
        if (stationContext.oriented() != null) {
            stationContext.oriented().geometryLocalAtRoadStation(roadStation).ifPresent(locals::add);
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
            double scale,
            MaterialResolver materialResolver,
            TerrainSampler terrain,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver,
            StructuralSupportLookup supportLookup) {
        for (StationFacilityRun run : StationFacilityResolver.activeAt(road, chainage, roadEndStation)) {
            switch (run.getKind()) {
                case GUARDRAIL -> placeGuardrail(
                    solids, center, leftNormal, targetY, run, leftOffset, rightOffset, scale,
                    materialResolver, corridorPlan, columnResolver);
                case RETAINING_WALL -> placeRetainingWall(
                    solids, center, leftNormal, targetY, run, leftOffset, rightOffset, scale,
                    materialResolver, terrain, corridorPlan, columnResolver, supportLookup);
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
            double scale,
            MaterialResolver materialResolver,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver) {
        String blockId = resolveMaterial(run, DEFAULT_GUARDRAIL_MATERIAL, materialResolver);
        switch (run.getSide()) {
            case LEFT -> placeGuardrailSide(
                solids, center, leftNormal, leftOffset, scale, targetY, blockId, corridorPlan, columnResolver);
            case RIGHT -> placeGuardrailSide(
                solids, center, leftNormal, rightOffset, scale, targetY, blockId, corridorPlan, columnResolver);
            case BOTH -> {
                placeGuardrailSide(
                    solids, center, leftNormal, leftOffset, scale, targetY, blockId, corridorPlan, columnResolver);
                placeGuardrailSide(
                    solids, center, leftNormal, rightOffset, scale, targetY, blockId, corridorPlan, columnResolver);
            }
            default -> {
            }
        }
    }

    private static void placeGuardrailSide(
            RoadSolidModel solids,
            Vec2d center,
            Vec2d leftNormal,
            double lateralOffset,
            double scale,
            int targetY,
            String blockId,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver) {
        if (corridorPlan == null || columnResolver == null) {
            Vec2d planPoint = center.add(leftNormal.multiply(lateralOffset));
            solids.add(planPoint, targetY + 1, RoadSolidLayer.GUARDRAIL, blockId);
            return;
        }
        // 斜向/弯道外缘单点采样可能偏出 0.5~1 格，依次向路内回探寻找真实路面边缘列。
        double sign = lateralOffset >= 0.0 ? 1.0 : -1.0;
        double[] inwardProbes = {0.0, 0.5, 1.0};
        for (double inward : inwardProbes) {
            double adjusted = lateralOffset - sign * inward * scale;
            if (Math.signum(adjusted) != 0.0 && Math.signum(adjusted) != Math.signum(lateralOffset)) {
                continue;
            }
            Vec2d planPoint = center.add(leftNormal.multiply(adjusted));
            Integer surfaceY = resolveOwnedSurfaceY(planPoint, targetY, corridorPlan, columnResolver);
            if (surfaceY == null) {
                continue;
            }
            if (isProtectedEdge(planPoint, corridorPlan, columnResolver)) {
                return;
            }
            if (!isCorridorOuterBoundary(planPoint, corridorPlan, columnResolver)) {
                continue;
            }
            solids.add(planPoint, surfaceY + 1, RoadSolidLayer.GUARDRAIL, blockId);
            return;
        }
    }

    /** 尖角折转或路口加宽区内，已被路面四面包围的内部格不得放置路侧护栏。 */
    private static boolean isCorridorOuterBoundary(
            Vec2d planPoint,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver) {
        if (corridorPlan == null || columnResolver == null || corridorPlan.surfaceMask() == null) {
            return true;
        }
        BlockPos col = columnResolver.canvasToBlockPos(planPoint);
        int[][] cardinal = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] step : cardinal) {
            if (corridorPlan.surfaceMask().get(new ColumnKey(col.getX() + step[0], col.getZ() + step[1])) == null) {
                return true;
            }
        }
        return false;
    }

    private static void placeRetainingWall(
            RoadSolidModel solids,
            Vec2d center,
            Vec2d leftNormal,
            int targetY,
            StationFacilityRun run,
            double leftOffset,
            double rightOffset,
            double scale,
            MaterialResolver materialResolver,
            TerrainSampler terrain,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver,
            StructuralSupportLookup supportLookup) {
        String blockId = resolveMaterial(run, DEFAULT_RETAINING_WALL_MATERIAL, materialResolver);
        double height = run.getHeight() != null ? run.getHeight() : DEFAULT_RETAINING_WALL_HEIGHT;
        int blockCount = Math.clamp(
            (int) Math.ceil(Double.isFinite(height) ? height : DEFAULT_RETAINING_WALL_HEIGHT),
            1,
            (int) StationFacilityRun.MAX_RETAINING_WALL_HEIGHT);
        placeRetainingWallSide(solids, center, leftNormal, targetY, run.getSide(),
            leftOffset, rightOffset, scale, blockCount, blockId, terrain, corridorPlan, columnResolver,
            supportLookup);
    }

    private static void placeRetainingWallSide(
            RoadSolidModel solids,
            Vec2d center,
            Vec2d leftNormal,
            int targetY,
            RoadFacilitySide side,
            double leftOffset,
            double rightOffset,
            double scale,
            int blockCount,
            String blockId,
            TerrainSampler terrain,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver,
            StructuralSupportLookup supportLookup) {
        switch (side) {
            case LEFT -> placeRetainingWallWithInwardProbe(
                solids, center, leftNormal, leftOffset, scale, targetY, blockCount, blockId,
                terrain, corridorPlan, columnResolver, supportLookup);
            case RIGHT -> placeRetainingWallWithInwardProbe(
                solids, center, leftNormal, rightOffset, scale, targetY, blockCount, blockId,
                terrain, corridorPlan, columnResolver, supportLookup);
            case BOTH -> {
                placeRetainingWallWithInwardProbe(
                    solids, center, leftNormal, leftOffset, scale, targetY, blockCount, blockId,
                    terrain, corridorPlan, columnResolver, supportLookup);
                placeRetainingWallWithInwardProbe(
                    solids, center, leftNormal, rightOffset, scale, targetY, blockCount, blockId,
                    terrain, corridorPlan, columnResolver, supportLookup);
            }
            default -> {
            }
        }
    }

    private static void placeRetainingWallWithInwardProbe(
            RoadSolidModel solids,
            Vec2d center,
            Vec2d leftNormal,
            double lateralOffset,
            double scale,
            int targetY,
            int blockCount,
            String blockId,
            TerrainSampler terrain,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver,
            StructuralSupportLookup supportLookup) {
        if (corridorPlan == null || columnResolver == null) {
            stackRetainingWall(
                solids, center.add(leftNormal.multiply(lateralOffset)), targetY, blockCount, blockId,
                terrain, corridorPlan, columnResolver, supportLookup);
            return;
        }
        double sign = lateralOffset >= 0.0 ? 1.0 : -1.0;
        double[] inwardProbes = {0.0, 0.5, 1.0};
        for (double inward : inwardProbes) {
            double adjusted = lateralOffset - sign * inward * scale;
            if (Math.signum(adjusted) != 0.0 && Math.signum(adjusted) != Math.signum(lateralOffset)) {
                continue;
            }
            Vec2d planPoint = center.add(leftNormal.multiply(adjusted));
            if (isProtectedEdge(planPoint, corridorPlan, columnResolver)) {
                return;
            }
            if (resolveOwnedSurfaceY(planPoint, targetY, corridorPlan, columnResolver) != null) {
                stackRetainingWall(
                    solids, planPoint, targetY, blockCount, blockId,
                    terrain, corridorPlan, columnResolver, supportLookup);
                return;
            }
        }
    }

    /**
     * LFC01/LFC02: wall tops at pavement Y−1; production requires real edge pavement; short walls
     * need structural fill under the wall base, not merely a SurfaceCell.
     */
    static void stackRetainingWall(
            RoadSolidModel solids,
            Vec2d planPoint,
            int targetY,
            int blockCount,
            String blockId,
            TerrainSampler terrain,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver,
            StructuralSupportLookup supportLookup) {
        if (isProtectedEdge(planPoint, corridorPlan, columnResolver)) {
            return;
        }
        Integer surfaceY = resolveOwnedSurfaceY(planPoint, targetY, corridorPlan, columnResolver);
        // LFC02: when corridor authority is present, missing/foreign pavement skips — no targetY fallback.
        if (corridorPlan != null && columnResolver != null && surfaceY == null) {
            return;
        }
        int roadSurfaceY = surfaceY != null ? surfaceY : targetY;
        int topY = roadSurfaceY - 1;
        int groundY = terrain != null ? terrain.sampleSurfaceY(planPoint) : topY - blockCount;
        if (groundY >= roadSurfaceY) {
            return;
        }
        if (topY < groundY + 1) {
            return;
        }
        int desiredBase = topY - blockCount + 1;
        int terrainBase = groundY + 1;
        int baseY;
        if (desiredBase <= terrainBase) {
            baseY = terrainBase;
        } else if (hasEmbankmentSupport(
                planPoint, desiredBase, roadSurfaceY, corridorPlan, columnResolver, supportLookup)) {
            baseY = desiredBase;
        } else {
            return;
        }
        if (baseY > topY) {
            return;
        }
        // LFD03: terrain-sit and embankment paths share the same final support validity check.
        if (!hasValidSupportBelow(
                planPoint, baseY, terrain, corridorPlan, columnResolver, supportLookup)) {
            return;
        }
        for (int y = baseY; y <= topY; y++) {
            solids.add(planPoint, y, RoadSolidLayer.RETAINING_WALL, blockId);
        }
    }

    /** Package-visible for unit tests without a full corridor. */
    static void stackRetainingWall(
            RoadSolidModel solids,
            Vec2d planPoint,
            int targetY,
            int blockCount,
            String blockId,
            TerrainSampler terrain) {
        stackRetainingWall(solids, planPoint, targetY, blockCount, blockId, terrain, null, null, null);
    }

    static void stackRetainingWall(
            RoadSolidModel solids,
            Vec2d planPoint,
            int targetY,
            int blockCount,
            String blockId,
            TerrainSampler terrain,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver) {
        stackRetainingWall(
            solids, planPoint, targetY, blockCount, blockId, terrain, corridorPlan, columnResolver, null);
    }

    /**
     * LFC01: embankment support requires a structural cell under the wall base, not merely pavement.
     */
    private static boolean hasEmbankmentSupport(
            Vec2d planPoint,
            int wallBaseY,
            int roadSurfaceY,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver,
            StructuralSupportLookup supportLookup) {
        if (corridorPlan == null || columnResolver == null || corridorPlan.surfaceMask() == null) {
            return false;
        }
        BlockPos column = columnResolver.canvasToBlockPos(planPoint);
        ColumnKey key = new ColumnKey(column.getX(), column.getZ());
        if (corridorPlan.isSlopeColumnIncomplete(key)) {
            return false;
        }
        SurfaceCell cell = corridorPlan.surfaceMask().get(key);
        if (cell == null || Math.abs(cell.surfaceY() - roadSurfaceY) > 1) {
            return false;
        }
        int supportY = wallBaseY - 1;
        return supportLookup != null && supportLookup.hasSupport(planPoint, supportY);
    }

    /**
     * LFD03: support under {@code baseY} must be effective construction fill or solid natural ground,
     * never water / cleared air / protected structure columns alone.
     */
    private static boolean hasValidSupportBelow(
            Vec2d planPoint,
            int baseY,
            TerrainSampler terrain,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver,
            StructuralSupportLookup supportLookup) {
        int supportY = baseY - 1;
        if (isProtectedEdge(planPoint, corridorPlan, columnResolver)) {
            return false;
        }
        if (terrain != null) {
            var water = terrain.findExposedWaterSurface(planPoint);
            if (water.isPresent() && water.getAsInt() >= supportY) {
                return false;
            }
        }
        if (supportLookup != null && supportLookup.hasSupport(planPoint, supportY)) {
            return true;
        }
        // LFE02: planned clearance / losing fill must not fall back to raw terrain.
        if (supportLookup != null && supportLookup.isCleared(planPoint, supportY)) {
            return false;
        }
        // Natural land: solid terrain top exactly at supportY.
        if (terrain != null && terrain.sampleSurfaceY(planPoint) == supportY) {
            if (columnResolver != null) {
                BlockPos column = columnResolver.canvasToBlockPos(planPoint);
                return terrain.isSolidBlock(column.getX(), supportY, column.getZ());
            }
            return terrain.isSolidBlock(
                (int) Math.round(planPoint.x), supportY, (int) Math.round(planPoint.y));
        }
        // Pure geometry harness without terrain/corridor.
        return terrain == null && corridorPlan == null;
    }

    /** True when this edge has at least one retaining-wall facility run overlapping it. */
    static boolean needsRetainingWallSupport(StationFacilityBuildContext stationContext) {
        if (stationContext == null || stationContext.road() == null) {
            return false;
        }
        if (stationContext.network() != null && stationContext.edgeId() != null) {
            var edge = stationContext.network().getEdge(stationContext.edgeId());
            if (edge != null) {
                return StationFacilityResolver.activeOnEdge(
                        stationContext.network(), stationContext.road(), edge)
                    .stream()
                    .anyMatch(run -> run.getKind() == RoadFacilityKind.RETAINING_WALL);
            }
        }
        double roadEnd = stationContext.roadEndStation();
        double start = stationContext.segmentStartStation();
        double end = stationContext.oriented() != null
            ? stationContext.oriented().endStation()
            : roadEnd;
        return StationFacilityResolver.activeInRange(stationContext.road(), start, end, roadEnd)
            .stream()
            .anyMatch(run -> run.getKind() == RoadFacilityKind.RETAINING_WALL);
    }

    /** LFE01: build the index at most once, and only on the first support query. */
    static StructuralSupportLookup lazySupportLookup(
            RoadSolidModel solids,
            RoadGenerationResult result,
            ICoordinateService coordinates,
            ColumnResolver columnResolver) {
        return new StructuralSupportLookup() {
            private StructuralSupportIndex index;

            private StructuralSupportIndex index() {
                if (index == null) {
                    index = StructuralSupportIndex.build(solids, result, coordinates);
                }
                return index;
            }

            @Override
            public boolean hasSupport(Vec2d planPoint, int elevation) {
                return index().hasSupport(planPoint, elevation, columnResolver);
            }

            @Override
            public boolean isCleared(Vec2d planPoint, int elevation) {
                return index().isCleared(planPoint, elevation, columnResolver);
            }
        };
    }

    private static boolean isFillSupportLayer(RoadSolidLayer layer) {
        return layer == RoadSolidLayer.SUBGRADE
            || layer == RoadSolidLayer.BRIDGE
            || layer == RoadSolidLayer.ROAD
            || layer == RoadSolidLayer.SHOULDER
            || layer == RoadSolidLayer.SIDEWALK
            || layer == RoadSolidLayer.BIKE_LANE
            || layer == RoadSolidLayer.MEDIAN;
    }

    private static boolean isValidSupportMaterial(String materialId) {
        if (materialId == null || materialId.isBlank()) {
            return false;
        }
        String id = materialId;
        int bracket = id.indexOf('[');
        if (bracket >= 0) {
            id = id.substring(0, bracket);
        }
        id = id.toLowerCase(java.util.Locale.ROOT);
        return !(id.equals("minecraft:air")
            || id.equals("minecraft:cave_air")
            || id.equals("minecraft:void_air")
            || id.equals("minecraft:water")
            || id.equals("minecraft:lava")
            || id.equals("minecraft:bubble_column"));
    }

    /** LFD04: pavement must exist and match the current station design elevation. */
    private static Integer resolveOwnedSurfaceY(
            Vec2d planPoint,
            int designY,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver) {
        Integer surfaceY = resolveSurfaceY(planPoint, corridorPlan, columnResolver);
        if (surfaceY == null) {
            return null;
        }
        if (Math.abs(surfaceY - designY) > 1) {
            return null;
        }
        return surfaceY;
    }

    private static Integer resolveSurfaceY(
            Vec2d planPoint,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver) {
        if (corridorPlan == null || columnResolver == null || corridorPlan.surfaceMask() == null) {
            return null;
        }
        BlockPos column = columnResolver.canvasToBlockPos(planPoint);
        SurfaceCell cell = corridorPlan.surfaceMask().get(new ColumnKey(column.getX(), column.getZ()));
        return cell != null ? cell.surfaceY() : null;
    }

    /**
     * LFD01/LFE02: one-shot index of effective structural support cells for a facility pass.
     * Applies the same placement competition as {@link RoadPlacementRecorder} so clearance air
     * can defeat lower-priority fill before support evidence is published.
     */
    static final class StructuralSupportIndex {
        private final Map<BlockPos, String> materials;
        private final Set<BlockPos> cleared;
        private final int primitiveScanCount;

        private StructuralSupportIndex(
                Map<BlockPos, String> materials,
                Set<BlockPos> cleared,
                int primitiveScanCount) {
            this.materials = materials;
            this.cleared = cleared;
            this.primitiveScanCount = primitiveScanCount;
        }

        static StructuralSupportIndex build(
                RoadSolidModel solids,
                RoadGenerationResult result,
                ICoordinateService coordinates) {
            Map<BlockPos, BlockRecord> records = new HashMap<>();
            Map<BlockPos, RoadSolidLayer> layers = new HashMap<>();
            Map<BlockPos, Integer> materialPriorities = new HashMap<>();
            Map<BlockPos, ClearancePurpose> purposes = new HashMap<>();
            int scanned = 0;
            if (result != null && result.placementRecords != null) {
                for (var entry : result.placementRecords.entrySet()) {
                    BlockPos pos = entry.getKey();
                    BlockRecord record = entry.getValue();
                    if (record == null || record.newBlockId == null) {
                        continue;
                    }
                    RoadSolidLayer layer = result.placementLayers != null
                        ? result.placementLayers.get(pos) : null;
                    if (layer == null) {
                        continue;
                    }
                    int materialPriority = result.placementMaterialPriorities != null
                        ? result.placementMaterialPriorities.getOrDefault(
                            pos, RoadSolidMaterialPriority.DEFAULT)
                        : RoadSolidMaterialPriority.DEFAULT;
                    ClearancePurpose purpose = result.placementClearancePurposes != null
                        ? result.placementClearancePurposes.get(pos) : null;
                    RoadPlacementRecorder.recordByLayerPriority(
                        records,
                        layers,
                        materialPriorities,
                        purposes,
                        pos,
                        record.previousBlockId,
                        record.newBlockId,
                        layer,
                        materialPriority,
                        purpose);
                }
            }
            if (solids != null) {
                for (RoadSolidPrimitive primitive : solids.primitives()) {
                    scanned++;
                    if (primitive == null || primitive.materialId() == null || primitive.layer() == null) {
                        continue;
                    }
                    BlockPos pos = coordinates != null
                        ? RoadVoxelRasterizer.toBlockPos(
                            primitive.planPoint(), primitive.elevation(), coordinates)
                        : new BlockPos(
                            (int) Math.round(primitive.planPoint().x),
                            primitive.elevation(),
                            (int) Math.round(primitive.planPoint().y));
                    RoadPlacementRecorder.recordByLayerPriority(
                        records,
                        layers,
                        materialPriorities,
                        purposes,
                        pos,
                        null,
                        primitive.materialId(),
                        primitive.layer(),
                        primitive.materialPriority(),
                        primitive.clearancePurpose());
                }
            }
            Map<BlockPos, String> materials = new HashMap<>();
            Set<BlockPos> cleared = new HashSet<>();
            for (var entry : layers.entrySet()) {
                BlockPos pos = entry.getKey().toImmutable();
                BlockRecord record = records.get(entry.getKey());
                String material = record != null ? record.newBlockId : null;
                if (!isValidSupportMaterial(material)) {
                    cleared.add(pos);
                    continue;
                }
                if (isFillSupportLayer(entry.getValue())) {
                    materials.put(pos, material);
                }
            }
            return new StructuralSupportIndex(
                Map.copyOf(materials), Set.copyOf(cleared), scanned);
        }

        boolean hasSupport(Vec2d planPoint, int elevation, ColumnResolver columnResolver) {
            BlockPos key = supportKey(planPoint, elevation, columnResolver);
            return key != null && materials.containsKey(key);
        }

        boolean isCleared(Vec2d planPoint, int elevation, ColumnResolver columnResolver) {
            BlockPos key = supportKey(planPoint, elevation, columnResolver);
            return key != null && cleared.contains(key);
        }

        private static BlockPos supportKey(
                Vec2d planPoint, int elevation, ColumnResolver columnResolver) {
            if (planPoint == null || columnResolver == null) {
                return null;
            }
            BlockPos column = columnResolver.canvasToBlockPos(planPoint);
            return new BlockPos(column.getX(), elevation, column.getZ());
        }

        int size() {
            return materials.size();
        }

        int clearedSize() {
            return cleared.size();
        }

        int primitiveScanCount() {
            return primitiveScanCount;
        }
    }

    private static boolean isProtectedEdge(
            Vec2d planPoint,
            RoadCorridorPlan corridorPlan,
            ColumnResolver columnResolver) {
        if (corridorPlan == null || columnResolver == null) {
            return false;
        }
        BlockPos column = columnResolver.canvasToBlockPos(planPoint);
        ClearanceCell clearance = corridorPlan.clearanceCell(new ColumnKey(column.getX(), column.getZ()));
        if (clearance == null) {
            return false;
        }
        RoadCorridorConstructionMode mode = clearance.mode();
        return mode == RoadCorridorConstructionMode.BRIDGE
            || mode == RoadCorridorConstructionMode.TUNNEL
            || mode == RoadCorridorConstructionMode.PORTAL
            || mode == RoadCorridorConstructionMode.SHELTER;
    }

    private static void placeOnSides(
            RoadSolidModel solids,
            Vec2d center,
            Vec2d leftNormal,
            RoadFacilitySide side,
            double leftOffset,
            double rightOffset,
            RoadSolidLayer layer,
            String blockId,
            ElevationAtPoint elevationAt) {
        switch (side) {
            case LEFT -> placeOne(solids, center.add(leftNormal.multiply(leftOffset)), layer, blockId, elevationAt);
            case RIGHT -> placeOne(solids, center.add(leftNormal.multiply(rightOffset)), layer, blockId, elevationAt);
            case BOTH -> {
                placeOne(solids, center.add(leftNormal.multiply(leftOffset)), layer, blockId, elevationAt);
                placeOne(solids, center.add(leftNormal.multiply(rightOffset)), layer, blockId, elevationAt);
            }
            default -> {
            }
        }
    }

    private static void placeOne(
            RoadSolidModel solids,
            Vec2d planPoint,
            RoadSolidLayer layer,
            String blockId,
            ElevationAtPoint elevationAt) {
        Integer elevation = elevationAt.apply(planPoint);
        if (elevation == null) {
            return;
        }
        solids.add(planPoint, elevation, layer, blockId);
    }

    private static String resolveMaterial(
            StationFacilityRun run,
            String defaultMaterial,
            MaterialResolver materialResolver) {
        String material = StationFacilityRun.sanitizeMaterial(run.getMaterial());
        if (material == null || material.indexOf(':') <= 0) {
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

    @FunctionalInterface
    interface ColumnResolver {
        BlockPos canvasToBlockPos(Vec2d canvasPos);
    }

    interface StructuralSupportLookup {
        boolean hasSupport(Vec2d planPoint, int elevation);

        /** Planned air/fluid (or other non-support) winner at this cell — do not use raw terrain. */
        default boolean isCleared(Vec2d planPoint, int elevation) {
            return false;
        }
    }

    @FunctionalInterface
    private interface ElevationAtPoint {
        Integer apply(Vec2d planPoint);
    }
}
