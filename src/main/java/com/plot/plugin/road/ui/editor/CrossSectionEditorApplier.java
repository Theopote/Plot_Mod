package com.plot.plugin.road.ui.editor;

import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.section.RoadCrossSectionEngineeringEquality;
import java.util.Objects;

/**
 * 横断面浮动编辑器：工作副本与 live 路网的比较与写回。
 */
public final class CrossSectionEditorApplier {

    private CrossSectionEditorApplier() {
    }

    public static boolean hasChanges(
            RoadNetwork openSnapshot,
            RoadNetwork workingNetwork,
            String roadId,
            RoadSystemConfig config) {
        Road original = openSnapshot.getRoad(roadId);
        Road working = workingNetwork.getRoad(roadId);
        if (original == null || working == null) {
            return false;
        }
        return !RoadCrossSectionEngineeringEquality.equals(original.getCrossSection(), working.getCrossSection())
            || !Objects.equals(original.getMaxSlope(), working.getMaxSlope())
            || !bridgeStructureEquals(original, working);
    }

    public static void applyToLive(
            RoadNetwork live,
            RoadNetwork workingNetwork,
            String roadId,
            RoadSystemConfig config) {
        Road liveRoad = live.getRoad(roadId);
        Road workingRoad = workingNetwork.getRoad(roadId);
        if (liveRoad == null || workingRoad == null) {
            return;
        }
        // Copy explicit overrides, including null inheritance, rather than freezing resolved defaults.
        liveRoad.setCrossSection(workingRoad.getCrossSection().copy());
        liveRoad.setMaxSlope(workingRoad.getMaxSlope());
        copyBridgeStructure(liveRoad, workingRoad);
        // 若道路仅残留单桩号（station=0）的可变横断面，它实际上是整条路的旧覆盖层；
        // 用户在主横断面设计器点击「应用」时自动清除该冗余覆盖，确保车道数/标线/隔离带按最新设计生效。
        var variable = liveRoad.getVariableCrossSections();
        if (variable != null && !variable.isEmpty()) {
            var sorted = variable.sortedStations();
            if (sorted.size() == 1 && Math.abs(sorted.getFirst().getStation()) <= 1e-6) {
                liveRoad.setVariableCrossSections(null);
            }
        }
    }

    private static boolean bridgeStructureEquals(Road a, Road b) {
        return Objects.equals(a.getGenerateBridgePillars(), b.getGenerateBridgePillars())
            && Objects.equals(a.getBridgePierSpacingBlocks(), b.getBridgePierSpacingBlocks())
            && Objects.equals(a.getBridgePierMaterial(), b.getBridgePierMaterial())
            && Objects.equals(a.getBridgePierStyle(), b.getBridgePierStyle())
            && Objects.equals(a.getBridgePierDiameterBlocks(), b.getBridgePierDiameterBlocks())
            && Objects.equals(a.getBridgePierOffsetBlocks(), b.getBridgePierOffsetBlocks())
            && Objects.equals(a.getIncludeBridgeGuardrail(), b.getIncludeBridgeGuardrail())
            && Objects.equals(a.getBridgeGuardrailMaterial(), b.getBridgeGuardrailMaterial())
            && Objects.equals(a.getBridgeGuardrailHeightBlocks(), b.getBridgeGuardrailHeightBlocks());
    }

    private static void copyBridgeStructure(Road target, Road source) {
        target.setGenerateBridgePillars(source.getGenerateBridgePillars());
        target.setBridgePierSpacingBlocks(source.getBridgePierSpacingBlocks());
        target.setBridgePierMaterial(source.getBridgePierMaterial());
        target.setBridgePierStyle(source.getBridgePierStyle());
        target.setBridgePierDiameterBlocks(source.getBridgePierDiameterBlocks());
        target.setBridgePierOffsetBlocks(source.getBridgePierOffsetBlocks());
        target.setIncludeBridgeGuardrail(source.getIncludeBridgeGuardrail());
        target.setBridgeGuardrailMaterial(source.getBridgeGuardrailMaterial());
        target.setBridgeGuardrailHeightBlocks(source.getBridgeGuardrailHeightBlocks());
    }
}
