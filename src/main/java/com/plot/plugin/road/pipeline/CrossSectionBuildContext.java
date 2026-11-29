package com.plot.plugin.road.pipeline;

import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.alignment.RoadPlanGeometry;
import com.plot.plugin.road.lamp.RoadLampPlacement;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadTopologyMode;
import com.plot.plugin.road.model.section.CrossSectionStationEvents;
import com.plot.plugin.road.model.section.MandatoryStationEvent;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.model.section.StationCrossSection;
import com.plot.plugin.road.model.section.StationSide;
import com.plot.plugin.road.model.section.VariableCrossSectionResolver;
import com.plot.plugin.road.model.section.VariableCrossSectionStatus;
import com.plot.plugin.road.pipeline.facility.StationFacilityJunctionTrim;
import com.plot.plugin.road.station.OrientedRoadSegment;
import com.plot.plugin.road.station.RoadStationing;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/**
 * 单条边生成时的横断面解析上下文：无变量断面时返回固定值，否则按桩号阶梯解析。
 */
public final class CrossSectionBuildContext {

    private final ResolvedCrossSection fallback;
    private final RoadNetwork network;
    private final Road road;
    private final OrientedRoadSegment oriented;
    private final List<OrientedRoadSegment> lightingOrientations;
    private final boolean setbackStart;
    private final boolean setbackEnd;
    private final RoadSystemConfig config;
    private final VariableCrossSectionResolver.Profile sectionProfile;
    /** Geometry-local → one or more side-aware canonical station events (keeps LOOP 0/L). */
    private final TreeMap<Double, List<MandatoryStationEvent>> mandatoryStations = new TreeMap<>();

    private CrossSectionBuildContext(
            ResolvedCrossSection fallback,
            RoadNetwork network,
            Road road,
            List<OrientedRoadSegment> orientations,
            RoadSystemConfig config,
            boolean setbackStart,
            boolean setbackEnd) {
        this.fallback = fallback;
        this.network = network;
        this.road = road;
        this.oriented = orientations.isEmpty() ? null : orientations.getFirst();
        this.lightingOrientations = orientations;
        this.setbackStart = setbackStart;
        this.setbackEnd = setbackEnd;
        this.config = config;
        VariableCrossSectionStatus status = VariableCrossSectionStatus.of(road);
        this.sectionProfile = status.isVariableValid()
            ? new VariableCrossSectionResolver.Profile(
                road.getCrossSection(), road.getVariableCrossSections().sortedStations(),
                road.getVariableCrossSections().getTransitionMode(), config)
            : null;
        if (sectionProfile != null) {
            double roadLength = RoadPlanGeometry.canonicalLength(network, road);
            boolean loop = road.getTopologyMode() == RoadTopologyMode.LOOP;
            for (OrientedRoadSegment slice : orientations) {
                double start = RoadStationing.toCanonicalChainage(network, road, slice.startStation());
                double end = RoadStationing.toCanonicalChainage(network, road, slice.endStation());
                if (!Double.isFinite(start) || !Double.isFinite(end) || end < start) {
                    continue;
                }
                for (double station : CrossSectionStationEvents.between(
                        road.getVariableCrossSections(), start, end, false)) {
                    double instance = RoadStationing.toInstanceChainage(network, road, station);
                    StationSide side = classifyStationSide(station, start, end, roadLength, loop);
                    slice.geometryLocalAtRoadStation(instance).ifPresent(local ->
                        addMandatoryEvent(local, new MandatoryStationEvent(station, side)));
                }
            }
        }
    }

    private void addMandatoryEvent(double local, MandatoryStationEvent event) {
        List<MandatoryStationEvent> events = mandatoryStations.computeIfAbsent(local, key -> new ArrayList<>(2));
        for (MandatoryStationEvent existing : events) {
            if (existing.side() == event.side()
                    && Math.abs(existing.canonicalStation() - event.canonicalStation()) <= 1e-9) {
                return;
            }
        }
        events.add(event);
    }

    private static StationSide classifyStationSide(
            double station,
            double sliceStart,
            double sliceEnd,
            double roadLength,
            boolean loop) {
        if (loop) {
            if (Math.abs(station) <= 1e-6) {
                return StationSide.LOOP_ZERO;
            }
            if (Math.abs(station - roadLength) <= 1e-6) {
                return StationSide.LOOP_LENGTH;
            }
        }
        // Exact STEP definition stations land as LEAVE; densified approach samples are ENTER.
        if (Math.abs(station - sliceStart) > 1e-6 && Math.abs(station - sliceEnd) > 1e-6) {
            return StationSide.STEP_LEAVE;
        }
        return StationSide.NORMAL;
    }

    public static CrossSectionBuildContext fixed(ResolvedCrossSection section) {
        return new CrossSectionBuildContext(section, null, null, List.of(), null, true, true);
    }

    public static CrossSectionBuildContext forEdge(
            RoadNetwork network,
            RoadEdge edge,
            RoadSystemConfig config) {
        ResolvedCrossSection start = VariableCrossSectionResolver.resolveForEdge(network, edge, config);
        if (network == null || edge == null || config == null) {
            return fixed(start);
        }
        String roadId = edge.getRoadId();
        Road road = roadId != null ? network.getRoad(roadId) : null;
        if (road == null) {
            return fixed(start);
        }
        var lampPlacement = road.getCrossSection().getStreetFurniture().getRoadLampPlacement();
        // Bind slices when station-domain matters: VCS, lamps, facilities, or LOOP.
        boolean needsStations = requiresStationBinding(road, lampPlacement);
        List<OrientedRoadSegment> orientations = needsStations && RoadStationing.isStationable(network, road)
            ? RoadStationing.orientedSegmentsForEdge(network, road, edge.getId())
            : List.of();
        return new CrossSectionBuildContext(start, network, road, orientations, config,
            lampPlacement != null && StationFacilityJunctionTrim.shouldTrimLightingAtNode(network, road, edge.getStartNodeId()),
            lampPlacement != null && StationFacilityJunctionTrim.shouldTrimLightingAtNode(network, road, edge.getEndNodeId()));
    }

    public boolean isVariable() {
        // Valid variable only — illegal definitions must not bind a silent base Profile.
        return network != null
            && road != null
            && config != null
            && VariableCrossSectionStatus.of(road).isVariableValid();
    }

    /** Authored variable stations that failed validation (duplicate chainage, etc.). */
    public boolean isVariableInvalid() {
        return road != null && VariableCrossSectionStatus.of(road).isInvalid();
    }

    public ResolvedCrossSection fallback() {
        return fallback;
    }

    public OrientedRoadSegment orientedSegment() {
        return isVariable() ? oriented : null;
    }

    public List<OrientedRoadSegment> lightingOrientations() {
        return lightingOrientations;
    }

    public RoadLampPlacement lightingPlacement() {
        return road != null ? road.getCrossSection().getStreetFurniture().getRoadLampPlacement()
            : fallback.roadLampPlacement;
    }

    public boolean setbackStart() {
        return setbackStart;
    }

    public boolean setbackEnd() {
        return setbackEnd;
    }

    public double segmentStartStation() {
        OrientedRoadSegment bound = primaryBoundOrientation();
        return bound != null ? bound.startStation() : 0.0;
    }

    public OrientedRoadSegment samplingOriented() {
        OrientedRoadSegment bound = primaryBoundOrientation();
        if (bound != null) {
            return bound;
        }
        return new OrientedRoadSegment(null, true, null, null, 0.0, Double.POSITIVE_INFINITY);
    }

    /** First bound orientation (VCS or uniform LOOP reverse slice), if any. */
    private OrientedRoadSegment primaryBoundOrientation() {
        if (oriented != null) {
            return oriented;
        }
        if (lightingOrientations != null && !lightingOrientations.isEmpty()) {
            return lightingOrientations.getFirst();
        }
        return null;
    }

    /**
     * Canonical station at geometry-local.
     * Uniform / fixed edges without slices use geometry-local; variable multi-slice misses and
     * failed domain converts are fail-closed {@link Double#NaN} (no silent instance substitute).
     */
    public double chainageAtGeometryLocal(double geometryLocalDistance) {
        OrientedRoadSegment slice = sliceContaining(geometryLocalDistance);
        if (slice == null) {
            return requiresStationBinding() ? Double.NaN : geometryLocalDistance;
        }
        if (network != null && road != null && slice.edgeId() != null) {
            var canonical = RoadStationing.resolveCanonicalStationAtEdgeLocal(
                network, road, slice.edgeId(), geometryLocalDistance);
            if (canonical.isPresent()) {
                return canonical.getAsDouble();
            }
            // LOOP / variable: never substitute instance (wrong domain). LINEAR uniform may.
            return failClosedOrLinearInstance(slice, geometryLocalDistance);
        }
        double instance = slice.roadStationAtGeometryLocal(geometryLocalDistance);
        if (network != null && road != null) {
            double canonical = RoadStationing.toCanonicalChainage(network, road, instance);
            if (Double.isFinite(canonical)) {
                return canonical;
            }
            return failClosedOrLinearInstance(slice, geometryLocalDistance);
        }
        return instance;
    }

    public List<Double> mandatoryGeometryLocals() {
        return List.copyOf(mandatoryStations.keySet());
    }

    /** Canonical value of an inserted event, without inverse-mapping roundoff at STEP. */
    public double sectionStationAtGeometryLocal(double local) {
        var entry = mandatoryStations.floorEntry(local + 1e-10);
        if (entry == null || Math.abs(entry.getKey() - local) > 1e-10) {
            return chainageAtGeometryLocal(local);
        }
        return pickCanonicalStation(local, entry.getValue());
    }

    /**
     * Prefer slice-owned LOOP/STEP side when multiple events share one geometry-local.
     * On-seam column defaults to {@link StationSide#LOOP_ZERO} (leave / 0-side).
     */
    private double pickCanonicalStation(double local, List<MandatoryStationEvent> events) {
        if (events == null || events.isEmpty()) {
            return chainageAtGeometryLocal(local);
        }
        if (events.size() == 1) {
            return events.getFirst().canonicalStation();
        }
        boolean atLengthEnd = false;
        boolean atZeroStart = false;
        double roadLength = network != null && road != null
            ? RoadPlanGeometry.canonicalLength(network, road)
            : Double.NaN;
        if (lightingOrientations != null && Double.isFinite(roadLength)) {
            for (OrientedRoadSegment slice : lightingOrientations) {
                if (!slice.containsGeometryLocal(local)) {
                    continue;
                }
                double start = RoadStationing.toCanonicalChainage(network, road, slice.startStation());
                double end = RoadStationing.toCanonicalChainage(network, road, slice.endStation());
                if (Math.abs(end - roadLength) <= 1e-6
                        && Math.abs(local - slice.geometryChainEnd()) <= 1e-6) {
                    atLengthEnd = true;
                }
                if (Math.abs(start) <= 1e-6
                        && Math.abs(local - slice.geometryChainStart()) <= 1e-6) {
                    atZeroStart = true;
                }
            }
        }
        if (atLengthEnd && !atZeroStart) {
            return stationForSide(events, StationSide.LOOP_LENGTH)
                .orElseGet(() -> maxStation(events));
        }
        var zero = stationForSide(events, StationSide.LOOP_ZERO);
        if (zero.isPresent()) {
            return zero.getAsDouble();
        }
        var leave = stationForSide(events, StationSide.STEP_LEAVE);
        if (leave.isPresent()) {
            return leave.getAsDouble();
        }
        return minStation(events);
    }

    private static java.util.OptionalDouble stationForSide(
            List<MandatoryStationEvent> events, StationSide side) {
        for (MandatoryStationEvent event : events) {
            if (event.side() == side) {
                return java.util.OptionalDouble.of(event.canonicalStation());
            }
        }
        return java.util.OptionalDouble.empty();
    }

    private static double minStation(List<MandatoryStationEvent> events) {
        double best = Double.POSITIVE_INFINITY;
        for (MandatoryStationEvent event : events) {
            best = Math.min(best, event.canonicalStation());
        }
        return best;
    }

    private static double maxStation(List<MandatoryStationEvent> events) {
        double best = Double.NEGATIVE_INFINITY;
        for (MandatoryStationEvent event : events) {
            best = Math.max(best, event.canonicalStation());
        }
        return best;
    }

    /** Seam-invariant physical station for lamp phase grids. */
    public double physicalStationAtGeometryLocal(double geometryLocalDistance) {
        OrientedRoadSegment slice = sliceContaining(geometryLocalDistance);
        if (slice == null) {
            return requiresStationBinding() ? Double.NaN : geometryLocalDistance;
        }
        if (network == null || road == null) {
            return slice.roadStationAtGeometryLocal(geometryLocalDistance);
        }
        double instance = slice.roadStationAtGeometryLocal(geometryLocalDistance);
        double physical = RoadStationing.rotatedToPhysical(network, road, instance);
        if (Double.isFinite(physical)) {
            return physical;
        }
        return failClosedOrLinearInstance(slice, geometryLocalDistance);
    }

    private double failClosedOrLinearInstance(OrientedRoadSegment slice, double geometryLocalDistance) {
        if (requiresStationBinding()) {
            return Double.NaN;
        }
        return slice.roadStationAtGeometryLocal(geometryLocalDistance);
    }

    private boolean requiresStationBinding() {
        RoadLampPlacement lamp = lightingPlacement();
        return requiresStationBinding(road, lamp);
    }

    private static boolean requiresStationBinding(Road road, RoadLampPlacement lampPlacement) {
        if (road == null) {
            return false;
        }
        if (VariableCrossSectionResolver.hasVariableSections(road)) {
            return true;
        }
        if (road.getTopologyMode() == com.plot.plugin.road.model.RoadTopologyMode.LOOP) {
            return true;
        }
        if (road.getStationFacilities() != null && !road.getStationFacilities().isEmpty()) {
            return true;
        }
        if (lampPlacement != null && lampPlacement.enabled()) {
            return true;
        }
        return hasLegacyStreetlightSpacing(road);
    }

    private static boolean hasLegacyStreetlightSpacing(Road road) {
        if (road == null || road.getCrossSection() == null) {
            return false;
        }
        Integer spacing = road.getCrossSection().getStreetFurniture().getStreetlightSpacing();
        if (spacing != null && spacing > 0) {
            return true;
        }
        if (road.getVariableCrossSections() == null) {
            return false;
        }
        for (StationCrossSection entry : road.getVariableCrossSections().getStations()) {
            Integer entrySpacing = entry.getCrossSection().getStreetFurniture().getStreetlightSpacing();
            if (entrySpacing != null && entrySpacing > 0) {
                return true;
            }
        }
        return false;
    }

    private OrientedRoadSegment sliceContaining(double geometryLocalDistance) {
        if (lightingOrientations != null) {
            for (OrientedRoadSegment slice : lightingOrientations) {
                if (slice.containsGeometryLocal(geometryLocalDistance)) {
                    return slice;
                }
            }
            if (lightingOrientations.size() == 1) {
                return lightingOrientations.getFirst();
            }
        }
        return oriented;
    }

    public ResolvedCrossSection resolve(double chainageMeters) {
        if (!isVariable()) {
            return fallback;
        }
        return sectionProfile.resolve(chainageMeters);
    }

    public ResolvedCrossSection resolveAtGeometryLocal(double local) {
        return resolve(requireSectionStation(local));
    }

    public int carriagewayWidthAtGeometryLocal(double local) {
        return sectionProfile == null ? fallback.carriagewayWidth
            : sectionProfile.carriagewayWidth(requireSectionStation(local));
    }

    public int maxCarriagewayWidth() {
        return sectionProfile == null ? fallback.carriagewayWidth : sectionProfile.maxCarriagewayWidth();
    }

    private double requireSectionStation(double local) {
        double station = sectionStationAtGeometryLocal(local);
        if (!Double.isFinite(station)) {
            throw new IllegalStateException("station resolve failed at geometryLocal=" + local);
        }
        return station;
    }

    /**
     * 旧式路灯：道路默认或任一变截面桩号启用了 streetlightSpacing 时为 true。
     * 新版 {@link RoadLampPlacement} 由调用方另行判断。
     */
    public boolean hasAnyLegacyStreetlightSpacing() {
        if (fallback != null
                && fallback.streetlightSpacing != null
                && fallback.streetlightSpacing > 0) {
            return true;
        }
        if (road == null) {
            return false;
        }
        Integer baseSpacing = road.getCrossSection() != null
            ? road.getCrossSection().getStreetFurniture().getStreetlightSpacing()
            : null;
        if (baseSpacing != null && baseSpacing > 0) {
            return true;
        }
        if (road.getVariableCrossSections() == null) {
            return false;
        }
        for (StationCrossSection entry : road.getVariableCrossSections().getStations()) {
            if (entry == null || entry.getCrossSection() == null) {
                continue;
            }
            Integer spacing = entry.getCrossSection().getStreetFurniture().getStreetlightSpacing();
            if (spacing != null && spacing > 0) {
                return true;
            }
        }
        return false;
    }
}
