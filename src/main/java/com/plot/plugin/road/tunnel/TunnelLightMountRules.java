package com.plot.plugin.road.tunnel;

import com.plot.core.block.BlockSpec;
import net.minecraft.util.math.BlockPos;

import java.util.Locale;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/**
 * Shared mounting rules for tunnel lights across generation ({@code TunnelStructureGenerator})
 * and final voxel validation / cleanup ({@code TunnelFinalVoxelValidator}).
 * <p>
 * Parses materials via {@link BlockSpec} so BlockState properties such as
 * {@code minecraft:lantern[hanging=true]} or {@code minecraft:wall_torch[facing=east]}
 * are checked against their actual support direction rather than falling back to 6-neighbor checks.
 */
public final class TunnelLightMountRules {
    private TunnelLightMountRules() {
    }

    public static boolean isLantern(String blockIdOrSpec) {
        if (blockIdOrSpec == null || blockIdOrSpec.isBlank()) {
            return false;
        }
        return isLanternId(BlockSpec.parse(blockIdOrSpec).blockId().toLowerCase(Locale.ROOT));
    }

    public static boolean isWallAttached(String blockIdOrSpec) {
        if (blockIdOrSpec == null || blockIdOrSpec.isBlank()) {
            return false;
        }
        return isWallAttachedId(BlockSpec.parse(blockIdOrSpec).blockId().toLowerCase(Locale.ROOT));
    }

    /**
     * TFB04: resolve explicit BlockState properties for lanterns (hanging=true/false) and
     * wall torches (facing=north/south/east/west) from the actual world-space solid mounts,
     * so placed blocks satisfy Minecraft {@code canPlaceAt} without relying on default states.
     * Returns {@code null} when a wall-attached or lantern fixture has no matching world mount.
     */
    public static String resolvePlacedLightMaterial(
            String blockIdOrSpec,
            BlockPos pos,
            Predicate<BlockPos> isSolidMount) {
        if (blockIdOrSpec == null || blockIdOrSpec.isBlank() || pos == null || isSolidMount == null) {
            return blockIdOrSpec;
        }
        BlockSpec spec = BlockSpec.parse(blockIdOrSpec);
        String id = spec.blockId().toLowerCase(Locale.ROOT);
        if (isLanternId(id)) {
            String hanging = spec.property("hanging");
            if (hanging != null && !hanging.isBlank()) {
                return hasValidWorldMount(blockIdOrSpec, pos, isSolidMount) ? blockIdOrSpec : null;
            }
            if (isSolidMount.test(pos.up())) {
                return id + "[hanging=true]";
            }
            if (isSolidMount.test(pos.down())) {
                return id + "[hanging=false]";
            }
            return null;
        }
        if (isWallAttachedId(id)) {
            String facing = spec.property("facing");
            if (facing != null && !facing.isBlank()) {
                return hasValidWorldMount(blockIdOrSpec, pos, isSolidMount) ? blockIdOrSpec : null;
            }
            if (isSolidMount.test(pos.south())) {
                return id + "[facing=north]";
            }
            if (isSolidMount.test(pos.north())) {
                return id + "[facing=south]";
            }
            if (isSolidMount.test(pos.west())) {
                return id + "[facing=east]";
            }
            if (isSolidMount.test(pos.east())) {
                return id + "[facing=west]";
            }
            return null;
        }
        return blockIdOrSpec;
    }

    private static boolean isLanternId(String id) {
        if (id.equals("minecraft:lantern") || id.equals("minecraft:soul_lantern")) {
            return true;
        }
        return id.endsWith("_lantern")
            && !id.equals("minecraft:sea_lantern")
            && !id.equals("minecraft:jack_o_lantern");
    }

    private static boolean isFloorAttachedId(String id) {
        return id.equals("minecraft:torch")
            || id.equals("minecraft:soul_torch")
            || id.equals("minecraft:redstone_torch")
            || id.equals("minecraft:candle")
            || id.endsWith("_candle");
    }

    private static boolean isWallAttachedId(String id) {
        return id.equals("minecraft:wall_torch")
            || id.equals("minecraft:soul_wall_torch")
            || id.equals("minecraft:redstone_wall_torch");
    }

    /**
     * World-space support check used by final validation and post-merge light sanitization.
     */
    public static boolean hasValidWorldMount(
            String blockIdOrSpec,
            BlockPos pos,
            Predicate<BlockPos> isSolidMount) {
        if (blockIdOrSpec == null || blockIdOrSpec.isBlank() || pos == null || isSolidMount == null) {
            return false;
        }
        BlockSpec spec = BlockSpec.parse(blockIdOrSpec);
        String id = spec.blockId().toLowerCase(Locale.ROOT);
        if (isLanternId(id)) {
            String hanging = spec.property("hanging");
            if ("true".equalsIgnoreCase(hanging)) {
                return isSolidMount.test(pos.up());
            }
            if ("false".equalsIgnoreCase(hanging)) {
                return isSolidMount.test(pos.down());
            }
            return isSolidMount.test(pos.up()) || isSolidMount.test(pos.down());
        }
        if (isFloorAttachedId(id)) {
            return isSolidMount.test(pos.down());
        }
        if (isWallAttachedId(id)) {
            String facing = spec.property("facing");
            if (facing != null && !facing.isBlank()) {
                return switch (facing.toLowerCase(Locale.ROOT)) {
                    case "north" -> isSolidMount.test(pos.south());
                    case "south" -> isSolidMount.test(pos.north());
                    case "east" -> isSolidMount.test(pos.west());
                    case "west" -> isSolidMount.test(pos.east());
                    default -> false;
                };
            }
            return isSolidMount.test(pos.north())
                || isSolidMount.test(pos.south())
                || isSolidMount.test(pos.east())
                || isSolidMount.test(pos.west());
        }
        // Full luminous blocks (sea_lantern, glowstone, froglight, redstone_lamp, etc.):
        // any of the 6 cardinal solid neighbors anchors the fixture.
        return isSolidMount.test(pos.east())
            || isSolidMount.test(pos.west())
            || isSolidMount.test(pos.up())
            || isSolidMount.test(pos.down())
            || isSolidMount.test(pos.south())
            || isSolidMount.test(pos.north());
    }

    /**
     * Cross-section generation check matching {@link #hasValidWorldMount} so generation does not
     * emit lanterns or attached lights that final validation would reject as floating.
     */
    public static boolean hasValidCrossSectionMount(
            String blockIdOrSpec,
            TunnelLightMount mount,
            int lateral,
            int y,
            BiPredicate<Integer, Integer> hasLiningAt) {
        if (hasLiningAt == null) {
            return false;
        }
        TunnelLightMount resolvedMount = mount != null ? mount : TunnelLightMount.PROTRUDING;
        BlockSpec spec = blockIdOrSpec != null && !blockIdOrSpec.isBlank()
            ? BlockSpec.parse(blockIdOrSpec)
            : null;
        String id = spec != null ? spec.blockId().toLowerCase(Locale.ROOT) : "";

        if (isLanternId(id)) {
            if (resolvedMount == TunnelLightMount.EMBEDDED && !hasLiningAt.test(lateral, y)) {
                return false;
            }
            String hanging = null;
            if (spec != null) {
                hanging = spec.property("hanging");
            }
            if ("true".equalsIgnoreCase(hanging)) {
                return hasLiningAt.test(lateral, y + 1);
            }
            if ("false".equalsIgnoreCase(hanging)) {
                return hasLiningAt.test(lateral, y - 1);
            }
            return hasLiningAt.test(lateral, y + 1) || hasLiningAt.test(lateral, y - 1);
        }
        if (isFloorAttachedId(id)) {
            if (resolvedMount == TunnelLightMount.EMBEDDED && !hasLiningAt.test(lateral, y)) {
                return false;
            }
            return hasLiningAt.test(lateral, y - 1);
        }
        if (isWallAttachedId(id)) {
            if (resolvedMount == TunnelLightMount.EMBEDDED && !hasLiningAt.test(lateral, y)) {
                return false;
            }
            return hasLiningAt.test(lateral + 1, y) || hasLiningAt.test(lateral - 1, y);
        }
        if (resolvedMount == TunnelLightMount.EMBEDDED) {
            return hasLiningAt.test(lateral, y);
        }
        return hasLiningAt.test(lateral + 1, y)
            || hasLiningAt.test(lateral - 1, y)
            || hasLiningAt.test(lateral, y + 1)
            || hasLiningAt.test(lateral, y - 1);
    }
}
