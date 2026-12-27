package com.plot.plugin.road.lamp;

import com.plot.core.block.BlockSpec;
import com.plot.core.block.BlockStateValidator;
import com.plot.plugin.road.pipeline.construction.RoadConstructionMaterialPolicy;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.FallingBlock;
import net.minecraft.block.LadderBlock;
import net.minecraft.block.SlabBlock;
import net.minecraft.block.VineBlock;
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
        "minecraft:activator_rail",
        "minecraft:ladder",
        "minecraft:vine",
        "minecraft:tnt",
        "minecraft:respawn_anchor",
        "minecraft:sculk_catalyst",
        "minecraft:magma_block");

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
        if (looksNonStructural(id) || looksAttachmentDependent(id)) {
            return false;
        }
        try {
            if (!registryAvailable()) {
                return BlockStateValidator.isValid(BlockSpec.of(id)) && isStructurallyPlausible(id);
            }
            return isAllowedWithRegistry(id, slot);
        } catch (Throwable ignored) {
            return BlockStateValidator.isValid(BlockSpec.of(id)) && isStructurallyPlausible(id);
        }
    }

    public static String sanitize(String blockId, Slot slot, String fallback) {
        return isAllowed(blockId, slot) ? normalize(blockId) : fallback;
    }

    private static boolean isAllowedSlab(String id) {
        if (STATIC_DENY.contains(id) || RoadConstructionMaterialPolicy.isGravityUnsafe(id)
                || looksNonStructural(id) || looksAttachmentDependent(id)) {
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
        if (block instanceof FallingBlock || state.hasBlockEntity()) {
            return false;
        }
        if (isAttachmentDependent(block) || looksAttachmentDependent(id)) {
            return false;
        }
        if (isFenceLike(id) || isWallLike(id) || isGlassLike(id) || STRUCTURAL_GLOW.contains(id)) {
            return true;
        }
        // LFE03: stable full blocks only — no default-allow for non-opaque leftovers.
        return state.isOpaque();
    }

    /**
     * Registry-unavailable fallback: allow known structural families and common full blocks only.
     * Never default-allow arbitrary leftover ids (ladders, doors, etc.).
     */
    private static boolean isStructurallyPlausible(String id) {
        if (isFenceLike(id) || isWallLike(id) || isGlassLike(id) || STRUCTURAL_GLOW.contains(id)) {
            return true;
        }
        return looksStableFullBlock(id);
    }

    private static boolean looksStableFullBlock(String id) {
        if (id.contains("slab") || id.contains("stairs") || id.contains("pane")
                || id.contains("door") || id.contains("trapdoor") || id.contains("fence_gate")) {
            return false;
        }
        return id.contains("stone")
            || id.contains("brick")
            || id.contains("deepslate")
            || id.contains("planks")
            || id.contains("_wood")
            || id.contains("_log")
            || id.contains("copper")
            || id.contains("concrete")
            || id.contains("terracotta")
            || id.contains("prismarine")
            || id.contains("quartz")
            || id.contains("blackstone")
            || id.contains("basalt")
            || id.contains("nether")
            || id.contains("purpur")
            || id.contains("andesite")
            || id.contains("diorite")
            || id.contains("granite")
            || id.endsWith("_block")
            || id.equals("minecraft:obsidian")
            || id.equals("minecraft:crying_obsidian");
    }

    private static boolean registryAvailable() {
        try {
            return Registries.BLOCK.get(Identifier.of("minecraft:stone")) == Blocks.STONE;
        } catch (Throwable ignored) {
            return false;
        }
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
        return id.contains("glass") && !id.contains("pane");
    }

    private static boolean isAttachmentDependent(Block block) {
        return block instanceof LadderBlock || block instanceof VineBlock;
    }

    private static boolean looksAttachmentDependent(String id) {
        if (STRUCTURAL_GLOW.contains(id) || isGlassLike(id) || isFenceLike(id) || isWallLike(id)) {
            return false;
        }
        return id.contains("ladder")
            || id.contains("vine")
            || id.contains("lantern")
            || id.contains("chain")
            || id.contains("pointed_dripstone")
            || id.contains("hanging_roots")
            || id.contains("coral")
            || id.endsWith("_door")
            || id.endsWith("_trapdoor")
            || id.endsWith("_gate")
            || id.contains("fence_gate");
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
            || id.equals("minecraft:dragon_egg")
            || id.contains("infested_");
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
