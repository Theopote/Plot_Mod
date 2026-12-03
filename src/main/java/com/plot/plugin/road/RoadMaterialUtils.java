package com.plot.plugin.road;

import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 道路材质与方块 ID 的互转。
 */
public final class RoadMaterialUtils {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/RoadMaterial");

    public static final String DEFAULT_ROAD_BLOCK = "minecraft:white_concrete";
    public static final String DEFAULT_FALLBACK_BLOCK = "minecraft:stone";
    /** Stable fill/shoulder default (no gravity). */
    public static final String DEFAULT_SLOPE_FILL_BLOCK = "minecraft:coarse_dirt";

    /** 无 Minecraft bootstrap（纯单测/离线基准）时避免在热路径重复触发 ExceptionInInitializerError 与栈回溯。 */
    private static volatile boolean registryUnavailable = false;

    private RoadMaterialUtils() {
    }

    /**
     * 将存储值规范为 block ID。null/空白保持 null（表示沿用全局默认）。
     */
    public static String normalizeStoredMaterial(String material) {
        if (material == null || material.isBlank()) {
            return null;
        }
        if (looksLikeBlockId(material)) {
            return material;
        }
        return null;
    }

    /**
     * 解析为可用于生成的 block ID，无效时回退到默认石头。
     */
    public static String resolveBlockId(String material) {
        String normalized = normalizeStoredMaterial(material);
        return normalized != null ? normalized : DEFAULT_FALLBACK_BLOCK;
    }

    public static String getDisplayName(String material) {
        String blockId = resolveBlockId(material);
        if (registryUnavailable) {
            return blockId;
        }
        try {
            Block block = Registries.BLOCK.get(Identifier.of(blockId));
            String name = block.getName().getString();
            if (name != null && !name.isEmpty()) {
                return name;
            }
        } catch (Error e) {
            // Error 含 ExceptionInInitializerError / NoClassDefFoundError：无 Minecraft bootstrap 的单测路径。
            registryUnavailable = true;
            LOGGER.debug("材质显示名解析失败: {} ({})", blockId, e.toString());
        } catch (RuntimeException e) {
            LOGGER.debug("材质显示名解析失败: {} ({})", blockId, e.toString());
        }
        return blockId;
    }

    public static Block resolveBlock(String material) {
        String blockId = normalizeStoredMaterial(material);
        if (blockId == null) {
            blockId = DEFAULT_ROAD_BLOCK;
        }
        if (registryUnavailable) {
            return Blocks.STONE;
        }
        try {
            Block block = Registries.BLOCK.get(Identifier.of(blockId));
            if (block != null && block != Blocks.AIR) {
                return block;
            }
        } catch (Error e) {
            registryUnavailable = true;
            LOGGER.debug("材质方块解析失败: {} ({})", blockId, e.toString());
        } catch (RuntimeException e) {
            LOGGER.debug("材质方块解析失败: {} ({})", blockId, e.toString());
        }
        return Blocks.STONE;
    }

    private static boolean looksLikeBlockId(String blockId) {
        if (blockId == null || blockId.isBlank()) {
            return false;
        }
        int colon = blockId.indexOf(':');
        return colon > 0 && colon < blockId.length() - 1;
    }

    private static boolean isRegisteredBlock(String blockId) {
        if (!looksLikeBlockId(blockId)) {
            return false;
        }
        try {
            return Registries.BLOCK.containsId(Identifier.of(blockId));
        } catch (RuntimeException | Error e) {
            // ExceptionInInitializerError 继承 Error 而非 LinkageError；无 bootstrap 时必须吞掉。
            LOGGER.debug("材质注册检查失败: {} ({})", blockId, e.toString());
            return false;
        }
    }
}
