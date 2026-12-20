package com.plot.plugin.pattern.pipeline;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.pattern.model.ProceduralPatternConfig;

/**
 * Pattern Space 通用变换：先偏移，再旋转。
 * <p>
 * 条纹在 resolver 内单独旋转；同心环偏移作用在圆心；马赛克仅平移、不旋转。
 */
public final class PatternCoordinateTransform {
    private PatternCoordinateTransform() {
    }

    public record Point(double x, double z) {
    }

    public static Point transform(ProceduralPatternConfig config, double patternX, double patternZ) {
        return transform(config, patternX, patternZ, null);
    }

    public static Point transform(
            ProceduralPatternConfig config,
            double patternX,
            double patternZ,
            Vec2d pivot) {
        Vec2d offset = config != null ? config.getOffset() : null;
        double px = pivot != null ? pivot.x : 0.0;
        double pz = pivot != null ? pivot.y : 0.0;
        double rx = patternX - px - (offset != null ? offset.x : 0.0);
        double rz = patternZ - pz - (offset != null ? offset.y : 0.0);
        if (config == null || skipsRotation(config.getType())) {
            return new Point(rx + px, rz + pz);
        }
        double radians = Math.toRadians(config.getAngleDegrees());
        if (Math.abs(radians) < 1e-9) {
            return new Point(rx + px, rz + pz);
        }
        double cos = Math.cos(radians);
        double sin = Math.sin(radians);
        return new Point(rx * cos + rz * sin + px, -rx * sin + rz * cos + pz);
    }

    public static boolean skipsRotation(ProceduralPatternConfig.PatternType type) {
        return type == ProceduralPatternConfig.PatternType.STRIPES
            || type == ProceduralPatternConfig.PatternType.CONCENTRIC_RINGS
            || type == ProceduralPatternConfig.PatternType.MOSAIC
            || type == ProceduralPatternConfig.PatternType.SCATTER
            || type == ProceduralPatternConfig.PatternType.RADIAL
            || type == ProceduralPatternConfig.PatternType.COMPASS_ROSE
            || type == ProceduralPatternConfig.PatternType.FRAME
            || type == ProceduralPatternConfig.PatternType.WINDMILL;
    }

    public static double effectiveTileSize(ProceduralPatternConfig config) {
        if (config == null) {
            return 1.0;
        }
        double tileSize = Math.max(1e-6, config.getTileSize());
        double density = Math.max(0.1, config.getDensity());
        return switch (config.getType()) {
            case HEXAGONAL, HERRINGBONE, DIAMOND, RUNNING_BOND -> tileSize / density;
            case FISH_SCALE -> Math.max(ProceduralPatternConfig.MIN_FISH_SCALE_TILE_SIZE, tileSize / density);
            default -> tileSize;
        };
    }
}
