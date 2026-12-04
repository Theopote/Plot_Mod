package com.plot.plugin.road.benchmark;

import com.plot.plugin.road.RoadNetworkPreviewSession;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 离线运行 Phase 2.6.1 完整基准（N01–N05 / J01–J05 / G01–G03 / C / M / F / U / PFA03–PFA05）
 * 并输出人类可读文本与机器可读 CSV / JSON。
 *
 * <pre>{@code
 * ./gradlew roadBenchmarkBaseline
 * }</pre>
 */
public final class RoadBenchmarkBaselineRunner {

    private RoadBenchmarkBaselineRunner() {
    }

    public static void main(String[] args) throws IOException {
        boolean skipHeavy = Boolean.parseBoolean(System.getProperty("plot.road.benchmark.skipHeavy", "false"));
        int maxNetworkEdge = Integer.parseInt(System.getProperty("plot.road.benchmark.maxEdges", skipHeavy ? "1000" : "5000"));

        List<String> lines = new ArrayList<>();
        List<String> csvRows = new ArrayList<>();
        List<RoadBenchmarkResult> networkResults = new ArrayList<>();
        List<JunctionBenchmarkHarness.JunctionMetrics> junctionResults = new ArrayList<>();

        String envOs = System.getProperty("os.name") + " " + System.getProperty("os.version")
            + " (" + System.getProperty("os.arch") + ")";
        String envJava = System.getProperty("java.version") + " (" + System.getProperty("java.vm.name") + ")";
        int cpuCores = Runtime.getRuntime().availableProcessors();
        long maxHeapMB = Runtime.getRuntime().maxMemory() / (1024L * 1024L);
        String capturedAt = Instant.now().toString();
        String gitSha = readGitOutput("rev-parse", "--short=12", "HEAD");
        String gitDirty = readGitOutput("status", "--porcelain").isEmpty() ? "clean" : "dirty";

        lines.add("# Road benchmark baseline capture (Phase 2.6.2.5 Full Acceptance)");
        lines.add("# capturedAt=" + capturedAt);
        lines.add("# gitSha=" + gitSha + " workspace=" + gitDirty);
        lines.add("# os=" + envOs);
        lines.add("# java=" + envJava);
        lines.add("# cpuCores=" + cpuCores + " jvmMaxHeapMB=" + maxHeapMB);
        lines.add("");

        csvRows.add(String.join(",",
            "id", "family", "description", "roads", "edges", "nodes", "junctions",
            "warmupRuns", "measuredRuns",
            "createMs", "snapshotMs", "jsonChars", "validationMs",
            "previewP50Ms", "previewP95Ms", "previewMaxMs",
            "beginMs", "prepareMs", "edgeGenMs", "junctionGenMs", "tunnelConnMs",
            "profileAssembleMs", "mergeTotalMs",
            "mergeEdgesMs", "mergeJunctionsMs", "mergeSeamMs", "mergeClearMs", "mergeSealMs", "mergeRailMs",
            "validateTotalMs", "validateAcceptanceMs",
            "placements", "approxHeapDeltaKB"));

        // 1. N01-N05
        int[] networkSizes = {100, 500, 1000, 2500, 5000};
        String[] networkIds = {"N01", "N02", "N03", "N04", "N05"};
        for (int i = 0; i < networkSizes.length; i++) {
            int edgeCount = networkSizes[i];
            if (edgeCount > maxNetworkEdge) {
                continue;
            }
            int measured = edgeCount <= 500 ? 5 : (edgeCount <= 1000 ? 3 : 1);
            RoadBenchmarkResult result = RoadBenchmarkHarness.runScenario(
                networkIds[i],
                "N",
                "chain-" + edgeCount,
                () -> RoadNetworkBenchmarkFactory.chainNetwork(edgeCount),
                new com.plot.core.terrain.FlatTerrainSampler(64),
                RoadBenchmarkHarness.benchmarkConfig(),
                1,
                measured);
            networkResults.add(result);
            csvRows.add(toCsvRow(result));
            emit(lines, "[RoadNetworkBenchmark] " + result.summary());
        }

        // 2. J01-J05
        for (JunctionBenchmarkHarness.JunctionCase junctionCase : JunctionBenchmarkHarness.standardCases()) {
            JunctionBenchmarkHarness.JunctionMetrics metrics = JunctionBenchmarkHarness.run(junctionCase);
            junctionResults.add(metrics);
            emit(lines, "[JunctionRasterBenchmark] " + metrics.summary());
        }

        // 3. G / C / M / F
        for (RoadBenchmarkScenarioCatalog.ScenarioSpec spec : RoadBenchmarkScenarioCatalog.allExtendedScenarios(!skipHeavy)) {
            RoadBenchmarkResult result = spec.run();
            networkResults.add(result);
            csvRows.add(toCsvRow(result));
            emit(lines, "[RoadExtendedBenchmark] " + result.summary());
        }

        // 4. U01 Interactive UI pressure
        RoadHotspotAndTickBenchmarks.UiPressureMetrics uiMetrics =
            RoadHotspotAndTickBenchmarks.runInteractiveUiPressure();
        emit(lines, "[RoadUiPressureBenchmark] " + uiMetrics.summary());

        // 5. PFA03 Railway authorization scaling
        List<RoadHotspotAndTickBenchmarks.RailAuthScaleMetrics> railAuthMetrics =
            RoadHotspotAndTickBenchmarks.runRailAuthorizationScaling();
        for (RoadHotspotAndTickBenchmarks.RailAuthScaleMetrics m : railAuthMetrics) {
            emit(lines, "[RoadRailAuthBenchmark] " + m.summary());
        }

        // 6. PFA04 Path projection hotspot
        List<RoadHotspotAndTickBenchmarks.PathProjectionMetrics> projectionMetrics =
            RoadHotspotAndTickBenchmarks.runPathProjectionBenchmarks();
        for (RoadHotspotAndTickBenchmarks.PathProjectionMetrics m : projectionMetrics) {
            emit(lines, "[RoadPathProjectionBenchmark] " + m.summary());
        }

        // 7. PFA05 Frame-sliced preview tick profiling
        List<RoadHotspotAndTickBenchmarks.FrameSliceProfile> frameSliceProfiles =
            RoadHotspotAndTickBenchmarks.runFrameSlicedProfiles();
        for (RoadHotspotAndTickBenchmarks.FrameSliceProfile p : frameSliceProfiles) {
            emit(lines, "[RoadFrameSliceBenchmark] " + p.summary());
        }

        Path outDir = Path.of("build");
        Files.createDirectories(outDir);

        Path txtOut = outDir.resolve("road-benchmark-baseline.txt");
        Files.write(txtOut, lines, StandardCharsets.UTF_8);

        Path csvOut = outDir.resolve("road-benchmark-baseline.csv");
        Files.write(csvOut, csvRows, StandardCharsets.UTF_8);

        Path jsonOut = outDir.resolve("road-benchmark-baseline.json");
        Files.writeString(
            jsonOut,
            buildJson(capturedAt, gitSha, gitDirty, envOs, envJava, cpuCores, maxHeapMB,
                networkResults, junctionResults, uiMetrics, railAuthMetrics, projectionMetrics, frameSliceProfiles),
            StandardCharsets.UTF_8);

        System.out.println();
        System.out.println("Wrote " + txtOut.toAbsolutePath());
        System.out.println("Wrote " + csvOut.toAbsolutePath());
        System.out.println("Wrote " + jsonOut.toAbsolutePath());
    }

    private static void emit(List<String> lines, String line) {
        System.out.println(line);
        lines.add(line);
    }

    private static String toCsvRow(RoadBenchmarkResult r) {
        RoadNetworkPreviewSession.StageTimings st = r.stageTimings();
        return String.format(Locale.ROOT,
            "%s,%s,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%d,%d",
            r.scaleId(), r.family(), r.description(),
            r.roadCount(), r.edgeCount(), r.nodeCount(), r.junctionCount(),
            r.warmupRuns(), r.measuredRuns(),
            r.networkCreationMillis(), r.snapshotMillis(), r.serializedJsonChars(), r.validationMillis(),
            r.previewP50Millis(), r.previewP95Millis(), r.previewMaxMillis(),
            ms(st.beginSessionNanos()), ms(st.prepareSessionNanos()),
            ms(st.edgeGenerationNanos()), ms(st.junctionGenerationNanos()),
            ms(st.tunnelConnectivityNanos()), ms(st.profileAssembleNanos()),
            ms(st.mergeTotalNanos()),
            ms(st.mergeEdgesNanos()), ms(st.mergeJunctionsNanos()), ms(st.mergeSeamNanos()),
            ms(st.mergeClearIntrudingFillNanos()), ms(st.mergeUnderpassSealNanos()), ms(st.mergeRailPassNanos()),
            ms(st.validateTotalNanos()), ms(st.validateAcceptanceNanos()),
            r.placementRecords(), r.approximateMemoryBytes() / 1024L);
    }

    private static double ms(long nanos) {
        return nanos / 1_000_000.0;
    }

    private static String readGitOutput(String... gitArgs) {
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add("git");
            cmd.addAll(List.of(gitArgs));
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            return p.waitFor() == 0 ? out : "unknown";
        } catch (Exception e) {
            return "unknown";
        }
    }

    private static String buildJson(
            String capturedAt,
            String gitSha,
            String gitDirty,
            String envOs,
            String envJava,
            int cpuCores,
            long maxHeapMB,
            List<RoadBenchmarkResult> networkResults,
            List<JunctionBenchmarkHarness.JunctionMetrics> junctionResults,
            RoadHotspotAndTickBenchmarks.UiPressureMetrics uiMetrics,
            List<RoadHotspotAndTickBenchmarks.RailAuthScaleMetrics> railAuthMetrics,
            List<RoadHotspotAndTickBenchmarks.PathProjectionMetrics> projectionMetrics,
            List<RoadHotspotAndTickBenchmarks.FrameSliceProfile> frameSliceProfiles) {
        StringBuilder sb = new StringBuilder(16_384);
        sb.append("{\n");
        sb.append("  \"environment\": {\n");
        sb.append("    \"capturedAt\": ").append(q(capturedAt)).append(",\n");
        sb.append("    \"gitSha\": ").append(q(gitSha)).append(",\n");
        sb.append("    \"workspace\": ").append(q(gitDirty)).append(",\n");
        sb.append("    \"os\": ").append(q(envOs)).append(",\n");
        sb.append("    \"java\": ").append(q(envJava)).append(",\n");
        sb.append("    \"cpuCores\": ").append(cpuCores).append(",\n");
        sb.append("    \"jvmMaxHeapMB\": ").append(maxHeapMB).append("\n");
        sb.append("  },\n");

        sb.append("  \"scenarios\": [\n");
        for (int i = 0; i < networkResults.size(); i++) {
            RoadBenchmarkResult r = networkResults.get(i);
            RoadNetworkPreviewSession.StageTimings st = r.stageTimings();
            sb.append("    {\n");
            sb.append("      \"id\": ").append(q(r.scaleId())).append(",\n");
            sb.append("      \"family\": ").append(q(r.family())).append(",\n");
            sb.append("      \"description\": ").append(q(r.description())).append(",\n");
            sb.append("      \"roads\": ").append(r.roadCount()).append(",\n");
            sb.append("      \"edges\": ").append(r.edgeCount()).append(",\n");
            sb.append("      \"nodes\": ").append(r.nodeCount()).append(",\n");
            sb.append("      \"junctions\": ").append(r.junctionCount()).append(",\n");
            sb.append("      \"warmupRuns\": ").append(r.warmupRuns()).append(",\n");
            sb.append("      \"measuredRuns\": ").append(r.measuredRuns()).append(",\n");
            sb.append("      \"createMs\": ").append(r.networkCreationMillis()).append(",\n");
            sb.append("      \"snapshotMs\": ").append(r.snapshotMillis()).append(",\n");
            sb.append("      \"jsonChars\": ").append(r.serializedJsonChars()).append(",\n");
            sb.append("      \"validationMs\": ").append(r.validationMillis()).append(",\n");
            sb.append("      \"previewP50Ms\": ").append(fmt(r.previewP50Millis())).append(",\n");
            sb.append("      \"previewP95Ms\": ").append(fmt(r.previewP95Millis())).append(",\n");
            sb.append("      \"previewMaxMs\": ").append(fmt(r.previewMaxMillis())).append(",\n");
            sb.append("      \"placements\": ").append(r.placementRecords()).append(",\n");
            sb.append("      \"approxHeapDeltaKB\": ").append(r.approximateMemoryBytes() / 1024L).append(",\n");
            sb.append("      \"stagesMs\": {\n");
            sb.append("        \"begin\": ").append(fmt(ms(st.beginSessionNanos()))).append(",\n");
            sb.append("        \"prepare\": ").append(fmt(ms(st.prepareSessionNanos()))).append(",\n");
            sb.append("        \"edgeGen\": ").append(fmt(ms(st.edgeGenerationNanos()))).append(",\n");
            sb.append("        \"junctionGen\": ").append(fmt(ms(st.junctionGenerationNanos()))).append(",\n");
            sb.append("        \"tunnelConnectivity\": ").append(fmt(ms(st.tunnelConnectivityNanos()))).append(",\n");
            sb.append("        \"profileAssemble\": ").append(fmt(ms(st.profileAssembleNanos()))).append(",\n");
            sb.append("        \"mergeTotal\": ").append(fmt(ms(st.mergeTotalNanos()))).append(",\n");
            sb.append("        \"mergeSubStages\": {\n");
            sb.append("          \"edges\": ").append(fmt(ms(st.mergeEdgesNanos()))).append(",\n");
            sb.append("          \"junctions\": ").append(fmt(ms(st.mergeJunctionsNanos()))).append(",\n");
            sb.append("          \"seam\": ").append(fmt(ms(st.mergeSeamNanos()))).append(",\n");
            sb.append("          \"clearIntrudingFill\": ").append(fmt(ms(st.mergeClearIntrudingFillNanos()))).append(",\n");
            sb.append("          \"underpassSeal\": ").append(fmt(ms(st.mergeUnderpassSealNanos()))).append(",\n");
            sb.append("          \"railPass\": ").append(fmt(ms(st.mergeRailPassNanos()))).append("\n");
            sb.append("        },\n");
            sb.append("        \"validateTotal\": ").append(fmt(ms(st.validateTotalNanos()))).append(",\n");
            sb.append("        \"validateAcceptanceSubStage\": ").append(fmt(ms(st.validateAcceptanceNanos()))).append("\n");
            sb.append("      }\n");
            sb.append("    }").append(i + 1 < networkResults.size() ? "," : "").append("\n");
        }
        sb.append("  ],\n");

        sb.append("  \"junctionRaster\": [\n");
        for (int i = 0; i < junctionResults.size(); i++) {
            var j = junctionResults.get(i);
            sb.append(String.format(Locale.ROOT,
                "    {\"id\": %s, \"junctions\": %d, \"vertices\": %d, \"bboxArea\": %.1f, \"rasterMs\": %d, \"cells\": %d}%s\n",
                q(j.id()), j.junctionCount(), j.totalVertices(), j.totalBboxArea(), j.rasterMillis(), j.generatedCells(),
                i + 1 < junctionResults.size() ? "," : ""));
        }
        sb.append("  ],\n");

        sb.append("  \"uiPressure\": ").append(String.format(Locale.ROOT,
            "{\"id\": %s, \"edits\": %d, \"jobsCreated\": %d, \"jobsCancelled\": %d, \"staleDiscarded\": %d, \"staleOverwrites\": %d, \"totalTicks\": %d, \"tickP50Ms\": %.3f, \"tickP95Ms\": %.3f, \"tickMaxMs\": %.3f, \"ticksOver8ms\": %d, \"cancelStopMaxMs\": %.3f, \"finalPlacements\": %d},\n",
            q(uiMetrics.id()), uiMetrics.editCount(), uiMetrics.jobsCreated(), uiMetrics.jobsCancelled(),
            uiMetrics.staleResultsDiscarded(), uiMetrics.staleOverwrites(), uiMetrics.totalTicks(),
            uiMetrics.tickP50Ms(), uiMetrics.tickP95Ms(), uiMetrics.tickMaxMs(),
            uiMetrics.ticksOverBudget(), uiMetrics.cancelStopMaxMs(), uiMetrics.finalPlacements()));

        sb.append("  \"railAuthHotspot\": [\n");
        for (int i = 0; i < railAuthMetrics.size(); i++) {
            var m = railAuthMetrics.get(i);
            sb.append(String.format(Locale.ROOT,
                "    {\"railPositions\": %d, \"runs\": %d, \"queries\": %d, \"indexBuildMs\": %.3f, \"indexKB\": %d, \"tunnelVisited\": %d, \"tunnelMs\": %.3f, \"seamVisited\": %d, \"seamMs\": %.3f, \"railPassMs\": %.3f}%s\n",
                m.railPositions(), m.runCount(), m.queryCount(), m.indexBuildMs(), m.estimatedIndexBytes() / 1024L,
                m.tunnelEntriesVisited(), m.tunnelQueryMs(),
                m.seamEntriesVisited(), m.seamQueryMs(), m.railPlacementPassMs(),
                i + 1 < railAuthMetrics.size() ? "," : ""));
        }
        sb.append("  ],\n");

        sb.append("  \"pathProjectionHotspot\": [\n");
        for (int i = 0; i < projectionMetrics.size(); i++) {
            var m = projectionMetrics.get(i);
            sb.append(String.format(Locale.ROOT,
                "    {\"caseId\": %s, \"segments\": %d, \"calls\": %d, \"indexBuildMs\": %.3f, \"indexKB\": %d, \"traversed\": %d, \"inWindow\": %d, \"inWindowRatio\": %.4f, \"elapsedMs\": %.3f}%s\n",
                q(m.caseId()), m.segmentCount(), m.calls(), m.indexBuildMs(), m.estimatedIndexBytes() / 1024L,
                m.segmentsTraversed(), m.segmentsInWindow(),
                m.inWindowRatio(), m.elapsedMs(),
                i + 1 < projectionMetrics.size() ? "," : ""));
        }
        sb.append("  ],\n");

        sb.append("  \"frameSlicedProfiles\": [\n");
        for (int i = 0; i < frameSliceProfiles.size(); i++) {
            var p = frameSliceProfiles.get(i);
            sb.append("    {\n");
            sb.append("      \"scenarioId\": ").append(q(p.scenarioId())).append(",\n");
            sb.append("      \"totalTicks\": ").append(p.totalTicks()).append(",\n");
            sb.append("      \"totalWallMs\": ").append(fmt(p.totalWallMs())).append(",\n");
            sb.append("      \"overallMaxTickMs\": ").append(fmt(p.overallMaxTickMs())).append(",\n");
            sb.append("      \"totalTicksOver8ms\": ").append(p.totalTicksOverBudget()).append(",\n");
            sb.append("      \"cancelStopMs\": ").append(fmt(p.cancelStopMs())).append(",\n");
            sb.append("      \"placements\": ").append(p.placements()).append(",\n");
            sb.append("      \"stages\": [\n");
            for (int j = 0; j < p.stages().size(); j++) {
                var st = p.stages().get(j);
                sb.append(String.format(Locale.ROOT,
                    "        {\"stage\": %s, \"ticks\": %d, \"totalMs\": %.3f, \"p50Ms\": %.3f, \"p95Ms\": %.3f, \"maxMs\": %.3f, \"over8ms\": %d}%s\n",
                    q(st.stage()), st.tickCount(), st.totalMs(), st.p50Ms(), st.p95Ms(), st.maxMs(), st.ticksOverBudget(),
                    j + 1 < p.stages().size() ? "," : ""));
            }
            sb.append("      ]\n");
            sb.append("    }").append(i + 1 < frameSliceProfiles.size() ? "," : "").append("\n");
        }
        sb.append("  ]\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static String q(String s) {
        if (s == null) {
            return "\"\"";
        }
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.3f", v);
    }
}
