package com.plot.plugin.pattern.image;

import com.plot.api.geometry.Vec2d;
import com.plot.core.geometry.PolygonRegionUtils;
import com.plot.plugin.pattern.model.ImagePatternConfig;

/**
 * 将区域格点映射到图片像素并匹配方块（支持区域平均降采样、4×4 Bayer 抖动、COVER 裁切与旋转/翻转）。
 */
public final class ImagePatternResolver {
    private static final int[][] BAYER_4X4 = {
        { 0,  8,  2, 10},
        {12,  4, 14,  6},
        { 3, 11,  1,  9},
        {15,  7, 13,  5}
    };
    private static final double DITHER_AMPLITUDE = 26.0;

    private ImagePatternResolver() {
    }

    /**
     * @return 方块 id；透明像素返回 {@code null}（跳过该格）
     */
    public static String resolveBlockId(
            ImagePatternConfig config,
            ImagePatternRaster raster,
            BlockColorMatcher matcher,
            Vec2d cellCenter,
            PolygonRegionUtils.RectBounds bounds) {
        if (config == null || raster == null || matcher == null || cellCenter == null || bounds == null) {
            return null;
        }
        if (!config.hasImage()) {
            return null;
        }

        int turns = config.getRotationQuarterTurns();
        boolean swapped = (turns & 1) != 0;
        int effW = swapped ? raster.height() : raster.width();
        int effH = swapped ? raster.width() : raster.height();

        SampleWindow window = mapToWindow(config, cellCenter, bounds, effW, effH);
        if (window == null) {
            return null;
        }

        int argb = sampleWindowArgb(raster, window, turns, config.isFlipX(), config.isFlipZ(), config.getAlphaThreshold());
        if (argb == 0) {
            return null;
        }
        int red = (argb >> 16) & 0xFF;
        int green = (argb >> 8) & 0xFF;
        int blue = argb & 0xFF;

        if (config.isDitheringEnabled()) {
            int bx = Math.floorMod((int) Math.floor(cellCenter.x), 4);
            int bz = Math.floorMod((int) Math.floor(cellCenter.y), 4);
            double bias = ((BAYER_4X4[bz][bx] + 0.5) / 16.0 - 0.5) * DITHER_AMPLITUDE;
            red = clamp((int) Math.round(red + bias), 0, 255);
            green = clamp((int) Math.round(green + bias), 0, 255);
            blue = clamp((int) Math.round(blue + bias), 0, 255);
        }
        return matcher.nearestBlock(red, green, blue);
    }

    private static int sampleWindowArgb(
            ImagePatternRaster raster,
            SampleWindow w,
            int turns,
            boolean flipX,
            boolean flipZ,
            int alphaThreshold) {
        int rawW = raster.width();
        int rawH = raster.height();
        int effW = (turns & 1) != 0 ? rawH : rawW;
        int effH = (turns & 1) != 0 ? rawW : rawH;

        // 当每格覆盖超过 1.5 像素时做 2×2 区域平均降采样，避免细线条丢失
        if (w.pxSpanX <= 1.5 && w.pxSpanY <= 1.5) {
            int[] raw = transformToRaw(w.cx, w.cy, effW, effH, turns, flipX, flipZ, rawW, rawH);
            int argb = raster.sampleArgb(raw[0], raw[1]);
            return raster.isTransparent(argb, alphaThreshold) ? 0 : argb;
        }

        double halfX = Math.max(0.5, w.pxSpanX * 0.5);
        double halfY = Math.max(0.5, w.pxSpanY * 0.5);
        int sumR = 0, sumG = 0, sumB = 0, opaqueCount = 0;
        for (int sy = 0; sy < 2; sy++) {
            double py = w.cy + (sy == 0 ? -halfY * 0.5 : halfY * 0.5);
            int iy = clamp((int) Math.floor(py), 0, effH - 1);
            for (int sx = 0; sx < 2; sx++) {
                double px = w.cx + (sx == 0 ? -halfX * 0.5 : halfX * 0.5);
                int ix = clamp((int) Math.floor(px), 0, effW - 1);
                int[] raw = transformToRaw(ix, iy, effW, effH, turns, flipX, flipZ, rawW, rawH);
                int argb = raster.sampleArgb(raw[0], raw[1]);
                if (!raster.isTransparent(argb, alphaThreshold)) {
                    sumR += (argb >> 16) & 0xFF;
                    sumG += (argb >> 8) & 0xFF;
                    sumB += argb & 0xFF;
                    opaqueCount++;
                }
            }
        }
        if (opaqueCount == 0) {
            return 0;
        }
        return 0xFF000000
            | ((sumR / opaqueCount) << 16)
            | ((sumG / opaqueCount) << 8)
            | (sumB / opaqueCount);
    }

    private static int[] transformToRaw(
            int ex, int ey, int effW, int effH,
            int turns, boolean flipX, boolean flipZ,
            int rawW, int rawH) {
        int x = flipX ? (effW - 1 - ex) : ex;
        int y = flipZ ? (effH - 1 - ey) : ey;
        int rx;
        int ry;
        switch (turns) {
            case 1 -> { // 90° 顺时针
                rx = y;
                ry = rawH - 1 - x;
            }
            case 2 -> { // 180°
                rx = rawW - 1 - x;
                ry = rawH - 1 - y;
            }
            case 3 -> { // 270° 顺时针
                rx = rawW - 1 - y;
                ry = x;
            }
            default -> {
                rx = x;
                ry = y;
            }
        }
        return new int[] {clamp(rx, 0, rawW - 1), clamp(ry, 0, rawH - 1)};
    }

    private static SampleWindow mapToWindow(
            ImagePatternConfig config,
            Vec2d cellCenter,
            PolygonRegionUtils.RectBounds bounds,
            int imageWidth,
            int imageHeight) {
        double spanX = Math.max(1e-6, bounds.width());
        double spanZ = Math.max(1e-6, bounds.depth());
        double localX = cellCenter.x - bounds.minX();
        double localZ = cellCenter.y - bounds.minZ();

        return switch (config.getFitMode()) {
            case STRETCH -> mapStretch(localX, localZ, spanX, spanZ, imageWidth, imageHeight);
            case CONTAIN -> mapContain(localX, localZ, spanX, spanZ, imageWidth, imageHeight);
            case COVER -> mapCover(localX, localZ, spanX, spanZ, imageWidth, imageHeight);
            case TILE -> mapTile(localX, localZ, config.getTileScale(), imageWidth, imageHeight);
        };
    }

    private static SampleWindow mapStretch(
            double localX, double localZ, double spanX, double spanZ, int imageWidth, int imageHeight) {
        double u = clamp01(localX / spanX);
        double v = clamp01(localZ / spanZ);
        int pixelX = clamp((int) Math.floor(u * imageWidth), 0, imageWidth - 1);
        int pixelY = clamp((int) Math.floor(v * imageHeight), 0, imageHeight - 1);
        return new SampleWindow(pixelX, pixelY, imageWidth / spanX, imageHeight / spanZ);
    }

    private static SampleWindow mapContain(
            double localX, double localZ, double spanX, double spanZ, int imageWidth, int imageHeight) {
        double scale = Math.min(spanX / imageWidth, spanZ / imageHeight);
        if (scale <= 0.0) {
            return null;
        }
        double drawnWidth = imageWidth * scale;
        double drawnHeight = imageHeight * scale;
        double offsetX = (spanX - drawnWidth) * 0.5;
        double offsetZ = (spanZ - drawnHeight) * 0.5;
        double imageX = (localX - offsetX) / scale;
        double imageY = (localZ - offsetZ) / scale;
        if (imageX < 0.0 || imageY < 0.0 || imageX >= imageWidth || imageY >= imageHeight) {
            return null;
        }
        int pixelX = clamp((int) Math.floor(imageX), 0, imageWidth - 1);
        int pixelY = clamp((int) Math.floor(imageY), 0, imageHeight - 1);
        double pxPerBlock = 1.0 / scale;
        return new SampleWindow(pixelX, pixelY, pxPerBlock, pxPerBlock);
    }

    private static SampleWindow mapCover(
            double localX, double localZ, double spanX, double spanZ, int imageWidth, int imageHeight) {
        double scale = Math.max(spanX / imageWidth, spanZ / imageHeight);
        if (scale <= 0.0) {
            return null;
        }
        double drawnWidth = imageWidth * scale;
        double drawnHeight = imageHeight * scale;
        double offsetX = (spanX - drawnWidth) * 0.5;
        double offsetZ = (spanZ - drawnHeight) * 0.5;
        double imageX = (localX - offsetX) / scale;
        double imageY = (localZ - offsetZ) / scale;
        int pixelX = clamp((int) Math.floor(imageX), 0, imageWidth - 1);
        int pixelY = clamp((int) Math.floor(imageY), 0, imageHeight - 1);
        double pxPerBlock = 1.0 / scale;
        return new SampleWindow(pixelX, pixelY, pxPerBlock, pxPerBlock);
    }

    private static SampleWindow mapTile(
            double localX, double localZ, double tileScale, int imageWidth, int imageHeight) {
        double scale = Math.max(0.25, tileScale);
        int pixelX = positiveMod((int) Math.floor(localX / scale), imageWidth);
        int pixelY = positiveMod((int) Math.floor(localZ / scale), imageHeight);
        double pxPerBlock = 1.0 / scale;
        return new SampleWindow(pixelX, pixelY, pxPerBlock, pxPerBlock);
    }

    private static double clamp01(double value) {
        return Math.max(0.0, Math.min(1.0, value));
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static int positiveMod(int value, int modulus) {
        if (modulus <= 0) {
            return 0;
        }
        int mod = value % modulus;
        return mod < 0 ? mod + modulus : mod;
    }

    private record SampleWindow(int cx, int cy, double pxSpanX, double pxSpanY) {
    }
}
