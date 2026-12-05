package com.plot.plugin.road.terrain.snapshot;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;

import java.util.Objects;

/**
 * Phase 2.6.4.2B.1 (B.1-06): 不可变地形快照身份与增量缓存可信契约。
 * <p>
 * 仅当 {@code coverageComplete == true && trustedSource == true} 且世界会话键、维度 ID、
 * 地形世代均有效时，才允许向增量缓存提供非空 {@code incrementalCacheTerrainIdentity}；
 * 否则一律返回 {@code null}，由增量缓存强制降级为冷计算路径，杜绝不完整/未验证快照污染缓存。
 */
public record RoadTerrainSnapshotIdentity(
        String worldSessionKey,
        String dimensionId,
        long terrainEpoch,
        String projectionFingerprint,
        boolean coverageComplete,
        boolean trustedSource,
        int semanticVersion,
        String contentFingerprint) {

    public static final int CURRENT_SEMANTIC_VERSION = 1;

    public RoadTerrainSnapshotIdentity {
        worldSessionKey = worldSessionKey != null ? worldSessionKey.trim() : "";
        dimensionId = dimensionId != null ? dimensionId.trim() : "";
        projectionFingerprint = projectionFingerprint != null ? projectionFingerprint.trim() : "";
        contentFingerprint = contentFingerprint != null ? contentFingerprint.trim() : "";
        if (semanticVersion <= 0) {
            semanticVersion = CURRENT_SEMANTIC_VERSION;
        }
    }

    public static RoadTerrainSnapshotIdentity of(
            String worldSessionKey,
            String dimensionId,
            long terrainEpoch,
            ICoordinateService frozenCoordinates,
            boolean coverageComplete,
            boolean trustedSource) {
        return new RoadTerrainSnapshotIdentity(
            worldSessionKey,
            dimensionId,
            terrainEpoch,
            projectionFingerprintOf(frozenCoordinates),
            coverageComplete,
            trustedSource,
            CURRENT_SEMANTIC_VERSION,
            "");
    }

    public static RoadTerrainSnapshotIdentity untrusted(ICoordinateService frozenCoordinates) {
        return new RoadTerrainSnapshotIdentity(
            "",
            "",
            0L,
            projectionFingerprintOf(frozenCoordinates),
            false,
            false,
            CURRENT_SEMANTIC_VERSION,
            "");
    }

    /**
     * 该快照是否满足进入增量缓存的全部可信前置条件。
     */
    public boolean isCacheTrusted() {
        return coverageComplete
            && trustedSource
            && !worldSessionKey.isBlank()
            && !dimensionId.isBlank()
            && terrainEpoch > 0L;
    }

    /**
     * B.1-06: 仅当快照完整且来源可信时返回非空增量缓存地形身份；否则返回 {@code null}。
     */
    public String incrementalCacheTerrainIdentityOrNull() {
        if (!isCacheTrusted()) {
            return null;
        }
        StringBuilder sb = new StringBuilder(128);
        sb.append("snapshot:v").append(semanticVersion)
            .append("|session=").append(worldSessionKey)
            .append("|dim=").append(dimensionId)
            .append("|epoch=").append(terrainEpoch)
            .append("|proj=").append(projectionFingerprint.isEmpty() ? "identity" : projectionFingerprint);
        if (!contentFingerprint.isEmpty()) {
            sb.append("|fp=").append(contentFingerprint);
        }
        return sb.toString();
    }

    public RoadTerrainSnapshotIdentity withCoverageComplete(boolean complete) {
        if (this.coverageComplete == complete) {
            return this;
        }
        return new RoadTerrainSnapshotIdentity(
            worldSessionKey, dimensionId, terrainEpoch, projectionFingerprint,
            complete, trustedSource, semanticVersion, contentFingerprint);
    }

    public RoadTerrainSnapshotIdentity withTrustedSource(boolean trusted) {
        if (this.trustedSource == trusted) {
            return this;
        }
        return new RoadTerrainSnapshotIdentity(
            worldSessionKey, dimensionId, terrainEpoch, projectionFingerprint,
            coverageComplete, trusted, semanticVersion, contentFingerprint);
    }

    public RoadTerrainSnapshotIdentity withContentFingerprint(String fingerprint) {
        String normalized = fingerprint != null ? fingerprint.trim() : "";
        if (Objects.equals(this.contentFingerprint, normalized)) {
            return this;
        }
        return new RoadTerrainSnapshotIdentity(
            worldSessionKey, dimensionId, terrainEpoch, projectionFingerprint,
            coverageComplete, trustedSource, semanticVersion, normalized);
    }

    /**
     * 基于冻结坐标服务的三个基准点计算稳定投影指纹（覆盖平移、缩放、旋转）。
     */
    public static String projectionFingerprintOf(ICoordinateService coordinates) {
        if (coordinates == null) {
            return "identity";
        }
        try {
            Vec2d o = coordinates.canvasToMinecraftWorld(new Vec2d(0.0, 0.0));
            Vec2d x = coordinates.canvasToMinecraftWorld(new Vec2d(1000.0, 0.0));
            Vec2d z = coordinates.canvasToMinecraftWorld(new Vec2d(0.0, 1000.0));
            if (o == null || x == null || z == null) {
                return "unavailable";
            }
            return Long.toHexString(Double.doubleToLongBits(o.x)) + ","
                + Long.toHexString(Double.doubleToLongBits(o.y)) + ":"
                + Long.toHexString(Double.doubleToLongBits(x.x)) + ","
                + Long.toHexString(Double.doubleToLongBits(x.y)) + ":"
                + Long.toHexString(Double.doubleToLongBits(z.x)) + ","
                + Long.toHexString(Double.doubleToLongBits(z.y));
        } catch (RuntimeException e) {
            return "unavailable";
        }
    }
}
