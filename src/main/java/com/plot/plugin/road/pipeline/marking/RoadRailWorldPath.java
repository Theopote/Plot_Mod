package com.plot.plugin.road.pipeline.marking;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.WorldProjectionSnapshot;
import com.plot.plugin.road.RoadGeometryUtils;
import com.plot.plugin.road.solid.RoadVoxelRasterizer;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * World-space rail path helpers: orthogonal bridging on Minecraft block columns and
 * round-trip canvas representatives that re-rasterize to the same {@link BlockPos}.
 */
public final class RoadRailWorldPath {
    private RoadRailWorldPath() {
    }

    /** Orthogonal XZ column sequence between two world columns (inclusive). Y ignored. */
    public static List<BlockPos> orthogonalColumns(BlockPos from, BlockPos to) {
        if (from == null || to == null) {
            return List.of();
        }
        List<Vec2d> steps = RoadVoxelRasterizer.sampleConnectedPlanPoints(
            new Vec2d(from.getX(), from.getZ()),
            new Vec2d(to.getX(), to.getZ()));
        List<BlockPos> columns = new ArrayList<>(steps.size());
        for (Vec2d step : steps) {
            columns.add(new BlockPos((int) Math.round(step.x), 0, (int) Math.round(step.y)));
        }
        return columns;
    }

    /**
     * Convert a canvas polyline to a world-column orthogonal path, then back to canvas
     * plan points that round-trip through {@code canvasToBlock}.
     */
    public static List<Vec2d> densifyCanvasPathInWorldSpace(
            List<Vec2d> canvasPath,
            ICoordinateService coordinates,
            Function<Vec2d, BlockPos> canvasToBlock) {
        if (canvasPath == null || canvasPath.isEmpty()) {
            return List.of();
        }
        Function<Vec2d, BlockPos> toBlock = canvasToBlock != null
            ? canvasToBlock
            : point -> RoadGeometryUtils.canvasToBlockXZ(point, coordinates);

        record Sample(BlockPos world, Vec2d canvas) {
        }
        List<Sample> samples = new ArrayList<>();
        for (Vec2d point : canvasPath) {
            if (point == null) {
                continue;
            }
            BlockPos col = toBlock.apply(point);
            if (col == null) {
                continue;
            }
            samples.add(new Sample(new BlockPos(col.getX(), 0, col.getZ()), point));
        }
        if (samples.isEmpty()) {
            return List.of();
        }

        Map<Long, Vec2d> ordered = new LinkedHashMap<>();
        Sample prev = samples.getFirst();
        ordered.put(columnKey(prev.world), prev.canvas);
        for (int s = 1; s < samples.size(); s++) {
            Sample next = samples.get(s);
            if (prev.world.getX() == next.world.getX() && prev.world.getZ() == next.world.getZ()) {
                ordered.put(columnKey(next.world), next.canvas);
                prev = next;
                continue;
            }
            List<BlockPos> bridge = orthogonalColumns(prev.world, next.world);
            int steps = Math.max(1, bridge.size() - 1);
            for (int i = 1; i < bridge.size(); i++) {
                BlockPos mid = bridge.get(i);
                double t = (double) i / steps;
                Vec2d seed = prev.canvas.lerp(next.canvas, t);
                Vec2d plan = canvasForWorldColumn(mid.getX(), mid.getZ(), coordinates, toBlock, seed);
                ordered.put(columnKey(mid), plan);
            }
            prev = next;
        }
        return List.copyOf(ordered.values());
    }

    public static Vec2d canvasForWorldColumn(
            int worldX,
            int worldZ,
            ICoordinateService coordinates,
            Function<Vec2d, BlockPos> canvasToBlock) {
        return canvasForWorldColumn(
            worldX, worldZ, coordinates, canvasToBlock, invertWorldToCanvas(worldX, worldZ, coordinates));
    }

    public static Vec2d canvasForWorldColumn(int worldX, int worldZ, ICoordinateService coordinates) {
        return canvasForWorldColumn(worldX, worldZ, coordinates, null);
    }

    /**
     * Prefer {@code seed} (e.g. lerp of neighboring canvas samples), then inverse projection,
     * then a small search so the plan point re-rasters to {@code (worldX, worldZ)}.
     */
    public static Vec2d canvasForWorldColumn(
            int worldX,
            int worldZ,
            ICoordinateService coordinates,
            Function<Vec2d, BlockPos> canvasToBlock,
            Vec2d seed) {
        Vec2d candidate = seed != null ? seed : invertWorldToCanvas(worldX, worldZ, coordinates);
        if (canvasToBlock == null) {
            return candidate;
        }
        if (landsOn(candidate, worldX, worldZ, canvasToBlock)) {
            return candidate;
        }
        // Expand search around seed — covers non-1:1 canvas→world scales.
        for (double radius = 0.25; radius <= 4.0; radius *= 2) {
            for (double dx = -radius; dx <= radius + 1e-9; dx += radius / 2) {
                for (double dz = -radius; dz <= radius + 1e-9; dz += radius / 2) {
                    Vec2d tryPoint = new Vec2d(candidate.x + dx, candidate.y + dz);
                    if (landsOn(tryPoint, worldX, worldZ, canvasToBlock)) {
                        return tryPoint;
                    }
                }
            }
        }
        return candidate;
    }

    private static boolean landsOn(
            Vec2d plan, int worldX, int worldZ, Function<Vec2d, BlockPos> canvasToBlock) {
        BlockPos landed = canvasToBlock.apply(plan);
        return landed != null && landed.getX() == worldX && landed.getZ() == worldZ;
    }

    private static long columnKey(BlockPos col) {
        return BlockPos.asLong(col.getX(), 0, col.getZ());
    }

    private static Vec2d invertWorldToCanvas(int worldX, int worldZ, ICoordinateService coordinates) {
        if (coordinates != null) {
            try {
                WorldProjectionSnapshot snapshot = coordinates.captureProjection();
                if (snapshot != null && snapshot.isValid()) {
                    return snapshot.toCanvas(new Vec2d(worldX, worldZ));
                }
            } catch (RuntimeException ignored) {
                // fall through
            }
        }
        return new Vec2d(worldX, worldZ);
    }
}
