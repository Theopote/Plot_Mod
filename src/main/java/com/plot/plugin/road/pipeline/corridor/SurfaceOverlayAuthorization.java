package com.plot.plugin.road.pipeline.corridor;

import com.plot.plugin.road.solid.RoadSolidLayer;
import net.minecraft.util.math.BlockPos;

import java.util.Objects;

/**
 * 设计阶段授权的结构铺装覆盖：合法标线/轨枕/护栏可替换指定世界格的结构面期望。
 * <p>
 * 必须来自设施规划落地，不得由最终获胜方块反向补造。
 */
public record SurfaceOverlayAuthorization(
        BlockPos position,
        RoadSolidLayer overlayLayer,
        String materialId,
        String ownerId) {

    public SurfaceOverlayAuthorization {
        Objects.requireNonNull(position, "position");
        Objects.requireNonNull(overlayLayer, "overlayLayer");
        Objects.requireNonNull(materialId, "materialId");
        ownerId = ownerId != null ? ownerId : "";
        if (materialId.isBlank()) {
            throw new IllegalArgumentException("materialId blank");
        }
        position = position.toImmutable();
    }

    public boolean matchesMaterial(String actualMaterialId) {
        if (actualMaterialId == null || actualMaterialId.isBlank()) {
            return false;
        }
        return normalize(materialId).equals(normalize(actualMaterialId));
    }

    public static String normalize(String blockId) {
        String id = blockId.trim().toLowerCase(java.util.Locale.ROOT);
        int bracket = id.indexOf('[');
        return bracket >= 0 ? id.substring(0, bracket) : id;
    }
}
