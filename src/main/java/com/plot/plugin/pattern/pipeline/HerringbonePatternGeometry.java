package com.plot.plugin.pattern.pipeline;

/**
 * 真·横竖咬合 2:1 矩形人字形铺装（Interlocking Herringbone）。
 * <p>
 * 以砖厚 {@code u = brickWidth * 0.5} 为基础网格，每个格点唯一归属于一块 2×1 横砖或 1×2 竖砖。
 */
public final class HerringbonePatternGeometry {
    private static final double BRICK_ASPECT = 0.5;

    private HerringbonePatternGeometry() {
    }

    public static int materialIndex(double x, double z, double brickWidth, int materialCount) {
        if (materialCount <= 0) {
            return 0;
        }
        double unit = Math.max(1e-6, brickWidth * BRICK_ASPECT);
        int gx = PatternGridMath.floorDiv(x, unit);
        int gz = PatternGridMath.floorDiv(z, unit);
        int diag = PatternGridMath.positiveMod(gx - gz, 4);

        int originX;
        int originZ;
        int orient; // 0 = 2x1 横砖, 1 = 1x2 竖砖
        switch (diag) {
            case 0 -> {
                originX = gx;
                originZ = gz;
                orient = 0;
            }
            case 1 -> {
                originX = gx - 1;
                originZ = gz;
                orient = 0;
            }
            case 2 -> {
                originX = gx;
                originZ = gz;
                orient = 1;
            }
            default -> {
                originX = gx;
                originZ = gz + 1;
                orient = 1;
            }
        }
        if (materialCount == 2) {
            return orient;
        }
        int brickHash = originX * 2 + originZ * 3 + orient;
        return PatternGridMath.positiveMod(brickHash, materialCount);
    }
}
