package com.plot.plugin.road.benchmark;

import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.JunctionBlocks;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkEngineeringValidator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.RoadNetworkPreviewSession;
import com.plot.plugin.road.RoadNetworkValidationReport;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.vertical.RoadVerticalMode;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 道路性能基准 harness：不依赖 Minecraft World，直接注入 {@link TerrainSampler}。
 */
public final class RoadBenchmarkHarness {
    private static final RoadSystemConfig CONFIG = benchmarkConfig();

    private RoadBenchmarkHarness() {
    }

    public record PreviewRun(
            RoadGenerationResult aggregate,
            Map<String, RoadGenerationResult> edgeResults,
            Map<String, JunctionBlocks> junctionResults,
            long junctionGenerationNanos,
            long totalPreviewNanos,
            RoadNetworkPreviewSession.StageTimings stageTimings) {

        public PreviewRun(
                RoadGenerationResult aggregate,
                Map<String, RoadGenerationResult> edgeResults,
                Map<String, JunctionBlocks> junctionResults,
                long junctionGenerationNanos) {
            this(
                aggregate,
                edgeResults,
                junctionResults,
                junctionGenerationNanos,
                junctionGenerationNanos,
                RoadNetworkPreviewSession.StageTimings.empty());
        }
    }

    public static RoadBenchmarkResult run(String scaleId, int edgeCount) {
        return runScenario(
            scaleId,
            "N",
            "chain-" + edgeCount,
            () -> RoadNetworkBenchmarkFactory.chainNetwork(edgeCount),
            new FlatTerrainSampler(64),
            CONFIG,
            1,
            1);
    }

    public static RoadBenchmarkResult runScenario(
            String scaleId,
            String family,
            String description,
            Supplier<RoadNetwork> networkSupplier,
            TerrainSampler terrain,
            RoadSystemConfig config,
            int warmupRuns,
            int measuredRuns) {
        int safeWarmup = Math.max(0, warmupRuns);
        int safeMeasured = Math.max(1, measuredRuns);

        long createStart = System.nanoTime();
        RoadNetwork network = networkSupplier.get();
        long createMillis = nanosToMillis(System.nanoTime() - createStart);

        Runtime runtime = Runtime.getRuntime();
        System.gc();
        long beforeMem = runtime.totalMemory() - runtime.freeMemory();

        long snapshotStart = System.nanoTime();
        String json = network.toJson();
        RoadNetwork ignored = RoadNetwork.parseSnapshot(json);
        long snapshotMillis = nanosToMillis(System.nanoTime() - snapshotStart);

        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            BlockProjectionHandler.getInstance());

        PreviewRun warmupPreview = null;
        for (int i = 0; i < safeWarmup; i++) {
            warmupPreview = generatePreview(network, generator, terrain);
        }
        PreviewRun validationBasis = warmupPreview != null
            ? warmupPreview
            : generatePreview(network, generator, terrain);

        long validationStart = System.nanoTime();
        RoadNetworkValidationReport validation = RoadNetworkEngineeringValidator.analyze(
            network,
            validationBasis.edgeResults(),
            config);
        validation.blocksBuild(); // force report materialization
        long validationMillis = nanosToMillis(System.nanoTime() - validationStart);

        double[] previewSamplesMs = new double[safeMeasured];
        int[] placementSamples = new int[safeMeasured];
        int[] junctionSamples = new int[safeMeasured];
        RoadNetworkPreviewSession.StageTimings[] timingSamples =
            new RoadNetworkPreviewSession.StageTimings[safeMeasured];
        // PFB04: do not retain full PreviewRun objects across repeated runs; keep only lightweight summaries.
        for (int i = 0; i < safeMeasured; i++) {
            PreviewRun run = generatePreview(network, generator, terrain);
            previewSamplesMs[i] = run.totalPreviewNanos() / 1_000_000.0;
            placementSamples[i] = run.aggregate().placementRecords.size();
            junctionSamples[i] = run.junctionResults().size();
            timingSamples[i] = run.stageTimings();
        }
        warmupPreview = null;
        validationBasis = null;

        long afterMem = runtime.totalMemory() - runtime.freeMemory();
        long approxHeapDeltaBytes = Math.max(0L, afterMem - beforeMem);

        double[] sortedMs = previewSamplesMs.clone();
        Arrays.sort(sortedMs);
        double p50Ms = percentile(sortedMs, 0.50);
        double p95Ms = percentile(sortedMs, 0.95);
        double maxMs = sortedMs[sortedMs.length - 1];

        // Pick the run closest to P50 as the representative stage breakdown so child stages align with P50.
        int representativeIndex = 0;
        double bestDiff = Math.abs(previewSamplesMs[0] - p50Ms);
        for (int i = 1; i < safeMeasured; i++) {
            double diff = Math.abs(previewSamplesMs[i] - p50Ms);
            if (diff < bestDiff) {
                bestDiff = diff;
                representativeIndex = i;
            }
        }

        RoadNetworkPreviewSession.StageTimings timings = timingSamples[representativeIndex];
        int placementRecords = placementSamples[representativeIndex];
        int junctionCount = junctionSamples[representativeIndex];

        return new RoadBenchmarkResult(
            scaleId,
            family,
            description,
            network.getRoads().size(),
            network.getEdges().size(),
            network.getNodes().size(),
            junctionCount,
            createMillis,
            snapshotMillis,
            json.length(),
            validationMillis,
            Math.round(p50Ms),
            p50Ms,
            p95Ms,
            maxMs,
            safeWarmup,
            safeMeasured,
            nanosToMillis(timings.edgeGenerationNanos()),
            nanosToMillis(timings.junctionGenerationNanos()),
            placementRecords,
            approxHeapDeltaBytes,
            timings);
    }

    public static PreviewRun generatePreview(
            RoadNetwork network,
            RoadGenerator generator,
            TerrainSampler terrain) {
        RoadNetworkGenerator networkGenerator = new RoadNetworkGenerator(generator);
        for (Road road : network.getRoads().values()) {
            if (road.getVerticalMode() == RoadVerticalMode.MANUAL_PROFILE
                    || road.getEffectiveProfileSource()
                        == com.plot.plugin.road.vertical.ProfileSource.EDITED) {
                road.setVerticalMode(RoadVerticalMode.FIT_TERRAIN);
                road.setProfileSource(com.plot.plugin.road.vertical.ProfileSource.EDITED);
                com.plot.plugin.road.vertical.ResolvedProfileAuthority.markEditedProfileConfirmed(
                    network, road);
            }
        }
        RoadNetworkGenerator.TimedPreviewResult timed =
            networkGenerator.generatePreviewTimed(network, terrain);
        RoadNetworkGenerator.PreviewResult preview = timed.preview();
        RoadNetworkPreviewSession.StageTimings timings = timed.stageTimings();

        return new PreviewRun(
            preview.aggregate(),
            preview.edgeResults(),
            preview.networkResult().getJunctionResults(),
            timings.junctionGenerationNanos(),
            timings.totalPreviewNanos(),
            timings);
    }

    public static RoadSystemConfig benchmarkConfig() {
        RoadSystemConfig config = new RoadSystemConfig("road-benchmark");
        config.setIncludeSidewalk(false);
        config.setIncludeShoulder(false);
        config.setMaxSlope(12.0f);
        return config;
    }

    public static double percentile(double[] sortedValues, double p) {
        if (sortedValues == null || sortedValues.length == 0) {
            return 0.0;
        }
        if (sortedValues.length == 1) {
            return sortedValues[0];
        }
        double clamped = Math.max(0.0, Math.min(1.0, p));
        int index = (int) Math.ceil(clamped * sortedValues.length) - 1;
        index = Math.max(0, Math.min(sortedValues.length - 1, index));
        return sortedValues[index];
    }

    private static long nanosToMillis(long nanos) {
        return nanos / 1_000_000L;
    }
}
