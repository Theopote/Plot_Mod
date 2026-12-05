package com.plot.plugin.road.async;

import java.util.Objects;
import java.util.UUID;

/**
 * APB03: 统一预览请求有效性门禁契约。
 * <p>
 * 在后台任务接收、主线程结果发布、Ghost 分批上传与建造门禁中复用同一套 8 维校验：
 * {@code requestId/requestSeq}、{@code projectId}、{@code networkEditVersion}、
 * {@code configVersionFingerprint}、{@code projectionVersionFingerprint}、
 * {@code worldSessionKey}、{@code terrainEpoch}、取消状态。
 */
public final class RoadPreviewRequestValidity {
    private RoadPreviewRequestValidity() {
    }

    public record CurrentContext(
            UUID activeRequestId,
            long activeRequestSeq,
            String projectId,
            long networkEditVersion,
            long configVersionFingerprint,
            long projectionVersionFingerprint,
            String worldSessionKey,
            long terrainEpoch) {
    }

    public record Result(boolean valid, String rejectReason) {
        public static final Result OK = new Result(true, "");

        public static Result rejected(String reason) {
            return new Result(false, reason != null ? reason : "invalid");
        }
    }

    public static Result validate(RoadPreviewRequest request, CurrentContext current) {
        if (request == null || current == null) {
            return Result.rejected("null-request-or-context");
        }
        if (request.isCancelled()) {
            return Result.rejected("cancelled:" + request.cancellationToken().reason());
        }
        if (current.activeRequestId() != null && !current.activeRequestId().equals(request.requestId())) {
            return Result.rejected("request-id-mismatch");
        }
        if (current.activeRequestSeq() > 0L && current.activeRequestSeq() != request.requestSeq()) {
            return Result.rejected("request-seq-mismatch");
        }
        if (!Objects.equals(request.projectId(), current.projectId() != null ? current.projectId() : "")) {
            return Result.rejected("project-changed");
        }
        if (request.networkEditVersion() != current.networkEditVersion()) {
            return Result.rejected("network-edit-version-changed");
        }
        if (request.configVersionFingerprint() != current.configVersionFingerprint()) {
            return Result.rejected("config-version-changed");
        }
        if (request.projectionVersionFingerprint() != current.projectionVersionFingerprint()) {
            return Result.rejected("projection-version-changed");
        }
        if (!request.worldSessionKey().isEmpty()
                && !Objects.equals(request.worldSessionKey(), current.worldSessionKey())) {
            return Result.rejected("world-session-changed");
        }
        if (request.terrainEpoch() != current.terrainEpoch()) {
            return Result.rejected("terrain-epoch-changed");
        }
        return Result.OK;
    }
}
