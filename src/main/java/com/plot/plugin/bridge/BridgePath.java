package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.Alignment;
import java.util.*;

/** Horizontal arc length in world XZ. Positive normal (-tz,tx) is the first band side. */
public final class BridgePath {
    static final int MAX_INTERIOR = 62;
    static final int MAX_SAMPLES = 1024;
    private static final double EPS = 1e-8;

    public record Point(double x, double z) {
        public Point {
            if (!Double.isFinite(x) || !Double.isFinite(z) || Math.abs(x) > 30_000_000 || Math.abs(z) > 30_000_000)
                throw new IllegalArgumentException("bounds");
        }
        Point shift(double dx, double dz) { return new Point(x + dx, z + dz); }
        double distance(Point p) { return Math.hypot(x - p.x, z - p.z); }
    }

    public record Shape(List<Point> via, double radius) {
        public Shape {
            via = List.copyOf(via);
            if (via.isEmpty() || via.size() > MAX_INTERIOR || !Double.isFinite(radius)
                || radius < 0 || radius > BridgeProject.MAX_LENGTH) throw new IllegalArgumentException("alignment");
        }
        Shape reversed() { return new Shape(via.reversed(), radius); }
    }

    record Frame(double station, Point point, double tx, double tz, double curvature, double miter) {
        Point offset(double u) { return point.shift(-tz * u * miter, tx * u * miter); }
    }

    private record Piece(double start, Point origin, double heading, double length, double curvature) {
        Frame at(double s) {
            double angle = heading + curvature * s;
            double tx = Math.cos(angle), tz = Math.sin(angle);
            Point p = curvature == 0 ? origin.shift(tx * s, tz * s)
                : origin.shift((tz - Math.sin(heading)) / curvature, (Math.cos(heading) - tx) / curvature);
            return new Frame(start + s, p, tx, tz, curvature, 1);
        }
    }

    private final List<Piece> pieces = new ArrayList<>();
    private final List<Frame> samples;
    private double length;

    static BridgePath resolve(Alignment a, double width) {
        return new BridgePath(new Point(a.x1(), a.z1()), new Point(a.x2(), a.z2()), a.shape(), width);
    }

    private static Point vertex(Alignment a, int i) {
        if (i == 0) return new Point(a.x1(), a.z1());
        if (i > a.shape().via().size()) return new Point(a.x2(), a.z2());
        return a.shape().via().get(i - 1);
    }

    /** Snap only transverse coordinates of exactly cardinal legs, before fitting fillets.
     * Each join has a single shared point. Keep the editable alignment untouched. */
    static Point constructionVertex(Alignment a, int i, double width) {
        var p = vertex(a, i);
        var prev = i > 0 ? vertex(a, i - 1) : null;
        var next = i <= a.shape().via().size() ? vertex(a, i + 1) : null;
        double x = p.x, z = p.z, half = width / 2;
        if ((prev != null && prev.x == x) || (next != null && next.x == x))
            x = Math.floor(x - half + .5) + half;
        if ((prev != null && prev.z == z) || (next != null && next.z == z))
            z = Math.floor(z - half + .5) + half;
        return new Point(x, z);
    }

    static BridgePath construction(Alignment a, double width) {
        if (a.shape() == null) return resolve(a, width);
        int last = a.shape().via().size() + 1;
        var via = new ArrayList<Point>();
        var start = constructionVertex(a, 0, width);
        var prev = start;
        for (int i = 1; i <= last; i++) {
            var p = constructionVertex(a, i, width);
            var raw = vertex(a, i);
            var before = vertex(a, i - 1);
            if ((p.x - prev.x) * (raw.x - before.x) + (p.z - prev.z) * (raw.z - before.z) <= 0)
                throw new IllegalArgumentException("path_bend");
            if (i < last) via.add(p);
            prev = p;
        }
        return new BridgePath(start, prev, new Shape(via, a.shape().radius()), width);
    }

    static double constructionLength(Alignment a, double width) {
        return a.shape() == null ? a.length() : construction(a, width).length();
    }

    BridgePath(Point start, Point end, Shape shape, double width) {
        var points = new ArrayList<Point>();
        points.add(start);
        if (shape != null) points.addAll(shape.via());
        points.add(end);
        double radius = shape == null ? 0 : shape.radius();
        int n = points.size();
        if (new HashSet<>(points).size() != n) throw new IllegalArgumentException("alignment");
        double[] angle = new double[n - 1], trim = new double[n], turn = new double[n];
        for (int i = 0; i < n - 1; i++) {
            Point p = points.get(i), q = points.get(i + 1);
            if (p.distance(q) <= EPS) throw new IllegalArgumentException("alignment");
            angle[i] = Math.atan2(q.z - p.z, q.x - p.x);
            if (i == 0) continue;
            double delta = angle[i] - angle[i - 1];
            turn[i] = Math.atan2(Math.sin(delta), Math.cos(delta));
            if (Math.abs(turn[i]) < EPS) turn[i] = 0;
            if (Math.abs(turn[i]) > Math.toRadians(150)) throw new IllegalArgumentException("path_bend");
            trim[i] = radius * Math.tan(Math.abs(turn[i]) / 2);
            if (trim[i] > 0 && radius <= width / 2 + .5) throw new IllegalArgumentException("path_bend");
        }
        var frames = new ArrayList<Frame>();
        for (int i = 0; i < n - 1; i++) {
            Point p = points.get(i);
            double run = p.distance(points.get(i + 1)) - trim[i] - trim[i + 1];
            if (run <= EPS) throw new IllegalArgumentException("path_bend");
            double heading = angle[i];
            Point origin = p.shift(Math.cos(heading) * trim[i], Math.sin(heading) * trim[i]);
            Piece line = append(origin, heading, run, 0);
            if (i == 0) frames.add(line.at(0));
            var exit = line.at(run);
            double bend = turn[i + 1];
            if (bend == 0) {
                frames.add(exit);
            } else if (radius == 0) {
                double bisector = heading + bend / 2;
                double miter = 1 / Math.cos(bend / 2);
                if (miter > 2 + EPS) throw new IllegalArgumentException("path_bend");
                frames.add(new Frame(length, points.get(i + 1), Math.cos(bisector), Math.sin(bisector), 0, miter));
            } else {
                var arc = append(exit.point(), heading, radius * Math.abs(bend), Math.copySign(1 / radius, bend));
                // Bound sagitta at the outer edge as well as the centerline.
                double maxAngle = 2 * Math.acos(1 - .15 / (radius + width / 2));
                int steps = (int) Math.ceil(Math.abs(bend) / maxAngle);
                if (frames.size() + steps + 1 > MAX_SAMPLES) throw new IllegalArgumentException("budget");
                for (int j = 0; j <= steps; j++) frames.add(arc.at(arc.length() * j / steps));
            }
        }
        if (frames.size() > MAX_SAMPLES) throw new IllegalArgumentException("budget");
        samples = List.copyOf(frames);
        validateOutline(width);
    }

    private Piece append(Point p, double heading, double run, double curvature) {
        Piece piece = new Piece(length, p, heading, run, curvature);
        pieces.add(piece);
        length += run;
        if (length > BridgeProject.MAX_LENGTH) throw new IllegalArgumentException("alignment");
        return piece;
    }

    double length() { return length; }
    List<Frame> frames() { return samples; }

    double nearestStation(int x, int z) {
        double closest = Double.POSITIVE_INFINITY, station = 0;
        var frames = samples;
        for (int i = 1; i < frames.size(); i++) {
            var a = frames.get(i - 1);
            var b = frames.get(i);
            double dx = b.point().x() - a.point().x(), dz = b.point().z() - a.point().z();
            double vx = x + .5 - a.point().x(), vz = z + .5 - a.point().z();
            double t = Math.clamp((vx * dx + vz * dz) / (dx * dx + dz * dz), 0, 1);
            double distance = Math.hypot(vx - t * dx, vz - t * dz);
            if (distance < closest) {
                closest = distance;
                station = a.station() + t * (b.station() - a.station());
            }
        }
        return station;
    }

    Frame at(double station) {
        if (!Double.isFinite(station) || station < 0 || station > length)
            throw new IllegalArgumentException("station");
        // A pier on a sharp join uses the same bisector in either traversal direction.
        for (var frame : samples)
            if (frame.miter() > 1 && Math.abs(frame.station() - station) <= EPS) return frame;
        for (var piece : pieces) if (station <= piece.start + piece.length)
            return piece.at(station - piece.start);
        return pieces.getLast().at(pieces.getLast().length());
    }

    private void validateOutline(double width) {
        var boundary = new ArrayList<Point>();
        for (var f : samples) boundary.add(f.offset(width / 2));
        if (width > 0) {
            for (var f : samples.reversed()) boundary.add(f.offset(-width / 2));
            for (int i = 1; i < samples.size(); i++) {
                Frame a = samples.get(i - 1), b = samples.get(i);
                for (double u : new double[]{-width / 2, width / 2}) {
                    Point p = a.offset(u), q = b.offset(u);
                    if ((q.x - p.x) * (b.point.x - a.point.x) + (q.z - p.z) * (b.point.z - a.point.z) <= EPS)
                        throw new IllegalArgumentException("path_bend");
                }
            }
            boundary.add(boundary.getFirst());
        }
        for (int i = 1; i < boundary.size(); i++) for (int j = i + 2; j < boundary.size(); j++) {
            if (width > 0 && i == 1 && j == boundary.size() - 1) continue;
            var a = boundary.get(i - 1);
            var b = boundary.get(i);
            var c = boundary.get(j - 1);
            var d = boundary.get(j);
            if (java.awt.geom.Line2D.linesIntersect(a.x, a.z, b.x, b.z, c.x, c.z, d.x, d.z))
                throw new IllegalArgumentException("path_crossing");
        }
    }
}
