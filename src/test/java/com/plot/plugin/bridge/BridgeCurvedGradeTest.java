package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePath.Point;
import com.plot.plugin.bridge.BridgePath.Shape;
import com.plot.plugin.bridge.BridgeProfile.Control;
import com.plot.plugin.bridge.BridgeSpans.Mark;
import com.plot.plugin.bridge.BridgeSpans.Zone;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.api.world.IBlockPlacementService.BlockWrite;
import net.minecraft.util.math.BlockPos;
import java.util.*;
import org.junit.jupiter.api.Test;
import static com.plot.plugin.bridge.BridgeProject.*;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeCurvedGradeTest {
    private static final Alignment PATH = new Alignment(Space.WORLD_XZ, -32, -4, 32, 4,
        new Shape(List.of(new Point(-9, -4), new Point(9, 4)), 12));
    private static final BridgeProfile GRADE = new BridgeProfile(66,
        List.of(new Control(300000, 68), new Control(700000, 62)));

    private static Design bridge(BridgeSpans spans) {
        return Design.draft("S").edit("S", PATH, 64, PRESETS.get(WALL), GRADE, spans);
    }

    private static Design reverse(Design d) {
        return d.edit(d.name(), d.alignment().reversed(), d.profile().endY(), d.section(),
            d.profile().reversed((int) d.elevation()), d.spans() == null ? null : d.spans().reversed());
    }

    private static BridgeSpans stations() {
        var marks = new ArrayList<>(BridgeSpans.equal(3, List.of()).mainSpan(500000).marks());
        marks.set(1, new Mark(marks.get(1).id(), 200000, true));
        return new BridgeSpans(marks, List.of());
    }

    @Test void partialReplayCannotSkipTheHigherStageByStartingWithAShaft() {
        var plan = BeamSectionTest.plan(bridge(stations()));
        var snapshot = plan.terrain();
        var site = new ApproachChecks.LandSite();
        var writes = BridgeBuild.writes(plan);
        var shafts = new ArrayList<BlockWrite>();
        var caps = new ArrayList<BlockWrite>();
        var deck = new ArrayList<BlockWrite>();
        for (int i = 0; i < writes.size(); i++) {
            switch (plan.roles().get(plan.writes().get(i))) {
                case PIER -> shafts.add(writes.get(i));
                case PIER_CAP -> caps.add(writes.get(i));
                case DECK_SURFACE -> deck.add(writes.get(i));
                default -> {}
            }
        }
        var placed = new HashMap<BlockPos, String>();
        BridgeSupports.Looking world = (cell, y) -> placed.get(new BlockPos(cell.x(), y, cell.z()));
        assertTrue(snapshot.stageReady(shafts, site, world));
        assertFalse(snapshot.stageReady(List.of(shafts.getFirst(), caps.getFirst()), site, world));
        shafts.forEach(w -> placed.put(w.pos(), w.blockId()));
        assertTrue(snapshot.stageReady(caps, site, world));
        var mixed = List.of(shafts.getFirst(), caps.getFirst(), deck.getFirst());
        assertFalse(snapshot.stageReady(mixed, site, world));
        assertFalse(snapshot.stageReady(mixed.reversed(), site, world));
        caps.forEach(w -> placed.put(w.pos(), w.blockId()));
        assertTrue(snapshot.stageReady(deck, site, world));
        placed.remove(caps.getLast().pos());
        assertFalse(snapshot.stageReady(mixed, site, world));
    }

    @Test void invalidCurvesAndSteepProfilesAreRejectedBeforeTerrainSampling() {
        assertEquals("path_bend", assertThrows(IllegalArgumentException.class, () ->
            new Alignment(Space.WORLD_XZ, -32, 0, -30, 2,
                new Shape(List.of(new Point(0, 0)), 0))).getMessage());
        assertEquals("path_crossing", assertThrows(IllegalArgumentException.class, () ->
            new Alignment(Space.WORLD_XZ, -24, -32, 24, -32,
                new Shape(List.of(new Point(24, 32), new Point(-24, 32)), 8))).getMessage());
        var d = bridge(stations());
        assertEquals("profile_grade", assertThrows(IllegalArgumentException.class, () ->
            BridgePlanner.prepare(d.edit("steep", PATH, 64, d.section(), new BridgeProfile(150, List.of())))).getMessage());
        for (int fraction : List.of(0, BridgeProfile.SCALE))
            assertThrows(IllegalArgumentException.class, () -> new Control(fraction, 64));
    }

    @Test void sBendPreservesWalkingHeightsAndLockedSupportsInBothDirections() {
        var d = bridge(stations());
        var plan = BeamSectionTest.plan(d);
        var back = BeamSectionTest.plan(reverse(d));
        assertEquals(plan.roles(), back.roles());
        assertEquals(plan.writeHash(), back.writeHash());
        assertEquals(d.spans(), reverse(reverse(d)).spans());
        var flat = BeamSectionTest.plan(d.edit("flat", PATH, 64, d.section(), null, d.spans()));
        var path = BridgePath.construction(PATH, d.section().width());
        var deck = new HashMap<Cell, Integer>();
        plan.roles().forEach((w, role) -> {
            if (role == Role.DECK_SURFACE) assertNull(deck.put(new Cell(w.x(), w.z()), w.y() + 1));
        });
        assertFalse(deck.isEmpty());
        assertEquals(flat.count(Role.DECK_SURFACE), deck.size());
        flat.roles().forEach((w, role) -> {
            if (role == Role.DECK_SURFACE) assertTrue(deck.containsKey(new Cell(w.x(), w.z())));
        });
        deck.forEach((c, y) -> {
            double r = path.nearestStation(c.x(), c.z()) / path.length();
            double expected = r < .3 ? 64 + 4 * r / .3
                : r < .7 ? 68 - 6 * (r - .3) / .4 : 62 + 4 * (r - .7) / .3;
            assertEquals(Math.round(expected), y.longValue(), c::toString);
            assertTrue(Math.abs(deck.getOrDefault(new Cell(c.x() + 1, c.z()), y) - y) <= 1);
            assertTrue(Math.abs(deck.getOrDefault(new Cell(c.x(), c.z() + 1), y) - y) <= 1);
        });
        assertEquals(62, Collections.min(deck.values()));
        assertEquals(68, Collections.max(deck.values()));
        var supports = plan.terrain().layout().stations();
        assertEquals(2, supports.size());
        for (int i = 0; i < 2; i++) {
            var p = path.at(path.length() * (i == 0 ? .2 : .75)).point();
            var cell = new Cell((int) Math.floor(p.x()), (int) Math.floor(p.z()));
            assertTrue(supports.get(i).cap().contains(cell));
            assertTrue(supports.get(i).feet().contains(cell));
        }
    }

    @Test void avoidingCapEdgeKeepsLockedStationAndPhysicalSideOnReverse() {
        var spans = stations();
        var layout = BridgePlanner.prepare(bridge(spans)).supports();
        var cap = layout.stations().getLast().cap();
        var edge = cap.stream().max(Comparator.comparingInt(Cell::z).thenComparingInt(Cell::x)).orElseThrow();
        var zone = new Zone(edge.x(), edge.z(), edge.x(), edge.z(), null, null);
        var blocked = new BridgeSpans(spans.marks(), List.of(zone));
        var d = bridge(blocked);
        assertEquals("span_zone", assertThrows(IllegalArgumentException.class, () -> BridgePlanner.prepare(d)).getMessage());
        var proposed = blocked.avoid(d);
        assertEquals(spans.marks().get(1), proposed.marks().get(1));
        assertEquals(spans.marks().get(2).id(), proposed.marks().get(2).id());
        assertNotEquals(spans.marks().get(2).fraction(), proposed.marks().get(2).fraction());
        assertEquals(proposed.reversed(), blocked.reversed().avoid(reverse(d)));
        var next = BeamSectionTest.plan(bridge(proposed));
        assertFalse(next.terrain().layout().stations().getLast().cap().contains(edge));
        var locked = new BridgeSpans(spans.marks().stream()
            .map(m -> new Mark(m.id(), m.fraction(), true)).toList(), List.of(zone));
        assertEquals("span_locked", assertThrows(IllegalArgumentException.class,
            () -> locked.avoid(bridge(locked))).getMessage());
    }
}
