package com.plot.plugin.road.async;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * APA03 / APA04 / APA05 / Section 11: 线程安全的主线程分帧预算、后台排队/计算、启动与 Ghost 投影诊断采集器。
 * <p>
 * 所有读写均受内部互斥锁 {@code lock} 保护，支持主线程与后台工作线程安全协作记录。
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
            long requestCaptureNanos,
            long startupTotalNanos,
            long terrainFingerprintNanos,
            long preflightNanos,
            long chunkFootprintNanos,
            long beginSessionNanos,
            long prepareTotalNanos,
            long maxSingleEdgeNanos,
            long maxSingleJunctionNanos,
            long worldSnapshotCaptureNanos,
            long maxWorldSnapshotCaptureNanos,
            int worldSnapshotBlockIdCount,
            int worldSnapshotSetBlockArgCount,
            int worldSnapshotRawQueryCount,
            long aggregationMergeNanos,
            long maxValidationTickNanos,
            long backgroundQueueNanos,
            long backgroundComputeNanos,
            long mainThreadDeliveryNanos,
            long cancelLatencyNanos,
            PercentileSummary allTicksSummary,
            GhostBreakdown ghostBreakdown) {
    }

    public static final long DEFAULT_GEN_NOMINAL_BUDGET_NANOS = 8_000_000L;
    public static final long DEFAULT_GHOST_NOMINAL_BUDGET_NANOS = 6_000_000L;

    private final Object lock = new Object();
    private final long requestSeq;
    private long requestCaptureNanos;
    private long startupTotalNanos;
    private long terrainFingerprintNanos;
    private long preflightNanos;
    private long chunkFootprintNanos;
    private long beginSessionNanos;
    private long prepareTotalNanos;
    private long maxSingleEdgeNanos;
    private long maxSingleJunctionNanos;
    private long worldSnapshotCaptureNanos;
    private long maxWorldSnapshotCaptureNanos;
    private int worldSnapshotBlockIdCount;
    private int worldSnapshotSetBlockArgCount;
    private int worldSnapshotRawQueryCount;
    private long aggregationMergeNanos;
    private long maxValidationTickNanos;
    private long backgroundQueueNanos;
    private long backgroundComputeNanos;
    private long mainThreadDeliveryNanos;
    private long cancelLatencyNanos;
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

    public void recordRequestCapture(long nanos) {
        synchronized (lock) {
            this.requestCaptureNanos = Math.max(0L, nanos);
        }
    }

    public void recordStartup(long totalNanos, long terrainFpNanos, long preflightNanos, long footprintNanos) {
        synchronized (lock) {
            this.startupTotalNanos = Math.max(0L, totalNanos);
            this.terrainFingerprintNanos = Math.max(0L, terrainFpNanos);
            this.preflightNanos = Math.max(0L, preflightNanos);
            if (footprintNanos > 0L) {
                this.chunkFootprintNanos = footprintNanos;
            }
        }
    }

    public void recordChunkFootprint(long nanos) {
        synchronized (lock) {
            this.chunkFootprintNanos = Math.max(0L, nanos);
        }
    }

    public void recordBeginSession(long nanos) {
        synchronized (lock) {
            this.beginSessionNanos = Math.max(0L, nanos);
        }
    }

    public void recordPrepare(long nanos) {
        synchronized (lock) {
            this.prepareTotalNanos = Math.max(0L, nanos);
        }
    }

    public void recordSingleEdge(long nanos) {
        synchronized (lock) {
            if (nanos > maxSingleEdgeNanos) {
                maxSingleEdgeNanos = nanos;
            }
        }
    }

    public void recordSingleJunction(long nanos) {
        synchronized (lock) {
            if (nanos > maxSingleJunctionNanos) {
                maxSingleJunctionNanos = nanos;
            }
        }
    }

    public void recordWorldSnapshotCapture(long nanos) {
        recordWorldSnapshotCapture(nanos, 0, 0, 0);
    }

    /** APB10: 记录真实世界快照采集耗时、最大单次采集耗时、Block ID/SetBlock 参数捕获数与去重前查询数。 */
    public void recordWorldSnapshotCapture(
            long nanos,
            int blockIdCount,
            int setBlockArgCount,
            int rawQueryCount) {
        synchronized (lock) {
            long clamped = Math.max(0L, nanos);
            this.worldSnapshotCaptureNanos += clamped;
            if (clamped > this.maxWorldSnapshotCaptureNanos) {
                this.maxWorldSnapshotCaptureNanos = clamped;
            }
            this.worldSnapshotBlockIdCount += Math.max(0, blockIdCount);
            this.worldSnapshotSetBlockArgCount += Math.max(0, setBlockArgCount);
            this.worldSnapshotRawQueryCount += Math.max(0, rawQueryCount);
        }
    }

    public void recordAggregationMerge(long nanos) {
        synchronized (lock) {
            if (nanos > aggregationMergeNanos) {
                aggregationMergeNanos = nanos;
            }
        }
    }

    public void recordValidationTick(long nanos) {
        synchronized (lock) {
            if (nanos > maxValidationTickNanos) {
                maxValidationTickNanos = nanos;
            }
        }
    }

    public void recordBackgroundTask(long queueNanos, long computeNanos) {
        synchronized (lock) {
            this.backgroundQueueNanos += Math.max(0L, queueNanos);
            this.backgroundComputeNanos += Math.max(0L, computeNanos);
        }
    }

    public void recordMainThreadDelivery(long nanos) {
        synchronized (lock) {
            this.mainThreadDeliveryNanos += Math.max(0L, nanos);
        }
    }

    public void recordCancelLatency(long nanos) {
        synchronized (lock) {
            if (nanos > cancelLatencyNanos) {
                cancelLatencyNanos = nanos;
            }
        }
    }

    public void recordTick(long nanos) {
        synchronized (lock) {
            tickNanos.add(Math.max(0L, nanos));
        }
    }

    public void recordGhostBeginConvert(long nanos, int totalBlocks) {
        synchronized (lock) {
            this.ghostBeginConvertNanos = Math.max(0L, nanos);
            this.ghostTotalBlocks = Math.max(0, totalBlocks);
        }
    }

    public void recordGhostClearOld(long nanos) {
        synchronized (lock) {
            this.ghostClearOldNanos += Math.max(0L, nanos);
        }
    }

    public void recordGhostBatch(long mapBuildNanos, long addBlocksNanos) {
        synchronized (lock) {
            this.ghostBatchMapBuildNanos += Math.max(0L, mapBuildNanos);
            this.ghostAddBlocksNanos += Math.max(0L, addBlocksNanos);
            this.ghostBatchCount++;
        }
    }

    public void recordGhostTick(long nanos) {
        synchronized (lock) {
            ghostTickNanos.add(Math.max(0L, nanos));
        }
    }

    public void recordGhostFinalUiUpdate(long nanos) {
        synchronized (lock) {
            this.ghostFinalUiUpdateNanos += Math.max(0L, nanos);
        }
    }

    public Snapshot snapshot() {
        synchronized (lock) {
            return new Snapshot(
                requestSeq,
                requestCaptureNanos,
                startupTotalNanos,
                terrainFingerprintNanos,
                preflightNanos,
                chunkFootprintNanos,
                beginSessionNanos,
                prepareTotalNanos,
                maxSingleEdgeNanos,
                maxSingleJunctionNanos,
                worldSnapshotCaptureNanos,
                maxWorldSnapshotCaptureNanos,
                worldSnapshotBlockIdCount,
                worldSnapshotSetBlockArgCount,
                worldSnapshotRawQueryCount,
                aggregationMergeNanos,
                maxValidationTickNanos,
                backgroundQueueNanos,
                backgroundComputeNanos,
                mainThreadDeliveryNanos,
                cancelLatencyNanos,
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
}
