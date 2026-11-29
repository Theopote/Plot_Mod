package com.plot.plugin.road.pipeline.corridor;

import com.plot.api.geometry.Vec2d;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.benchmark.RoadBenchmarkHarness;
import com.plot.plugin.road.geometry.RoadCorridorGeometry;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.overlay.RoadOverlayGeometry;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CG-T09 / CG-T10: overlay corridor polygon vs final ROAD/SHOULDER columns.
 * Measure coverage first; do not retune miter/acute unless spikes appear.
 */
class RoadCorridorOverlayVoxelCoverageTest {

    private static final int TOLERANCE = 1;
    private static final double MAX_MISMATCH_RATIO = 0.15;

    static Stream<List<Vec2d>> centerlines() {
        return Stream.of(
            List.of(new Vec2d(0, 0), new Vec2d(40, 0)),
            List.of(new Vec2d(0, 0), new Vec2d(30, 30)),
            List.of(new Vec2d(0, 0), new Vec2d(30, 0), new Vec2d(30, 30)),
            List.of(new Vec2d(0, 0), new Vec2d(20, 0), new Vec2d(22, 8), new Vec2d(40, 10)),
            List.of(new Vec2d(0, 0), new Vec2d(0, 16), new Vec2d(12, 16), new Vec2d(12, 0)),
            List.of(new Vec2d(0, 0), new Vec2d(8, 8), new Vec2d(16, 0), new Vec2d(24, -8)));
    }

    @ParameterizedTest(name = "shape-{index}")
    @MethodSource("centerlines")
    void overlayVsVoxel_coverageWithinIntegerTolerance(List<Vec2d> centerline) {
        CoverageDiff diff = measure(centerline, 6).diff();
        assertTrue(isConnected(diff.voxelCells()), "actual road columns must be connected");
        assertTrue(isWithinMaxExtension(diff.overlayCells(), diff.voxelCells(), 6),
            "overlay extends more than one road width beyond actual columns");
        assertTrue(
            diff.mismatchRatio() <= MAX_MISMATCH_RATIO,
            () -> "coverage mismatch too high: ratio=" + String.format("%.3f", diff.mismatchRatio())
                + " overlayOnly=" + diff.overlayOnly()
                + " voxelOnly=" + diff.voxelOnly()
                + " matched=" + diff.matched()
                + " residual overlay=" + sample(diff.overlayOnlyCells())
                + " residual voxel=" + sample(diff.voxelOnlyCells()));
    }

    /** CG-T10: a symmetric section has identical columns in either direction. */
    @Test
    void reversePath_symmetricCoverage() {
        List<Vec2d> forward = List.of(new Vec2d(0, 0), new Vec2d(20, 0), new Vec2d(20, 20));
        List<Vec2d> reverse = List.of(new Vec2d(20, 20), new Vec2d(20, 0), new Vec2d(0, 0));
        // Odd width has symmetric integer laterals. Even widths give the
        // positive side one extra column under RoadDimensionUtils.
        MeasuredCoverage first = measure(forward, 7);
        MeasuredCoverage second = measure(reverse, 7);
        Area differentRegion = contourArea(first.overlay().primaryFillContour());
        differentRegion.exclusiveOr(contourArea(second.overlay().primaryFillContour()));
        assertTrue(differentRegion.isEmpty(), "continuous overlay regions differ after reversal");
        CoverageDiff a = first.diff();
        CoverageDiff b = second.diff();
        assertEquals(a.overlayCells(), b.overlayCells());
        assertEquals(a.voxelCells(), b.voxelCells());
        assertTrue(a.mismatchRatio() <= MAX_MISMATCH_RATIO);
        assertTrue(b.mismatchRatio() <= MAX_MISMATCH_RATIO);
    }

    @Test
    void straightRoadInternalCoverageSurvivesNeitherPinholesNorTransverseCuts() {
        CoverageDiff coverage = measure(List.of(new Vec2d(0, 0), new Vec2d(40, 0)), 6).diff();
        Set<Long> interior = new HashSet<>();
        for (int x = 1; x < 40; x++) {
            for (int z = -2; z <= 3; z++) {
                interior.add(pack(x, z));
            }
        }
        Set<Long> missing = new HashSet<>(interior);
        missing.removeAll(coverage.voxelCells());
        assertTrue(missing.isEmpty(), () -> "missing internal paving: " + sample(missing));
        assertTrue(isConnected(coverage.voxelCells()));
        assertTrue(isCrossSectionContinuous(coverage.voxelCells(), 20));

        Set<Long> pinhole = new HashSet<>(coverage.voxelCells());
        pinhole.remove(pack(20, 0));
        assertFalse(pinhole.containsAll(interior));
        assertFalse(isCrossSectionContinuous(pinhole, 20));
        assertTrue(CoverageDiff.compare(coverage.overlayCells(), pinhole, TOLERANCE)
            .mismatchRatio() <= MAX_MISMATCH_RATIO);

        Set<Long> cut = new HashSet<>(coverage.voxelCells());
        cut.removeIf(cell -> unpackX(cell) == 20);
        assertFalse(isConnected(cut));
        assertFalse(isCrossSectionContinuous(cut, 20));
    }

    @Test
    void jointBoundsIncludeFarOverlaySpike() {
        CoverageDiff coverage = measure(List.of(new Vec2d(0, 0), new Vec2d(40, 0)), 6).diff();
        List<Vec2d> contour = List.of(new Vec2d(0, -3), new Vec2d(40, -3), new Vec2d(40, 3),
            new Vec2d(22, 3), new Vec2d(20, 20), new Vec2d(18, 3), new Vec2d(0, 3));
        RoadCorridorGeometry spike = new RoadCorridorGeometry(
            List.of(), List.of(), List.of(), List.of(contour), false, List.of());
        Set<Long> raster = rasterizeOverlay(spike, coverage.voxelCells());
        assertTrue(raster.contains(pack(20, 14)));
        assertFalse(isWithinMaxExtension(raster, coverage.voxelCells(), 6));
    }

    private static boolean isWithinMaxExtension(Set<Long> canvas, Set<Long> voxel, int max) {
        return canvas.stream().allMatch(cell -> CoverageDiff.withinTolerance(cell, voxel, max));
    }

    private static boolean isConnected(Set<Long> cells) {
        if (cells.isEmpty()) {
            return false;
        }
        Set<Long> remaining = new HashSet<>(cells);
        ArrayDeque<Long> queue = new ArrayDeque<>();
        long first = remaining.iterator().next();
        remaining.remove(first);
        queue.add(first);
        while (!queue.isEmpty()) {
            for (long neighbor : neighbors(queue.remove())) {
                if (remaining.remove(neighbor)) {
                    queue.add(neighbor);
                }
            }
        }
        return remaining.isEmpty();
    }

    private static List<Long> neighbors(long cell) {
        int x = unpackX(cell);
        int z = unpackZ(cell);
        return List.of(pack(x - 1, z), pack(x + 1, z), pack(x, z - 1), pack(x, z + 1));
    }

    private static boolean isCrossSectionContinuous(Set<Long> cells, int x) {
        int[] row = cells.stream().filter(cell -> unpackX(cell) == x).mapToInt(
            RoadCorridorOverlayVoxelCoverageTest::unpackZ).sorted().toArray();
        return row.length > 0 && row[row.length - 1] - row[0] + 1 == row.length;
    }

    private static MeasuredCoverage measure(List<Vec2d> centerline, int roadWidth) {
        RoadSystemConfig config = new RoadSystemConfig("overlay-voxel");
        config.setRoadWidth(roadWidth);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setIncludeBikeLane(false);
        config.setIncludeSlopeBatter(false);

        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("cov");
        road.setWidth(roadWidth);
        road.setIncludeSlopeBatter(false);
        RoadNode start = network.createNode(centerline.getFirst());
        RoadNode end = network.createNode(centerline.getLast());
        network.createEdge(start.getId(), end.getId(), centerline, road.getId());

        RoadGenerator generator = new RoadGenerator(
            config,
            IdentityCoordinateService.INSTANCE,
            BlockProjectionHandler.getInstance());
        RoadBenchmarkHarness.PreviewRun run = RoadBenchmarkHarness.generatePreview(
            network, generator, new FlatTerrainSampler(64));
        RoadGenerationResult edge = run.edgeResults().values().iterator().next();

        RoadCorridorGeometry overlay = RoadOverlayGeometry.resolveRoadCorridorGeometry(
            network, road, config, IdentityCoordinateService.INSTANCE, false);

        Set<Long> voxelCells = rasterizeVoxel(edge);
        Set<Long> overlayCells = rasterizeOverlay(overlay, voxelCells);
        return new MeasuredCoverage(overlay, CoverageDiff.compare(overlayCells, voxelCells, TOLERANCE));
    }

    private static Area contourArea(List<Vec2d> contour) {
        Path2D.Double path = new Path2D.Double();
        path.moveTo(contour.getFirst().x, contour.getFirst().y);
        for (Vec2d point : contour.subList(1, contour.size())) {
            path.lineTo(point.x, point.y);
        }
        path.closePath();
        return new Area(path);
    }

    private record MeasuredCoverage(RoadCorridorGeometry overlay, CoverageDiff diff) {}

    private static Set<Long> rasterizeOverlay(RoadCorridorGeometry overlay, Set<Long> voxel) {
        int minX = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (long cell : voxel) {
            minX = Math.min(minX, unpackX(cell));
            maxX = Math.max(maxX, unpackX(cell));
            minZ = Math.min(minZ, unpackZ(cell));
            maxZ = Math.max(maxZ, unpackZ(cell));
        }
        for (Vec2d point : overlay.primaryFillContour()) {
            minX = Math.min(minX, (int) Math.floor(point.x));
            maxX = Math.max(maxX, (int) Math.ceil(point.x));
            minZ = Math.min(minZ, (int) Math.floor(point.y));
            maxZ = Math.max(maxZ, (int) Math.ceil(point.y));
        }

        Set<Long> cells = new HashSet<>();
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (RoadOverlayGeometry.containsPoint(overlay, x + 0.5, z + 0.5)) {
                    cells.add(pack(x, z));
                }
            }
        }
        return cells;
    }

    private static Set<Long> rasterizeVoxel(RoadGenerationResult edge) {
        Set<Long> cells = new HashSet<>();
        for (Map.Entry<BlockPos, RoadSolidLayer> entry : edge.placementLayers.entrySet()) {
            RoadSolidLayer layer = entry.getValue();
            if (layer == RoadSolidLayer.ROAD || layer == RoadSolidLayer.SHOULDER) {
                BlockPos pos = entry.getKey();
                cells.add(pack(pos.getX(), pos.getZ()));
            }
        }
        return cells;
    }

    private static long pack(int x, int z) {
        return (((long) x) << 32) ^ (z & 0xffffffffL);
    }

    private static int unpackX(long key) {
        return (int) (key >> 32);
    }

    private static int unpackZ(long key) {
        return (int) key;
    }

    private static String sample(Set<Long> cells) {
        return cells.stream()
            .limit(8)
            .map(key -> "(" + unpackX(key) + "," + unpackZ(key) + ")")
            .toList()
            .toString();
    }

    private record CoverageDiff(
            int matched,
            int overlayOnly,
            int voxelOnly,
            Set<Long> overlayOnlyCells,
            Set<Long> voxelOnlyCells,
            Set<Long> overlayCells,
            Set<Long> voxelCells) {
        double mismatchRatio() {
            int total = matched + overlayOnly + voxelOnly;
            if (total == 0) {
                return 1.0;
            }
            return (overlayOnly + voxelOnly) / (double) total;
        }

        static CoverageDiff compare(Set<Long> overlay, Set<Long> voxel, int tolerance) {
            Set<Long> overlayOnly = new HashSet<>();
            Set<Long> voxelOnly = new HashSet<>();
            int matched = 0;

            for (long cell : overlay) {
                if (withinTolerance(cell, voxel, tolerance)) {
                    matched++;
                } else {
                    overlayOnly.add(cell);
                }
            }
            for (long cell : voxel) {
                if (!withinTolerance(cell, overlay, tolerance)) {
                    voxelOnly.add(cell);
                }
            }
            return new CoverageDiff(matched, overlayOnly.size(), voxelOnly.size(), overlayOnly, voxelOnly,
                overlay, voxel);
        }

        private static boolean withinTolerance(long cell, Set<Long> other, int tolerance) {
            if (other.contains(cell)) {
                return true;
            }
            int x = unpackX(cell);
            int z = unpackZ(cell);
            for (int dx = -tolerance; dx <= tolerance; dx++) {
                for (int dz = -tolerance; dz <= tolerance; dz++) {
                    if (dx == 0 && dz == 0) {
                        continue;
                    }
                    if (other.contains(pack(x + dx, z + dz))) {
                        return true;
                    }
                }
            }
            return false;
        }
    }
}
