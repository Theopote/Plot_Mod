package com.plot.plugin.road.terrain.snapshot;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;

import java.util.Objects;

/**
 * Phase 2.6.4.2B.1-Final (B.1-06 / TSF02 / TSF03 / TSF08): 不可变地形快照身份与增量缓存可信契约。
 * <p>
 * <ul>
 *   <li>TSF02: 提供 {@link #hasSameCaptureContext} 供两级快照严格核验共同采集上下文
 *       （{@code worldSessionKey / dimensionId / terrainEpoch / projectionFingerprint / semanticVersion}），
 *       不要求两级快照的 {@code contentFingerprint} 相同。</li>
 *   <li>TSF03: 在生产地形失效契约尚未完整接入前，{@code incrementalCacheOptIn} 默认 {@code false}，
 *       默认禁用新快照的增量缓存身份。</li>
 *   <li>TSF08: 显式排除 {@code unavailable}、空值或含非有限值（NaN/Infinity）的投影指纹进入可信身份。</li>
 * </ul>
 */
public record RoadTerrainSnapshotIdentity(
        String worldSessionKey,
        String dimensionId,
        long terrainEpoch,
        String projectionFingerprint,
        boolean coverageComplete,
        boolean trustedSource,
        int semanticVersion,
        String contentFingerprint,
        boolean incrementalCacheOptIn) {

    public static final int CURRENT_SEMANTIC_VERSION = 1;
    public static final String UNAVAILABLE_PROJECTION = "unavailable";

    public RoadTerrainSnapshotIdentity {
        worldSessionKey = worldSessionKey != null ? worldSessionKey.trim() : "";
        dimensionId = dimensionId != null ? dimensionId.trim() : "";
        projectionFingerprint = projectionFingerprint != null ? projectionFingerprint.trim() : "";
        contentFingerprint = contentFingerprint != null ? contentFingerprint.trim() : "";
        if (semanticVersion <= 0) {
            semanticVersion = CURRENT_SEMANTIC_VERSION;
        }
    }

    /** 兼容 8 参数构造（TSF03: 默认禁用增量缓存身份）。 */
    public RoadTerrainSnapshotIdentity(
            String worldSessionKey,
            String dimensionId,
            long terrainEpoch,
            String projectionFingerprint,
            boolean coverageComplete,
            boolean trustedSource,
            int semanticVersion,
            String contentFingerprint) {
        this(worldSessionKey, dimensionId, terrainEpoch, projectionFingerprint,
            coverageComplete, trustedSource, semanticVersion, contentFingerprint, false);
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
            "",
            false);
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
            "",
            false);
    }

    /** TSF08: 投影指纹是否有效（排除空值与 {@code unavailable}）。 */
    public static boolean isValidProjectionFingerprint(String fp) {
        return fp != null && !fp.isBlank() && !UNAVAILABLE_PROJECTION.equalsIgnoreCase(fp.trim());
    }

    /** 该快照是否具有合法世界身份与有效投影（供 TSF04 生成就绪门禁校验）。 */
    public boolean hasValidWorldIdentity() {
        return !worldSessionKey.isBlank()
            && !dimensionId.isBlank()
            && terrainEpoch > 0L
            && isValidProjectionFingerprint(projectionFingerprint);
    }

    /**
     * TSF02: 校验两级快照是否来自相同采集上下文（世界会话、维度、地形世代、投影指纹、语义版本）。
     * 不比较 {@code contentFingerprint}。
     */
    public boolean hasSameCaptureContext(RoadTerrainSnapshotIdentity other) {
        if (other == null) {
            return false;
        }
        return Objects.equals(this.worldSessionKey, other.worldSessionKey)
            && Objects.equals(this.dimensionId, other.dimensionId)
            && this.terrainEpoch == other.terrainEpoch
            && Objects.equals(this.projectionFingerprint, other.projectionFingerprint)
            && this.semanticVersion == other.semanticVersion;
    }

    /**
     * 该快照是否满足进入增量缓存的全部可信前置条件（TSF03/TSF08）。
     */
    public boolean isCacheTrusted() {
        return incrementalCacheOptIn
            && coverageComplete
            && trustedSource
            && hasValidWorldIdentity();
    }

    /**
     * B.1-06 / TSF03 / TSF08: 仅当显式启用增量缓存且快照完整、来源可信、世界与投影有效时返回非空身份；
     * 否则一律返回 {@code null}。
     */
    public String incrementalCacheTerrainIdentityOrNull() {
        if (!isCacheTrusted()) {
            return null;
        }
        StringBuilder sb = new StringBuilder(160);
        sb.append("snapshot:v").append(semanticVersion)
            .append("|session=").append(worldSessionKey)
            .append("|dim=").append(dimensionId)
            .append("|epoch=").append(terrainEpoch)
            .append("|proj=").append(projectionFingerprint);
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
            complete, trustedSource, semanticVersion, contentFingerprint, incrementalCacheOptIn);
    }

    public RoadTerrainSnapshotIdentity withTrustedSource(boolean trusted) {
        if (this.trustedSource == trusted) {
            return this;
        }
        return new RoadTerrainSnapshotIdentity(
            worldSessionKey, dimensionId, terrainEpoch, projectionFingerprint,
            coverageComplete, trusted, semanticVersion, contentFingerprint, incrementalCacheOptIn);
    }

    public RoadTerrainSnapshotIdentity withContentFingerprint(String fingerprint) {
        String normalized = fingerprint != null ? fingerprint.trim() : "";
        if (Objects.equals(this.contentFingerprint, normalized)) {
            return this;
        }
        return new RoadTerrainSnapshotIdentity(
            worldSessionKey, dimensionId, terrainEpoch, projectionFingerprint,
            coverageComplete, trustedSource, semanticVersion, normalized, incrementalCacheOptIn);
    }

    /** TSF03: 显式控制是否允许本快照参与增量缓存身份输出（默认 {@code false}）。 */
    public RoadTerrainSnapshotIdentity withIncrementalCacheOptIn(boolean optIn) {
        if (this.incrementalCacheOptIn == optIn) {
            return this;
        }
        return new RoadTerrainSnapshotIdentity(
            worldSessionKey, dimensionId, terrainEpoch, projectionFingerprint,
            coverageComplete, trustedSource, semanticVersion, contentFingerprint, optIn);
    }

    /**
     * TSF08: 基于冻结坐标服务的三个基准点计算稳定投影指纹；若出现空值、NaN/Infinity 或退化行列式，
     * 返回 {@link #UNAVAILABLE_PROJECTION}。
     */
    public static String projectionFingerprintOf(ICoordinateService coordinates) {
        if (coordinates == null) {
            return UNAVAILABLE_PROJECTION;
        }
        try {
            Vec2d o = coordinates.canvasToMinecraftWorld(new Vec2d(0.0, 0.0));
            Vec2d x = coordinates.canvasToMinecraftWorld(new Vec2d(1000.0, 0.0));
            Vec2d z = coordinates.canvasToMinecraftWorld(new Vec2d(0.0, 1000.0));
            if (!isFiniteVec(o) || !isFiniteVec(x) || !isFiniteVec(z)) {
                return UNAVAILABLE_PROJECTION;
            }
            double a = (x.x - o.x) / 1000.0;
            double b = (z.x - o.x) / 1000.0;
            double c = (x.y - o.y) / 1000.0;
            double d = (z.y - o.y) / 1000.0;
            double det = a * d - b * c;
            if (!Double.isFinite(det) || Math.abs(det) < 1e-12) {
                return UNAVAILABLE_PROJECTION;
            }
            return Long.toHexString(Double.doubleToLongBits(o.x)) + ","
                + Long.toHexString(Double.doubleToLongBits(o.y)) + ":"
                + Long.toHexString(Double.doubleToLongBits(x.x)) + ","
                + Long.toHexString(Double.doubleToLongBits(x.y)) + ":"
                + Long.toHexString(Double.doubleToLongBits(z.x)) + ","
                + Long.toHexString(Double.doubleToLongBits(z.y));
        } catch (RuntimeException e) {
            return UNAVAILABLE_PROJECTION;
        }
    }

    private static boolean isFiniteVec(Vec2d v) {
        return v != null && Double.isFinite(v.x) && Double.isFinite(v.y);
    }
}
