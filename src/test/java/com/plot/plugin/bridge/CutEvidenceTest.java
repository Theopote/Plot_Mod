package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeSupports.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class CutEvidenceTest {
    private final ApproachChecks.LandSite site = new ApproachChecks.LandSite();
    private final BridgeProject.Design design = ApproachChecks.cutDesign(true);

    CutEvidenceTest() {
        site.height = c -> 67;
        site.soil = "minecraft:stone";
    }

    private BridgePlacementPlan plan(BridgeProject.Design d) {
        return BridgePlanner.plan(d, SlabChecks.key(d), SlabChecks.JOB, site);
    }

    @Test void completeColumnsAndExactSurfaceForPaveAndRetain() {
        for (boolean pave : List.of(true, false)) {
            var d = ApproachChecks.cutDesign(pave);
            for (int depth = 1; depth <= 4; depth++) {
                int top = 63 + depth;
                site.height = c -> top;
                var plan = plan(d);
                var ap = plan.terrain().approach();
                assertFalse(ap.cutColumns().isEmpty());
                for (var col : ap.cutColumns()) {
                    var c = col.cell();
                    assertEquals(64, col.walkY());
                    assertEquals(63, col.surfaceY());
                    assertEquals(62, col.foundationY());
                    assertEquals(depth, col.clears().size());
                    String k = BridgeApproachPlanner.Terrain.key(c.x(), 63, c.z());
                    assertEquals(pave ? "minecraft:stone" : null, ap.paveBaselines().get(k));
                    assertEquals(!pave, ap.reusedKeys().contains(k));
                }
                plan.terrain().verify(site);
            }
            site.height = c -> 68;
            assertThrows(Problem.class, () -> plan(d));
        }
    }

    @Test void preflightChecksBothSupportsAndAllClears() {
        var plan = plan(design);
        var c = plan.terrain().approach().cutColumns().getFirst().cell();
        for (int height = 62; height <= 67; height++) {
            int changed = height;
            site.overlay = (p, y) -> p.equals(c) && y == changed
                ? Sample.of(Kind.SUPPORT_GROUND, "minecraft:dirt") : null;
            assertThrows(Problem.class, () -> plan.terrain().verify(site));
        }
    }

    @Test void unmodifiedBearingMustNotBeCut() {
        var plan = plan(design);
        var snap = plan.terrain();
        var c = snap.approach().cutColumns().getFirst().cell();
        var bearing = Map.of(c, new Ground(65, "minecraft:stone"));
        for (boolean pier : List.of(true, false)) {
            var abut = pier ? snap.abutments() : new BridgeAbutments.Terrain(bearing, Map.of(),
                Set.of(c), Set.of(), "minecraft:stone", 0, 0, 0, 0, 0, 66, "abut");
            var forged = new Snapshot(snap.layout(), pier ? bearing : Map.of(), snap.water(),
                snap.pierMaterial(), snap.capMaterial(), false, snap.digest(), 0, 0, 0, 0, abut, snap.approach());
            assertThrows(Problem.class, () -> new BridgePlacementPlan(plan.key(), plan.job(),
                plan.writes(), List.of(), plan.materialStatus(), forged));
        }
    }

    @Test void outsideNeighborChangesIdentityWithoutChangingWrites() {
        var first = plan(design);
        var ap = first.terrain().approach();
        var n = ap.cutColumns().stream().flatMap(c -> c.neighborBaselines().stream())
            .filter(v -> v.y() == 65 && !ap.ground().containsKey(new Cell(v.x(), v.z())))
            .findFirst().orElseThrow();
        site.overlay = (c, y) -> c.x() == n.x() && c.z() == n.z() && y == n.y()
            ? Sample.of(Kind.SUPPORT_GROUND, "minecraft:dirt") : null;
        assertThrows(Problem.class, () -> first.terrain().verify(site));
        var next = plan(design);
        assertEquals(first.writeHash(), next.writeHash());
        assertNotEquals(first.key(), next.key());
        assertFalse(first.isUsableForPreview(next.key(), first.job()));
        assertFalse(first.isUsableForPreview(first.key(), UUID.randomUUID()));
        assertThrows(IllegalArgumentException.class, () -> new BridgePlacementPlan(first.key(),
            first.job(), next.writes(), List.of(), next.materialStatus(), next.terrain()));
    }

    @Test void noMeasuredGroundHasNoPredictedCutOrReadyState() {
        site.overlay = (c, y) -> Sample.of(Kind.PROTECTED, "minecraft:chest");
        var result = ApproachChecks.analyze(design, site);
        assertFalse(result.ok());
        assertNotNull(result.problemCell());
        assertEquals("excavation_protected", result.issue());
        assertFalse(result.start().hasGround());
        assertEquals(0, result.excavation().demandBlocks());
        assertEquals(0, result.cutBlocks());
    }

    @Test void roleCoverageAndCutCountsAreExact() {
        var plan = plan(design);
        assertEquals(plan.writes().size(), plan.roles().size());
        assertEquals(plan.terrain().approach().cutBlocks(), plan.count(BridgeProject.Role.APPROACH_CUT));
        assertEquals(0, BridgeRuntime.countGirders(plan, design));
        assertEquals(40 * 7, plan.count(BridgeProject.Role.DECK_SURFACE));
        assertEquals(40 * 7, plan.count(BridgeProject.Role.DECK_BODY));
        var forged = new HashMap<>(plan.roles());
        forged.replaceAll((w, role) -> role == BridgeProject.Role.APPROACH_CUT ? BridgeProject.Role.MAIN_GIRDER : role);
        assertThrows(IllegalArgumentException.class, () -> new BridgePlacementPlan(plan.key(), plan.job(),
            plan.writes(), List.of(), plan.materialStatus(), plan.terrain(), forged));
    }

    @Test void stalePreviewCannotPublishOrClearItsSuccessor() {
        var ghosts = com.plot.infrastructure.event.block.GhostBlockManager.createIsolatedForTest();
        var road = com.plot.api.world.GhostBlockOwners.ROAD;
        var bridge = com.plot.api.world.GhostBlockOwners.BRIDGE;
        ghosts.addGhostBlock(road, net.minecraft.util.math.BlockPos.ORIGIN, "minecraft:stone");
        var old = new BridgePreview(ghosts);
        var next = new BridgePreview(ghosts);
        try {
            var base = SlabChecks.key(design);
            var first = BridgePlanner.plan(design, base, old.begin(), site);
            old.publish(first, first.key());
            var second = BridgePlanner.plan(design, base, next.begin(), site);
            next.publish(second, second.key());
            assertThrows(IllegalArgumentException.class, () -> old.publish(first, first.key()));
            old.clear();
            assertTrue(BridgeCutOutlineStore.ownedBy(second.key(), second.job()));
            assertEquals(second.writes().size() - second.terrain().approach().cutBlocks(),
                ghosts.getVisibleGhostBlockCount(bridge));
            assertTrue(BridgeCutOutlineStore.forWorld("other_dimension", 42).isEmpty());
            assertTrue(BridgeCutOutlineStore.current().isEmpty());
        } finally {
            next.clear();
            old.clear();
        }
        assertEquals(0, ghosts.getVisibleGhostBlockCount(bridge));
        assertEquals(1, ghosts.getVisibleGhostBlockCount(road));
    }
}
