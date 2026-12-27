package com.plot.plugin.road.pipeline.crosssection;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.RoadConstructionType;
import com.plot.plugin.road.RoadDimensionUtils;
import com.plot.plugin.road.RoadParameterLimits;
import com.plot.plugin.road.geometry.RoadCorridorWidth;
import com.plot.plugin.road.model.section.BridgePierStyle;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.pipeline.CrossSectionBuildContext;
import com.plot.plugin.road.pipeline.construction.RoadConstructionClassifier;
import com.plot.plugin.road.pipeline.construction.WaterCrossingConstructionResolver;
import com.plot.plugin.road.pipeline.corridor.GradeSeparationBuildContext;
import com.plot.plugin.road.pipeline.geometry.PathSegment;
import com.plot.plugin.road.pipeline.geometry.PathSegmentGeometry;
import com.plot.plugin.road.pipeline.profile.BuildHeightProfile;
import com.plot.plugin.road.pipeline.profile.DesignElevationSource;
import com.plot.plugin.road.pipeline.profile.SegmentHeightInfo;
import com.plot.plugin.road.pipeline.profile.environment.WaterCrossing;
import com.plot.plugin.road.pipeline.profile.environment.WaterCrossingStrategy;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidModel;
import com.plot.core.terrain.TerrainSampler;

import net.minecraft.util.math.BlockPos;

import java.util.*;

/**
 * Generates bridge substructures: interior piers with caps and abutments at crossing boundaries.
 */
public final class BridgeStructureGenerator {

    private static final double EPSILON = 1e-6;
    /** Interior pier spacing in world/block stations (not canvas geometry units). */
    static final double DEFAULT_PIER_SPACING_BLOCKS =
        RoadParameterLimits.DEFAULT_BRIDGE_PIER_SPACING_BLOCKS;
    /** Abutment wall depth along the road axis, in world blocks. */
    private static final int ABUTMENT_THICKNESS_BLOCKS = 2;
    static final String PIER_MATERIAL = ResolvedBridgeStructure.DEFAULT_PIER_MATERIAL;
    static final String DECK_SLAB_MATERIAL = "minecraft:stone";

    private BridgeStructureGenerator() {
    }

    enum StructureKind {
        INTERIOR_PIER,
        ABUTMENT
    }

    record StructureStation(
            double worldStation,
            double geometryDistance,
            StructureKind kind,
            int landwardSign,
            boolean heavyPier) {
    }

    public record StationLocation(
            int segmentIndex,
            double t,
            double geometryLocal,
            double segmentStartGeometry) {
    }

    interface Host {
        String resolveBlockId(String material);

        int snapEndpointElevation(Vec2d center, int targetY);

        default boolean allowsStructureAt(Vec2d center) {
            return true;
        }
    }

    static void generate(
            Host host,
            RoadSolidModel solids,
            List<RoadConstructionType> constructionTypes,
            List<PathSegment> segments,
            List<SegmentHeightInfo> heightInfos,
            CrossSectionBuildContext crossSections,
            TerrainSampler terrain,
            double unitsPerBlock,
            DesignElevationSource designElevation,
            BuildHeightProfile buildProfile,
            List<WaterCrossing> profileWaterCrossings) {
        generate(
            host,
            solids,
            constructionTypes,
            segments,
            heightInfos,
            crossSections,
            terrain,
            unitsPerBlock,
            designElevation,
            buildProfile,
            profileWaterCrossings,
            GradeSeparationBuildContext.NONE,
            DEFAULT_PIER_SPACING_BLOCKS,
            PIER_MATERIAL,
            BridgePierStyle.SINGLE,
            RoadParameterLimits.DEFAULT_BRIDGE_PIER_DIAMETER_BLOCKS,
            RoadParameterLimits.DEFAULT_BRIDGE_PIER_OFFSET_BLOCKS);
    }

    static void generate(
            Host host,
            RoadSolidModel solids,
            List<RoadConstructionType> constructionTypes,
            List<PathSegment> segments,
            List<SegmentHeightInfo> heightInfos,
            CrossSectionBuildContext crossSections,
            TerrainSampler terrain,
            double unitsPerBlock,
            DesignElevationSource designElevation,
            BuildHeightProfile buildProfile,
            List<WaterCrossing> profileWaterCrossings,
            GradeSeparationBuildContext gradeSeparation,
            double pierSpacingBlocks,
            String pierMaterial) {
        generate(
            host,
            solids,
            constructionTypes,
            segments,
            heightInfos,
            crossSections,
            terrain,
            unitsPerBlock,
            designElevation,
            buildProfile,
            profileWaterCrossings,
            gradeSeparation,
            pierSpacingBlocks,
            pierMaterial,
            BridgePierStyle.SINGLE,
            RoadParameterLimits.DEFAULT_BRIDGE_PIER_DIAMETER_BLOCKS,
            RoadParameterLimits.DEFAULT_BRIDGE_PIER_OFFSET_BLOCKS);
    }

    static void generate(
            Host host,
            RoadSolidModel solids,
            List<RoadConstructionType> constructionTypes,
            List<PathSegment> segments,
            List<SegmentHeightInfo> heightInfos,
            CrossSectionBuildContext crossSections,
            TerrainSampler terrain,
            double unitsPerBlock,
            DesignElevationSource designElevation,
            BuildHeightProfile buildProfile,
            List<WaterCrossing> profileWaterCrossings,
            GradeSeparationBuildContext gradeSeparation,
            double pierSpacingBlocks,
            String pierMaterial,
            BridgePierStyle pierStyle) {
        generate(
            host,
            solids,
            constructionTypes,
            segments,
            heightInfos,
            crossSections,
            terrain,
            unitsPerBlock,
            designElevation,
            buildProfile,
            profileWaterCrossings,
            gradeSeparation,
            pierSpacingBlocks,
            pierMaterial,
            pierStyle,
            RoadParameterLimits.DEFAULT_BRIDGE_PIER_DIAMETER_BLOCKS,
            RoadParameterLimits.DEFAULT_BRIDGE_PIER_OFFSET_BLOCKS);
    }

    static void generate(
            Host host,
            RoadSolidModel solids,
            List<RoadConstructionType> constructionTypes,
            List<PathSegment> segments,
            List<SegmentHeightInfo> heightInfos,
            CrossSectionBuildContext crossSections,
            TerrainSampler terrain,
            double unitsPerBlock,
            DesignElevationSource designElevation,
            BuildHeightProfile buildProfile,
            List<WaterCrossing> profileWaterCrossings,
            GradeSeparationBuildContext gradeSeparation,
            double pierSpacingBlocks,
            String pierMaterial,
            BridgePierStyle pierStyle,
            int pierDiameterBlocks,
            int pierOffsetBlocks) {
        if (constructionTypes.stream().noneMatch(RoadConstructionType::isBridgeFamily)) {
            return;
        }
        if (gradeSeparation == null) {
            gradeSeparation = GradeSeparationBuildContext.NONE;
        }
        BridgePierStyle style = pierStyle != null ? pierStyle : BridgePierStyle.SINGLE;
        double spacing = RoadParameterLimits.clampBridgePierSpacingBlocks(
            pierSpacingBlocks > EPSILON ? pierSpacingBlocks : DEFAULT_PIER_SPACING_BLOCKS);
        String pierMaterialId = pierMaterial == null || pierMaterial.isBlank() ? PIER_MATERIAL : pierMaterial;
        String pierBlockId = host.resolveBlockId(pierMaterialId);
        String deckSlabBlockId = host.resolveBlockId(DECK_SLAB_MATERIAL);
        double scale = unitsPerBlock > EPSILON ? unitsPerBlock : 1.0;
        List<StructureStation> planned = planStructureStations(
            constructionTypes,
            segments,
            heightInfos,
            crossSections,
            unitsPerBlock,
            profileWaterCrossings,
            spacing);
        for (StructureStation station : planned) {
            StationLocation location = locateStationOnPath(segments, scale, station.geometryDistance());
            if (location == null) {
                continue;
            }
            placeStructure(
                host,
                solids,
                segments,
                heightInfos,
                crossSections,
                terrain,
                unitsPerBlock,
                designElevation,
                buildProfile,
                pierBlockId,
                deckSlabBlockId,
                location,
                station.kind(),
                station.landwardSign(),
                station.heavyPier(),
                gradeSeparation,
                style,
                pierDiameterBlocks,
                pierOffsetBlocks);
        }
    }

    static List<StructureStation> planStructureStations(
            List<RoadConstructionType> constructionTypes,
            List<PathSegment> segments,
            List<SegmentHeightInfo> heightInfos,
            CrossSectionBuildContext crossSections,
            double unitsPerBlock,
            List<WaterCrossing> profileWaterCrossings) {
        return planStructureStations(
            constructionTypes,
            segments,
            heightInfos,
            crossSections,
            unitsPerBlock,
            profileWaterCrossings,
            DEFAULT_PIER_SPACING_BLOCKS);
    }

    static List<StructureStation> planStructureStations(
            List<RoadConstructionType> constructionTypes,
            List<PathSegment> segments,
            List<SegmentHeightInfo> heightInfos,
            CrossSectionBuildContext crossSections,
            double unitsPerBlock,
            List<WaterCrossing> profileWaterCrossings,
            double pierSpacingBlocks) {
        double scale = unitsPerBlock > EPSILON ? unitsPerBlock : 1.0;
        double spacing = RoadParameterLimits.clampBridgePierSpacingBlocks(
            pierSpacingBlocks > EPSILON ? pierSpacingBlocks : DEFAULT_PIER_SPACING_BLOCKS);
        Set<String> dedupe = new LinkedHashSet<>();
        List<StructureStation> stations = new ArrayList<>();
        appendAbutmentStations(stations, dedupe, profileWaterCrossings, crossSections, scale, spacing);
        appendInteriorPierStations(
            stations,
            dedupe,
            constructionTypes,
            segments,
            crossSections,
            unitsPerBlock,
            profileWaterCrossings,
            spacing);
        stations.sort(Comparator.comparingDouble(StructureStation::worldStation));
        return List.copyOf(stations);
    }

    private static void appendAbutmentStations(
            List<StructureStation> stations,
            Set<String> dedupe,
            List<WaterCrossing> profileWaterCrossings,
            CrossSectionBuildContext crossSections,
            double scale,
            double pierSpacingBlocks) {
        if (profileWaterCrossings == null || profileWaterCrossings.isEmpty()) {
            return;
        }
        List<WaterCrossing> bridges = new ArrayList<>();
        for (WaterCrossing crossing : profileWaterCrossings) {
            if (crossing.strategy() == WaterCrossingStrategy.BRIDGE
                    || crossing.strategy() == WaterCrossingStrategy.LONG_BRIDGE) {
                bridges.add(crossing);
            }
        }
        bridges.sort(Comparator.comparingDouble(WaterCrossing::crossingStartStation));
        double minIslandGap = Math.max(4.0, pierSpacingBlocks * 0.5);
        for (int i = 0; i < bridges.size(); i++) {
            WaterCrossing crossing = bridges.get(i);
            boolean mergeWithPrev = i > 0
                && (crossing.crossingStartStation() - bridges.get(i - 1).crossingEndStation()) < minIslandGap;
            boolean mergeWithNext = i + 1 < bridges.size()
                && (bridges.get(i + 1).crossingStartStation() - crossing.crossingEndStation()) < minIslandGap;
            if (!mergeWithPrev) {
                addAbutmentStation(
                    stations, dedupe, crossing.crossingStartStation(), crossSections, scale, -1);
            }
            if (!mergeWithNext) {
                addAbutmentStation(
                    stations, dedupe, crossing.crossingEndStation(), crossSections, scale, 1);
            }
        }
    }

    private static void addAbutmentStation(
            List<StructureStation> stations,
            Set<String> dedupe,
            double worldStation,
            CrossSectionBuildContext crossSections,
            double scale,
            int landwardSign) {
        double geometryDistance = geometryDistanceAtWorldStation(worldStation, crossSections, scale);
        String key = stationKey(worldStation, StructureKind.ABUTMENT) + "@" + landwardSign;
        if (dedupe.add(key)) {
            stations.add(new StructureStation(
                worldStation, geometryDistance, StructureKind.ABUTMENT, landwardSign, false));
        }
    }

    private static void appendInteriorPierStations(
            List<StructureStation> stations,
            Set<String> dedupe,
            List<RoadConstructionType> constructionTypes,
            List<PathSegment> segments,
            CrossSectionBuildContext crossSections,
            double unitsPerBlock,
            List<WaterCrossing> profileWaterCrossings,
            double pierSpacingBlocks) {
        if (profileWaterCrossings != null && !profileWaterCrossings.isEmpty()) {
            for (WaterCrossing crossing : profileWaterCrossings) {
                if (crossing.strategy() == WaterCrossingStrategy.BRIDGE
                        || crossing.strategy() == WaterCrossingStrategy.LONG_BRIDGE) {
                    appendPiersForCrossingSpan(
                        stations,
                        dedupe,
                        crossing,
                        crossSections,
                        unitsPerBlock,
                        pierSpacingBlocks);
                }
            }
        }
        appendPiersAlongBridgeSegments(
            stations,
            dedupe,
            constructionTypes,
            segments,
            crossSections,
            unitsPerBlock,
            profileWaterCrossings,
            pierSpacingBlocks);
    }

    private static void appendPiersForCrossingSpan(
            List<StructureStation> stations,
            Set<String> dedupe,
            WaterCrossing crossing,
            CrossSectionBuildContext crossSections,
            double unitsPerBlock,
            double pierSpacingBlocks) {
        double scale = unitsPerBlock > EPSILON ? unitsPerBlock : 1.0;
        double desiredSpacingBlocks = WaterCrossingConstructionResolver.bridgePillarSpacingBlocks(
            List.of(crossing),
            crossing.crossingStartStation() + 1.0,
            pierSpacingBlocks);
        double spanBlocks = crossing.crossingEndStation() - crossing.crossingStartStation();
        if (spanBlocks <= desiredSpacingBlocks + EPSILON) {
            return;
        }
        int bayCount = Math.max(1, (int) Math.round(spanBlocks / desiredSpacingBlocks));
        double actualSpacing = spanBlocks / bayCount;
        for (int bay = 1; bay < bayCount; bay++) {
            double worldStation = crossing.crossingStartStation() + bay * actualSpacing;
            if (isNearAbutment(stations, worldStation, pierSpacingBlocks)) {
                continue;
            }
            boolean heavyPier = crossing.strategy() == WaterCrossingStrategy.LONG_BRIDGE;
            addPierStation(stations, dedupe, worldStation, crossSections, scale, heavyPier);
        }
    }

    private static void appendPiersAlongBridgeSegments(
            List<StructureStation> stations,
            Set<String> dedupe,
            List<RoadConstructionType> constructionTypes,
            List<PathSegment> segments,
            CrossSectionBuildContext crossSections,
            double unitsPerBlock,
            List<WaterCrossing> profileWaterCrossings,
            double pierSpacingBlocks) {
        double scale = unitsPerBlock > EPSILON ? unitsPerBlock : 1.0;
        double defaultSpacingGeometry = pierSpacingBlocks * scale;
        double accumulated = 0.0;
        double pillarSpacing = defaultSpacingGeometry;
        double pillarChainage = 0.0;
        boolean inBridgeRun = false;
        for (int i = 0; i < segments.size(); i++) {
            PathSegment segment = segments.get(i);
            if (!RoadConstructionClassifier.constructionTypeAt(constructionTypes, i).isBridgeFamily()) {
                inBridgeRun = false;
                accumulated += segment.distance;
                continue;
            }
            double segmentEnd = accumulated + segment.distance;
            double chainageA = crossSections.chainageAtGeometryLocal(accumulated);
            double chainageB = crossSections.chainageAtGeometryLocal(segmentEnd);
            boolean forward = chainageB >= chainageA - EPSILON;
            double minChainage = Math.min(chainageA, chainageB);
            double maxChainage = Math.max(chainageA, chainageB);
            if (!inBridgeRun) {
                pillarSpacing = defaultSpacingGeometry;
                pillarChainage = forward
                    ? Math.ceil((minChainage - EPSILON) / pillarSpacing) * pillarSpacing
                    : Math.floor((maxChainage + EPSILON) / pillarSpacing) * pillarSpacing;
                inBridgeRun = true;
            }
            while (forward
                    ? pillarChainage <= maxChainage + EPSILON
                    : pillarChainage >= minChainage - EPSILON) {
                if (pillarChainage >= minChainage - EPSILON && pillarChainage <= maxChainage + EPSILON) {
                    // 直接在当前边段 [accumulated, segmentEnd] 内线性插值，避免多边道路无变量横断面时
                    // orientedSegment()==null 导致把全局桩号误当成边内几何距离而全部堆叠在边末。
                    double segChainageSpan = Math.abs(chainageB - chainageA);
                    double frac = segChainageSpan > EPSILON
                        ? Math.clamp(Math.abs(pillarChainage - chainageA) / segChainageSpan, 0.0, 1.0)
                        : 0.0;
                    double geometryDistance = accumulated + frac * segment.distance;
                    double worldStation = geometryDistance / scale;
                    // 水域跨越区间已由 appendPiersForCrossingSpan（或涵洞/路堤策略）单独处理；
                    // 非水域山谷/高架桥梁按用户设定的 pierSpacingBlocks 正常布墩，且与已有桥台/桥墩保持最小净距防粘连。
                    if (!isInsideAnyWaterCrossing(profileWaterCrossings, worldStation)
                            && !isNearAbutment(stations, worldStation, pierSpacingBlocks)
                            && !isNearExistingPier(stations, worldStation, pierSpacingBlocks)) {
                        double desiredSpacingBlocks = WaterCrossingConstructionResolver.bridgePillarSpacingBlocks(
                            profileWaterCrossings,
                            worldStation,
                            pierSpacingBlocks);
                        pillarSpacing = Math.max(scale, desiredSpacingBlocks * scale);
                        addPierStation(stations, dedupe, worldStation, crossSections, scale, false);
                    }
                }
                pillarChainage += forward ? pillarSpacing : -pillarSpacing;
            }
            accumulated = segmentEnd;
        }
    }

    private static boolean isInsideAnyWaterCrossing(
            List<WaterCrossing> profileWaterCrossings,
            double worldStation) {
        if (profileWaterCrossings == null || profileWaterCrossings.isEmpty()) {
            return false;
        }
        for (WaterCrossing crossing : profileWaterCrossings) {
            if (crossing == null) {
                continue;
            }
            if (worldStation + EPSILON >= crossing.crossingStartStation()
                    && worldStation - EPSILON <= crossing.crossingEndStation()) {
                return true;
            }
        }
        return false;
    }

    private static void addPierStation(
            List<StructureStation> stations,
            Set<String> dedupe,
            double worldStation,
            CrossSectionBuildContext crossSections,
            double scale,
            boolean heavyPier) {
        double geometryDistance = geometryDistanceAtWorldStation(worldStation, crossSections, scale);
        String key = stationKey(worldStation, StructureKind.INTERIOR_PIER)
            + (heavyPier ? "#heavy" : "");
        if (dedupe.add(key)) {
            stations.add(new StructureStation(
                worldStation, geometryDistance, StructureKind.INTERIOR_PIER, 0, heavyPier));
        }
    }

    private static boolean isNearAbutment(
            List<StructureStation> stations,
            double worldStation,
            double pierSpacingBlocks) {
        double minClear = Math.max(2.5, pierSpacingBlocks * 0.35);
        for (StructureStation station : stations) {
            if (station.kind() == StructureKind.ABUTMENT
                    && Math.abs(station.worldStation() - worldStation) < minClear - EPSILON) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNearExistingPier(
            List<StructureStation> stations,
            double worldStation,
            double pierSpacingBlocks) {
        double minClear = Math.max(3.0, pierSpacingBlocks * 0.45);
        for (StructureStation station : stations) {
            if (station.kind() == StructureKind.INTERIOR_PIER
                    && Math.abs(station.worldStation() - worldStation) < minClear - EPSILON) {
                return true;
            }
        }
        return false;
    }

    private static void placeStructure(
            Host host,
            RoadSolidModel solids,
            List<PathSegment> segments,
            List<SegmentHeightInfo> heightInfos,
            CrossSectionBuildContext crossSections,
            TerrainSampler terrain,
            double unitsPerBlock,
            DesignElevationSource designElevation,
            BuildHeightProfile buildProfile,
            String pierBlockId,
            String deckSlabBlockId,
            StationLocation location,
            StructureKind kind,
            int landwardSign,
            boolean heavyPier,
            GradeSeparationBuildContext gradeSeparation,
            BridgePierStyle pierStyle,
            int pierDiameterBlocks,
            int pierOffsetBlocks) {
        PathSegment segment = segments.get(location.segmentIndex());
        SegmentHeightInfo info = heightInfos.get(location.segmentIndex());
        var resolvedY = DesignElevationSource.resolveTargetElevation(
            designElevation,
            buildProfile,
            info,
            location.geometryLocal(),
            location.t(),
            location.geometryLocal() / Math.max(unitsPerBlock, EPSILON));
        if (resolvedY.isEmpty()) {
            return;
        }
        Vec2d center = segment.start.lerp(segment.end, location.t());
        if (!host.allowsStructureAt(center)) {
            return;
        }
        int deckY = host.snapEndpointElevation(center, resolvedY.getAsInt());
        Vec2d leftNormal = PathSegmentGeometry.chainLeftNormal(
            segment,
            crossSections.samplingOriented().forward());
        double chainage = crossSections.sectionStationAtGeometryLocal(location.geometryLocal());
        ResolvedCrossSection crossSection = crossSections.resolve(chainage);
        if (kind == StructureKind.ABUTMENT) {
            placeAbutment(
                solids,
                segment,
                center,
                leftNormal,
                deckY,
                terrain,
                pierBlockId,
                deckSlabBlockId,
                crossSection,
                unitsPerBlock,
                landwardSign,
                gradeSeparation);
        } else {
            placeInteriorPier(
                solids,
                segment,
                center,
                leftNormal,
                deckY,
                terrain,
                pierBlockId,
                deckSlabBlockId,
                crossSection,
                unitsPerBlock,
                heavyPier,
                gradeSeparation,
                pierStyle,
                pierDiameterBlocks,
                pierOffsetBlocks);
        }
    }

    private static void placeAbutment(
            RoadSolidModel solids,
            PathSegment segment,
            Vec2d center,
            Vec2d leftNormal,
            int deckY,
            TerrainSampler terrain,
            String pierBlockId,
            String deckSlabBlockId,
            ResolvedCrossSection crossSection,
            double unitsPerBlock,
            int landwardSign,
            GradeSeparationBuildContext gradeSeparation) {
        int widthBlocks = Math.max(3, RoadCorridorWidth.bridgeDeckWidthBlocks(crossSection));
        Vec2d forward = segmentForward(segment);
        double scale = unitsPerBlock > EPSILON ? unitsPerBlock : 1.0;
        int stepSign = landwardSign < 0 ? -1 : 1;
        for (int step = 0; step < ABUTMENT_THICKNESS_BLOCKS; step++) {
            Vec2d wallCenter = center.add(forward.multiply(stepSign * step * scale));
            fillVerticalStrip(
                solids, wallCenter, leftNormal, widthBlocks, deckY, terrain, pierBlockId, unitsPerBlock,
                gradeSeparation);
            placeDeckSlab(
                solids, wallCenter, leftNormal, widthBlocks, deckY - 1, deckSlabBlockId, unitsPerBlock, gradeSeparation);
        }
    }

    private static void placeInteriorPier(
            RoadSolidModel solids,
            PathSegment segment,
            Vec2d center,
            Vec2d leftNormal,
            int deckY,
            TerrainSampler terrain,
            String pierBlockId,
            String deckSlabBlockId,
            ResolvedCrossSection crossSection,
            double unitsPerBlock,
            boolean heavyPier,
            GradeSeparationBuildContext gradeSeparation,
            BridgePierStyle pierStyle,
            int pierDiameterBlocks,
            int pierOffsetBlocks) {
        int deckWidthBlocks = Math.max(1, RoadCorridorWidth.bridgeDeckWidthBlocks(crossSection));
        BridgePierStyle style = pierStyle != null ? pierStyle : BridgePierStyle.SINGLE;
        if (!RoadParameterLimits.allowsDoublePier(deckWidthBlocks)) {
            style = BridgePierStyle.SINGLE;
        }
        int diameter;
        int offset = 0;
        if (style == BridgePierStyle.DOUBLE) {
            // pierOffsetBlocks = 柱间空隙格数（UI「双柱偏移」），按实际桥面总宽约束，避免含非机动车道/人行道的宽桥被误压缩成连柱
            offset = RoadParameterLimits.clampBridgePierOffsetBlocks(deckWidthBlocks, pierOffsetBlocks);
            diameter = RoadParameterLimits.clampBridgePierDiameterBlocks(
                deckWidthBlocks, pierDiameterBlocks, BridgePierStyle.DOUBLE, offset);
            offset = RoadParameterLimits.clampBridgePierOffsetBlocks(
                deckWidthBlocks, diameter, offset);
            diameter = RoadParameterLimits.clampBridgePierDiameterBlocks(
                deckWidthBlocks, diameter, BridgePierStyle.DOUBLE, offset);
        } else {
            diameter = RoadParameterLimits.clampBridgePierDiameterBlocks(
                deckWidthBlocks, pierDiameterBlocks, BridgePierStyle.SINGLE);
        }
        double scale = unitsPerBlock > EPSILON ? unitsPerBlock : 1.0;
        Vec2d normal = leftNormal.lengthSquared() > EPSILON
            ? leftNormal.normalize()
            : new Vec2d(0, 1);
        Vec2d forward = segmentForward(segment);
        int[][] disk = RoadDimensionUtils.pierCylinderDiskOffsets(diameter);
        Set<Vec2d> footprint = null;
        if (style == BridgePierStyle.DOUBLE) {
            int[] centers = RoadDimensionUtils.doublePierCenters(offset, diameter);
            double minLatBound = RoadDimensionUtils.minLateralOffset(deckWidthBlocks) - 1.0;
            double maxLatBound = RoadDimensionUtils.maxLateralOffset(deckWidthBlocks) + 1.0;
            double halfDisk = Math.max(0.0, (diameter - 1) * 0.5);
            // Check the rounded world columns, including the extra row on heavy piers.
            // Half a block per side suffices even on a 45-degree diagonal, while staying inside the deck envelope.
            double spread = 0;
            while (spread <= 0.5 + EPSILON) {
                double leftCenter = centers[0] - spread;
                double rightCenter = centers[1] + spread;
                if (leftCenter - halfDisk < minLatBound - EPSILON
                        || rightCenter + halfDisk > maxLatBound + EPSILON) {
                    break;
                }
                Set<Vec2d> leftDisk = pierDisk(center, normal, forward, scale, leftCenter, disk, heavyPier);
                Set<Vec2d> rightDisk = pierDisk(center, normal, forward, scale, rightCenter, disk, heavyPier);
                if (!touching(solids, leftDisk, rightDisk, scale)) {
                    leftDisk.addAll(rightDisk);
                    footprint = leftDisk;
                    break;
                }
                spread += 0.25;
            }
            if (footprint == null) {
                org.slf4j.LoggerFactory.getLogger("Plot/BridgeStructureGenerator").warn(
                    "双柱桥墩在桥面宽 {}、直径 {}、偏移 {} 下斜向避碰无解，已跳过该站桥墩但保留桥面承重板 (center={}, deckY={})",
                    deckWidthBlocks, diameter, offset, center, deckY);
            }
        } else {
            footprint = pierDisk(center, normal, forward, scale, 0, disk, heavyPier);
        }
        if (footprint != null) {
            fillPierFootprint(solids, footprint, deckY, terrain, pierBlockId, gradeSeparation);
        }
        placeDeckSlab(
            solids, center, leftNormal, deckWidthBlocks, deckY - 1, deckSlabBlockId, unitsPerBlock, gradeSeparation);
    }

    private static Set<Vec2d> pierDisk(Vec2d center, Vec2d normal, Vec2d forward, double scale,
                                        double lateral, int[][] disk, boolean heavy) {
        Set<Vec2d> points = new LinkedHashSet<>();
        for (int[] cell : disk) {
            Vec2d point = center.add(normal.multiply((lateral + cell[0]) * scale))
                .add(forward.multiply(cell[1] * scale));
            points.add(point);
            if (heavy) points.add(point.add(forward.multiply(scale)));
        }
        return points;
    }

    private static boolean touching(RoadSolidModel solids, Set<Vec2d> left, Set<Vec2d> right, double scale) {
        var columns = new HashSet<BlockPos>();
        double factor = solids.hasCoordinateService() ? 1.0 : 1.0 / scale;
        for (var point : left) columns.add(solids.projectedBlock(point.multiply(factor), 0));
        for (var point : right) {
            var pos = solids.projectedBlock(point.multiply(factor), 0);
            for (int x = -1; x <= 1; x++) {
                for (int z = -1; z <= 1; z++) {
                    if (columns.contains(pos.add(x, 0, z))) return true;
                }
            }
        }
        return false;
    }

    private static void placeDeckSlab(
            RoadSolidModel solids,
            Vec2d center,
            Vec2d leftNormal,
            int widthBlocks,
            int elevation,
            String blockId,
            double unitsPerBlock,
            GradeSeparationBuildContext gradeSeparation) {
        for (Vec2d point : lateralFootprint(center, leftNormal, Math.max(1, widthBlocks), unitsPerBlock)) {
            if (!gradeSeparation.blocksLowerApproachDeckSupport(point, elevation)) {
                solids.add(point, elevation, RoadSolidLayer.BRIDGE, blockId);
            }
        }
    }

    private static Vec2d segmentForward(PathSegment segment) {
        Vec2d delta = segment.end.subtract(segment.start);
        return delta.lengthSquared() > EPSILON ? delta.normalize() : new Vec2d(1, 0);
    }

    private static void fillPierFootprint(
            RoadSolidModel solids,
            Collection<Vec2d> footprint,
            int deckY,
            TerrainSampler terrain,
            String blockId,
            GradeSeparationBuildContext gradeSeparation) {
        Map<Vec2d, Integer> bases = new LinkedHashMap<>();
        for (Vec2d point : footprint) {
            int firstY = terrain.sampleSurfaceY(point) + 1;
            if (firstY >= deckY) {
                continue;
            }
            // The protected volume extends downward, so the bottom voxel is sufficient
            // to reject a column. Commit only once the entire pier group fits.
            Vec2d sample = new Vec2d(Math.floor(point.x) + 0.5, Math.floor(point.y) + 0.5);
            if (gradeSeparation != null
                    && (gradeSeparation.protects(point, firstY) || gradeSeparation.protects(sample, firstY)
                        || gradeSeparation.blocksLowerApproachDeckSupport(point, firstY))) {
                return;
            }
            bases.put(point, firstY);
        }
        for (var column : bases.entrySet()) {
            for (int y = column.getValue(); y < deckY; y++) {
                solids.add(column.getKey(), y, RoadSolidLayer.BRIDGE, blockId);
            }
        }
    }

    private static void fillVerticalStrip(
            RoadSolidModel solids,
            Vec2d center,
            Vec2d leftNormal,
            int widthBlocks,
            int deckY,
            TerrainSampler terrain,
            String blockId,
            double unitsPerBlock,
            GradeSeparationBuildContext gradeSeparation) {
        fillPierFootprint(solids, lateralFootprint(center, leftNormal, widthBlocks, unitsPerBlock),
            deckY, terrain, blockId, gradeSeparation);
    }

    private static List<Vec2d> lateralFootprint(
            Vec2d center, Vec2d leftNormal, int widthBlocks, double unitsPerBlock) {
        double scale = unitsPerBlock > EPSILON ? unitsPerBlock : 1.0;
        Vec2d normal = leftNormal.lengthSquared() > EPSILON
            ? leftNormal.normalize()
            : new Vec2d(0, 1);
        int minOffset = RoadDimensionUtils.minLateralOffset(widthBlocks);
        int maxOffset = RoadDimensionUtils.maxLateralOffset(widthBlocks);
        List<Vec2d> footprint = new ArrayList<>();
        for (int lateral = minOffset; lateral <= maxOffset; lateral++) {
            footprint.add(center.add(normal.multiply(lateral * scale)));
        }
        return footprint;
    }

    public static StationLocation locateStationOnPath(
            List<PathSegment> segments,
            double unitsPerBlock,
            double geometryDistance) {
        double scale = unitsPerBlock > EPSILON ? unitsPerBlock : 1.0;
        double remaining = geometryDistance;
        for (int i = 0; i < segments.size(); i++) {
            PathSegment segment = segments.get(i);
            if (remaining > segment.distance + EPSILON) {
                remaining -= segment.distance;
                continue;
            }
            double t = segment.distance > EPSILON
                ? Math.clamp(remaining / segment.distance, 0.0, 1.0)
                : 0.0;
            double segmentStartGeometry = geometryDistance - remaining;
            return new StationLocation(i, t, geometryDistance, segmentStartGeometry);
        }
        if (segments.isEmpty()) {
            return null;
        }
        PathSegment last = segments.getLast();
        return new StationLocation(
            segments.size() - 1,
            1.0,
            geometryDistance,
            geometryDistance - last.distance);
    }

    private static double geometryDistanceAtWorldStation(
            double worldStation,
            CrossSectionBuildContext crossSections,
            double scale) {
        // worldStation 始终是当前边的局部世界格距（blocks），与 Road 级画布桩号（canvas units）量纲不同；
        // 换算到当前边几何局部距离必须直接乘以 scale（unitsPerBlock），不可再送入 geometryLocalAtRoadStation。
        return worldStation * scale;
    }

    private static String stationKey(double worldStation, StructureKind kind) {
        return kind.name() + "@" + Math.round(worldStation * 1000.0);
    }
}
