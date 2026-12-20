package com.plot.plugin.pattern.model;

import java.util.List;

/**
 * 内置图案预设（代码定义、固定 ID，启动时 upsert，不写入用户 JSON）。
 */
public final class BuiltInPatternPresets {
    public static final String ID_PREFIX = "builtin:";

    private BuiltInPatternPresets() {
    }

    public static List<PatternPreset> all() {
        return List.of(
            procedural(
                "checkerboard_classic",
                "plugin.pattern.preset.builtin.checkerboard_classic.name",
                "plugin.pattern.preset.builtin.checkerboard_classic.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.CHECKERBOARD);
                    config.setTileSize(2.0);
                    config.setMaterials(List.of("minecraft:stone", "minecraft:stone_bricks"));
                }),
            procedural(
                "stripes_45",
                "plugin.pattern.preset.builtin.stripes_45.name",
                "plugin.pattern.preset.builtin.stripes_45.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.STRIPES);
                    config.setTileSize(1.5);
                    config.setAngleDegrees(45.0);
                    config.setMaterials(List.of("minecraft:stone", "minecraft:cobblestone"));
                }),
            procedural(
                "rings_stone",
                "plugin.pattern.preset.builtin.rings_stone.name",
                "plugin.pattern.preset.builtin.rings_stone.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.CONCENTRIC_RINGS);
                    config.setTileSize(1.0);
                    config.setMaterials(List.of("minecraft:stone", "minecraft:andesite", "minecraft:diorite"));
                }),
            procedural(
                "mosaic_stone",
                "plugin.pattern.preset.builtin.mosaic_stone.name",
                "plugin.pattern.preset.builtin.mosaic_stone.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.MOSAIC);
                    config.setTileSize(1.0);
                    config.setMosaicPrimaryRatio(0.7);
                    config.setMaterials(List.of("minecraft:stone", "minecraft:cobblestone", "minecraft:gravel"));
                }),
            procedural(
                "checkerboard_simple",
                "plugin.pattern.preset.builtin.checkerboard_simple.name",
                "plugin.pattern.preset.builtin.checkerboard_simple.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.CHECKERBOARD);
                    config.setTileSize(1.0);
                    config.setMaterials(List.of("minecraft:white_concrete", "minecraft:black_concrete"));
                }),
            procedural(
                "stripes_triple_vertical",
                "plugin.pattern.preset.builtin.stripes_triple_vertical.name",
                "plugin.pattern.preset.builtin.stripes_triple_vertical.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.STRIPES);
                    config.setTileSize(1.0);
                    config.setAngleDegrees(90.0);
                    config.setMaterials(List.of("minecraft:stone_bricks", "minecraft:bricks", "minecraft:sandstone"));
                }),
            procedural(
                "hexagonal_stone",
                "plugin.pattern.preset.builtin.hexagonal_stone.name",
                "plugin.pattern.preset.builtin.hexagonal_stone.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.HEXAGONAL);
                    config.setTileSize(1.5);
                    config.setMaterials(List.of("minecraft:stone", "minecraft:cobblestone", "minecraft:andesite"));
                }),
            procedural(
                "diamond_quartz",
                "plugin.pattern.preset.builtin.diamond_quartz.name",
                "plugin.pattern.preset.builtin.diamond_quartz.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.DIAMOND);
                    config.setTileSize(2.0);
                    config.setAngleDegrees(45.0);
                    config.setDensity(1.0);
                    config.setMaterials(List.of("minecraft:quartz_block", "minecraft:chiseled_quartz_block"));
                }),
            procedural(
                "herringbone_wood",
                "plugin.pattern.preset.builtin.herringbone_wood.name",
                "plugin.pattern.preset.builtin.herringbone_wood.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.HERRINGBONE);
                    config.setTileSize(2.0);
                    config.setAngleDegrees(45.0);
                    config.setDensity(1.0);
                    config.setMaterials(List.of(
                        "minecraft:oak_planks",
                        "minecraft:birch_planks",
                        "minecraft:spruce_planks"));
                }),
            procedural(
                "running_bond_brick",
                "plugin.pattern.preset.builtin.running_bond_brick.name",
                "plugin.pattern.preset.builtin.running_bond_brick.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.RUNNING_BOND);
                    config.setTileSize(2.0);
                    config.setMaterials(List.of("minecraft:bricks", "minecraft:stone_bricks"));
                }),
            procedural(
                "crosshatch_stone",
                "plugin.pattern.preset.builtin.crosshatch_stone.name",
                "plugin.pattern.preset.builtin.crosshatch_stone.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.CROSSHATCH);
                    config.setTileSize(1.5);
                    config.setMaterials(List.of("minecraft:stone", "minecraft:cobblestone", "minecraft:andesite"));
                }),
            procedural(
                "scatter_flagstone",
                "plugin.pattern.preset.builtin.scatter_flagstone.name",
                "plugin.pattern.preset.builtin.scatter_flagstone.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.SCATTER);
                    config.setTileSize(1.0);
                    config.setMaterials(List.of(
                        "minecraft:stone",
                        "minecraft:cobblestone",
                        "minecraft:gravel",
                        "minecraft:andesite"));
                }),
            procedural(
                "radial_slate",
                "plugin.pattern.preset.builtin.radial_slate.name",
                "plugin.pattern.preset.builtin.radial_slate.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.RADIAL);
                    config.setRadialSectorCount(12);
                    config.setMaterials(List.of(
                        "minecraft:deepslate",
                        "minecraft:polished_deepslate",
                        "minecraft:deepslate_bricks",
                        "minecraft:deepslate_tiles"));
                }),
            procedural(
                "windmill_terracotta",
                "plugin.pattern.preset.builtin.windmill_terracotta.name",
                "plugin.pattern.preset.builtin.windmill_terracotta.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.WINDMILL);
                    config.setTileSize(1.0);
                    config.setMaterials(List.of(
                        "minecraft:terracotta",
                        "minecraft:white_terracotta",
                        "minecraft:orange_terracotta",
                        "minecraft:yellow_terracotta"));
                }),
            procedural(
                "frame_border",
                "plugin.pattern.preset.builtin.frame_border.name",
                "plugin.pattern.preset.builtin.frame_border.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.FRAME);
                    config.setTileSize(1.0);
                    config.setMaterials(List.of("minecraft:polished_andesite", "minecraft:stone"));
                }),
            procedural(
                "fish_scale_prismarine",
                "plugin.pattern.preset.builtin.fish_scale_prismarine.name",
                "plugin.pattern.preset.builtin.fish_scale_prismarine.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.FISH_SCALE);
                    config.setTileSize(3.0);
                    config.setDensity(1.0);
                    config.setMaterials(List.of("minecraft:prismarine", "minecraft:dark_prismarine"));
                }),
            // ---- 建筑与景观主题扩展预设（含带边框广场方案）----
            proceduralWithBorder(
                "sandstone_plaza_bordered",
                "plugin.pattern.preset.builtin.sandstone_plaza_bordered.name",
                "plugin.pattern.preset.builtin.sandstone_plaza_bordered.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.CHECKERBOARD);
                    config.setTileSize(3.0);
                    config.setMaterials(List.of(
                        "minecraft:smooth_sandstone",
                        "minecraft:sandstone",
                        "minecraft:cut_sandstone"));
                },
                "minecraft:terracotta",
                1.5),
            proceduralWithBorder(
                "palace_marble_gold",
                "plugin.pattern.preset.builtin.palace_marble_gold.name",
                "plugin.pattern.preset.builtin.palace_marble_gold.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.DIAMOND);
                    config.setTileSize(3.0);
                    config.setAngleDegrees(45.0);
                    config.setMaterials(List.of(
                        "minecraft:smooth_quartz",
                        "minecraft:calcite",
                        "minecraft:polished_blackstone"));
                },
                "minecraft:gold_block",
                1.0),
            proceduralWithBorder(
                "european_cobble_courtyard",
                "plugin.pattern.preset.builtin.european_cobble_courtyard.name",
                "plugin.pattern.preset.builtin.european_cobble_courtyard.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.SCATTER);
                    config.setTileSize(2.5);
                    config.setMaterials(List.of(
                        "minecraft:tuff_bricks",
                        "minecraft:polished_tuff",
                        "minecraft:cobblestone",
                        "minecraft:mossy_cobblestone"));
                },
                "minecraft:deepslate_bricks",
                1.0),
            proceduralWithBorder(
                "zen_raked_gravel",
                "plugin.pattern.preset.builtin.zen_raked_gravel.name",
                "plugin.pattern.preset.builtin.zen_raked_gravel.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.STRIPES);
                    config.setTileSize(1.5);
                    config.setMaterials(List.of(
                        "minecraft:gravel",
                        "minecraft:light_gray_concrete_powder",
                        "minecraft:andesite"));
                },
                "minecraft:polished_deepslate",
                1.0),
            procedural(
                "dark_parquet_herringbone",
                "plugin.pattern.preset.builtin.dark_parquet_herringbone.name",
                "plugin.pattern.preset.builtin.dark_parquet_herringbone.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.HERRINGBONE);
                    config.setTileSize(2.0);
                    config.setAngleDegrees(45.0);
                    config.setMaterials(List.of(
                        "minecraft:dark_oak_planks",
                        "minecraft:spruce_planks",
                        "minecraft:oak_planks"));
                }),
            procedural(
                "weathered_copper_floor",
                "plugin.pattern.preset.builtin.weathered_copper_floor.name",
                "plugin.pattern.preset.builtin.weathered_copper_floor.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.BASKETWEAVE);
                    config.setTileSize(2.0);
                    config.setMaterials(List.of(
                        "minecraft:cut_copper",
                        "minecraft:exposed_cut_copper",
                        "minecraft:weathered_cut_copper",
                        "minecraft:oxidized_cut_copper"));
                }),
            proceduralWithBorder(
                "nether_gothic_hall",
                "plugin.pattern.preset.builtin.nether_gothic_hall.name",
                "plugin.pattern.preset.builtin.nether_gothic_hall.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.COMPASS_ROSE);
                    config.setTileSize(3.0);
                    config.setRadialSectorCount(12);
                    config.setMaterials(List.of(
                        "minecraft:polished_blackstone_bricks",
                        "minecraft:smooth_basalt",
                        "minecraft:gilded_blackstone"));
                },
                "minecraft:polished_blackstone",
                1.5),
            procedural(
                "garden_stepping_stones",
                "plugin.pattern.preset.builtin.garden_stepping_stones.name",
                "plugin.pattern.preset.builtin.garden_stepping_stones.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.SCATTER);
                    config.setTileSize(2.0);
                    config.setMaterials(List.of(
                        "minecraft:moss_block",
                        "minecraft:mud_bricks",
                        "minecraft:packed_mud",
                        "minecraft:coarse_dirt"));
                }),
            proceduralWithBorder(
                "chinese_courtyard_slate",
                "plugin.pattern.preset.builtin.chinese_courtyard_slate.name",
                "plugin.pattern.preset.builtin.chinese_courtyard_slate.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.BASKETWEAVE);
                    config.setTileSize(2.0);
                    config.setMaterials(List.of(
                        "minecraft:deepslate_bricks",
                        "minecraft:stone_bricks",
                        "minecraft:polished_deepslate"));
                },
                "minecraft:deepslate_tiles",
                1.0),
            proceduralWithBorder(
                "plaza_compass_quartz",
                "plugin.pattern.preset.builtin.plaza_compass_quartz.name",
                "plugin.pattern.preset.builtin.plaza_compass_quartz.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.COMPASS_ROSE);
                    config.setTileSize(3.0);
                    config.setRadialSectorCount(16);
                    config.setMaterials(List.of(
                        "minecraft:smooth_quartz",
                        "minecraft:polished_deepslate",
                        "minecraft:sandstone"));
                },
                "minecraft:polished_andesite",
                1.5),
            procedural(
                "tartan_courtyard_brick",
                "plugin.pattern.preset.builtin.tartan_courtyard_brick.name",
                "plugin.pattern.preset.builtin.tartan_courtyard_brick.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.TARTAN);
                    config.setTileSize(2.0);
                    config.setMaterials(List.of(
                        "minecraft:bricks",
                        "minecraft:sandstone",
                        "minecraft:smooth_stone"));
                }),
            proceduralWithBorder(
                "ocean_mosaic_prismarine",
                "plugin.pattern.preset.builtin.ocean_mosaic_prismarine.name",
                "plugin.pattern.preset.builtin.ocean_mosaic_prismarine.description",
                config -> {
                    config.setType(ProceduralPatternConfig.PatternType.CONCENTRIC_RINGS);
                    config.setTileSize(2.0);
                    config.setMaterials(List.of(
                        "minecraft:prismarine_bricks",
                        "minecraft:dark_prismarine",
                        "minecraft:sea_lantern"));
                },
                "minecraft:dark_prismarine",
                1.0));
    }

    private static PatternPreset proceduralWithBorder(
            String slug,
            String nameKey,
            String descriptionKey,
            java.util.function.Consumer<ProceduralPatternConfig> configurer,
            String borderMaterial,
            double borderWidth) {
        PatternPreset preset = procedural(slug, nameKey, descriptionKey, configurer);
        PatternBorderConfig border = new PatternBorderConfig();
        border.setEnabled(true);
        border.setBorderMaterial(borderMaterial);
        border.setBorderWidth(borderWidth);
        border.setOuterBorder(true);
        border.setInnerBorder(true);
        preset.setBorderConfig(border);
        return preset;
    }

    private static PatternPreset procedural(
            String slug,
            String nameKey,
            String descriptionKey,
            java.util.function.Consumer<ProceduralPatternConfig> configurer) {
        ProceduralPatternConfig config = new ProceduralPatternConfig();
        configurer.accept(config);
        PatternPreset preset = new PatternPreset();
        preset.setId(ID_PREFIX + slug);
        preset.setNameKey(nameKey);
        preset.setDescriptionKey(descriptionKey);
        preset.setSource(PatternSource.PROCEDURAL);
        preset.setProceduralConfig(config);
        preset.setBuiltIn(true);
        return preset;
    }
}
