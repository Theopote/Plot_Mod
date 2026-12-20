package com.plot.plugin.pattern.pipeline;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.plugin.pattern.model.PatternBorderConfig;
import com.plot.plugin.pattern.model.PatternFootprint;
import com.plot.plugin.pattern.space.PatternSample;

import java.util.ArrayList;
import java.util.List;

/**
 * 根据采样点与外轮廓/孔洞的距离判断是否应铺设边框材质。
 */
public final class PatternBorderSampler {
    private PatternBorderSampler() {
    }

    /**
     * 预投影后的边框采样器：在生成会话开始时预投影外环与孔洞环，避免逐采样点重复投影。
     */
    public static final class Prepared {
        private final boolean outerBorder;
        private final boolean innerBorder;
        private final double width;
        private final List<Vec2d> projectedOuter;
        private final List<List<Vec2d>> projectedHoles;
        private final ICoordinateService coordinates;

        private Prepared(
                boolean outerBorder,
                boolean innerBorder,
                double width,
                List<Vec2d> projectedOuter,
                List<List<Vec2d>> projectedHoles,
                ICoordinateService coordinates) {
            this.outerBorder = outerBorder;
            this.innerBorder = innerBorder;
            this.width = width;
            this.projectedOuter = projectedOuter;
            this.projectedHoles = projectedHoles;
            this.coordinates = coordinates;
        }

        public boolean shouldUseBorderMaterial(PatternSample sample) {
            if (sample == null) {
                return false;
            }
            Vec2d point = projectPoint(sample.toCanvas(), coordinates);
            if (outerBorder && projectedOuter != null && !projectedOuter.isEmpty()) {
                double distance = PatternPolygonBoundaryDistance.distanceToRingBoundary(point, projectedOuter);
                if (distance <= width) {
                    return true;
                }
            }
            if (innerBorder && projectedHoles != null) {
                for (List<Vec2d> hole : projectedHoles) {
                    double distance = PatternPolygonBoundaryDistance.distanceToRingBoundary(point, hole);
                    if (distance <= width) {
                        return true;
                    }
                }
            }
            return false;
        }
    }

    public static Prepared prepare(
            PatternFootprint footprint,
            PatternBorderConfig border,
            ICoordinateService coordinates) {
        if (footprint == null || border == null || !border.isEnabled()) {
            return null;
        }
        List<Vec2d> outer = border.isOuterBorder()
            ? projectRing(footprint.getOuterPoints(), coordinates)
            : List.of();
        List<List<Vec2d>> holes = List.of();
        if (border.isInnerBorder() && !footprint.getHoles().isEmpty()) {
            List<List<Vec2d>> projected = new ArrayList<>(footprint.getHoles().size());
            for (List<Vec2d> hole : footprint.getHoles()) {
                projected.add(projectRing(hole, coordinates));
            }
            holes = projected;
        }
        return new Prepared(
            border.isOuterBorder(),
            border.isInnerBorder(),
            border.getBorderWidth(),
            outer,
            holes,
            coordinates);
    }

    public static boolean shouldUseBorderMaterial(
            PatternFootprint footprint,
            PatternBorderConfig border,
            PatternSample sample) {
        return shouldUseBorderMaterial(footprint, border, sample, null);
    }

    /**
     * 提供 {@code coordinates} 时按投影后的世界方块距离判断边框宽度，保证非 1:1 缩放下宽度准确。
     */
    public static boolean shouldUseBorderMaterial(
            PatternFootprint footprint,
            PatternBorderConfig border,
            PatternSample sample,
            ICoordinateService coordinates) {
        if (footprint == null || border == null || sample == null || !border.isEnabled()) {
            return false;
        }
        Vec2d canvasPoint = sample.toCanvas();
        Vec2d point = projectPoint(canvasPoint, coordinates);
        double width = border.getBorderWidth();
        if (border.isOuterBorder()) {
            double distance = PatternPolygonBoundaryDistance.distanceToRingBoundary(
                point, projectRing(footprint.getOuterPoints(), coordinates));
            if (distance <= width) {
                return true;
            }
        }
        if (border.isInnerBorder()) {
            for (List<Vec2d> hole : footprint.getHoles()) {
                double distance = PatternPolygonBoundaryDistance.distanceToRingBoundary(
                    point, projectRing(hole, coordinates));
                if (distance <= width) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Vec2d projectPoint(Vec2d canvasPoint, ICoordinateService coordinates) {
        if (coordinates == null || canvasPoint == null) {
            return canvasPoint;
        }
        Vec2d mapped = coordinates.canvasToMinecraftWorld(canvasPoint);
        return mapped != null ? mapped : canvasPoint;
    }

    private static List<Vec2d> projectRing(List<Vec2d> ring, ICoordinateService coordinates) {
        if (coordinates == null || ring == null || ring.isEmpty()) {
            return ring;
        }
        List<Vec2d> projected = new ArrayList<>(ring.size());
        for (Vec2d pt : ring) {
            projected.add(projectPoint(pt, coordinates));
        }
        return projected;
    }
}
