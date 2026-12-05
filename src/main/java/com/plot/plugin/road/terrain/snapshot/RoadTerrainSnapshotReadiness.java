package com.plot.plugin.road.terrain.snapshot;

import com.plot.api.world.ICoordinateService;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.CaptureOutcome;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.RequestBudgetSession;

import java.util.Objects;

/**
 * Phase 2.6.4.2B.2 (TSF04 / TSF09 / TSF11): 显式两级就绪门禁（{@code COLUMN_READY} / {@code GENERATION_READY}）。
 * <p>
 * <ul>
 *   <li>TSF09: 严格校验 {@code sampler} 内部持有的快照实例与通过门禁的 {@code Outcome} 快照为同一对象
 *       （引用同一性 {@code ==}），彻底杜绝“校验快照 A 后消费快照 B”。</li>
 *   <li>TSF11: 提供 {@link #evaluateColumnReady}（仅允许 L1 列级查询与标高求解）与
 *       {@link #evaluateGenerationReady}（允许完整道路生成）两级门禁；生产上下文 {@link ProductionContext}
 *       强制要求完整的世界会话、维度、正地形世代与合法投影指纹，绝不允许通过 {@code null} 或非正数跳过校验。</li>
 * </ul>
 */
public final class RoadTerrainSnapshotReadiness {

    public enum ReadinessStatus {
        COLUMN_READY,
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

    /**
     * TSF11: 生产级严格当前环境上下文（所有字段必须完整有效，禁止 null 或非正世代跳过校验）。
     */
    public record ProductionContext(
            String worldSessionKey,
            String dimensionId,
            long currentTerrainEpoch,
            String currentProjectionFingerprint) {

        public ProductionContext {
            worldSessionKey = worldSessionKey != null ? worldSessionKey.trim() : "";
            dimensionId = dimensionId != null ? dimensionId.trim() : "";
            currentProjectionFingerprint = currentProjectionFingerprint != null
                ? currentProjectionFingerprint.trim()
                : "";
        }

        public boolean isCompleteAndValid() {
            return !worldSessionKey.isBlank()
                && !dimensionId.isBlank()
                && currentTerrainEpoch > 0L
                && RoadTerrainSnapshotIdentity.isValidProjectionFingerprint(currentProjectionFingerprint);
        }
    }

    public record Evaluation(ReadinessStatus status, String detail, SnapshotTerrainSampler validatedSampler) {
        public Evaluation(ReadinessStatus status, String detail) {
            this(status, detail, null);
        }

        public boolean isColumnReady() {
            return status == ReadinessStatus.COLUMN_READY || status == ReadinessStatus.GENERATION_READY;
        }

        public boolean isGenerationReady() {
            return status == ReadinessStatus.GENERATION_READY;
        }

        public static Evaluation columnReady(SnapshotTerrainSampler sampler) {
            return new Evaluation(ReadinessStatus.COLUMN_READY, "", sampler);
        }

        public static Evaluation generationReady(SnapshotTerrainSampler sampler) {
            return new Evaluation(ReadinessStatus.GENERATION_READY, "", sampler);
        }

        public static Evaluation rejected(ReadinessStatus status, String detail) {
            return new Evaluation(status, detail != null ? detail : status.name(), null);
        }
    }

    private RoadTerrainSnapshotReadiness() {
    }

    /**
     * TSF11: Level-1 列级快照专用门禁（{@code COLUMN_READY}），仅允许列级查询与后台纵断面/标高求解。
     */
    public static Evaluation evaluateColumnReady(
            CaptureOutcome<RoadColumnTerrainSnapshot> l1Outcome,
            SnapshotTerrainSampler sampler,
            RequestBudgetSession budgetSession,
            RoadPreviewCancellationToken cancellationToken,
            ProductionContext currentContext) {
        Evaluation ctxErr = validateProductionContext(currentContext);
        if (ctxErr != null) {
            return ctxErr;
        }
        if (cancellationToken != null && cancellationToken.isCancelled()) {
            return Evaluation.rejected(ReadinessStatus.REQUEST_CANCELLED,
                "Request cancelled: " + cancellationToken.reason());
        }
        if (budgetSession != null && budgetSession.isHardBudgetExceeded()) {
            return Evaluation.rejected(ReadinessStatus.BUDGET_EXCEEDED,
                "Peak bytes " + budgetSession.peakEstimatedBytes()
                    + " exceeded hard budget " + budgetSession.budget().hardBudgetBytes());
        }
        Evaluation l1Err = validateOutcome("Level-1", l1Outcome);
        if (l1Err != null) {
            return l1Err;
        }
        if (sampler == null || sampler.isInvalidated()) {
            return Evaluation.rejected(ReadinessStatus.SNAPSHOT_INVALIDATED,
                "Column snapshot sampler is missing or invalidated");
        }
        // TSF09: 严格校验采样器持有的快照对象与通过门禁的 Outcome 快照为同一实例
        if (sampler.columnSnapshot() != l1Outcome.snapshot()) {
            return Evaluation.rejected(ReadinessStatus.IDENTITY_MISMATCH,
                "TSF09: Sampler does not own the validated Level-1 column snapshot");
        }
        Evaluation idErr = validateIdentityAgainstContext(l1Outcome.snapshot().identity(), currentContext);
        if (idErr != null) {
            return idErr;
        }
        return Evaluation.columnReady(sampler);
    }

    /**
     * TSF09 / TSF11: 由门禁统一构造并返回经过验证的 L1-only {@link SnapshotTerrainSampler}。
     */
    public static Evaluation evaluateAndCreateColumnSampler(
            CaptureOutcome<RoadColumnTerrainSnapshot> l1Outcome,
            ICoordinateService frozenCoordinates,
            RequestBudgetSession budgetSession,
            RoadPreviewCancellationToken cancellationToken,
            ProductionContext currentContext) {
        Evaluation ctxErr = validateProductionContext(currentContext);
        if (ctxErr != null) {
            return ctxErr;
        }
        Evaluation l1Err = validateOutcome("Level-1", l1Outcome);
        if (l1Err != null) {
            return l1Err;
        }
        SnapshotTerrainSampler sampler;
        try {
            sampler = SnapshotTerrainSampler.columnsOnly(frozenCoordinates, l1Outcome.snapshot());
        } catch (IllegalArgumentException e) {
            return Evaluation.rejected(ReadinessStatus.PROJECTION_INVALID, e.getMessage());
        }
        return evaluateColumnReady(l1Outcome, sampler, budgetSession, cancellationToken, currentContext);
    }

    /**
     * TSF09 / TSF11: 完整两级快照生产级生成就绪门禁（{@code GENERATION_READY}）。
     */
    public static Evaluation evaluateGenerationReady(
            CaptureOutcome<RoadColumnTerrainSnapshot> l1Outcome,
            CaptureOutcome<RoadVolumeTerrainSnapshot> l2Outcome,
            SnapshotTerrainSampler sampler,
            RequestBudgetSession budgetSession,
            RoadPreviewCancellationToken cancellationToken,
            ProductionContext currentContext) {
        Evaluation ctxErr = validateProductionContext(currentContext);
        if (ctxErr != null) {
            return ctxErr;
        }
        if (cancellationToken != null && cancellationToken.isCancelled()) {
            return Evaluation.rejected(ReadinessStatus.REQUEST_CANCELLED,
                "Request cancelled: " + cancellationToken.reason());
        }
        if (budgetSession != null && budgetSession.isHardBudgetExceeded()) {
            return Evaluation.rejected(ReadinessStatus.BUDGET_EXCEEDED,
                "Peak bytes " + budgetSession.peakEstimatedBytes()
                    + " exceeded hard budget " + budgetSession.budget().hardBudgetBytes());
        }
        Evaluation l1Err = validateOutcome("Level-1", l1Outcome);
        if (l1Err != null) {
            return l1Err;
        }
        Evaluation l2Err = validateOutcome("Level-2", l2Outcome);
        if (l2Err != null) {
            return l2Err;
        }
        if (sampler == null || sampler.isInvalidated()) {
            return Evaluation.rejected(ReadinessStatus.SNAPSHOT_INVALIDATED,
                "Snapshot sampler is missing or invalidated");
        }
        // TSF09: 必须验证采样器持有的两级快照对象与通过门禁的 Outcome 快照完全一致
        if (sampler.columnSnapshot() != l1Outcome.snapshot()
                || sampler.volumeSnapshot() != l2Outcome.snapshot()) {
            return Evaluation.rejected(ReadinessStatus.IDENTITY_MISMATCH,
                "TSF09: Sampler does not own the validated Level-1/Level-2 snapshots");
        }
        RoadTerrainSnapshotIdentity l1Id = l1Outcome.snapshot().identity();
        RoadTerrainSnapshotIdentity l2Id = l2Outcome.snapshot().identity();
        if (!l1Id.hasSameCaptureContext(l2Id)) {
            return Evaluation.rejected(ReadinessStatus.IDENTITY_MISMATCH,
                "Level-1 and Level-2 snapshots have mismatched capture context");
        }
        Evaluation idErr = validateIdentityAgainstContext(l1Id, currentContext);
        if (idErr != null) {
            return idErr;
        }
        return Evaluation.generationReady(sampler);
    }

    /**
     * TSF09 / TSF11: 由门禁统一构造并返回经过验证的完整两级 {@link SnapshotTerrainSampler}。
     */
    public static Evaluation evaluateAndCreateGenerationSampler(
            CaptureOutcome<RoadColumnTerrainSnapshot> l1Outcome,
            CaptureOutcome<RoadVolumeTerrainSnapshot> l2Outcome,
            ICoordinateService frozenCoordinates,
            RequestBudgetSession budgetSession,
            RoadPreviewCancellationToken cancellationToken,
            ProductionContext currentContext) {
        Evaluation ctxErr = validateProductionContext(currentContext);
        if (ctxErr != null) {
            return ctxErr;
        }
        Evaluation l1Err = validateOutcome("Level-1", l1Outcome);
        if (l1Err != null) {
            return l1Err;
        }
        Evaluation l2Err = validateOutcome("Level-2", l2Outcome);
        if (l2Err != null) {
            return l2Err;
        }
        SnapshotTerrainSampler sampler;
        try {
            sampler = SnapshotTerrainSampler.of(frozenCoordinates, l1Outcome.snapshot(), l2Outcome.snapshot());
        } catch (IllegalArgumentException e) {
            return Evaluation.rejected(ReadinessStatus.IDENTITY_MISMATCH, e.getMessage());
        }
        return evaluateGenerationReady(l1Outcome, l2Outcome, sampler, budgetSession, cancellationToken, currentContext);
    }

    /**
     * 兼容旧签名：内部转为严格 {@link ProductionContext}（不再允许通过 null 或非正世代跳过校验）。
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
        ProductionContext ctx = new ProductionContext(
            expectedWorldSessionKey, expectedDimensionId, currentTerrainEpoch, currentProjectionFingerprint);
        return evaluateGenerationReady(l1Outcome, l2Outcome, sampler, budgetSession, cancellationToken, ctx);
    }

    private static Evaluation validateProductionContext(ProductionContext ctx) {
        if (ctx == null) {
            return Evaluation.rejected(ReadinessStatus.WORLD_IDENTITY_INVALID,
                "TSF11: ProductionContext is required");
        }
        if (ctx.worldSessionKey().isBlank() || ctx.dimensionId().isBlank() || ctx.currentTerrainEpoch() <= 0L) {
            return Evaluation.rejected(ReadinessStatus.WORLD_IDENTITY_INVALID,
                "TSF11: ProductionContext requires non-blank worldSessionKey, dimensionId and positive terrainEpoch");
        }
        if (!RoadTerrainSnapshotIdentity.isValidProjectionFingerprint(ctx.currentProjectionFingerprint())) {
            return Evaluation.rejected(ReadinessStatus.PROJECTION_INVALID,
                "TSF11: ProductionContext projection fingerprint is invalid: " + ctx.currentProjectionFingerprint());
        }
        return null;
    }

    private static Evaluation validateOutcome(String label, CaptureOutcome<?> outcome) {
        if (outcome == null || !outcome.isCaptureFinished()) {
            if (outcome != null && outcome.isBudgetExceeded()) {
                return Evaluation.rejected(ReadinessStatus.BUDGET_EXCEEDED, outcome.reason());
            }
            if (outcome != null && outcome.isCancelled()) {
                return Evaluation.rejected(ReadinessStatus.REQUEST_CANCELLED, outcome.reason());
            }
            return Evaluation.rejected(ReadinessStatus.CAPTURE_NOT_FINISHED, label + " capture not finished");
        }
        if (!outcome.isCoverageComplete()) {
            return Evaluation.rejected(ReadinessStatus.COVERAGE_INCOMPLETE,
                label + " terrain coverage is incomplete (unloaded chunks present)");
        }
        return null;
    }

    private static Evaluation validateIdentityAgainstContext(
            RoadTerrainSnapshotIdentity id, ProductionContext ctx) {
        if (!RoadTerrainSnapshotIdentity.isValidProjectionFingerprint(id.projectionFingerprint())) {
            return Evaluation.rejected(ReadinessStatus.PROJECTION_INVALID,
                "Snapshot projection fingerprint is invalid: " + id.projectionFingerprint());
        }
        if (!id.hasValidWorldIdentity()) {
            return Evaluation.rejected(ReadinessStatus.WORLD_IDENTITY_INVALID,
                "Snapshot world identity is incomplete");
        }
        if (!Objects.equals(ctx.worldSessionKey(), id.worldSessionKey())) {
            return Evaluation.rejected(ReadinessStatus.IDENTITY_MISMATCH, "World session key mismatch");
        }
        if (!Objects.equals(ctx.dimensionId(), id.dimensionId())) {
            return Evaluation.rejected(ReadinessStatus.IDENTITY_MISMATCH, "Dimension ID mismatch");
        }
        if (id.terrainEpoch() != ctx.currentTerrainEpoch()) {
            return Evaluation.rejected(ReadinessStatus.TERRAIN_EPOCH_STALE,
                "Terrain epoch changed: snapshot=" + id.terrainEpoch() + ", current=" + ctx.currentTerrainEpoch());
        }
        if (!Objects.equals(ctx.currentProjectionFingerprint(), id.projectionFingerprint())) {
            return Evaluation.rejected(ReadinessStatus.PROJECTION_STALE, "Projection fingerprint changed");
        }
        return null;
    }
}
