package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePath.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import java.awt.geom.Path2D;
import java.util.*;
import org.junit.jupiter.api.Test;
import static com.plot.plugin.bridge.BridgeProject.*;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeCurveTest {
    static Alignment bend(double radius) {
        return new Alignment(Space.WORLD_XZ, -30, 0, 0, 30, new Shape(List.of(new Point(0, 0)), radius));
    }

    @Test void cardinalLegsKeepExactWidthAndDoNotMoveEditablePoints() {
        for (int width : new int[]{5, 6, 7, 8}) {
            var a = bend(12);
            var path = BridgePath.construction(a, width);
            var cells = BridgeCurvedLayout.raster(path, width / 2.0, -width / 2.0);
            assertEquals(width, cells.stream().filter(c -> c.x() == -26).count());
            assertEquals(width, cells.stream().filter(c -> c.z() == 26).count());
            assertEquals(cells, BridgeCurvedLayout.raster(BridgePath.construction(a.reversed(), width),
                width / 2.0, -width / 2.0));
            assertEquals(new Point(0, 0), a.shape().via().getFirst());
        }
    }

    @Test void obliqueLegsAtLargeCoordinatesKeepTheirEndpoints() {
        double x = 28_000_000;
        var a = new Alignment(Space.WORLD_XZ, x, -x, x + 44, -x + 11,
            new Shape(List.of(new Point(x + 20, -x + .0001)), 6));
        var path = BridgePath.construction(a, 7);
        assertEquals(new Point(x, -x), path.frames().getFirst().point());
        assertEquals(BridgeCurvedLayout.raster(path, 3.5, -3.5),
            BridgeCurvedLayout.raster(BridgePath.construction(a.reversed(), 7), 3.5, -3.5));
    }

    @Test void snappedShortLegCannotReverse() {
        var a = new Alignment(Space.WORLD_XZ, 0, 0, .1, 20,
            new Shape(List.of(new Point(.1, 0)), 0));
        assertThrows(IllegalArgumentException.class, () -> BridgePath.construction(a, 6));
    }
    @Test void asymmetricRailStaysOnPhysicalSideAroundBothTurns() {
        var a = new Alignment(Space.WORLD_XZ, -20.5, -20.5, 20.5, 20.5,
            new Shape(List.of(new Point(0.5, -20.5), new Point(0.5, 20.5)), 10));
        var edge = new BridgeCrossSection.Band(BridgeCrossSection.Kind.EDGE, 1, "minecraft:stone");
        var walk = new BridgeCrossSection.Band(BridgeCrossSection.Kind.WALK, 5, "minecraft:smooth_stone");
        var cross = new BridgeCrossSection(BridgeCrossSection.Use.FOOT, List.of(edge, walk, edge),
            "minecraft:stone", null);
        var d = Design.draft("S").edit("S", a, 73, CrossSectionTest.section(cross));
        var reverse = d.edit("S", a.reversed(), 73, CrossSectionTest.section(cross.reversed()));
        var plan = BeamSectionTest.plan(d);
        assertTrue(plan.count(Role.RAILING) > 0);
        assertEquals(plan.writes(), BeamSectionTest.plan(reverse).writes());
    }
    @Test void persistenceAndLocalEnds(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var s = PRESETS.get(SLAB);
        var abut = new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.STRAIGHT_WALL, 5, 2,
            "minecraft:cobblestone");
        var section = new Section(s.structure(), 1, s.width(), s.thickness(), s.materials(), null, null, null, abut);
        var d = Design.draft("curve").edit("curve", bend(12), 64, section);
        var store = new BridgeStore(dir, "id", "curve.plot");
        var project = store.load().add(d);
        store.save(project);
        assertEquals(project, store.load());
        var plan = BeamSectionTest.plan(d);
        assertEquals(plan.writes(), BeamSectionTest.plan(d.edit("curve", bend(12).reversed(), 64, section)).writes());
        var start = BridgeApproach.rasterBand(d, true, 6, 4);
        var end = BridgeApproach.rasterBand(d, false, 6, 4);
        assertEquals(24, start.size());
        assertEquals(24, end.size());
        for (var c : start) assertEquals(-31 - c.x(), BridgeApproachAnalysis.stationIndex(c, d, true, 4));
        for (var c : end) assertEquals(c.z() - 30, BridgeApproachAnalysis.stationIndex(c, d, false, 4));
    }

    @Test void pierUsesStationTangent() {
        var s = PRESETS.get(SLAB);
        var pier = new SupportSpec(LayoutMode.MANUAL, 0, Pier.SINGLE, 2, 2, 0, 5, 2, 1,
            "minecraft:stone", "minecraft:cobblestone", false);
        var section = new Section(s.structure(), 2, s.width(), s.thickness(), s.materials(), null, null, pier);
        var d = Design.draft("curve").edit("curve", bend(12), 64, section);
        var cap = BridgePlanner.prepare(d).supports().stations().getFirst().cap();
        assertTrue(cap.contains(new Cell(-4, 3)));
        assertFalse(cap.contains(new Cell(-15, 15)));
        assertFalse(BeamSectionTest.plan(d).writes().isEmpty());
        var sharp = d.edit("sharp", bend(0), 64, section);
        var reversed = d.edit("sharp", bend(0).reversed(), 64, section);
        assertEquals(BridgePlanner.prepare(sharp).supports().stations().getFirst().cap(),
            BridgePlanner.prepare(reversed).supports().stations().getFirst().cap());
    }
    @Test void formalBeamWritesSurviveReversal() {
        for (var id : List.of(SLAB, BOX, TWIN)) for (double r : new double[]{0, 12}) {
            var a = bend(r);
            var d = Design.draft("curve").edit("curve", a, 64, PRESETS.get(id));
            var plan = BeamSectionTest.plan(d);
            assertEquals(plan.writes(), BeamSectionTest.plan(d.edit("curve", a.reversed(), 64, d.section())).writes());
            assertTrue(plan.writes().stream().noneMatch(w -> w.x() == -15 && w.z() == 15));
        }
    }

    @Test void positiveAreaMatchesIndependentPolygonAndIsConnected() {
        for (double radius : new double[]{0, 12}) {
            var path = BridgePath.resolve(bend(radius), 8);
            var polygon = new Path2D.Double();
            polygon.moveTo(-30, 4);
            for (var f : path.frames()) polygon.lineTo(f.offset(4).x(), f.offset(4).z());
            for (var f : path.frames().reversed()) polygon.lineTo(f.offset(-4).x(), f.offset(-4).z());
            polygon.closePath();
            var cells = new HashSet<>(BridgeCurvedLayout.raster(path, 4, -4));
            var expected = new HashSet<Cell>();
            for (int z = -6; z <= 32; z++) for (int x = -32; x <= 6; x++)
                if (polygon.intersects(x + 1e-9, z + 1e-9, 1 - 2e-9, 1 - 2e-9)) expected.add(new Cell(x, z));
            assertEquals(expected, cells);
            var queue = new ArrayDeque<Cell>();
            queue.add(cells.iterator().next());
            while (!queue.isEmpty()) {
                var c = queue.remove();
                if (!cells.remove(c)) continue;
                for (int i : new int[]{-1, 1}) {
                    queue.add(new Cell(c.x() + i, c.z()));
                    queue.add(new Cell(c.x(), c.z() + i));
                }
            }
            assertTrue(cells.isEmpty());
        }
    }
}
