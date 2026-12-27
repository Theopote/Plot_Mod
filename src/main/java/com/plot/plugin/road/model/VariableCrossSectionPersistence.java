package com.plot.plugin.road.model;

import com.plot.plugin.road.model.section.RoadVariableCrossSections;
import com.plot.plugin.road.model.section.StationCrossSection;
import com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode;

import java.util.ArrayList;
import java.util.List;

/**
 * {@link RoadVariableCrossSections} 与 sidecar JSON DTO 互转。
 */
public final class VariableCrossSectionPersistence {

    public static final class StationEntryData {
        public double station;
        public RoadNetwork.CrossSectionData crossSection;
    }

    public static final class VariableCrossSectionsData {
        public List<StationEntryData> stations = new ArrayList<>();
        /** STEP（默认）或 SMOOTH；缺省/未知按 STEP。 */
        public String transitionMode;
    }

    private VariableCrossSectionPersistence() {
    }

    public static VariableCrossSectionsData toData(RoadVariableCrossSections variable) {
        if (variable == null || variable.isEmpty()) {
            return null;
        }
        List<StationCrossSection> sorted = variable.sortedStations();
        if (sorted.isEmpty()) {
            sorted = deduplicateAndSort(variable.getStations());
        }
        if (sorted.isEmpty()) {
            return null;
        }
        VariableCrossSectionsData data = new VariableCrossSectionsData();
        data.transitionMode = variable.getTransitionMode().name();
        for (StationCrossSection entry : sorted) {
            StationEntryData entryData = new StationEntryData();
            entryData.station = entry.getStation();
            entryData.crossSection = RoadNetwork.CrossSectionData.from(entry.getCrossSection());
            data.stations.add(entryData);
        }
        return data.stations.isEmpty() ? null : data;
    }

    public static RoadVariableCrossSections fromData(VariableCrossSectionsData data) {
        if (data == null || data.stations == null || data.stations.isEmpty()) {
            return null;
        }
        List<StationCrossSection> parsed = new ArrayList<>();
        for (StationEntryData entryData : data.stations) {
            if (entryData == null || entryData.crossSection == null
                    || !Double.isFinite(entryData.station) || entryData.station < 0.0) {
                continue;
            }
            parsed.add(StationCrossSection.at(
                entryData.station,
                entryData.crossSection.toCrossSection()
            ));
        }
        List<StationCrossSection> clean = deduplicateAndSort(parsed);
        if (clean.isEmpty()) {
            return null;
        }
        return new RoadVariableCrossSections(
            clean,
            VariableCrossSectionTransitionMode.fromStorage(data.transitionMode));
    }

    private static List<StationCrossSection> deduplicateAndSort(List<StationCrossSection> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        java.util.TreeMap<Double, StationCrossSection> byStation = new java.util.TreeMap<>();
        for (StationCrossSection entry : raw) {
            if (entry == null || !Double.isFinite(entry.getStation()) || entry.getStation() < 0.0) {
                continue;
            }
            double s = entry.getStation();
            Double existing = byStation.floorKey(s + 1e-9);
            if (existing != null && Math.abs(existing - s) <= 1e-9) {
                byStation.remove(existing);
            }
            byStation.put(s, entry);
        }
        return List.copyOf(byStation.values());
    }
}
