package com.plot.core.terrain;

import com.plot.api.geometry.Vec2d;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.OptionalInt;

/**
 * 地形标高与方块采样（与 Minecraft World 解耦，供道路 / 电力线路等插件共用）。
 * <p>
 * 中立核心接口：插件不得再互相引用对方包内的采样类型。
 */
public interface TerrainSampler {

    int DEFAULT_SEA_LEVEL = EngineeringTerrainService.DEFAULT_GROUND_ELEVATION;
    int DEFAULT_WORLD_BOTTOM_Y = -64;
    int DEFAULT_WORLD_TOP_EXCLUSIVE_Y = 320;

    /** Minecraft 维度下界（inclusive）。 */
    default int worldBottomY() {
        return DEFAULT_WORLD_BOTTOM_Y;
    }

    /** Minecraft 维度上界（exclusive）。 */
    default int worldTopExclusiveY() {
        return DEFAULT_WORLD_TOP_EXCLUSIVE_Y;
    }

    /**
     * IGB05: 增量生成缓存的地形可信身份。
     * <p>
     * 返回非空稳定身份表示采样器为不可变或受严格版本保护的可信地形（如固定测试地形、完整不可变快照）；
     * 默认返回 {@code null}（实时世界或无法证明地下/边坡/桥墩未变更时，增量缓存保守 fail-closed）。
     */
    default String incrementalCacheTerrainIdentity() {
        return null;
    }

    /**
     * 平面坐标处的地表高度（工程坐标系）。
     */
    int sampleSurfaceY(Vec2d planPoint);

    /**
     * 地表暴露水体顶面 Y；无水上覆盖时为空（不含洞穴/地下水）。
     */
    default OptionalInt findExposedWaterSurface(Vec2d planPoint) {
        return OptionalInt.empty();
    }

    /**
     * 世界方块坐标处是否为实心方块（非空气）。
     * <p>
     * 道路/土方语义：仅 {@link EngineeringTerrainService#isSolidEngineeringBlock} 等工程自然地体。
     */
    boolean isSolidBlock(int worldX, int y, int worldZ);

    /**
     * 导线净空检测：该位置是否为阻挡导线的实心体（含树木、人工构筑等，不含空气与流体）。
     */
    default boolean isWireObstruction(int worldX, int y, int worldZ) {
        return isSolidBlock(worldX, y, worldZ);
    }

    /** Highest block that may need inspection/clearing; defaults to the engineering surface. */
    default int sampleColumnTopY(Vec2d planPoint) {
        return sampleSurfaceY(planPoint);
    }

    /**
     * Whether a block is natural, non-load-bearing decoration that construction may remove.
     * Implementations without block-type information remain conservative.
     */
    default boolean isRoadClearableDecoration(int worldX, int y, int worldZ) {
        return false;
    }

    /**
     * Whether the block can fall when support is removed (sand, gravel, concrete powder, …).
     * Defaults to false for samplers without block-type information.
     */
    default boolean isGravityAffectedBlock(int worldX, int y, int worldZ) {
        return false;
    }

    /**
     * Any non-air, non-fluid block inside an approved road-body clearance volume that must be removed.
     * Defaults to {@link #isWireObstruction}; world-backed samplers include logs, ores, and other solids.
     */
    default boolean isConstructionVolumeObstruction(int worldX, int y, int worldZ) {
        return isWireObstruction(worldX, y, worldZ);
    }

    /**
     * 水、岩浆等流体。隧道洞腔/道路净空清障必须写成空气，否则会残留积水或岩浆。
     * 默认 false；世界采样器按方块流体状态判定。
     */
    default boolean isFluidBlock(int worldX, int y, int worldZ) {
        return false;
    }

    /**
     * 该世界列所在区块是否已加载。未加载时不得把默认地面 64 当成真实地形做挖填。
     * 无世界上下文的实现默认视为已加载。
     */
    default boolean isChunkLoaded(int worldX, int worldZ) {
        return true;
    }

    default boolean isChunkLoaded(Vec2d planPoint) {
        return true;
    }

    /**
     * 已加载列的地表高度；未加载列为空，调用方不得把 {@link #DEFAULT_SEA_LEVEL} 当成真实地面。
     */
    default OptionalInt sampleLoadedSurfaceY(Vec2d planPoint) {
        if (planPoint == null || !isChunkLoaded(planPoint)) {
            return OptionalInt.empty();
        }
        return OptionalInt.of(sampleSurfaceY(planPoint));
    }

    /**
     * 沿横断面只平均已加载列；全部未加载时为空。
     */
    default OptionalInt sampleLoadedCrossSectionGroundY(Vec2d center, Vec2d tangent, double halfWidth) {
        if (center == null) {
            return OptionalInt.empty();
        }
        if (halfWidth <= 0) {
            return sampleLoadedSurfaceY(center);
        }
        Vec2d normal = leftNormal(tangent);
        List<Integer> heights = new ArrayList<>();
        for (int offset : crossSectionSampleOffsets(halfWidth)) {
            sampleLoadedSurfaceY(center.add(normal.multiply(offset))).ifPresent(heights::add);
        }
        if (heights.isEmpty()) {
            return OptionalInt.empty();
        }
        return OptionalInt.of(averageHeight(heights));
    }

    /**
     * 沿横断面采样地表高度并取平均（覆盖 [-halfWidth, +halfWidth]）。
     * 未加载列不计入平均；全部未加载时回退 {@link #DEFAULT_SEA_LEVEL}。
     */
    default int sampleCrossSectionGroundY(Vec2d center, Vec2d tangent, double halfWidth) {
        return sampleLoadedCrossSectionGroundY(center, tangent, halfWidth).orElse(DEFAULT_SEA_LEVEL);
    }

    private static Vec2d leftNormal(Vec2d direction) {
        if (direction == null || direction.lengthSquared() < 1e-12) {
            return new Vec2d(0, 1);
        }
        Vec2d unit = direction.normalize();
        return new Vec2d(-unit.y, unit.x);
    }

    private static List<Integer> crossSectionSampleOffsets(double halfWidth) {
        if (halfWidth <= 0) {
            return List.of(0);
        }
        LinkedHashSet<Integer> offsets = new LinkedHashSet<>();
        offsets.add(0);
        if (halfWidth >= 3.0) {
            int quarter = (int) Math.round(halfWidth * 0.5);
            if (quarter > 0) {
                offsets.add(-quarter);
                offsets.add(quarter);
            }
        }
        offsets.add((int) Math.round(-halfWidth));
        offsets.add((int) Math.round(halfWidth));
        return List.copyOf(offsets);
    }

    private static int averageHeight(List<Integer> heights) {
        if (heights == null || heights.isEmpty()) {
            return DEFAULT_SEA_LEVEL;
        }
        long sum = 0;
        for (int height : heights) {
            sum += height;
        }
        return (int) Math.round(sum / (double) heights.size());
    }
}
