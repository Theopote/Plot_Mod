package com.plot.plugin.road.solid;

import java.util.EnumMap;
import java.util.Map;

/**
 * 跨层 BlockPos 冲突时的固定优先级（数值越大越优先保留）。
 */
public final class RoadSolidLayerPriority {
    private static final Map<RoadSolidLayer, Integer> PRIORITY = buildPriorityMap();

    private RoadSolidLayerPriority() {
    }

    private static Map<RoadSolidLayer, Integer> buildPriorityMap() {
        Map<RoadSolidLayer, Integer> map = new EnumMap<>(RoadSolidLayer.class);
        map.put(RoadSolidLayer.SUBGRADE, 0);
        map.put(RoadSolidLayer.SHOULDER, 1);
        map.put(RoadSolidLayer.SIDEWALK, 2);
        // Bike must stay below ROAD: same-column discrete samples on bends must not
        // let BIKE_LANE last-write overwrite a legitimate carriageway cell.
        map.put(RoadSolidLayer.BIKE_LANE, 3);
        map.put(RoadSolidLayer.ROAD, 4);
        map.put(RoadSolidLayer.MEDIAN, 5);
        map.put(RoadSolidLayer.MARKING, 6);
        map.put(RoadSolidLayer.GUARDRAIL, 7);
        map.put(RoadSolidLayer.RETAINING_WALL, 7);
        map.put(RoadSolidLayer.BRIDGE, 8);
        map.put(RoadSolidLayer.TUNNEL, 9);
        map.put(RoadSolidLayer.STREETLIGHT, 10);
        return Map.copyOf(map);
    }

    public static int of(RoadSolidLayer layer) {
        return PRIORITY.getOrDefault(layer, 1);
    }

    public static int compare(RoadSolidLayer left, RoadSolidLayer right) {
        return Integer.compare(of(left), of(right));
    }
}
