package com.plot.plugin.road.benchmark;

import com.plot.plugin.road.RoadNetworkPreviewSession;

/**
 * 道路路网性能基准结果（支持单次或多次重复采样统计）。
 * <p>
 * 口径约定（Phase 2.6.1 / PFA01）：
 * <ul>
 *   <li>{@code previewMillis}：完整预览总墙钟耗时（父阶段，不与子阶段重复累加）；</li>
 *   <li>{@code generationMillis}：仅边生成耗时（{@code stageTimings.edgeGenerationNanos()}）；</li>
 *   <li>{@code junctionGenerationMillis}：仅路口生成耗时（{@code stageTimings.junctionGenerationNanos()}）；</li>
 *   <li>{@code approximateMemoryBytes}：近似堆内存增量（{@code Runtime.totalMemory() - freeMemory()}，非峰值内存）。</li>
 * </ul>
 */
public record RoadBenchmarkResult(
        String scaleId,
        String family,
        String description,
        int roadCount,
        int edgeCount,
        int nodeCount,
        int junctionCount,
        long networkCreationMillis,
        long snapshotMillis,
        int serializedJsonChars,
        long validationMillis,
        long previewMillis,
        double previewP50Millis,
        double previewP95Millis,
        double previewMaxMillis,
        int warmupRuns,
        int measuredRuns,
        long generationMillis,
        long junctionGenerationMillis,
        int placementRecords,
        long approximateMemoryBytes,
        RoadNetworkPreviewSession.StageTimings stageTimings) {

    public RoadBenchmarkResult(
            String scaleId,
            int roadCount,
            int edgeCount,
            int nodeCount,
            long networkCreationMillis,
            long snapshotMillis,
            int serializedJsonChars,
            long validationMillis,
            long previewMillis,
            long generationMillis,
            long junctionGenerationMillis,
            int placementRecords,
            long approximateMemoryBytes) {
        this(
            scaleId,
            "N",
            scaleId,
            roadCount,
            edgeCount,
            nodeCount,
            0,
            networkCreationMillis,
            snapshotMillis,
            serializedJsonChars,
            validationMillis,
            previewMillis,
            previewMillis,
            previewMillis,
            previewMillis,
            1,
            1,
            generationMillis,
            junctionGenerationMillis,
            placementRecords,
            approximateMemoryBytes,
            RoadNetworkPreviewSession.StageTimings.empty());
    }

    public static double nanosToMs(long nanos) {
        return nanos / 1_000_000.0;
    }

    public String summary() {
        RoadNetworkPreviewSession.StageTimings st = stageTimings != null
            ? stageTimings
            : RoadNetworkPreviewSession.StageTimings.empty();
        return String.format(
            "%s [%s] roads=%d edges=%d nodes=%d junctions=%d createMs=%d snapshotMs=%d jsonChars=%d "
                + "validationMs=%d previewMs=%d(p50=%.2f p95=%.2f max=%.2f n=%d w=%d) "
                + "beginMs=%.2f prepMs=%.2f edgeGenMs=%.2f juncGenMs=%.2f tunnelConnMs=%.2f "
                + "profileMs=%.2f mergeMs=%.2f(e=%.2f j=%.2f seam=%.2f clr=%.2f seal=%.2f rail=%.2f) "
                + "validateMs=%.2f(acc=%.2f) placements=%d approxHeapDeltaKB=%d",
            scaleId,
            family,
            roadCount,
            edgeCount,
            nodeCount,
            junctionCount,
            networkCreationMillis,
            snapshotMillis,
            serializedJsonChars,
            validationMillis,
            previewMillis,
            previewP50Millis,
            previewP95Millis,
            previewMaxMillis,
            measuredRuns,
            warmupRuns,
            nanosToMs(st.beginSessionNanos()),
            nanosToMs(st.prepareSessionNanos()),
            nanosToMs(st.edgeGenerationNanos()),
            nanosToMs(st.junctionGenerationNanos()),
            nanosToMs(st.tunnelConnectivityNanos()),
            nanosToMs(st.profileAssembleNanos()),
            nanosToMs(st.mergeTotalNanos()),
            nanosToMs(st.mergeEdgesNanos()),
            nanosToMs(st.mergeJunctionsNanos()),
            nanosToMs(st.mergeSeamNanos()),
            nanosToMs(st.mergeClearIntrudingFillNanos()),
            nanosToMs(st.mergeUnderpassSealNanos()),
            nanosToMs(st.mergeRailPassNanos()),
            nanosToMs(st.validateTotalNanos()),
            nanosToMs(st.validateAcceptanceNanos()),
            placementRecords,
            approximateMemoryBytes / 1024L);
    }
}
