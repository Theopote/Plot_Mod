package com.plot.plugin.road.pipeline.corridor;

import com.plot.plugin.road.solid.RoadSolidLayer;
import net.minecraft.util.math.BlockPos;

import java.util.Objects;

/**
 * 设计阶段授权的结构铺装覆盖：合法标线/轨枕/护栏可替换指定世界格的结构面期望。
 * <p>
 * 必须来自设施规划阶段，不得由图层竞争胜出结果反向签发。
 */
public record SurfaceOverlayAuthorization(
        BlockPos position,
        RoadSolidLayer overlayLayer,
        String materialId,
        String ownerId,
        RoadSolidLayer expectedSurfaceLayer,
        String targetSurfaceOwnerId) {

    public SurfaceOverlayAuthorization {
        Objects.requireNonNull(position, "position");
        Objects.requireNonNull(overlayLayer, "overlayLayer");
        Objects.requireNonNull(materialId, "materialId");
        ownerId = ownerId != null ? ownerId : "";
        targetSurfaceOwnerId = targetSurfaceOwnerId != null ? targetSurfaceOwnerId : "";
        if (materialId.isBlank()) {
            throw new IllegalArgumentException("materialId blank");
        }
        position = position.toImmutable();
    }

    /** Backward-compatible factory without explicit surface ownership. */
    public static SurfaceOverlayAuthorization of(
            BlockPos position,
            RoadSolidLayer overlayLayer,
            String materialId,
            String ownerId) {
        return new SurfaceOverlayAuthorization(
            position, overlayLayer, materialId, ownerId, null, "");
    }

    public boolean matchesMaterial(String actualMaterialId) {
        if (actualMaterialId == null || actualMaterialId.isBlank()) {
            return false;
        }
        return normalize(materialId).equals(normalize(actualMaterialId));
    }

    /**
     * Cross-ownership guard: when both sides declare an owner, they must match.
     */
    public boolean compatibleWithSurface(ExpectedRoadSurface expected) {
        if (expected == null) {
            return true;
        }
        String surfaceOwner = expected.roadId() != null ? expected.roadId() : "";
        if (!targetSurfaceOwnerId.isBlank()
                && !surfaceOwner.isBlank()
                && !targetSurfaceOwnerId.equals(surfaceOwner)) {
            return false;
        }
        return true;
    }

    public static String normalize(String blockId) {
        String id = blockId.trim().toLowerCase(java.util.Locale.ROOT);
        int bracket = id.indexOf('[');
        return bracket >= 0 ? id.substring(0, bracket) : id;
    }
}
