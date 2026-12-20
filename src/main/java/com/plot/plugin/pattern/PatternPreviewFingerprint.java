package com.plot.plugin.pattern;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.pattern.model.ImagePatternConfig;
import com.plot.plugin.pattern.model.PatternBorderConfig;
import com.plot.plugin.pattern.model.PatternFootprint;
import com.plot.plugin.pattern.model.PatternPreset;
import com.plot.plugin.pattern.model.PatternSource;
import com.plot.plugin.pattern.model.ProceduralPatternConfig;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** 图案预览/建造用的轻量级结构配置指纹（零 Gson 序列化开销）。 */
public final class PatternPreviewFingerprint {
    private PatternPreviewFingerprint() {
    }

    public static int configFingerprint(List<PatternFootprint> footprints) {
        if (footprints == null || footprints.isEmpty()) {
            return 0;
        }
        List<PatternFootprint> sorted = new ArrayList<>(footprints);
        sorted.sort(Comparator.comparing(PatternFootprint::getId));
        int h = 17;
        for (PatternFootprint fp : sorted) {
            h = 31 * h + footprintHash(fp);
        }
        return h;
    }

    public static int footprintHash(PatternFootprint fp) {
        if (fp == null) {
            return 0;
        }
        int h = Objects.hashCode(fp.getId());
        h = 31 * h + hashPoints(fp.getOuterPoints());
        List<List<Vec2d>> holes = fp.getHoles();
        h = 31 * h + holes.size();
        for (List<Vec2d> hole : holes) {
            h = 31 * h + hashPoints(hole);
        }
        PatternSource source = fp.getSource();
        h = 31 * h + Objects.hashCode(source);
        if (source == PatternSource.IMAGE) {
            h = 31 * h + imageHash(fp.getImagePattern());
        } else {
            h = 31 * h + proceduralHash(fp.getPattern());
        }
        h = 31 * h + borderHash(fp.getBorderConfig());
        return h;
    }

    public static int presetHash(PatternPreset preset) {
        if (preset == null) {
            return 0;
        }
        int h = Objects.hash(preset.getId(), preset.getSource());
        if (preset.getSource() == PatternSource.IMAGE) {
            h = 31 * h + imageHash(preset.getImageConfig());
        } else {
            h = 31 * h + proceduralHash(preset.getProceduralConfig());
        }
        h = 31 * h + borderHash(preset.getBorderConfig());
        return h;
    }

    private static int hashPoints(List<Vec2d> pts) {
        if (pts == null) {
            return 0;
        }
        int h = pts.size();
        for (Vec2d p : pts) {
            if (p != null) {
                h = 31 * h + Double.hashCode(p.x);
                h = 31 * h + Double.hashCode(p.y);
            }
        }
        return h;
    }

    private static int proceduralHash(ProceduralPatternConfig p) {
        if (p == null) {
            return 0;
        }
        int h = Objects.hash(
            p.getType(),
            p.getMaterials(),
            p.getTileSize(),
            p.getAngleDegrees(),
            p.getDensity(),
            p.getMosaicPrimaryRatio(),
            p.getRadialSectorCount());
        Vec2d center = p.getCenterOverride();
        if (center != null) {
            h = 31 * h + Double.hashCode(center.x);
            h = 31 * h + Double.hashCode(center.y);
        }
        Vec2d offset = p.getOffset();
        if (offset != null) {
            h = 31 * h + Double.hashCode(offset.x);
            h = 31 * h + Double.hashCode(offset.y);
        }
        return h;
    }

    private static int imageHash(ImagePatternConfig img) {
        if (img == null) {
            return 0;
        }
        return Objects.hash(
            img.getImagePath(),
            img.getImageWidth(),
            img.getImageHeight(),
            img.getPaletteBlocks(),
            img.getMaterialMatchMode(),
            img.getFitMode(),
            img.getTileScale(),
            img.getAlphaThreshold(),
            img.isDitheringEnabled(),
            img.getRotationQuarterTurns(),
            img.isFlipX(),
            img.isFlipZ());
    }

    private static int borderHash(PatternBorderConfig b) {
        if (b == null) {
            return 0;
        }
        return Objects.hash(
            b.isEnabled(),
            b.getBorderMaterial(),
            b.getBorderWidth(),
            b.isOuterBorder(),
            b.isInnerBorder());
    }
}
