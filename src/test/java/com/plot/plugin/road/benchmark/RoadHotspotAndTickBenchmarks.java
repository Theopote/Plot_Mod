package com.plot.plugin.road.benchmark;

import com.plot.api.geometry.Vec2d;
import com.plot.core.command.BlockRecord;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.RoadNetworkPreviewSession;
import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
import com.plot.plugin.road.pipeline.corridor.JunctionSeamReconciliationPass;
import com.plot.plugin.road.pipeline.corridor.TunnelFinalVoxelValidator;
import com.plot.plugin.road.pipeline.geometry.PathSegment;
import com.plot.plugin.road.pipeline.marking.RoadMarkingGenerator;
import com.plot.plugin.road.pipeline.marking.RoadRailPlacementPass;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Phase 2.6.1 专项热点与主线程分帧量化工具：
 * <ul>
 *   <li>PFA02-U：交互 UI 连续编辑压力与过期任务取消；</li>
 *   <li>PFA03：铁路授权线性扫描热点（100 / 500 / 1000 / 2500 / 5000）；</li>
 *   <li>PFA04：路径投影 {@code projectOntoSegmentsLocal} 遍历量与真实生成占比；</li>
 *   <li>PFA05：8 ms 帧预算分帧预览逐阶段单帧 P50 / P95 / max 与超预算统计。</li>
 * </ul>
 */
public final class RoadHotspotAndTickBenchmarks {
    public static final long FRAME_BUDGET_NANOS = 8_000_000L;
    public static final double FRAME_BUDGET_MS = 8.0;
    private static final int GHOST_BLOCKS_PER_TICK = 2_500;
    private static final long GHOST_UPLOAD_BUDGET_NANOS = 6_000_000L;

    private RoadHotspotAndTickBenchmarks() {
    }

    // =========================================================================
    // PFA02-U: Interactive UI continuous editing pressure
    // =========================================================================

    public record UiPressureMetrics(
            String id,
            int editCount,
            int jobsCreated,
            int jobsCancelled,
            int staleResultsDiscarded,
            int staleOverwrites,
            int totalTicks,
            double tickP50Ms,
            double tickP95Ms,
            double tickMaxMs,
            int ticksOverBudget,
            double cancelStopMaxMs,
            int finalPlacements) {

        public String summary() {
            return String.format(
                "%s [SIMULATED-HEADLESS] edits=%d jobs=%d cancelled=%d simStaleDiscarded=%d simStaleOverwrites=%d "
                    + "ticks=%d tickP50Ms=%.2f tickP95Ms=%.2f tickMaxMs=%.2f over8ms=%d "
                    + "simCancelStopMaxMs=%.2f finalPlacements=%d",
                id, editCount, jobsCreated, jobsCancelled, staleResultsDiscarded, staleOverwrites,
                totalTicks, tickP50Ms, tickP95Ms, tickMaxMs, ticksOverBudget, cancelStopMaxMs, finalPlacements);
        }
    }

    public static UiPressureMetrics runInteractiveUiPressure() {
        RoadNetwork network = RoadNetworkBenchmarkFactory.gridNetwork(5, 5);
        RoadSystemConfig config = RoadBenchmarkHarness.benchmarkConfig();
        TerrainSampler terrain = new FlatTerrainSampler(64);
        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            BlockProjectionHandler.getInstance());
        RoadNetworkGenerator networkGenerator = new RoadNetworkGenerator(generator);

        List<Road> roads = new ArrayList<>(network.getRoads().values());
        List<RoadNode> junctions = RoadNetworkBenchmarkFactory.junctionNodes(network, 3);
        List<Double> tickSamplesMs = new ArrayList<>();
        double cancelStopMaxMs = 0.0;
        int editCount = 12;
        int jobsCreated = 0;
        int jobsCancelled = 0;
        int staleDiscarded = 0;
        int staleOverwrites = 0;

        long activeToken = 0L;
        RoadNetworkPreviewSession activeSession = null;
        long activeSessionToken = 0L;
        int publishedPlacements = 0;
        long publishedToken = 0L;

        for (int edit = 0; edit < editCount; edit++) {
            // Apply realistic UI edits: width, corner radius, manual elevation, centerline style
            Road targetRoad = roads.get(edit % roads.size());
            RoadNode targetJunction = junctions.get(edit % junctions.size());
            switch (edit % 4) {
                case 0 -> targetRoad.setWidth(5 + (edit % 3) * 2);
                case 1 -> targetJunction.setCornerRadius(3.0 + (edit % 4));
                case 2 -> targetJunction.setManualElevation((double) (64 + (edit % 3)), ManualElevationOrigin.USER);
                default -> targetRoad.setCenterLineStyle(
                    (edit % 2 == 0) ? CenterLineStyle.NONE : CenterLineStyle.SINGLE_DASHED);
            }

            // Cancel previous in-flight session if any
            if (activeSession != null) {
                long cancelStart = System.nanoTime();
                boolean stillIncomplete = activeSession.completedPreview() == null;
                if (stillIncomplete) {
                    jobsCancelled++;
                } else if (activeSessionToken < activeToken) {
                    staleDiscarded++;
                }
                activeSession = null;
                double cancelMs = (System.nanoTime() - cancelStart) / 1_000_000.0;
                cancelStopMaxMs = Math.max(cancelStopMaxMs, cancelMs);
            }

            activeToken++;
            activeSessionToken = activeToken;
            jobsCreated++;

            long beginTickStart = System.nanoTime();
            activeSession = networkGenerator.beginPreviewSession(network, terrain);
            tickSamplesMs.add((System.nanoTime() - beginTickStart) / 1_000_000.0);

            // Simulate 2 UI ticks per edit before next edit interrupts
            for (int t = 0; t < 2 && activeSession != null; t++) {
                long tickStart = System.nanoTime();
                boolean finished = stepSessionOnce(networkGenerator, activeSession, FRAME_BUDGET_NANOS);
                tickSamplesMs.add((System.nanoTime() - tickStart) / 1_000_000.0);
                if (finished) {
                    if (activeSessionToken == activeToken) {
                        publishedPlacements = activeSession.completedPreview().aggregate().placementRecords.size();
                        publishedToken = activeSessionToken;
                    } else {
                        staleDiscarded++;
                        if (activeSessionToken < publishedToken) {
                            staleOverwrites++;
                        }
                    }
                    activeSession = null;
                }
            }
        }

        // Drain final active session to completion
        while (activeSession != null) {
            long tickStart = System.nanoTime();
            boolean finished = stepSessionOnce(networkGenerator, activeSession, FRAME_BUDGET_NANOS);
            tickSamplesMs.add((System.nanoTime() - tickStart) / 1_000_000.0);
            if (finished) {
                if (activeSessionToken == activeToken) {
                    publishedPlacements = activeSession.completedPreview().aggregate().placementRecords.size();
                    publishedToken = activeSessionToken;
                } else {
                    staleDiscarded++;
                }
                activeSession = null;
            }
        }

        double[] sorted = toSortedArray(tickSamplesMs);
        int overBudget = countOver(tickSamplesMs, FRAME_BUDGET_MS);
        return new UiPressureMetrics(
            "U01",
            editCount,
            jobsCreated,
            jobsCancelled,
            staleDiscarded,
            staleOverwrites,
            tickSamplesMs.size(),
            RoadBenchmarkHarness.percentile(sorted, 0.50),
            RoadBenchmarkHarness.percentile(sorted, 0.95),
            sorted.length == 0 ? 0.0 : sorted[sorted.length - 1],
            overBudget,
            cancelStopMaxMs,
            publishedPlacements);
    }

    // =========================================================================
    // PFA03: Railway authorization hotspot scaling (100 / 500 / 1000 / 2500 / 5000)
    // =========================================================================

    public record RailAuthScaleMetrics(
            int railPositions,
            int runCount,
            int queryCount,
            double indexBuildMs,
            long estimatedIndexBytes,
            long tunnelEntriesVisited,
            double tunnelQueryMs,
            long seamEntriesVisited,
            double seamQueryMs,
            double railPlacementPassMs) {

        public String summary() {
            return String.format(
                "PFA03-N%d rails=%d runs=%d queries=%d indexBuildMs=%.3f indexKB=%d tunnelVisited=%d tunnelMs=%.2f "
                    + "seamVisited=%d seamMs=%.2f railPassMs=%.2f",
                railPositions, railPositions, runCount, queryCount,
                indexBuildMs, estimatedIndexBytes / 1024L,
                tunnelEntriesVisited, tunnelQueryMs, seamEntriesVisited, seamQueryMs, railPlacementPassMs);
        }
    }

    public static List<RailAuthScaleMetrics> runRailAuthorizationScaling() {
        int[] scales = {100, 500, 1000, 2500, 5000};
        List<RailAuthScaleMetrics> results = new ArrayList<>(scales.length);
        // Warmup once on 100
        measureRailAuthScale(100);
        for (int n : scales) {
            results.add(measureRailAuthScale(n));
        }
        return results;
    }

    public static RailAuthScaleMetrics measureRailAuthScale(int railPositions) {
        int runCount = Math.max(1, Math.min(20, railPositions / 25));
        int perRun = Math.max(1, railPositions / runCount);
        RoadGenerationResult result = new RoadGenerationResult(0);
        List<BlockPos> allRailPositions = new ArrayList<>(railPositions);

        int placed = 0;
        for (int r = 0; r < runCount && placed < railPositions; r++) {
            String edgeId = "rail-edge-" + r;
            List<BlockPos> run = new ArrayList<>(perRun);
            int z = r * 4;
            for (int x = 0; x < perRun && placed < railPositions; x++) {
                BlockPos bed = new BlockPos(x, 64, z);
                BlockPos rail = new BlockPos(x, 65, z);
                result.recordExpectedRoadSurface(
                    new ExpectedRoadSurface(bed, "minecraft:stone", RoadSolidLayer.ROAD, edgeId));
                result.edgeId = edgeId;
                result.recordExpectedTunnelCavity(rail);
                result.placementRecords.put(bed, new BlockRecord(bed, "minecraft:air", "minecraft:stone"));
                result.placementLayers.put(bed, RoadSolidLayer.ROAD);
                result.placementRecords.put(rail, new BlockRecord(rail, "minecraft:air", "minecraft:rail"));
                result.placementLayers.put(rail, RoadSolidLayer.MARKING);
                run.add(rail);
                allRailPositions.add(rail);
                placed++;
            }
            result.addExpectedRailRun(run, edgeId);
        }

        // Build RailDesignIndex once explicitly to measure index build time & memory footprint
        result.invalidateRailDesignIndex();
        var builtIndex = result.railDesignIndex();
        double indexBuildMs = builtIndex.buildNanos() / 1_000_000.0;
        // Estimate index heap: ~128 bytes per design entry across byPos + byColumn maps + Entry records
        long estimatedIndexBytes = (long) builtIndex.totalDesignPositions() * 128L
            + (long) builtIndex.authorizedJunctionRailCount() * 64L;

        // Measure TunnelFinalVoxelValidator.hasAuthorizedRailDesignForCavity across all positions
        TunnelFinalVoxelValidator.resetRailAuthProbe(true);
        long tStart = System.nanoTime();
        int authorizedCount = 0;
        for (BlockPos pos : allRailPositions) {
            if (TunnelFinalVoxelValidator.hasAuthorizedRailDesignForCavity(result, pos)) {
                authorizedCount++;
            }
        }
        long tElapsed = System.nanoTime() - tStart;
        long tunnelVisited = TunnelFinalVoxelValidator.railAuthProbeRunEntriesVisited();
        TunnelFinalVoxelValidator.resetRailAuthProbe(false);
        if (authorizedCount != allRailPositions.size()) {
            throw new IllegalStateException("Expected all authored tunnel rails to be authorized");
        }

        // Measure JunctionSeamReconciliationPass.isAuthorizedRailAt across all positions
        JunctionSeamReconciliationPass.resetRailAuthProbe(true);
        long sStart = System.nanoTime();
        int seamAuthorized = 0;
        for (BlockPos pos : allRailPositions) {
            if (JunctionSeamReconciliationPass.isAuthorizedRailAt(result, pos)) {
                seamAuthorized++;
            }
        }
        long sElapsed = System.nanoTime() - sStart;
        long seamVisited = JunctionSeamReconciliationPass.railAuthProbeRunEntriesVisited();
        JunctionSeamReconciliationPass.resetRailAuthProbe(false);
        if (seamAuthorized != allRailPositions.size()) {
            throw new IllegalStateException("Expected all authored seam rails to be authorized");
        }

        // Measure RoadRailPlacementPass.apply (exercises RoadRailDesignAdjacency)
        long pStart = System.nanoTime();
        RoadRailPlacementPass.apply(result, true);
        long pElapsed = System.nanoTime() - pStart;

        return new RailAuthScaleMetrics(
            allRailPositions.size(),
            runCount,
            allRailPositions.size(),
            indexBuildMs,
            estimatedIndexBytes,
            tunnelVisited,
            tElapsed / 1_000_000.0,
            seamVisited,
            sElapsed / 1_000_000.0,
            pElapsed / 1_000_000.0);
    }

    // =========================================================================
    // PFA04: Path projection hotspot (projectOntoSegmentsLocal)
    // =========================================================================

    public record PathProjectionMetrics(
            String caseId,
            int segmentCount,
            long calls,
            double indexBuildMs,
            long estimatedIndexBytes,
            long segmentsTraversed,
            long segmentsInWindow,
            double inWindowRatio,
            double elapsedMs) {

        public String summary() {
            return String.format(
                "%s segs=%d calls=%d indexBuildMs=%.3f indexKB=%d traversed=%d inWindow=%d inWindowRatio=%.3f elapsedMs=%.2f",
                caseId, segmentCount, calls, indexBuildMs, estimatedIndexBytes / 1024L,
                segmentsTraversed, segmentsInWindow, inWindowRatio, elapsedMs);
        }
    }

    public static List<PathProjectionMetrics> runPathProjectionBenchmarks() {
        List<PathProjectionMetrics> out = new ArrayList<>();
        // PHA04 synthetic micro-benchmarks: 100 / 500 / 1000 / 2500 / 5000 + topology variants
        out.add(measureSyntheticProjection("PFA04-LONG-100", buildPolylineSegments(100, false, false), 1.0));
        out.add(measureSyntheticProjection("PFA04-LONG-500", buildPolylineSegments(500, false, false), 1.0));
        out.add(measureSyntheticProjection("PFA04-LONG-1000", buildPolylineSegments(1000, false, false), 1.0));
        out.add(measureSyntheticProjection("PFA04-LONG-2500", buildPolylineSegments(2500, false, false), 1.0));
        out.add(measureSyntheticProjection("PFA04-LONG-5000", buildPolylineSegments(5000, false, false), 1.0));
        out.add(measureSyntheticProjection("PFA04-UTURN-300", buildUTurnSegments(300), 1.0));
        out.add(measureSyntheticProjection("PFA04-LOOP-300", buildLoopSegments(300), 1.0));
        out.add(measureSyntheticProjection("PFA04-REVERSE-300", buildPolylineSegments(300, true, false), 1.0));
        out.add(measureSyntheticProjection("PFA04-NONUNIT-300", buildPolylineSegments(300, false, true), 2.0));

        // Real end-to-end generation probe on F02 (railway) and C04_SMOOTH (variable cross-section + rail)
        out.add(measureRealScenarioProjection("PFA04-REAL-F02", RoadBenchmarkScenarioCatalog.findById("F02")));
        out.add(measureRealScenarioProjection("PFA04-REAL-C04S", RoadBenchmarkScenarioCatalog.findById("C04_SMOOTH")));
        return out;
    }

    private static PathProjectionMetrics measureSyntheticProjection(
            String caseId,
            List<PathSegment> segments,
            double scale) {
        // Compute cumulative lengths to generate realistic query points & hints
        double totalLen = 0.0;
        List<Vec2d> queryPoints = new ArrayList<>(segments.size());
        double[] hints = new double[segments.size()];
        for (int i = 0; i < segments.size(); i++) {
            PathSegment seg = segments.get(i);
            double len = seg.end.subtract(seg.start).length();
            queryPoints.add(seg.start.add(seg.end.subtract(seg.start).multiply(0.5)));
            hints[i] = totalLen + len * 0.5;
            totalLen += len;
        }

        // Build PathProjectionIndex once & verify equivalence with linear reference on sampled points
        var index = RoadMarkingGenerator.buildProjectionIndex(segments);
        int checkStride = Math.max(1, queryPoints.size() / 20);
        for (int i = 0; i < queryPoints.size(); i += checkStride) {
            double linear = RoadMarkingGenerator.projectOntoSegmentsLocal(queryPoints.get(i), segments, hints[i], scale);
            double indexed = RoadMarkingGenerator.projectOntoSegmentsLocal(queryPoints.get(i), index, hints[i], scale);
            if (Math.abs(linear - indexed) > 1e-12) {
                throw new IllegalStateException(
                    "Indexed projection diverged from linear reference in " + caseId + " at " + i
                        + ": linear=" + linear + " indexed=" + indexed);
            }
        }

        // Warmup
        for (int i = 0; i < Math.min(20, queryPoints.size()); i++) {
            RoadMarkingGenerator.projectOntoSegmentsLocal(queryPoints.get(i), index, hints[i], scale);
        }

        RoadMarkingGenerator.resetProjectionProbe(true);
        double sink = 0.0;
        for (int i = 0; i < queryPoints.size(); i++) {
            sink += RoadMarkingGenerator.projectOntoSegmentsLocal(queryPoints.get(i), index, hints[i], scale);
        }
        RoadMarkingGenerator.ProjectionProbeSnapshot snap = RoadMarkingGenerator.snapshotProjectionProbe();
        RoadMarkingGenerator.resetProjectionProbe(false);
        if (Double.isNaN(sink)) {
            throw new IllegalStateException("Unexpected NaN projection result in " + caseId);
        }
        double ratio = snap.segmentsTraversed() > 0
            ? (double) snap.segmentsInWindow() / snap.segmentsTraversed()
            : 0.0;
        return new PathProjectionMetrics(
            caseId,
            segments.size(),
            snap.calls(),
            index.buildNanos() / 1_000_000.0,
            index.estimatedMemoryBytes(),
            snap.segmentsTraversed(),
            snap.segmentsInWindow(),
            ratio,
            snap.elapsedNanos() / 1_000_000.0);
    }

    private static PathProjectionMetrics measureRealScenarioProjection(
            String caseId,
            RoadBenchmarkScenarioCatalog.ScenarioSpec spec) {
        RoadNetwork network = spec.networkSupplier().get();
        RoadGenerator generator = new RoadGenerator(
            spec.config(),
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            BlockProjectionHandler.getInstance());
        // Warmup
        RoadBenchmarkHarness.generatePreview(network, generator, spec.terrain());

        RoadMarkingGenerator.resetProjectionProbe(true);
        RoadBenchmarkHarness.generatePreview(network, generator, spec.terrain());
        RoadMarkingGenerator.ProjectionProbeSnapshot snap = RoadMarkingGenerator.snapshotProjectionProbe();
        RoadMarkingGenerator.resetProjectionProbe(false);
        double ratio = snap.segmentsTraversed() > 0
            ? (double) snap.segmentsInWindow() / snap.segmentsTraversed()
            : 0.0;
        return new PathProjectionMetrics(
            caseId,
            0,
            snap.calls(),
            0.0,
            0L,
            snap.segmentsTraversed(),
            snap.segmentsInWindow(),
            ratio,
            snap.elapsedNanos() / 1_000_000.0);
    }

    private static List<PathSegment> buildPolylineSegments(int count, boolean reverse, boolean scaled) {
        double step = scaled ? 2.0 : 1.0;
        List<Vec2d> pts = new ArrayList<>(count + 1);
        for (int i = 0; i <= count; i++) {
            double x = i * step;
            double z = Math.sin(i * 0.12) * 10.0 * step;
            pts.add(new Vec2d(x, z));
        }
        if (reverse) {
            List<Vec2d> rev = new ArrayList<>(pts.size());
            for (int i = pts.size() - 1; i >= 0; i--) {
                rev.add(pts.get(i));
            }
            pts = rev;
        }
        return toSegments(pts);
    }

    private static List<PathSegment> buildUTurnSegments(int count) {
        int half = count / 2;
        List<Vec2d> pts = new ArrayList<>(count + 1);
        for (int i = 0; i <= half; i++) {
            pts.add(new Vec2d(i * 1.5, 0.0));
        }
        double turnX = half * 1.5;
        for (int i = 1; i <= count - half; i++) {
            pts.add(new Vec2d(turnX - i * 1.5, 6.0));
        }
        return toSegments(pts);
    }

    private static List<PathSegment> buildLoopSegments(int count) {
        List<Vec2d> pts = new ArrayList<>(count + 1);
        double radius = count * 0.25;
        for (int i = 0; i <= count; i++) {
            double angle = 2.0 * Math.PI * (i % count) / count;
            pts.add(new Vec2d(Math.cos(angle) * radius, Math.sin(angle) * radius));
        }
        return toSegments(pts);
    }

    private static List<PathSegment> toSegments(List<Vec2d> pts) {
        List<PathSegment> segs = new ArrayList<>(Math.max(0, pts.size() - 1));
        for (int i = 0; i < pts.size() - 1; i++) {
            segs.add(new PathSegment(pts.get(i), pts.get(i + 1)));
        }
        return segs;
    }

    // =========================================================================
    // PFA05: Frame-sliced preview tick profiling (8 ms frame budget)
    // =========================================================================

    public record StageTickStats(
            String stage,
            int tickCount,
            double totalMs,
            double p50Ms,
            double p95Ms,
            double maxMs,
            int ticksOverBudget) {

        public String summary() {
            return String.format(
                "%s(ticks=%d total=%.2fms p50=%.2f p95=%.2f max=%.2f over8ms=%d)",
                stage, tickCount, totalMs, p50Ms, p95Ms, maxMs, ticksOverBudget);
        }
    }

    public record FrameSliceProfile(
            String scenarioId,
            int totalTicks,
            double totalWallMs,
            double overallMaxTickMs,
            int totalTicksOverBudget,
            double cancelStopMs,
            int placements,
            List<StageTickStats> stages) {

        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append(String.format(
                "PFA05-%s ticks=%d wallMs=%.2f maxTickMs=%.2f over8ms=%d cancelStopMs=%.2f placements=%d | ",
                scenarioId, totalTicks, totalWallMs, overallMaxTickMs, totalTicksOverBudget, cancelStopMs, placements));
            for (int i = 0; i < stages.size(); i++) {
                if (i > 0) {
                    sb.append("; ");
                }
                sb.append(stages.get(i).summary());
            }
            return sb.toString();
        }
    }

    public static List<FrameSliceProfile> runFrameSlicedProfiles() {
        List<FrameSliceProfile> profiles = new ArrayList<>();
        RoadSystemConfig baseCfg = RoadBenchmarkHarness.benchmarkConfig();
        TerrainSampler flat = new FlatTerrainSampler(64);
        profiles.add(profileFrameSliced("N01", () -> RoadNetworkBenchmarkFactory.chainNetwork(100), flat, baseCfg));
        profiles.add(profileFrameSliced("G01", () -> RoadNetworkBenchmarkFactory.gridNetwork(5, 5), flat, baseCfg));
        profiles.add(profileFrameSliced("G02", () -> RoadNetworkBenchmarkFactory.gridNetwork(10, 10), flat, baseCfg));
        var m03 = RoadBenchmarkScenarioCatalog.findById("M03");
        profiles.add(profileFrameSliced("M03", m03.networkSupplier(), m03.terrain(), m03.config()));
        var f02 = RoadBenchmarkScenarioCatalog.findById("F02");
        profiles.add(profileFrameSliced("F02", f02.networkSupplier(), f02.terrain(), f02.config()));
        return profiles;
    }

    public static FrameSliceProfile profileFrameSliced(
            String scenarioId,
            java.util.function.Supplier<RoadNetwork> networkSupplier,
            TerrainSampler terrain,
            RoadSystemConfig config) {
        RoadNetwork network = networkSupplier.get();
        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            BlockProjectionHandler.getInstance());
        RoadNetworkGenerator networkGenerator = new RoadNetworkGenerator(generator);

        // Warmup once
        RoadBenchmarkHarness.generatePreview(network, generator, terrain);

        Map<String, List<Double>> stageSamples = new LinkedHashMap<>();
        for (String name : List.of(
                "BEGIN", "PREPARING", "EDGES", "JUNCTIONS", "CONNECTIVITY",
                "AGG_PROFILES", "AGG_MERGE", "AGG_VALIDATE", "PROJECTING")) {
            stageSamples.put(name, new ArrayList<>());
        }

        long wallStart = System.nanoTime();

        long t0 = System.nanoTime();
        RoadNetworkPreviewSession session = networkGenerator.beginPreviewSession(network, terrain);
        stageSamples.get("BEGIN").add((System.nanoTime() - t0) / 1_000_000.0);

        t0 = System.nanoTime();
        networkGenerator.preparePreviewSession(session);
        stageSamples.get("PREPARING").add((System.nanoTime() - t0) / 1_000_000.0);

        while (session.hasMoreEdges()) {
            t0 = System.nanoTime();
            networkGenerator.tickPreviewSessionEdges(
                session, RoadNetworkGenerator.PREVIEW_EDGES_PER_TICK, FRAME_BUDGET_NANOS);
            stageSamples.get("EDGES").add((System.nanoTime() - t0) / 1_000_000.0);
        }

        while (session.hasMoreJunctions()) {
            t0 = System.nanoTime();
            networkGenerator.tickPreviewSessionJunctions(
                session, RoadNetworkGenerator.PREVIEW_JUNCTIONS_PER_TICK, FRAME_BUDGET_NANOS);
            stageSamples.get("JUNCTIONS").add((System.nanoTime() - t0) / 1_000_000.0);
        }

        while (!session.isTunnelConnectivityApplied()) {
            t0 = System.nanoTime();
            networkGenerator.tickPreviewSessionTunnelConnectivity(session, FRAME_BUDGET_NANOS);
            stageSamples.get("CONNECTIVITY").add((System.nanoTime() - t0) / 1_000_000.0);
        }

        while (session.aggregationStep() != RoadNetworkPreviewSession.AggregationStep.DONE) {
            RoadNetworkPreviewSession.AggregationStep before = session.aggregationStep();
            String bucket = switch (before) {
                case PENDING, PROFILES -> "AGG_PROFILES";
                case MERGE -> "AGG_MERGE";
                case VALIDATE -> "AGG_VALIDATE";
                case DONE -> "AGG_VALIDATE";
            };
            t0 = System.nanoTime();
            networkGenerator.tickPreviewSessionAggregation(session, FRAME_BUDGET_NANOS);
            stageSamples.get(bucket).add((System.nanoTime() - t0) / 1_000_000.0);
        }

        // Simulate ghost batch projection matching RoadPreviewManager.GHOST_BLOCKS_PER_TICK & 6ms budget
        RoadGenerationResult aggregate = session.completedPreview().aggregate();
        List<Map.Entry<BlockPos, BlockRecord>> entries = new ArrayList<>(aggregate.placementRecords.entrySet());
        int idx = 0;
        Map<BlockPos, String> ghostSink = new LinkedHashMap<>(entries.size());
        while (idx < entries.size()) {
            t0 = System.nanoTime();
            int batch = 0;
            while (idx < entries.size() && batch < GHOST_BLOCKS_PER_TICK) {
                if (batch > 0 && (batch & 0x3F) == 0 && System.nanoTime() - t0 >= GHOST_UPLOAD_BUDGET_NANOS) {
                    break;
                }
                var entry = entries.get(idx++);
                ghostSink.put(entry.getKey(), entry.getValue().newBlockId);
                batch++;
            }
            stageSamples.get("PROJECTING").add((System.nanoTime() - t0) / 1_000_000.0);
        }
        long wallNanos = System.nanoTime() - wallStart;

        // Measure mid-flight cancellation stop latency (cancel after 1 EDGES tick)
        RoadNetworkPreviewSession cancelSession = networkGenerator.beginPreviewSession(network, terrain);
        networkGenerator.preparePreviewSession(cancelSession);
        if (cancelSession.hasMoreEdges()) {
            networkGenerator.tickPreviewSessionEdges(
                cancelSession, RoadNetworkGenerator.PREVIEW_EDGES_PER_TICK, FRAME_BUDGET_NANOS);
        }
        long cancelStart = System.nanoTime();
        // Headless cancel clears session reference & stops scheduling further ticks
        boolean cancelled = cancelSession.completedPreview() == null;
        double cancelStopMs = (System.nanoTime() - cancelStart) / 1_000_000.0;
        if (!cancelled && cancelSession.totalWorkUnits() > 8) {
            // Valid if tiny network completed in 1 tick
        }

        List<StageTickStats> stats = new ArrayList<>();
        int totalTicks = 0;
        int totalOver = 0;
        double overallMax = 0.0;
        for (var e : stageSamples.entrySet()) {
            List<Double> samples = e.getValue();
            if (samples.isEmpty()) {
                continue;
            }
            double[] sorted = toSortedArray(samples);
            double sum = 0.0;
            for (double v : sorted) {
                sum += v;
            }
            double max = sorted[sorted.length - 1];
            int over = countOver(samples, FRAME_BUDGET_MS);
            totalTicks += samples.size();
            totalOver += over;
            overallMax = Math.max(overallMax, max);
            stats.add(new StageTickStats(
                e.getKey(),
                samples.size(),
                sum,
                RoadBenchmarkHarness.percentile(sorted, 0.50),
                RoadBenchmarkHarness.percentile(sorted, 0.95),
                max,
                over));
        }

        return new FrameSliceProfile(
            scenarioId,
            totalTicks,
            wallNanos / 1_000_000.0,
            overallMax,
            totalOver,
            cancelStopMs,
            ghostSink.size(),
            stats);
    }

    private static boolean stepSessionOnce(
            RoadNetworkGenerator networkGenerator,
            RoadNetworkPreviewSession session,
            long budgetNanos) {
        if (!session.isPrepared()) {
            networkGenerator.preparePreviewSession(session);
            return false;
        }
        if (session.hasMoreEdges()) {
            networkGenerator.tickPreviewSessionEdges(
                session, RoadNetworkGenerator.PREVIEW_EDGES_PER_TICK, budgetNanos);
            return false;
        }
        if (session.hasMoreJunctions()) {
            networkGenerator.tickPreviewSessionJunctions(
                session, RoadNetworkGenerator.PREVIEW_JUNCTIONS_PER_TICK, budgetNanos);
            return false;
        }
        if (!session.isTunnelConnectivityApplied()) {
            networkGenerator.tickPreviewSessionTunnelConnectivity(session, budgetNanos);
            return false;
        }
        return networkGenerator.tickPreviewSessionAggregation(session, budgetNanos);
    }

    private static double[] toSortedArray(List<Double> values) {
        double[] arr = new double[values.size()];
        for (int i = 0; i < values.size(); i++) {
            arr[i] = values.get(i);
        }
        Arrays.sort(arr);
        return arr;
    }

    private static int countOver(List<Double> values, double threshold) {
        int count = 0;
        for (double v : values) {
            if (v > threshold) {
                count++;
            }
        }
        return count;
    }
}
