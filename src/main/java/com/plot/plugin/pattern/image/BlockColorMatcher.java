package com.plot.plugin.pattern.image;

import com.plot.core.material.BlockColorRegistry;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 将 RGB 颜色匹配到调色盘方块（基于 Oklab 感知均匀色差空间，带 RGB24 缓存避免大区域重复扫描）。
 */
public final class BlockColorMatcher {
    private static final int MAX_CACHE_ENTRIES = 65_536;

    private final List<PaletteEntry> entries;
    private final Map<Integer, String> rgbCache = new ConcurrentHashMap<>();

    public BlockColorMatcher() {
        this(BlockColorRegistry.pavingSafeBlockIds());
    }

    public BlockColorMatcher(List<String> blockIds) {
        this.entries = buildEntries(blockIds);
    }

    public String nearestBlock(int red, int green, int blue) {
        if (entries.isEmpty()) {
            return "minecraft:stone";
        }
        int r = Math.clamp(red, 0, 255);
        int g = Math.clamp(green, 0, 255);
        int b = Math.clamp(blue, 0, 255);
        int rgbKey = (r << 16) | (g << 8) | b;
        String cached = rgbCache.get(rgbKey);
        if (cached != null) {
            return cached;
        }
        double[] lab = srgbToOklab(r, g, b);
        PaletteEntry best = entries.getFirst();
        double bestDistance = oklabDistanceSq(lab[0], lab[1], lab[2], best);
        for (int i = 1; i < entries.size(); i++) {
            PaletteEntry candidate = entries.get(i);
            double distance = oklabDistanceSq(lab[0], lab[1], lab[2], candidate);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = candidate;
            }
        }
        if (rgbCache.size() < MAX_CACHE_ENTRIES) {
            rgbCache.put(rgbKey, best.blockId);
        }
        return best.blockId;
    }

    public int paletteSize() {
        return entries.size();
    }

    private static List<PaletteEntry> buildEntries(List<String> blockIds) {
        List<PaletteEntry> built = new ArrayList<>();
        if (blockIds == null) {
            return built;
        }
        for (String blockId : blockIds) {
            if (blockId == null || blockId.isBlank()) {
                continue;
            }
            String trimmed = blockId.trim();
            int argb = BlockColorRegistry.colorFor(trimmed);
            double[] lab = srgbToOklab((argb >> 16) & 0xFF, (argb >> 8) & 0xFF, argb & 0xFF);
            built.add(new PaletteEntry(trimmed, lab[0], lab[1], lab[2]));
        }
        return built;
    }

    private static double oklabDistanceSq(double l, double a, double b, PaletteEntry entry) {
        double dl = l - entry.l;
        double da = a - entry.a;
        double db = b - entry.b;
        return dl * dl + da * da + db * db;
    }

    /** Björn Ottosson Oklab 转换：sRGB [0..255] → 感知均匀 (L, a, b)。 */
    static double[] srgbToOklab(int red, int green, int blue) {
        double r = srgbToLinear(red / 255.0);
        double g = srgbToLinear(green / 255.0);
        double b = srgbToLinear(blue / 255.0);

        double l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
        double m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
        double s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);

        double okl = 0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s;
        double oka = 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s;
        double okb = 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s;
        return new double[] {okl, oka, okb};
    }

    private static double srgbToLinear(double c) {
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private record PaletteEntry(String blockId, double l, double a, double b) {
    }
}
