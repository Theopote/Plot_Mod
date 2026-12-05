package com.plot.plugin.road.terrain.snapshot;

import java.util.Objects;

/**
 * Phase 2.6.4.2B.2 (B.1-07 / TSF04 / TSF06 / B2-06): 不可变地形快照统一请求内存软/硬预算与线程安全所有权会话。
 * <p>
 * B2-06: {@link RequestBudgetSession} 采用内部锁保证后台规划线程与世界采集线程交接时的线程安全，
 * 并分别追踪存活的 L1 计划、L1 Builder、L1 快照、L2 计划、L2 Builder、L2 快照与指纹临时内存，
 * 确保对象仍存活期间不提前释放其预算占用。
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
     * TSF06 / B2-06: 线程安全统一请求级内存预算会话，追踪所有存活对象的实时总占用与历史峰值。
     */
    public static final class RequestBudgetSession {
        private final Object lock = new Object();
        private final RoadTerrainMemoryBudget budget;
        private long l1PlanBytes;
        private long l1BuilderBytes;
        private long columnSnapshotBytes;
        private long l2PlanBytes;
        private long l2BuilderBytes;
        private long volumeSnapshotBytes;
        private long fingerprintTempBytes;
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
            synchronized (lock) {
                return columnSnapshotBytes;
            }
        }

        public long volumeSnapshotBytes() {
            synchronized (lock) {
                return volumeSnapshotBytes;
            }
        }

        public long l1PlanBytes() {
            synchronized (lock) {
                return l1PlanBytes;
            }
        }

        public long l2PlanBytes() {
            synchronized (lock) {
                return l2PlanBytes;
            }
        }

        public long activePlanTempBytes() {
            synchronized (lock) {
                return activePlanTempBytes + l1PlanBytes + l2PlanBytes + l1BuilderBytes + l2BuilderBytes + fingerprintTempBytes;
            }
        }

        public long currentEstimatedBytes() {
            synchronized (lock) {
                return sumLocked();
            }
        }

        public long peakEstimatedBytes() {
            synchronized (lock) {
                return peakEstimatedBytes;
            }
        }

        public long budgetCheckNanos() {
            synchronized (lock) {
                return budgetCheckNanos;
            }
        }

        public boolean isHardBudgetExceeded() {
            synchronized (lock) {
                return hardBudgetExceeded;
            }
        }

        public BudgetStatus currentBudgetStatus() {
            synchronized (lock) {
                return budget.evaluate(peakEstimatedBytes);
            }
        }

        /** B2-06: 更新 L1 存活计划占用（仅在 L1 捕获结束并丢弃计划引用后才可归零）。 */
        public boolean updateL1PlanBytes(long bytes) {
            return updateLocked(() -> this.l1PlanBytes = Math.max(0L, bytes));
        }

        public void releaseL1PlanBytes() {
            synchronized (lock) {
                this.l1PlanBytes = 0L;
            }
        }

        /** B2-06: 更新 L1 采集 Builder 占用。 */
        public boolean updateL1BuilderBytes(long bytes) {
            return updateLocked(() -> this.l1BuilderBytes = Math.max(0L, bytes));
        }

        /** B2-06: 将 L1 Builder 所有权零拷贝转移为不可变 L1 快照（不重复计费，不提前释放）。 */
        public boolean promoteL1BuilderToSnapshot(long snapshotBytes) {
            return updateLocked(() -> {
                this.l1BuilderBytes = 0L;
                this.columnSnapshotBytes = Math.max(0L, snapshotBytes);
            });
        }

        /** B2-06: 更新 L2 存活计划占用。 */
        public boolean updateL2PlanBytes(long bytes) {
            return updateLocked(() -> this.l2PlanBytes = Math.max(0L, bytes));
        }

        public void releaseL2PlanBytes() {
            synchronized (lock) {
                this.l2PlanBytes = 0L;
            }
        }

        /** B2-06: 更新 L2 采集 Builder 占用。 */
        public boolean updateL2BuilderBytes(long bytes) {
            return updateLocked(() -> this.l2BuilderBytes = Math.max(0L, bytes));
        }

        /** B2-06: 将 L2 Builder 所有权零拷贝转移为不可变 L2 快照。 */
        public boolean promoteL2BuilderToSnapshot(long snapshotBytes) {
            return updateLocked(() -> {
                this.l2BuilderBytes = 0L;
                this.volumeSnapshotBytes = Math.max(0L, snapshotBytes);
            });
        }

        /** B2-06: 更新指纹计算临时缓冲区占用。 */
        public boolean updateFingerprintTempBytes(long bytes) {
            return updateLocked(() -> this.fingerprintTempBytes = Math.max(0L, bytes));
        }

        public void releaseFingerprintTempBytes() {
            synchronized (lock) {
                this.fingerprintTempBytes = 0L;
            }
        }

        /** 取消或失效时释放全部未完成临时结构与快照占用（保留 peakEstimatedBytes 供诊断）。 */
        public void releaseAllLiveBytes() {
            synchronized (lock) {
                this.l1PlanBytes = 0L;
                this.l1BuilderBytes = 0L;
                this.columnSnapshotBytes = 0L;
                this.l2PlanBytes = 0L;
                this.l2BuilderBytes = 0L;
                this.volumeSnapshotBytes = 0L;
                this.fingerprintTempBytes = 0L;
                this.activePlanTempBytes = 0L;
            }
        }

        /** 兼容旧调用：动态更新规划期临时占用并校验硬预算。 */
        public boolean updatePlanTempBytes(long tempBytes) {
            return updateLocked(() -> this.activePlanTempBytes = Math.max(0L, tempBytes));
        }

        public void releasePlanTempBytes() {
            synchronized (lock) {
                this.activePlanTempBytes = 0L;
            }
        }

        public boolean updateColumnSnapshotBytes(long bytes) {
            return updateLocked(() -> this.columnSnapshotBytes = Math.max(0L, bytes));
        }

        public boolean updateVolumeSnapshotBytes(long bytes) {
            return updateLocked(() -> this.volumeSnapshotBytes = Math.max(0L, bytes));
        }

        private boolean updateLocked(Runnable mutator) {
            long t0 = System.nanoTime();
            synchronized (lock) {
                try {
                    mutator.run();
                    long current = sumLocked();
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

        private long sumLocked() {
            return l1PlanBytes + l1BuilderBytes + columnSnapshotBytes
                + l2PlanBytes + l2BuilderBytes + volumeSnapshotBytes
                + fingerprintTempBytes + activePlanTempBytes;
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
