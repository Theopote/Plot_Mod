package com.plot.plugin.pattern.image;

import com.plot.core.material.BlockColorRegistry;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 将 RGB 颜色匹配到调色盘方块（最近邻，带 RGB24 缓存避免大区域重复扫描调色盘）。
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
        int rgbKey = ((red & 0xFF) << 16) | ((green & 0xFF) << 8) | (blue & 0xFF);
        String cached = rgbCache.get(rgbKey);
        if (cached != null) {
            return cached;
        }
        PaletteEntry best = entries.getFirst();
        double bestDistance = colorDistance(red, green, blue, best);
        for (int i = 1; i < entries.size(); i++) {
            PaletteEntry candidate = entries.get(i);
            double distance = colorDistance(red, green, blue, candidate);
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
            int argb = BlockColorRegistry.colorFor(blockId.trim());
            built.add(new PaletteEntry(
                blockId.trim(),
                (argb >> 16) & 0xFF,
                (argb >> 8) & 0xFF,
                argb & 0xFF));
        }
        return built;
    }

    private static double colorDistance(int red, int green, int blue, PaletteEntry entry) {
        double dr = red - entry.red;
        double dg = green - entry.green;
        double db = blue - entry.blue;
        return dr * dr + dg * dg + db * db;
    }

    private record PaletteEntry(String blockId, int red, int green, int blue) {
    }
}
