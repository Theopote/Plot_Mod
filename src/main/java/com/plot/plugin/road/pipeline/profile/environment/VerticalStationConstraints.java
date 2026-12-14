package com.plot.plugin.road.pipeline.profile.environment;

import java.util.ArrayList;
import java.util.List;

/** Builds per-station elevation bounds from environment, crossings, and terrain trend. */
public final class VerticalStationConstraints {

    private static final double EPSILON = 1e-9;

    private VerticalStationConstraints() {
    }

    public static List<VerticalStationConstraint> build(
            EnvironmentProfile environment,
            List<WaterCrossing> crossings,
            List<Double> trendElevations,
            WaterCrossingSettings settings) {
        if (environment == null || environment.samples().isEmpty()) {
            return List.of();
        }
        List<EnvironmentSample> samples = environment.samples();
        List<VerticalStationConstraint> constraints = new ArrayList<>(samples.size());
        for (int i = 0; i < samples.size(); i++) {
            EnvironmentSample sample = samples.get(i);
            double preferred = trendElevations != null && i < trendElevations.size()
                ? trendElevations.get(i)
                : sample.terrainY();
            constraints.add(resolveConstraint(sample, crossings, preferred, settings));
        }
        return List.copyOf(constraints);
    }

    private static VerticalStationConstraint resolveConstraint(
            EnvironmentSample sample,
            List<WaterCrossing> crossings,
            double preferred,
            WaterCrossingSettings settings) {
        WaterCrossing crossing = findCrossing(crossings, sample.station());
        if (crossing == null || !sample.hasExposedWater()) {
            if (crossing != null && crossing.isInApproachZone(sample.station())) {
                return crossingTransitionConstraint(sample, crossing, preferred, settings);
            }
            if (crossing != null && crossing.isInExitZone(sample.station())) {
                return crossingTransitionConstraint(sample, crossing, preferred, settings);
            }
            // 无跨越分类时，裸露水面仍抬升到水面以上（自动设计不进水）
            if (sample.hasExposedWater()) {
                double waterFloor = sample.waterSurfaceY() + settings.waterRoadClearanceBlocks();
                return new VerticalStationConstraint(
                    Math.max(preferred, waterFloor),
                    waterFloor,
                    null,
                    sample.context());
            }
            return VerticalStationConstraint.land(preferred);
        }
        return waterConstraint(sample, crossing, preferred, settings);
    }

    private static VerticalStationConstraint waterConstraint(
            EnvironmentSample sample,
            WaterCrossing crossing,
            double preferred,
            WaterCrossingSettings settings) {
        WaterCrossingStrategy strategy = crossing.strategy();
        if (strategy == WaterCrossingStrategy.TUNNEL_CANDIDATE) {
            return new VerticalStationConstraint(
                preferred,
                null,
                null,
                SurfaceContext.DEEP_WATER);
        }
        double crossingMinimum = crossingTargetMinimumElevation(crossing, settings);
        double rampedMinimum = crossingMinimum;
        SurfaceContext context = sample.context();
        if (crossing.isInApproachZone(sample.station())) {
            rampedMinimum = rampMinimum(
                sample.station(),
                crossing.approachStartStation(),
                crossing.crossingStartStation(),
                Math.min(crossing.entryBankTerrainY(), crossingMinimum),
                crossingMinimum);
            context = SurfaceContext.SHORE;
        } else if (crossing.isInExitZone(sample.station())) {
            rampedMinimum = rampMinimum(
                sample.station(),
                crossing.crossingEndStation(),
                crossing.exitEndStation(),
                crossingMinimum,
                Math.min(crossing.exitBankTerrainY(), crossingMinimum));
            context = SurfaceContext.SHORE;
        }
        return new VerticalStationConstraint(
            Math.max(preferred, rampedMinimum),
            rampedMinimum,
            null,
            context);
    }

    private static VerticalStationConstraint crossingTransitionConstraint(
            EnvironmentSample sample,
            WaterCrossing crossing,
            double preferred,
            WaterCrossingSettings settings) {
        double crossingMinimum = crossingTargetMinimumElevation(crossing, settings);
        double rampedMinimum;
        if (crossing.isInApproachZone(sample.station())) {
            if (crossing.entryBankTerrainY() >= crossingMinimum) {
                return VerticalStationConstraint.land(preferred);
            }
            rampedMinimum = rampMinimum(
                sample.station(),
                crossing.approachStartStation(),
                crossing.crossingStartStation(),
                crossing.entryBankTerrainY(),
                crossingMinimum);
        } else {
            if (crossing.exitBankTerrainY() >= crossingMinimum) {
                return VerticalStationConstraint.land(preferred);
            }
            rampedMinimum = rampMinimum(
                sample.station(),
                crossing.crossingEndStation(),
                crossing.exitEndStation(),
                crossingMinimum,
                crossing.exitBankTerrainY());
        }
        return new VerticalStationConstraint(
            Math.max(preferred, rampedMinimum),
            rampedMinimum,
            null,
            SurfaceContext.SHORE);
    }

    /**
     * 自动设计路面最低标高：一律在水面以上（含浅滩填方）。
     * 水下隧道路由 {@link WaterCrossingStrategy#TUNNEL_CANDIDATE} 另议，此处不设下限。
     */
    static double crossingTargetMinimumElevation(
            WaterCrossing crossing,
            WaterCrossingSettings settings) {
        if (crossing.strategy() == WaterCrossingStrategy.TUNNEL_CANDIDATE) {
            return crossing.waterSurfaceY();
        }
        return crossing.waterSurfaceY() + Math.max(1, settings.waterRoadClearanceBlocks());
    }

    private static double rampMinimum(
            double station,
            double zoneStart,
            double zoneEnd,
            double startMinimum,
            double endMinimum) {
        double span = zoneEnd - zoneStart;
        if (span <= EPSILON) {
            return endMinimum;
        }
        double blend = (station - zoneStart) / span;
        blend = Math.clamp(blend, 0.0, 1.0);
        return startMinimum + (endMinimum - startMinimum) * blend;
    }

    private static WaterCrossing findCrossing(List<WaterCrossing> crossings, double station) {
        if (crossings == null) {
            return null;
        }
        for (WaterCrossing crossing : crossings) {
            if (crossing.containsStation(station)) {
                return crossing;
            }
        }
        return null;
    }

    public static StationElevationBounds toBounds(List<VerticalStationConstraint> constraints) {
        if (constraints == null || constraints.isEmpty()) {
            return StationElevationBounds.unbounded(0);
        }
        int count = constraints.size();
        double[] minimum = new double[count];
        double[] maximum = new double[count];
        for (int i = 0; i < count; i++) {
            VerticalStationConstraint constraint = constraints.get(i);
            minimum[i] = constraint.minimumElevation() != null
                ? constraint.minimumElevation()
                : Double.NaN;
            maximum[i] = constraint.maximumElevation() != null
                ? constraint.maximumElevation()
                : Double.NaN;
        }
        return new StationElevationBounds(minimum, maximum);
    }

    public record StationElevationBounds(double[] minimumElevations, double[] maximumElevations) {

        public static StationElevationBounds unbounded(int stationCount) {
            double[] min = new double[stationCount];
            double[] max = new double[stationCount];
            for (int i = 0; i < stationCount; i++) {
                min[i] = Double.NaN;
                max[i] = Double.NaN;
            }
            return new StationElevationBounds(min, max);
        }
    }
}
