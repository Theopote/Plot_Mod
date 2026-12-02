package com.plot.plugin.road.golden;

import com.plot.plugin.road.pipeline.corridor.RoadPavementSupportMaterials;
import com.plot.plugin.road.solid.RoadSolidLayer;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

/**
 * A. Regression Golden：Snapshot 指标锁定，检测「行为有没有变化」。
 */
class RoadGoldenRegressionTest {

    static Stream<RoadGoldenScenario> goldenCases() {
        return RoadGoldenScenarioFactory.all().stream();
    }

    @Test
    void r11RampBearingLayerSurvivesAboveTheLowerRoadHeadroom() {
        var run = RoadGoldenHarness.run(RoadGoldenScenarioFactory.r11GradeSeparated());
        var result = run.preview().aggregate();
        var upperEdges = run.network().getEdges().values().stream()
            .filter(edge -> edge.getRoadId().equals("ns")).map(edge -> edge.getId()).toList();
        // The 35 ramp voxels added in this scenario span five blocks across seven
        // columns. Four rows bear the ramp. The inner three overlap the lower
        // road with only two blocks between pavements, so its clearance wins.
        for (int x = -2; x <= 2; x++) {
            for (int z = -6; z <= 0; z++) {
                BlockPos bearing = new BlockPos(x, z <= -4 ? 70 : 71, z);
                var pavement = result.expectedRoadSurfaces.get(bearing.up());
                assertNotNull(pavement, "missing ramp pavement at " + bearing.up());
                assertTrue(upperEdges.contains(pavement.roadId()), "ramp pavement must belong to an upper edge");
                assertEquals(RoadSolidLayer.ROAD, result.placementLayers.get(bearing.up()));
                var finalRecord = result.placementRecords.get(bearing);
                assertNotNull(finalRecord, "missing terminal placement at " + bearing);
                if (z <= -3) {
                    assertEquals(RoadSolidLayer.BRIDGE, result.placementLayers.get(bearing), "ramp bearing at " + bearing);
                    assertTrue(RoadPavementSupportMaterials.isGeneratedStructuralSupport(
                        RoadSolidLayer.BRIDGE, finalRecord.newBlockId));
                } else {
                    assertTrue(result.openRoadClearanceTops.getOrDefault(bearing.down(), 0) >= bearing.getY(),
                        "expected the lower roadway's headroom at " + bearing);
                    assertEquals(RoadSolidLayer.TUNNEL, result.placementLayers.get(bearing));
                    assertTrue(RoadPavementSupportMaterials.isAirId(finalRecord.newBlockId),
                        "bearing voxel must give way to lower clearance at " + bearing);
                }
            }
        }
    }

    @Test
    void finalBridgeAuditDistinguishesLostBearingFromLowClearanceException() {
        var result = RoadGoldenHarness.run(RoadGoldenScenarioFactory.r11GradeSeparated()).preview().aggregate();
        assertEquals(15, result.lowClearanceBridgeSupportExemptionCount);
        var bearing = new BlockPos(0, 70, -5);
        int before = result.missingFinalBridgeSupportCount;
        result.placementRecords.remove(bearing);
        result.placementLayers.remove(bearing);
        com.plot.plugin.road.pipeline.corridor.FinalPlacementAcceptanceValidator.applyToAggregate(result);
        assertEquals(before + 1, result.missingFinalBridgeSupportCount);
        assertEquals(15, result.lowClearanceBridgeSupportExemptionCount);
    }

    @Test
    void lowClearanceExceptionRequiresValidLowerPavement() {
        var result = RoadGoldenHarness.run(RoadGoldenScenarioFactory.r11GradeSeparated()).preview().aggregate();
        var lower = new BlockPos(0, 70, -1);
        var actual = result.placementRecords.get(lower);
        result.recordPlacementOverride(lower, actual.previousBlockId, "minecraft:torch");
        com.plot.plugin.road.pipeline.corridor.FinalPlacementAcceptanceValidator.applyToAggregate(result);
        assertEquals(14, result.lowClearanceBridgeSupportExemptionCount);
        assertTrue(result.finalBridgeSupportConflictCount > 0);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("goldenCases")
    void regressionSnapshotMatchesExpected(RoadGoldenScenario scenario) {
        RoadGoldenMetrics expected = RoadGoldenExpectations.forCase(scenario.id());
        RoadGoldenMetrics actual = RoadGoldenHarness.generate(scenario);
        RoadGoldenAssertions.assertMetrics(
            scenario.id(),
            expected,
            actual,
            RoadGoldenTolerance.standard());
    }
}
