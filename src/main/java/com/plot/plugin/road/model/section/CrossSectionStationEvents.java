package com.plot.plugin.road.model.section;

import java.util.List;
import java.util.TreeSet;

/** Canonical stations that must be sampled wherever variable sections are consumed. */
public final class CrossSectionStationEvents {
    private static final double STEP_PREVIEW_DISTANCE = 0.01;

    private CrossSectionStationEvents() {}

    public static List<Double> between(
            RoadVariableCrossSections variable, double start, double end, boolean includeStepApproach) {
        if (variable == null || !Double.isFinite(start) || !Double.isFinite(end) || end < start) {
            return List.of();
        }
        TreeSet<Double> stations = new TreeSet<>();
        stations.add(start);
        stations.add(end);
        double previous = start;
        for (StationCrossSection section : variable.sortedStations()) {
            double station = section.getStation();
            if (station <= start || station > end) {
                continue;
            }
            if (includeStepApproach && variable.getTransitionMode() == VariableCrossSectionTransitionMode.STEP) {
                stations.add(station - Math.min(STEP_PREVIEW_DISTANCE, (station - previous) * 0.5));
            }
            stations.add(station);
            previous = station;
        }
        return List.copyOf(stations);
    }
}
