package com.plot.plugin.road.vertical;

import com.plot.plugin.road.station.ChainageDisplayContext;
import com.plot.plugin.road.station.RoadStationFormat;
import com.plot.plugin.road.station.RoadStationing;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;

/**
 * 纵断面几何求值：沿桩号求标高/坡度、K 值、采样与 PVI 描述。
 */
public final class VerticalAlignmentGeometry {

    private static final double EPSILON = 1e-9;

    private VerticalAlignmentGeometry() {
    }

    public record ProfileSample(double station, double elevation, double gradePercent) {
    }

    private sealed interface CompiledSegment permits TangentSegment, CurveSegment {
        boolean contains(double station);
        double endStation();

        double elevationAt(double station);

        double gradeAt(double station);
    }

    private record TangentSegment(
            double startStation,
            double endStation,
            double startElevation,
            double gradePercent) implements CompiledSegment {

        @Override
        public boolean contains(double station) {
            return station >= startStation - EPSILON && station <= endStation + EPSILON;
        }

        @Override
        public double elevationAt(double station) {
            double clamped = Math.max(startStation, Math.min(station, endStation));
            return startElevation + (gradePercent / 100.0) * (clamped - startStation);
        }

        @Override
        public double gradeAt(double station) {
            return gradePercent;
        }
    }

    private record CurveSegment(
            double bvcStation,
            double pviStation,
            double evcStation,
            double bvcElevation,
            double incomingGradePercent,
            double outgoingGradePercent) implements CompiledSegment {

        @Override public double endStation() { return evcStation; }

        private double length() {
            return evcStation - bvcStation;
        }

        @Override
        public boolean contains(double station) {
            return station >= bvcStation - EPSILON && station <= evcStation + EPSILON;
        }

        @Override
        public double elevationAt(double station) {
            double clamped = Math.max(bvcStation, Math.min(station, evcStation));
            double x = clamped - bvcStation;
            double length = length();
            if (length <= EPSILON) {
                return bvcElevation;
            }
            double gIn = incomingGradePercent / 100.0;
            double gOut = outgoingGradePercent / 100.0;
            return bvcElevation + gIn * x + (gOut - gIn) * x * x / (2.0 * length);
        }

        @Override
        public double gradeAt(double station) {
            double length = length();
            if (length <= EPSILON) {
                return incomingGradePercent;
            }
            double x = Math.max(0.0, Math.min(station - bvcStation, length));
            return incomingGradePercent + (outgoingGradePercent - incomingGradePercent) * (x / length);
        }
    }

    public static boolean isEvaluable(RoadVerticalAlignment alignment) {
        return alignment != null && !alignment.profileIndex().segments.isEmpty();
    }

    static final class ProfileIndex {
        private final List<CompiledSegment> segments;

        private ProfileIndex(List<CompiledSegment> segments) {
            this.segments = segments;
        }

        private CompiledSegment find(double station) {
            // Match the earlier segment at a shared endpoint, as in the linear scan.
            int low = 0;
            int high = segments.size();
            while (low < high) {
                int mid = (low + high) >>> 1;
                if (segments.get(mid).endStation() + EPSILON < station) low = mid + 1;
                else high = mid;
            }
            if (low == segments.size()) return null;
            var segment = segments.get(low);
            return segment.contains(station) ? segment : null;
        }
    }

    static ProfileIndex buildIndex(RoadVerticalAlignment alignment) {
        return new ProfileIndex(VerticalAlignmentValidator.isEvaluable(alignment)
            ? compile(alignment.getPvis()) : List.of());
    }

    private static CompiledSegment segmentAt(RoadVerticalAlignment alignment, double station) {
        return alignment == null || !Double.isFinite(station) ? null : alignment.profileIndex().find(station);
    }

    public static OptionalDouble elevationAt(RoadVerticalAlignment alignment, double station) {
        var segment = segmentAt(alignment, station);
        return segment == null ? OptionalDouble.empty() : OptionalDouble.of(segment.elevationAt(station));
    }

    public static OptionalDouble gradeAt(RoadVerticalAlignment alignment, double station) {
        var segment = segmentAt(alignment, station);
        return segment == null ? OptionalDouble.empty() : OptionalDouble.of(segment.gradeAt(station));
    }

    /**
     * K = L / |Δg|，Δg 为相邻切线坡度代数差（百分数，如 5% 与 2% 之差为 3）。
     */
    public static double kValue(double curveLength, double incomingGradePercent, double outgoingGradePercent) {
        double delta = Math.abs(outgoingGradePercent - incomingGradePercent);
        if (curveLength <= EPSILON || delta <= EPSILON) {
            return 0.0;
        }
        return curveLength / delta;
    }

    public static double curveLengthFromK(double kValue, double incomingGradePercent, double outgoingGradePercent) {
        if (kValue <= EPSILON) {
            return 0.0;
        }
        return kValue * Math.abs(outgoingGradePercent - incomingGradePercent);
    }

    public static double tangentGradePercent(PointOfVerticalIntersection from, PointOfVerticalIntersection to) {
        double deltaStation = to.getStation() - from.getStation();
        if (deltaStation <= EPSILON) {
            return 0.0;
        }
        return 100.0 * (to.getElevation() - from.getElevation()) / deltaStation;
    }

    public static VerticalCurveType curveTypeAtPvi(
            List<PointOfVerticalIntersection> pvis,
            int pviIndex) {
        if (pviIndex <= 0 || pviIndex >= pvis.size() - 1) {
            return VerticalCurveType.CREST;
        }
        double incoming = tangentGradePercent(pvis.get(pviIndex - 1), pvis.get(pviIndex));
        double outgoing = tangentGradePercent(pvis.get(pviIndex), pvis.get(pviIndex + 1));
        return VerticalCurveType.fromGradesPercent(incoming, outgoing);
    }

    public static List<ProfileSample> sample(RoadVerticalAlignment alignment, double spacing) {
        List<ProfileSample> samples = new ArrayList<>();
        if (!isEvaluable(alignment)) {
            return samples;
        }
        double step = spacing > EPSILON ? spacing : 10.0;
        double end = alignment.endStation();
        for (double station = alignment.startStation(); station <= end + EPSILON; station += step) {
            addSample(samples, alignment, station);
        }
        if (samples.isEmpty() || Math.abs(samples.getLast().station - end) > EPSILON) {
            addSample(samples, alignment, end);
        }
        return samples;
    }

    public static String describePvi(
            PointOfVerticalIntersection pvi,
            int index,
            int total,
            RoadStationFormat format) {
        return describePviStation(RoadStationing.format(pvi.getStation(), format), pvi, index, total);
    }

    public static String describePvi(
            PointOfVerticalIntersection pvi,
            int index,
            int total,
            ChainageDisplayContext display) {
        return describePviStation(display.format(pvi.getStation()), pvi, index, total);
    }

    private static String describePviStation(
            String station,
            PointOfVerticalIntersection pvi,
            int index,
            int total) {
        String elevation = String.format("%.2f", pvi.getElevation());
        if (pvi.hasCurve() && index > 0 && index < total - 1) {
            return station + " EL=" + elevation + " L=" + String.format("%.0f", pvi.getCurveLength());
        }
        return station + " EL=" + elevation;
    }

    public static String describeCurveAtPvi(
            List<PointOfVerticalIntersection> pvis,
            int pviIndex,
            RoadStationFormat format) {
        if (pviIndex <= 0 || pviIndex >= pvis.size() - 1) {
            return "";
        }
        PointOfVerticalIntersection pvi = pvis.get(pviIndex);
        if (!pvi.hasCurve()) {
            return "";
        }
        double half = pvi.getCurveLength() * 0.5;
        return describeCurveRange(
            pvi,
            pvis,
            pviIndex,
            RoadStationing.format(pvi.getStation() - half, format),
            RoadStationing.format(pvi.getStation() + half, format));
    }

    public static String describeCurveAtPvi(
            List<PointOfVerticalIntersection> pvis,
            int pviIndex,
            ChainageDisplayContext display) {
        if (pviIndex <= 0 || pviIndex >= pvis.size() - 1) {
            return "";
        }
        PointOfVerticalIntersection pvi = pvis.get(pviIndex);
        if (!pvi.hasCurve()) {
            return "";
        }
        double half = pvi.getCurveLength() * 0.5;
        return describeCurveRange(
            pvi,
            pvis,
            pviIndex,
            display.format(pvi.getStation() - half),
            display.format(pvi.getStation() + half));
    }

    private static String describeCurveRange(
            PointOfVerticalIntersection pvi,
            List<PointOfVerticalIntersection> pvis,
            int pviIndex,
            String bvc,
            String evc) {
        double incoming = tangentGradePercent(pvis.get(pviIndex - 1), pvi);
        double outgoing = tangentGradePercent(pvi, pvis.get(pviIndex + 1));
        double k = kValue(pvi.getCurveLength(), incoming, outgoing);
        VerticalCurveType type = VerticalCurveType.fromGradesPercent(incoming, outgoing);
        String typeLabel = type == VerticalCurveType.CREST ? "Crest" : "Sag";
        return bvc + "–" + evc + " " + typeLabel + " K=" + String.format("%.1f", k)
            + " g" + formatGrade(incoming) + "→" + formatGrade(outgoing);
    }

    private static String formatGrade(double gradePercent) {
        return String.format("%.1f%%", gradePercent);
    }

    private static void addSample(List<ProfileSample> samples, RoadVerticalAlignment alignment, double station) {
        OptionalDouble elevation = elevationAt(alignment, station);
        OptionalDouble grade = gradeAt(alignment, station);
        if (elevation.isPresent()) {
            samples.add(new ProfileSample(
                station,
                elevation.getAsDouble(),
                grade.orElse(0.0)
            ));
        }
    }

    private static List<CompiledSegment> compile(List<PointOfVerticalIntersection> pvis) {
        List<CompiledSegment> segments = new ArrayList<>();
        if (pvis.size() < 2) {
            return segments;
        }

        int n = pvis.size();
        double[] tangentGrades = new double[n - 1];
        for (int i = 0; i < n - 1; i++) {
            tangentGrades[i] = tangentGradePercent(pvis.get(i), pvis.get(i + 1));
        }

        double cursorStation = pvis.getFirst().getStation();
        double cursorElevation = pvis.getFirst().getElevation();

        for (int i = 0; i < n - 1; i++) {
            PointOfVerticalIntersection next = pvis.get(i + 1);
            double nextStation = next.getStation();
            double tangentEndStation = nextStation;
            Double curveLength = null;
            if (i + 1 < n - 1 && next.hasCurve()) {
                curveLength = next.getCurveLength();
                tangentEndStation = nextStation - curveLength * 0.5;
            }

            if (tangentEndStation > cursorStation + EPSILON) {
                double grade = tangentGrades[i];
                segments.add(new TangentSegment(cursorStation, tangentEndStation, cursorElevation, grade));
                cursorElevation += (grade / 100.0) * (tangentEndStation - cursorStation);
                cursorStation = tangentEndStation;
            }

            if (curveLength != null && curveLength > EPSILON) {
                double incoming = tangentGrades[i];
                double outgoing = tangentGrades[i + 1];
                double half = curveLength * 0.5;
                double bvc = nextStation - half;
                double evc = nextStation + half;
                double bvcElevation = next.getElevation() - (incoming / 100.0) * half;
                segments.add(new CurveSegment(
                    bvc,
                    nextStation,
                    evc,
                    bvcElevation,
                    incoming,
                    outgoing
                ));
                cursorStation = evc;
                cursorElevation = next.getElevation() + (outgoing / 100.0) * half;
            } else {
                cursorStation = nextStation;
                cursorElevation = next.getElevation();
            }
        }
        return segments;
    }
}
