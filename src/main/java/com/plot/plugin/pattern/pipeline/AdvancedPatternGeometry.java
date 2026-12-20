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
        double sx = x + (offset != null ? offset.x : 0.0);
        double sz = z + (offset != null ? offset.y : 0.0);
        double tile = Math.max(0.5, PatternCoordinateTransform.effectiveTileSize(config));
        int cellX = PatternGridMath.floorDiv(sx, tile);
        int cellZ = PatternGridMath.floorDiv(sz, tile);
        int hash = Objects.hash(cellX, cellZ, seedKey, "scatter");
        double jitter = 0.6 + (Math.floorMod(hash, 100) / 100.0) * 0.8;
        int subX = PatternGridMath.floorDiv(sx, tile * jitter);
        int subZ = PatternGridMath.floorDiv(sz, tile * jitter);
        BlockPos pos = new BlockPos(subX, 0, subZ);
        double value = MaterialMixResolver.unitRandomAt(pos, seedKey + ":scatter");
        int index = (int) Math.floor(value * materials.size());
        if (index >= materials.size()) {
            index = materials.size() - 1;
        }
        return Math.max(0, index);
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
        double angle = Math.atan2(dz, dx);
        if (angle < 0) {
            angle += Math.PI * 2.0;
        }
        double sectorDegrees = config.radialSectorAngleDegrees();
        int sector = PatternGridMath.floorDiv(Math.toDegrees(angle), sectorDegrees);
        return PatternGridMath.positiveMod(sector, materials.size());
    }

    static int windmill(
            ProceduralPatternConfig config,
            double x,
            double z,
            Vec2d regionCentroid,
            List<String> materials) {
        // 四象限十字条纹：非传统 pinwheel 砖组模块。
        Vec2d center = resolveCenter(config, regionCentroid);
        double lx = x - center.x;
        double lz = z - center.y;
        int sector = lx >= 0
            ? (lz >= 0 ? 0 : 3)
            : (lz >= 0 ? 1 : 2);
        double tile = PatternCoordinateTransform.effectiveTileSize(config);
        int stripe = (sector == 0 || sector == 2)
            ? PatternGridMath.floorDiv(lz, tile)
            : PatternGridMath.floorDiv(lx, tile);
        return PatternGridMath.positiveMod(sector + stripe, materials.size());
    }

    static int frame(
            ProceduralPatternConfig config,
            double x,
            double z,
            PatternSpace space,
            List<String> materials) {
        Vec2d offset = config.getOffset();
        double fx = x + (offset != null ? offset.x : 0.0);
        double fz = z + (offset != null ? offset.y : 0.0);
        double tile = PatternCoordinateTransform.effectiveTileSize(config);
        double distToEdge = space == null
            ? 0.0
            : PatternPolygonBoundaryDistance.distanceToPolygonBoundary(
                fx,
                fz,
                space.outerRing(),
                space.holes(),
                space.regionBounds());
        int ring = PatternGridMath.floorDiv(distToEdge, tile);
        return PatternGridMath.positiveMod(ring, materials.size());
    }

    static int fishScale(
            ProceduralPatternConfig config,
            double x,
            double z,
            List<String> materials) {
        double scaleWidth = PatternCoordinateTransform.effectiveTileSize(config);
        double rowPitch = scaleWidth * 0.5;
        int row = PatternGridMath.floorDiv(z, rowPitch);
        double stagger = (row & 1) != 0 ? scaleWidth * 0.5 : 0.0;
        double localX = x - stagger;
        int col = PatternGridMath.floorDiv(localX, scaleWidth);
        int nearestCol = nearestScaleColumn(localX, scaleWidth, col);
        double centerX = stagger + nearestCol * scaleWidth + scaleWidth * 0.5;
        double crownZ = row * rowPitch;
        double dx = x - centerX;
        double dz = z - crownZ;
        double normX = dx / (scaleWidth * 0.42);
        double normZ = dz / (rowPitch * 0.75);
        boolean inCrown = dz >= 0.0
            && dz <= rowPitch
            && normX * normX + normZ * normZ <= 1.0;
        return PatternGridMath.positiveMod(nearestCol + row + (inCrown ? 0 : 1), materials.size());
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
