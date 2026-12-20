package com.plot.plugin.pattern.ui;

import com.plot.api.geometry.Vec2d;
import com.plot.core.geometry.PolygonRegionUtils;
import com.plot.core.material.BlockColorRegistry;
import com.plot.plugin.pattern.PatternPreviewFingerprint;
import com.plot.plugin.pattern.model.PatternBorderConfig;
import com.plot.plugin.pattern.model.PatternFootprint;
import com.plot.plugin.pattern.model.PatternPreset;
import com.plot.plugin.pattern.pipeline.PatternBorderSampler;
import com.plot.plugin.pattern.pipeline.PatternMaterialResolver;
import com.plot.plugin.pattern.pipeline.PatternMaterialResolverFactory;
import com.plot.plugin.pattern.space.PatternSample;
import com.plot.plugin.pattern.space.PatternSampling;
import com.plot.plugin.pattern.space.PatternSpace;

import java.nio.file.Path;
import java.util.List;

/** 在虚拟区域或真实轮廓上生成不依赖世界地形的 2D 图案预览（含边框与孔洞）。 */
final class PatternPresetThumbnailGenerator {
    private static final int MAX_THUMB_CELLS = 24;
    private static final String VIRTUAL_FOOTPRINT_ID = "__preset_thumb__";
    private static final List<Vec2d> VIRTUAL_OUTER = List.of(
        new Vec2d(0, 0),
        new Vec2d(20, 0),
        new Vec2d(20, 20),
        new Vec2d(0, 20));

    private PatternPresetThumbnailGenerator() {
    }

    static PatternPreviewBuckets generate(PatternPreset preset, Path pluginDataDir) {
        if (preset == null) {
            return emptyBuckets(1, 1);
        }
        PatternFootprint footprint = virtualFootprint();
        preset.applyToFootprint(footprint);
        return renderFootprintPreview(footprint, pluginDataDir, MAX_THUMB_CELLS);
    }

    /**
     * 在任意 {@link PatternFootprint}（含真实外轮廓、孔洞与边框）上即时采样 2D 预览，不依赖世界地形。
     */
    static PatternPreviewBuckets renderFootprintPreview(
            PatternFootprint footprint,
            Path pluginDataDir,
            int maxCells) {
        if (footprint == null || footprint.getOuterPoints().size() < 3) {
            return emptyBuckets(1, 1);
        }
        PatternSpace space = PatternSpace.fromFootprint(footprint);
        PolygonRegionUtils.RectBounds bounds = space.regionBounds();
        double spanX = Math.max(1e-6, bounds.maxX() - bounds.minX());
        double spanZ = Math.max(1e-6, bounds.maxZ() - bounds.minZ());

        PatternMaterialResolverFactory.Outcome outcome =
            PatternMaterialResolverFactory.forFootprint(footprint, pluginDataDir);
        if (!outcome.canGenerate()) {
            return emptyBuckets(1, 1);
        }

        int safeMaxCells = Math.max(8, maxCells);
        int cellsX;
        int cellsZ;
        if (spanX >= spanZ) {
            cellsX = Math.min(safeMaxCells, Math.max(1, (int) Math.ceil(spanX)));
            cellsZ = Math.max(1, (int) Math.round(cellsX * (spanZ / spanX)));
        } else {
            cellsZ = Math.min(safeMaxCells, Math.max(1, (int) Math.ceil(spanZ)));
            cellsX = Math.max(1, (int) Math.round(cellsZ * (spanX / spanZ)));
        }

        PatternPreviewBuckets buckets = new PatternPreviewBuckets(cellsX, cellsZ);
        PatternMaterialResolver resolver = outcome.resolver();
        PatternBorderConfig borderConfig = footprint.getBorderConfig();
        String borderMaterial = borderConfig.isEnabled() ? borderConfig.getPrimaryBorderMaterial() : null;
        PatternBorderSampler.Prepared preparedBorder = borderMaterial != null
            ? PatternBorderSampler.prepare(footprint, borderConfig, null)
            : null;

        // 区域较小时走精确格点采样；大区域按预览分辨率步进采样保证毫秒级响应
        if (spanX <= safeMaxCells * 1.5 && spanZ <= safeMaxCells * 1.5) {
            List<PatternSample> samples = PatternSampling.collectFootprintSamples(
                footprint.getOuterPoints(),
                footprint.getHoles());
            if (samples.isEmpty()) {
                return emptyBuckets(1, 1);
            }
            for (PatternSample sample : samples) {
                String blockId = resolveWithBorder(space, sample, resolver, preparedBorder, borderMaterial);
                if (blockId == null || blockId.isBlank()) {
                    continue;
                }
                int cellX = toCellIndex(sample.x(), bounds.minX(), spanX, cellsX);
                int cellY = toCellIndex(sample.z(), bounds.minZ(), spanZ, cellsZ);
                buckets.add(cellX, cellY, BlockColorRegistry.colorFor(blockId));
            }
        } else {
            com.plot.core.geometry.shapes.Polygon outerPoly =
                new com.plot.core.geometry.shapes.Polygon(footprint.getOuterPoints(), true);
            List<com.plot.core.geometry.shapes.Polygon> holePolys = new java.util.ArrayList<>();
            for (List<Vec2d> hole : footprint.getHoles()) {
                if (hole != null && hole.size() >= 3) {
                    holePolys.add(new com.plot.core.geometry.shapes.Polygon(hole, true));
                }
            }
            double stepX = spanX / cellsX;
            double stepZ = spanZ / cellsZ;
            for (int cy = 0; cy < cellsZ; cy++) {
                double wz = bounds.minZ() + (cy + 0.5) * stepZ;
                for (int cx = 0; cx < cellsX; cx++) {
                    double wx = bounds.minX() + (cx + 0.5) * stepX;
                    Vec2d pt = new Vec2d(wx, wz);
                    if (!outerPoly.contains(pt)) {
                        continue;
                    }
                    boolean inHole = false;
                    for (com.plot.core.geometry.shapes.Polygon hp : holePolys) {
                        if (hp.contains(pt)) {
                            inHole = true;
                            break;
                        }
                    }
                    if (inHole) {
                        continue;
                    }
                    PatternSample sample = new PatternSample(wx, wz);
                    String blockId = resolveWithBorder(space, sample, resolver, preparedBorder, borderMaterial);
                    if (blockId == null || blockId.isBlank()) {
                        continue;
                    }
                    buckets.add(cx, cy, BlockColorRegistry.colorFor(blockId));
                }
            }
        }
        return buckets;
    }

    private static String resolveWithBorder(
            PatternSpace space,
            PatternSample sample,
            PatternMaterialResolver resolver,
            PatternBorderSampler.Prepared preparedBorder,
            String borderMaterial) {
        if (borderMaterial != null && preparedBorder != null && preparedBorder.shouldUseBorderMaterial(sample)) {
            return borderMaterial;
        }
        return resolver.resolveMaterial(space, sample);
    }

    static int configFingerprint(PatternPreset preset) {
        return PatternPreviewFingerprint.presetHash(preset);
    }

    private static PatternFootprint virtualFootprint() {
        return new PatternFootprint(VIRTUAL_FOOTPRINT_ID, VIRTUAL_OUTER);
    }

    private static PatternPreviewBuckets emptyBuckets(int width, int height) {
        return new PatternPreviewBuckets(width, height);
    }

    private static int toCellIndex(double coord, double minCoord, double span, int cellCount) {
        double normalized = (coord - minCoord) / span;
        int index = (int) Math.floor(normalized * cellCount);
        if (index < 0) {
            return 0;
        }
        if (index >= cellCount) {
            return cellCount - 1;
        }
        return index;
    }
}
