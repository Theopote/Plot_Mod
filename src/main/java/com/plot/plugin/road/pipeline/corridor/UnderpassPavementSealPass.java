package com.plot.plugin.road.pipeline.corridor;

import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidMaterialPriority;
import net.minecraft.util.math.BlockPos;

/**
 * 按设计期望路面（{@link ExpectedRoadSurface}）逐格校验并补齐下层/立交路面。
 * <p>
 * 不再用邻格半径或白色混凝土兜底猜测范围；缺失或错材质时按期望位置/材质恢复。
 * 合法 ROAD_MARKING 覆盖保留；其它层则恢复为期望路面。
 */
public final class UnderpassPavementSealPass {
    private UnderpassPavementSealPass() {
    }

    public static void apply(RoadGenerationResult result) {
        if (result == null || result.expectedRoadSurfaces.isEmpty()) {
            return;
        }
        for (ExpectedRoadSurface expected : result.expectedRoadSurfaces.values()) {
            if (expected == null || !expected.isStructuralSurface()) {
                continue;
            }
            restoreIfNeeded(result, expected);
        }
    }

    private static void restoreIfNeeded(RoadGenerationResult result, ExpectedRoadSurface expected) {
        BlockPos pos = expected.position();
        var actual = result.placementRecords.get(pos);
        RoadSolidLayer actualLayer = result.placementLayers.get(pos);
        if (actual != null
                && expected.materialId().equals(actual.newBlockId)
                && actualLayer == expected.layer()) {
            return;
        }
        // 仅设计授权的标线/轨枕/护栏覆盖才跳过封口。
        if (actual != null
                && FinalPlacementAcceptanceValidator.isAuthorizedSurfaceOverlay(
                    result, pos, actualLayer, expected.layer(), actual.newBlockId)) {
            return;
        }
        // Non-road structural hosts: only scrub unauthorized MARKING tips (keep GUARDRAIL etc.).
        if (!expected.isCarriageway()) {
            if (actualLayer != RoadSolidLayer.MARKING) {
                return;
            }
        }
        String previous = actual != null ? actual.previousBlockId : "minecraft:air";
        if (previous == null || previous.isBlank()) {
            previous = "minecraft:air";
        }
        result.recordPlacementOverride(pos, previous, expected.materialId());
        result.placementLayers.put(pos, expected.layer());
        result.placementMaterialPriorities.put(pos, RoadSolidMaterialPriority.DEFAULT);
        if (expected.layer() == RoadSolidLayer.ROAD) {
            result.roadBlocks.add(pos);
        }
        // TFA04/TFB02: 多所有者精确撤销——仅移除获授权的声明，保留互不相干独立道路的冲突期望。
        BlockPos key = pos.toImmutable();
        result.revokeTunnelExpectationIfAuthorized(key, expected.roadId(), false);
        result.revokeTunnelExpectationIfAuthorized(key, expected.roadId(), true);
        // 保留已有净空顶；若无记录则不强行猜测，避免误清桥下非道路区。
    }
}
