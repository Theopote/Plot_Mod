package com.plot.plugin.road.terrain.snapshot;

import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.CaptureOutcome;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.RequestBudgetSession;

import java.util.Objects;

/**
 * Phase 2.6.4.2B.1-Final (TSF04): 显式区分「采集结束」「覆盖完整」与「生成就绪（GENERATION_READY）」门禁。
 * <p>
 * 后续调度层严禁仅凭 {@code CaptureOutcome.isCaptureFinished()} 启动后台道路生成，
 * 必须通过 {@link #evaluate} 校验全部 7 项前置条件。
 */
public final class RoadTerrainSnapshotReadiness {

    public enum ReadinessStatus {
        GENERATION_READY,
        CAPTURE_NOT_FINISHED,
        COVERAGE_INCOMPLETE,
        IDENTITY_MISMATCH,
        WORLD_IDENTITY_INVALID,
        PROJECTION_INVALID,
        REQUEST_CANCELLED,
        TERRAIN_EPOCH_STALE,
        PROJECTION_STALE,
        BUDGET_EXCEEDED,
        SNAPSHOT_INVALIDATED
    }

    public record Evaluation(ReadinessStatus status, String detail) {
        public boolean isGenerationReady() {
            return status == ReadinessStatus.GENERATION_READY;
        }

        public static Evaluation ready() {
            return new Evaluation(ReadinessStatus.GENERATION_READY, "");
        }

        public static Evaluation rejected(ReadinessStatus status, String detail) {
            return new Evaluation(status, detail != null ? detail : status.name());
        }
    }

    private RoadTerrainSnapshotReadiness() {
    }

    /**
     * 校验一次完整地形快照请求是否满足生成就绪（GENERATION_READY）的全部契约条件。
     */
    public static Evaluation evaluate(
            CaptureOutcome<RoadColumnTerrainSnapshot> l1Outcome,
            CaptureOutcome<RoadVolumeTerrainSnapshot> l2Outcome,
            SnapshotTerrainSampler sampler,
            RequestBudgetSession budgetSession,
            RoadPreviewCancellationToken cancellationToken,
            String expectedWorldSessionKey,
            String expectedDimensionId,
            long currentTerrainEpoch,
            String currentProjectionFingerprint) {
        // 1. 请求未取消
        if (cancellationToken != null && cancellationToken.isCancelled()) {
            return Evaluation.rejected(ReadinessStatus.REQUEST_CANCELLED,
                "Request cancelled: " + cancellationToken.reason());
        }
        // 2. 统一预算未超限
        if (budgetSession != null && budgetSession.isHardBudgetExceeded()) {
            return Evaluation.rejected(ReadinessStatus.BUDGET_EXCEEDED,
                "Peak bytes " + budgetSession.peakEstimatedBytes()
                    + " exceeded hard budget " + budgetSession.budget().hardBudgetBytes());
        }
        // 3. 一级/二级采集均已完成（且非预算超限/取消）
        if (l1Outcome == null || !l1Outcome.isCaptureFinished()) {
            if (l1Outcome != null && l1Outcome.isBudgetExceeded()) {
                return Evaluation.rejected(ReadinessStatus.BUDGET_EXCEEDED, l1Outcome.reason());
            }
            if (l1Outcome != null && l1Outcome.isCancelled()) {
                return Evaluation.rejected(ReadinessStatus.REQUEST_CANCELLED, l1Outcome.reason());
            }
            return Evaluation.rejected(ReadinessStatus.CAPTURE_NOT_FINISHED, "Level-1 capture not finished");
        }
        if (l2Outcome == null || !l2Outcome.isCaptureFinished()) {
            if (l2Outcome != null && l2Outcome.isBudgetExceeded()) {
                return Evaluation.rejected(ReadinessStatus.BUDGET_EXCEEDED, l2Outcome.reason());
            }
            if (l2Outcome != null && l2Outcome.isCancelled()) {
                return Evaluation.rejected(ReadinessStatus.REQUEST_CANCELLED, l2Outcome.reason());
            }
            return Evaluation.rejected(ReadinessStatus.CAPTURE_NOT_FINISHED, "Level-2 capture not finished");
        }
        // 4. 必要覆盖数据完整（无未加载区块、无截断）
        if (!l1Outcome.isCoverageComplete() || !l2Outcome.isCoverageComplete()) {
            return Evaluation.rejected(ReadinessStatus.COVERAGE_INCOMPLETE,
                "Incomplete terrain coverage: l1Complete=" + l1Outcome.isCoverageComplete()
                    + ", l2Complete=" + l2Outcome.isCoverageComplete());
        }
        // 5. 快照采样器未失效
        if (sampler == null || sampler.isInvalidated()) {
            return Evaluation.rejected(ReadinessStatus.SNAPSHOT_INVALIDATED, "Snapshot sampler is missing or invalidated");
        }
        // 6. 两级快照共同世界身份一致且合法
        RoadTerrainSnapshotIdentity l1Id = l1Outcome.snapshot().identity();
        RoadTerrainSnapshotIdentity l2Id = l2Outcome.snapshot().identity();
        if (!l1Id.hasSameCaptureContext(l2Id)) {
            return Evaluation.rejected(ReadinessStatus.IDENTITY_MISMATCH,
                "Level-1 and Level-2 snapshots have mismatched capture context");
        }
        if (!RoadTerrainSnapshotIdentity.isValidProjectionFingerprint(l1Id.projectionFingerprint())) {
            return Evaluation.rejected(ReadinessStatus.PROJECTION_INVALID,
                "Snapshot projection fingerprint is invalid: " + l1Id.projectionFingerprint());
        }
        if (!l1Id.hasValidWorldIdentity()) {
            return Evaluation.rejected(ReadinessStatus.WORLD_IDENTITY_INVALID,
                "Snapshot world identity is incomplete");
        }
        if (expectedWorldSessionKey != null && !Objects.equals(expectedWorldSessionKey.trim(), l1Id.worldSessionKey())) {
            return Evaluation.rejected(ReadinessStatus.IDENTITY_MISMATCH, "World session key mismatch");
        }
        if (expectedDimensionId != null && !Objects.equals(expectedDimensionId.trim(), l1Id.dimensionId())) {
            return Evaluation.rejected(ReadinessStatus.IDENTITY_MISMATCH, "Dimension ID mismatch");
        }
        // 7. 地形世代未变化且投影未漂移
        if (currentTerrainEpoch > 0L && l1Id.terrainEpoch() != currentTerrainEpoch) {
            return Evaluation.rejected(ReadinessStatus.TERRAIN_EPOCH_STALE,
                "Terrain epoch changed: snapshot=" + l1Id.terrainEpoch() + ", current=" + currentTerrainEpoch);
        }
        if (currentProjectionFingerprint != null
                && !Objects.equals(currentProjectionFingerprint.trim(), l1Id.projectionFingerprint())) {
            return Evaluation.rejected(ReadinessStatus.PROJECTION_STALE, "Projection fingerprint changed");
        }
        return Evaluation.ready();
    }
}
