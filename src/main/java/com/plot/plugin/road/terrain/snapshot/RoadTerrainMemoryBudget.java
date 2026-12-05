package com.plot.plugin.road.terrain.snapshot;

/**
 * Phase 2.6.4.2B.1 (B.1-07): 不可变地形快照内存软/硬预算与显式捕获结果契约。
 * <p>
 * 默认软预算 64 MiB、硬预算 128 MiB。超硬预算时必须返回显式 {@link CaptureStatus#BUDGET_EXCEEDED}
 * 且 {@code snapshot == null}，严禁静默截断快照后继续使用不完整数据。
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

    public record CaptureOutcome<T>(
            CaptureStatus status,
            BudgetStatus budgetStatus,
            T snapshot,
            long estimatedBytes,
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
        }

        public boolean isComplete() {
            return status == CaptureStatus.COMPLETE && snapshot != null;
        }

        public boolean isBudgetExceeded() {
            return status == CaptureStatus.BUDGET_EXCEEDED;
        }

        public boolean isCancelled() {
            return status == CaptureStatus.CANCELLED;
        }

        public static <T> CaptureOutcome<T> complete(
                T snapshot, long estimatedBytes, BudgetStatus budgetStatus) {
            return new CaptureOutcome<>(
                CaptureStatus.COMPLETE, budgetStatus, snapshot, estimatedBytes, "");
        }

        public static <T> CaptureOutcome<T> budgetExceeded(long estimatedBytes, String reason) {
            return new CaptureOutcome<>(
                CaptureStatus.BUDGET_EXCEEDED, BudgetStatus.HARD_EXCEEDED, null, estimatedBytes, reason);
        }

        public static <T> CaptureOutcome<T> cancelled(long estimatedBytes, String reason) {
            return new CaptureOutcome<>(
                CaptureStatus.CANCELLED, BudgetStatus.WITHIN_SOFT, null, estimatedBytes, reason);
        }

        public static <T> CaptureOutcome<T> incomplete(long estimatedBytes, String reason) {
            return new CaptureOutcome<>(
                CaptureStatus.INCOMPLETE, BudgetStatus.WITHIN_SOFT, null, estimatedBytes, reason);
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
