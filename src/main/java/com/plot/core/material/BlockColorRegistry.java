package com.plot.core.material;

import com.plot.core.block.BlockAliasResolver;
import com.plot.core.block.BlockSpec;
import net.minecraft.block.MapColor;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 方块预览/匹配用 RGB 色表（与具体插件 UI 解耦）。
 */
public final class BlockColorRegistry {
    private static final Map<String, Integer> KNOWN = new HashMap<>();

    static {
        KNOWN.put("minecraft:oak_fence", 0xFFA0826D);
        KNOWN.put("minecraft:dark_oak_fence", 0xFF4A3728);
        KNOWN.put("minecraft:spruce_fence", 0xFF6B5037);
        KNOWN.put("minecraft:birch_fence", 0xFFD8C89A);
        KNOWN.put("minecraft:iron_bars", 0xFFB0B0B0);
        KNOWN.put("minecraft:iron_block", 0xFFD8D8D8);
        KNOWN.put("minecraft:stone_bricks", 0xFF7A7A7A);
        KNOWN.put("minecraft:mossy_cobblestone", 0xFF6E7A5E);
        KNOWN.put("minecraft:copper_block", 0xFFE08A5A);
        KNOWN.put("minecraft:weathered_copper", 0xFF8FA08A);
        KNOWN.put("minecraft:lightning_rod", 0xFFE8C060);
        KNOWN.put("minecraft:chain", 0xFF8A8A8A);
        KNOWN.put("minecraft:iron_chain", 0xFF8A8A8A);
        KNOWN.put("minecraft:vine", 0xFF4A7A3A);
        KNOWN.put("minecraft:light_blue_stained_glass", 0xFF80D8FF);
        KNOWN.put("minecraft:glowstone", 0xFFFFE082);
        KNOWN.put("minecraft:lantern", 0xFFE8C060);
        KNOWN.put("minecraft:blackstone", 0xFF2A2A2A);
        KNOWN.put("minecraft:deepslate_bricks", 0xFF4A4F55);
        KNOWN.put("minecraft:polished_blackstone", 0xFF3A3A3A);
        KNOWN.put("minecraft:oak_slab", 0xFFA0826D);
        KNOWN.put("minecraft:dark_oak_slab", 0xFF4A3728);
        KNOWN.put("minecraft:birch_slab", 0xFFD8C89A);
        KNOWN.put("minecraft:spruce_slab", 0xFF6B5037);
        KNOWN.put("minecraft:mossy_cobblestone_slab", 0xFF6E7A5E);
        KNOWN.put("minecraft:smooth_stone_slab", 0xFF9E9E9E);
        KNOWN.put("minecraft:gold_block", 0xFFFFD54F);
        KNOWN.put("minecraft:cut_copper", 0xFFE08A5A);
        KNOWN.put("minecraft:oxidized_copper", 0xFF6FA08A);
        KNOWN.put("minecraft:orange_terracotta", 0xFFA45729);
        KNOWN.put("minecraft:sea_lantern", 0xFFB8E8F0);
        KNOWN.put("minecraft:soul_lantern", 0xFF5EC8D8);
        KNOWN.put("minecraft:cobweb", 0xFFE8E8E8);
        KNOWN.put("minecraft:quartz_block", 0xFFECEFF1);
        KNOWN.put("minecraft:iron_trapdoor", 0xFFB0B0B0);
        KNOWN.put("minecraft:amethyst_cluster", 0xFFCE93D8);
        KNOWN.put("minecraft:white_wool", 0xFFE9ECEC);
        KNOWN.put("minecraft:light_gray_wool", 0xFF8E8E86);
        KNOWN.put("minecraft:gray_wool", 0xFF474F4D);
        KNOWN.put("minecraft:black_wool", 0xFF141519);
        KNOWN.put("minecraft:brown_wool", 0xFF7C5328);
        KNOWN.put("minecraft:red_wool", 0xFFA02722);
        KNOWN.put("minecraft:orange_wool", 0xFFF07613);
        KNOWN.put("minecraft:yellow_wool", 0xFFF8C627);
        KNOWN.put("minecraft:lime_wool", 0xFF70B919);
        KNOWN.put("minecraft:green_wool", 0xFF546D1B);
        KNOWN.put("minecraft:cyan_wool", 0xFF169C9C);
        KNOWN.put("minecraft:light_blue_wool", 0xFF3AB3DA);
        KNOWN.put("minecraft:blue_wool", 0xFF35399D);
        KNOWN.put("minecraft:purple_wool", 0xFF7E3DB5);
        KNOWN.put("minecraft:magenta_wool", 0xFFC74EBD);
        KNOWN.put("minecraft:pink_wool", 0xFFF38BAA);
        KNOWN.put("minecraft:white_concrete", 0xFFCFD5D6);
        KNOWN.put("minecraft:light_gray_concrete", 0xFF7D7D73);
        KNOWN.put("minecraft:gray_concrete", 0xFF36393D);
        KNOWN.put("minecraft:black_concrete", 0xFF080A0F);
        KNOWN.put("minecraft:brown_concrete", 0xFF603B1F);
        KNOWN.put("minecraft:red_concrete", 0xFF8E2121);
        KNOWN.put("minecraft:orange_concrete", 0xFFE06101);
        KNOWN.put("minecraft:yellow_concrete", 0xFFF1AF15);
        KNOWN.put("minecraft:lime_concrete", 0xFF5EA818);
        KNOWN.put("minecraft:green_concrete", 0xFF495B24);
        KNOWN.put("minecraft:cyan_concrete", 0xFF157788);
        KNOWN.put("minecraft:light_blue_concrete", 0xFF2389C6);
        KNOWN.put("minecraft:blue_concrete", 0xFF2C2E8F);
        KNOWN.put("minecraft:purple_concrete", 0xFF641F9C);
        KNOWN.put("minecraft:magenta_concrete", 0xFFA9309F);
        KNOWN.put("minecraft:pink_concrete", 0xFFD5658E);
        KNOWN.put("minecraft:terracotta", 0xFF985E45);
        KNOWN.put("minecraft:white_terracotta", 0xFFD1B2A1);
        KNOWN.put("minecraft:light_gray_terracotta", 0xFF876A61);
        KNOWN.put("minecraft:gray_terracotta", 0xFF392A23);
        KNOWN.put("minecraft:black_terracotta", 0xFF251610);
        KNOWN.put("minecraft:brown_terracotta", 0xFF4D3324);
        KNOWN.put("minecraft:red_terracotta", 0xFF8F3D2E);
        KNOWN.put("minecraft:yellow_terracotta", 0xFFBA8523);
        KNOWN.put("minecraft:lime_terracotta", 0xFF677534);
        KNOWN.put("minecraft:green_terracotta", 0xFF4C532A);
        KNOWN.put("minecraft:cyan_terracotta", 0xFF565B5B);
        KNOWN.put("minecraft:light_blue_terracotta", 0xFF716C89);
        KNOWN.put("minecraft:blue_terracotta", 0xFF4A3B5B);
        KNOWN.put("minecraft:purple_terracotta", 0xFF764656);
        KNOWN.put("minecraft:magenta_terracotta", 0xFF95586C);
        KNOWN.put("minecraft:pink_terracotta", 0xFFA14E4E);
        KNOWN.put("minecraft:oak_planks", 0xFFA2824E);
        KNOWN.put("minecraft:birch_planks", 0xFFC0AF79);
        KNOWN.put("minecraft:jungle_planks", 0xFFA07350);
        KNOWN.put("minecraft:acacia_planks", 0xFFA85A32);
        KNOWN.put("minecraft:cherry_planks", 0xFFE2B2AC);
        KNOWN.put("minecraft:mangrove_planks", 0xFF753630);
        KNOWN.put("minecraft:bamboo_planks", 0xFFC1AD50);
        KNOWN.put("minecraft:sandstone", 0xFFD8CB9B);
        KNOWN.put("minecraft:smooth_sandstone", 0xFFDFD6AA);
        KNOWN.put("minecraft:red_sandstone", 0xFFA95821);
        KNOWN.put("minecraft:bricks", 0xFF966153);
        KNOWN.put("minecraft:mud_bricks", 0xFF89674F);
        KNOWN.put("minecraft:packed_mud", 0xFF8E6A4F);
        KNOWN.put("minecraft:prismarine", 0xFF639C97);
        KNOWN.put("minecraft:prismarine_bricks", 0xFF63AB9E);
        KNOWN.put("minecraft:dark_prismarine", 0xFF335B4B);
        KNOWN.put("minecraft:calcite", 0xFFDFE0DC);
        KNOWN.put("minecraft:tuff", 0xFF6C6D66);
        KNOWN.put("minecraft:andesite", 0xFF888888);
        KNOWN.put("minecraft:diorite", 0xFFBCBCBC);
        KNOWN.put("minecraft:granite", 0xFF956755);
        KNOWN.put("minecraft:moss_block", 0xFF596D2D);

        // 路灯常用材质（RoadLampStyle.Material 及变体）
        KNOWN.put("minecraft:deepslate", 0xFF4A4A4F);
        KNOWN.put("minecraft:polished_deepslate", 0xFF48494E);
        KNOWN.put("minecraft:chiseled_deepslate", 0xFF45464B);
        KNOWN.put("minecraft:polished_deepslate_wall", 0xFF48494E);
        KNOWN.put("minecraft:polished_deepslate_slab", 0xFF48494E);
        KNOWN.put("minecraft:smooth_stone", 0xFFA0A0A0);
        KNOWN.put("minecraft:stone_brick_wall", 0xFF7A7A7A);
        KNOWN.put("minecraft:stone_brick_slab", 0xFF7A7A7A);
        KNOWN.put("minecraft:chiseled_stone_bricks", 0xFF7A7A7A);
        KNOWN.put("minecraft:stripped_spruce_wood", 0xFF69553A);
        KNOWN.put("minecraft:spruce_planks", 0xFF6B5037);
        KNOWN.put("minecraft:dark_oak_planks", 0xFF4A3728);
        KNOWN.put("minecraft:waxed_cut_copper", 0xFFE08A5A);
        KNOWN.put("minecraft:waxed_chiseled_copper", 0xFFD98455);
        KNOWN.put("minecraft:waxed_cut_copper_slab", 0xFFE08A5A);
        KNOWN.put("minecraft:copper_lantern", 0xFFE09A50);
        KNOWN.put("minecraft:exposed_copper_lantern", 0xFFC09070);
        KNOWN.put("minecraft:weathered_copper_lantern", 0xFF8FA08A);
        KNOWN.put("minecraft:oxidized_copper_lantern", 0xFF6FA08A);
        KNOWN.put("minecraft:shroomlight", 0xFFE8A050);
        KNOWN.put("minecraft:ochre_froglight", 0xFFF0D878);
        KNOWN.put("minecraft:verdant_froglight", 0xFFA8E070);
        KNOWN.put("minecraft:pearlescent_froglight", 0xFFE8B0D0);
        KNOWN.put("minecraft:redstone_lamp", 0xFFA88860);
        KNOWN.put("minecraft:end_rod", 0xFFE8E0D0);
        KNOWN.put("minecraft:torch", 0xFFE8A040);
        KNOWN.put("minecraft:soul_torch", 0xFF5EC8D8);
        KNOWN.put("minecraft:campfire", 0xFFE07030);
        KNOWN.put("minecraft:soul_campfire", 0xFF40C0D0);
    }

    private BlockColorRegistry() {
    }

    public static int colorFor(String blockId) {
        if (blockId == null || blockId.isBlank()) {
            return 0xFF808080;
        }
        String resolved = BlockAliasResolver.resolveBlockId(BlockSpec.parse(blockId).blockId());
        Integer known = KNOWN.get(resolved);
        if (known != null) {
            return known;
        }
        Integer fromMap = mapColorArgb(resolved);
        if (fromMap != null) {
            return fromMap;
        }
        return hashColor(blockId);
    }

    /** 已知手调色是否覆盖该 id（不含 MapColor / 哈希回退）。 */
    public static boolean hasExplicitColor(String blockId) {
        if (blockId == null || blockId.isBlank()) {
            return false;
        }
        String resolved = BlockAliasResolver.resolveBlockId(BlockSpec.parse(blockId).blockId());
        return KNOWN.containsKey(resolved);
    }

    /**
     * 客户端 registry 可用时取方块默认 MapColor；单测/无 bootstrap 时返回 null。
     */
    static Integer mapColorArgb(String resolvedBlockId) {
        try {
            Identifier id = Identifier.of(resolvedBlockId);
            if (!Registries.BLOCK.containsId(id)) {
                return null;
            }
            MapColor mapColor = Registries.BLOCK.get(id).getDefaultMapColor();
            if (mapColor == null || mapColor == MapColor.CLEAR) {
                return null;
            }
            // MapColor.color 为 0xRRGGBB。
            return 0xFF000000 | (mapColor.color & 0xFFFFFF);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int hashColor(String blockId) {
        int hash = blockId.hashCode();
        int r = 80 + (hash & 0x7F);
        int g = 80 + ((hash >> 8) & 0x7F);
        int b = 80 + ((hash >> 16) & 0x7F);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** 图片图案自动匹配使用的已知方块目录。 */
    public static List<String> knownBlockIds() {
        return List.copyOf(KNOWN.keySet());
    }

    /** 适合地面铺装自动匹配的完整方块材质，不包含附件、台阶和透明装饰方块。 */
    public static List<String> pavingSafeBlockIds() {
        return List.of(
            "minecraft:iron_block",
            "minecraft:stone_bricks",
            "minecraft:mossy_cobblestone",
            "minecraft:copper_block",
            "minecraft:weathered_copper",
            "minecraft:blackstone",
            "minecraft:deepslate_bricks",
            "minecraft:polished_blackstone",
            "minecraft:gold_block",
            "minecraft:cut_copper",
            "minecraft:oxidized_copper",
            "minecraft:orange_terracotta",
            "minecraft:quartz_block",
            "minecraft:white_wool",
            "minecraft:light_gray_wool",
            "minecraft:gray_wool",
            "minecraft:black_wool",
            "minecraft:brown_wool",
            "minecraft:red_wool",
            "minecraft:orange_wool",
            "minecraft:yellow_wool",
            "minecraft:lime_wool",
            "minecraft:green_wool",
            "minecraft:cyan_wool",
            "minecraft:light_blue_wool",
            "minecraft:blue_wool",
            "minecraft:purple_wool",
            "minecraft:magenta_wool",
            "minecraft:pink_wool",
            "minecraft:white_concrete",
            "minecraft:light_gray_concrete",
            "minecraft:gray_concrete",
            "minecraft:black_concrete",
            "minecraft:brown_concrete",
            "minecraft:red_concrete",
            "minecraft:orange_concrete",
            "minecraft:yellow_concrete",
            "minecraft:lime_concrete",
            "minecraft:green_concrete",
            "minecraft:cyan_concrete",
            "minecraft:light_blue_concrete",
            "minecraft:blue_concrete",
            "minecraft:purple_concrete",
            "minecraft:magenta_concrete",
            "minecraft:pink_concrete",
            "minecraft:terracotta",
            "minecraft:white_terracotta",
            "minecraft:light_gray_terracotta",
            "minecraft:gray_terracotta",
            "minecraft:black_terracotta",
            "minecraft:brown_terracotta",
            "minecraft:red_terracotta",
            "minecraft:yellow_terracotta",
            "minecraft:lime_terracotta",
            "minecraft:green_terracotta",
            "minecraft:cyan_terracotta",
            "minecraft:light_blue_terracotta",
            "minecraft:blue_terracotta",
            "minecraft:purple_terracotta",
            "minecraft:magenta_terracotta",
            "minecraft:pink_terracotta",
            "minecraft:oak_planks",
            "minecraft:spruce_planks",
            "minecraft:birch_planks",
            "minecraft:jungle_planks",
            "minecraft:acacia_planks",
            "minecraft:dark_oak_planks",
            "minecraft:cherry_planks",
            "minecraft:mangrove_planks",
            "minecraft:bamboo_planks",
            "minecraft:sandstone",
            "minecraft:smooth_sandstone",
            "minecraft:red_sandstone",
            "minecraft:bricks",
            "minecraft:mud_bricks",
            "minecraft:packed_mud",
            "minecraft:prismarine",
            "minecraft:prismarine_bricks",
            "minecraft:dark_prismarine",
            "minecraft:calcite",
            "minecraft:tuff",
            "minecraft:andesite",
            "minecraft:diorite",
            "minecraft:granite",
            "minecraft:moss_block",
            "minecraft:smooth_stone",
            "minecraft:polished_deepslate");
    }

    /** 按材质类别筛选铺装色板，用于图片转方块快速选色系。 */
    public static List<String> pavingPaletteByCategory(String category) {
        if (category == null || category.equalsIgnoreCase("all")) {
            return pavingSafeBlockIds();
        }
        List<String> all = pavingSafeBlockIds();
        List<String> out = new java.util.ArrayList<>();
        for (String id : all) {
            boolean match = switch (category.toLowerCase(java.util.Locale.ROOT)) {
                case "concrete" -> id.endsWith("_concrete");
                case "terracotta" -> id.endsWith("terracotta");
                case "wool" -> id.endsWith("_wool");
                case "wood" -> id.endsWith("_planks");
                case "stone" -> !id.endsWith("_concrete") && !id.endsWith("terracotta")
                    && !id.endsWith("_wool") && !id.endsWith("_planks");
                default -> true;
            };
            if (match) {
                out.add(id);
            }
        }
        return out.isEmpty() ? all : List.copyOf(out);
    }
}
