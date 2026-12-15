package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePlacementPlan.*;
import com.plot.plugin.bridge.BridgeProject.*;
import java.util.UUID;
import java.math.BigDecimal;

/** Pure scan conversion. Integer X/Z are cell boundaries, not cell centers. */
public final class SlabPlanner {
    public static final int MAX_COLUMNS = 4096;
    public static final int MAX_WRITES = 8192;
    static final int MAX_ROWS = 1024;

    public record Point(double x, double z) {}
    public record Palette(String surface, String body) {}

    public interface Site {
        void checkColumn(int x, int z, int bottom, int top);
        String verifyMaterial(String spec);
    }

    private SlabPlanner() {}

    public static Palette palette(Design d, Site site) {
        var materials = d.section().materials();
        return new Palette(site.verifyMaterial(materials.get(Role.DECK_SURFACE)),
            site.verifyMaterial(materials.get(Role.DECK_BODY)));
    }

    public static Point[] outline(Design d) {
        Alignment a = d.alignment();
        if (a == null) throw new IllegalArgumentException("path_required");
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        double x = swap ? a.x2() : a.x1(), z = swap ? a.z2() : a.z1();
        double u = swap ? a.x1() : a.x2(), v = swap ? a.z1() : a.z2();
        double half = d.section().width() / 2;
        // Snap transverse origin only for cardinal directions, preserving exact odd/even widths.
        if (x == u) x = u = Math.floor(x - half + 0.5) + half;
        if (z == v) z = v = Math.floor(z - half + 0.5) + half;
        double nx = (z - v) / a.length() * half, nz = (u - x) / a.length() * half;
        return new Point[]{new Point(x + nx, z + nz), new Point(u + nx, v + nz),
            new Point(u - nx, v - nz), new Point(x - nx, z - nz)};
    }

    // Both sides of every section use the same four deck corners. Interpolate across the deck.
    static Point[] strip(Point[] deck, double width, double left, double right) {
        return new Point[]{across(deck[0], deck[3], left / width), across(deck[1], deck[2], left / width),
            across(deck[1], deck[2], right / width), across(deck[0], deck[3], right / width)};
    }

    private static Point across(Point a, Point b, double t) {
        if (t == 0) return a;
        if (t == 1) return b;
        double x = a.x + (b.x - a.x) * t, z = a.z + (b.z - a.z) * t;
        // Integral transverse grid boundaries must not expand by one cell due to division error.
        if (a.x == b.x) z = Math.rint(z);
        if (a.z == b.z) x = Math.rint(x);
        return new Point(x, z);
    }

    interface Row { void visit(int z, int start, int end); }

    // Sign of p + q * sqrt(lengthSquared), without rounding an irrational boundary.
    private static int sign(BigDecimal p, BigDecimal q, BigDecimal lengthSquared) {
        if (p.signum() == 0) return q.signum();
        if (q.signum() == 0 || p.signum() == q.signum()) return p.signum();
        return p.signum() * p.multiply(p).compareTo(q.multiply(q).multiply(lengthSquared));
    }

    // Round base + offset / length. The floating result is only a starting guess.
    private static int edge(BigDecimal base, BigDecimal offset, BigDecimal squared, double length, boolean upper) {
        return bound(base, offset, BigDecimal.ONE, squared, length, upper);
    }

    private static int bound(BigDecimal base, BigDecimal offset, BigDecimal count, BigDecimal squared,
                             double length, boolean upper) {
        int k = (int) Math.floor(base.doubleValue() / count.doubleValue() + offset.doubleValue() / length);
        offset = offset.multiply(count);
        while (sign(offset, base.subtract(BigDecimal.valueOf(k).multiply(count)), squared) < 0) k--;
        while (sign(offset, base.subtract(BigDecimal.valueOf(k + 1).multiply(count)), squared) >= 0) k++;
        return upper && sign(offset, base.subtract(BigDecimal.valueOf(k).multiply(count)), squared) > 0 ? k + 1 : k;
    }

    // A cell overlaps a half-plane when its maximum projection is strictly positive.
    // Each inequality cuts a single prefix or suffix off a row.
    private record Cut(BigDecimal x, BigDecimal z, BigDecimal constant, BigDecimal radial) {
        int split(int lo, int hi, int row, BigDecimal squared) {
            BigDecimal c = constant.add(z.multiply(BigDecimal.valueOf(row + (z.signum() > 0 ? 1 : 0))));
            boolean increasing = x.signum() > 0;
            while (lo < hi) {
                int mid = lo + (hi - lo) / 2;
                BigDecimal p = c.add(x.multiply(BigDecimal.valueOf(mid + (increasing ? 1 : 0))));
                if ((sign(p, radial, squared) > 0) == increasing) hi = mid;
                else lo = mid + 1;
            }
            return lo;
        }
    }

    // Strict separating-axis overlap on X, Z, longitudinal and transverse axes.
    // The two end planes come directly from the path, never interpolated strip vertices.
    static void scan(Alignment a, double width, BridgePlanner.Band band, Point[] polygon, Row row) {
        for (Point p : polygon)
            if (!(Math.abs(p.x) <= 30_000_000 && Math.abs(p.z) <= 30_000_000))
                throw new IllegalArgumentException("bounds");
        if (BridgePlanner.cardinal(a)) {
            int left = (int) Math.floor(Math.min(polygon[0].x, polygon[2].x));
            int right = (int) Math.ceil(Math.max(polygon[0].x, polygon[2].x));
            int first = (int) Math.floor(Math.min(polygon[0].z, polygon[2].z));
            int end = (int) Math.ceil(Math.max(polygon[0].z, polygon[2].z));
            if (end - first > MAX_ROWS) throw new IllegalArgumentException("budget");
            for (int z = first; z < end; z++) row.visit(z, left, right);
            return;
        }
        boolean swap = a.x1() > a.x2();
        BigDecimal ax = new BigDecimal(swap ? a.x2() : a.x1()), az = new BigDecimal(swap ? a.z2() : a.z1());
        BigDecimal bx = new BigDecimal(swap ? a.x1() : a.x2()), bz = new BigDecimal(swap ? a.z1() : a.z2());
        BigDecimal dx = bx.subtract(ax), dz = bz.subtract(az);
        BigDecimal squared = dx.multiply(dx).add(dz.multiply(dz));
        BigDecimal low = BigDecimal.valueOf(width / 2 - band.start() - band.width());
        BigDecimal high = BigDecimal.valueOf(width / 2 - band.start());
        BigDecimal x1 = dz.negate().multiply(low), x2 = dz.negate().multiply(high);
        int left = edge(ax, x1.min(x2), squared, a.length(), false);
        int right = edge(bx, x1.max(x2), squared, a.length(), true);
        int first = edge(az.min(bz), dx.multiply(low), squared, a.length(), false);
        int end = edge(az.max(bz), dx.multiply(high), squared, a.length(), true);
        if (left < -30_000_000 || right > 30_000_000 || first < -30_000_000 || end > 30_000_000)
            throw new IllegalArgumentException("bounds");
        if (end - first > MAX_ROWS) throw new IllegalArgumentException("budget");
        BigDecimal dot = ax.multiply(dx).add(az.multiply(dz));
        BigDecimal cross = az.multiply(dx).subtract(ax.multiply(dz));
        Cut[] cuts = {
            new Cut(dx, dz, dot.negate(), BigDecimal.ZERO),
            new Cut(dx.negate(), dz.negate(), dot.add(squared), BigDecimal.ZERO),
            new Cut(dz.negate(), dx, cross.negate(), low.negate()),
            new Cut(dz, dx.negate(), cross, high)
        };
        rows(row, squared, left, right, first, end, cuts);
    }

    private static void rows(Row row, BigDecimal squared, int left, int right, int first, int end, Cut[] cuts) {
        for (int z = first; z < end; z++) {
            int lo = left, hi = right;
            for (Cut cut : cuts) {
                if (cut.x.signum() == 0) continue; // Already bounded by the Z interval.
                int split = cut.split(lo, hi, z, squared);
                if (cut.x.signum() > 0) lo = split;
                else hi = split;
            }
            if (lo < hi) row.visit(z, lo, hi);
        }
    }

    // Station i/n is kept rational. The same four axes and strict cuts are used for
    // local rectangles. The snapped deck axis is shared by all cardinal supports.
    static void support(Design design, int i, int n, double u, int width, int depth, Row row) {
        Alignment a = design.alignment();
        Point[] deck = outline(design);
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        double x = swap ? a.x2() : a.x1(), z = swap ? a.z2() : a.z1();
        double ex = swap ? a.x1() : a.x2(), ez = swap ? a.z1() : a.z2();
        if (x == ex) x = ex = (deck[0].x + deck[3].x) / 2;
        if (z == ez) z = ez = (deck[0].z + deck[3].z) / 2;
        BigDecimal ax = new BigDecimal(x), az = new BigDecimal(z);
        BigDecimal dx = new BigDecimal(ex).subtract(ax), dz = new BigDecimal(ez).subtract(az);
        BigDecimal count = BigDecimal.valueOf(n), index = BigDecimal.valueOf(i);
        BigDecimal cx = ax.multiply(count).add(dx.multiply(index));
        BigDecimal cz = az.multiply(count).add(dz.multiply(index));
        BigDecimal squared = dx.multiply(dx).add(dz.multiply(dz));
        BigDecimal half = BigDecimal.valueOf(depth / 2.0);
        BigDecimal low = BigDecimal.valueOf(u - width / 2.0), high = BigDecimal.valueOf(u + width / 2.0);
        BigDecimal dot = cx.multiply(dx).add(cz.multiply(dz));
        BigDecimal cross = az.multiply(dx).subtract(ax.multiply(dz));
        BigDecimal x1 = dz.negate().multiply(low), x2 = dz.negate().multiply(high);
        BigDecimal hx = dx.multiply(half), hz = dz.abs().multiply(half);
        int left = bound(cx, x1.min(x2).subtract(hx), count, squared, a.length(), false);
        int right = bound(cx, x1.max(x2).add(hx), count, squared, a.length(), true);
        int first = bound(cz, dx.multiply(low).subtract(hz), count, squared, a.length(), false);
        int end = bound(cz, dx.multiply(high).add(hz), count, squared, a.length(), true);
        BigDecimal nx = dx.multiply(count), nz = dz.multiply(count);
        Cut[] cuts = {
            new Cut(nx, nz, dot.negate(), half.multiply(count)),
            new Cut(nx.negate(), nz.negate(), dot, half.multiply(count)),
            new Cut(dz.negate(), dx, cross.negate(), low.negate()),
            new Cut(dz, dx.negate(), cross, high)
        };
        rows(row, squared, left, right, first, end, cuts);
    }

    /**
     * Positive-area raster of a longitudinal segment [s0, s1] along the normalized path
     * (path length units from the normalized start). Same strict cuts as {@link #support}.
     */
    static void along(Design design, double s0, double s1, double u, int width, Row row) {
        if (!(s1 > s0)) throw new IllegalArgumentException("abutment");
        Alignment a = design.alignment();
        Point[] deck = outline(design);
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        double x = swap ? a.x2() : a.x1(), z = swap ? a.z2() : a.z1();
        double ex = swap ? a.x1() : a.x2(), ez = swap ? a.z1() : a.z2();
        if (x == ex) x = ex = (deck[0].x + deck[3].x) / 2;
        if (z == ez) z = ez = (deck[0].z + deck[3].z) / 2;
        double length = a.length();
        BigDecimal ax = new BigDecimal(x), az = new BigDecimal(z);
        BigDecimal dx = new BigDecimal(ex).subtract(ax), dz = new BigDecimal(ez).subtract(az);
        BigDecimal squared = dx.multiply(dx).add(dz.multiply(dz));
        BigDecimal low = BigDecimal.valueOf(u - width / 2.0), high = BigDecimal.valueOf(u + width / 2.0);
        BigDecimal cross = az.multiply(dx).subtract(ax.multiply(dz));
        BigDecimal len = BigDecimal.valueOf(length);
        // (p-a)·(dx,dz) ∈ [s0/L, s1/L] · squared  ≡  [s0·L, s1·L]
        BigDecimal alongLo = BigDecimal.valueOf(s0).multiply(squared).divide(len, java.math.MathContext.DECIMAL128);
        BigDecimal alongHi = BigDecimal.valueOf(s1).multiply(squared).divide(len, java.math.MathContext.DECIMAL128);
        BigDecimal originDot = ax.multiply(dx).add(az.multiply(dz));
        BigDecimal x1 = dz.negate().multiply(low), x2 = dz.negate().multiply(high);
        BigDecimal hx = dx.multiply(BigDecimal.valueOf(Math.max(s1 - s0, 0) / 2));
        BigDecimal hz = dz.abs().multiply(BigDecimal.valueOf(Math.max(s1 - s0, 0) / 2));
        BigDecimal mid = BigDecimal.valueOf((s0 + s1) / (2 * length));
        BigDecimal cx = ax.add(dx.multiply(mid)), cz = az.add(dz.multiply(mid));
        int left = edge(cx, x1.min(x2).subtract(hx), squared, length, false);
        int right = edge(cx, x1.max(x2).add(hx), squared, length, true);
        int first = edge(cz, dx.multiply(low).subtract(hz), squared, length, false);
        int end = edge(cz, dx.multiply(high).add(hz), squared, length, true);
        if (BridgePlanner.cardinal(a)) {
            double t0 = s0 / length, t1 = s1 / length;
            Point[] seg = {
                across(deck[0], deck[1], t0), across(deck[0], deck[1], t1),
                across(deck[3], deck[2], t1), across(deck[3], deck[2], t0)
            };
            double dw = design.section().width();
            double leftT = dw / 2 + u - width / 2.0, rightT = leftT + width;
            Point[] poly = strip(seg, dw, leftT, rightT);
            int pl = (int) Math.floor(Math.min(Math.min(poly[0].x, poly[1].x), Math.min(poly[2].x, poly[3].x)));
            int pr = (int) Math.ceil(Math.max(Math.max(poly[0].x, poly[1].x), Math.max(poly[2].x, poly[3].x)));
            int pf = (int) Math.floor(Math.min(Math.min(poly[0].z, poly[1].z), Math.min(poly[2].z, poly[3].z)));
            int pe = (int) Math.ceil(Math.max(Math.max(poly[0].z, poly[1].z), Math.max(poly[2].z, poly[3].z)));
            if (pe - pf > MAX_ROWS) throw new IllegalArgumentException("budget");
            for (int rz = pf; rz < pe; rz++) row.visit(rz, pl, pr);
            return;
        }
        if (end - first > MAX_ROWS) throw new IllegalArgumentException("budget");
        Cut[] cuts = {
            new Cut(dx, dz, originDot.add(alongLo).negate(), BigDecimal.ZERO),
            new Cut(dx.negate(), dz.negate(), originDot.add(alongHi), BigDecimal.ZERO),
            new Cut(dz.negate(), dx, cross.negate(), low.negate()),
            new Cut(dz, dx.negate(), cross, high)
        };
        rows(row, squared, left, right, first, end, cuts);
    }

    public static BridgePlacementPlan plan(Design d, Key key, UUID job, Site site) {
        return BridgePlanner.plan(d, key, job, site);
    }
}
