package com.plot.plugin.pattern.pipeline;

import com.plot.api.geometry.Vec2d;
import com.plot.core.material.MaterialMixResolver;
import com.plot.plugin.pattern.model.ProceduralPatternConfig;
import com.plot.plugin.pattern.space.PatternSpace;
import net.minecraft.util.math.BlockPos;

import java.util.List;
import java.util.Objects;

/** 扩展程序化图案：工字砌、编织纹、碎拼、放射纹、风车格、回字边、鱼鳞。 */
final class AdvancedPatternGeometry {
    private static final double RUNNING_BOND_ASPECT = 0.5;

    private AdvancedPatternGeometry() {
    }

    static int runningBond(
            ProceduralPatternConfig config,
            double x,
            double z,
            List<String> materials) {
        double width = PatternCoordinateTransform.effectiveTileSize(config);
        double height = width * RUNNING_BOND_ASPECT;
        int row = PatternGridMath.floorDiv(z, height);
        double offsetX = (row & 1) != 0 ? width * 0.5 : 0.0;
        int col = PatternGridMath.floorDiv(x - offsetX, width);
        return PatternGridMath.positiveMod(row + col, materials.size());
    }

    static int crosshatch(
            ProceduralPatternConfig config,
            double x,
            double z,
            List<String> materials) {
        double tile = PatternCoordinateTransform.effectiveTileSize(config);
        int gridX = PatternGridMath.floorDiv(x, tile);
        int gridZ = PatternGridMath.floorDiv(z, tile);
        int blockX = PatternGridMath.floorDiv(gridX, 2);
        int blockZ = PatternGridMath.floorDiv(gridZ, 2);
        int localX = gridX - blockX * 2;
        int localZ = gridZ - blockZ * 2;
        if ((blockX + blockZ & 1) == 0) {
            // 2×1 横向砖组：同一行内相邻格同材质
            return PatternGridMath.positiveMod(blockZ + localZ + blockX, materials.size());
        }
        // 1×2 纵向砖组：同一列内相邻格同材质
        return PatternGridMath.positiveMod(blockX + localX + blockZ, materials.size());
    }

    static int scatter(
            ProceduralPatternConfig config,
            double x,
            double z,
            List<String> materials,
            String seedKey) {
        Vec2d offset = config.getOffset();
        double sx = x - (offset != null ? offset.x : 0.0);
        double sz = z - (offset != null ? offset.y : 0.0);
        double tile = Math.max(1.0, PatternCoordinateTransform.effectiveTileSize(config));
        double gx = sx / tile;
        double gz = sz / tile;
        int cellX = (int) Math.floor(gx);
        int cellZ = (int) Math.floor(gz);

        int bestX = cellX;
        int bestZ = cellZ;
        double bestDistSq = Double.POSITIVE_INFINITY;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                int nx = cellX + dx;
                int nz = cellZ + dz;
                double rx = jitterUnit(nx, nz, seedKey, 0x9E3779B9);
                double rz = jitterUnit(nx, nz, seedKey, 0x85EBCA6B);
                double fx = nx + 0.15 + rx * 0.70;
                double fz = nz + 0.15 + rz * 0.70;
                double ddx = gx - fx;
                double ddz = gz - fz;
                double distSq = ddx * ddx + ddz * ddz;
                if (distSq < bestDistSq) {
                    bestDistSq = distSq;
                    bestX = nx;
                    bestZ = nz;
                }
            }
        }
        BlockPos pos = new BlockPos(bestX, 0, bestZ);
        double value = MaterialMixResolver.unitRandomAt(pos, seedKey + ":scatter");
        int index = (int) Math.floor(value * materials.size());
        if (index >= materials.size()) {
            index = materials.size() - 1;
        }
        return Math.max(0, index);
    }

    private static double jitterUnit(int cx, int cz, String seedKey, int salt) {
        int h = Objects.hash(cx, cz, seedKey, salt);
        h ^= (h >>> 16);
        h *= 0x7FEB352D;
        h ^= (h >>> 15);
        return (h & 0x7FFFFFFF) / (double) Integer.MAX_VALUE;
    }

    static int radial(
            ProceduralPatternConfig config,
            double x,
            double z,
            Vec2d regionCentroid,
            List<String> materials) {
        Vec2d center = resolveCenter(config, regionCentroid);
        double dx = x - center.x;
        double dz = z - center.y;
        double angleDeg = Math.toDegrees(Math.atan2(dz, dx)) - config.getAngleDegrees();
        angleDeg = ((angleDeg % 360.0) + 360.0) % 360.0;
        double sectorDegrees = config.radialSectorAngleDegrees();
        int sector = PatternGridMath.floorDiv(angleDeg, sectorDegrees);
        return PatternGridMath.positiveMod(sector, materials.size());
    }

    static int windmill(
            ProceduralPatternConfig config,
            double x,
            double z,
            Vec2d regionCentroid,
            List<String> materials) {
        Vec2d center = resolveCenter(config, regionCentroid);
        double rawX = x - center.x;
        double rawZ = z - center.y;
        double rad = Math.toRadians(config.getAngleDegrees());
        double cos = Math.cos(rad);
        double sin = Math.sin(rad);
        double lx = rawX * cos + rawZ * sin;
        double lz = -rawX * sin + rawZ * cos;

        int sector = lx >= 0
            ? (lz >= 0 ? 0 : 3)
            : (lz >= 0 ? 1 : 2);
        double tile = PatternCoordinateTransform.effectiveTileSize(config);
        double radialCoord = (sector == 0 || sector == 2) ? Math.abs(lz) : Math.abs(lx);
        int stripe = PatternGridMath.floorDiv(radialCoord, tile);
        return PatternGridMath.positiveMod(sector + stripe, materials.size());
    }

    static int frame(
            ProceduralPatternConfig config,
            double x,
            double z,
            PatternSpace space,
            List<String> materials) {
        Vec2d offset = config.getOffset();
        double phaseShift = offset != null ? offset.x : 0.0;
        double tile = PatternCoordinateTransform.effectiveTileSize(config);
        double distToEdge = space == null
            ? 0.0
            : PatternPolygonBoundaryDistance.distanceToPolygonBoundary(
                x,
                z,
                space.outerRing(),
                space.holes(),
                space.regionBounds());
        int ring = PatternGridMath.floorDiv(distToEdge + phaseShift, tile);
        return PatternGridMath.positiveMod(ring, materials.size());
    }

    static int fishScale(
            ProceduralPatternConfig config,
            double x,
            double z,
            List<String> materials) {
        double scaleWidth = Math.max(
            ProceduralPatternConfig.MIN_FISH_SCALE_TILE_SIZE,
            PatternCoordinateTransform.effectiveTileSize(config));
        double rowPitch = scaleWidth * 0.5;
        int row = PatternGridMath.floorDiv(z, rowPitch);
        // 先检查上一行鳞片（向下覆盖当前行），再检查当前行鳞片
        for (int candidateRow = row - 1; candidateRow <= row; candidateRow++) {
            double stagger = (candidateRow & 1) != 0 ? scaleWidth * 0.5 : 0.0;
            double localX = x - stagger;
            int col = PatternGridMath.floorDiv(localX, scaleWidth);
            int nearestCol = nearestScaleColumn(localX, scaleWidth, col);
            double centerX = stagger + nearestCol * scaleWidth + scaleWidth * 0.5;
            double crownZ = candidateRow * rowPitch;
            double dx = x - centerX;
            double dz = z - crownZ;
            double normX = dx / (scaleWidth * 0.50);
            double normZ = dz / (rowPitch * 1.15);
            if (dz >= 0.0 && normX * normX + normZ * normZ <= 1.0) {
                return PatternGridMath.positiveMod(nearestCol + candidateRow, materials.size());
            }
        }
        double stagger = (row & 1) != 0 ? scaleWidth * 0.5 : 0.0;
        int col = PatternGridMath.floorDiv(x - stagger, scaleWidth);
        return PatternGridMath.positiveMod(col + row + 1, materials.size());
    }

    /**
     * 真·编篮砖（Basketweave）：2×2 单元内横砖组与竖砖组交错咬合。
     * 2 材质时按横/竖交替；3+ 材质时进一步区分组内上下/左右单砖，立体编织感更强。
     */
    static int basketweave(
            ProceduralPatternConfig config,
            double x,
            double z,
            List<String> materials) {
        double unit = Math.max(0.5, PatternCoordinateTransform.effectiveTileSize(config) * 0.5);
        int gx = PatternGridMath.floorDiv(x, unit);
        int gz = PatternGridMath.floorDiv(z, unit);
        int blockX = PatternGridMath.floorDiv(gx, 2);
        int blockZ = PatternGridMath.floorDiv(gz, 2);
        int localX = gx - blockX * 2;
        int localZ = gz - blockZ * 2;
        boolean horizontal = ((blockX + blockZ) & 1) == 0;
        if (materials.size() == 2) {
            return horizontal ? 0 : 1;
        }
        int subBrick = horizontal ? localZ : localX;
        return PatternGridMath.positiveMod((horizontal ? 0 : 2) + subBrick, materials.size());
    }

    /**
     * 广场罗盘星芒（Compass Rose）：中心圆盘 + 同心装饰环 + 交替放射星芒射线。
     */
    static int compassRose(
            ProceduralPatternConfig config,
            double x,
            double z,
            Vec2d regionCentroid,
            List<String> materials) {
        Vec2d center = resolveCenter(config, regionCentroid);
        double dx = x - center.x;
        double dz = z - center.y;
        double dist = Math.sqrt(dx * dx + dz * dz);
        double ringUnit = Math.max(1.0, PatternCoordinateTransform.effectiveTileSize(config));

        // 中心徽章圆盘
        if (dist < ringUnit * 0.75) {
            return materials.size() >= 3 ? 2 : 0;
        }
        // 每隔 2 环插入一条细装饰环带
        double ringPos = dist / ringUnit;
        double ringFrac = ringPos - Math.floor(ringPos);
        int ringIdx = (int) Math.floor(ringPos);
        if (ringIdx >= 1 && (ringIdx % 2 == 0) && ringFrac < 0.28) {
            return materials.size() >= 3 ? 2 : 1;
        }
        // 放射星芒扇区
        double angleDeg = Math.toDegrees(Math.atan2(dz, dx)) - config.getAngleDegrees();
        angleDeg = ((angleDeg % 360.0) + 360.0) % 360.0;
        double sectorDeg = config.radialSectorAngleDegrees();
        int sector = PatternGridMath.floorDiv(angleDeg, sectorDeg);
        // 偶奇环交错翻转形成星芒层次
        int index = (sector + (ringIdx & 1)) % Math.min(2, materials.size());
        return PatternGridMath.positiveMod(index, materials.size());
    }

    /**
     * 苏格兰格纹 / 编织格（Tartan）：正交宽窄条带叠加，交叉点突出强调色。
     */
    static int tartan(
            ProceduralPatternConfig config,
            double x,
            double z,
            List<String> materials) {
        double unit = Math.max(0.5, PatternCoordinateTransform.effectiveTileSize(config) * 0.5);
        int gx = PatternGridMath.positiveMod(PatternGridMath.floorDiv(x, unit), 6);
        int gz = PatternGridMath.positiveMod(PatternGridMath.floorDiv(z, unit), 6);
        boolean bandX = (gx == 0 || gx == 1 || gx == 4);
        boolean bandZ = (gz == 0 || gz == 1 || gz == 4);
        if (bandX && bandZ) {
            return materials.size() >= 3 ? 2 : 1;
        }
        if (bandX || bandZ) {
            return 1 % materials.size();
        }
        return 0;
    }

    private static int nearestScaleColumn(double localX, double scaleWidth, int hintCol) {
        int nearest = hintCol;
        double nearestDist = Double.MAX_VALUE;
        for (int candidate = hintCol - 1; candidate <= hintCol + 1; candidate++) {
            double center = candidate * scaleWidth + scaleWidth * 0.5;
            double dist = Math.abs(localX - center);
            if (dist < nearestDist) {
                nearestDist = dist;
                nearest = candidate;
            }
        }
        return nearest;
    }

    private static Vec2d resolveCenter(ProceduralPatternConfig config, Vec2d regionCentroid) {
        Vec2d center = config.getCenterOverride();
        if (center == null) {
            center = regionCentroid != null ? regionCentroid : new Vec2d(0, 0);
        }
        Vec2d offset = config.getOffset();
        if (offset != null) {
            center = new Vec2d(center.x + offset.x, center.y + offset.y);
        }
        return center;
    }
}
