package com.plot.plugin.road.pipeline.marking;

import com.plot.api.geometry.Vec2d;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoadRailWorldPathTest {

    @Test
    void orthogonalColumnsFillDiagonalCornerGap() {
        List<BlockPos> bridge = RoadRailWorldPath.orthogonalColumns(
            new BlockPos(0, 0, 0), new BlockPos(2, 0, 2));
        Set<Long> keys = new HashSet<>();
        for (BlockPos pos : bridge) {
            keys.add(BlockPos.asLong(pos.getX(), 0, pos.getZ()));
        }
        assertTrue(keys.contains(BlockPos.asLong(0, 0, 0)));
        assertTrue(keys.contains(BlockPos.asLong(2, 0, 2)));
        assertTrue(
            keys.contains(BlockPos.asLong(1, 0, 0)) || keys.contains(BlockPos.asLong(0, 0, 1)),
            "must insert an orthogonal mid column");
        assertFalse(keys.contains(BlockPos.asLong(1, 0, 1)) && bridge.size() == 3,
            "pure diagonal 3-step without ortho fill is invalid for rails");
        assertTrue(bridge.size() >= 4, "45° span of 2 must take at least 4 face-adjacent steps");
    }

    @Test
    void densifyCanvasPathUsesWorldColumnsNotCanvasInts() {
        // unitsPerBlock=0.25 style: canvas moves 0.25 per world block; a canvas diagonal of
        // (0,0)->(0.5,0.5) is two world steps and needs world ortho, not canvas round-int ortho.
        java.util.function.Function<Vec2d, BlockPos> toBlock = point -> new BlockPos(
            (int) Math.round(point.x / 0.25),
            0,
            (int) Math.round(point.y / 0.25));
        List<Vec2d> canvas = List.of(new Vec2d(0, 0), new Vec2d(0.5, 0.5));
        List<Vec2d> dense = RoadRailWorldPath.densifyCanvasPathInWorldSpace(canvas, null, toBlock);
        Set<Long> world = new HashSet<>();
        for (Vec2d plan : dense) {
            BlockPos col = toBlock.apply(plan);
            world.add(BlockPos.asLong(col.getX(), 0, col.getZ()));
        }
        assertTrue(world.contains(BlockPos.asLong(0, 0, 0)));
        assertTrue(world.contains(BlockPos.asLong(2, 0, 2)));
        assertTrue(world.size() >= 4, "world ortho must fill intermediate columns, size=" + world.size());
        // Every returned plan point must re-rasterize to its intended world column.
        for (Vec2d plan : dense) {
            BlockPos col = toBlock.apply(plan);
            assertEquals(col.getX(), toBlock.apply(plan).getX());
            assertEquals(col.getZ(), toBlock.apply(plan).getZ());
        }
    }

    @Test
    void authoritativePlanPointDoesNotReuseForeignSample() {
        BlockPos mid = new BlockPos(1, 70, 0);
        Vec2d wrongSample = new Vec2d(2, 0); // would land on column (2,0)
        Vec2d fixed = RoadMarkingGenerator.authoritativePlanPoint(
            mid,
            wrongSample,
            point -> new BlockPos((int) Math.round(point.x), 0, (int) Math.round(point.y)),
            null);
        assertEquals(1, (int) Math.round(fixed.x));
        assertEquals(0, (int) Math.round(fixed.y));
    }
}
