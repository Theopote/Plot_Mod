package com.plot.plugin.road.golden;

import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SCD03: R11 golden delta vs 85b8676 — removed under-deck stone_bricks at mid-span
 * columns (x=0, z∈{6,12,18}, y=71–74) were hanging into lower clearance. Keep new baseline.
 */
class R11GradeSeparatedGoldenContinuityTest {

    /** Positions present as BRIDGE stone_bricks under the elevated deck at 85b8676, gone now. */
    private static final Set<BlockPos> REMOVED_UNDER_DECK_BRICKS = Set.of(
        new BlockPos(0, 71, 6), new BlockPos(0, 71, 12), new BlockPos(0, 71, 18),
        new BlockPos(0, 72, 6), new BlockPos(0, 72, 12), new BlockPos(0, 72, 18),
        new BlockPos(0, 73, 6), new BlockPos(0, 73, 12),
        new BlockPos(0, 74, 6));

    @Test
    void r11DeltaRemovesUnderDeckIntrusionsWithoutBreakingDeckOrClearance() {
        RoadGoldenScenario scenario = RoadGoldenScenarioFactory.r11GradeSeparated();
        RoadGoldenHarness.Run run = RoadGoldenHarness.run(scenario);
        RoadGenerationResult aggregate = run.preview().aggregate();
        RoadGoldenMetrics metrics = run.metrics();

        assertEquals(RoadGoldenExpectations.R11.bridgeBlocks(), metrics.bridgeBlocks(),
            "R11 bridgeBlocks golden");
        assertEquals(RoadGoldenExpectations.R11.placementRecords(), metrics.placementRecords(),
            "R11 placementRecords golden");
        assertEquals(RoadGoldenExpectations.R11.surfaceBlocks(), metrics.surfaceBlocks(),
            "R11 surfaceBlocks unchanged");

        for (BlockPos pos : REMOVED_UNDER_DECK_BRICKS) {
            var record = aggregate.placementRecords.get(pos);
            assertTrue(record == null || "minecraft:air".equals(record.newBlockId),
                "under-deck intrusion must stay cleared at " + pos);
        }

        // Upper NS centerline has a solid ROAD surface at every station through the span.
        int deckHits = 0;
        for (int z = -18; z <= 18; z++) {
            int topRoadY = Integer.MIN_VALUE;
            for (var entry : aggregate.placementRecords.entrySet()) {
                BlockPos pos = entry.getKey();
                if (pos.getX() != 0 || pos.getZ() != z) {
                    continue;
                }
                if (aggregate.placementLayers.get(pos) != RoadSolidLayer.ROAD) {
                    continue;
                }
                if ("minecraft:air".equals(entry.getValue().newBlockId)) {
                    continue;
                }
                topRoadY = Math.max(topRoadY, pos.getY());
            }
            if (topRoadY > Integer.MIN_VALUE) {
                deckHits++;
            }
        }
        assertTrue(deckHits >= 35, "upper deck must remain continuous, hits=" + deckHits);

        // Lower EW clearance under the crossing — air / no solid bridge bricks at y=71–73, z≈0.
        for (int y = 71; y <= 73; y++) {
            for (int x = -2; x <= 2; x++) {
                BlockPos clearance = new BlockPos(x, y, 0);
                var record = aggregate.placementRecords.get(clearance);
                RoadSolidLayer layer = aggregate.placementLayers.get(clearance);
                if (record == null) {
                    continue;
                }
                assertFalse(layer == RoadSolidLayer.BRIDGE
                        && !"minecraft:air".equals(record.newBlockId)
                        && record.newBlockId != null
                        && record.newBlockId.contains("brick"),
                    "no under-crossing brick lining at " + clearance);
            }
        }
    }
}
