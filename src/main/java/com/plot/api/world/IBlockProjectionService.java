package com.plot.api.world;

import net.minecraft.util.math.BlockPos;

/**
 * 世界方块读写与投影就绪检查（无 MinecraftClient 类型暴露）。
 */
public interface IBlockProjectionService {
    PlacementReadiness checkWorldModificationReadiness();

    default boolean canPlaceAt(BlockPos pos) { return false; }

    String getBlockIdAt(BlockPos pos);

    /**
     * BGE02: 预览期光栅化撤销基线占位查询。
     * <ul>
     *   <li>同步/真实世界路径默认委托 {@link #getBlockIdAt(BlockPos)} 保持原行为；</li>
     *   <li>后台纯内存预览路径可覆写本方法返回未采集占位（{@code "minecraft:air"}），
     *       同时让 {@link #getBlockIdAt(BlockPos)} 严格 fail-closed 抛异常，
     *       防止真实方块查询误将未知方块当作空气。</li>
     * </ul>
     */
    default String getPreviewUndoPlaceholderBlockIdAt(BlockPos pos) {
        return getBlockIdAt(pos);
    }

    /** 含 BlockState 的 /setblock 参数字符串，供施工撤销还原原始方块。 */
    default String getSetBlockArgumentAt(BlockPos pos) {
        return getBlockIdAt(pos);
    }

    boolean setBlockAt(BlockPos pos, String blockId);
}
