package com.plot.plugin.road.pipeline.corridor;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.RoadConstructionType;
import com.plot.plugin.road.RoadDimensionUtils;
import com.plot.plugin.road.geometry.RoadCorridorWidth;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.pipeline.construction.RoadEarthworkPolicy;
import com.plot.plugin.road.pipeline.RoadEdgeBuildMetrics;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidMaterialPriority;
import com.plot.plugin.road.solid.RoadSolidModel;
import com.plot.core.terrain.TerrainSampler;

import java.util.HashSet;
import java.util.Set;

/**
 * 从 {@link RoadCorridorPlan} 写入路面、边坡与路基填方体素。
 */
public final class RoadCorridorSolidEmitter {
    private RoadCorridorSolidEmitter() {
    }

    public static void emit(
            RoadSolidModel solids,
            RoadCorridorPlan plan,
            TerrainSampler terrain,
            RoadCorridorPlanBuilder.PlanHost host,
            RoadEdgeBuildMetrics metrics,
            String defaultFillMaterialId) {
        emit(solids, plan, terrain, host, metrics, defaultFillMaterialId, GradeSeparationBuildContext.NONE);
    }

    public static void emit(
            RoadSolidModel solids,
            RoadCorridorPlan plan,
            TerrainSampler terrain,
            RoadCorridorPlanBuilder.PlanHost host,
            RoadEdgeBuildMetrics metrics,
            String defaultFillMaterialId,
            GradeSeparationBuildContext gradeSeparation) {
        if (solids == null || plan == null || terrain == null) {
            return;
        }
        if (gradeSeparation == null) {
            gradeSeparation = GradeSeparationBuildContext.NONE;
        }
        String fillMaterial = defaultFillMaterialId != null && !defaultFillMaterialId.isBlank()
            ? defaultFillMaterialId
            : host.resolveBlockId(host.config().getFillSlopeMaterial());

        Set<ColumnKey> columns = new HashSet<>();
        for (var entry : plan.surfaceMask().entries()) {
            columns.add(entry.getKey());
        }
        for (var entry : plan.slopeEntries()) {
            columns.add(entry.getKey());
        }

        int bridgeThreshold = host.bridgeThreshold();
        PortalTransitionGuard portalGuard = PortalTransitionGuard.from(plan);
        TunnelMountainProtection mountainProtection = plan.mountainProtection() != null
            ? plan.mountainProtection()
            : TunnelMountainProtection.from(plan);
        // Prefer local clearance envelopes; fall back to host config only when tags are absent.
        int roadHalfWidth = localPortalSearchHalfWidth(plan, host);
        for (ColumnKey key : columns) {
            emitColumn(
                solids,
                plan,
                terrain,
                key,
                fillMaterial,
                bridgeThreshold,
                metrics,
                portalGuard,
                mountainProtection,
                roadHalfWidth,
                host,
                gradeSeparation);
        }
    }

    private static void emitColumn(
            RoadSolidModel solids,
            RoadCorridorPlan plan,
            TerrainSampler terrain,
            ColumnKey key,
            String defaultFillMaterialId,
            int bridgeThreshold,
            RoadEdgeBuildMetrics metrics,
            PortalTransitionGuard portalGuard,
            TunnelMountainProtection mountainProtection,
            int roadHalfWidth,
            RoadCorridorPlanBuilder.PlanHost host,
            GradeSeparationBuildContext gradeSeparation) {
        if (!terrain.isChunkLoaded(key.worldX(), key.worldZ())) {
            return;
        }
        SurfaceCell surface = plan.surfaceMask().get(key);
        SlopeColumnCell slope = plan.slopeCell(key);
        ClearanceCell clearance = plan.clearanceCell(key);
        Vec2d planPoint = surface != null
            ? surface.planPoint()
            : slope != null ? slope.planPoint() : new Vec2d(key.worldX(), key.worldZ());
        int groundY = terrain.sampleSurfaceY(planPoint);
        Integer surfaceY = surface != null ? surface.surfaceY() : null;
        RoadConstructionType constructionType = clearance != null ? clearance.constructionType() : null;
        boolean bridgeClearance = clearance != null && clearance.mode() == RoadCorridorConstructionMode.BRIDGE;
        if (plan.isSlopeColumnIncomplete(key)) {
            if (surface != null) {
                solids.add(planPoint, surface.surfaceY(), surface.layer(), surface.materialId());
            }
            return;
        }

        // 立交上跨边：禁止开敞填方边坡/路基堆土（会掉进下层净空或成悬浮土堤）
        boolean elevatedEdge = gradeSeparation != null && gradeSeparation.elevatedApproachAt(planPoint);
        var waterSurface = terrain.findExposedWaterSurface(planPoint);
        boolean waterBlocksSlopeFill = RoadEarthworkPolicy.suppressFillOverWater(
            true, plan.allowsSlopeWaterFill(key), waterSurface);
        boolean waterBlocksRoadbedFill = RoadEarthworkPolicy.suppressFillOverWater(
            true, plan.allowsRoadbedWaterFill(key), waterSurface);
        boolean allowOpenFillBase = !elevatedEdge
            && !bridgeClearance
            && (constructionType == null
                || RoadEarthworkPolicy.of(constructionType).allowsOpenSubgradeFill());
        if (allowOpenFillBase && !waterBlocksSlopeFill && slope != null && slope.hasFill()) {
            int fillTop = surfaceY != null
                ? Math.min(slope.fillSurfaceY(), surfaceY - 1)
                : slope.fillSurfaceY();
            fillTop = portalGuard.capSlopeSurfaceY(planPoint, fillTop, host, roadHalfWidth);
            if (shouldFillSubgrade(constructionType, fillTop, groundY, bridgeThreshold)) {
                String fillId = slope.fillMaterialId() != null ? slope.fillMaterialId() : defaultFillMaterialId;
                for (int y = groundY + 1; y <= fillTop; y++) {
                    if (gradeSeparation != null && gradeSeparation.protects(planPoint, y)) {
                        continue;
                    }
                    solids.add(planPoint, y, RoadSolidLayer.SUBGRADE, fillId);
                    if (metrics != null) {
                        metrics.fillVolume++;
                    }
                }
            }
        } else if (allowOpenFillBase && !waterBlocksRoadbedFill && surfaceY != null
                && groundY < surfaceY - 1
                && shouldFillSubgrade(constructionType, surfaceY, groundY, bridgeThreshold)) {
            for (int y = groundY + 1; y < surfaceY; y++) {
                if (gradeSeparation != null && gradeSeparation.protects(planPoint, y)) {
                    continue;
                }
                solids.add(planPoint, y, RoadSolidLayer.SUBGRADE, defaultFillMaterialId);
                if (metrics != null) {
                    metrics.fillVolume++;
                }
            }
        }

        // 隧道族净空柱、洞顶保护包络、深覆土柱禁止开放切方（洞穴/峡谷误判 CUT 时也不削山）
        boolean tunnelFamilyColumn = constructionType != null
            && (constructionType.isTunnelFamily() || constructionType.isRockShelter());
        boolean mountainProtected = mountainProtection != null && mountainProtection.protects(key);
        // 仅填方边坡时 cutSurfaceY 为 null，不可拆箱
        int designY = resolveDesignY(surfaceY, slope, groundY);
        boolean localDaylightCut = plan.allowsLocalDaylightCut(key);
        boolean deepCoverColumn = !localDaylightCut
            && RoadEarthworkPolicy.suppressOpenDaylightBatter(
                constructionType,
                false,
                groundY - designY,
                host.tunnelStyle(),
                host.tunnelThreshold());
        // SlopeEnvelopeClearancePass 已为切坡列建清障时，挖方量只在 ClearancePass 计一次。
        boolean cutCountedInClearance = clearance != null
            && clearance.mode() == RoadCorridorConstructionMode.OPEN
            && slope != null
            && slope.hasCut();
        if (slope != null && slope.hasCut() && groundY > slope.cutSurfaceY()
                && !tunnelFamilyColumn
                && !mountainProtected
                && !deepCoverColumn
                && (constructionType == null
                    || RoadEarthworkPolicy.allowsCorridorBatter(constructionType))) {
            int cutTopY = portalGuard.capCutTopY(planPoint, groundY, host, roadHalfWidth);
            int cutFaceY = portalGuard.capSlopeSurfaceY(planPoint, slope.cutSurfaceY(), host, roadHalfWidth);
            if (cutFaceY >= cutTopY) {
                cutFaceY = cutTopY - 1;
            }
            boolean retainingTip = slope.needsRetainingFinish();
            for (int y = cutFaceY + 1; y <= cutTopY; y++) {
                if (gradeSeparation != null && gradeSeparation.protectsClearance(planPoint, y)) {
                    continue;
                }
                // 挡墙将占据 faceY..groundY-1；同柱清障 AIR 不得抢占。
                if (retainingTip && y >= cutFaceY && y < groundY) {
                    continue;
                }
                solids.add(
                    planPoint,
                    y,
                    RoadSolidLayer.TUNNEL,
                    "minecraft:air",
                    RoadSolidMaterialPriority.AIR,
                    ClearancePurpose.SLOPE_EXCAVATION);
                if (metrics != null && !cutCountedInClearance) {
                    metrics.cutVolume++;
                }
            }
            // 开敞立交上跨边：只允许净空空气，禁止切坡面泥土贴在桥底板边缘
            if (!elevatedEdge
                    && (surface == null || cutFaceY < surface.surfaceY())
                    && cutFaceY < cutTopY) {
                String batterId = slope.cutMaterialId() != null && !slope.cutMaterialId().isBlank()
                    ? slope.cutMaterialId()
                    : defaultFillMaterialId;
                if (batterId != null && !batterId.isBlank()) {
                    solids.add(planPoint, cutFaceY, RoadSolidLayer.SUBGRADE, batterId);
                }
            }
        }

        if (!elevatedEdge && slope != null && slope.needsRetainingFinish() && !waterBlocksSlopeFill) {
            emitRetainingFinish(
                solids, slope, planPoint, groundY, surfaceY, defaultFillMaterialId, gradeSeparation);
        }

        // Longitudinal 1-block step: clad the exposed riser under the upper pavement with
        // subgrade — do not excavate it (would float the higher road).
        // Reuse allowOpenFillBase so bridge/tunnel interiors never get valley fill.
        if (surface != null && surfaceY != null && allowOpenFillBase) {
            cladLongitudinalStepRiser(
                solids, plan, key, planPoint, surfaceY, defaultFillMaterialId, gradeSeparation);
        }

        if (surface != null) {
            solids.add(planPoint, surface.surfaceY(), surface.layer(), surface.materialId());
        }
    }

    /**
     * When a neighboring ROAD column sits exactly one block lower, the natural dirt face
     * at {@code surfaceY - 1} on this (upper) column is a structural riser — cover it.
     */
    private static void cladLongitudinalStepRiser(
            RoadSolidModel solids,
            RoadCorridorPlan plan,
            ColumnKey key,
            Vec2d planPoint,
            int surfaceY,
            String fillMaterialId,
            GradeSeparationBuildContext gradeSeparation) {
        if (fillMaterialId == null || fillMaterialId.isBlank()) {
            return;
        }
        int riserY = surfaceY - 1;
        boolean hasLowerNeighbor = false;
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] dir : dirs) {
            SurfaceCell neighbor = plan.surfaceMask().get(
                new ColumnKey(key.worldX() + dir[0], key.worldZ() + dir[1]));
            if (neighbor != null && neighbor.surfaceY() == riserY) {
                hasLowerNeighbor = true;
                break;
            }
        }
        if (!hasLowerNeighbor) {
            return;
        }
        if (gradeSeparation != null && gradeSeparation.protects(planPoint, riserY)) {
            return;
        }
        solids.add(planPoint, riserY, RoadSolidLayer.SUBGRADE, fillMaterialId);
    }

    /**
     * 宽度上限截断收尾：在最外坡柱用竖向支撑接到自然地面，避免悬空半坡。
     * 路口圆角边坡与走廊共用，避免截断后半坡悬空。
     */
    public static void emitRetainingFinish(
            RoadSolidModel solids,
            SlopeColumnCell slope,
            Vec2d planPoint,
            int groundY,
            String defaultFillMaterialId,
            GradeSeparationBuildContext gradeSeparation) {
        emitRetainingFinish(
            solids, slope, planPoint, groundY, null, defaultFillMaterialId, gradeSeparation);
    }

    public static void emitRetainingFinish(
            RoadSolidModel solids,
            SlopeColumnCell slope,
            Vec2d planPoint,
            int groundY,
            Integer surfaceY,
            String defaultFillMaterialId,
            GradeSeparationBuildContext gradeSeparation) {
        if (solids == null || slope == null || planPoint == null) {
            return;
        }
        if (slope.hasCut()) {
            // 路面柱（如曲线上与挡墙外缘重合的 SIDEWALK）不得在 surfaceY 及以上落挡墙，
            // 否则高优先级 RETAINING_WALL(7) 会覆盖低优先级 SIDEWALK(2) 或侵入路面净空。
            if (surfaceY != null) {
                return;
            }
            int faceY = slope.cutSurfaceY();
            String material = slope.cutMaterialId() != null && !slope.cutMaterialId().isBlank()
                ? slope.cutMaterialId()
                : defaultFillMaterialId;
            if (material == null || material.isBlank() || groundY <= faceY) {
                return;
            }
            for (int y = faceY; y < groundY; y++) {
                if (gradeSeparation != null && gradeSeparation.protects(planPoint, y)) {
                    continue;
                }
                solids.add(planPoint, y, RoadSolidLayer.RETAINING_WALL, material);
            }
            return;
        }
        if (slope.hasFill()) {
            int faceY = slope.fillSurfaceY();
            int topY = surfaceY != null ? Math.min(faceY, surfaceY - 1) : faceY;
            String material = slope.fillMaterialId() != null && !slope.fillMaterialId().isBlank()
                ? slope.fillMaterialId()
                : defaultFillMaterialId;
            if (material == null || material.isBlank() || topY <= groundY) {
                return;
            }
            for (int y = groundY + 1; y <= topY; y++) {
                if (gradeSeparation != null && gradeSeparation.protects(planPoint, y)) {
                    continue;
                }
                solids.add(planPoint, y, RoadSolidLayer.RETAINING_WALL, material);
            }
        }
    }

    private static boolean shouldFillSubgrade(
            RoadConstructionType constructionType,
            int surfaceY,
            int groundY,
            int bridgeThreshold) {
        if (constructionType != null
                && !RoadEarthworkPolicy.of(constructionType).allowsOpenSubgradeFill()) {
            return false;
        }
        return RoadEarthworkPolicy.allowsOpenFillHeight(surfaceY, groundY, bridgeThreshold);
    }

    /** 覆土判定用的设计标高：路面优先，其次切/填坡面，避免仅填方柱上 cutSurfaceY 空拆箱。 */
    static int resolveDesignY(Integer surfaceY, SlopeColumnCell slope, int groundY) {
        if (surfaceY != null) {
            return surfaceY;
        }
        if (slope != null && slope.hasCut()) {
            return slope.cutSurfaceY();
        }
        if (slope != null && slope.hasFill()) {
            return slope.fillSurfaceY();
        }
        return groundY;
    }

    /**
     * Fallback portal search half-width when portal sites lack envelopes.
     * Per-query locality is handled inside {@link PortalTransitionGuard} via nearest site.
     * Config fallback applies only when no envelope tags exist (legacy / unit fixtures).
     */
    static int localPortalSearchHalfWidth(
            RoadCorridorPlan plan, RoadCorridorPlanBuilder.PlanHost host) {
        int maxHalf = 0;
        if (plan != null) {
            for (var entry : plan.clearanceEntries()) {
                ClearanceCell cell = entry.getValue();
                if (cell == null || cell.envelopeWidthBlocks() == null || cell.envelopeWidthBlocks() <= 0) {
                    continue;
                }
                maxHalf = Math.max(
                    maxHalf,
                    Math.abs(RoadDimensionUtils.maxLateralOffset(cell.envelopeWidthBlocks())));
            }
        }
        if (maxHalf > 0) {
            return maxHalf;
        }
        if (host != null && host.config() != null) {
            int envelope = RoadCorridorWidth.gradingEnvelopeWidthBlocks(
                ResolvedCrossSection.fromConfig(host.config()));
            return Math.max(1, Math.abs(RoadDimensionUtils.maxLateralOffset(envelope)));
        }
        return Math.max(1, RoadCorridorWidth.PORTAL_TRANSITION_CLEAR_BAND_BLOCKS);
    }
}
