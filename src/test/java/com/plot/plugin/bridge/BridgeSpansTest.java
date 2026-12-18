package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeSpans.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.plot.plugin.bridge.BridgeProject.*;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeSpansTest {
    static Design bridge(BridgeSpans spans) {
        return Design.draft("spans").edit("spans", new Alignment(Space.WORLD_XZ, 0, 0, 48, 0),
            64, PRESETS.get(WALL), null, spans);
    }

    @Test void mainSpanAndManualIdentitySurvivePersistenceAndReversal(@TempDir java.nio.file.Path dir) throws Exception {
        var spans = BridgeSpans.equal(3, List.of()).mainSpan(500000);
        assertEquals(List.of(0, 250000, 750000, 1000000), spans.marks().stream().map(Mark::fraction).toList());
        assertEquals(spans, spans.reversed().reversed());
        var d = bridge(spans);
        var layout = BridgePlanner.prepare(d).supports();
        assertTrue(layout.stations().getFirst().cap().contains(new Cell(12, 0)));
        assertTrue(layout.stations().getLast().cap().contains(new Cell(36, 0)));
        var store = new BridgeStore(dir, "spans", "spans.plot");
        var project = store.load().add(d);
        store.save(project);
        assertEquals(project, store.load());
        var asymmetric = new ArrayList<>(spans.marks());
        asymmetric.set(1, new Mark(asymmetric.get(1).id(), 200000, true));
        var manual = new BridgeSpans(asymmetric, spans.zones());
        d = bridge(manual);
        var reverse = d.edit("reverse", d.alignment().reversed(), 64, d.section(), null, manual.reversed());
        assertEquals(BeamSectionTest.plan(d).writes(), BeamSectionTest.plan(reverse).writes());
        assertThrows(IllegalArgumentException.class, () -> manual.mainSpan(500000));
    }

    @Test void edgeOfCapBlocksEvenWhenCenterIsOutsideAndSolverRespectsLocks() {
        var zone = new Zone(23, 3, 24, 3, null, null);
        var spans = BridgeSpans.equal(2, List.of(zone));
        var d = bridge(spans);
        assertEquals("span_zone", assertThrows(IllegalArgumentException.class,
            () -> BridgePlanner.prepare(d)).getMessage());
        var next = spans.avoid(d);
        assertEquals(next, spans.avoid(d));
        assertNotEquals(500000, next.marks().get(1).fraction());
        assertFalse(next.blocked(BridgePlanner.prepare(bridge(next)).supports().stations().getFirst().cap()));
        var marks = new ArrayList<>(spans.marks());
        marks.set(1, new Mark(marks.get(1).id(), 500000, true));
        var locked = new BridgeSpans(marks, spans.zones());
        assertEquals("span_locked", assertThrows(IllegalArgumentException.class, () -> locked.avoid(d)).getMessage());
        var impossible = new BridgeSpans(spans.marks(), List.of(new Zone(0, 0, 48, 0, null, null)));
        assertEquals("span_no_solution", assertThrows(IllegalArgumentException.class, () -> impossible.avoid(d)).getMessage());
    }

    @Test void clearanceChecksRealWritesAtHeightWithoutClearingWorld() {
        var blocked = new BridgeSpans(List.of(), List.of(new Zone(0, 0, 0, 0, 63, 63)));
        assertEquals("span_clearance", assertThrows(IllegalArgumentException.class,
            () -> BeamSectionTest.plan(bridge(blocked))).getMessage());
        var below = new BridgeSpans(List.of(), List.of(new Zone(0, 0, 0, 0, 50, 60)));
        assertEquals(BeamSectionTest.plan(bridge(null)).writes(), BeamSectionTest.plan(bridge(below)).writes());
    }
}
