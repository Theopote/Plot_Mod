package com.plot.plugin.road.pipeline.construction;

import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadConstructionType;
import com.plot.plugin.road.pipeline.profile.SegmentHeightInfo;
import com.plot.plugin.road.pipeline.profile.environment.WaterCrossing;
import com.plot.plugin.road.pipeline.profile.environment.WaterCrossingSettings;
import com.plot.plugin.road.pipeline.profile.environment.WaterCrossingStrategy;
import com.plot.core.terrain.TerrainSampler;

import java.util.ArrayList;
import java.util.List;

/**
 * Applies profile {@link WaterCrossingStrategy} onto cost-based {@link RoadConstructionType}
 * classification so construction matches water-aware vertical design.
 */
public final class WaterCrossingConstructionResolver {

    private static final double EPSILON = 1e-9;

    private WaterCrossingConstructionResolver() {
    }

    public static ConstructionDetection apply(
            ConstructionDetection base,
            List<WaterCrossing> crossings,
            List<SegmentHeightInfo> heightInfos,
            double unitsPerBlock,
            RoadSystemConfig config,
            TerrainSampler terrain,
            RoadConstructionClassifier.CanvasBlockPosResolver canvasToBlockPos) {
        // terrain / canvasToBlockPos retained for call-site compatibility; water rewrite
        // must not re-validate tunnels (see rebuildAfterWaterStrategy).
        if (base == null || crossings == null || crossings.isEmpty()) {
            return base;
        }
        double scale = unitsPerBlock > EPSILON ? unitsPerBlock : 1.0;
        List<RoadConstructionType> types = new ArrayList<>(base.constructionTypes());
        double station = 0.0;
        for (int i = 0; i < types.size() && i < heightInfos.size(); i++) {
            double segmentLengthWorld = heightInfos.get(i).segment.distance / scale;
            double segmentStart = station;
            double segmentEnd = station + segmentLengthWorld;
            types.set(i, resolveSegmentType(
                types.get(i),
                heightInfos.get(i),
                crossings,
                segmentStart,
                segmentEnd,
                config));
            station = segmentEnd;
        }
        // Only water-overlapping segments were rewritten above. Rebuild structure runs /
        // portal marks without re-validating non-water tunnels under default style params.
        return RoadConstructionClassifier.rebuildAfterWaterStrategy(
            types,
            base.segmentDistances(),
            heightInfos,
            scale,
            base.localDaylightSegments());
    }

    public static WaterCrossingStrategy strategyAtWorldStation(
            List<WaterCrossing> crossings,
            double worldStation) {
        if (crossings == null || crossings.isEmpty()) {
            return null;
        }
        for (WaterCrossing crossing : crossings) {
            if (crossing.containsStation(worldStation)) {
                return crossing.strategy();
            }
        }
        return null;
    }

    /**
     * Returns true when the station lies on an elevated bridge deck (crossing zone only,
     * not approach/exit ramps). When no crossing data is available, defers to segment-level BRIDGE.
     */
    public static boolean isBridgeDeckStation(
            List<WaterCrossing> crossings,
            double worldStation) {
        if (crossings == null || crossings.isEmpty()) {
            return true;
        }
        for (WaterCrossing crossing : crossings) {
            if (!isElevatedBridgeStrategy(crossing.strategy())) {
                continue;
            }
            if (crossing.isInCrossingZone(worldStation)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isBridgeStructureStation(
            List<WaterCrossing> crossings,
            double worldStation) {
        if (crossings == null || crossings.isEmpty()) {
            return true;
        }
        for (WaterCrossing crossing : crossings) {
            if (!isElevatedBridgeStrategy(crossing.strategy())) {
                continue;
            }
            if (crossing.isInCrossingZone(worldStation)
                    || crossing.isInApproachZone(worldStation)
                    || crossing.isInExitZone(worldStation)) {
                return true;
            }
        }
        return false;
    }

    public static double bridgePillarSpacingBlocks(
            List<WaterCrossing> crossings,
            double worldStation,
            double defaultSpacingBlocks) {
        WaterCrossingStrategy strategy = strategyAtWorldStation(crossings, worldStation);
        if (strategy == WaterCrossingStrategy.LONG_BRIDGE) {
            return Math.max(defaultSpacingBlocks, defaultSpacingBlocks * 2.0);
        }
        return defaultSpacingBlocks;
    }

    /**
     * Returns true when grading should treat the station as causeway embankment fill
     * (approach ramp, crossing, and exit ramp).
     */
    public static boolean isCausewayFillStation(
            List<WaterCrossing> crossings,
            double worldStation) {
        if (crossings == null || crossings.isEmpty()) {
            return false;
        }
        for (WaterCrossing crossing : crossings) {
            if (crossing.strategy() != WaterCrossingStrategy.CAUSEWAY) {
                continue;
            }
            if (crossing.containsStation(worldStation)) {
                return true;
            }
        }
        return false;
    }

    private static RoadConstructionType resolveSegmentType(
            RoadConstructionType baseType,
            SegmentHeightInfo heightInfo,
            List<WaterCrossing> crossings,
            double segmentStart,
            double segmentEnd,
            RoadSystemConfig config) {
        WaterCrossing selected = dominantCrossing(crossings, segmentStart, segmentEnd);
        if (selected == null) {
            return baseType;
        }
        // 山体溪流/瀑布或水床以下已判定为隧道/明洞的路段，严禁被上方表层水体改写为露天桥梁或填方堤道
        if (baseType != null
                && (baseType.isTunnelFamily() || baseType.isRockShelter())
                && heightInfo != null
                && Math.max(heightInfo.targetStart, heightInfo.targetEnd) <= selected.waterSurfaceY()) {
            return baseType;
        }
        return switch (selected.strategy()) {
            case CAUSEWAY -> overlapLength(
                    segmentStart,
                    segmentEnd,
                    selected.approachStartStation(),
                    selected.exitEndStation()) > EPSILON
                ? RoadConstructionType.FILL
                : baseType;
            case BRIDGE, LONG_BRIDGE -> overlapLength(
                    segmentStart,
                    segmentEnd,
                    selected.crossingStartStation(),
                    selected.crossingEndStation()) > EPSILON
                ? RoadConstructionType.BRIDGE
                : baseType;
            case TUNNEL_CANDIDATE -> WaterCrossingSettings.defaults().allowUnderwaterRoad()
                && overlapLength(
                    segmentStart,
                    segmentEnd,
                    selected.crossingStartStation(),
                    selected.crossingEndStation()) > EPSILON
                ? RoadConstructionType.TUNNEL
                : baseType;
        };
    }

    private static WaterCrossing dominantCrossing(
            List<WaterCrossing> crossings,
            double segmentStart,
            double segmentEnd) {
        WaterCrossing selected = null;
        double bestOverlap = 0.0;
        for (WaterCrossing crossing : crossings) {
            double overlap = overlapLength(
                segmentStart,
                segmentEnd,
                crossing.approachStartStation(),
                crossing.exitEndStation());
            if (overlap <= EPSILON) {
                continue;
            }
            if (overlap > bestOverlap + EPSILON) {
                bestOverlap = overlap;
                selected = crossing;
            }
        }
        return selected;
    }

    private static boolean isElevatedBridgeStrategy(WaterCrossingStrategy strategy) {
        return strategy == WaterCrossingStrategy.BRIDGE
            || strategy == WaterCrossingStrategy.LONG_BRIDGE;
    }

    private static double overlapLength(double aStart, double aEnd, double bStart, double bEnd) {
        double start = Math.max(aStart, bStart);
        double end = Math.min(aEnd, bEnd);
        return Math.max(0.0, end - start);
    }
}
