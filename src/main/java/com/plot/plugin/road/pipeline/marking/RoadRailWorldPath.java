package com.plot.plugin.road.pipeline.marking;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.WorldProjectionSnapshot;
import com.plot.plugin.road.RoadGeometryUtils;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * World-space rail path helpers: deterministic orthogonal bridging and strict canvas↔world
 * round-trips for rail landing points.
 */
public final class RoadRailWorldPath {
    private RoadRailWorldPath() {
    }

    /**
     * Orthogonal XZ column sequence from {@code from} to {@code to} (inclusive).
     * RLB02: {@code orthogonalColumns(A,B)} equals {@code reverse(orthogonalColumns(B,A))} —
     * the geometric column set is direction-independent; only traversal order differs.
     */
    public static List<BlockPos> orthogonalColumns(BlockPos from, BlockPos to) {
        if (from == null || to == null) {
            return List.of();
        }
        int x0 = from.getX();
        int z0 = from.getZ();
        int x1 = to.getX();
        int z1 = to.getZ();
        if (x0 == x1 && z0 == z1) {
            return List.of(new BlockPos(x0, 0, z0));
        }
        boolean reverse = compareColumn(x0, z0, x1, z1) > 0;
        int sx = reverse ? x1 : x0;
        int sz = reverse ? z1 : z0;
        int ex = reverse ? x0 : x1;
        int ez = reverse ? z0 : z1;
        List<BlockPos> forward = rasterizePreferX(sx, sz, ex, ez);
        if (reverse) {
            List<BlockPos> flipped = new ArrayList<>(forward);
            Collections.reverse(flipped);
            return List.copyOf(flipped);
        }
        return List.copyOf(forward);
    }

    private static int compareColumn(int x0, int z0, int x1, int z1) {
        int cx = Integer.compare(x0, x1);
        return cx != 0 ? cx : Integer.compare(z0, z1);
    }

    /**
     * Same structure as {@code RoadVoxelRasterizer.sampleConnectedPlanPoints} (X on ties).
     * Only invoked on canonically ordered endpoints so A→B and B→A share one geometry.
     */
    private static List<BlockPos> rasterizePreferX(int x, int z, int x1, int z1) {
        int dx = x1 - x;
        int dz = z1 - z;
        int ax = Math.abs(dx);
        int az = Math.abs(dz);
        int sx = Integer.signum(dx);
        int sz = Integer.signum(dz);
        int steps = ax + az;
        List<BlockPos> points = new ArrayList<>(steps + 1);
        points.add(new BlockPos(x, 0, z));
        int errX = steps / 2;
        int errZ = steps / 2;
        for (int i = 0; i < steps; i++) {
            errX -= ax;
            errZ -= az;
            if (errX <= errZ) {
                x += sx;
                errX += steps;
            } else {
                z += sz;
                errZ += steps;
            }
            points.add(new BlockPos(x, 0, z));
        }
        return points;
    }

    /**
     * Convert a canvas polyline to an ordered world-orthogonal canvas path.
     * Preserves visit order; consecutive duplicate world columns collapse once.
     * Non-adjacent revisits are kept (RLB02 — ordered trajectory ≠ unique set).
     */
    public static List<Vec2d> densifyCanvasPathInWorldSpace(
            List<Vec2d> canvasPath,
            ICoordinateService coordinates,
            Function<Vec2d, BlockPos> canvasToBlock) {
        return densifyCanvasPathInWorldSpace(canvasPath, coordinates, canvasToBlock, null);
    }

    public static List<Vec2d> densifyCanvasPathInWorldSpace(
            List<Vec2d> canvasPath,
            ICoordinateService coordinates,
            Function<Vec2d, BlockPos> canvasToBlock,
            WorldProjectionSnapshot snapshot) {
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

        List<Vec2d> ordered = new ArrayList<>();
        Sample prev = samples.getFirst();
        ordered.add(prev.canvas);
        for (int s = 1; s < samples.size(); s++) {
            Sample next = samples.get(s);
            if (prev.world.getX() == next.world.getX() && prev.world.getZ() == next.world.getZ()) {
                ordered.set(ordered.size() - 1, next.canvas);
                prev = next;
                continue;
            }
            List<BlockPos> bridge = orthogonalColumns(prev.world, next.world);
            int steps = Math.max(1, bridge.size() - 1);
            for (int i = 1; i < bridge.size(); i++) {
                BlockPos mid = bridge.get(i);
                double t = (double) i / steps;
                Vec2d seed = prev.canvas.lerp(next.canvas, t);
                Optional<Vec2d> plan = canvasForWorldColumn(
                    mid.getX(), mid.getZ(), coordinates, toBlock, seed, snapshot);
                if (plan.isEmpty()) {
                    continue;
                }
                ordered.add(plan.get());
            }
            prev = next;
        }
        return List.copyOf(ordered);
    }

    public static Optional<Vec2d> canvasForWorldColumn(
            int worldX,
            int worldZ,
            ICoordinateService coordinates,
            Function<Vec2d, BlockPos> canvasToBlock) {
        return canvasForWorldColumn(worldX, worldZ, coordinates, canvasToBlock, null, null);
    }

    /**
     * RLB04: return a canvas point only when it round-trips to {@code (worldX, worldZ)}.
     * Order: seed → inverse projection → limited search. Never returns a known-bad candidate.
     */
    public static Optional<Vec2d> canvasForWorldColumn(
            int worldX,
            int worldZ,
            ICoordinateService coordinates,
            Function<Vec2d, BlockPos> canvasToBlock,
            Vec2d seed,
            WorldProjectionSnapshot snapshot) {
        Function<Vec2d, BlockPos> toBlock = canvasToBlock;
        if (toBlock == null && coordinates != null) {
            toBlock = point -> RoadGeometryUtils.canvasToBlockXZ(point, coordinates);
        }
        if (toBlock == null) {
            return Optional.of(new Vec2d(worldX, worldZ));
        }
        if (seed != null && landsOn(seed, worldX, worldZ, toBlock)) {
            return Optional.of(seed);
        }
        Vec2d inverse = invertWorldToCanvas(worldX, worldZ, coordinates, snapshot);
        if (landsOn(inverse, worldX, worldZ, toBlock)) {
            return Optional.of(inverse);
        }
        Vec2d searchOrigin = seed != null ? seed : inverse;
        for (double radius = 0.25; radius <= 2.0 + 1e-9; radius *= 2) {
            for (double dx = -radius; dx <= radius + 1e-9; dx += radius / 2) {
                for (double dz = -radius; dz <= radius + 1e-9; dz += radius / 2) {
                    Vec2d tryPoint = new Vec2d(searchOrigin.x + dx, searchOrigin.y + dz);
                    if (landsOn(tryPoint, worldX, worldZ, toBlock)) {
                        return Optional.of(tryPoint);
                    }
                }
            }
        }
        return Optional.empty();
    }

    private static boolean landsOn(
            Vec2d plan, int worldX, int worldZ, Function<Vec2d, BlockPos> canvasToBlock) {
        if (plan == null) {
            return false;
        }
        BlockPos landed = canvasToBlock.apply(plan);
        return landed != null && landed.getX() == worldX && landed.getZ() == worldZ;
    }

    private static Vec2d invertWorldToCanvas(
            int worldX,
            int worldZ,
            ICoordinateService coordinates,
            WorldProjectionSnapshot snapshot) {
        WorldProjectionSnapshot snap = snapshot;
        if (snap == null && coordinates != null) {
            try {
                snap = coordinates.captureProjection();
            } catch (RuntimeException ignored) {
                snap = null;
            }
        }
        if (snap != null) {
            try {
                if (snap.isValid()) {
                    return snap.toCanvas(new Vec2d(worldX, worldZ));
                }
            } catch (RuntimeException ignored) {
                // fall through
            }
        }
        return new Vec2d(worldX, worldZ);
    }
}
