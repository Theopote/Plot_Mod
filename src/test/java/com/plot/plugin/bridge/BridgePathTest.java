package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePath.*;
import com.plot.plugin.bridge.BridgeProject.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class BridgePathTest {
    private static Alignment alignment(double radius, Point... via) {
        return new Alignment(Space.WORLD_XZ, -30, 0, 0, 30, new Shape(List.of(via), radius));
    }

    @Test void quarterCircleArcLengthStationAndBoundedSagitta() {
        var a = alignment(12, new Point(0, 0));
        var path = BridgePath.resolve(a, 7);
        assertEquals(36 + 6 * Math.PI, path.length(), 1e-9);
        assertEquals(path.length(), a.length(), 1e-9);
        var mid = path.at(path.length() / 2);
        assertEquals(-12 + 12 / Math.sqrt(2), mid.point().x(), 1e-9);
        assertEquals(12 - 12 / Math.sqrt(2), mid.point().z(), 1e-9);
        assertEquals(1.0 / 12, mid.curvature(), 1e-10);
        assertEquals(1, Math.hypot(mid.tx(), mid.tz()), 1e-10);
        for (int i = 1; i < path.frames().size(); i++) {
            var p = path.frames().get(i - 1);
            var q = path.frames().get(i);
            assertTrue(q.station() > p.station());
            for (double u : List.of(-3.5, 0.0, 3.5)) {
                var r = p.offset(u);
                var s = q.offset(u);
                var chord = new Point((r.x() + s.x()) / 2, (r.z() + s.z()) / 2);
                assertTrue(chord.distance(path.at((p.station() + q.station()) / 2).offset(u)) <= .150001);
            }
        }
    }

    @Test void reversedSCurveKeepsWorldPointsAndSwapsNormals() {
        var a = new Alignment(Space.WORLD_XZ, -20, -20, 20, 20,
            new Shape(List.of(new Point(0, -20), new Point(0, 20)), 8));
        var path = BridgePath.resolve(a, 7);
        var reverse = BridgePath.resolve(a.reversed(), 7);
        assertEquals(path.length(), reverse.length(), 1e-9);
        for (int i = 0; i <= 100; i++) {
            double ratio = i / 100.0;
            var p = path.at(path.length() * ratio);
            var q = reverse.at(reverse.length() * (1 - ratio));
            assertEquals(0, p.point().distance(q.point()), 1e-8);
            assertEquals(0, p.offset(3).distance(q.offset(-3)), 1e-8);
        }
        assertEquals(a, a.reversed().reversed());
    }

    @Test void invalidGeometryNeverFallsBackToChord() {
        assertThrows(IllegalArgumentException.class, () -> alignment(0, new Point(-30, 0)));
        assertThrows(IllegalArgumentException.class, () -> alignment(0, new Point(0, 30)));
        assertThrows(IllegalArgumentException.class, () -> alignment(32, new Point(0, 0)));
        assertThrows(IllegalArgumentException.class, () -> BridgePath.resolve(alignment(3, new Point(0, 0)), 7));
        assertThrows(IllegalArgumentException.class, () -> alignment(0, new Point(10, 20), new Point(-10, 20)));
        assertThrows(IllegalArgumentException.class, () -> new Point(Double.NaN, 0));
    }
}
