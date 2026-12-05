package com.plot.plugin.road.async;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * APA03 / APA04 / APA05: 主线程分帧预算、启动阶段与 Ghost 投影阶段耗时诊断采集器。
 * <p>
 * 区分名义单帧预算（如 8ms / 6ms）与实际单次 tick 执行耗时，记录 P50/P95/P99/Max 与超预算次数。
 */
public final class RoadPreviewFrameDiagnostics {

    public record PercentileSummary(
            int sampleCount,
            int overBudgetCount,
            double nominalBudgetMs,
            double p50Ms,
            double p95Ms,
            double p99Ms,
            double maxMs,
            double totalMs) {
        public static PercentileSummary fromNanos(List<Long> samples, long nominalBudgetNanos) {
            if (samples == null || samples.isEmpty()) {
                return new PercentileSummary(0, 0, nominalBudgetNanos / 1_000_000.0, 0, 0, 0, 0, 0);
            }
            List<Long> sorted = new ArrayList<>(samples);
            Collections.sort(sorted);
            int over = 0;
            long sum = 0L;
            for (long v : sorted) {
                sum += v;
                if (nominalBudgetNanos > 0L && v > nominalBudgetNanos) {
                    over++;
                }
            }
            int n = sorted.size();
            return new PercentileSummary(
                n,
                over,
                nominalBudgetNanos / 1_000_000.0,
                percentile(sorted, 0.50) / 1_000_000.0,
                percentile(sorted, 0.95) / 1_000_000.0,
                percentile(sorted, 0.99) / 1_000_000.0,
                sorted.get(n - 1) / 1_000_000.0,
                sum / 1_000_000.0);
        }

        private static long percentile(List<Long> sorted, double p) {
            int idx = (int) Math.ceil(p * sorted.size()) - 1;
            idx = Math.max(0, Math.min(sorted.size() - 1, idx));
            return sorted.get(idx);
        }
    }

    public record GhostBreakdown(
            long beginConvertNanos,
            long clearOldGhostNanos,
            long batchMapBuildNanos,
            long addGhostBlocksNanos,
            long finalUiUpdateNanos,
            int totalBlocks,
            int batchCount,
            PercentileSummary ghostTickSummary) {
    }

    public record Snapshot(
            long requestSeq,
            long startupTotalNanos,
            long terrainFingerprintNanos,
            long preflightNanos,
            long chunkFootprintNanos,
            long beginSessionNanos,
            long prepareTotalNanos,
            long maxSingleEdgeNanos,
            long maxSingleJunctionNanos,
            long aggregationMergeNanos,
            long maxValidationTickNanos,
            PercentileSummary allTicksSummary,
            GhostBreakdown ghostBreakdown) {
    }

    public static final long DEFAULT_GEN_NOMINAL_BUDGET_NANOS = 8_000_000L;
    public static final long DEFAULT_GHOST_NOMINAL_BUDGET_NANOS = 6_000_000L;

    private final long requestSeq;
    private long startupTotalNanos;
    private long terrainFingerprintNanos;
    private long preflightNanos;
    private long chunkFootprintNanos;
    private long beginSessionNanos;
    private long prepareTotalNanos;
    private long maxSingleEdgeNanos;
    private long maxSingleJunctionNanos;
    private long aggregationMergeNanos;
    private long maxValidationTickNanos;
    private final List<Long> tickNanos = new ArrayList<>(64);

    // Ghost breakdown
    private long ghostBeginConvertNanos;
    private long ghostClearOldNanos;
    private long ghostBatchMapBuildNanos;
    private long ghostAddBlocksNanos;
    private long ghostFinalUiUpdateNanos;
    private int ghostTotalBlocks;
    private int ghostBatchCount;
    private final List<Long> ghostTickNanos = new ArrayList<>(32);

    public RoadPreviewFrameDiagnostics(long requestSeq) {
        this.requestSeq = requestSeq;
    }

    public void recordStartup(long totalNanos, long terrainFpNanos, long preflightNanos, long footprintNanos) {
        this.startupTotalNanos = Math.max(0L, totalNanos);
        this.terrainFingerprintNanos = Math.max(0L, terrainFpNanos);
        this.preflightNanos = Math.max(0L, preflightNanos);
        this.chunkFootprintNanos = Math.max(0L, footprintNanos);
    }

    public void recordBeginSession(long nanos) {
        this.beginSessionNanos = Math.max(0L, nanos);
    }

    public void recordPrepare(long nanos) {
        this.prepareTotalNanos = Math.max(0L, nanos);
    }

    public void recordSingleEdge(long nanos) {
        if (nanos > maxSingleEdgeNanos) {
            maxSingleEdgeNanos = nanos;
        }
    }

    public void recordSingleJunction(long nanos) {
        if (nanos > maxSingleJunctionNanos) {
            maxSingleJunctionNanos = nanos;
        }
    }

    public void recordAggregationMerge(long nanos) {
        if (nanos > aggregationMergeNanos) {
            aggregationMergeNanos = nanos;
        }
    }

    public void recordValidationTick(long nanos) {
        if (nanos > maxValidationTickNanos) {
            maxValidationTickNanos = nanos;
        }
    }

    public void recordTick(long nanos) {
        tickNanos.add(Math.max(0L, nanos));
    }

    public void recordGhostBeginConvert(long nanos, int totalBlocks) {
        this.ghostBeginConvertNanos = Math.max(0L, nanos);
        this.ghostTotalBlocks = Math.max(0, totalBlocks);
    }

    public void recordGhostClearOld(long nanos) {
        this.ghostClearOldNanos += Math.max(0L, nanos);
    }

    public void recordGhostBatch(long mapBuildNanos, long addBlocksNanos) {
        this.ghostBatchMapBuildNanos += Math.max(0L, mapBuildNanos);
        this.ghostAddBlocksNanos += Math.max(0L, addBlocksNanos);
        this.ghostBatchCount++;
    }

    public void recordGhostTick(long nanos) {
        ghostTickNanos.add(Math.max(0L, nanos));
    }

    public void recordGhostFinalUiUpdate(long nanos) {
        this.ghostFinalUiUpdateNanos += Math.max(0L, nanos);
    }

    public Snapshot snapshot() {
        return new Snapshot(
            requestSeq,
            startupTotalNanos,
            terrainFingerprintNanos,
            preflightNanos,
            chunkFootprintNanos,
            beginSessionNanos,
            prepareTotalNanos,
            maxSingleEdgeNanos,
            maxSingleJunctionNanos,
            aggregationMergeNanos,
            maxValidationTickNanos,
            PercentileSummary.fromNanos(tickNanos, DEFAULT_GEN_NOMINAL_BUDGET_NANOS),
            new GhostBreakdown(
                ghostBeginConvertNanos,
                ghostClearOldNanos,
                ghostBatchMapBuildNanos,
                ghostAddBlocksNanos,
                ghostFinalUiUpdateNanos,
                ghostTotalBlocks,
                ghostBatchCount,
                PercentileSummary.fromNanos(ghostTickNanos, DEFAULT_GHOST_NOMINAL_BUDGET_NANOS)));
    }
}
