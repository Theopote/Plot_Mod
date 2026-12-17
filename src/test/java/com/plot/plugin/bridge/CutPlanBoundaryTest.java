package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeApproachExcavation.*;
import com.plot.plugin.bridge.BridgePlacementPlan.Write;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class CutPlanBoundaryTest {
    @Test void airRequiresEvidenceEvenWithoutTerrain() {
        var key = SlabChecks.key(SlabChecks.BASE);
        for (String state : List.of("minecraft:air", "minecraft:void_air", "minecraft:cave_air",
                                    "minecraft:air[fake=true]")) {
            var writes = List.of(new Write(2, 64, 3, state));
            assertThrows(IllegalArgumentException.class, () -> new BridgePlacementPlan(
                key, SlabChecks.JOB, writes, List.of(), BridgePlacementPlan.MaterialStatus.VERIFIED));
            assertThrows(IllegalArgumentException.class, () ->
                BridgeApproachPlanner.assertCutPlanConsistency(BridgeApproachPlanner.Terrain.none(), writes));
        }
    }

    @Test void conflictingNeighborCannotOverrideSupport() {
        var clear = new ClearVoxel(2, 64, 3, "minecraft:stone");
        var column = new ColumnEvidence(new Cell(2, 3), 64, 64, 63, 62, 1,
            List.of(clear), "minecraft:stone", "minecraft:stone",
            List.of(new ClearVoxel(2, 63, 3, "minecraft:dirt")), Verdict.SAFE, null);
        assertThrows(IllegalArgumentException.class, () -> BridgeApproachPlanner.assertCutPlanConsistency(
            List.of(new Write(2, 64, 3, "minecraft:air")), Set.of(clear.key()),
            Map.of(clear.key(), clear.state()), List.of(column)));
    }

    @Test void neighborCoverageRequiresEverySideAndTop() {
        var neighbors = new java.util.ArrayList<ClearVoxel>();
        for (int y : List.of(63, 64, 65)) {
            for (int offset : List.of(-1, 1)) {
                neighbors.add(new ClearVoxel(2 + offset, y, 3, ""));
                neighbors.add(new ClearVoxel(2, y, 3 + offset, ""));
            }
        }
        Runnable verify = () -> BridgeApproachPlanner.assertNeighborCoverage(new ColumnEvidence(
            new Cell(2, 3), 64, 64, 63, 62, 1, List.of(new ClearVoxel(2, 64, 3, "minecraft:stone")),
            "minecraft:stone", "minecraft:stone", neighbors, Verdict.SAFE, null));
        assertThrows(IllegalArgumentException.class, verify::run);
        neighbors.add(new ClearVoxel(2, 65, 3, ""));
        verify.run();
        neighbors.set(0, neighbors.get(1));
        assertThrows(IllegalArgumentException.class, verify::run);
        neighbors.set(0, new ClearVoxel(3, 64, 4, ""));
        assertThrows(IllegalArgumentException.class, verify::run);
    }

    private static void validate(int y, String state, Verdict verdict, int copies) {
        var voxel = new ClearVoxel(2, y, 3, state);
        var column = new ColumnEvidence(new Cell(2, 3), 64, 64, 63, 62, 1,
            List.of(voxel), "minecraft:stone", "minecraft:stone", verdict, null);
        BridgeApproachPlanner.assertCutPlanConsistency(List.of(new Write(2, y, 3, "minecraft:air")),
            Set.of(voxel.key()), Map.of(voxel.key(), state), java.util.Collections.nCopies(copies, column));
    }

    @Test void matchingKeysCannotMaskInvalidColumns() {
        for (String state : List.of("", "bad state", "minecraft:air", "minecraft:void_air"))
            assertThrows(IllegalArgumentException.class, () -> validate(64, state, Verdict.SAFE, 1));
        for (int y : List.of(62, 63, 65))
            assertThrows(IllegalArgumentException.class, () -> validate(y, "minecraft:stone", Verdict.SAFE, 1));
        assertThrows(IllegalArgumentException.class, () -> validate(64, "minecraft:stone", Verdict.UNSAFE, 1));
        assertThrows(IllegalArgumentException.class, () -> validate(64, "minecraft:stone", Verdict.SAFE, 2));
    }
}
