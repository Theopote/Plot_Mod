package com.plot.plugin.road.vertical;

import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.station.RoadStationing;

import java.util.ArrayList;
import java.util.List;

/** Limits each tangent grade, including short runs between adjacent PVIs. */
public final class VerticalAlignmentGradeSmoother {

    private static final float GRADE_TOLERANCE_PERCENT = 1e-4f;
    private static final double STATION_EPSILON = 1e-9;
    private static final int MAX_ITERATIONS = 64;

    private VerticalAlignmentGradeSmoother() {
    }

    public record Result(RoadVerticalAlignment alignment, boolean changed, boolean withinLimit) {
    }

    public static boolean exceedsGradeLimit(RoadVerticalAlignment alignment, float maxGradePercent) {
        if (!Float.isFinite(maxGradePercent) || maxGradePercent <= 0.0f) {
            return true;
        }
        double maxGrade = maxAbsTangentGrade(alignment);
        return !Double.isFinite(maxGrade) || maxGrade > maxGradePercent + GRADE_TOLERANCE_PERCENT;
    }

    /**
     * 平缓纵断面。固定首点桩号与标高；可调整其余 PVI 标高。
     */
    public static Result smooth(RoadVerticalAlignment source, float maxGradePercent) {
        if (!VerticalAlignmentGeometry.isEvaluable(source)
                || !Float.isFinite(maxGradePercent) || maxGradePercent <= 0.0f) {
            return new Result(source != null ? source.copy() : new RoadVerticalAlignment(), false, false);
        }
        if (!exceedsGradeLimit(source, maxGradePercent)) {
            return new Result(source.copy(), false, true);
        }

        List<PointOfVerticalIntersection> pvis = new ArrayList<>(source.pviCount());
        for (PointOfVerticalIntersection pvi : source.getPvis()) {
            pvis.add(pvi.copy());
        }

        boolean changed = false;
        for (int iteration = 0; iteration < MAX_ITERATIONS; iteration++) {
            boolean iterationChanged = false;
            for (int i = 0; i < pvis.size() - 1; i++) {
                iterationChanged |= clampTangentForward(pvis, i, maxGradePercent);
            }
            for (int i = pvis.size() - 2; i >= 1; i--) {
                iterationChanged |= clampTangentBackward(pvis, i, maxGradePercent);
            }
            changed |= iterationChanged;

            RoadVerticalAlignment trial = new RoadVerticalAlignment(pvis);
            if (!exceedsGradeLimit(trial, maxGradePercent)) {
                return new Result(trial, changed, true);
            }
            if (!iterationChanged) {
                break;
            }
        }

        RoadVerticalAlignment result = new RoadVerticalAlignment(pvis);
        return new Result(result, changed, !exceedsGradeLimit(result, maxGradePercent));
    }

    public static boolean smoothRoad(RoadNetwork network, Road road, RoadSystemConfig config) {
        if (network == null || road == null || config == null) {
            return false;
        }
        RoadVerticalAlignment alignment = road.getVerticalAlignment();
        if (!VerticalAlignmentGeometry.isEvaluable(alignment)
            || !RoadStationing.isStationable(network, road)) {
            return false;
        }
        float limit = road.getEffectiveMaxSlope(config);
        if (!exceedsGradeLimit(alignment, limit)) {
            return false;
        }
        Result result = smooth(alignment, limit);
        if (!result.changed() || !result.withinLimit()) {
            return false;
        }
        road.setVerticalAlignment(result.alignment());
        return result.changed();
    }

    /** 仅平滑将按编辑曲线生成的道路。 */
    public static int smoothAllExceeding(RoadNetwork network, RoadSystemConfig config) {
        if (network == null || config == null) {
            return 0;
        }
        int count = 0;
        for (Road road : network.getRoads().values()) {
            if (road == null) {
                continue;
            }
            if (!ResolvedProfileAuthority.usesEditedProfileForGeneration(network, road)) {
                continue;
            }
            if (smoothRoad(network, road, config)) {
                count++;
            }
        }
        return count;
    }

    private static boolean clampTangentForward(
            List<PointOfVerticalIntersection> pvis,
            int fromIndex,
            float maxGradePercent) {
        return clampTangent(pvis, fromIndex, fromIndex + 1, maxGradePercent, true);
    }

    private static boolean clampTangentBackward(
            List<PointOfVerticalIntersection> pvis,
            int fromIndex,
            float maxGradePercent) {
        return clampTangent(pvis, fromIndex, fromIndex + 1, maxGradePercent, false);
    }

    private static boolean clampTangent(
            List<PointOfVerticalIntersection> pvis,
            int fromIndex,
            int toIndex,
            float maxGradePercent,
            boolean forward) {
        PointOfVerticalIntersection from = pvis.get(fromIndex);
        PointOfVerticalIntersection to = pvis.get(toIndex);
        double deltaStation = to.getStation() - from.getStation();
        if (deltaStation <= STATION_EPSILON) {
            return false;
        }
        double maxDeltaElevation = deltaStation * maxGradePercent / 100.0;
        double deltaElevation = to.getElevation() - from.getElevation();
        if (Math.abs(deltaElevation) <= maxDeltaElevation + GRADE_TOLERANCE_PERCENT * deltaStation / 100.0) {
            return false;
        }
        double clampedDelta = Math.copySign(maxDeltaElevation, deltaElevation);
        if (!(forward ? to : from).getConstraint().isAutomaticallyMovable()) {
            return false;
        }
        if (forward) {
            pvis.set(toIndex, withElevation(to, from.getElevation() + clampedDelta));
        } else {
            pvis.set(fromIndex, withElevation(from, to.getElevation() - clampedDelta));
        }
        return true;
    }

    private static PointOfVerticalIntersection withElevation(
            PointOfVerticalIntersection pvi,
            double elevation) {
        return new PointOfVerticalIntersection(
            pvi.getStation(), elevation, pvi.getCurveLength(), pvi.getConstraint());
    }

    /**
     * Exact maximum absolute tangent grade (%) across all consecutive PVI segments.
     * Parabolic vertical curves interpolate adjacent tangent grades linearly, so the
     * maximum absolute grade of the alignment equals the maximum absolute tangent grade.
     * Returns {@link Double#NaN} if any segment has a non-finite grade so callers never
     * treat invalid/NaN alignments as within slope limits (V-04).
     */
    public static double maxAbsTangentGrade(RoadVerticalAlignment alignment) {
        if (!VerticalAlignmentGeometry.isEvaluable(alignment)) {
            return 0.0;
        }
        double maxAbsGrade = 0.0;
        var points = alignment.getPvis();
        for (int i = 1; i < points.size(); i++) {
            double grade = Math.abs(
                VerticalAlignmentGeometry.tangentGradePercent(points.get(i - 1), points.get(i)));
            if (!Double.isFinite(grade)) {
                return Double.NaN;
            }
            if (grade > maxAbsGrade) {
                maxAbsGrade = grade;
            }
        }
        return maxAbsGrade;
    }
}
