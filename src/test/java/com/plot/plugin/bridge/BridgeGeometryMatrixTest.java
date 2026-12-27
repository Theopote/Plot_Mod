package com.plot.plugin.bridge;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.plot.plugin.bridge.BridgeProject.*;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeGeometryMatrixTest {
    private record Cell(int x, int z) {}
    private record Voxel(int x, int y, int z) {}
    private record Target(Role role, String state) {}

    // Independent separating-axis test for positive-area overlap of a block and a beam strip.
    private record Strip(double x, double z, double endX, double endZ) {
        private static int bound(BigDecimal a, BigDecimal b, BigDecimal normal,
                                 double offset, double radius, boolean upper) {
            var center = (upper ? a.max(b) : a.min(b)).add(normal.multiply(BigDecimal.valueOf(offset)));
            var extent = normal.abs().multiply(BigDecimal.valueOf(radius));
            return (upper ? center.add(extent) : center.subtract(extent))
                .setScale(0, upper ? RoundingMode.CEILING : RoundingMode.FLOOR).intValueExact();
        }

        Set<Cell> layer(double offset, double halfWidth) {
            var cells = new HashSet<Cell>();
            // Preserve the actual binary endpoints, including sub-ULP corner overlaps.
            var ax = new BigDecimal(x);
            var az = new BigDecimal(z);
            var bx = new BigDecimal(endX);
            var bz = new BigDecimal(endZ);
            var dx = bx.subtract(ax);
            var dz = bz.subtract(az);
            var squared = dx.multiply(dx).add(dz.multiply(dz));
            var length = squared.sqrt(MathContext.DECIMAL128);
            var nx = dz.negate().divide(length, MathContext.DECIMAL128);
            var nz = dx.divide(length, MathContext.DECIMAL128);
            int left = bound(ax, bx, nx, offset, halfWidth, false);
            int right = bound(ax, bx, nx, offset, halfWidth, true);
            int first = bound(az, bz, nz, offset, halfWidth, false);
            int end = bound(az, bz, nz, offset, halfWidth, true);
            var reach = dx.abs().add(dz.abs()).multiply(BigDecimal.valueOf(.5));
            var low = length.multiply(BigDecimal.valueOf(offset - halfWidth)).subtract(reach);
            var high = length.multiply(BigDecimal.valueOf(offset + halfWidth)).add(reach);
            var limit = squared.add(reach);
            var start = reach.negate();
            for (int i = left; i < right; i++) {
                var u = BigDecimal.valueOf(i + .5).subtract(ax);
                for (int j = first; j < end; j++) {
                    var v = BigDecimal.valueOf(j + .5).subtract(az);
                    var along = u.multiply(dx).add(v.multiply(dz));
                    var across = v.multiply(dx).subtract(u.multiply(dz));
                    if (along.compareTo(start) > 0 && along.compareTo(limit) < 0
                            && across.compareTo(low) > 0 && across.compareTo(high) < 0)
                        cells.add(new Cell(i, j));
                }
            }
            return cells;
        }
    }

    private static Map<Voxel, Target> targets(BridgePlacementPlan plan, int shiftX, int shiftZ) {
        var result = new HashMap<Voxel, Target>();
        for (var w : plan.writes()) {
            var p = new Voxel(w.x() - shiftX, w.y(), w.z() - shiftZ);
            assertNull(result.put(p, new Target(plan.roles().get(w), w.state())));
        }
        return result;
    }

    private static void compare(String label, Map<Voxel, Target> expected, Map<Voxel, Target> actual) {
        for (var entry : expected.entrySet())
            assertEquals(entry.getValue(), actual.get(entry.getKey()), () -> label + " " + entry.getKey());
        assertEquals(expected.size(), actual.size(), label);
    }

    private static void layer(String label, BridgePlacementPlan plan, int y, Set<Cell> expected, int components) {
        var cells = new HashSet<Cell>();
        for (var w : plan.writes()) if (w.y() == y) cells.add(new Cell(w.x(), w.z()));
        for (var c : expected) assertTrue(cells.contains(c), () -> label + " missing " + c + " Y=" + y);
        for (var c : cells) assertTrue(expected.contains(c), () -> label + " extra " + c + " Y=" + y);
        int groups = 0;
        var queue = new ArrayDeque<Cell>();
        while (!cells.isEmpty()) {
            groups++;
            queue.add(cells.iterator().next());
            while (!queue.isEmpty()) {
                var c = queue.remove();
                if (!cells.remove(c)) continue;
                queue.add(new Cell(c.x + 1, c.z));
                queue.add(new Cell(c.x - 1, c.z));
                queue.add(new Cell(c.x, c.z + 1));
                queue.add(new Cell(c.x, c.z - 1));
            }
        }
        assertEquals(components, groups, label + " Y=" + y);
    }

    @ParameterizedTest
    @ValueSource(doubles = {0, 30, 45, 60, 73.6, 90, 145})
    void referenceSectionsAndAnchors(double angle) {
        for (int width : List.of(3, 14)) for (int length : List.of(8, 96))
            verify(angle, length, SlabChecks.design(0, 0, length, 0, width, 2).section(), null);
        for (String id : List.of(BOX, TWIN)) for (int length : List.of(12, 64))
            verify(angle, length, PRESETS.get(id), null);
        var spans = BridgeSpans.equal(3, List.of()).mainSpan(500000);
        verify(angle, 48, PRESETS.get(WALL), spans);
        var marks = new ArrayList<>(spans.marks());
        marks.set(1, new BridgeSpans.Mark(marks.get(1).id(), 375000, true));
        verify(angle, 48, PRESETS.get(WALL), new BridgeSpans(marks, List.of()));
    }

    private static void verify(double angle, int length, Section section, BridgeSpans spans) {
        double radians = Math.toRadians(angle);
        double dx = angle == 90 ? 0 : Math.cos(radians), dz = Math.sin(radians);
        double x = .25, z = .125;
        double u = x + dx * length, v = z + dz * length;
        String label = section.structure() + " " + angle + " L=" + length + " W=" + section.width();
        var line = new Alignment(Space.WORLD_XZ, x, z, u, v);
        var design = Design.draft("matrix").edit("matrix", line, 64, section, null, spans);
        var plan = BeamSectionTest.plan(design);
        var expected = targets(plan, 0, 0);
        for (boolean reverse : List.of(false, true)) {
            for (int shift : List.of(0, -137)) {
                if (!reverse && shift == 0) continue;
                var shifted = new Alignment(Space.WORLD_XZ, x + shift, z + 2 * shift, u + shift, v + 2 * shift);
                var moved = design.edit("matrix", reverse ? shifted.reversed() : shifted, 64, section, null,
                    reverse && spans != null ? spans.reversed() : spans);
                compare(label + " reverse=" + reverse + " shift=" + shift,
                    expected, targets(BeamSectionTest.plan(moved), shift, 2 * shift));
            }
        }
        double half = section.width() / 2;
        double centerX = dx == 0 ? Math.floor(x - half + .5) + half : x;
        double centerZ = dz == 0 ? Math.floor(z - half + .5) + half : z;
        var strip = new Strip(centerX, centerZ, dx == 0 ? centerX : u, dz == 0 ? centerZ : v);
        var deck = strip.layer(0, half);
        layer(label, plan, 63, deck, 1);
        layer(label, plan, 62, deck, 1);
        if (spans != null) {
            var stations = plan.terrain().layout().stations();
            assertEquals(2, stations.size());
            for (int i = 0; i < 2; i++) {
                double distance = length * (double) spans.marks().get(i + 1).fraction() / BridgeSpans.SCALE;
                var center = new BridgeSupports.Cell((int) Math.floor(x + dx * distance),
                    (int) Math.floor(z + dz * distance));
                assertTrue(stations.get(i).cap().contains(center), label);
                assertTrue(stations.get(i).feet().contains(center), label);
            }
        }
        if (section.box() == null && section.twin() == null) return;
        int midX = (int) Math.floor(centerX + dx * length / 2);
        int midZ = (int) Math.floor(centerZ + dz * length / 2);
        var clear = new BridgeSpans(List.of(), List.of(new BridgeSpans.Zone(midX, midZ, midX, midZ, 59, 60)));
        var blocked = new BridgeSpans(List.of(), List.of(new BridgeSpans.Zone(midX, midZ, midX, midZ, 59, 62)));
        compare(label + " clearance", expected, targets(BeamSectionTest.plan(
            design.edit("clear", line, 64, section, null, clear)), 0, 0));
        assertEquals("span_clearance", assertThrows(IllegalArgumentException.class, () ->
            BeamSectionTest.plan(design.edit("blocked", line, 64, section, null, blocked))).getMessage(), label);
        for (int y = 58; y <= 61; y++) {
            boolean flange = y == 58 || y == 61;
            if (section.box() != null && flange) layer(label, plan, y, strip.layer(0, 3.5), 1);
            else {
                double radius = flange ? 1.5 : .5;
                var webs = strip.layer(-3, radius);
                webs.addAll(strip.layer(3, radius));
                layer(label, plan, y, webs, 2);
            }
        }
    }
}
