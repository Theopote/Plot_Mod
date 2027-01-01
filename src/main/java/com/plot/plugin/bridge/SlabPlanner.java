package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePlacementPlan.*;
import com.plot.plugin.bridge.BridgeProject.*;
import java.util.UUID;
import java.math.BigDecimal;

/** Pure scan conversion. Integer X/Z are cell boundaries, not cell centers. */
public final class SlabPlanner {
    public static final int MAX_COLUMNS = 16384;
    public static final int MAX_WRITES = 65536;
    static final int MAX_ROWS = 2048;

    public record Point(double x, double z) {}
    public record Palette(String surface, String body) {}

    public interface Site {
        void checkColumn(int x, int z, int bottom, int top);
        String verifyMaterial(String spec);
        default String verifyDetailMaterial(String spec) { return verifyMaterial(spec); }
        /** Deck/cross-band surfaces may include rail ballast (gravel/sand). */
        default String verifyDeckMaterial(String spec) { return verifyMaterial(spec); }
    }

    private SlabPlanner() {}

    public static Palette palette(Design d, Site site) {
        var materials = d.section().materials();
        return new Palette(site.verifyDeckMaterial(materials.get(Role.DECK_SURFACE)),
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
     * Whole-unit lateral snap (girder rule): snap one edge, other = edge + integer width.
     * Allows ≤½-cell center shift when deck/abutment parity differs; never changes width.
     */
    private static double[] abutLateral(double deckWidth, int abutWidth) {
        double left = Math.floor((deckWidth - abutWidth) / 2.0);
        return new double[]{left, left + abutWidth};
    }

    /**
     * Continuous abutment end rectangle (normalized START or END), for canvas / tests.
     * Same endpoint±depth definition as {@link #endRect} — no length-ratio interpolation.
     */
    record Endpoint(double x, double z, double ox, double oz) {
        double project(int cx, int cz) { return (cx + 0.5 - x) * ox + (cz + 0.5 - z) * oz; }
    }

    /** The first and last tangent of a fillet lie on the original endpoint legs. */
    static Endpoint endpoint(Design design, boolean normalizedStart) {
        Alignment a = design.alignment();
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        boolean start = normalizedStart != swap;
        int last = a.shape().via().size() + 1;
        double width = design.section().width();
        var point = BridgePath.constructionVertex(a, start ? 0 : last, width);
        var neighbor = BridgePath.constructionVertex(a, start ? 1 : last - 1, width);
        double x = point.x(), z = point.z();
        double dx = x - neighbor.x(), dz = z - neighbor.z();
        double length = Math.hypot(dx, dz);
        if (length < 1e-8) throw new IllegalArgumentException("path_bend");
        return new Endpoint(x, z, dx / length, dz / length);
    }

    private static Endpoint bandEndpoint(Design design, boolean normalizedStart, int width) {
        var e = endpoint(design, normalizedStart);
        if (e.ox != 0 && e.oz != 0) return e;
        double deck = design.section().width();
        double shift = (deck - width) / 2.0 - abutLateral(deck, width)[0];
        if (normalizedStart) shift = -shift;
        return new Endpoint(e.x - e.oz * shift, e.z + e.ox * shift, e.ox, e.oz);
    }

    private static void curvedRows(Point[] outline, Row row) {
        var cells = new java.util.LinkedHashSet<BridgeSupports.Cell>();
        BridgeCurvedLayout.cover(cells, java.util.Arrays.stream(outline)
            .map(p -> new BridgePath.Point(p.x, p.z)).toArray(BridgePath.Point[]::new));
        for (var c : cells) row.visit(c.z(), c.x(), c.x() + 1);
    }
    static Point[] endOutline(Design design, boolean atNormalizedStart, int width, int depth) {
        if (depth < 1 || width < 1) throw new IllegalArgumentException("abutment");
        if (design.alignment().shape() != null) {
            var e = bandEndpoint(design, atNormalizedStart, width);
            double dx = -e.ox * depth, dz = -e.oz * depth;
            var p = atNormalizedStart ? orientedOutline(e.x, e.z, dx, dz, width / 2.0)
                : orientedOutline(e.x + dx, e.z + dz, -dx, -dz, width / 2.0);
            return new Point[]{p[3], p[2], p[1], p[0]};
        }
        Point[] deck = outline(design);
        double dw = design.section().width();
        if (BridgePlanner.cardinal(design.alignment())) {
            double[] lat = abutLateral(dw, width);
            Point[] seg = cardinalEndSeg(deck, design.alignment(), atNormalizedStart, depth);
            return strip(seg, dw, lat[0], lat[1]);
        }
        // Diagonal: continuous ±width/2 (voxel SAT is endRect); outline only.
        double leftT = dw / 2.0 - width / 2.0, rightT = leftT + width;
        double lx = deck[1].x - deck[0].x, lz = deck[1].z - deck[0].z;
        double edgeLen = Math.hypot(lx, lz);
        double t = depth / edgeLen;
        if (atNormalizedStart) {
            Point[] seg = {
                deck[0], across(deck[0], deck[1], t),
                across(deck[3], deck[2], t), deck[3]
            };
            return strip(seg, dw, leftT, rightT);
        }
        Point[] seg = {
            across(deck[0], deck[1], 1 - t), deck[1],
            deck[2], across(deck[3], deck[2], 1 - t)
        };
        return strip(seg, dw, leftT, rightT);
    }

    private static Point[] cardinalEndSeg(Point[] deck, Alignment a, boolean atNormalizedStart, int depth) {
        boolean alongX = a.z1() == a.z2();
        if (alongX) {
            double xStart = deck[0].x, xEnd = deck[1].x;
            double dir = Math.signum(xEnd - xStart);
            if (dir == 0) dir = 1;
            double x0, x1;
            if (atNormalizedStart) {
                x0 = xStart;
                x1 = xStart + dir * depth;
            } else {
                x0 = xEnd - dir * depth;
                x1 = xEnd;
            }
            return new Point[]{
                new Point(x0, deck[0].z), new Point(x1, deck[1].z),
                new Point(x1, deck[2].z), new Point(x0, deck[3].z)
            };
        }
        double zStart = deck[0].z, zEnd = deck[1].z;
        double dir = Math.signum(zEnd - zStart);
        if (dir == 0) dir = 1;
        double z0, z1;
        if (atNormalizedStart) {
            z0 = zStart;
            z1 = zStart + dir * depth;
        } else {
            z0 = zEnd - dir * depth;
            z1 = zEnd;
        }
        return new Point[]{
            new Point(deck[0].x, z0), new Point(deck[1].x, z1),
            new Point(deck[2].x, z1), new Point(deck[3].x, z0)
        };
    }

    /**
     * Positive-area raster of an abutment end wall of integer {@code depth} along the path.
     * Cardinal: endpoint ± depth + whole-unit lateral snap. Diagonal: full SAT via {@link #sign}/{@link #edge}.
     */
    static void endRect(Design design, boolean atNormalizedStart, int width, int depth, Row row) {
        if (depth < 1 || width < 1) throw new IllegalArgumentException("abutment");
        Alignment a = design.alignment();
        if (a.shape() != null) {
            curvedRows(endOutline(design, atNormalizedStart, width, depth), row);
            return;
        }
        Point[] deck = outline(design);
        double dw = design.section().width();
        double[] lat = abutLateral(dw, width);
        if (BridgePlanner.cardinal(a)) {
            Point[] poly = strip(cardinalEndSeg(deck, a, atNormalizedStart, depth), dw, lat[0], lat[1]);
            int pl = (int) Math.floor(Math.min(Math.min(poly[0].x, poly[1].x), Math.min(poly[2].x, poly[3].x)));
            int pr = (int) Math.ceil(Math.max(Math.max(poly[0].x, poly[1].x), Math.max(poly[2].x, poly[3].x)));
            int pf = (int) Math.floor(Math.min(Math.min(poly[0].z, poly[1].z), Math.min(poly[2].z, poly[3].z)));
            int pe = (int) Math.ceil(Math.max(Math.max(poly[0].z, poly[1].z), Math.max(poly[2].z, poly[3].z)));
            if (pe - pf > MAX_ROWS) throw new IllegalArgumentException("budget");
            for (int rz = pf; rz < pe; rz++) row.visit(rz, pl, pr);
            return;
        }
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        double x = swap ? a.x2() : a.x1(), z = swap ? a.z2() : a.z1();
        double ex = swap ? a.x1() : a.x2(), ez = swap ? a.z1() : a.z2();
        if (x == ex) x = ex = (deck[0].x + deck[3].x) / 2;
        if (z == ez) z = ez = (deck[0].z + deck[3].z) / 2;
        BigDecimal ax = new BigDecimal(x), az = new BigDecimal(z);
        BigDecimal dx = new BigDecimal(ex).subtract(ax), dz = new BigDecimal(ez).subtract(az);
        BigDecimal bx = ax.add(dx), bz = az.add(dz);
        BigDecimal squared = dx.multiply(dx).add(dz.multiply(dz));
        BigDecimal low = BigDecimal.valueOf(-width / 2.0), high = BigDecimal.valueOf(width / 2.0);
        BigDecimal cross = az.multiply(dx).subtract(ax.multiply(dz));
        BigDecimal originDot = ax.multiply(dx).add(az.multiply(dz));
        BigDecimal depthBd = BigDecimal.valueOf(depth);
        // START: 0 ≤ (P-P0)·D ≤ d√Q ; END: Q−d√Q ≤ (P-P0)·D ≤ Q
        Cut alongLo;
        Cut alongHi;
        if (atNormalizedStart) {
            alongLo = new Cut(dx, dz, originDot.negate(), BigDecimal.ZERO);
            alongHi = new Cut(dx.negate(), dz.negate(), originDot, depthBd);
        } else {
            alongLo = new Cut(dx, dz, originDot.add(squared).negate(), depthBd);
            alongHi = new Cut(dx.negate(), dz.negate(), originDot.add(squared), BigDecimal.ZERO);
        }
        double length = a.length();
        // True X/Z projection from rectangle corners (radical offsets) — world axes for full SAT.
        int left = Integer.MAX_VALUE, right = Integer.MIN_VALUE;
        int first = Integer.MAX_VALUE, end = Integer.MIN_VALUE;
        BigDecimal[] us = {low, high};
        if (atNormalizedStart) {
            for (BigDecimal u : us) {
                BigDecimal xNear = dz.negate().multiply(u), zNear = dx.multiply(u);
                BigDecimal xFar = depthBd.multiply(dx).add(xNear), zFar = depthBd.multiply(dz).add(zNear);
                left = Math.min(left, Math.min(edge(ax, xNear, squared, length, false),
                    edge(ax, xFar, squared, length, false)));
                right = Math.max(right, Math.max(edge(ax, xNear, squared, length, true),
                    edge(ax, xFar, squared, length, true)));
                first = Math.min(first, Math.min(edge(az, zNear, squared, length, false),
                    edge(az, zFar, squared, length, false)));
                end = Math.max(end, Math.max(edge(az, zNear, squared, length, true),
                    edge(az, zFar, squared, length, true)));
            }
        } else {
            // Outer at P1; inward = P1 - depth·D̂ expressed as base=P1, offset=-depth·D ± transverse.
            for (BigDecimal u : us) {
                BigDecimal xOuter = dz.negate().multiply(u), zOuter = dx.multiply(u);
                BigDecimal xIn = depthBd.multiply(dx).negate().add(xOuter);
                BigDecimal zIn = depthBd.multiply(dz).negate().add(zOuter);
                left = Math.min(left, Math.min(edge(bx, xOuter, squared, length, false),
                    edge(bx, xIn, squared, length, false)));
                right = Math.max(right, Math.max(edge(bx, xOuter, squared, length, true),
                    edge(bx, xIn, squared, length, true)));
                first = Math.min(first, Math.min(edge(bz, zOuter, squared, length, false),
                    edge(bz, zIn, squared, length, false)));
                end = Math.max(end, Math.max(edge(bz, zOuter, squared, length, true),
                    edge(bz, zIn, squared, length, true)));
            }
        }
        if (end - first > MAX_ROWS) throw new IllegalArgumentException("budget");
        Cut[] cuts = {
            alongLo, alongHi,
            new Cut(dz.negate(), dx, cross.negate(), low.negate()),
            new Cut(dz, dx.negate(), cross, high)
        };
        rows(row, squared, left, right, first, end, cuts);
    }

    /**
     * Positive-area raster of a local rectangle from origin along vector {@code (ax,az)}
     * (world length {@code |A|}) with transverse half-width {@code halfW}.
     * Reuses {@link #sign}/{@link #edge}/{@link #Cut}; does not alter {@link #endRect}/{@link #scan}/{@link #support}.
     */
    static void orientedRect(double ox, double oz, double ax, double az, double halfW, Row row) {
        if (!(halfW > 0) || !(Math.abs(ox) <= 30_000_000 && Math.abs(oz) <= 30_000_000))
            throw new IllegalArgumentException("abutment");
        if (ax == 0 && az == 0) throw new IllegalArgumentException("abutment");
        if (ax == 0 || az == 0) {
            double x0 = ox, z0 = oz, x1 = ox + ax, z1 = oz + az;
            double minX, maxX, minZ, maxZ;
            if (az == 0) { // along X
                minX = Math.min(x0, x1); maxX = Math.max(x0, x1);
                minZ = z0 - halfW; maxZ = z0 + halfW;
            } else {
                minZ = Math.min(z0, z1); maxZ = Math.max(z0, z1);
                minX = x0 - halfW; maxX = x0 + halfW;
            }
            int pl = (int) Math.floor(minX), pr = (int) Math.ceil(maxX);
            int pf = (int) Math.floor(minZ), pe = (int) Math.ceil(maxZ);
            if (pe - pf > MAX_ROWS) throw new IllegalArgumentException("budget");
            for (int rz = pf; rz < pe; rz++) row.visit(rz, pl, pr);
            return;
        }
        BigDecimal px = new BigDecimal(ox), pz = new BigDecimal(oz);
        BigDecimal dx = new BigDecimal(ax), dz = new BigDecimal(az);
        BigDecimal squared = dx.multiply(dx).add(dz.multiply(dz));
        double length = Math.sqrt(squared.doubleValue());
        BigDecimal low = BigDecimal.valueOf(-halfW), high = BigDecimal.valueOf(halfW);
        BigDecimal originDot = px.multiply(dx).add(pz.multiply(dz));
        BigDecimal cross = pz.multiply(dx).subtract(px.multiply(dz));
        BigDecimal bx = px.add(dx), bz = pz.add(dz);
        int left = Integer.MAX_VALUE, right = Integer.MIN_VALUE;
        int first = Integer.MAX_VALUE, end = Integer.MIN_VALUE;
        for (BigDecimal u : new BigDecimal[]{low, high}) {
            BigDecimal xNear = dz.negate().multiply(u), zNear = dx.multiply(u);
            left = Math.min(left, Math.min(edge(px, xNear, squared, length, false),
                edge(bx, xNear, squared, length, false)));
            right = Math.max(right, Math.max(edge(px, xNear, squared, length, true),
                edge(bx, xNear, squared, length, true)));
            first = Math.min(first, Math.min(edge(pz, zNear, squared, length, false),
                edge(bz, zNear, squared, length, false)));
            end = Math.max(end, Math.max(edge(pz, zNear, squared, length, true),
                edge(bz, zNear, squared, length, true)));
        }
        if (end - first > MAX_ROWS) throw new IllegalArgumentException("budget");
        Cut[] cuts = {
            new Cut(dx, dz, originDot.negate(), BigDecimal.ZERO),
            new Cut(dx.negate(), dz.negate(), originDot.add(squared), BigDecimal.ZERO),
            new Cut(dz.negate(), dx, cross.negate(), low.negate()),
            new Cut(dz, dx.negate(), cross, high)
        };
        rows(row, squared, left, right, first, end, cuts);
    }

    /** Continuous outline of the same local rectangle as {@link #orientedRect}. */
    static Point[] orientedOutline(double ox, double oz, double ax, double az, double halfW) {
        double len = Math.hypot(ax, az);
        if (len == 0) throw new IllegalArgumentException("abutment");
        double nx = -az / len * halfW, nz = ax / len * halfW;
        return new Point[]{
            new Point(ox - nx, oz - nz), new Point(ox + ax - nx, oz + az - nz),
            new Point(ox + ax + nx, oz + az + nz), new Point(ox + nx, oz + nz)
        };
    }

    /**
     * Landward step band {@code stepIndex} (1-based), run {@code run} along the path.
     * Longitudinal bounds use raw Alignment {@code D} and radical offsets (same core as
     * {@link #endRect}) — never a renormalized outline unit vector.
     * <ul>
     *   <li>START: {@code -(i·r)√Q ≤ (P−P0)·D ≤ -((i−1)·r)√Q}</li>
     *   <li>END: mirrored from P1 / Q</li>
     * </ul>
     * Transverse inherits abutment width (cardinal: abutLateral strip; diagonal: ±width/2).
     */
    static void stepBand(Design design, boolean atNormalizedStart, int width, int run, int stepIndex,
                         Row row) {
        if (run < 1 || width < 1 || stepIndex < 1) throw new IllegalArgumentException("abutment");
        Alignment a = design.alignment();
        if (a.shape() != null) {
            curvedRows(stepBandOutline(design, atNormalizedStart, width, run, stepIndex), row);
            return;
        }
        if (BridgePlanner.cardinal(a)) {
            // Exact axis unit from Alignment; lateral from snapped endOutline landward edge.
            Point[] poly = endOutline(design, atNormalizedStart, width, 1);
            Point landLeft, landRight;
            if (atNormalizedStart) {
                landLeft = poly[0];
                landRight = poly[3];
            } else {
                landLeft = poly[1];
                landRight = poly[2];
            }
            boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
            double x0 = swap ? a.x2() : a.x1(), z0 = swap ? a.z2() : a.z1();
            double x1 = swap ? a.x1() : a.x2(), z1 = swap ? a.z1() : a.z2();
            double dx = x1 - x0, dz = z1 - z0;
            double len = Math.hypot(dx, dz);
            double ox = atNormalizedStart ? -dx / len : dx / len;
            double oz = atNormalizedStart ? -dz / len : dz / len;
            double mx = (landLeft.x + landRight.x) / 2, mz = (landLeft.z + landRight.z) / 2;
            double half = Math.hypot(landRight.x - landLeft.x, landRight.z - landLeft.z) / 2;
            double sx = mx + ox * ((stepIndex - 1) * run);
            double sz = mz + oz * ((stepIndex - 1) * run);
            orientedRect(sx, sz, ox * run, oz * run, half, row);
            return;
        }
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        double x = swap ? a.x2() : a.x1(), z = swap ? a.z2() : a.z1();
        double ex = swap ? a.x1() : a.x2(), ez = swap ? a.z1() : a.z2();
        Point[] deck = outline(design);
        if (x == ex) x = ex = (deck[0].x + deck[3].x) / 2;
        if (z == ez) z = ez = (deck[0].z + deck[3].z) / 2;
        BigDecimal ax = new BigDecimal(x), az = new BigDecimal(z);
        BigDecimal dx = new BigDecimal(ex).subtract(ax), dz = new BigDecimal(ez).subtract(az);
        BigDecimal bx = ax.add(dx), bz = az.add(dz);
        BigDecimal squared = dx.multiply(dx).add(dz.multiply(dz));
        BigDecimal low = BigDecimal.valueOf(-width / 2.0), high = BigDecimal.valueOf(width / 2.0);
        BigDecimal cross = az.multiply(dx).subtract(ax.multiply(dz));
        BigDecimal originDot = ax.multiply(dx).add(az.multiply(dz));
        BigDecimal outerR = BigDecimal.valueOf((long) stepIndex * run);
        BigDecimal innerR = BigDecimal.valueOf((long) (stepIndex - 1) * run);
        Cut alongLo;
        Cut alongHi;
        if (atNormalizedStart) {
            // -(i·r)√Q ≤ (P−P0)·D ≤ -((i−1)·r)√Q  (endRect Cut convention)
            alongLo = new Cut(dx, dz, originDot.negate(), outerR); // · ≥ -outerR√Q
            alongHi = new Cut(dx.negate(), dz.negate(), originDot, innerR.negate()); // · ≤ -innerR√Q
        } else {
            // Q+(i−1)r√Q ≤ (P−P0)·D ≤ Q+i·r√Q
            alongLo = new Cut(dx, dz, originDot.add(squared).negate(), innerR.negate()); // · ≥ Q+inner√Q
            alongHi = new Cut(dx.negate(), dz.negate(), originDot.add(squared), outerR); // · ≤ Q+outer√Q
        }
        double length = a.length();
        int left = Integer.MAX_VALUE, right = Integer.MIN_VALUE;
        int first = Integer.MAX_VALUE, end = Integer.MIN_VALUE;
        BigDecimal[] us = {low, high};
        if (atNormalizedStart) {
            for (BigDecimal u : us) {
                BigDecimal xNear = dz.negate().multiply(u), zNear = dx.multiply(u);
                // Corners at radial -innerR and -outerR along D from P0
                BigDecimal xIn = dx.multiply(innerR).negate().add(xNear);
                BigDecimal zIn = dz.multiply(innerR).negate().add(zNear);
                BigDecimal xOut = dx.multiply(outerR).negate().add(xNear);
                BigDecimal zOut = dz.multiply(outerR).negate().add(zNear);
                left = Math.min(left, Math.min(edge(ax, xIn, squared, length, false),
                    edge(ax, xOut, squared, length, false)));
                right = Math.max(right, Math.max(edge(ax, xIn, squared, length, true),
                    edge(ax, xOut, squared, length, true)));
                first = Math.min(first, Math.min(edge(az, zIn, squared, length, false),
                    edge(az, zOut, squared, length, false)));
                end = Math.max(end, Math.max(edge(az, zIn, squared, length, true),
                    edge(az, zOut, squared, length, true)));
            }
        } else {
            for (BigDecimal u : us) {
                BigDecimal xNear = dz.negate().multiply(u), zNear = dx.multiply(u);
                BigDecimal xIn = dx.multiply(innerR).add(xNear);
                BigDecimal zIn = dz.multiply(innerR).add(zNear);
                BigDecimal xOut = dx.multiply(outerR).add(xNear);
                BigDecimal zOut = dz.multiply(outerR).add(zNear);
                left = Math.min(left, Math.min(edge(bx, xIn, squared, length, false),
                    edge(bx, xOut, squared, length, false)));
                right = Math.max(right, Math.max(edge(bx, xIn, squared, length, true),
                    edge(bx, xOut, squared, length, true)));
                first = Math.min(first, Math.min(edge(bz, zIn, squared, length, false),
                    edge(bz, zOut, squared, length, false)));
                end = Math.max(end, Math.max(edge(bz, zIn, squared, length, true),
                    edge(bz, zOut, squared, length, true)));
            }
        }
        if (end - first > MAX_ROWS) throw new IllegalArgumentException("budget");
        Cut[] cuts = {
            alongLo, alongHi,
            new Cut(dz.negate(), dx, cross.negate(), low.negate()),
            new Cut(dz, dx.negate(), cross, high)
        };
        rows(row, squared, left, right, first, end, cuts);
    }

    /** Continuous outline of {@link #stepBand} (preview / canvas). */
    static Point[] stepBandOutline(Design design, boolean atNormalizedStart, int width, int run,
                                   int stepIndex) {
        if (run < 1 || width < 1 || stepIndex < 1) throw new IllegalArgumentException("abutment");
        Alignment a = design.alignment();
        if (a.shape() != null) {
            var e = bandEndpoint(design, atNormalizedStart, width);
            double distance = (stepIndex - 1.0) * run;
            return orientedOutline(e.x + distance * e.ox, e.z + distance * e.oz,
                run * e.ox, run * e.oz, width / 2.0);
        }
        boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
        double x0 = swap ? a.x2() : a.x1(), z0 = swap ? a.z2() : a.z1();
        double x1 = swap ? a.x1() : a.x2(), z1 = swap ? a.z1() : a.z2();
        double dx = x1 - x0, dz = z1 - z0;
        double len = Math.hypot(dx, dz);
        double ux = dx / len, uz = dz / len;
        double nx = -uz, nz = ux;
        double half = width / 2.0;
        if (BridgePlanner.cardinal(a)) {
            Point[] poly = endOutline(design, atNormalizedStart, width, 1);
            Point landLeft = atNormalizedStart ? poly[0] : poly[1];
            Point landRight = atNormalizedStart ? poly[3] : poly[2];
            half = Math.hypot(landRight.x - landLeft.x, landRight.z - landLeft.z) / 2;
            double mx = (landLeft.x + landRight.x) / 2, mz = (landLeft.z + landRight.z) / 2;
            double ox = atNormalizedStart ? -ux : ux, oz = atNormalizedStart ? -uz : uz;
            return orientedOutline(mx + ox * ((stepIndex - 1) * run), mz + oz * ((stepIndex - 1) * run),
                ox * run, oz * run, half);
        }
        // Diagonal continuous: ±width/2 about path, landward radical bands as unit outline.
        double ox = atNormalizedStart ? -ux : ux, oz = atNormalizedStart ? -uz : uz;
        double px = atNormalizedStart ? x0 : x1, pz = atNormalizedStart ? z0 : z1;
        double sx = px + ox * ((stepIndex - 1) * run);
        double sz = pz + oz * ((stepIndex - 1) * run);
        return orientedOutline(sx, sz, ox * run, oz * run, half);
    }

    public static BridgePlacementPlan plan(Design d, Key key, UUID job, Site site) {
        return BridgePlanner.plan(d, key, job, site);
    }
}
