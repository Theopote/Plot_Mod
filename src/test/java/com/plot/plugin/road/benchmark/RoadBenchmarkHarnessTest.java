package com.plot.plugin.road.benchmark;

import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.alignment.HorizontalAlignmentElement;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.alignment.RoadHorizontalAlignment;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.api.geometry.Vec2d;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RoadBenchmarkHarnessTest {

    @Test
    void generatePreviewDoesNotMutateLiveDerivedCenterline() {
        RoadSystemConfig config = RoadBenchmarkHarness.benchmarkConfig();
        config.setPathSampleDistance(4.0);

        RoadGenerator generator = new RoadGenerator(config, com.plot.test.world.IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("r1");
        RoadNode n1 = network.createNode(new Vec2d(0, 0));
        RoadNode n2 = network.createNode(new Vec2d(60, 0));
        RoadEdge edge = network.createEdge(
            n1.getId(), n2.getId(), List.of(new Vec2d(0, 0), new Vec2d(60, 0)), road.getId());

        RoadHorizontalAlignment alignment = new RoadHorizontalAlignment(new Vec2d(0, 12), 0.0, List.of());
        alignment.addElement(HorizontalAlignmentElement.tangent(60.0));
        road.setHorizontalAlignment(alignment);

        double liveYBefore = edge.getCenterlinePoints().getFirst().y;
        assertEquals(0.0, liveYBefore, 1e-6);

        RoadBenchmarkHarness.generatePreview(network, generator, new FlatTerrainSampler(64));

        assertEquals(0.0, edge.getCenterlinePoints().getFirst().y, 1e-6,
            "benchmark preview must use snapshot path and not write derived centerline to live network");
    }

    @Test
    void stageTimingsSeparateJunctionFromPreviewWithoutDoubleCounting() {
        RoadNetwork chain = RoadNetworkBenchmarkFactory.chainNetwork(12);
        RoadBenchmarkResult chainResult = RoadBenchmarkHarness.runScenario(
            "T-CHAIN",
            "TEST",
            "no-junction-chain",
            () -> chain,
            new FlatTerrainSampler(64),
            RoadBenchmarkHarness.benchmarkConfig(),
            1,
            3);
        var chainTimings = chainResult.stageTimings();
        org.junit.jupiter.api.Assertions.assertEquals(0, chainResult.junctionCount(),
            "chain network has no degree>=3 junctions");
        org.junit.jupiter.api.Assertions.assertTrue(
            chainTimings.junctionGenerationNanos() < chainTimings.edgeGenerationNanos(),
            "junctionGenerationNanos must not inherit total preview time on a chain network");
        org.junit.jupiter.api.Assertions.assertTrue(
            chainTimings.topLevelStageSumNanos() <= chainTimings.totalPreviewNanos(),
            "top-level stage sum must not exceed parent totalPreviewNanos (no double counting)");
        org.junit.jupiter.api.Assertions.assertTrue(
            chainTimings.mergeSubStageSumNanos() <= chainTimings.mergeTotalNanos(),
            "merge sub-stage sum must not exceed mergeTotalNanos");

        RoadNetwork grid = RoadNetworkBenchmarkFactory.gridNetwork(3, 3);
        RoadBenchmarkResult gridResult = RoadBenchmarkHarness.runScenario(
            "T-GRID",
            "TEST",
            "3x3-grid",
            () -> grid,
            new FlatTerrainSampler(64),
            RoadBenchmarkHarness.benchmarkConfig(),
            1,
            3);
        var gridTimings = gridResult.stageTimings();
        org.junit.jupiter.api.Assertions.assertTrue(gridResult.junctionCount() > 0);
        org.junit.jupiter.api.Assertions.assertTrue(gridTimings.edgeGenerationNanos() > 0L);
        org.junit.jupiter.api.Assertions.assertTrue(gridTimings.junctionGenerationNanos() > 0L);
        org.junit.jupiter.api.Assertions.assertTrue(
            gridTimings.junctionGenerationNanos() < gridTimings.totalPreviewNanos(),
            "junctionGenerationNanos must measure junction stage only, not total preview");
        org.junit.jupiter.api.Assertions.assertTrue(
            gridTimings.topLevelStageSumNanos() <= gridTimings.totalPreviewNanos(),
            "top-level stage sum must not double-count parent totalPreviewNanos");
    }
}
