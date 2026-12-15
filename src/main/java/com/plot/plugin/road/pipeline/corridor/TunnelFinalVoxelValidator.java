package com.plot.plugin.road.pipeline.corridor;

import com.plot.core.command.BlockRecord;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.road.pipeline.marking.RoadRailShapeResolver;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidMaterialPriority;
import com.plot.plugin.road.tunnel.TunnelLightMountRules;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 隧道最终体素校验：洞腔残留、灯具无衬砌安装面、衬砌缺失等专项指标。
 * 洞腔/衬砌期望来自 {@link RoadGenerationResult#expectedTunnelCavity} /
 * {@link RoadGenerationResult#expectedTunnelLining}，不得用最终 AIR 用途表反推。
 */
public final class TunnelFinalVoxelValidator {
    private TunnelFinalVoxelValidator() {
    }

    public record Report(
            int unclearedTunnelCavityCount,
            int floatingTunnelLightCount,
            /** 严格逐格：期望衬砌位无 STRUCTURAL/ACCENT 实体。 */
            int missingTunnelLiningCount,
            /**
             * 诊断用：期望位缺失但六邻有衬砌（采样偏移）。不得当作设计已满足。
             */
            int missingTunnelLiningToleratedCount) {
        public static final Report ZERO = new Report(0, 0, 0, 0);

        public boolean isClean() {
            return unclearedTunnelCavityCount == 0
                && floatingTunnelLightCount == 0
                && missingTunnelLiningCount == 0;
        }
    }

    public static Report validate(RoadGenerationResult result, TerrainSampler terrain) {
        if (result == null) {
            return Report.ZERO;
        }
        int uncleared = countUnclearedTunnelCavity(result, terrain);
        int floatingLights = countFloatingTunnelLights(result);
        int missingExact = countMissingTunnelLiningExact(result);
        int missingTolerated = countMissingTunnelLiningTolerated(result);
        return new Report(uncleared, floatingLights, missingExact, missingTolerated);
    }

    public static void applyReportToResult(RoadGenerationResult result, Report report) {
        if (result == null || report == null) {
            return;
        }
        result.unclearedTunnelCavityCount = report.unclearedTunnelCavityCount();
        result.floatingTunnelLightCount = report.floatingTunnelLightCount();
        result.missingTunnelLiningCount = report.missingTunnelLiningCount();
    }

    /**
     * 计划为隧道净空，但最终仍非空气，且原始/当前采样仍见实体障碍。
     */
    static int countUnclearedTunnelCavity(RoadGenerationResult result, TerrainSampler terrain) {
        Set<BlockPos> expected = result.expectedTunnelCavity;
        if (expected == null || expected.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (BlockPos pos : expected) {
            if (isUnclearedCavityCell(result, terrain, pos)) {
                count++;
            }
        }
        return count;
    }

    /**
     * 单格洞腔缺陷判定：计数与诊断采样共用，避免口径漂移。
     */
    static boolean isUnclearedCavityCell(
            RoadGenerationResult result,
            TerrainSampler terrain,
            BlockPos pos) {
        if (result == null || pos == null) {
            return false;
        }
        BlockRecord record = result.placementRecords.get(pos);
        if (record != null && "minecraft:air".equals(record.newBlockId)) {
            return false;
        }
        RoadSolidLayer layer = result.placementLayers.get(pos);
        if (layer == RoadSolidLayer.TUNNEL) {
            Integer priority = result.placementMaterialPriorities.get(pos);
            // 合法灯具可占据洞腔格
            if (priority != null && priority >= RoadSolidMaterialPriority.DECORATIVE
                    && record != null
                    && record.newBlockId != null
                    && !"minecraft:air".equals(record.newBlockId)) {
                return false;
            }
        }
        // TFC01: 仅当计划衬砌的归属有权占据该洞腔时，才允许结构衬砌占洞腔（禁止独立隧道顶衬静默占据他路洞腔）。
        if (isLiningSolid(result, pos) && result.canLiningOccupyCavity(pos)) {
            return false;
        }
        // 广场面层 / 路侧设施：必须有设计所有权，不得仅凭图层豁免。
        if (isAuthorizedCavityOccupant(result, pos, record, layer)) {
            return false;
        }
        if (terrain != null
                && terrain.isChunkLoaded(pos.getX(), pos.getZ())
                && isObstruction(terrain, pos.getX(), pos.getY(), pos.getZ())) {
            return true;
        }
        if (record != null
                && record.newBlockId != null
                && !"minecraft:air".equals(record.newBlockId)
                && layer != RoadSolidLayer.TUNNEL) {
            return true;
        }
        if (record != null
                && record.newBlockId != null
                && !"minecraft:air".equals(record.newBlockId)
                && layer == RoadSolidLayer.TUNNEL
                && (result.placementMaterialPriorities.get(pos) == null
                    || result.placementMaterialPriorities.get(pos) < RoadSolidMaterialPriority.DECORATIVE)) {
            // 无地形时：非灯具隧道实体占洞腔（含未授权衬砌侵入）
            return true;
        }
        return false;
    }

    /**
     * TFA05: 设计授权的洞腔占据 — 复用设计材质/层匹配、覆盖授权与承重材料校验，
     * 避免仅凭图层或存在 ExpectedRoadSurface 就放行错材质/未授权方块。
     */
    static boolean isAuthorizedCavityOccupant(
            RoadGenerationResult result,
            BlockPos pos,
            BlockRecord record,
            RoadSolidLayer layer) {
        if (result == null || pos == null
                || record == null || record.newBlockId == null
                || "minecraft:air".equals(record.newBlockId)
                || layer == null) {
            return false;
        }
        ExpectedRoadSurface surface = expectedRoadSurfaceAt(result, pos);
        if (layer == RoadSolidLayer.STREETLIGHT) {
            if (result.streetlightBlocks != null && result.streetlightBlocks.contains(pos)) {
                return true;
            }
            return surface != null && FinalPlacementAcceptanceValidator.isAuthorizedSurfaceOverlay(
                result, pos, layer, surface.layer(), record.newBlockId);
        }
        if (layer == RoadSolidLayer.GUARDRAIL) {
            if (surface == null || !surface.isStructuralSurface()
                    || !result.canSurfaceSupersedeTunnelExpectation(pos, surface.roadId(), true)) {
                return false;
            }
            if (FinalPlacementAcceptanceValidator.isAuthorizedSurfaceOverlay(
                    result, pos, layer, surface.layer(), record.newBlockId)) {
                return true;
            }
            return !RoadPavementSupportMaterials.isNonLoadBearingId(record.newBlockId)
                && !RoadRailShapeResolver.isRailBlockId(record.newBlockId);
        }
        if (layer == RoadSolidLayer.MARKING
                && RoadRailShapeResolver.isRailBlockId(record.newBlockId)) {
            // RFB03: A rail inside a tunnel cavity is authorized ONLY when ALL three hold:
            // 1) It has real railway design authority (authorized junction rail or expectedRailRuns);
            // 2) Directly underneath (pos.down()) is an expected carriageway surface backed by
            //    an actual solid/authorized-overlay bed record;
            // 3) Both the bed and the rail's design source are compatible with this cavity's owners.
            BlockPos bedPos = pos.down();
            ExpectedRoadSurface bed = expectedRoadSurfaceAt(result, bedPos);
            if (bed == null || !bed.isCarriageway()) {
                return false;
            }
            if (!result.canSurfaceSupersedeTunnelExpectation(pos, bed.roadId(), true)) {
                return false;
            }
            BlockRecord bedRecord = result.placementRecords.get(bedPos);
            if (bedRecord == null || "minecraft:air".equals(bedRecord.newBlockId)) {
                return false;
            }
            RoadSolidLayer bedLayer = result.placementLayers.get(bedPos);
            boolean validBedBlock = bed.materialId().equals(bedRecord.newBlockId)
                || FinalPlacementAcceptanceValidator.isAuthorizedSurfaceOverlay(
                    result, bedPos, bedLayer, bed.layer(), bedRecord.newBlockId);
            if (!validBedBlock) {
                return false;
            }
            return hasAuthorizedRailDesignForCavity(result, pos);
        }
        if (layer == RoadSolidLayer.ROAD
                || layer == RoadSolidLayer.SIDEWALK
                || layer == RoadSolidLayer.SHOULDER
                || layer == RoadSolidLayer.BIKE_LANE
                || layer == RoadSolidLayer.MEDIAN
                || layer == RoadSolidLayer.MARKING
                || layer == RoadSolidLayer.BRIDGE) {
            if (surface == null || !result.canSurfaceSupersedeTunnelExpectation(pos, surface.roadId(), true)) {
                return false;
            }
            return matchesAuthorizedSurfaceOrBridge(result, pos, record, layer, surface);
        }
        return false;
    }

    private static boolean matchesAuthorizedSurfaceOrBridge(
            RoadGenerationResult result,
            BlockPos pos,
            BlockRecord record,
            RoadSolidLayer layer,
            ExpectedRoadSurface surface) {
        if (surface == null) {
            return false;
        }
        if (layer == surface.layer() && surface.materialId().equals(record.newBlockId)) {
            return true;
        }
        if (FinalPlacementAcceptanceValidator.isAuthorizedSurfaceOverlay(
                result, pos, layer, surface.layer(), record.newBlockId)) {
            return true;
        }
        return layer == RoadSolidLayer.BRIDGE
            && surface.isStructuralSurface()
            && !RoadPavementSupportMaterials.isNonLoadBearingId(record.newBlockId)
            && !RoadRailShapeResolver.isRailBlockId(record.newBlockId);
    }

    /** 性能基准探针开关（默认关闭，不改变任何授权语义）。 */
    private static volatile boolean railAuthProbeEnabled = false;
    private static long railAuthProbeQueries = 0L;
    private static long railAuthProbeRunEntriesVisited = 0L;

    public static void resetRailAuthProbe(boolean enabled) {
        railAuthProbeQueries = 0L;
        railAuthProbeRunEntriesVisited = 0L;
        railAuthProbeEnabled = enabled;
    }

    public static long railAuthProbeQueries() {
        return railAuthProbeQueries;
    }

    public static long railAuthProbeRunEntriesVisited() {
        return railAuthProbeRunEntriesVisited;
    }

    public static boolean hasAuthorizedRailDesignForCavity(RoadGenerationResult result, BlockPos pos) {
        if (railAuthProbeEnabled) {
            railAuthProbeQueries++;
        }
        if (result == null || pos == null) {
            return false;
        }
        BlockPos key = pos.toImmutable();
        var index = result.railDesignIndex();
        if (index.isEmpty()) {
            return false;
        }
        // PHA01/PHA02: 路口授权铁轨需校验胜出放置记录与参与边归属，禁止过期授权或无参边豁免他路隧道。
        if (index.isValidAuthorizedJunctionRailRecord(result, key)) {
            if (railAuthProbeEnabled) {
                railAuthProbeRunEntriesVisited++;
            }
            java.util.Set<String> participants = index.resolveJunctionRailParticipants(result, key);
            if (result.canSurfaceSupersedeTunnelExpectation(key, "", participants, true)) {
                return true;
            }
        }
        // 精确坐标匹配（dy == 0）：禁止空 ownerId 自动豁免有归属的隧道洞腔。
        var exactEntries = index.exactEntriesAt(key);
        for (int i = 0; i < exactEntries.size(); i++) {
            if (railAuthProbeEnabled) {
                railAuthProbeRunEntriesVisited++;
            }
            var entry = exactEntries.get(i);
            if (result.canSurfaceSupersedeTunnelExpectation(key, entry.edgeId(), true)) {
                return true;
            }
        }
        // Y±1 偏移匹配：必须具备合法道床或共享同层端点依据，且通过隧道洞腔多所有者授权。
        for (int dy = -1; dy <= 1; dy += 2) {
            var shiftedEntries = index.exactEntriesAt(key.getX(), key.getY() + dy, key.getZ());
            for (int i = 0; i < shiftedEntries.size(); i++) {
                if (railAuthProbeEnabled) {
                    railAuthProbeRunEntriesVisited++;
                }
                var entry = shiftedEntries.get(i);
                boolean sharedEndpoint = index.isSharedEndpointJoin(result, entry.pos(), key, entry.runIndex());
                if (index.isClaimedExactByOtherRun(key, entry.runIndex()) && !sharedEndpoint) {
                    continue;
                }
                if (!index.isAuthorizedBedRemap(result, entry.pos(), key, entry.edgeId(), sharedEndpoint, null, null)) {
                    continue;
                }
                if (result.canSurfaceSupersedeTunnelExpectation(key, entry.edgeId(), true)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static ExpectedRoadSurface expectedRoadSurfaceAt(RoadGenerationResult result, BlockPos pos) {
        if (result == null || result.expectedRoadSurfaces == null || pos == null) {
            return null;
        }
        ExpectedRoadSurface surface = result.expectedRoadSurfaces.get(pos);
        return surface != null ? surface : result.expectedRoadSurfaces.get(pos.toImmutable());
    }

    static int countMissingTunnelLiningExact(RoadGenerationResult result) {
        Set<BlockPos> expected = result.expectedTunnelLining;
        if (expected == null || expected.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (BlockPos pos : expected) {
            if (isMissingLiningHole(result, pos)) {
                count++;
            }
        }
        return count;
    }

    /**
     * 期望位缺失、但六邻至少有一格衬砌——仅作采样偏移诊断，不写入验收主指标。
     */
    static int countMissingTunnelLiningTolerated(RoadGenerationResult result) {
        Set<BlockPos> expected = result.expectedTunnelLining;
        if (expected == null || expected.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (BlockPos pos : expected) {
            if (isMissingLiningHole(result, pos) && hasCardinalLining(result, pos)) {
                count++;
            }
        }
        return count;
    }

    /**
     * 仅统计「空洞」：无落点或未授权空气/无设计依据的顶替。
     * <p>
     * FVB03：普通 TUNNEL 图层空气不再自动豁免；非空气顶替必须有明确设计依据。
     */
    /** Package-visible for junction-scoped lining counts (FVB03 shared rule). */
    static boolean isMissingLiningHole(RoadGenerationResult result, BlockPos pos) {
        if (result == null || pos == null) {
            return false;
        }
        if (isLiningSolid(result, pos)) {
            return false;
        }
        if (isAuthorizedLiningAbsence(result, pos)) {
            return false;
        }
        BlockRecord record = result.placementRecords.get(pos);
        return record == null
                || record.newBlockId == null
                || "minecraft:air".equals(record.newBlockId)
                || !hasDesignBasisForLiningSubstitute(result, pos);
    }

    /**
     * TFC01: 仅当洞腔归属有权取代该处全部现存衬砌 owner 时才豁免缺失衬砌；
     * 独立道路 A 的洞腔不得仅因存在 expectedTunnelCavity 就豁免独立隧道 B 的衬砌缺失。
     */
    private static boolean isAuthorizedLiningAbsence(RoadGenerationResult result, BlockPos pos) {
        if (result == null || pos == null) {
            return false;
        }
        if (result.canCavitySupersedeLining(pos)) {
            return true;
        }
        // 同路/同层洞口过渡带：开敞路段的 ROAD_HEADROOM 净空（含路堑放坡/侧墙 ±4 格范围）合法替代同拓扑的洞口衬砌期望。
        if (result.placementClearancePurposes.get(pos) == ClearancePurpose.ROAD_HEADROOM) {
            BlockRecord record = result.placementRecords.get(pos);
            if (record != null && "minecraft:air".equals(record.newBlockId)) {
                for (int dy = 0; dy <= 16; dy++) {
                    for (int dx = -6; dx <= 6; dx++) {
                        for (int dz = -6; dz <= 6; dz++) {
                            ExpectedRoadSurface below = expectedRoadSurfaceAt(result, pos.add(dx, -dy, dz));
                            if (below != null && below.isStructuralSurface()
                                    && result.canSurfaceSupersedeTunnelExpectation(pos, below.roadId(), false)) {
                                return true;
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    /**
     * TFA01/TFA05: design basis for a non-lining block occupying an expected lining cell:
     * 1) Explicitly designed EMBEDDED tunnel light replacing inner-face lining (not arbitrary DECORATIVE).
     * 2) Structural ExpectedRoadSurface matched by design layer/material, authorized overlay, or bridge deck.
     */
    private static boolean hasDesignBasisForLiningSubstitute(RoadGenerationResult result, BlockPos pos) {
        if (result == null || pos == null) {
            return false;
        }
        if (result.embeddedTunnelLightDesigns != null) {
            var design = result.embeddedTunnelLightDesigns.get(pos);
            if (design == null) {
                design = result.embeddedTunnelLightDesigns.get(pos.toImmutable());
            }
            BlockRecord record = result.placementRecords.get(pos);
            if (design != null
                    && isTunnelDecorativeLightPlacement(result, pos)
                    && record != null
                    && design.matchesPlacedMaterial(record.newBlockId)
                    && (design.ownerId().isBlank()
                        || result.canSurfaceSupersedeTunnelExpectation(pos, design.ownerId(), false))) {
                return true;
            }
        }
        ExpectedRoadSurface surface = expectedRoadSurfaceAt(result, pos);
        if (surface != null && surface.isStructuralSurface()
                && result.canSurfaceSupersedeTunnelExpectation(pos, surface.roadId(), false)) {
            BlockRecord record = result.placementRecords.get(pos);
            RoadSolidLayer layer = result.placementLayers.get(pos);
            if (record != null && record.newBlockId != null && layer != null) {
                return matchesAuthorizedSurfaceOrBridge(result, pos, record, layer, surface);
            }
        }
        // 同路/同层桥梁承重底板（位于路面正下方 1 格）合法替代明洞/半隧道托底板（roadY - 1）
        BlockRecord record = result.placementRecords.get(pos);
        RoadSolidLayer layer = result.placementLayers.get(pos);
        if (layer == RoadSolidLayer.BRIDGE
                && record != null && record.newBlockId != null
                && !"minecraft:air".equals(record.newBlockId)
                && !RoadPavementSupportMaterials.isNonLoadBearingId(record.newBlockId)
                && !RoadRailShapeResolver.isRailBlockId(record.newBlockId)) {
            for (int dy = 1; dy <= 2; dy++) {
                BlockPos abovePos = pos.up(dy);
                ExpectedRoadSurface above = expectedRoadSurfaceAt(result, abovePos);
                if (above != null && above.isStructuralSurface()) {
                    java.util.Set<String> participants = (above.roadId() == null || above.roadId().isBlank())
                        ? result.junctionPlazaParticipantEdges.get(abovePos.toImmutable())
                        : null;
                    if (result.canSurfaceSupersedeTunnelExpectation(pos, above.roadId(), participants, false)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isTunnelDecorativeLightPlacement(RoadGenerationResult result, BlockPos pos) {
        if (result.placementLayers.get(pos) != RoadSolidLayer.TUNNEL) {
            return false;
        }
        Integer priority = result.placementMaterialPriorities.get(pos);
        if (priority == null || priority < RoadSolidMaterialPriority.DECORATIVE) {
            return false;
        }
        BlockRecord record = result.placementRecords.get(pos);
        return record != null && record.newBlockId != null && !"minecraft:air".equals(record.newBlockId);
    }

    /**
     * TFA03: post-merge final tunnel light sanitization.
     * After junction clearance, shell updates, and underpass sealing, remove any protruding
     * tunnel light that lost its legal mount, and restore the original structural lining when
     * an embedded tunnel light lost its mount. Valid lights remain untouched.
     */
    public static int sanitizeUnsupportedTunnelLights(RoadGenerationResult result) {
        if (result == null || result.placementRecords.isEmpty()) {
            return 0;
        }
        List<BlockPos> lightPositions = new ArrayList<>();
        for (Map.Entry<BlockPos, BlockRecord> entry : result.placementRecords.entrySet()) {
            BlockPos pos = entry.getKey();
            if (pos != null && isTunnelDecorativeLightPlacement(result, pos)) {
                lightPositions.add(pos.toImmutable());
            }
        }
        int sanitized = 0;
        for (BlockPos pos : lightPositions) {
            BlockRecord record = result.placementRecords.get(pos);
            if (record == null || record.newBlockId == null || "minecraft:air".equals(record.newBlockId)) {
                continue;
            }
            if (hasValidLightMount(result, pos, record.newBlockId)) {
                continue;
            }
            var design = result.embeddedTunnelLightDesigns != null
                ? result.embeddedTunnelLightDesigns.remove(pos)
                : null;
            boolean legallyOpenedCavity = result.expectedTunnelCavity != null
                && result.expectedTunnelCavity.contains(pos);
            if (design != null
                    && !legallyOpenedCavity
                    && result.expectedTunnelLining != null
                    && result.expectedTunnelLining.contains(pos)) {
                String prev = record.previousBlockId != null ? record.previousBlockId : "minecraft:air";
                result.recordPlacementOverride(pos, prev, design.fallbackLiningMaterial());
                result.placementLayers.put(pos, RoadSolidLayer.TUNNEL);
                result.placementMaterialPriorities.put(pos, RoadSolidMaterialPriority.STRUCTURAL);
            } else if (legallyOpenedCavity) {
                String prev = record.previousBlockId != null ? record.previousBlockId : "minecraft:air";
                result.recordPlacementOverride(pos, prev, "minecraft:air");
                result.placementLayers.put(pos, RoadSolidLayer.TUNNEL);
                result.placementMaterialPriorities.put(pos, RoadSolidMaterialPriority.DEFAULT);
                result.placementClearancePurposes.put(pos, ClearancePurpose.TUNNEL_INTERIOR);
            } else {
                result.placementRecords.remove(pos);
                result.placementLayers.remove(pos);
                result.placementMaterialPriorities.remove(pos);
                result.placementClearancePurposes.remove(pos);
                result.tunnelBlocks.remove(pos);
            }
            sanitized++;
        }
        return sanitized;
    }

    /**
     * DECORATIVE 隧道灯具无合法安装面。
     * 统一复用 {@link TunnelLightMountRules}（支持 BlockSpec 状态如 lantern[hanging=true]）。
     */
    static int countFloatingTunnelLights(RoadGenerationResult result) {
        int count = 0;
        for (Map.Entry<BlockPos, BlockRecord> entry : result.placementRecords.entrySet()) {
            BlockPos pos = entry.getKey();
            if (!isTunnelDecorativeLightPlacement(result, pos)) {
                continue;
            }
            BlockRecord record = entry.getValue();
            if (!hasValidLightMount(result, pos, record.newBlockId)) {
                count++;
            }
        }
        return count;
    }

    static boolean hasValidLightMount(RoadGenerationResult result, BlockPos pos, String blockId) {
        return TunnelLightMountRules.hasValidWorldMount(
            blockId, pos, neighbor -> isLightMountSolid(result, neighbor));
    }

    /** TFA05: 灯具安装面须为真实承重实体（隧道衬砌或结构层），排除空气、流体、植物与铁轨。 */
    private static boolean isLightMountSolid(RoadGenerationResult result, BlockPos pos) {
        if (result == null || pos == null) {
            return false;
        }
        BlockRecord record = result.placementRecords.get(pos);
        if (record == null || record.newBlockId == null
                || RoadPavementSupportMaterials.isNonLoadBearingId(record.newBlockId)
                || RoadRailShapeResolver.isRailBlockId(record.newBlockId)) {
            return false;
        }
        if (isLiningSolid(result, pos)) {
            return true;
        }
        RoadSolidLayer layer = result.placementLayers.get(pos);
        return layer == RoadSolidLayer.GUARDRAIL
            || layer == RoadSolidLayer.BRIDGE
            || layer == RoadSolidLayer.ROAD
            || layer == RoadSolidLayer.SIDEWALK
            || layer == RoadSolidLayer.SHOULDER
            || layer == RoadSolidLayer.BIKE_LANE
            || layer == RoadSolidLayer.MEDIAN
            || layer == RoadSolidLayer.RETAINING_WALL;
    }

    private static boolean hasCardinalLining(RoadGenerationResult result, BlockPos pos) {
        return isLiningSolid(result, pos.add(1, 0, 0))
            || isLiningSolid(result, pos.add(-1, 0, 0))
            || isLiningSolid(result, pos.add(0, 1, 0))
            || isLiningSolid(result, pos.add(0, -1, 0))
            || isLiningSolid(result, pos.add(0, 0, 1))
            || isLiningSolid(result, pos.add(0, 0, -1));
    }

    private static boolean isLiningSolid(RoadGenerationResult result, BlockPos pos) {
        if (result.placementLayers.get(pos) != RoadSolidLayer.TUNNEL) {
            return false;
        }
        BlockRecord record = result.placementRecords.get(pos);
        if (record == null || record.newBlockId == null || "minecraft:air".equals(record.newBlockId)) {
            return false;
        }
        Integer priority = result.placementMaterialPriorities.get(pos);
        return priority == null || priority < RoadSolidMaterialPriority.DECORATIVE;
    }

    private static boolean isObstruction(TerrainSampler terrain, int x, int y, int z) {
        return terrain.isConstructionVolumeObstruction(x, y, z)
            || terrain.isSolidBlock(x, y, z)
            || terrain.isRoadClearableDecoration(x, y, z)
            || terrain.isFluidBlock(x, y, z);
    }

    /** 诊断：未清洞腔样本（日志用）。与 {@link #countUnclearedTunnelCavity} 共用单格判定。 */
    public static List<String> sampleUnclearedCavity(RoadGenerationResult result, TerrainSampler terrain, int limit) {
        List<String> samples = new ArrayList<>();
        if (result == null || result.expectedTunnelCavity == null || limit <= 0) {
            return samples;
        }
        for (BlockPos pos : result.expectedTunnelCavity) {
            if (samples.size() >= limit) {
                break;
            }
            if (pos == null || !isUnclearedCavityCell(result, terrain, pos)) {
                continue;
            }
            BlockRecord record = result.placementRecords.get(pos);
            RoadSolidLayer layer = result.placementLayers.get(pos);
            boolean terrainHit = terrain != null
                && terrain.isChunkLoaded(pos.getX(), pos.getZ())
                && isObstruction(terrain, pos.getX(), pos.getY(), pos.getZ());
            var cavityOwners = result.expectedTunnelCavityOwners != null
                ? result.expectedTunnelCavityOwners.get(pos) : null;
            ExpectedRoadSurface surf = expectedRoadSurfaceAt(result, pos);
            Integer floorY = findOwnerFloorY(result, pos, cavityOwners);
            samples.add("cavity@" + pos.getX() + "," + pos.getY() + "," + pos.getZ()
                + " layer=" + layer
                + " block=" + (record != null ? record.newBlockId : "null")
                + (terrainHit ? " terrain" : "")
                + (cavityOwners != null && !cavityOwners.isEmpty() ? " own=" + shortIds(cavityOwners) : "")
                + (surf != null ? " surf=" + shortId(surf.roadId()) : "")
                + (floorY != null ? " floorY=" + floorY : ""));
        }
        return samples;
    }

    /** 诊断：缺失衬砌样本（日志用）。与 {@link #countMissingTunnelLiningExact} 共用单格判定。 */
    public static List<String> sampleMissingLining(RoadGenerationResult result, int limit) {
        List<String> samples = new ArrayList<>();
        if (result == null || result.expectedTunnelLining == null || limit <= 0) {
            return samples;
        }
        for (BlockPos pos : result.expectedTunnelLining) {
            if (samples.size() >= limit) {
                break;
            }
            if (pos == null || !isMissingLiningHole(result, pos)) {
                continue;
            }
            BlockRecord record = result.placementRecords.get(pos);
            RoadSolidLayer layer = result.placementLayers.get(pos);
            ClearancePurpose purpose = result.placementClearancePurposes.get(pos);
            var liningOwners = result.expectedTunnelLiningOwners != null
                ? result.expectedTunnelLiningOwners.get(pos) : null;
            Integer floorY = findOwnerFloorY(result, pos, liningOwners);
            String nearbySurf = describeNearbyStructuralSurface(result, pos);
            samples.add("lining@" + pos.getX() + "," + pos.getY() + "," + pos.getZ()
                + " layer=" + layer
                + " block=" + (record != null ? record.newBlockId : "null")
                + (purpose != null ? " purpose=" + purpose : "")
                + (liningOwners != null && !liningOwners.isEmpty() ? " own=" + shortIds(liningOwners) : "")
                + (floorY != null ? " floorY=" + floorY : "")
                + (nearbySurf != null ? " surf=" + nearbySurf : ""));
        }
        return samples;
    }

    private static String describeNearbyStructuralSurface(RoadGenerationResult result, BlockPos pos) {
        if (result == null || result.expectedRoadSurfaces == null) {
            return null;
        }
        for (int dy = -2; dy <= 24; dy++) {
            ExpectedRoadSurface s = result.expectedRoadSurfaces.get(pos.down(dy));
            if (s != null && s.isStructuralSurface()) {
                return (pos.getY() - dy) + "@" + shortId(s.roadId());
            }
        }
        return null;
    }

    private static Integer findOwnerFloorY(
            RoadGenerationResult result,
            BlockPos pos,
            java.util.Set<String> owners) {
        if (result == null || result.expectedRoadSurfaces == null || owners == null || owners.isEmpty()) {
            return null;
        }
        for (int dy = 1; dy <= 12; dy++) {
            ExpectedRoadSurface s = result.expectedRoadSurfaces.get(pos.down(dy));
            if (s != null && s.isStructuralSurface() && s.roadId() != null && owners.contains(s.roadId())) {
                return pos.getY() - dy;
            }
        }
        return null;
    }

    private static String shortIds(java.util.Set<String> ids) {
        StringBuilder sb = new StringBuilder();
        for (String id : ids) {
            if (!sb.isEmpty()) {
                sb.append(',');
            }
            sb.append(shortId(id));
        }
        return sb.toString();
    }

    private static String shortId(String id) {
        if (id == null) {
            return "null";
        }
        return id.length() > 8 ? id.substring(0, 8) : id;
    }
}
