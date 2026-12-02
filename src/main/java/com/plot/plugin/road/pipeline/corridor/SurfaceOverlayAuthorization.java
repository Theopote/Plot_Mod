package com.plot.plugin.road.pipeline.corridor;

import com.plot.plugin.road.solid.RoadSolidLayer;
import net.minecraft.util.math.BlockPos;

import java.util.Objects;
import java.util.Set;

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
        String targetSurfaceOwnerId,
        Set<String> permittedSurfaceOwners) {

    public SurfaceOverlayAuthorization(BlockPos position, RoadSolidLayer overlayLayer, String materialId,
            String ownerId, RoadSolidLayer expectedSurfaceLayer, String targetSurfaceOwnerId) {
        this(position, overlayLayer, materialId, ownerId, expectedSurfaceLayer, targetSurfaceOwnerId,
            Set.of(ownerId != null ? ownerId : ""));
    }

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
        permittedSurfaceOwners = Set.copyOf(permittedSurfaceOwners);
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
     * Cross-ownership guard: surface owner must remain inside the design-time permit set.
     * Junction markings may target one approach edge while merge first-claim keeps another
     * participant; {@link #permittedSurfaceOwners} is the authoritative multi-edge allow-list.
     * <p>
     * Single-owner credentials keep an exact host-layer bind. Multi-edge junction permits may
     * retarget across overlay-compatible hosts after merge first-claim (ROAD/SHOULDER/SIDEWALK…).
     */
    public boolean compatibleWithSurface(ExpectedRoadSurface expected) {
        if (expected == null || expectedSurfaceLayer == null
                || !compatibleExpectedSurfaceLayer(expected.layer())) {
            return false;
        }
        String surfaceOwner = expected.roadId() != null ? expected.roadId() : "";
        // Junction-designed markings are footprint-scoped; first-claim surface owner may drift.
        if (ownerId.startsWith("junction:")) {
            return true;
        }
        if (!permittedSurfaceOwners.isEmpty()) {
            return permittedSurfaceOwners.contains(surfaceOwner);
        }
        return targetSurfaceOwnerId.equals(surfaceOwner);
    }

    /**
     * Retarget layer/owner to the winning expected surface when that owner is still permitted
     * and the host layer remains compatible with this credential.
     */
    public SurfaceOverlayAuthorization retargetedTo(ExpectedRoadSurface expected) {
        if (expected == null) {
            return this;
        }
        if (!compatibleExpectedSurfaceLayer(expected.layer())) {
            return null;
        }
        String surfaceOwner = expected.roadId() != null ? expected.roadId() : "";
        boolean ownerAllowed = !permittedSurfaceOwners.isEmpty()
            ? permittedSurfaceOwners.contains(surfaceOwner)
            : targetSurfaceOwnerId.equals(surfaceOwner);
        // Junction footprint credentials may meet a first-claim owner outside the original
        // participant snapshot (aggregate carrier / remapped edge); keep material bind.
        if (!ownerAllowed && ownerId.startsWith("junction:") && compatibleExpectedSurfaceLayer(expected.layer())) {
            java.util.LinkedHashSet<String> widened = new java.util.LinkedHashSet<>(permittedSurfaceOwners);
            widened.add(surfaceOwner);
            return new SurfaceOverlayAuthorization(
                position,
                overlayLayer,
                materialId,
                ownerId,
                expected.layer(),
                surfaceOwner,
                widened);
        }
        if (!ownerAllowed) {
            return null;
        }
        if (expectedSurfaceLayer == expected.layer() && targetSurfaceOwnerId.equals(surfaceOwner)) {
            return this;
        }
        return new SurfaceOverlayAuthorization(
            position,
            overlayLayer,
            materialId,
            ownerId,
            expected.layer(),
            surfaceOwner,
            permittedSurfaceOwners);
    }

    private boolean compatibleExpectedSurfaceLayer(RoadSolidLayer actualExpectedLayer) {
        if (expectedSurfaceLayer == actualExpectedLayer) {
            return true;
        }
        // Exact bind for single-road credentials (blocks wrong-host landing).
        if (permittedSurfaceOwners.size() <= 1) {
            return false;
        }
        return FinalPlacementAcceptanceValidator.isOverlayLayerCompatible(overlayLayer, expectedSurfaceLayer)
            && FinalPlacementAcceptanceValidator.isOverlayLayerCompatible(overlayLayer, actualExpectedLayer);
    }

    public static String normalize(String blockId) {
        String id = blockId.trim().toLowerCase(java.util.Locale.ROOT);
        int bracket = id.indexOf('[');
        return bracket >= 0 ? id.substring(0, bracket) : id;
    }
}
