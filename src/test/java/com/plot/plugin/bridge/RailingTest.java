package com.plot.plugin.bridge;

import com.plot.infrastructure.event.block.BlockPlacementScheduler;
import com.plot.plugin.bridge.BridgeCrossSection.*;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.BridgeSupports.Problem;
import com.plot.plugin.bridge.BridgeSupports.Sample;
import java.util.*;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.plot.plugin.bridge.BeamSectionTest.*;
import static com.plot.plugin.bridge.BridgeProject.*;
import static org.junit.jupiter.api.Assertions.*;

final class RailingTest {
    private static final String STONE = "minecraft:stone";

    @Test void isolatedTracksHaveExactStatesAndSeparateHistoryWaves() {
        var travel = new Band(Kind.TRAVEL, 7, STONE);
        var section = CrossSectionTest.section(new BridgeCrossSection(Use.RAIL_TRACK, List.of(travel)));
        for (int sign : List.of(-1, 1)) for (boolean x : List.of(true, false)) {
            var d = design(section, 0, 0, x ? sign * 20 : 0, x ? 0 : sign * 20);
            var p = plan(d);
            assertEquals(20, p.count(Role.TRACK));
            var last = BridgeBuild.executionWaves(p).getLast();
            assertEquals(20, last.size());
            for (int i : last) {
                var w = p.writes().get(i);
                assertEquals(BridgeTrack.target(x), w.state());
                assertEquals(64, w.y());
                assertEquals(0, x ? w.z() : w.x());
            }
            verifyHistory(d, "rail history");
        }
        assertThrows(IllegalArgumentException.class, () -> plan(design(section, 0, 0, 20, 1)));
        var grade = Design.draft("grade").edit("grade", new Alignment(Space.WORLD_XZ, 0, 0, 32, 0),
            64, section, new BridgeProfile(68, List.of()));
        assertThrows(IllegalArgumentException.class, () -> plan(grade));
        var d = design(section, 0, 0, 20, 0);
        var site = new ApproachChecks.LandSite();
        site.overlay = (c, y) -> y == 65 && c.x() == 20 && c.z() == 0
            ? Sample.of(BridgeSupports.Kind.PROTECTED, "minecraft:rail") : null;
        assertThrows(Problem.class, () -> BridgePlanner.plan(d, SlabChecks.key(d), SlabChecks.JOB, site));
    }
    @Test void lightsFollowCurvesGradesAndRejectObstructions() {
        var edge = new Band(Kind.EDGE, 1, STONE);
        var bands = List.of(edge, new Band(Kind.WALK, 5, STONE), edge);
        for (var side : LightsSide.values()) {
            var cross = new BridgeCrossSection(Use.FOOT, bands, STONE, STONE, new Lights(side, 8));
            var section = CrossSectionTest.section(cross);
            var bend = BridgeCurveTest.bend(12);
            var d = Design.draft("lights").edit("lights", bend, 64, section);
            var rev = Design.draft("rev").edit("rev", bend.reversed(), 64, CrossSectionTest.section(cross.reversed()));
            assertEquals(plan(d).writes(), plan(rev).writes());
            verifyHistory(d, "curved lamps");
            var grade = Design.draft("grade").edit("grade", new Alignment(Space.WORLD_XZ, -24, 0, 24, 0),
                64, section, new BridgeProfile(70, List.of()));
            verifyHistory(grade, "graded lamps");
            var site = new ApproachChecks.LandSite();
            site.overlay = (c, y) -> y == 65 && Math.abs(c.z()) == 3
                ? Sample.of(BridgeSupports.Kind.PROTECTED, "minecraft:chest") : null;
            var flat = design(section, -16, 0, 16, 0);
            assertThrows(Problem.class, () -> BridgePlanner.plan(flat, SlabChecks.key(flat), SlabChecks.JOB, site));
        }
    }
    @Test void lampsUseAcknowledgedRailAndRoundTrip(@TempDir java.nio.file.Path dir) throws Exception {
        var edge = new Band(Kind.EDGE, 1, STONE);
        var bands = List.of(edge, new Band(Kind.WALK, 5, STONE), edge);
        var lights = new Lights(LightsSide.ALTERNATE, 8);
        assertThrows(IllegalArgumentException.class, () -> new BridgeCrossSection(Use.FOOT, bands, null, STONE, lights));
        var cross = new BridgeCrossSection(Use.FOOT, bands, STONE, STONE, lights);
        var d = design(CrossSectionTest.section(cross), -16, 0, 16, 0);
        var p = plan(d);
        assertEquals(4, p.count(Role.LIGHT));
        var waves = BridgeBuild.executionWaves(p);
        assertEquals(4, waves.getLast().size());
        for (int index : waves.getLast()) {
            var w = p.writes().get(index);
            assertEquals("minecraft:sea_lantern", w.state());
            assertEquals(65, w.y());
            assertEquals(3, Math.abs(w.z()));
        }
        var store = new BridgeStore(dir, "lights", "lights.plot");
        var project = store.load().add(d);
        store.save(project);
        assertEquals(project, store.load());
        verifyHistory(d, "R8 lights");
    }
    @Test void sixStylesWithRealRoleCoverageAndSeparateRailWaves(@TempDir java.nio.file.Path dir) throws Exception {
        var store = new BridgeStore(dir, "presets", "styles.plot");
        var project = store.load();
        assertEquals(11, BEAM_PRESETS.size());
        for (String id : BEAM_PRESETS) {
            var d = design(PRESETS.get(id), -16, 0, 16, 0);
            project = project.add(d);
            var p = plan(d);
            assertTrue(p.isEligibleForConstruction(p.key(), p.job()), id);
            assertEquals(p.writes().size(), p.roles().size());
            var waves = BridgeSupports.waves(p);
            BridgeSupports.assertWaveCover(p.writes().size(), waves);
            if (id.equals(WALL) || id.equals(RAIL_BED)) assertTrue(p.count(Role.PIER) > 0);
            if (d.section().crossSection() == null) continue;
            assertEquals(64, p.count(Role.RAILING));
            if (d.section().crossSection().lights() == null
                    && d.section().crossSection().use() != BridgeCrossSection.Use.RAIL_TRACK) {
                assertEquals(64, waves.getLast().size());
                for (int i : waves.getLast()) {
                    var w = p.writes().get(i);
                    assertEquals(Role.RAILING, p.roles().get(w));
                    assertEquals(64, w.y());
                    assertEquals((int) d.section().width() / 2, Math.abs(w.z()));
                }
            }
        }
        store.save(project);
        assertEquals(project, store.load());
    }

    @Test void railingNeverStealsWalkwayOrReversesSides() {
        var edge = new Band(Kind.EDGE, 1, STONE);
        var path = new Band(Kind.WALK, 5, "minecraft:smooth_stone");
        assertThrows(IllegalArgumentException.class, () ->
            new BridgeCrossSection(Use.FOOT, List.of(path, edge), STONE, null));
        var cross = new BridgeCrossSection(Use.FOOT, List.of(edge, path, edge), STONE, null);
        var s = CrossSectionTest.section(cross);
        for (int sign : List.of(-1, 1)) for (int dz : List.of(0, 12, 20)) {
            var d = design(s, 0, 0, sign * 20, sign * dz);
            var p = plan(d);
            assertTrue(p.count(Role.RAILING) > 0);
            var surfaces = new HashSet<Cell>();
            p.roles().forEach((w, role) -> {
                if (role == Role.DECK_SURFACE) surfaces.add(new Cell(w.x(), w.z()));
            });
            p.roles().forEach((w, role) -> {
                if (role != Role.RAILING) return;
                assertTrue(surfaces.contains(new Cell(w.x(), w.z())));
                double side = sign * (20 * (w.z() + .5) - dz * (w.x() + .5)) / Math.hypot(20, dz);
                assertTrue(side > 2, w.toString());
            });
        }
    }

    @Test void guardedConstructionAndHistoryCoverTheExactPlan() {
        var d = design(PRESETS.get(FOOT), 0, 0, 20, 0);
        verifyHistory(d, "B208");
    }

    @Test void curvedFootbridgeUsesExactPlanForConstructionUndoAndRedo() {
        var d = Design.draft("curve").edit("curve", BridgeCurveTest.bend(12), 64, PRESETS.get(FOOT));
        verifyHistory(d, "P312");
    }

    @Test void failedTowerNeverDispatchesStaysAndPartialUndoRestoresWorld() {
        checkFailedWave(STAY_PRESETS.getFirst(), Role.TOWER, Role.STAY);
    }

    @Test void failedMainCableNeverDispatchesHangersAndPartialUndoRestoresWorld() {
        checkFailedWave(SUSPENSION_PRESETS.getFirst(), Role.MAIN_CABLE, Role.HANGER);
    }

    private static void checkFailedWave(String preset, Role failRole, Role dependent) {
        var d = design(PRESETS.get(preset), -36, 0, 36, 0);
        var site = new ApproachChecks.WorldBackedApproachSite();
        var p = BridgePlanner.plan(d, SlabChecks.key(d), SlabChecks.JOB, site);
        var queue = new BlockPlacementScheduler();
        var seen = EnumSet.noneOf(Role.class);
        var roles = new HashMap<BlockPos, Role>();
        p.roles().forEach((w, role) -> roles.put(new BlockPos(w.x(), w.y(), w.z()), role));
        queue.setBlockWriterForTest((pos, state) -> {
            var role = roles.get(pos);
            seen.add(role);
            if (role == failRole && !state.equals("minecraft:air")) return false;
            site.blocks.put(pos, state);
            return true;
        });
        var job = new BridgeBuild(queue, ApproachChecks.approachAccess(p, site, site.blocks), p.key(), "C607");
        job.start(p, p.job(), command -> {});
        ApproachChecks.drain(job, queue);
        assertFalse(job.result().isFullSuccess());
        assertTrue(seen.contains(failRole));
        assertFalse(seen.contains(dependent));
        job.undo();
        ApproachChecks.drain(job, queue);
        assertTrue(job.result().isFullSuccess());
        assertTrue(site.blocks.values().stream().allMatch("minecraft:air"::equals));
    }

    @Test void coveredHistory() {
        for (String id : COVER_PRESETS) verifyHistory(design(PRESETS.get(id), -16, 0, 16, 0), "R8 cover");
    }

    @Test void trestleHistory() {
        for (String id : TRESTLE_PRESETS) verifyHistory(design(PRESETS.get(id), -20, 0, 20, 0), "R8 " + id);
    }

    @Test void suspensionHistory() {
        for (String id : SUSPENSION_PRESETS) verifyHistory(design(PRESETS.get(id), -36, 0, 36, 0), "S707 " + id);
    }

    @Test void stayHistory() {
        for (String id : STAY_PRESETS) verifyHistory(design(PRESETS.get(id), -36, 0, 36, 0), "C607 " + id);
    }

    @Test void trussHistory() {
        for (String id : TRUSS_PRESETS) verifyHistory(design(PRESETS.get(id), -19, 0, 19, 0), "T508 " + id);
    }

    @Test void frameHistory() {
        for (String id : FRAME_PRESETS) verifyHistory(design(PRESETS.get(id), -18, 0, 18, 0), "A409 " + id);
    }

    @Test void archHistory() {
        for (String id : ARCH_PRESETS) verifyHistory(design(PRESETS.get(id), -18, 0, 18, 0), "A409 " + id);
    }

    @Test void gradedEndsHistory() {
        verifyHistory(BridgeProfileTest.withEnds(), "P307 ends");
    }

    @Test void gradedPierHistory() {
        var d = Design.draft("grade").edit("grade", new Alignment(Space.WORLD_XZ, -24, 0, 24, 0),
            64, PRESETS.get(WALL), new BridgeProfile(70, List.of()));
        verifyHistory(d, "P307");
    }

    static void verifyHistory(Design d, String label) {
        var site = new ApproachChecks.WorldBackedApproachSite();
        var p = BridgePlanner.plan(d, SlabChecks.key(d), SlabChecks.JOB, site);
        var queue = new BlockPlacementScheduler();
        var rails = new HashSet<BlockPos>();
        p.roles().forEach((w, role) -> {
            if (role == Role.RAILING) rails.add(new BlockPos(w.x(), w.y(), w.z()));
        });
        queue.setBlockWriterForTest((pos, state) -> {
            if (rails.contains(pos) && !state.equals("minecraft:air"))
                assertTrue(site.blocks.containsKey(pos.down()));
            site.blocks.put(pos, state);
            return true;
        });
        var job = new BridgeBuild(queue, ApproachChecks.approachAccess(p, site, site.blocks), p.key(), label);
        var expected = new HashMap<BlockPos, String>();
        for (var w : p.writes()) expected.put(new BlockPos(w.x(), w.y(), w.z()), w.state());
        job.start(p, p.job(), command -> {});
        ApproachChecks.drain(job, queue);
        assertTrue(job.result().isFullSuccess());
        assertEquals(expected, site.blocks);
        job.undo();
        ApproachChecks.drain(job, queue);
        assertTrue(job.result().isFullSuccess());
        assertTrue(site.blocks.values().stream().allMatch("minecraft:air"::equals));
        job.redo();
        ApproachChecks.drain(job, queue);
        assertTrue(job.result().isFullSuccess());
        assertEquals(expected, site.blocks);
    }

    @Test void blockedEdgeFailsBeforeSubmission() {
        var d = design(PRESETS.get(FOOT), 0, 0, 20, 0);
        var site = new ApproachChecks.LandSite();
        site.overlay = (c, y) -> y == 64 ? Sample.of(BridgeSupports.Kind.PROTECTED, "minecraft:chest") : null;
        var error = assertThrows(Problem.class,
            () -> BridgePlanner.plan(d, SlabChecks.key(d), SlabChecks.JOB, site));
        assertEquals("clearance", error.getMessage());
    }

    @Test void staleRailingCellStopsTheWholeBuildBeforeTheDeck() {
        var d = design(PRESETS.get(FOOT), 0, 0, 20, 0);
        var site = new ApproachChecks.WorldBackedApproachSite();
        var p = BridgePlanner.plan(d, SlabChecks.key(d), SlabChecks.JOB, site);
        var pos = new BlockPos(0, 64, 2);
        site.blocks.put(pos, "minecraft:stone");
        var queue = new BlockPlacementScheduler();
        var job = new BridgeBuild(queue, ApproachChecks.approachAccess(p, site, site.blocks), p.key(), "stale");
        assertThrows(Problem.class, () -> job.start(p, p.job(), command -> fail("reserved history")));
        assertFalse(queue.isBusy());
        assertEquals(Map.of(pos, "minecraft:stone"), site.blocks);
    }

    @Test void passageRequiresTwoAirBlocks() {
        var d = design(PRESETS.get(FOOT), 0, 0, 20, 0);
        for (int y : List.of(64, 65)) {
            var site = new ApproachChecks.LandSite();
            site.overlay = (c, h) -> h == y && c.z() == 0
                ? Sample.of(BridgeSupports.Kind.PROTECTED, "minecraft:chest") : null;
            assertThrows(Problem.class, () -> BridgePlanner.plan(d, SlabChecks.key(d), SlabChecks.JOB, site));
        }
    }
}
