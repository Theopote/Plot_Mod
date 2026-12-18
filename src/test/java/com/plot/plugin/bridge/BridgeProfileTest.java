package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProfile.Control;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.plot.plugin.bridge.BridgeProject.*;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeProfileTest {
    @Test void exactControlPointsAndProportionalReversal(@TempDir java.nio.file.Path dir) throws Exception {
        var p = new BridgeProfile(66, List.of(new Control(250000, 69), new Control(800000, 61)));
        assertEquals(69, p.continuous(64, .25));
        assertEquals(66.5, p.continuous(64, .125));
        assertEquals(61, p.continuous(64, .8));
        assertEquals(p, p.reversed(64).reversed(66));
        var d = Design.draft("grade").edit("grade", BridgeCurveTest.bend(12), 64, PRESETS.get(SLAB), p);
        var store = new BridgeStore(dir, "profile", "profile.plot");
        var project = store.load().add(d);
        store.save(project);
        assertEquals(project, store.load());
        assertEquals(p, d.copy("copy").profile());
    }

    @Test void deckAndBodyMoveTogetherWithFourConnectedSteps() {
        for (var a : List.of(BridgeCurveTest.bend(12), new Alignment(Space.WORLD_XZ, -30, 0, 30, 0))) {
            for (var p : List.of(new BridgeProfile(70, List.of()),
                new BridgeProfile(62, List.of(new Control(500000, 68))))) {
                var d = Design.draft("grade").edit("grade", a, 64, PRESETS.get(SLAB), p);
                var plan = BeamSectionTest.plan(d);
                var reversed = d.edit("reverse", a.reversed(), p.endY(), d.section(), p.reversed(64));
                assertEquals(plan.writes(), BeamSectionTest.plan(reversed).writes());
                var deck = new HashMap<Cell, Integer>();
                var body = new HashMap<Cell, Integer>();
                plan.roles().forEach((w, role) -> (role == Role.DECK_SURFACE ? deck : body)
                    .put(new Cell(w.x(), w.z()), w.y()));
                assertTrue(deck.containsValue(63));
                assertTrue(deck.containsValue(p.endY() - 1));
                deck.forEach((c, y) -> {
                    assertEquals(y - 1, body.get(c));
                    assertTrue(Math.abs(deck.getOrDefault(new Cell(c.x() + 1, c.z()), y) - y) <= 1);
                    assertTrue(Math.abs(deck.getOrDefault(new Cell(c.x(), c.z() + 1), y) - y) <= 1);
                });
            }
        }
    }

    @Test void flangeStepsStayConnectedWithOpenCavityAndSeparatedGirders() {
        for (var id : List.of(BOX, TWIN)) {
            var a = new Alignment(Space.WORLD_XZ, 0, 0, 30, 0);
            var p = new BridgeProfile(70, List.of());
            var d = Design.draft("grade").edit("grade", a, 64, PRESETS.get(id), p);
            var plan = BeamSectionTest.plan(d);
            assertEquals(plan.writes(), BeamSectionTest.plan(d.edit("reverse", a.reversed(), 70,
                d.section(), p.reversed(64))).writes());
            var occupied = new HashSet<List<Integer>>();
            plan.roles().forEach((w, role) -> {
                if (role == Role.MAIN_GIRDER) assertTrue(occupied.add(List.of(w.x(), w.y(), w.z())));
            });
            for (int x = 0; x < 30; x++) {
                int y = (int) Math.round(64 + (x + .5) / 5) - 2;
                if (id.equals(BOX)) assertFalse(occupied.contains(List.of(x, y - 3, 0)));
                else for (int i = 1; i <= 5; i++) assertFalse(occupied.contains(List.of(x, y - i, 0)));
                if (x > 0) for (int side : new int[]{-3, 3}) {
                    int previous = (int) Math.round(64 + (x - .5) / 5) - 2;
                    assertTrue(occupied.contains(List.of(x, previous - 4, side)));
                    assertTrue(occupied.contains(List.of(x - 1, previous - 4, side)));
                }
            }
        }
    }
    @Test void unsafeGradeOrUnsupportedBearingFailsBeforeSiteAccess() {
        var a = BridgeCurveTest.bend(12);
        var d = Design.draft("grade");
        for (var p : List.of(new BridgeProfile(164, List.of()), new BridgeProfile(64, List.of(new Control(1, 64)))))
            assertThrows(IllegalArgumentException.class, () -> BridgePlanner.prepare(d.edit("bad", a, 64, PRESETS.get(SLAB), p)));
        var slab = PRESETS.get(SLAB);
        var thin = new Section(slab.structure(), 1, slab.width(), 1, slab.materials());
        var error = assertThrows(IllegalArgumentException.class, () ->
            BridgePlanner.prepare(d.edit("thin", a, 64, thin, new BridgeProfile(68, List.of()))));
        assertEquals("profile_combination", error.getMessage());
    }

    static Design withEnds() {
        var s = PRESETS.get(SLAB);
        var abut = new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.STRAIGHT_WALL, 5, 2,
            "minecraft:cobblestone");
        var approach = new ApproachSpec(ApproachPlacement.BOTH, 12, ApproachWidthMode.INHERIT_DECK,
            null, ApproachTargetMode.MANUAL, 62.0);
        var section = new Section(s.structure(), 1, s.width(), s.thickness(), s.materials(),
            null, null, null, abut, approach);
        return Design.draft("ends").edit("ends", new Alignment(Space.WORLD_XZ, 0, 0, 32, 0), 60,
            section, new BridgeProfile(64, List.of()));
    }

    @Test void gradedEndsShareApproachAnalysisAndBearingHeights() {
        var d = withEnds();
        var site = new ApproachChecks.LandSite();
        var analysis = ApproachChecks.analyze(d, site);
        assertTrue(analysis.ok(), analysis.toString());
        var plan = BeamSectionTest.plan(d);
        var terrain = plan.terrain();
        assertEquals(58, terrain.abutments().tops().get(new Cell(0, 0)));
        assertEquals(62, terrain.abutments().tops().get(new Cell(31, 0)));
        assertEquals(60, terrain.approach().walkY().get(new Cell(-1, 0)));
        assertEquals(64, terrain.approach().walkY().get(new Cell(32, 0)));
        for (var diff : analysis.diffs())
            assertEquals(diff.targetWalkY(), terrain.approach().walkY().get(diff.cell()));
        var reversed = d.edit("reverse", d.alignment().reversed(), 64, d.section(), d.profile().reversed(60));
        assertEquals(plan.writes(), BeamSectionTest.plan(reversed).writes());
        var changed = new Design(d.id(), d.revision(), d.name(), d.alignment(), 60, d.section(),
            new BridgeProfile(63, List.of()));
        assertFalse(BridgeApproachAnalysis.matches(analysis, changed, "world-a"));
        BridgeSupports.assertWaveCover(plan.writes().size(), BridgeSupports.waves(plan));
    }
    @Test void differentPierHeightsUseTheirOwnShaftAndCapGates() {
        var a = new Alignment(Space.WORLD_XZ, -24, 0, 24, 0);
        var d = Design.draft("grade").edit("grade", a, 64, PRESETS.get(WALL),
            new BridgeProfile(70, List.of()));
        var plan = BeamSectionTest.plan(d);
        var snapshot = plan.terrain();
        var layout = snapshot.layout();
        assertEquals(2, layout.stations().size());
        var first = layout.stations().getFirst().feet().iterator().next();
        var last = layout.stations().getLast().feet().iterator().next();
        assertTrue(layout.bottom(first) < layout.bottom(last));
        plan.roles().forEach((w, role) -> {
            var cell = new Cell(w.x(), w.z());
            if (role == Role.PIER) assertTrue(w.y() < layout.bottom(cell));
            if (role == Role.PIER_CAP) assertTrue(w.y() >= layout.bottom(cell) && w.y() < layout.top(cell));
            assertEquals(role == Role.PIER ? 0 : role == Role.PIER_CAP ? 1 : 2, snapshot.rank(w));
        });
        BridgeSupports.assertWaveCover(plan.writes().size(), BridgeSupports.waves(plan));
    }
}
