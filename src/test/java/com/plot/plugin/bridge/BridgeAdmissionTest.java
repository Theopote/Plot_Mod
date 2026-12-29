package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePlacementPlan.MaterialStatus;
import com.plot.plugin.bridge.BridgePlacementPlan.Write;
import com.plot.plugin.bridge.BridgeProject.Role;
import java.util.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeAdmissionTest {
    @Test void rejectsDuplicateTargetsAndRoleSubstitution() {
        var key = SlabChecks.key(SlabChecks.BASE);
        var a = new Write(1, 65, 2, "minecraft:stone");
        var b = new Write(2, 65, 2, "minecraft:stone");
        var other = new Write(1, 65, 2, "minecraft:dirt");
        for (var duplicate : List.of(a, other)) {
            assertEquals("duplicate_position", assertThrows(IllegalArgumentException.class, () ->
                new BridgePlacementPlan(key, SlabChecks.JOB, List.of(a, b, duplicate), List.of(),
                    MaterialStatus.VERIFIED)).getMessage());
        }
        for (var roles : List.of(Map.of(a, Role.DECK_BODY),
                Map.of(a, Role.DECK_BODY, other, Role.DECK_BODY),
                Map.of(a, Role.DECK_BODY, b, Role.APPROACH_CUT),
                Map.of(a, Role.DECK_BODY, b, Role.DECK_SURFACE, other, Role.DECK_BODY))) {
            assertEquals("role_coverage", assertThrows(IllegalArgumentException.class, () ->
                new BridgePlacementPlan(key, SlabChecks.JOB, List.of(a, b), List.of(),
                    MaterialStatus.VERIFIED, null, roles)).getMessage());
        }
    }

    @Test void formalBudgetIsCheckedBeforeSortingOrCopying() {
        var key = SlabChecks.key(SlabChecks.BASE);
        var writes = IntStream.range(0, SlabPlanner.MAX_WRITES)
            .mapToObj(i -> new Write(i % 64, 64 + i / 4096, i / 64 % 64, "minecraft:stone")).toList();
        var roles = new HashMap<Write, Role>();
        writes.forEach(w -> roles.put(w, Role.DECK_BODY));
        var atLimit = new BridgePlacementPlan(key, SlabChecks.JOB, writes, List.of(),
            MaterialStatus.VERIFIED, null, roles);
        assertEquals(SlabPlanner.MAX_WRITES, atLimit.writes().size());
        var oversized = new AbstractList<Write>() {
            public int size() { return SlabPlanner.MAX_WRITES + 1; }
            public Write get(int index) { throw new AssertionError("Oversized input was traversed"); }
        };
        assertEquals("budget", assertThrows(IllegalArgumentException.class, () ->
            new BridgePlacementPlan(key, SlabChecks.JOB, oversized, List.of(), MaterialStatus.VERIFIED)).getMessage());
    }

    @Test void everyPresetRejectsBadMaterialsBoundsAndIncompleteEvidenceBeforeDispatch() {
        var fixture = new SafetyChecks();
        var generation = fixture.history.generation();
        var history = fixture.history;
        try {
            for (var entry : BridgeProject.PRESETS.entrySet()) {
                var id = entry.getKey();
                var section = entry.getValue();
                int half = section.stay() == null ? 18 : 36;
                var design = BeamSectionTest.design(section, -half, 0, half, 0);
                var key = SlabChecks.key(design);
                var job = SlabChecks.JOB;
                var prepared = BridgePlanner.prepare(design);
                assertEquals("material", assertThrows(IllegalArgumentException.class, () ->
                    prepared.finish(key, job, new ApproachChecks.LandSite() {
                        public String verifyMaterial(String state) { throw new IllegalArgumentException("material"); }
                    })).getMessage(), id);
                assertEquals("bounds", assertThrows(IllegalArgumentException.class, () ->
                    prepared.finish(key, job, new ApproachChecks.LandSite() {
                        public void checkColumn(int x, int z, int bottom, int top) {
                            if (x >= 0) throw new IllegalArgumentException("bounds");
                        }
                    })).getMessage(), id);
                var plan = prepared.finish(key, job, new ApproachChecks.LandSite());
                assertTrue(plan.isEligibleForConstruction(plan.key(), job), id);
                var missingRoles = new BridgePlacementPlan(plan.key(), job, plan.writes(), List.of(),
                    MaterialStatus.VERIFIED, plan.terrain());
                assertTrue(missingRoles.isUsableForPreview(plan.key(), job), id);
                var unverified = new BridgePlacementPlan(plan.key(), job, plan.writes(), List.of(),
                    MaterialStatus.UNVERIFIED, plan.terrain(), plan.roles());
                var rejected = new ArrayList<>(List.of(missingRoles, unverified));
                if (plan.terrain() != null) rejected.add(new BridgePlacementPlan(key, job, plan.writes(),
                    List.of(), MaterialStatus.VERIFIED, plan.terrain(), plan.roles()));
                for (var invalid : rejected) {
                    assertFalse(invalid.isEligibleForConstruction(invalid.key(), job), id);
                    var build = new BridgeBuild(fixture.queue, fixture, invalid.key(), id);
                    assertThrows(IllegalStateException.class, () -> build.startOwned(invalid, job, history), id);
                    assertTrue(history.editsAllowed(), id);
                    assertEquals(generation, history.generation(), id);
                    assertEquals(0, history.size(), id);
                    assertFalse(fixture.queue.isBusy(), id);
                    assertEquals(0, fixture.sends, id);
                    assertTrue(fixture.world.isEmpty(), id);
                }
            }
        } finally {
            history.clear();
        }
    }
}
