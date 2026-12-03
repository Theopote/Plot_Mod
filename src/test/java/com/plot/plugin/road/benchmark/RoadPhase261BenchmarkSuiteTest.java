package com.plot.plugin.road.benchmark;

import com.plot.core.command.BlockRecord;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
import com.plot.plugin.road.pipeline.corridor.TunnelFinalVoxelValidator;
import com.plot.plugin.road.pipeline.marking.RoadRailConnectivityValidator;
import com.plot.plugin.road.pipeline.marking.RoadRailPlacementPass;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.6.1 扩展性能基准与热点量化套件（PFA02–PFA05）。
 * <p>
 * 标注 {@code @Tag("benchmark")}，不进入默认 {@code test} / CI 门禁；
 * 通过 {@code ./gradlew benchmarkTest} 执行，重型档位（G03 20x20）需 {@code -Dplot.road.benchmark=full}。
 */
@Tag("benchmark")
class RoadPhase261BenchmarkSuiteTest {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/RoadPhase261Benchmark");

    private static boolean isFullEnabled() {
        String flag = System.getProperty("plot.road.benchmark", "");
        if (flag.isBlank()) {
            flag = System.getenv().getOrDefault("PLOT_ROAD_BENCHMARK", "");
        }
        return "full".equalsIgnoreCase(flag);
    }

    @Test
    void pfa02ExtendedScenarioFamilies() {
        boolean includeHeavy = isFullEnabled();
        for (RoadBenchmarkScenarioCatalog.ScenarioSpec spec : RoadBenchmarkScenarioCatalog.allExtendedScenarios(includeHeavy)) {
            RoadBenchmarkResult result = spec.run();
            LOGGER.info(result.summary());
            System.out.println("[RoadExtendedBenchmark] " + result.summary());
            assertTrue(result.placementRecords() > 0, spec.id() + " must produce placements");
            assertTrue(
                result.stageTimings().topLevelStageSumNanos() <= result.stageTimings().totalPreviewNanos(),
                spec.id() + " top-level stage sum must not double-count parent total");
        }
        verifyFacilityExistence();
    }

    /** PFB03: verify real facility placement counts in F01-F05 so deltas are backed by actual structures. */
    private static void verifyFacilityExistence() {
        var f01Spec = RoadBenchmarkScenarioCatalog.findById("F01");
        var f01Res = runOnce(f01Spec);
        long f01LampVoxels = f01Res.placementLayers.values().stream()
            .filter(l -> l == RoadSolidLayer.STREETLIGHT).count();
        assertTrue(f01Res.streetlightCount > 0 && f01LampVoxels > 0,
            "F01 must actually place streetlights (count=" + f01Res.streetlightCount + ", voxels=" + f01LampVoxels + ")");

        var f02Spec = RoadBenchmarkScenarioCatalog.findById("F02");
        var f02Res = runOnce(f02Spec);
        assertTrue(f02Res.railBlockCount > 0, "F02 must actually place rail blocks");

        var f03Spec = RoadBenchmarkScenarioCatalog.findById("F03");
        var f03Res = runOnce(f03Spec);
        long f03TunnelLights = f03Res.placementRecords.entrySet().stream()
            .filter(e -> f03Res.placementLayers.get(e.getKey()) == RoadSolidLayer.TUNNEL
                && "minecraft:sea_lantern".equals(e.getValue().newBlockId))
            .count();
        assertTrue(f03TunnelLights > 0, "F03 must actually place embedded tunnel lights");

        var f04Spec = RoadBenchmarkScenarioCatalog.findById("F04");
        var f04Res = runOnce(f04Spec);
        long f04Guardrails = f04Res.placementLayers.values().stream()
            .filter(l -> l == RoadSolidLayer.GUARDRAIL).count();
        assertTrue(f04Guardrails > 0, "F04 must actually place guardrails");

        var f05Base = runOnce(RoadBenchmarkScenarioCatalog.findById("F05_BASE"));
        var f05Walls = runOnce(RoadBenchmarkScenarioCatalog.findById("F05"));
        long wallBlocks = f05Walls.placementRecords.values().stream()
            .filter(r -> r.newBlockId != null && r.newBlockId.contains("stone_bricks"))
            .count();
        assertTrue(wallBlocks > 0 || f05Walls.placementRecords.size() != f05Base.placementRecords.size(),
            "F05 must produce retaining wall blocks compared to same-terrain F05_BASE");
    }

    private static RoadGenerationResult runOnce(RoadBenchmarkScenarioCatalog.ScenarioSpec spec) {
        var gen = new com.plot.plugin.road.RoadGenerator(
            spec.config(),
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        return RoadBenchmarkHarness.generatePreview(spec.networkSupplier().get(), gen, spec.terrain()).aggregate();
    }

    @Test
    void pfa02InteractiveUiContinuousEditingPressure() {
        RoadHotspotAndTickBenchmarks.UiPressureMetrics metrics =
            RoadHotspotAndTickBenchmarks.runInteractiveUiPressure();
        LOGGER.info(metrics.summary());
        System.out.println("[RoadUiPressureBenchmark] " + metrics.summary());

        assertEquals(0, metrics.staleOverwrites(), "stale preview jobs must never overwrite newer state");
        assertTrue(metrics.jobsCancelled() > 0, "continuous editing should cancel superseded jobs");
        assertTrue(metrics.finalPlacements() > 0, "final settled edit must produce placements");
    }

    @Test
    void pfa03RailAuthorizationScalingAndCorrectnessGuards() {
        List<RoadHotspotAndTickBenchmarks.RailAuthScaleMetrics> metrics =
            RoadHotspotAndTickBenchmarks.runRailAuthorizationScaling();
        for (RoadHotspotAndTickBenchmarks.RailAuthScaleMetrics m : metrics) {
            LOGGER.info(m.summary());
            System.out.println("[RoadRailAuthBenchmark] " + m.summary());
            assertTrue(m.tunnelEntriesVisited() >= m.railPositions(),
                "probe must record visited rail entries");
            assertTrue(m.seamEntriesVisited() >= m.railPositions(),
                "probe must record visited seam entries");
        }

        // Preserve RFC01-RFC04 behavioral guards before any Phase 2.6.2 indexing optimization:
        // 1) Cross-road independent rail run must NOT supersede another road's tunnel cavity expectation.
        RoadGenerationResult crossRoad = new RoadGenerationResult(0);
        BlockPos conflictPos = new BlockPos(10, 65, 0);
        crossRoad.edgeId = "tunnel-edge-A";
        crossRoad.recordExpectedTunnelCavity(conflictPos);
        crossRoad.addExpectedRailRun(List.of(conflictPos), "independent-rail-edge-B");
        assertFalse(
            TunnelFinalVoxelValidator.hasAuthorizedRailDesignForCavity(crossRoad, conflictPos),
            "independent rail run must not be authorized to intrude into another road's tunnel cavity");

        // 2) Unauthorized physical-adjacent extra rail must not connect to authored design run.
        RoadGenerationResult isolated = new RoadGenerationResult(0);
        List<BlockPos> run = List.of(
            new BlockPos(0, 65, 0),
            new BlockPos(1, 65, 0),
            new BlockPos(2, 65, 0));
        for (BlockPos p : run) {
            BlockPos bed = p.down();
            isolated.recordExpectedRoadSurface(
                new ExpectedRoadSurface(bed, "minecraft:stone", RoadSolidLayer.ROAD, "edge-1"));
            isolated.placementRecords.put(bed, new BlockRecord(bed, "minecraft:air", "minecraft:stone"));
            isolated.placementLayers.put(bed, RoadSolidLayer.ROAD);
            isolated.placementRecords.put(p, new BlockRecord(p, "minecraft:air", "minecraft:rail"));
            isolated.placementLayers.put(p, RoadSolidLayer.MARKING);
        }
        isolated.addExpectedRailRun(run, "edge-1");
        BlockPos stray = new BlockPos(1, 65, 1);
        isolated.placementRecords.put(stray.down(), new BlockRecord(stray.down(), "minecraft:air", "minecraft:stone"));
        isolated.placementLayers.put(stray.down(), RoadSolidLayer.ROAD);
        isolated.placementRecords.put(stray, new BlockRecord(stray, "minecraft:air", "minecraft:rail"));
        isolated.placementLayers.put(stray, RoadSolidLayer.MARKING);
        RoadRailPlacementPass.apply(isolated, true);
        var connectivity = RoadRailConnectivityValidator.validate(isolated);
        assertEquals(0, connectivity.expectedRunBreaks(), "authored run must stay intact");
        assertFalse(
            isolated.placementRecords.get(new BlockPos(1, 65, 0)).newBlockId.contains("south"),
            "authored run must not bend toward unauthorized adjacent stray rail");
    }

    @Test
    void pfa04PathProjectionHotspotMeasurement() {
        List<RoadHotspotAndTickBenchmarks.PathProjectionMetrics> metrics =
            RoadHotspotAndTickBenchmarks.runPathProjectionBenchmarks();
        for (RoadHotspotAndTickBenchmarks.PathProjectionMetrics m : metrics) {
            LOGGER.info(m.summary());
            System.out.println("[RoadPathProjectionBenchmark] " + m.summary());
            assertTrue(m.calls() > 0, m.caseId() + " must record projection calls");
            assertTrue(m.segmentsTraversed() >= m.segmentsInWindow());
        }
    }

    @Test
    void pfa05FrameSlicedPreviewTickProfile() {
        List<RoadHotspotAndTickBenchmarks.FrameSliceProfile> profiles =
            RoadHotspotAndTickBenchmarks.runFrameSlicedProfiles();
        for (RoadHotspotAndTickBenchmarks.FrameSliceProfile p : profiles) {
            LOGGER.info(p.summary());
            System.out.println("[RoadFrameSliceBenchmark] " + p.summary());
            assertTrue(p.totalTicks() > 0, p.scenarioId() + " must execute ticks");
            assertTrue(p.placements() > 0, p.scenarioId() + " must project placements");
        }
    }
}
