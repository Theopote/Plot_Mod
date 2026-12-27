package com.plot.plugin.road.profile;

import com.plot.plugin.road.vertical.FlatElevationProfileOverlay;

import java.util.List;
import java.util.Objects;

/** 纵断面图静态层缓存（地形/目标线/范围/交叉口），PVI 拖动不重建。 */
public record ProfileRenderCache(
        long cacheKey,
        double totalStation,
        RoadProfilePlotRange staticPlotRange,
        double staticMinRaw,
        double staticMaxRaw,
        List<RoadProfileIntersection> intersections) {

    RoadProfileChartRenderer.ElevationBounds staticRawBounds() {
        return new RoadProfileChartRenderer.ElevationBounds(staticMinRaw, staticMaxRaw);
    }

    public static long computeKey(
            String roadId,
            long networkRevision,
            long terrainRevision,
            RoadProfileChartData chart) {
        return computeKey(roadId, networkRevision, terrainRevision, chart, -1, 0);
    }

    public static long computeKey(
            String roadId,
            long networkRevision,
            long terrainRevision,
            RoadProfileChartData chart,
            int voxelPreviewStateOrdinal,
            int voxelPreviewKeyHash) {
        Objects.requireNonNull(roadId, "roadId");
        int chartFingerprint = chart == null ? 0 : Objects.hash(
            chart.totalStation(),
            chart.stations() != null ? chart.stations().size() : 0,
            fastListFingerprint(chart.groundElevations()),
            fastListFingerprint(chart.previewElevations()),
            fastListFingerprint(chart.buildElevations()),
            fastBuildSamplesFingerprint(chart.buildSamples()));
        return Objects.hash(
            roadId,
            networkRevision,
            terrainRevision,
            chartFingerprint,
            voxelPreviewStateOrdinal,
            voxelPreviewKeyHash);
    }

    private static int fastListFingerprint(List<Double> values) {
        if (values == null) {
            return 0;
        }
        int size = values.size();
        if (size == 0) {
            return 1;
        }
        return Objects.hash(
            size,
            values.getFirst(),
            values.get(size >>> 1),
            values.getLast());
    }

    private static int fastBuildSamplesFingerprint(
            List<com.plot.plugin.road.pipeline.profile.BuildHeightSample> samples) {
        if (samples == null) {
            return 0;
        }
        int size = samples.size();
        if (size == 0) {
            return 1;
        }
        return Objects.hash(
            size,
            samples.getFirst(),
            samples.get(size >>> 1),
            samples.getLast());
    }

    public static ProfileRenderCache build(
            long cacheKey,
            RoadProfileChartData chart,
            List<RoadProfileIntersection> intersections,
            FlatElevationProfileOverlay flatOverlay) {
        if (chart == null || !chart.hasProfileData()) {
            return new ProfileRenderCache(cacheKey, 0.0, null, 62.0, 66.0, List.of());
        }
        RoadProfileChartRenderer.ElevationBounds staticBounds =
            RoadProfileChartRenderer.staticChartBounds(chart, flatOverlay);
        if (staticBounds == null) {
            staticBounds = new RoadProfileChartRenderer.ElevationBounds(62.0, 66.0);
        }
        RoadProfilePlotRange staticRange =
            RoadProfileChartRenderer.toPlotRange(chart.totalStation(), staticBounds);
        List<RoadProfileIntersection> cachedIntersections = intersections != null
            ? List.copyOf(intersections)
            : List.of();
        return new ProfileRenderCache(
            cacheKey,
            chart.totalStation(),
            staticRange,
            staticBounds.min(),
            staticBounds.max(),
            cachedIntersections);
    }
}
