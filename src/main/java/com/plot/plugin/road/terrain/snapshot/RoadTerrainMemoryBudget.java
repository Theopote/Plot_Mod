package com.plot.plugin.road.terrain.snapshot;

import java.util.Objects;

/**
 * Phase 2.6.4.2B.1-Final (B.1-07 / TSF04 / TSF06): 不可变地形快照统一请求内存软/硬预算与显式捕获结果契约。
 * <p>
 * 默认软预算 64 MiB、硬预算 128 MiB。同一预览请求的 Level-1、Level-2、采集计划与临时集合共享一份
 * {@link RequestBudgetSession}；任意环节估算峰值超出硬预算时立即终止并返回显式
 * {@link CaptureStatus#BUDGET_EXCEEDED}（{@code snapshot == null}），严禁静默截断。
 */
public record RoadTerrainMemoryBudget(long softBudgetBytes, long hardBudgetBytes) {

    public static final long DEFAULT_SOFT_BUDGET_BYTES = 64L * 1024L * 1024L;
    public static final long DEFAULT_HARD_BUDGET_BYTES = 128L * 1024L * 1024L;
    public static final RoadTerrainMemoryBudget DEFAULT =
        new RoadTerrainMemoryBudget(DEFAULT_SOFT_BUDGET_BYTES, DEFAULT_HARD_BUDGET_BYTES);

    public enum BudgetStatus {
        WITHIN_SOFT,
        SOFT_EXCEEDED,
        HARD_EXCEEDED
    }

    public enum CaptureStatus {
        COMPLETE,
        BUDGET_EXCEEDED,
        CANCELLED,
        INCOMPLETE
    }

    /**
     * TSF06: 统一请求级内存预算会话，追踪：
     * {@code M_peak = max(M_column + M_volume + M_plan_and_temp)}。
     */
    public static final class RequestBudgetSession {
        private final RoadTerrainMemoryBudget budget;
        private long columnSnapshotBytes;
        private long volumeSnapshotBytes;
        private long activePlanTempBytes;
        private long peakEstimatedBytes;
        private long budgetCheckNanos;
        private boolean hardBudgetExceeded;

        public RequestBudgetSession(RoadTerrainMemoryBudget budget) {
            this.budget = Objects.requireNonNull(budget, "budget");
        }

        public RoadTerrainMemoryBudget budget() {
            return budget;
        }

        public long columnSnapshotBytes() {
            return columnSnapshotBytes;
        }

        public long volumeSnapshotBytes() {
            return volumeSnapshotBytes;
        }

        public long activePlanTempBytes() {
            return activePlanTempBytes;
        }

        public long currentEstimatedBytes() {
            return columnSnapshotBytes + volumeSnapshotBytes + activePlanTempBytes;
        }

        public long peakEstimatedBytes() {
            return peakEstimatedBytes;
        }

        public long budgetCheckNanos() {
            return budgetCheckNanos;
        }

        public boolean isHardBudgetExceeded() {
            return hardBudgetExceeded;
        }

        public BudgetStatus currentBudgetStatus() {
            return budget.evaluate(peakEstimatedBytes);
        }

        /** 规划过程中动态更新临时计划内存占用并校验硬预算。返回 {@code false} 表示超限，必须立即终止。 */
        public boolean updatePlanTempBytes(long tempBytes) {
            long t0 = System.nanoTime();
            try {
                this.activePlanTempBytes = Math.max(0L, tempBytes);
                long current = currentEstimatedBytes();
                if (current > peakEstimatedBytes) {
                    peakEstimatedBytes = current;
                }
                if (budget.exceedsHardBudget(current)) {
                    hardBudgetExceeded = true;
                    return false;
                }
                return true;
            } finally {
                budgetCheckNanos += (System.nanoTime() - t0);
            }
        }

        /** 规划临时结构释放后归零（不影响已记录的 {@link #peakEstimatedBytes()}）。 */
        public void releasePlanTempBytes() {
            this.activePlanTempBytes = 0L;
        }

        /** 捕获 Level-1 快照过程中动态更新列快照占用并校验统一硬预算。 */
        public boolean updateColumnSnapshotBytes(long bytes) {
            long t0 = System.nanoTime();
            try {
                this.columnSnapshotBytes = Math.max(0L, bytes);
                long current = currentEstimatedBytes();
                if (current > peakEstimatedBytes) {
                    peakEstimatedBytes = current;
                }
                if (budget.exceedsHardBudget(current)) {
                    hardBudgetExceeded = true;
                    return false;
                }
                return true;
            } finally {
                budgetCheckNanos += (System.nanoTime() - t0);
            }
        }

        /** 捕获 Level-2 快照过程中动态更新体素快照占用并校验统一硬预算（叠加 Level-1）。 */
        public boolean updateVolumeSnapshotBytes(long bytes) {
            long t0 = System.nanoTime();
            try {
                this.volumeSnapshotBytes = Math.max(0L, bytes);
                long current = currentEstimatedBytes();
                if (current > peakEstimatedBytes) {
                    peakEstimatedBytes = current;
                }
                if (budget.exceedsHardBudget(current)) {
                    hardBudgetExceeded = true;
                    return false;
                }
                return true;
            } finally {
                budgetCheckNanos += (System.nanoTime() - t0);
            }
        }
    }

    public record CaptureOutcome<T>(
            CaptureStatus status,
            BudgetStatus budgetStatus,
            T snapshot,
            long estimatedBytes,
            boolean coverageComplete,
            String reason) {

        public CaptureOutcome {
            status = status != null ? status : CaptureStatus.INCOMPLETE;
            budgetStatus = budgetStatus != null ? budgetStatus : BudgetStatus.WITHIN_SOFT;
            estimatedBytes = Math.max(0L, estimatedBytes);
            reason = reason != null ? reason : "";
            if (status == CaptureStatus.BUDGET_EXCEEDED && snapshot != null) {
                throw new IllegalArgumentException(
                    "BUDGET_EXCEEDED outcome must never carry a truncated snapshot");
            }
            if (status != CaptureStatus.COMPLETE || snapshot == null) {
                coverageComplete = false;
            }
        }

        /** TSF04: 采集操作本身是否已正常执行完毕（不等同于覆盖完整或生成就绪）。 */
        public boolean isCaptureFinished() {
            return status == CaptureStatus.COMPLETE && snapshot != null;
        }

        /** TSF04: 采集完成且必要数据覆盖完整（无未加载区块）。 */
        public boolean isCoverageComplete() {
            return isCaptureFinished() && coverageComplete;
        }

        /**
         * 兼容旧调用点：等价于 {@link #isCaptureFinished()}。
         * 调度层判断是否允许进入后台道路生成必须使用 {@link RoadTerrainSnapshotReadiness#evaluate}。
         */
        public boolean isComplete() {
            return isCaptureFinished();
        }

        public boolean isBudgetExceeded() {
            return status == CaptureStatus.BUDGET_EXCEEDED;
        }

        public boolean isCancelled() {
            return status == CaptureStatus.CANCELLED;
        }

        public static <T> CaptureOutcome<T> complete(
                T snapshot, long estimatedBytes, BudgetStatus budgetStatus, boolean coverageComplete) {
            return new CaptureOutcome<>(
                CaptureStatus.COMPLETE, budgetStatus, snapshot, estimatedBytes, coverageComplete, "");
        }

        public static <T> CaptureOutcome<T> complete(
                T snapshot, long estimatedBytes, BudgetStatus budgetStatus) {
            return complete(snapshot, estimatedBytes, budgetStatus, true);
        }

        public static <T> CaptureOutcome<T> budgetExceeded(long estimatedBytes, String reason) {
            return new CaptureOutcome<>(
                CaptureStatus.BUDGET_EXCEEDED, BudgetStatus.HARD_EXCEEDED, null, estimatedBytes, false, reason);
        }

        public static <T> CaptureOutcome<T> cancelled(long estimatedBytes, String reason) {
            return new CaptureOutcome<>(
                CaptureStatus.CANCELLED, BudgetStatus.WITHIN_SOFT, null, estimatedBytes, false, reason);
        }

        public static <T> CaptureOutcome<T> incomplete(long estimatedBytes, String reason) {
            return new CaptureOutcome<>(
                CaptureStatus.INCOMPLETE, BudgetStatus.WITHIN_SOFT, null, estimatedBytes, false, reason);
        }
    }

    public RoadTerrainMemoryBudget {
        if (softBudgetBytes <= 0L) {
            throw new IllegalArgumentException("softBudgetBytes must be positive: " + softBudgetBytes);
        }
        if (hardBudgetBytes < softBudgetBytes) {
            throw new IllegalArgumentException(
                "hardBudgetBytes (" + hardBudgetBytes + ") must be >= softBudgetBytes (" + softBudgetBytes + ")");
        }
    }

    public RequestBudgetSession newRequestSession() {
        return new RequestBudgetSession(this);
    }

    public BudgetStatus evaluate(long estimatedBytes) {
        if (estimatedBytes > hardBudgetBytes) {
            return BudgetStatus.HARD_EXCEEDED;
        }
        if (estimatedBytes > softBudgetBytes) {
            return BudgetStatus.SOFT_EXCEEDED;
        }
        return BudgetStatus.WITHIN_SOFT;
    }

    public boolean exceedsHardBudget(long estimatedBytes) {
        return estimatedBytes > hardBudgetBytes;
    }

    public boolean exceedsSoftBudget(long estimatedBytes) {
        return estimatedBytes > softBudgetBytes;
    }
}
