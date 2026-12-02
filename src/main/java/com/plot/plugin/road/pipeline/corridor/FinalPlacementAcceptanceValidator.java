package com.plot.plugin.road.pipeline.corridor;

import com.plot.core.command.BlockRecord;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.List;

/**
 * 全网合并后的终态汇总：对照设计期望路面更新严重计数，并汇总已由专项校验写入的隧道指标。
 * <p>
 * 隧道洞腔/衬砌/灯具规则以 {@link TunnelFinalVoxelValidator} 为准，本类不得再实现简化版覆盖。
 * 期望作废只由设计裁决路径执行（接缝修整、合并净空胜出等），不得依实际方块反向 scrub。
 */
public final class FinalPlacementAcceptanceValidator {
    private FinalPlacementAcceptanceValidator() {
    }

    public record Report(
            int missingRoadSurfaceCount,
            int wrongElevationCount,
            int wrongMaterialOrLayerCount,
            int unclearedTunnelCavityCount,
            int missingTunnelLiningCount,
            int floatingTunnelLightCount) {
        public static final Report CLEAN = new Report(0, 0, 0, 0, 0, 0);

        /**
         * 建造门禁：路面严重项 + 洞腔/衬砌。
         * 悬空灯具仅观感告警，不阻断落地（见 {@link #floatingTunnelLightCount()}）。
         */
        public boolean hasBlockingIssues() {
            return missingRoadSurfaceCount > 0
                || wrongElevationCount > 0
                || wrongMaterialOrLayerCount > 0
                || unclearedTunnelCavityCount > 0
                || missingTunnelLiningCount > 0;
        }

        public boolean hasFloatingLightAdvisory() {
            return floatingTunnelLightCount > 0;
        }

        /** 错高程 + 错图层/错材质合计（兼容旧诊断口径）。 */
        public int wrongElevationOrMaterialCount() {
            return wrongElevationCount + wrongMaterialOrLayerCount;
        }

        /** 建造门禁用的路面严重项合计（缺铺 + 错高程 + 错图层/错材质）。 */
        public int blockingSurfaceDefectCount() {
            return missingRoadSurfaceCount + wrongElevationOrMaterialCount();
        }
    }

    public static Report validate(RoadGenerationResult aggregate) {
        return validate(aggregate, FinalPlacementIndex.build(aggregate));
    }

    public static Report validate(RoadGenerationResult aggregate, FinalPlacementIndex index) {
        if (aggregate == null) {
            return Report.CLEAN;
        }
        FinalPlacementIndex safeIndex = index != null ? index : FinalPlacementIndex.build(aggregate);
        int missingSurface = 0;
        int wrongElevation = 0;
        int wrongMaterialOrLayer = 0;
        for (ExpectedRoadSurface expected : aggregate.expectedRoadSurfaces.values()) {
            if (expected == null || !expected.isStructuralSurface() || expected.layer() == RoadSolidLayer.MEDIAN
                    || expected.position() == null) {
                continue;
            }
            BlockPos pos = expected.position();
            BlockRecord actual = aggregate.placementRecords.get(pos);
            if (actual == null || "minecraft:air".equals(actual.newBlockId)) {
                if (hasStructuralSurfaceElsewhereInColumn(aggregate, safeIndex, pos)) {
                    wrongElevation++;
                } else {
                    missingSurface++;
                }
                continue;
            }
            RoadSolidLayer layer = aggregate.placementLayers.get(pos);
            // FVA02: overlay must be design-authorized at this BlockPos (not a global material guess).
            if (isAuthorizedSurfaceOverlay(aggregate, pos, layer, expected.layer(), actual.newBlockId)) {
                continue;
            }
            if (layer != expected.layer()) {
                // 车行道不得 silently 顶替人行道/路肩；其它结构层也必须对上设计层。
                wrongMaterialOrLayer++;
                continue;
            }
            if (expected.materialId() != null
                    && !expected.materialId().equals(actual.newBlockId)) {
                wrongMaterialOrLayer++;
            }
        }
        // 隧道计数只读专项校验已写入的聚合字段，不在此重算。
        return new Report(
            missingSurface,
            wrongElevation,
            wrongMaterialOrLayer,
            Math.max(0, aggregate.unclearedTunnelCavityCount),
            Math.max(0, aggregate.missingTunnelLiningCount),
            Math.max(0, aggregate.floatingTunnelLightCount));
    }

    /**
     * 仅覆盖路面终态计数；隧道指标保持 {@link TunnelFinalVoxelValidator} 已写入的值。
     * 不 scrub 设计期望——授权作废由接缝/合并路径完成。
     */
    public static Report applyToAggregate(RoadGenerationResult aggregate) {
        return applyToAggregate(aggregate, FinalPlacementIndex.build(aggregate));
    }

    public static Report applyToAggregate(RoadGenerationResult aggregate, FinalPlacementIndex index) {
        if (aggregate == null) {
            return Report.CLEAN;
        }
        FinalPlacementIndex safeIndex = index != null ? index : FinalPlacementIndex.build(aggregate);
        Report report = validate(aggregate, safeIndex);
        // 兼容门禁字段：合计路面严重项；分类以 Report 为准。
        aggregate.missingRoadSurfaceCount = report.blockingSurfaceDefectCount();
        auditBridgeSupport(aggregate, safeIndex);
        auditMedian(aggregate, safeIndex);
        return report;
    }

    private static void auditMedian(RoadGenerationResult result, FinalPlacementIndex index) {
        result.finalMedianMismatchCount = 0;
        result.unsupportedFinalMedianColumnCount = 0;
        result.finalMedianClearanceConflictCount = 0;
        for (var median : result.expectedRoadSurfaces.values()) {
            if (median.layer() != RoadSolidLayer.MEDIAN) {
                continue;
            }
            var pos = median.position();
            var actual = index.placements().recordAt(pos);
            if (actual == null || result.placementLayers.get(pos) != RoadSolidLayer.MEDIAN
                    || !median.materialId().equals(actual.newBlockId)) {
                result.finalMedianMismatchCount++;
            }
            var belowDesign = result.expectedRoadSurfaces.get(pos.down());
            if (belowDesign == null || belowDesign.layer() != RoadSolidLayer.MEDIAN
                    || !belowDesign.roadId().equals(median.roadId())) {
                var base = index.placements().recordAt(pos.down());
                var layer = result.placementLayers.get(pos.down());
                boolean pavement = layer == RoadSolidLayer.ROAD || layer == RoadSolidLayer.MARKING;
                if (base == null || !pavement || RoadPavementSupportMaterials.isNonLoadBearingId(base.newBlockId)) {
                    result.unsupportedFinalMedianColumnCount++;
                }
            }
        }
        for (var entry : result.placementLayers.entrySet()) {
            if (entry.getValue() != RoadSolidLayer.MEDIAN) {
                continue;
            }
            var pos = entry.getKey();
            var expected = result.expectedRoadSurfaces.get(pos);
            if (expected == null || expected.layer() != RoadSolidLayer.MEDIAN) {
                result.finalMedianMismatchCount++;
                continue;
            }
            var column = new ColumnKey(pos.getX(), pos.getZ());
            if (result.expectedTunnelCavity.contains(pos)
                    || index.expectedSurfacesInColumn(column).stream().anyMatch(surface ->
                        !surface.roadId().equals(expected.roadId()) && surface.position().getY() < pos.getY()
                        && result.openRoadClearanceTops.getOrDefault(surface.position(), Integer.MIN_VALUE) >= pos.getY())) {
                result.finalMedianClearanceConflictCount++;
            }
        }
    }

    private static void auditBridgeSupport(RoadGenerationResult result, FinalPlacementIndex index) {
        result.missingFinalBridgeSupportCount = 0;
        result.lowClearanceBridgeSupportExemptionCount = 0;
        result.finalBridgeSupportConflictCount = 0;
        for (var deck : result.expectedBridgeDeckSurfaces) {
            var surface = deck.position();
            if (!deck.equals(result.expectedRoadSurfaces.get(surface))) {
                continue;
            }
            var bearing = surface.down();
            var record = index.placements().recordAt(bearing);
            var purpose = result.placementClearancePurposes.get(bearing);
            var lower = bearing.down();
            var lowerDesign = result.expectedRoadSurfaces.get(lower);
            boolean lowerHeadroom = lowerDesign != null && !lowerDesign.roadId().equals(deck.roadId())
                && result.openRoadClearanceTops.getOrDefault(lower, lower.getY()) >= bearing.getY();
            boolean supported = record != null && RoadPavementSupportMaterials.isGeneratedStructuralSupport(
                result.placementLayers.get(bearing), record.newBlockId);
            var lowerRecord = lowerHeadroom ? index.placements().recordAt(lower) : null;
            var lowerLayer = result.placementLayers.get(lower);
            boolean validLowerPavement = lowerRecord != null && lowerDesign.layer() != RoadSolidLayer.MEDIAN
                && !RoadPavementSupportMaterials.isNonLoadBearingId(lowerRecord.newBlockId)
                && (lowerLayer == lowerDesign.layer() && lowerDesign.materialId().equals(lowerRecord.newBlockId)
                    || isAuthorizedSurfaceOverlay(result, lower, lowerLayer, lowerDesign.layer(), lowerRecord.newBlockId));
            if (validLowerPavement
                    && record != null && RoadPavementSupportMaterials.isAirId(record.newBlockId)
                    && (purpose == ClearancePurpose.ROAD_HEADROOM || purpose == ClearancePurpose.GRADE_SEPARATION)) {
                // One voxel between two designed pavements is reserved for the lower road.
                result.lowClearanceBridgeSupportExemptionCount++;
            } else if (lowerHeadroom || purpose == ClearancePurpose.GRADE_SEPARATION) {
                result.finalBridgeSupportConflictCount++;
            } else if (!supported) {
                result.missingFinalBridgeSupportCount++;
            }
        }
    }

    /**
     * 与 {@link Report#hasBlockingIssues()} 同口径：路面严重项 + 隧道洞腔/衬砌。
     * 悬空灯具不进建造门禁。
     */
    public static boolean hasBlockingIssues(RoadGenerationResult aggregate) {
        if (aggregate == null) {
            return false;
        }
        return aggregate.missingRoadSurfaceCount > 0
            || aggregate.unclearedTunnelCavityCount > 0
            || aggregate.missingTunnelLiningCount > 0;
    }

    private static boolean hasStructuralSurfaceElsewhereInColumn(
            RoadGenerationResult aggregate,
            FinalPlacementIndex index,
            BlockPos expected) {
        if (aggregate == null || expected == null) {
            return false;
        }
        ColumnKey column = new ColumnKey(expected.getX(), expected.getZ());
        if (index != null && index.placements() != null) {
            for (BlockPos pos : index.placements().positionsInColumn(column.worldX(), column.worldZ())) {
                if (pos == null || pos.getY() == expected.getY()) {
                    continue;
                }
                if (!isStructuralLayer(aggregate.placementLayers.get(pos))) {
                    continue;
                }
                BlockRecord record = index.placements().recordAt(pos);
                if (record != null && !"minecraft:air".equals(record.newBlockId)) {
                    return true;
                }
            }
            return false;
        }
        if (aggregate.placementLayers == null) {
            return false;
        }
        for (var entry : aggregate.placementLayers.entrySet()) {
            BlockPos pos = entry.getKey();
            if (pos == null
                    || pos.getX() != expected.getX()
                    || pos.getZ() != expected.getZ()
                    || pos.getY() == expected.getY()) {
                continue;
            }
            if (!isStructuralLayer(entry.getValue())) {
                continue;
            }
            BlockRecord record = aggregate.placementRecords.get(pos);
            if (record != null && !"minecraft:air".equals(record.newBlockId)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isStructuralLayer(RoadSolidLayer layer) {
        return layer == RoadSolidLayer.ROAD
            || layer == RoadSolidLayer.SIDEWALK
            || layer == RoadSolidLayer.SHOULDER
            || layer == RoadSolidLayer.BIKE_LANE
            || layer == RoadSolidLayer.MEDIAN
            || layer == RoadSolidLayer.BRIDGE;
    }

    /** 诊断：前几个路面缺陷样本（日志用）。 */
    public static List<String> sampleSurfaceDefects(RoadGenerationResult aggregate, int limit) {
        List<String> samples = new ArrayList<>();
        if (aggregate == null || limit <= 0) {
            return samples;
        }
        FinalPlacementIndex index = FinalPlacementIndex.build(aggregate);
        for (ExpectedRoadSurface expected : aggregate.expectedRoadSurfaces.values()) {
            if (samples.size() >= limit) {
                break;
            }
            if (expected == null || !expected.isStructuralSurface() || expected.position() == null) {
                continue;
            }
            BlockPos pos = expected.position();
            BlockRecord actual = aggregate.placementRecords.get(pos);
            if (actual == null || "minecraft:air".equals(actual.newBlockId)) {
                String kind = hasStructuralSurfaceElsewhereInColumn(aggregate, index, pos)
                    ? "wrongY"
                    : "missing";
                samples.add(kind + "@" + pos.getX() + "," + pos.getY() + "," + pos.getZ()
                    + " expect=" + expected.layer());
                continue;
            }
            RoadSolidLayer layer = aggregate.placementLayers.get(pos);
            if (isAuthorizedSurfaceOverlay(aggregate, pos, layer, expected.layer(), actual.newBlockId)) {
                continue;
            }
            if (layer != expected.layer()) {
                samples.add("layer@" + pos.getX() + "," + pos.getY() + "," + pos.getZ()
                    + " expect=" + expected.layer() + " actual=" + layer);
            } else if (expected.materialId() != null
                    && !expected.materialId().equals(actual.newBlockId)) {
                samples.add("material@" + pos.getX() + "," + pos.getY() + "," + pos.getZ()
                    + " expect=" + expected.materialId() + " actual=" + actual.newBlockId);
            }
        }
        return samples;
    }

    /**
     * 标线/轨枕/护栏覆盖是否合法：必须存在该世界格的设计覆盖授权，且图层/材质一致。
     * 铁轨不得占据结构铺装期望位。不使用方块名白名单猜测用户材质。
     */
    public static boolean isAuthorizedSurfaceOverlay(
            RoadGenerationResult aggregate,
            BlockPos pos,
            RoadSolidLayer actualLayer,
            RoadSolidLayer expectedLayer,
            String actualMaterialId) {
        if (actualLayer == null || expectedLayer == null) {
            return false;
        }
        if (actualMaterialId != null
                && com.plot.plugin.road.pipeline.marking.RoadRailShapeResolver.isRailBlockId(
                    SurfaceOverlayAuthorization.normalize(actualMaterialId))) {
            return false;
        }
        if (!isOverlayLayerCompatible(actualLayer, expectedLayer)) {
            return false;
        }
        if (aggregate == null || pos == null) {
            return false;
        }
        SurfaceOverlayAuthorization auth = aggregate.surfaceOverlayAuthorizationAt(pos);
        if (auth == null) {
            return false;
        }
        if (auth.overlayLayer() != actualLayer) {
            return false;
        }
        if (!auth.matchesMaterial(actualMaterialId)) {
            return false;
        }
        ExpectedRoadSurface expected = aggregate.expectedRoadSurfaces.get(pos);
        if (expected == null) {
            expected = aggregate.expectedRoadSurfaces.get(pos.toImmutable());
        }
        // compatibleWithSurface already allows carriageway host drift after merge first-claim.
        return auth.compatibleWithSurface(expected);
    }

    static boolean isOverlayLayerCompatible(RoadSolidLayer actualLayer, RoadSolidLayer expectedLayer) {
        if (actualLayer == RoadSolidLayer.MARKING) {
            return expectedLayer == RoadSolidLayer.ROAD
                || expectedLayer == RoadSolidLayer.SIDEWALK
                || expectedLayer == RoadSolidLayer.SHOULDER
                || expectedLayer == RoadSolidLayer.BIKE_LANE
                || expectedLayer == RoadSolidLayer.MEDIAN
                || expectedLayer == RoadSolidLayer.BRIDGE;
        }
        if (actualLayer == RoadSolidLayer.GUARDRAIL) {
            return expectedLayer == RoadSolidLayer.SIDEWALK
                || expectedLayer == RoadSolidLayer.SHOULDER
                || expectedLayer == RoadSolidLayer.BIKE_LANE
                || expectedLayer == RoadSolidLayer.MEDIAN;
        }
        return false;
    }
}
