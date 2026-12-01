package com.plot.plugin.road.lamp;

import com.plot.core.block.BlockSpec;
import com.plot.core.block.BlockStateValidator;
import com.plot.plugin.road.pipeline.construction.RoadConstructionMaterialPolicy;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.FallingBlock;
import net.minecraft.block.SlabBlock;
import net.minecraft.registry.Registries;
import net.minecraft.state.property.Properties;
import net.minecraft.util.Identifier;

import java.util.Locale;
import java.util.Set;

/**
 * Slot-aware structural material checks for lamp poles/arms/trim/slabs.
 * Prefers Minecraft registry/type rules over an unbounded string deny-list.
 */
public final class RoadLampMaterialSafety {
    public enum Slot { POLE, BEAM, TRIM, SLAB }

    /** Static fallbacks when the block registry is unavailable (unit tests without bootstrap). */
    private static final Set<String> STATIC_DENY = Set.of(
        "minecraft:air",
        "minecraft:cave_air",
        "minecraft:void_air",
        "minecraft:water",
        "minecraft:lava",
        "minecraft:bubble_column",
        "minecraft:fire",
        "minecraft:soul_fire",
        "minecraft:torch",
        "minecraft:wall_torch",
        "minecraft:soul_torch",
        "minecraft:soul_wall_torch",
        "minecraft:redstone_torch",
        "minecraft:redstone_wall_torch",
        "minecraft:anvil",
        "minecraft:chipped_anvil",
        "minecraft:damaged_anvil",
        "minecraft:dragon_egg",
        "minecraft:scaffolding",
        "minecraft:powder_snow",
        "minecraft:rail",
        "minecraft:powered_rail",
        "minecraft:detector_rail",
        "minecraft:activator_rail");

    private static final Set<String> STRUCTURAL_GLOW = Set.of(
        "minecraft:sea_lantern",
        "minecraft:glowstone",
        "minecraft:shroomlight",
        "minecraft:ochre_froglight",
        "minecraft:verdant_froglight",
        "minecraft:pearlescent_froglight",
        "minecraft:jack_o_lantern",
        "minecraft:redstone_lamp");

    private RoadLampMaterialSafety() {
    }

    public static boolean isAllowed(String blockId, Slot slot) {
        if (blockId == null || blockId.isBlank()) {
            return false;
        }
        String id = normalize(blockId);
        if (slot == Slot.SLAB) {
            return isAllowedSlab(id);
        }
        if (STATIC_DENY.contains(id) || RoadConstructionMaterialPolicy.isGravityUnsafe(id)) {
            return false;
        }
        if (looksNonStructural(id)) {
            return false;
        }
        try {
            return isAllowedWithRegistry(id, slot);
        } catch (Throwable ignored) {
            return BlockStateValidator.isValid(BlockSpec.of(id)) && isStructurallyPlausible(id, slot);
        }
    }

    public static String sanitize(String blockId, Slot slot, String fallback) {
        return isAllowed(blockId, slot) ? blockId : fallback;
    }

    private static boolean isAllowedSlab(String id) {
        if (STATIC_DENY.contains(id) || RoadConstructionMaterialPolicy.isGravityUnsafe(id)
                || looksNonStructural(id)) {
            return false;
        }
        String top = id + "[type=top]";
        String bottom = id + "[type=bottom]";
        if (!BlockStateValidator.isValid(BlockSpec.parse(top))
                || !BlockStateValidator.isValid(BlockSpec.parse(bottom))) {
            return false;
        }
        try {
            Block block = resolveBlock(id);
            if (block == null || block == Blocks.AIR) {
                return false;
            }
            BlockState state = block.getDefaultState();
            if (block instanceof SlabBlock || state.contains(Properties.SLAB_TYPE)) {
                return true;
            }
            // Registry present but not a slab type.
            return false;
        } catch (Throwable ignored) {
            return id.contains("slab");
        }
    }

    private static boolean isAllowedWithRegistry(String id, Slot slot) {
        Block block = resolveBlock(id);
        if (block == null || block == Blocks.AIR || block == Blocks.CAVE_AIR || block == Blocks.VOID_AIR) {
            return false;
        }
        BlockState state = block.getDefaultState();
        if (state.isAir() || !state.getFluidState().isEmpty()) {
            return false;
        }
        if (block instanceof FallingBlock) {
            return false;
        }
        if (isFenceLike(id) || isWallLike(id) || isGlassLike(id) || STRUCTURAL_GLOW.contains(id)) {
            return true;
        }
        if (slot == Slot.TRIM) {
            // Decorative full-ish blocks only — rails/plants already denied above.
            return state.isOpaque() || isStructurallyPlausible(id, slot);
        }
        // Pole/beam: opaque solids, or other stable structural blocks (not render-opacity alone).
        return state.isOpaque() || isStructurallyPlausible(id, slot);
    }

    private static boolean isStructurallyPlausible(String id, Slot slot) {
        if (isFenceLike(id) || isWallLike(id) || isGlassLike(id) || STRUCTURAL_GLOW.contains(id)) {
            return true;
        }
        if (slot == Slot.TRIM) {
            return !id.contains("rail");
        }
        // Without registry: allow common solid construction ids; reject attachment fluff.
        return !looksNonStructural(id) && !id.contains("rail");
    }

    private static boolean isFenceLike(String id) {
        return (id.contains("fence") && !id.contains("gate"))
            || id.endsWith("_bars")
            || id.equals("minecraft:iron_bars");
    }

    private static boolean isWallLike(String id) {
        return id.endsWith("_wall");
    }

    private static boolean isGlassLike(String id) {
        return id.contains("glass");
    }

    private static boolean looksNonStructural(String id) {
        return id.contains("torch")
            || id.contains("carpet")
            || id.contains("banner")
            || id.contains("sign")
            || id.contains("button")
            || id.contains("pressure_plate")
            || id.contains("sapling")
            || id.contains("flower")
            || id.contains("mushroom")
            || id.contains("candle")
            || id.contains("rail")
            || id.equals("minecraft:anvil")
            || id.endsWith("_anvil")
            || id.equals("minecraft:dragon_egg");
    }

    private static Block resolveBlock(String blockId) {
        Identifier identifier = Identifier.of(blockId);
        Block block = Registries.BLOCK.get(identifier);
        if (block == Blocks.AIR && !"minecraft:air".equals(blockId)) {
            return null;
        }
        return block;
    }

    private static String normalize(String blockId) {
        String trimmed = blockId.strip().toLowerCase(Locale.ROOT);
        int bracket = trimmed.indexOf('[');
        if (bracket >= 0) {
            trimmed = trimmed.substring(0, bracket).strip();
        }
        if (!trimmed.contains(":")) {
            trimmed = "minecraft:" + trimmed;
        }
        return trimmed;
    }
}
