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

    @Test void identityChangesInvalidateExactPublishedAirWithoutClearingRoad() {
        var ghosts = com.plot.infrastructure.event.block.GhostBlockManager.createIsolatedForTest();
        var road = com.plot.api.world.GhostBlockOwners.ROAD;
        ghosts.addGhostBlock(road, net.minecraft.util.math.BlockPos.ORIGIN, "minecraft:stone");
        var preview = new BridgePreview(ghosts);
        var base = new BridgePlacementPlan.Key("P", design.id(), design.revision(), "world", "dim",
            "world/42", "projection", "flat", "palette", "slab", "checked");
        try {
            for (var change : List.of("project", "design", "world", "session", "dimension")) {
                var p = BridgePlanner.plan(design, base, preview.begin(), site);
                var k = p.key();
                var other = new BridgePlacementPlan.Key(change.equals("project") ? "other" : k.project(),
                    change.equals("design") ? UUID.randomUUID() : k.bridge(), k.revision(),
                    change.equals("world") ? "other" : k.world(), change.equals("dimension") ? "other" : k.dimension(),
                    change.equals("session") ? "world/43" : k.session(), k.projection(), k.terrain(),
                    k.materials(), k.algorithm(), k.policy());
                assertThrows(IllegalArgumentException.class, () -> preview.publish(p, other), change);
                preview.publish(p, k);
                var air = BridgeBuild.writes(p).stream().filter(w -> w.blockId().equals("minecraft:air"))
                    .map(w -> w.pos()).toList();
                assertFalse(air.isEmpty());
                assertEquals(air, BridgeCutOutlineStore.forWorld("dim", 42));
                var expected = new HashMap<net.minecraft.util.math.BlockPos, String>();
                for (var w : p.writes()) {
                    if (p.roles().get(w) != BridgeProject.Role.APPROACH_CUT)
                        expected.put(new net.minecraft.util.math.BlockPos(w.x(), w.y(), w.z()), w.state());
                }
                var visible = ghosts.getVisibleGhostBlocks(com.plot.api.world.GhostBlockOwners.BRIDGE);
                assertEquals(expected.size(), visible.size());
                for (var ghost : visible) {
                    var pos = new net.minecraft.util.math.BlockPos((int) ghost.getPosition().x,
                        (int) ghost.getHeight(), (int) ghost.getPosition().y);
                    assertEquals(expected.remove(pos), ghost.getBlockType(), pos.toString());
                }
                assertTrue(expected.isEmpty());
                assertThrows(IllegalArgumentException.class, () -> preview.require(other), change);
                assertTrue(BridgeCutOutlineStore.current().isEmpty());
                assertEquals(0, ghosts.getVisibleGhostBlockCount(com.plot.api.world.GhostBlockOwners.BRIDGE));
                assertEquals(1, ghosts.getVisibleGhostBlockCount(road));
                assertEquals("minecraft:stone", ghosts.getVisibleGhostBlocks(road).getFirst().getBlockType());
                assertTrue(ghosts.areIndicesConsistent());
                assertThrows(IllegalArgumentException.class, () -> preview.publish(p, k));
            }
        } finally {
            preview.clear();
        }
    }

    @Test void planInspectorFiltersSolidsWithoutChangingPublishedTargets() {
        var p = plan(design);
        var inspector = new BridgePlanInspector();
        var hash = p.writeHash();
        var all = inspector.select(p, null);
        assertTrue(p.hasFormalCuts());
        assertEquals(p.writes().size() - p.count(BridgeProject.Role.APPROACH_CUT), all.totalBlocks());
        assertSame(all, inspector.select(p, null));
        var origin = p.writes().getFirst();
        for (var role : new HashSet<>(p.roles().values())) {
            var local = BridgePlanInspector.localWrites(p, role);
            assertEquals(role == BridgeProject.Role.APPROACH_CUT ? 0 : p.count(role), local.size());
            assertEquals(local.size(), inspector.select(p, role).totalBlocks());
            for (var w : local) {
                assertNotEquals("minecraft:air", w.state());
                var world = new BridgePlacementPlan.Write(w.x() + origin.x(), w.y() + origin.y(),
                    w.z() + origin.z(), w.state());
                assertEquals(role, p.roles().get(world));
            }
        }
        assertEquals(hash, p.writeHash());
        assertFalse(inspector.select(null, null).valid());
        assertNotSame(all, inspector.select(p, null));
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
