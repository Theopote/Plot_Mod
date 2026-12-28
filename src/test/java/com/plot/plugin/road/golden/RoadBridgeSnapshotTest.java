package com.plot.plugin.road.golden;

import com.plot.api.world.RoadSectionView;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.RoadSectionSnapshot;
import com.plot.test.world.IdentityCoordinateService;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RoadBridgeSnapshotTest {
    @Test void gradedEdgeRetainsEvidence() { verify(RoadGoldenScenarioFactory.r06Sloped(), true); }
    @Test void junctionCannotClaimAnEdge() { verify(RoadGoldenScenarioFactory.r04CrossJunction(), false); }
    @Test void tunnelCannotClaimAnEdge() { verify(RoadGoldenScenarioFactory.r09Tunnel(), false); }
    @Test void overpassCannotClaimAnEdge() { verify(RoadGoldenScenarioFactory.r11GradeSeparated(), false); }

    private static void verify(RoadGoldenScenario scenario, boolean eligible) {
        var generator = new RoadGenerator(scenario.config(), IdentityCoordinateService.INSTANCE,
            BlockProjectionHandler.getInstance());
        var network = scenario.network();
        var preview = new RoadNetworkGenerator(generator).generatePreview(network, scenario.terrain());
        var plan = preview.aggregate();
        assertFalse(preview.networkResult().hasPartialFailure());
        assertTrue(preview.networkResult().getErrors().isEmpty());
        assertEquals(network.getEdges().keySet(), preview.networkResult().getEdgeResults().keySet());
        assertFalse(plan.placementRecords.isEmpty());
        var original = List.copyOf(plan.placementRecords.values());
        assertFalse(network.getEdges().isEmpty());
        for (var edge : network.getEdges().values()) {
            var points = edge.getCenterlinePoints();
            var a = points.getFirst();
            var b = points.getLast();
            var view = new RoadSectionView("test", "test.plot", "world", "overworld", "identity",
                edge.getRoadId(), edge.getId(), 1, a.x, a.y, b.x, b.y, 64, 7, 0, b.subtract(a).length(),
                new RoadSectionView.Bands(0, 0, 0, 0, 0, "road"), List.of());
            var snapshot = new RoadSectionSnapshot(view, 1, plan, network, preview.networkResult());
            var cells = snapshot.planCells();
            assertFalse(cells.isEmpty());
            assertEquals(eligible, cells.values().stream().anyMatch(c -> c.matchedEdge() != null), edge.getId());
            assertTrue(cells.values().stream().filter(c -> "BRIDGE".equals(c.role()))
                .noneMatch(c -> c.matchedEdge() != null));
            if (eligible && !plan.bridgeBlocks.isEmpty()) {
                var changed = plan.copyForIncrementalReuse();
                var pos = changed.bridgeBlocks.getFirst();
                changed.placementRecords.put(pos, new com.plot.core.command.BlockRecord(pos, null, "minecraft:gold_block"));
                var mismatch = new RoadSectionSnapshot(view, 1, changed, network, preview.networkResult());
                assertTrue(mismatch.planCells().values().stream().noneMatch(c -> c.matchedEdge() != null));
            }
            assertEquals(original, List.copyOf(plan.placementRecords.values()));
        }
    }
}
