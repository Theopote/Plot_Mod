package com.plot.plugin.building.preset;

import com.plot.core.material.MaterialMix;
import com.plot.plugin.building.model.BuildingFootprint.RoofType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 内置 9 套经典建筑样式预设目录（对应 zh_cn.json 中已定义的 9 个建筑原型）。 */
public final class BuildingPresetCatalog {
    public static final String RESIDENTIAL_LOWRISE_ID = "residential_lowrise";
    public static final String VILLA_ID = "villa";
    public static final String APARTMENT_ID = "apartment";
    public static final String COMMERCIAL_ID = "commercial";
    public static final String OFFICE_ID = "office";
    public static final String TOWER_ID = "tower";
    public static final String SCHOOL_ID = "school";
    public static final String WAREHOUSE_ID = "warehouse";
    public static final String INDUSTRIAL_ID = "industrial";

    private static final List<BuildingPreset> PRESETS = buildPresets();
    private static final Map<String, BuildingPreset> BY_ID = indexPresets(PRESETS);

    private BuildingPresetCatalog() {
    }

    public static List<BuildingPreset> all() {
        return PRESETS;
    }

    public static List<BuildingPreset> byCategory(BuildingPreset.Category category) {
        if (category == null) {
            return PRESETS;
        }
        List<BuildingPreset> result = new ArrayList<>();
        for (BuildingPreset preset : PRESETS) {
            if (preset.category() == category) {
                result.add(preset);
            }
        }
        return result;
    }

    public static BuildingPreset find(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        return BY_ID.get(id);
    }

    private static List<BuildingPreset> buildPresets() {
        return List.of(
            // 1. 低层住宅
            new BuildingPreset(
                RESIDENTIAL_LOWRISE_ID,
                "preset.building.residential_lowrise",
                "preset.building.residential_lowrise.desc",
                BuildingPreset.Category.RESIDENTIAL,
                3, 4, 1,
                RoofType.GABLE, 2, 1,
                false, 1, null,
                new MaterialMix("minecraft:bricks", "minecraft:terracotta", 0.18f),
                MaterialMix.single("minecraft:spruce_planks"),
                "minecraft:dark_oak_planks",
                "minecraft:white_stained_glass_pane",
                "minecraft:smooth_stone_slab",
                "minecraft:cobblestone",
                true, 2, 2, 2, 1, 1,
                false, 1, 1),
            // 2. 别墅
            new BuildingPreset(
                VILLA_ID,
                "preset.building.villa",
                "preset.building.villa.desc",
                BuildingPreset.Category.RESIDENTIAL,
                2, 4, 1,
                RoofType.HIP, 2, 1,
                false, 1, null,
                new MaterialMix("minecraft:white_concrete", "minecraft:smooth_quartz", 0.20f),
                MaterialMix.single("minecraft:oak_planks"),
                "minecraft:red_nether_bricks",
                "minecraft:light_blue_stained_glass_pane",
                "minecraft:quartz_slab",
                "minecraft:stone_bricks",
                true, 3, 2, 2, 1, 2,
                false, 1, 1),
            // 3. 公寓楼
            new BuildingPreset(
                APARTMENT_ID,
                "preset.building.apartment",
                "preset.building.apartment.desc",
                BuildingPreset.Category.RESIDENTIAL,
                7, 4, 1,
                RoofType.FLAT, 2, 0,
                true, 1, "minecraft:smooth_stone",
                new MaterialMix("minecraft:light_gray_concrete", "minecraft:smooth_stone", 0.15f),
                MaterialMix.single("minecraft:polished_andesite"),
                "minecraft:gray_concrete",
                "minecraft:light_gray_stained_glass_pane",
                "minecraft:smooth_stone_slab",
                "minecraft:stone_bricks",
                true, 2, 2, 2, 1, 1,
                false, 1, 1),
            // 4. 商业裙房
            new BuildingPreset(
                COMMERCIAL_ID,
                "preset.building.commercial",
                "preset.building.commercial.desc",
                BuildingPreset.Category.COMMERCIAL,
                3, 5, 1,
                RoofType.FLAT, 2, 0,
                true, 1, "minecraft:quartz_block",
                new MaterialMix("minecraft:polished_diorite", "minecraft:quartz_block", 0.22f),
                MaterialMix.single("minecraft:smooth_stone"),
                "minecraft:light_gray_concrete",
                "minecraft:cyan_stained_glass_pane",
                "minecraft:smooth_stone_slab",
                "minecraft:stone_bricks",
                true, 3, 1, 3, 1, 0,
                false, 1, 1),
            // 5. 办公塔楼
            new BuildingPreset(
                OFFICE_ID,
                "preset.building.office",
                "preset.building.office.desc",
                BuildingPreset.Category.COMMERCIAL,
                10, 4, 1,
                RoofType.FLAT, 2, 0,
                true, 2, "minecraft:gray_concrete",
                new MaterialMix("minecraft:gray_concrete", "minecraft:polished_andesite", 0.18f),
                MaterialMix.single("minecraft:stone_bricks"),
                "minecraft:deepslate_tiles",
                "minecraft:cyan_stained_glass_pane",
                "minecraft:smooth_stone_slab",
                "minecraft:deepslate_bricks",
                true, 3, 1, 2, 1, 0,
                true, 2, 2),
            // 6. 高层塔楼
            new BuildingPreset(
                TOWER_ID,
                "preset.building.tower",
                "preset.building.tower.desc",
                BuildingPreset.Category.COMMERCIAL,
                14, 4, 1,
                RoofType.FLAT, 2, 0,
                true, 2, "minecraft:polished_deepslate",
                new MaterialMix("minecraft:deepslate_bricks", "minecraft:gray_concrete", 0.20f),
                MaterialMix.single("minecraft:polished_andesite"),
                "minecraft:deepslate_tiles",
                "minecraft:light_blue_stained_glass_pane",
                "minecraft:polished_deepslate_slab",
                "minecraft:deepslate_bricks",
                true, 3, 1, 2, 1, 0,
                true, 3, 2),
            // 7. 学校
            new BuildingPreset(
                SCHOOL_ID,
                "preset.building.school",
                "preset.building.school.desc",
                BuildingPreset.Category.CIVIC,
                4, 4, 1,
                RoofType.GABLE, 3, 1,
                false, 1, null,
                new MaterialMix("minecraft:bricks", "minecraft:smooth_stone", 0.20f),
                MaterialMix.single("minecraft:oak_planks"),
                "minecraft:deepslate_tiles",
                "minecraft:white_stained_glass_pane",
                "minecraft:smooth_stone_slab",
                "minecraft:stone_bricks",
                true, 3, 2, 2, 1, 0,
                false, 1, 1),
            // 8. 仓库
            new BuildingPreset(
                WAREHOUSE_ID,
                "preset.building.warehouse",
                "preset.building.warehouse.desc",
                BuildingPreset.Category.INDUSTRIAL,
                1, 7, 1,
                RoofType.GABLE, 3, 1,
                false, 1, null,
                new MaterialMix("minecraft:stone", "minecraft:iron_block", 0.12f),
                MaterialMix.single("minecraft:polished_andesite"),
                "minecraft:gray_concrete",
                "minecraft:iron_bars",
                "minecraft:smooth_stone_slab",
                "minecraft:cobblestone",
                true, 2, 4, 2, 4, 0,
                false, 1, 1),
            // 9. 工业厂房
            new BuildingPreset(
                INDUSTRIAL_ID,
                "preset.building.industrial",
                "preset.building.industrial.desc",
                BuildingPreset.Category.INDUSTRIAL,
                2, 6, 1,
                RoofType.GABLE, 3, 0,
                false, 1, null,
                new MaterialMix("minecraft:deepslate_tiles", "minecraft:iron_block", 0.15f),
                MaterialMix.single("minecraft:stone_bricks"),
                "minecraft:polished_deepslate",
                "minecraft:gray_stained_glass_pane",
                "minecraft:polished_deepslate_slab",
                "minecraft:deepslate_bricks",
                true, 3, 2, 3, 2, 0,
                false, 1, 1)
        );
    }

    private static Map<String, BuildingPreset> indexPresets(List<BuildingPreset> presets) {
        Map<String, BuildingPreset> map = new LinkedHashMap<>();
        for (BuildingPreset preset : presets) {
            map.put(preset.id(), preset);
        }
        return map;
    }
}
