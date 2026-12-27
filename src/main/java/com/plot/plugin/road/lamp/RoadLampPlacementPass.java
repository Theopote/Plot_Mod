package com.plot.plugin.road.lamp;

import com.plot.core.block.BlockSpec;
import com.plot.plugin.road.pipeline.corridor.ClearancePurpose;
import com.plot.plugin.road.pipeline.corridor.ColumnKey;
import com.plot.plugin.road.pipeline.corridor.MedianSupport;
import com.plot.plugin.road.pipeline.corridor.RoadPavementSupportMaterials;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.solid.RoadSolidMaterialPriority;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Atomically accepts each complete lamp after road and junction placements have been reconciled. */
public final class RoadLampPlacementPass {
    private RoadLampPlacementPass() {
    }

    public static void apply(RoadGenerationResult result, Set<ColumnKey> junctionColumns,
                             Function<BlockPos, String> worldBlock) {
        if (result.roadLampCandidates.isEmpty()) return;
        Map<ColumnKey, List<Headroom>> reserved = new HashMap<>();
        result.openRoadClearanceTops.forEach((pos, top) -> reserved
            .computeIfAbsent(column(pos), ignored -> new ArrayList<>()).add(new Headroom(pos, top)));
        for (var lamp : result.roadLampCandidates) {
            if (tryPlace(result, junctionColumns, worldBlock, reserved, lamp)) continue;
            for (var alternative : lamp.alternatives()) {
                if (tryPlace(result, junctionColumns, worldBlock, reserved, alternative)) break;
            }
        }
        result.roadLampCandidates.clear();
    }

    private static boolean tryPlace(RoadGenerationResult result, Set<ColumnKey> junctionColumns,
                                    Function<BlockPos, String> worldBlock, Map<ColumnKey, List<Headroom>> reserved,
                                    RoadLampPlanner.Candidate lamp) {
        var support = result.placementRecords.get(lamp.support());
        var layer = result.placementLayers.get(lamp.support());
        BlockPos pavementBase = layer == RoadSolidLayer.MEDIAN
            ? MedianSupport.pavementBelow(result, lamp.foundation()) : lamp.support();
        if (support == null || layer != lamp.supportLayer()
                || !lamp.foundation().equals(result.expectedRoadSurfaces.get(lamp.support()))
                || !RoadPavementSupportMaterials.isGeneratedStructuralSupport(layer, support.newBlockId)
                || !matches(support.newBlockId, lamp.foundation().materialId())
                || pavementBase == null) {
            return false;
        }

        Map<BlockPos, String> previous = new HashMap<>();
        var foundationKey = column(lamp.support());
        for (var voxel : lamp.voxels()) {
            var pos = voxel.position();
            var key = column(pos);
            boolean foundationColumn = key.equals(foundationKey);
            // LF05: 2D junction exclusion is foundation-only; overhang arms use 3D headroom/tunnel checks.
            if ((foundationColumn && junctionColumns.contains(key))
                    || result.expectedTunnelCavity.contains(pos)
                    || result.expectedTunnelLining.contains(pos)) break;
            var existing = result.placementRecords.get(pos);
            var existingLayer = result.placementLayers.get(pos);
            var purpose = result.placementClearancePurposes.get(pos);
            // 路堑/开敞/桥梁自身清障空气中，灯柱（基座列或距基座 ≥3 格的悬臂）允许落位；
            // 挖方边坡（SLOPE_EXCAVATION）高空悬挑（非基座且距基座 ≥3 格）也允许伸出，避免挖方段双臂/挑臂路灯整盏丢弃；
            // 隧道洞腔（TUNNEL_INTERIOR）与下穿立交净空仍严格禁止。
            boolean allowedClearanceAir = ((purpose == ClearancePurpose.ROAD_HEADROOM
                        || (lamp.bridgeDeck() && purpose == ClearancePurpose.GRADE_SEPARATION))
                    && (foundationColumn || pos.getY() >= lamp.support().getY() + 3))
                || (purpose == ClearancePurpose.SLOPE_EXCAVATION
                    && !foundationColumn
                    && pos.getY() >= lamp.support().getY() + 3);
            if (purpose != null && !allowedClearanceAir) break;
            if (reserved.getOrDefault(key, List.of()).stream().anyMatch(clearance -> {
                if (!clearance.contains(pos) || pavementBase.equals(clearance.surface())) {
                    return false;
                }
                // 同层道路悬臂灯头（距基座与车行道均 ≥3 格）允许悬挑在相邻车道高空，不视为侵占行车净空。
                boolean highSameGradeOverhang = !foundationColumn
                    && pos.getY() >= lamp.support().getY() + 3
                    && pos.getY() >= clearance.surface().getY() + 3
                    && Math.abs(clearance.surface().getY() - lamp.support().getY()) <= 2;
                return !highSameGradeOverhang;
            })) break;
            if (existing != null) {
                String effectivePrev = existing.previousBlockId;
                if (purpose == null && isAir(effectivePrev) && worldBlock != null) {
                    String captured = worldBlock.apply(pos);
                    if (captured != null && !isAir(captured)) {
                        effectivePrev = captured;
                    }
                }
                // 非隧道/非立交遮挡位置，灯杆基座在无内缩余地（或非桥面护栏）时允许直接替换路侧护栏（GUARDRAIL），
                // 避免 1 格宽人行道桥梁/护栏段整段无路灯，同时保护宽人行道内缩布灯的连续桥面护栏。
                boolean replaceableGuardrail = foundationColumn
                    && lamp.mayReplaceGuardrail()
                    && existingLayer == RoadSolidLayer.GUARDRAIL;
                if ((!isAir(existing.newBlockId) && !replaceableGuardrail)
                        || (purpose == null && !replaceableGuardrail && !isAirOrClearableFoliage(effectivePrev)
                            && !matches(effectivePrev, voxel.block()))) break;
                previous.put(pos, effectivePrev);
            } else {
                String block = null;
                if (worldBlock != null) {
                    block = worldBlock.apply(pos);
                }
                if (block == null || (!isAirOrClearableFoliage(block) && !matches(block, voxel.block()))) break;
                previous.put(pos, block);
            }
        }
        if (previous.size() != lamp.voxels().size()) return false;
        for (var voxel : lamp.voxels()) {
            var pos = voxel.position();
            // Append the compiled support-first order after the existing pavement.
            result.placementRecords.remove(pos);
            result.recordPlacementOverride(pos, previous.get(pos), voxel.block());
            result.placementLayers.put(pos, RoadSolidLayer.STREETLIGHT);
            result.placementMaterialPriorities.put(pos, RoadSolidMaterialPriority.DEFAULT);
            result.placementClearancePurposes.remove(pos);
            result.streetlightBlocks.add(pos);
        }
        result.acceptedRoadLamps.add(lamp);
        result.streetlightCount++;
        return true;
    }

    private static ColumnKey column(BlockPos pos) {
        return new ColumnKey(pos.getX(), pos.getZ());
    }

    private static boolean isAir(String block) {
        return "minecraft:air".equals(block) || "minecraft:cave_air".equals(block) || "minecraft:void_air".equals(block);
    }

    /** 允许灯杆/悬臂清除路侧悬垂树叶、杂草、积雪等非实体植被装饰，不再因此整根丢弃路灯。 */
    private static boolean isAirOrClearableFoliage(String block) {
        if (isAir(block)) {
            return true;
        }
        if (block == null || block.isBlank()) {
            return false;
        }
        String id = BlockSpec.parse(block).blockId();
        return id.endsWith("_leaves")
            || id.endsWith("_tulip")
            || id.endsWith("_flower")
            || id.equals("minecraft:short_grass")
            || id.equals("minecraft:tall_grass")
            || id.equals("minecraft:short_dry_grass")
            || id.equals("minecraft:tall_dry_grass")
            || id.equals("minecraft:fern")
            || id.equals("minecraft:large_fern")
            || id.equals("minecraft:snow")
            || id.equals("minecraft:vine")
            || id.equals("minecraft:bush")
            || id.equals("minecraft:dead_bush")
            || id.equals("minecraft:firefly_bush")
            || id.equals("minecraft:leaf_litter")
            || id.equals("minecraft:pink_petals")
            || id.equals("minecraft:wildflowers")
            || id.equals("minecraft:moss_carpet")
            || id.equals("minecraft:pale_hanging_moss")
            || id.equals("minecraft:glow_lichen")
            || id.equals("minecraft:hanging_roots")
            || id.equals("minecraft:dandelion")
            || id.equals("minecraft:poppy")
            || id.equals("minecraft:blue_orchid")
            || id.equals("minecraft:allium")
            || id.equals("minecraft:azure_bluet")
            || id.equals("minecraft:oxeye_daisy")
            || id.equals("minecraft:cornflower")
            || id.equals("minecraft:lily_of_the_valley")
            || id.equals("minecraft:sunflower")
            || id.equals("minecraft:lilac")
            || id.equals("minecraft:rose_bush")
            || id.equals("minecraft:peony")
            || id.equals("minecraft:red_mushroom_block")
            || id.equals("minecraft:brown_mushroom_block")
            || id.equals("minecraft:mushroom_stem");
    }

    private static boolean matches(String world, String wanted) {
        var actual = BlockSpec.parse(world);
        var spec = BlockSpec.parse(wanted);
        return actual.blockId().equals(spec.blockId())
            && actual.properties().entrySet().containsAll(spec.properties().entrySet());
    }

    private record Headroom(BlockPos surface, int top) {
        boolean contains(BlockPos pos) {
            return pos.getY() > surface.getY() && pos.getY() <= top;
        }
    }
}
