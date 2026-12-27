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
    void r11ElevatedDeckBearingSitsAboveLowerRoadClearance() {
        var run = RoadGoldenHarness.run(RoadGoldenScenarioFactory.r11GradeSeparated());
        var result = run.preview().aggregate();
        var upperEdges = run.network().getEdges().values().stream()
            .filter(edge -> edge.getRoadId().equals("ns")).map(edge -> edge.getId()).toList();
        // GS boundary anchors lift the elevated deck (~Y75–76). Direct underlay remains
        // BRIDGE; mid-span columns keep TUNNEL air above the lower ROAD at Y70.
        for (int x = -2; x <= 2; x++) {
            for (int z = -6; z <= -3; z++) {
                BlockPos pavementPos = null;
                for (int y = 72; y <= 78; y++) {
                    BlockPos candidate = new BlockPos(x, y, z);
                    if (result.placementLayers.get(candidate) == RoadSolidLayer.ROAD
                            && result.expectedRoadSurfaces.get(candidate) != null
                            && upperEdges.contains(result.expectedRoadSurfaces.get(candidate).roadId())) {
                        pavementPos = candidate;
                        break;
                    }
                }
                assertNotNull(pavementPos, "missing elevated pavement near x=" + x + " z=" + z);
                BlockPos bearing = pavementPos.down();
                assertEquals(RoadSolidLayer.BRIDGE, result.placementLayers.get(bearing),
                    "elevated deck underlay at " + bearing);
                var finalRecord = result.placementRecords.get(bearing);
                assertNotNull(finalRecord, "missing terminal placement at " + bearing);
                assertTrue(RoadPavementSupportMaterials.isGeneratedStructuralSupport(
                    RoadSolidLayer.BRIDGE, finalRecord.newBlockId));
            }
            for (int y = 71; y <= 73; y++) {
                BlockPos clearance = new BlockPos(x, y, -1);
                var record = result.placementRecords.get(clearance);
                if (record == null) {
                    continue;
                }
                assertEquals(RoadSolidLayer.TUNNEL, result.placementLayers.get(clearance),
                    "lower-road headroom at " + clearance);
                assertTrue(RoadPavementSupportMaterials.isAirId(record.newBlockId),
                    "clearance must stay air at " + clearance);
            }
        }
        assertEquals(0, result.lowClearanceBridgeSupportExemptionCount,
            "adequate GS clearance must not rely on low-clearance exemptions");
    }

    @Test
    void finalBridgeAuditDistinguishesLostBearingFromLowClearanceException() {
        var result = RoadGoldenHarness.run(RoadGoldenScenarioFactory.r11GradeSeparated()).preview().aggregate();
        assertEquals(0, result.lowClearanceBridgeSupportExemptionCount);
        var bearing = new BlockPos(0, 75, -5);
        assertEquals(RoadSolidLayer.BRIDGE, result.placementLayers.get(bearing));
        int before = result.missingFinalBridgeSupportCount;
        result.placementRecords.remove(bearing);
        result.placementLayers.remove(bearing);
        com.plot.plugin.road.pipeline.corridor.FinalPlacementAcceptanceValidator.applyToAggregate(result);
        assertEquals(before + 1, result.missingFinalBridgeSupportCount);
        assertEquals(0, result.lowClearanceBridgeSupportExemptionCount);
    }

    @Test
    void elevatedDeckDoesNotUseLowClearanceExemptionWhenHeadroomIsAdequate() {
        var result = RoadGoldenHarness.run(RoadGoldenScenarioFactory.r11GradeSeparated()).preview().aggregate();
        assertEquals(0, result.lowClearanceBridgeSupportExemptionCount);
        var lower = new BlockPos(0, 70, -1);
        var actual = result.placementRecords.get(lower);
        assertNotNull(actual);
        result.recordPlacementOverride(lower, actual.previousBlockId, "minecraft:torch");
        com.plot.plugin.road.pipeline.corridor.FinalPlacementAcceptanceValidator.applyToAggregate(result);
        // Adequate headroom means no low-clearance exemption path; torch on lower pavement
        // must not invent exemptions, and deck bearing remains independently audited.
        assertEquals(0, result.lowClearanceBridgeSupportExemptionCount);
        assertTrue(result.placementLayers.entrySet().stream().anyMatch(entry ->
            entry.getValue() == RoadSolidLayer.BRIDGE
                && entry.getKey().getY() >= 74
                && Math.abs(entry.getKey().getX()) <= 2));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("goldenCases")
    void regressionSnapshotMatchesExpected(RoadGoldenScenario scenario) {
        RoadGoldenMetrics expected = RoadGoldenExpectations.forCase(scenario.id());
        var run = RoadGoldenHarness.run(scenario);
        RoadGoldenMetrics actual = run.metrics();
        if (scenario.id().equals("R08") || scenario.id().equals("R09")) {
            var aggregate = run.preview().aggregate();
            assertEquals(0, aggregate.unclearedTunnelCavityCount, "blocked tunnel cavity");
            assertEquals(0, aggregate.missingTunnelLiningCount, "missing tunnel lining");
            assertEquals(0, aggregate.missingFinalBridgeSupportCount, "missing bridge support");
        }
        RoadGoldenAssertions.assertMetrics(
            scenario.id(),
            expected,
            actual,
            RoadGoldenTolerance.standard());
    }
}
